'use strict';

const fs = require('node:fs/promises');
const vscode = require('vscode');
const { compose, reconcile } = require('./collaboration.cjs');

const scheme = 'expertdata';
const liveText = /\.(mcfunction|json|mcmeta|txt|lang|fsh|vsh|glsl|properties)$/;
const pathOf = uri => uri.path.replace(/^\/+/, '');

let requestQueue = Promise.resolve();

function rpc(op, fields = {}) {
    // The Minecraft transport processes one operation at a time. Queue Explorer's
    // parallel stat/list requests before they consume slots in the loopback bridge.
    if (fields.local && ['status', 'clientLogs', 'editorPointer'].includes(op)) return sendRequest(op, fields);
    const result = requestQueue.then(() => sendRequest(op, fields));
    requestQueue = result.catch(() => undefined);
    return result;
}

async function sendRequest(op, fields) {
    if (!process.env.EXPERTDATA_ENDPOINT) throw new Error('Open the Workbench from Minecraft');
    const config = JSON.parse(await fs.readFile(process.env.EXPERTDATA_ENDPOINT, 'utf8'));
    const address = new URL(config.url);
    if (address.protocol !== 'http:' || address.hostname !== '127.0.0.1' || address.pathname !== '/api') {
        throw new Error('Invalid Minecraft bridge address');
    }
    const options = {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + config.token, 'Content-Type': 'application/json' },
        body: JSON.stringify({ op, ...fields }),
        signal: ['apply', 'rollback', 'worldApply', 'worldRollback'].includes(op) ? undefined : AbortSignal.timeout(110_000),
        redirect: 'error'
    };
    let response = await fetch(address, options);
    for (let delay = 50; response.status === 429 && delay <= 400; delay *= 2) {
        await response.body?.cancel();
        await new Promise(resolve => setTimeout(resolve, delay));
        response = await fetch(address, options);
    }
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
        this.peers = new Map();
        this.participants = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left, 4);
        this.participants.command = 'expertdata.participants';
        subscriptions.push(this.events, this.participants,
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
                    state.lastTyped = Date.now();
                }
                this.kick();
            }),
            vscode.window.onDidChangeTextEditorSelection(event => {
                if (event.textEditor.document.uri.scheme === scheme) this.kick();
            })
        );
        this.interval = setInterval(() => this.tick(), 350);
        subscriptions.push({ dispose: () => { clearInterval(this.interval); clearTimeout(this.scheduled); this.clearPeers(); } });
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
            size: file.size,
            ctime: file.modified,
            // Live patches already update the server file before Ctrl+S. The
            // document epoch, revision and digest guard these saves.
            mtime: !file.directory && liveText.test(uri.path) ? 0 : file.modified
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
        const path = pathOf(uri);
        if (!/^(datapacks|resourcepacks)\/[^/]+\/.+/.test(path)) {
            throw vscode.FileSystemError.NoPermissions('Create a pack folder first, then create the file inside it');
        }
        const digest = this.versions.get(key);
        if (digest && !options.overwrite) throw vscode.FileSystemError.FileExists(uri);
        if (!digest && !options.create) throw vscode.FileSystemError.FileNotFound(uri);
        const result = await this.call('write', uri, {
            digest, createOnly: !options.overwrite, data: Buffer.from(bytes).toString('base64')
        });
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
        const from = { epoch: state.epoch, revision: state.revision, updates: true };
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
            const merged = reconcile(mine, typed, incoming, next.updates, state.edits);
            if (merged.display.length) {
                const edit = new vscode.WorkspaceEdit();
                edit.set(document.uri, merged.display.map(change => vscode.TextEdit.replace(
                    new vscode.Range(document.positionAt(change.offset), document.positionAt(change.offset + change.removed)),
                    change.inserted)));
                this.applying.set(key, merged.text);
                try {
                    if (!await vscode.workspace.applyEdit(edit) || document.getText() !== merged.text) {
                        throw new Error('The buffer changed during synchronization');
                    }
                } finally {
                    this.applying.delete(key);
                }
            }
            state.base = undefined;
            state.text = incoming;
            state.draft = merged.text;
            state.edits = merged.pending;
            if (merged.pending.length) this.kick();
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
                const live = state && editor.document.uri.authority === this.status.workspace
                    && state.text === editor.document.getText();
                const sample = live ? await rpc('editorPointer', { local: true }).catch(() => null) : null;
                const current = live && sample?.visible && editor === vscode.window.activeTextEditor
                    && state.text === editor.document.getText();
                const pointer = current ? this.pointerOffset(editor.document, sample.point) : -1;
                this.roster = await rpc('presence', {
                    workspace: this.status.workspace,
                    path: current ? pathOf(editor.document.uri) : '',
                    epoch: current ? state.epoch : '',
                    revision: current ? state.revision : -1,
                    anchor: current ? editor.document.offsetAt(editor.selection.anchor) : -1,
                    active: current ? editor.document.offsetAt(editor.selection.active) : -1,
                    pointer,
                    typing: current && Date.now() - (state.lastTyped ?? 0) < 1400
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

    pointerOffset(doc, sample) {
        if (!sample || !Number.isInteger(sample.line) || sample.line < 0 || sample.line >= doc.lineCount
            || !Number.isInteger(sample.column) || sample.column < 0
            || vscode.Uri.parse(sample.uri).toString() !== doc.uri.toString()) return -1;
        const line = doc.lineAt(sample.line);
        if (sample.text !== line.text.replaceAll('\u00a0', ' ') || sample.column > line.text.length) return -1;
        return doc.offsetAt(new vscode.Position(sample.line, sample.column));
    }

    clearPeers() {
        for (const peer of this.peers.values()) peer.decoration.dispose();
        this.peers.clear();
    }

    decorate() {
        const roster = this.roster.filter(user => user.id !== this.status?.player);
        for (const [id, peer] of this.peers) {
            if (roster.some(user => user.id === id)) continue;
            peer.decoration.dispose();
            this.peers.delete(id);
        }
        this.participants.text = `$(organization) ${roster.length}`;
        this.participants.tooltip = roster.map(user => user.name + (user.path ? ' · ' + user.path : '')).join('\n');
        if (roster.length) this.participants.show();
        else this.participants.hide();
        for (const user of roster) {
            let peer = this.peers.get(user.id);
            if (!peer) {
                const colors = ['#76dbad', '#83baff', '#f8ae70', '#e7a2eb', '#f4d276', '#76dae8'];
                const slot = [...user.id].reduce((hash, char) => (Math.imul(hash, 31) + char.charCodeAt(0)) >>> 0, 0);
                const color = colors[slot % colors.length];
                peer = { color, decoration: vscode.window.createTextEditorDecorationType({
                    backgroundColor: color + '35',
                    rangeBehavior: vscode.DecorationRangeBehavior.OpenOpen,
                    overviewRulerColor: color,
                    overviewRulerLane: vscode.OverviewRulerLane.Right
                }) };
                this.peers.set(user.id, peer);
            }
            for (const editor of vscode.window.visibleTextEditors) {
                const doc = editor.document;
                if (doc.uri.scheme !== scheme) continue;
                const info = this.documents.get(doc.uri.toString());
                const decorations = [];
                if (doc.uri.authority === this.status?.workspace && user.path === pathOf(doc.uri)
                    && user.revision === info?.revision && (!user.epoch || user.epoch === info?.epoch)) {
                    const localEdits = info.edits || [];
                    const position = offset => doc.positionAt(localEdits.reduce((current, edit) => {
                        if (offset < edit.offset) return current;
                        return current + edit.inserted.length - Math.min(edit.removed, offset - edit.offset);
                    }, offset));
                    if (user.anchor >= 0 && user.active >= 0) {
                        const start = position(user.anchor);
                        const end = position(user.active);
                        if (!start.isEqual(end)) decorations.push({ range: new vscode.Range(start, end), hoverMessage: user.name });
                        decorations.push(this.marker(end, '│ ' + user.name, peer.color));
                    }
                    if (user.pointer >= 0 && user.pointer !== user.active) {
                        decorations.push(this.marker(position(user.pointer), '↖ ' + user.name, peer.color));
                    }
                }
                editor.setDecorations(peer.decoration, decorations);
            }
        }
    }

    marker(position, label, color) {
        return {
            range: new vscode.Range(position, position),
            renderOptions: { after: { contentText: label, color: '#151821', backgroundColor: color, fontWeight: 'bold' } }
        };
    }
}

module.exports = { SharedFiles, rpc, scheme, pathOf };
