'use strict';

const vscode = require('vscode');
const { SharedFiles, rpc } = require('./workspace.cjs');
const profile = require('./profile.cjs');
const { registerTour } = require('./getting-started.cjs');
const { registerCollaboration } = require('./collaboration-ui.cjs');
const { registerPackCommands } = require('./pack-commands.cjs');
const { registerMinecraftLanguage } = require('./minecraft-language.cjs');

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
    const files = new SharedFiles(output, subscriptions);
    const status = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left, 5);
    status.text = '$(game) ExpertDataCode';
    status.tooltip = 'Open shared Minecraft workspace';
    status.command = 'expertdata.openShared';
    status.show();
    subscriptions.push(output, status);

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
    const packs = registerPackCommands(command, subscriptions, output, files, game?.worldRoot, game?.worldId);
    registerMinecraftLanguage(subscriptions, packs);
    registerCollaboration(command, subscriptions, files, game?.language);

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

    registerTour(vscode, context, game?.language, output);
}

module.exports = { activate };
