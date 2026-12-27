'use strict';

const fs = require('node:fs/promises');
const vscode = require('vscode');
const { compose } = require('./collaboration.cjs');

const scheme = 'expertdata';
const liveText = /\.(mcfunction|json|mcmeta|txt|lang|fsh|vsh|glsl|properties)$/;
const pathOf = uri => uri.path.replace(/^\/+/, '');

async function rpc(op, fields = {}) {
    if (!process.env.EXPERTDATA_ENDPOINT) throw new Error('Open the Workbench from Minecraft');
    const config = JSON.parse(await fs.readFile(process.env.EXPERTDATA_ENDPOINT, 'utf8'));
    const address = new URL(config.url);
    if (address.protocol !== 'http:' || address.hostname !== '127.0.0.1' || address.pathname !== '/api') {
        throw new Error('Invalid Minecraft bridge address');
    }
    const response = await fetch(address, {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + config.token, 'Content-Type': 'application/json' },
        body: JSON.stringify({ op, ...fields }),
        signal: ['apply', 'rollback', 'worldApply', 'worldRollback'].includes(op) ? undefined : AbortSignal.timeout(110_000),
        redirect: 'error'
    });
    if (!response.ok) throw new Error('Minecraft bridge returned HTTP ' + response.status);
    const envelope = await response.json();
    if (envelope.error) throw Object.assign(new Error(envelope.error), { code: envelope.code });
    return envelope.result;
}

class SharedFiles {
    constructor(output, subscriptions) {
        this.output = output;
        this.events = new vscode.EventEmitter();
        this.onDidChangeFile = this.events.event;
        this.documents = new Map();
        this.directories = new Map();
        this.versions = new Map();
        this.applying = new Map();
        this.status = undefined;
        this.roster = [];
        this.lastPresence = 0;
        this.lastStatus = 0;
        this.decoration = vscode.window.createTextEditorDecorationType({
            backgroundColor: 'rgba(255, 164, 71, .22)',
            rangeBehavior: vscode.DecorationRangeBehavior.ClosedClosed,
            overviewRulerColor: '#ffa447',
            overviewRulerLane: vscode.OverviewRulerLane.Right
        });
        subscriptions.push(this.events, this.decoration,
            vscode.workspace.registerFileSystemProvider(scheme, this, { isCaseSensitive: true }),
            vscode.workspace.onDidCloseTextDocument(doc => {
                if (doc.uri.scheme !== scheme) return;
                const state = this.documents.get(doc.uri.toString());
                if (state && (!doc.isDirty || state.text === doc.getText())) this.documents.delete(doc.uri.toString());
            }),
            vscode.workspace.onDidChangeTextDocument(event => {
                if (event.document.uri.scheme !== scheme || !event.contentChanges.length) return;
                const key = event.document.uri.toString();
                const state = this.documents.get(key);
                if (state) {
                    const text = event.document.getText();
                    if (this.applying.get(key) === text) return;
                    state.edits = compose(state.base ?? state.text, state.edits || [], event.contentChanges);
                    state.draft = text;
                }
                this.kick();
            }),
            vscode.window.onDidChangeTextEditorSelection(event => {
                if (event.textEditor.document.uri.scheme === scheme) this.kick();
            })
        );
        this.interval = setInterval(() => this.tick(), 350);
        subscriptions.push({ dispose: () => { clearInterval(this.interval); clearTimeout(this.scheduled); } });
    }

    pending = false;
    scheduled;
    writing = new Map();

    kick() {
        if (this.scheduled) return;
        this.scheduled = setTimeout(() => {
            this.scheduled = undefined;
            this.tick();
        }, 120);
    }

    async call(op, uri, fields = {}) {
        if (this.status && uri.authority !== this.status.workspace) {
            throw vscode.FileSystemError.Unavailable('This folder belongs to a different Minecraft world');
        }
        try {
            return await rpc(op, { path: pathOf(uri), workspace: uri.authority, ...fields });
        } catch (error) {
            if (error.code) throw error;
            if (error.message.startsWith('Permission required')) throw vscode.FileSystemError.NoPermissions(error.message);
            if (/^(File|Directory) not found:/.test(error.message)) throw vscode.FileSystemError.FileNotFound(uri);
            throw vscode.FileSystemError.Unavailable(error.message);
        }
    }

    stat(uri) {
        return this.call('stat', uri).then(file => ({
            type: file.directory ? vscode.FileType.Directory : vscode.FileType.File,
            size: file.size, ctime: file.modified, mtime: file.modified
        }));
    }

