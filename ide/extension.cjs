'use strict';

const fs = require('node:fs/promises');
const path = require('node:path');
const vscode = require('vscode');
const { SharedFiles, rpc, scheme, pathOf } = require('./workspace.cjs');
const profile = require('./profile.cjs');
const { registerTour } = require('./getting-started.cjs');

const packKinds = ['datapacks', 'resourcepacks'];
const packId = /^[a-z0-9_][a-z0-9_-]{0,59}$/;
const rights = ['VIEW', 'EDIT', 'CREATE', 'DELETE', 'APPLY', 'COMMAND', 'LOGS', 'MANAGE'];
const basicCommands = 'advancement attribute clear damage data datapack effect enchant execute fill function give item kill locate loot particle playsound recipe return say schedule scoreboard setblock summon tag tellraw time title tp weather'.split(' ');

async function activate(context) {
    const subscriptions = context.subscriptions;
    const output = vscode.window.createOutputChannel('Minecraft');
    const config = vscode.workspace.getConfiguration();
    for (const [key, value] of Object.entries({
        'window.menuBarVisibility': 'visible', 'workbench.colorTheme': 'Dark Modern',
        'window.autoDetectColorScheme': false, 'files.autoSave': 'off'
    })) {
        if (config.inspect(key)?.globalValue === undefined) {
            try { await config.update(key, value, vscode.ConfigurationTarget.Global); }
            catch (error) { output.appendLine('Could not set ' + key + ': ' + error.message); }
        }
    }
    const diagnostics = vscode.languages.createDiagnosticCollection('Minecraft runtime');
    const files = new SharedFiles(output, subscriptions);
    const auto = new Map();
    const validations = new Map();
    const parser = vscode.languages.createDiagnosticCollection('Minecraft commands');
    const emitted = new Map();
    const status = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left, 5);
    status.text = '$(game) ExpertDataCode';
    status.tooltip = 'Open shared Minecraft workspace';
    status.command = 'expertdata.openShared';
    status.show();
    subscriptions.push(output, diagnostics, parser, status, {
        dispose: () => { auto.forEach(clearTimeout); validations.forEach(clearTimeout); }
    });

    const command = (name, run) => subscriptions.push(vscode.commands.registerCommand('expertdata.' + name, async () => {
        try {
            return await run();
        } catch (error) {
            output.appendLine(error.message);
            vscode.window.showErrorMessage('ExpertDataCode: ' + error.message);
        }
    }));

    const localUri = () => vscode.Uri.file(process.env.EXPERTDATA_LOCAL_ROOT);
    const game = await rpc('status', { local: true }).catch(() => undefined);
    const worldRoot = game?.worldRoot;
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
                const result = await rpc(op, target.world ? { name: id } : target);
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

    command('openShared', async () => {
        const available = await rpc('status');
        if (!available.rights.includes('VIEW')) {
            const answer = await vscode.window.showWarningMessage('This world has not granted you access.', 'Request access');
            if (answer) await vscode.commands.executeCommand('expertdata.request');
            return;
        }
        const existing = vscode.workspace.workspaceFolders || [];
        const uri = vscode.Uri.from({ scheme, authority: available.workspace, path: '/' });
        if (existing.some(folder => folder.uri.toString() === uri.toString())) return;
        const previous = existing.find(folder => folder.uri.scheme === scheme);
        if (!vscode.workspace.updateWorkspaceFolders(previous?.index ?? existing.length, previous ? 1 : 0,
            { uri, name: 'Minecraft · Shared' })) {
            throw new Error('Code-OSS could not add the shared workspace folder');
        }
        files.status = available;
    });

    command('openSharedFile', async () => {
        const status = await rpc('status');
        if (!status.rights.includes('VIEW')) throw new Error('You need VIEW access for this world');
        const entered = await vscode.window.showInputBox({
            title: 'Open Shared File', prompt: 'Enter the file path starting with datapacks/ or resourcepacks/',
            validateInput: value => /^(datapacks|resourcepacks)(\/[a-z0-9_][a-z0-9_.-]*){2,}$/.test(value)
                && value.split('/').every(part => !part.endsWith('.')) ? undefined : 'Enter a pack file path'
        });
        if (!entered) return;
        const file = vscode.Uri.from({ scheme, authority: status.workspace, path: '/' + entered });
        files.status = status;
        await vscode.window.showTextDocument(file);
    });

    command('searchShared', async () => {
        const status = await rpc('status');
        const query = await vscode.window.showInputBox({ title: 'Search shared packs',
            validateInput: value => value.length > 160 ? 'Use up to 160 characters' : undefined });
        if (!query?.trim()) return;
        const results = await rpc('search', { workspace: status.workspace, query });
        if (!results.length) return vscode.window.showInformationMessage('No matches in shared packs');
        const result = await vscode.window.showQuickPick(results.map(match => ({
            label: match.preview, description: match.path + ':' + (match.line + 1), match
        })), { title: 'Matches in shared packs', matchOnDescription: true });
        if (!result) return;
        const { path, line, start, end } = result.match;
        const uri = vscode.Uri.from({ scheme, authority: status.workspace, path: '/' + path });
        files.status = status;
        await vscode.window.showTextDocument(uri, { selection: new vscode.Range(line, start, line, end) });
    });

    command('request', async () => {
        await rpc('request');
        vscode.window.showInformationMessage('Editing access requested. The owner can approve it in Minecraft or the Workbench.');
    });

    async function manageAccess(add) {
        const requests = await rpc('requests');
        const grants = await rpc('access');
        const online = new Map((await rpc('players')).map(player => [player.id, player.name]));
        const ids = add ? [...online.keys()] : Object.keys({ ...grants, ...requests });
        const options = ids.map(id => ({
            label: online.get(id) || requests[id] || files.roster.find(user => user.id === id)?.name || id,
            description: requests[id] ? 'Pending request' : grants[id]?.join(', ') || 'Online', id
        }));
        options.push({ label: 'Add a player by UUID', description: 'Manage rights for an offline player' });
        const selected = await vscode.window.showQuickPick(options, { title: add ? 'Add a Minecraft developer' : 'Manage Minecraft developer access' });
        if (!selected) return;
        const target = selected.id || await vscode.window.showInputBox({ title: 'Player UUID',
            validateInput: value => /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(value) ? undefined : 'Enter a player UUID with hyphens' });
        if (!target) return;
        const action = add ? 'Set rights' : await vscode.window.showQuickPick(['Set rights', 'Revoke all', 'Deny request'], { title: selected.label });
        if (!action) return;
        if (action === 'Deny request') {
            await rpc('deny', { target });
            return;
        }
        const chosen = action === 'Revoke all' ? [] : await vscode.window.showQuickPick(rights.map(label => ({
            label, picked: (grants[target] || ['VIEW', 'EDIT', 'CREATE']).includes(label)
        })), { canPickMany: true, title: 'Permissions for ' + selected.label });
        if (!chosen) return;
        await rpc('grant', { target, rights: chosen.map(choice => choice.label) });
        vscode.window.showInformationMessage('Minecraft workspace permissions updated');
    }
    command('addDeveloper', () => manageAccess(true));
    command('access', () => manageAccess(false));

    command('participants', async () => {
        const select = await vscode.window.showQuickPick(files.roster.map(user => ({
            label: user.name, description: user.path || 'No active file', user
        })), { title: 'Active Minecraft developers' });
        if (!select?.user.path || !files.status) return;
        await vscode.window.showTextDocument(vscode.Uri.from({ scheme, authority: files.status.workspace, path: '/' + select.user.path }));
    });

    command('create', async () => {
        const target = await packDestination('New pack ID');
        if (!target) return;
        await rpc(target.world ? 'worldCreate' : 'create', target.world ? { path: target.path } : target);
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
        await rpc(target.world ? 'worldImport' : 'import', target.world ? { path: target.path, data } : { ...target, data });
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
        const data = await rpc(target.world ? 'worldExport' : 'export', target.world ? { name: target.name } : target);
        await vscode.workspace.fs.writeFile(uri, Buffer.from(data, 'base64'));
    });

    command('apply', async () => { const target = await choosePack(); if (target) await apply(target, false); });
    command('rollback', async () => { const target = await choosePack(); if (target) await apply(target, true); });
    command('logs', async () => {
        const local = await rpc('clientLogs', { local: true });
        output.appendLine('Minecraft client · resource reload and loader diagnostics');
        for (const row of local) output.appendLine('[' + row.level + '] ' + row.text);
        try {
            const server = await rpc('logs');
            output.appendLine('Minecraft server · data reload and loader diagnostics');
            for (const row of server) output.appendLine('[' + row.level + '] ' + row.text);
        } catch (error) {
            output.appendLine(error.message);
        }
        output.show(true);
    });
    command('runCommand', async () => {
        const input = await vscode.window.showInputBox({ title: 'Run a Minecraft command', prompt: 'Uses your player permissions' });
        if (!input) return;
        const rows = await rpc('command', { command: input });
        output.appendLine('> ' + input);
        for (const row of rows) output.appendLine(row);
        output.show(true);
    });
    command('profile', () => profile.run(vscode, output));
    command('vsix', async () => {
        const choice = await vscode.window.showOpenDialog({ defaultUri: localUri(), filters: { 'VS Code extension': ['vsix'] } });
        if (choice?.length) await vscode.commands.executeCommand('workbench.extensions.installExtension', choice[0]);
    });

    const collaborationActions = [
        ['openShared', 'Open shared packs', 'folder-opened'],
        ['searchShared', 'Search shared packs', 'search'],
        ['addDeveloper', 'Add developer', 'person-add'],
        ['access', 'Requests and permissions', 'shield'],
        ['request', 'Request edit access', 'key'],
        ['participants', 'Active developers', 'organization'],
        ['profile', 'Import VS Code profile', 'settings-gear'],
        ['tour', game?.language === 'ru_ru' ? 'Показать обучение' : 'Getting started', 'book']
    ];
    subscriptions.push(vscode.window.registerTreeDataProvider('expertdata.collaboration', {
        getChildren: () => collaborationActions.map(([id, title, icon]) => {
            const item = new vscode.TreeItem(title);
            item.id = id;
            item.iconPath = new vscode.ThemeIcon(icon);
            item.command = { command: 'expertdata.' + id, title };
            return item;
        }),
        getTreeItem: item => item
    }));

    subscriptions.push(vscode.workspace.onDidSaveTextDocument(doc => {
        validate(doc);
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

    function validate(doc) {
        if (doc.languageId !== 'mcfunction' || !activePack(doc.uri) || doc.getText().length > 64 * 1024) return;
        const key = doc.uri.toString();
        clearTimeout(validations.get(key));
        validations.set(key, setTimeout(async () => {
            validations.delete(key);
            const version = doc.version;
            try {
                const note = await rpc('validateFunction', { text: doc.getText() });
                if (doc.isClosed || doc.version !== version) return;
                if (!note.error) { parser.delete(doc.uri); return; }
                const line = Math.min(doc.lineCount - 1, Math.max(0,
                    Number(/(?:line|position)\s+(\d+)/i.exec(note.error)?.[1] || 1) - 1));
                const d = new vscode.Diagnostic(doc.lineAt(line).range, note.error, vscode.DiagnosticSeverity.Error);
                d.source = 'Minecraft 1.21.11';
                parser.set(doc.uri, [d]);
            } catch {
                parser.delete(doc.uri);
            }
        }, 700));
    }

    subscriptions.push(vscode.workspace.onDidOpenTextDocument(validate),
        vscode.workspace.onDidChangeTextDocument(event => { if (event.contentChanges.length) validate(event.document); }),
        vscode.workspace.onDidCloseTextDocument(doc => {
            clearTimeout(validations.get(doc.uri.toString()));
            validations.delete(doc.uri.toString());
            parser.delete(doc.uri);
        }));

    subscriptions.push(vscode.languages.registerCompletionItemProvider({ language: 'mcfunction' }, {
        async provideCompletionItems(doc, position) {
            const prefix = doc.lineAt(position.line).text.slice(0, position.character);
            if (/^\s*#/.test(prefix)) return;
            const trimmed = prefix.replace(/^\s*\$?\s*/, '');
            const shift = prefix.length - trimmed.length;
            try {
                const suggestions = await rpc('suggest', { line: trimmed });
                if (suggestions.length) return suggestions.map(suggestion => {
                    const item = new vscode.CompletionItem(suggestion.text, vscode.CompletionItemKind.Value);
                    item.range = new vscode.Range(position.line, suggestion.start + shift, position.line, suggestion.end + shift);
                    item.detail = suggestion.description;
                    return item;
                });
            } catch {
                // Offline editing still offers the command roots.
            }
            if (!/^\s*\$?[a-z_]*$/.test(prefix) && !/\brun [a-z_]*$/.test(prefix)) return;
            return basicCommands.map(name => new vscode.CompletionItem(name, vscode.CompletionItemKind.Keyword));
        }
    }, ' ', ':'));
    subscriptions.push(vscode.languages.registerDefinitionProvider({ language: 'mcfunction' }, {
        async provideDefinition(doc, position) {
            const range = doc.getWordRangeAtPosition(position, /[a-z0-9_.-]+:[a-z0-9_./-]+/);
            if (!range) return;
            const line = doc.lineAt(position.line).text;
            if (!/function\s+$/.test(line.slice(0, range.start.character))) return;
            const [namespace, name] = doc.getText(range).split(':');
            const found = [];
            for (const folder of roots()) {
                const datapacks = isWorldFolder(folder) ? folder.uri : vscode.Uri.joinPath(folder.uri, 'datapacks');
                const candidates = await vscode.workspace.fs.readDirectory(datapacks).catch(() => []);
                for (const [id, type] of candidates) {
                    if (type !== vscode.FileType.Directory) continue;
                    const target = vscode.Uri.joinPath(datapacks, id, 'data', namespace, 'function', name + '.mcfunction');
                    if (await vscode.workspace.fs.stat(target).catch(() => undefined)) {
                        found.push(new vscode.Location(target, new vscode.Position(0, 0)));
                    }
                }
            }
            return found;
        }
    }));
    subscriptions.push(vscode.languages.registerReferenceProvider({ language: 'mcfunction' }, {
        async provideReferences(doc, position, options, cancellation) {
            const word = doc.getWordRangeAtPosition(position, /[a-z0-9_.-]+:[a-z0-9_./-]+/);
            const declaration = /(?:^|\/)data\/([a-z0-9_.-]+)\/function\/([a-z0-9_./-]+)\.mcfunction$/.exec(doc.uri.path);
            const id = word ? doc.getText(word) : declaration ? declaration[1] + ':' + declaration[2] : undefined;
            if (!id || cancellation.isCancellationRequested) return;
            const found = [];
            for (const folder of roots()) {
                if (isWorldFolder(folder)) {
                    const candidates = await vscode.workspace.findFiles(new vscode.RelativePattern(folder, '**/*.mcfunction'), undefined, 1000, cancellation);
                    const matcher = new RegExp('\\bfunction\\s+(' + id.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + ')(?![a-z0-9_./-])', 'g');
                    for (const uri of candidates) {
                        if (cancellation.isCancellationRequested || found.length >= 250) break;
                        const info = await vscode.workspace.fs.stat(uri).catch(() => undefined);
                        if (!info || info.size > 64 * 1024) continue;
                        const contents = await vscode.workspace.fs.readFile(uri).catch(() => undefined);
                        if (!contents) continue;
                        const lines = Buffer.from(contents).toString('utf8').split(/\r?\n/);
                        for (const [line, text] of lines.entries()) {
                            if (text.trimStart().startsWith('#')) continue;
                            for (const match of text.matchAll(matcher)) {
                                const end = match.index + match[0].length;
                                found.push(new vscode.Location(uri, new vscode.Range(line, end - id.length, line, end)));
                                if (found.length >= 250) break;
                            }
                            if (found.length >= 250) break;
                        }
                    }
                    continue;
                }
                const local = folder.uri.scheme !== scheme;
                const matches = await rpc('references', { id, local, workspace: local ? undefined : folder.uri.authority }).catch(() => []);
                for (const match of matches) {
                    const uri = vscode.Uri.joinPath(folder.uri, match.path);
                    found.push(new vscode.Location(uri, new vscode.Range(match.line, match.start, match.line, match.end)));
                }
            }
            if (options.includeDeclaration && declaration) found.push(new vscode.Location(doc.uri, new vscode.Position(0, 0)));
            return found;
        }
    }));
    registerTour(vscode, context, game?.language, output);
}

module.exports = { activate };
