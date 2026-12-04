'use strict';

const vscode = require('vscode');
const { rpc, scheme } = require('./workspace.cjs');

const rights = ['VIEW', 'EDIT', 'CREATE', 'DELETE', 'APPLY', 'COMMAND', 'LOGS', 'MANAGE'];

function registerCollaboration(command, subscriptions, files, language) {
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

    const collaborationActions = [
        ['openShared', 'Open shared packs', 'folder-opened'],
        ['searchShared', 'Search shared packs', 'search'],
        ['addDeveloper', 'Add developer', 'person-add'],
        ['access', 'Requests and permissions', 'shield'],
        ['request', 'Request edit access', 'key'],
        ['participants', 'Active developers', 'organization'],
        ['profile', 'Import VS Code profile', 'settings-gear'],
        ['tour', language === 'ru_ru' ? 'Показать обучение' : 'Getting started', 'book']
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
}

module.exports = { registerCollaboration };