    readDirectory(uri) {
        return this.call('list', uri).then(list => {
            this.directories.set(uri.toString(), uri);
            return list.map(item => [item.name, item.directory ? vscode.FileType.Directory : vscode.FileType.File]);
        });
    }

    async readFile(uri) {
        const key = uri.toString();
        if (liveText.test(uri.path)) {
            try {
                const version = await this.call('document', uri);
                const current = this.documents.get(key);
                if (!current || current.draft === current.text) {
                    this.documents.set(key, { ...version, draft: version.text });
                }
                this.versions.set(key, version.digest);
                return Buffer.from(version.text, 'utf8');
            } catch (error) {
                if (!/Live text limit|Input length/.test(error.message)) throw error;
            }
        }
        const result = await this.call('read', uri);
        this.versions.set(key, result.digest);
        return Buffer.from(result.data, 'base64');
    }

    async writeFile(uri, bytes, options) {
        const key = uri.toString();
        const current = this.documents.get(key);
        if (current) {
            const open = vscode.workspace.textDocuments.find(doc => doc.uri.toString() === key);
            if (open) {
                const draft = Buffer.from(bytes).toString('utf8');
                if (current.conflict) throw vscode.FileSystemError.Unavailable(current.conflict);
                await this.sync(open, true);
                if (current.text !== open.getText() || draft !== open.getText()) {
                    throw vscode.FileSystemError.Unavailable('The document changed during save. Save again.');
                }
                return;
            }
        }
        const digest = this.versions.get(key);
        if (digest && !options.overwrite) throw vscode.FileSystemError.FileExists(uri);
        if (!digest && !options.create) throw vscode.FileSystemError.FileNotFound(uri);
        const result = await this.call('write', uri, { digest, data: Buffer.from(bytes).toString('base64') });
        this.versions.set(key, result);
        this.changed(uri, digest ? vscode.FileChangeType.Changed : vscode.FileChangeType.Created);
    }

    async createDirectory(uri) {
        if (!pathOf(uri) || /^(datapacks|resourcepacks)$/.test(pathOf(uri))) return;
        await this.call('mkdir', uri);
        this.changed(uri, vscode.FileChangeType.Created);
    }

    async delete(uri, options) {
        await this.call('delete', uri, { recursive: options.recursive });
        this.forget(uri);
        this.changed(uri, vscode.FileChangeType.Deleted);
    }

    async rename(from, to) {
        if (from.authority !== to.authority) throw vscode.FileSystemError.NoPermissions();
        await this.call('rename', from, { to: pathOf(to) });
        this.forget(from);
        this.changed(from, vscode.FileChangeType.Deleted);
        this.changed(to, vscode.FileChangeType.Created);
    }

    watch() { return new vscode.Disposable(() => {}); }

    changed(uri, type = vscode.FileChangeType.Changed) {
        this.events.fire([{ uri, type }]);
    }

    forget(uri) {
        const key = uri.toString();
        for (const map of [this.documents, this.versions]) {
            for (const name of map.keys()) if (name === key || name.startsWith(key + '/')) map.delete(name);
        }
    }

    async sync(document, force = false) {
        const key = document.uri.toString();
        const old = this.writing.get(key);
        if (old) {
            await old;
            if (force) return this.sync(document, true);
            return;
        }
        const update = this.syncDocument(document, force);
        this.writing.set(key, update);
        try {
            await update;
        } finally {
            this.writing.delete(key);
        }
    }

    async syncDocument(document, force) {
        const key = document.uri.toString();
        const state = this.documents.get(key);
        if (!state || state.conflict) {
            if (force) throw new Error(state?.conflict || 'Document is no longer synchronized');
            return;
        }
        const actual = document.getText();
        const mine = actual;
        const dirty = mine !== state.text;
        if (dirty && !this.status?.rights.includes('EDIT')) {
            if (force) throw new Error('Edit permission is required');
            return;
        }
        const from = { epoch: state.epoch, revision: state.revision };
        const sent = state.edits || [];
        state.base = mine;
        state.edits = [];
        let next;
        try {
            if (dirty) next = await this.call('patch', document.uri, { ...from, edits: sent });
            else next = await this.call('document', document.uri, from);
        } catch (error) {
            state.base = undefined;
            if (dirty || ['STALE_DOCUMENT', 'HISTORY_EXPIRED', 'FILE_CHANGED', 'FILE_REMOVED'].includes(error.code)) {
                this.conflict(state, document, error.message);
            }
            throw error;
        }
        if (document.isClosed || this.documents.get(key) !== state) return;
        const incoming = next.text ?? mine;
        if (next.epoch !== state.epoch && state.draft !== state.text) {
            this.conflict(state, document, 'This file was replaced while you were editing');
            throw new Error(state.conflict);
        }
        try {
            const typed = document.getText();
            if (typed !== mine && incoming !== mine) {
                throw new Error('Concurrent edits during synchronization. Copy your draft and reopen the file.');
            }
            if (typed !== incoming && typed === mine) {
                const edit = new vscode.WorkspaceEdit();
                edit.replace(document.uri, new vscode.Range(document.positionAt(0), document.positionAt(typed.length)), incoming);
                this.applying.set(key, incoming);
                try {
                    if (!await vscode.workspace.applyEdit(edit) || document.getText() !== incoming) {
                        throw new Error('The buffer changed during synchronization');
                    }
                } finally {
                    this.applying.delete(key);
                }
            }
            state.base = undefined;
            state.text = incoming;
            state.draft = document.getText();
            state.epoch = next.epoch;
            state.revision = next.revision;
            this.versions.set(key, next.digest);
        } catch (error) {
            this.conflict(state, document, error.message);
            throw error;
        }
    }

