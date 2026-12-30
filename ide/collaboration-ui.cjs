'use strict';

const vscode = require('vscode');
const { rpc, scheme } = require('./workspace.cjs');

const rights = ['VIEW', 'EDIT', 'CREATE', 'DELETE', 'APPLY', 'COMMAND', 'LOGS', 'MANAGE'];

function registerCollaboration(command, subscriptions, files, language) {
    const ru = language === 'ru_ru';
    const t = (en, russian) => ru ? russian : en;
    async function openShared(interactive) {
        const status = await rpc('status');
        if (!interactive && (status.workspace === mounted || !status.rights.includes('VIEW'))) return;
        const available = status.rights.includes('VIEW')
            ? await rpc('mount', { workspace: status.workspace }).catch(error => {
                if (error.message !== 'Unknown workspace operation') throw error;
                return status;
            })
            : status;
        if (!available.rights.includes('VIEW')) {
            const answer = await vscode.window.showWarningMessage('This world has not granted you access.', 'Request access');
            if (answer) await vscode.commands.executeCommand('expertdata.request');
            return;
        }
        const existing = vscode.workspace.workspaceFolders || [];
        const uri = vscode.Uri.from({ scheme, authority: available.workspace, path: '/' });
        mounted = available.workspace;
        files.status = available;
        if (available.importWarnings?.length) {
            files.output.appendLine(available.importWarnings.join('\n'));
            vscode.window.showWarningMessage(t(
                'Some host packs exceed workspace limits or could not be imported. See Output → Minecraft.',
                'Часть паков хоста не удалось импортировать. Подробности в Output → Minecraft.'));
        }
        if (existing.some(folder => folder.uri.toString() === uri.toString())) {
            files.changed(uri);
            return;
        }
        const previous = existing.find(folder => folder.uri.scheme === scheme);
        if (!vscode.workspace.updateWorkspaceFolders(previous?.index ?? 0, previous ? 1 : 0,
            { uri, name: 'Minecraft · Shared' })) {
            throw new Error('Code-OSS could not add the shared workspace folder');
        }
    }
    let mounted;
    command('openShared', () => openShared(true));
    let checking = false;
    async function checkConnection() {
        if (checking) return;
        checking = true;
        try {
            const game = await rpc('status', { local: true });
            if (!game.connected) mounted = undefined;
            else if (!game.integrated) await openShared(false);
        } catch {
            // A server without ExpertDataCode has no shared workspace.
        } finally {
            checking = false;
        }
    }
    const timer = setInterval(checkConnection, 1800);
    subscriptions.push({ dispose: () => clearInterval(timer) });
    void checkConnection();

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

    command('newSharedFile', async () => {
        const status = await rpc('status');
        if (!status.rights.includes('CREATE')) throw new Error(t(
            'You need permission to create files in this world.', 'Нет права создавать файлы в этом мире.'));
        const groups = await Promise.all(['datapacks', 'resourcepacks'].map(async kind => {
            const entries = await rpc('list', { workspace: status.workspace, path: kind });
            return entries.filter(entry => entry.directory).map(entry => ({ label: kind + '/' + entry.name }));
        }));
        const pack = await vscode.window.showQuickPick(groups.flat(), {
            title: t('Choose a pack for the new file', 'Выбери пак для нового файла')
        });
        if (!pack) return;
        const path = await vscode.window.showInputBox({
            title: t('Path inside the pack', 'Путь внутри пака'),
            placeHolder: pack.label.startsWith('datapacks/') ? 'data/demo/function/hello.mcfunction' : 'assets/demo/lang/en_us.json',
            validateInput: value => value.split('/').every(part => /^[a-z0-9_][a-z0-9_.-]{0,79}$/.test(part)
                && !part.endsWith('.')) ? undefined : t('Use a lowercase path inside the pack', 'Введи путь строчными латинскими буквами')
        });
        if (!path) return;
        const relative = pack.label + '/' + path;
        await rpc('write', { workspace: status.workspace, path: relative, data: '', createOnly: true });
        const uri = vscode.Uri.from({ scheme, authority: status.workspace, path: '/' + relative });
        files.status = status;
        files.changed(uri, vscode.FileChangeType.Created);
        await vscode.window.showTextDocument(uri);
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

    command('addDeveloper', async () => {
        const status = await rpc('status');
        if (!status.rights.includes('MANAGE')) {
            const choice = await vscode.window.showInformationMessage(
                t('Ask the owner for access to this world.', 'Попроси владельца мира дать тебе доступ.'),
                t('Request access', 'Запросить доступ'));
            if (choice) await vscode.commands.executeCommand('expertdata.request');
            return;
        }
        const workspace = status.workspace;
        const players = await rpc('players', { workspace });
        const grants = await rpc('access', { workspace });
        const available = players.filter(player => player.canInvite && !grants[player.id]);
        if (!available.length) {
            return vscode.window.showInformationMessage(t(
                'No new editors online. Ask the player to join with the updated mod. To change existing access, open Requests and permissions.',
                'Нет новых игроков для приглашения. Игрок должен зайти в мир с обновлённым модом. Уже выданные права меняются в разделе «Заявки и права».'));
        }
        const selected = await vscode.window.showQuickPick(available.map(player => ({
            label: player.name, id: player.id
        })), {
            title: t('Invite a player', 'Пригласить игрока'),
            placeHolder: t('They can read, edit and create files after accepting', 'После принятия игрок сможет читать, менять и создавать файлы')
        });
        if (!selected) return;
        await rpc('invite', { workspace, target: selected.id });
        vscode.window.showInformationMessage(t(
            'Invitation sent to ' + selected.label + '. They have two minutes to respond in Minecraft.',
            'Приглашение отправлено игроку ' + selected.label + '. На ответ в Minecraft есть две минуты.'));
    });

    async function manageAccess() {
        const requests = await rpc('requests');
        const grants = await rpc('access');
        const online = new Map((await rpc('players')).map(player => [player.id, player.name]));
        const ids = Object.keys({ ...grants, ...requests });
        const options = ids.map(id => ({
            label: online.get(id) || requests[id] || files.roster.find(user => user.id === id)?.name || id,
            description: requests[id] ? 'Pending request' : grants[id]?.join(', ') || 'Online', id
        }));
        options.push({ label: 'Add a player by UUID', description: 'Manage rights for an offline player' });
        const selected = await vscode.window.showQuickPick(options, { title: 'Manage Minecraft developer access' });
        if (!selected) return;
        const target = selected.id || await vscode.window.showInputBox({ title: 'Player UUID',
            validateInput: value => /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(value) ? undefined : 'Enter a player UUID with hyphens' });
        if (!target) return;
        const action = await vscode.window.showQuickPick(['Set rights', 'Revoke all', 'Deny request'], { title: selected.label });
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
    command('access', manageAccess);

    command('participants', async () => {
        const select = await vscode.window.showQuickPick(files.roster.map(user => ({
            label: user.name + (user.id === files.status?.player ? t(' (you)', ' (ты)') : ''),
            description: user.typing ? t('Editing', 'Редактирует') : t('Viewing', 'Просматривает'),
            detail: user.path || t('No active shared file', 'Общий файл не открыт'), user
        })), { title: t('Players in the shared workspace', 'Игроки в общей папке') });
        if (!select?.user.path || !files.status) return;
        const workspace = files.status.workspace;
        const user = select.user;
        const doc = await vscode.workspace.openTextDocument(vscode.Uri.from({ scheme, authority: workspace, path: '/' + user.path }));
        const state = files.documents.get(doc.uri.toString());
        const active = user.active >= 0 && user.revision === state?.revision && user.epoch === state?.epoch
            ? doc.positionAt(user.active) : undefined;
        await vscode.window.showTextDocument(doc, { selection: active && new vscode.Range(active, active) });
    });

    const collaborationActions = [
        ['openShared', t('Open shared packs', 'Открыть общие паки'), 'folder-opened'],
        ['newSharedFile', t('New shared file', 'Новый общий файл'), 'new-file'],
        ['searchShared', 'Search shared packs', 'search'],
        ['addDeveloper', t('Invite a player', 'Пригласить игрока'), 'person-add'],
        ['access', t('Requests and permissions', 'Заявки и права'), 'shield'],
        ['request', t('Request edit access', 'Запросить доступ'), 'key'],
        ['participants', t('Players in the shared workspace', 'Игроки в общей папке'), 'organization'],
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
