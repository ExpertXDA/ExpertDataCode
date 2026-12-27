'use strict';

const path = require('node:path');
const vscode = require('vscode');
const { rpc, scheme, pathOf } = require('./workspace.cjs');

const packKinds = ['datapacks', 'resourcepacks'];
const packId = /^[a-z0-9_][a-z0-9_-]{0,59}$/;

function registerPackCommands(command, subscriptions, output, files, worldRoot, worldId) {
    const auto = new Map();
    const applying = new Set();
    const emitted = new Map();
    const diagnostics = vscode.languages.createDiagnosticCollection('Minecraft runtime');
    subscriptions.push(diagnostics, { dispose: () => auto.forEach(clearTimeout) });

    const localUri = () => vscode.Uri.file(process.env.EXPERTDATA_LOCAL_ROOT);
    const worldUri = worldRoot && vscode.Uri.file(path.dirname(worldRoot));

    function isWorldFolder(folder) {
        return worldRoot && folder.uri.scheme !== scheme && path.relative(worldRoot, folder.uri.fsPath) === '';
    }

    function roots() {
        return (vscode.workspace.workspaceFolders || []).filter(folder => folder.uri.scheme === scheme
            || isWorldFolder(folder)
            || (process.env.EXPERTDATA_LOCAL_ROOT && path.resolve(folder.uri.fsPath) === path.resolve(process.env.EXPERTDATA_LOCAL_ROOT)));
    }

    async function scope() {
        const folders = roots();
        const shared = folders.find(folder => folder.uri.scheme === scheme);
        const choices = [];
        if (folders.some(isWorldFolder)) choices.push({ label: 'Current world · datapacks', local: true, world: true, root: worldUri });
        choices.push({ label: 'Local pack drafts', local: true, root: localUri() });
        if (shared) choices.push({ label: 'Shared Minecraft workspace', local: false, root: shared.uri, workspace: shared.uri.authority });
        if (choices.length === 1) return choices[0];
        return vscode.window.showQuickPick(choices, { title: 'Choose a workspace' });
    }

    function activePack(uri) {
        if (!uri || !process.env.EXPERTDATA_LOCAL_ROOT) return undefined;
        const local = uri.scheme !== scheme;
        if (local && uri.scheme !== 'file' && uri.scheme !== 'vscode-remote') return undefined;
        if (local && worldRoot) {
            const relative = path.relative(worldRoot, uri.fsPath);
            const [name, firstFile] = relative.split(path.sep);
            if (!path.isAbsolute(relative) && name && name !== '..' && firstFile) {
                return { local: true, world: true, root: worldUri, path: 'datapacks/' + name, name, kind: 'datapacks' };
            }
        }
        const relative = local ? path.relative(process.env.EXPERTDATA_LOCAL_ROOT, uri.fsPath).split(path.sep).join('/') : pathOf(uri);
        const [kind, id] = relative.split('/');
        if (!packKinds.includes(kind) || !packId.test(id || '')) return undefined;
        const root = local ? localUri() : uri.with({ path: '/' });
        return { local, root, workspace: local ? undefined : uri.authority, path: kind + '/' + id, kind };
    }

    async function choosePack() {
        const active = activePack(vscode.window.activeTextEditor?.document.uri);
        if (active) return active;
        const target = await scope();
        if (!target) return;
        const results = [];
        for (const kind of target.world ? ['datapacks'] : packKinds) {
            const entries = target.world
                ? (await vscode.workspace.fs.readDirectory(vscode.Uri.file(worldRoot))).filter(([, type]) => type === vscode.FileType.Directory)
                    .map(([name]) => ({ name, directory: true }))
                : await rpc('list', { ...target, path: kind });
            results.push(...entries.filter(entry => entry.directory).map(entry => ({
                label: entry.name, description: kind, ...target, path: kind + '/' + entry.name, kind, name: entry.name
            })));
        }
        return vscode.window.showQuickPick(results, { title: 'Choose a pack' });
    }

    async function packDestination(title, suggestion = '') {
        const target = await scope();
        if (!target) return;
        const kind = target.world ? 'datapacks' : await vscode.window.showQuickPick(packKinds, { title: 'Pack type' });
        if (!kind) return;
        const id = await vscode.window.showInputBox({
            title, value: packId.test(suggestion) ? suggestion : '',
            validateInput: value => packId.test(value) ? undefined : 'Use a lowercase pack ID with letters, digits, _ or -'
        });
        if (!id) return;
        return { ...target, kind, path: kind + '/' + id };
    }

    async function revealPack(target) {
        if (!target.local) files.changed(vscode.Uri.joinPath(target.root, target.kind));
        const metadata = vscode.Uri.joinPath(target.root, target.path, 'pack.mcmeta');
        await vscode.window.showTextDocument(metadata);
    }

    async function apply(target, rollback, quiet = false) {
        const key = vscode.Uri.joinPath(target.root, target.path).toString();
        if (applying.has(key)) return;
        applying.add(key);
        try {
            await deploy(target, rollback, quiet);
        } finally {
            applying.delete(key);
        }
    }

    async function deploy(target, rollback, quiet) {
        const data = target.kind === 'datapacks';
        const id = target.path.split('/')[1];
        const key = vscode.Uri.joinPath(target.root, target.path).toString();
        if (!rollback) {
            const open = vscode.workspace.textDocuments.filter(doc => {
                const pack = doc.isDirty && activePack(doc.uri);
                return pack && vscode.Uri.joinPath(pack.root, pack.path).toString() === key;
            });
            for (const doc of open) if (!await doc.save()) throw new Error('Some edits could not be saved');
        }
        const previous = emitted.get(key);
        if (previous) diagnostics.delete(previous);
        try {
            await vscode.window.withProgress({
                location: vscode.ProgressLocation.Notification,
                title: (rollback ? 'Restoring ' : 'Applying ') + id + ' in Minecraft'
            }, async () => {
                const op = target.world ? (rollback ? 'worldRollback' : 'worldApply')
                    : data ? (rollback ? 'rollback' : 'apply') : (rollback ? 'previewRollback' : 'preview');
                const result = await rpc(op, target.world ? { workspace: worldId, name: id } : target);
                for (const line of result.logs || []) output.appendLine('[' + line.level + '] ' + line.text);
            });
        } catch (error) {
            addDiagnostic(target, error.message);
            throw error;
        }
        if (!quiet) vscode.window.showInformationMessage(id + (rollback ? ' restored in Minecraft' : ' applied in Minecraft'));
    }

    function addDiagnostic(target, text) {
        const match = /((?:data|assets)\/[^:\r\n]+?\.(?:json|mcmeta|mcfunction))\s*:\s*([\s\S]*)/.exec(text);
        const line = Math.max(0, Number(/(?:line|position)\s+(\d+)/i.exec(match?.[2] || text)?.[1] || 1) - 1);
        const uri = vscode.Uri.joinPath(target.root, target.path, match?.[1] || 'pack.mcmeta');
        const item = new vscode.Diagnostic(new vscode.Range(line, 0, line, 1), match?.[2] || text, vscode.DiagnosticSeverity.Error);
        item.source = 'Minecraft';
        diagnostics.set(uri, [item]);
        emitted.set(vscode.Uri.joinPath(target.root, target.path).toString(), uri);
    }

    command('create', async () => {
        const target = await packDestination('New pack ID');
        if (!target) return;
        await rpc(target.world ? 'worldCreate' : 'create', target.world ? { workspace: worldId, path: target.path } : target);
        await revealPack(target);
    });

    command('import', async () => {
        const result = await vscode.window.showOpenDialog({ canSelectMany: false, filters: { 'ZIP archive': ['zip'] },
            defaultUri: localUri(), openLabel: 'Import ZIP' });
        if (!result?.length) return;
        const target = await packDestination('Imported pack ID', path.basename(result[0].path, '.zip').toLowerCase());
        if (!target) return;
        const { size } = await vscode.workspace.fs.stat(result[0]);
        if (size > 16 * 1024 * 1024) throw new Error('ZIP exceeds 16 MiB');
        const content = await vscode.workspace.fs.readFile(result[0]);
        const data = Buffer.from(content).toString('base64');
        await rpc(target.world ? 'worldImport' : 'import', target.world ? { workspace: worldId, path: target.path, data } : { ...target, data });
        await revealPack(target);
    });

    command('importFile', async () => {
        const target = await choosePack();
        if (!target) return;
        const picked = await vscode.window.showOpenDialog({ defaultUri: localUri(), openLabel: 'Choose a local file' });
        if (!picked?.length) return;
        const destination = await vscode.window.showInputBox({ title: 'Destination inside ' + target.path,
            prompt: 'Enter the pack-relative path, including any folders', value: path.basename(picked[0].path).toLowerCase(),
            validateInput: text => /^(?:[a-z0-9_][a-z0-9_.-]*\/)*[a-z0-9_][a-z0-9_.-]*$/.test(text)
                && text.split('/').every(part => !part.endsWith('.')) ? undefined : 'Use a pack-relative lowercase path' });
        if (!destination) return;
        const metadata = await vscode.workspace.fs.stat(picked[0]);
        if (metadata.size > 4 * 1024 * 1024) throw new Error('File exceeds 4 MiB');
        const source = await vscode.workspace.fs.readFile(picked[0]);
        const uri = vscode.Uri.joinPath(target.root, target.path, destination);
        await vscode.workspace.fs.createDirectory(vscode.Uri.joinPath(uri, '..'));
        if (target.local) {
            await vscode.workspace.fs.copy(picked[0], uri, { overwrite: false });
        } else {
            await files.writeFile(uri, source, { create: true, overwrite: false });
        }
        vscode.window.showInformationMessage(destination + ' imported');
    });

    command('export', async () => {
        const target = await choosePack();
        if (!target) return;
        const filename = target.path.split('/')[1] + '.zip';
        const uri = await vscode.window.showSaveDialog({
            defaultUri: vscode.Uri.joinPath(localUri(), '..', filename), filters: { 'ZIP archive': ['zip'] }
        });
        if (!uri) return;
        const data = await rpc(target.world ? 'worldExport' : 'export', target.world ? { workspace: worldId, name: target.name } : target);
        await vscode.workspace.fs.writeFile(uri, Buffer.from(data, 'base64'));
    });

    command('apply', async () => { const target = await choosePack(); if (target) await apply(target, false); });
    command('rollback', async () => { const target = await choosePack(); if (target) await apply(target, true); });
    subscriptions.push(vscode.workspace.onDidSaveTextDocument(doc => {
        const mode = vscode.workspace.getConfiguration('expertdata').get('autoApply');
        const target = activePack(doc.uri);
        if (!target?.local || mode === 'off' || (mode === 'resources' && target.kind !== 'resourcepacks')) return;
        const key = vscode.Uri.joinPath(target.root, target.path).toString();
        clearTimeout(auto.get(key));
        auto.set(key, setTimeout(async () => {
            auto.delete(key);
            try { await apply(target, false, true); }
            catch (error) { output.appendLine('Auto apply · ' + error.message); }
        }, 1200));
    }));

    return { activePack, roots, isWorldFolder };
}

module.exports = { registerPackCommands };