    conflict(state, doc, reason) {
        state.conflict = reason;
        state.draft = doc.getText();
        this.output.appendLine(pathOf(doc.uri) + ' · ' + reason);
        vscode.window.showWarningMessage('ExpertDataCode: ' + reason, 'Copy draft').then(action => {
            if (action) return vscode.env.clipboard.writeText(state.draft);
        });
    }

    async tick() {
        const folders = (vscode.workspace.workspaceFolders || []).filter(folder => folder.uri.scheme === scheme);
        const sharedDocuments = vscode.window.visibleTextEditors.map(editor => editor.document)
            .filter(doc => doc.uri.scheme === scheme).slice(0, 4);
        if ((!folders.length && !sharedDocuments.length) || this.pending) return;
        this.pending = true;
        try {
            if (Date.now() - this.lastStatus >= 1500 || !this.status) {
                const status = await rpc('status');
                this.lastStatus = Date.now();
                const previous = this.status;
                this.status = status;
                if (!previous || previous.tree !== status.tree || previous.workspace !== status.workspace) {
                    for (const folder of folders) this.changed(folder.uri);
                    for (const uri of this.directories.values()) {
                        if (uri.authority === status.workspace && pathOf(uri)) this.changed(uri);
                    }
                }
            }
            const docs = sharedDocuments.filter(doc => doc.uri.authority === this.status.workspace);
            if (!this.status.rights.includes('VIEW')
                || (!docs.length && !folders.some(folder => folder.uri.authority === this.status.workspace))) {
                this.roster = [];
                this.decorate();
                return;
            }
            for (const doc of docs) {
                await this.sync(doc).catch(error => { this.lastError = error.message; });
            }
            if (Date.now() - this.lastPresence > 500) {
                const editor = vscode.window.activeTextEditor;
                const state = editor?.document.uri.scheme === scheme ? this.documents.get(editor.document.uri.toString()) : undefined;
                const live = state && state.text === editor.document.getText();
                this.roster = await rpc('presence', {
                    workspace: this.status.workspace,
                    path: live ? pathOf(editor.document.uri) : '',
                    revision: live ? state.revision : -1,
                    anchor: live ? editor.document.offsetAt(editor.selection.anchor) : -1,
                    active: live ? editor.document.offsetAt(editor.selection.active) : -1
                });
                this.lastPresence = Date.now();
            }
            this.decorate();
        } catch {
            this.status = undefined;
            this.roster = [];
            this.decorate();
        } finally {
            this.pending = false;
        }
    }

    decorate() {
        for (const editor of vscode.window.visibleTextEditors) {
            if (editor.document.uri.scheme !== scheme) continue;
            const doc = editor.document;
            const info = this.documents.get(doc.uri.toString());
            const decorations = this.roster.filter(user => user.id !== this.status?.player
                && user.path === pathOf(doc.uri) && user.revision === info?.revision && user.active >= 0 && user.anchor >= 0)
                .flatMap(user => {
                    const start = doc.positionAt(user.anchor);
                    const end = doc.positionAt(user.active);
                    return [
                        { range: new vscode.Range(start, end), hoverMessage: user.name },
                        { range: new vscode.Range(end, end), renderOptions: {
                            after: { contentText: '│ ' + user.name, color: '#ffa447', fontWeight: 'bold' }
                        } }
                    ];
                });
            editor.setDecorations(this.decoration, decorations);
        }
    }
}

module.exports = { SharedFiles, rpc, scheme, pathOf };
