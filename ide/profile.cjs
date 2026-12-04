'use strict';

const fs = require('node:fs/promises');
const path = require('node:path');
const os = require('node:os');
const { createWriteStream } = require('node:fs');
const { pipeline } = require('node:stream/promises');

const safeSettings = new Set([
    'workbench.colorTheme', 'workbench.iconTheme', 'workbench.productIconTheme', 'workbench.colorCustomizations',
    'editor.fontFamily', 'editor.fontSize', 'editor.fontWeight', 'editor.lineHeight', 'editor.fontLigatures',
    'editor.tabSize', 'editor.insertSpaces', 'editor.detectIndentation', 'editor.wordWrap', 'editor.renderWhitespace',
    'editor.rulers', 'editor.minimap.enabled', 'editor.lineNumbers', 'editor.cursorStyle', 'editor.cursorBlinking',
    'editor.bracketPairColorization.enabled', 'editor.tokenColorCustomizations',
    'editor.semanticTokenColorCustomizations', 'editor.suggestSelection', 'editor.snippetSuggestions',
    'files.eol', 'files.trimTrailingWhitespace', 'files.insertFinalNewline',
    'spyglassmc.env.gameVersion'
]);

function parseJsonc(contents) {
    const tokens = /"(?:\\[\s\S]|[^"\\])*"|\/\/[^\r\n]*|\/\*[\s\S]*?\*\/|,(?=\s*[\]}])/g;
    const strip = input => input.replace(tokens, value => value[0] === '"' ? value : '');
    return JSON.parse(strip(strip(contents.replace(/^\uFEFF/, ''))));
}

async function optionalJson(source) {
    try {
        const info = await fs.stat(source);
        if (info.size > 2 * 1024 * 1024) throw new Error('Profile file exceeds 2 MiB: ' + source);
        return parseJsonc(await fs.readFile(source, 'utf8'));
    } catch (error) {
        if (error.code === 'ENOENT') return undefined;
        throw error;
    }
}

const extensionId = /^[a-z0-9][a-z0-9_-]*\.[a-z0-9][a-z0-9_-]*$/i;

async function installedExtension(entry, locations) {
    const subdir = entry.relativeLocation || path.basename(entry.location?.path || '');
    if (!/^[\w.-]+$/.test(subdir) || subdir === '.' || subdir === '..') return;
    for (const root of locations) {
        const directory = path.join(root, subdir);
        if (!(await fs.lstat(directory).catch(() => undefined))?.isDirectory()) continue;
        const metadata = await optionalJson(path.join(directory, 'package.json')).catch(() => undefined);
        if (metadata && (metadata.publisher + '.' + metadata.name).toLowerCase() === entry.identifier.id.toLowerCase()
            && /^[0-9][\w.+-]*$/.test(metadata.version)) return { directory, metadata };
    }
}

async function installLocal(vscode, copy) {
    const { directory, metadata } = copy;
    const { ZipFile } = require(require.resolve('yazl', { paths: [process.env.EXPERTDATA_WORKBENCH_ROOT] }));
    const manifest = `<?xml version="1.0" encoding="utf-8"?>
<PackageManifest Version="2.0.0" xmlns="http://schemas.microsoft.com/developer/vsx-schema/2011">
  <Metadata><Identity Id="${metadata.name}" Version="${metadata.version}" Publisher="${metadata.publisher}" Language="en-US"/></Metadata>
  <Installation><InstallationTarget Id="Microsoft.VisualStudio.Code"/></Installation>
  <Assets><Asset Type="Microsoft.VisualStudio.Code.Manifest" Path="extension/package.json" Addressable="true"/></Assets>
</PackageManifest>`;
    const types = `<?xml version="1.0" encoding="utf-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="vsixmanifest" ContentType="text/xml"/>
  <Default Extension="json" ContentType="application/json"/>
</Types>`;
    const files = [];
    const pending = [directory];
    while (pending.length) {
        const parent = pending.pop();
        for (const entry of await fs.readdir(parent, { withFileTypes: true })) {
            const file = path.join(parent, entry.name);
            if (entry.isDirectory()) pending.push(file);
            else if (entry.isFile()) files.push(file);
        }
    }
    const temporary = await fs.mkdtemp(path.join(os.tmpdir(), 'expertdata-vsix-'));
    try {
        const archive = path.join(temporary, metadata.name + '.vsix');
        const zip = new ZipFile();
        zip.addBuffer(Buffer.from(manifest), 'extension.vsixmanifest');
        zip.addBuffer(Buffer.from(types), '[Content_Types].xml');
        for (const file of files) zip.addFile(file, 'extension/' + path.relative(directory, file).split(path.sep).join('/'));
        zip.end();
        await pipeline(zip.outputStream, createWriteStream(archive));
        await vscode.commands.executeCommand('workbench.extensions.installExtension', vscode.Uri.file(archive));
    } finally {
        await fs.rm(temporary, { recursive: true, force: true });
    }
}

async function run(vscode, output) {
    const config = process.platform === 'win32' ? process.env.APPDATA
        : process.platform === 'darwin' ? path.join(os.homedir(), 'Library', 'Application Support')
            : process.env.XDG_CONFIG_HOME || path.join(os.homedir(), '.config');
    const candidates = [
        [path.join(config, 'Code', 'User'), '.vscode'],
        [path.join(config, 'Code - Insiders', 'User'), '.vscode-insiders'],
        [path.join(config, 'VSCodium', 'User'), '.vscode-oss']
    ];
    if (process.env.VSCODE_PORTABLE) {
        candidates.unshift([path.join(process.env.VSCODE_PORTABLE, 'user-data', 'User'), process.env.VSCODE_PORTABLE]);
    }
    if (process.platform === 'win32' && process.env.LOCALAPPDATA) {
        const portable = path.join(process.env.LOCALAPPDATA, 'Programs', 'Microsoft VS Code', 'data');
        candidates.push([path.join(portable, 'user-data', 'User'), portable]);
    }
    const installed = await Promise.all(candidates.map(async ([directory]) => fs.stat(directory)
        .then(info => info.isDirectory(), () => false)));
    const discovered = candidates[installed.indexOf(true)] || candidates[0];
    const chosen = await vscode.window.showInputBox({
        title: 'Import VS Code Profile', value: discovered[0],
        prompt: 'Paste the path of a local VS Code User or profile directory'
    });
    if (!chosen) return;
    const source = path.resolve(chosen);
    const parts = await vscode.window.showQuickPick([
        { label: 'Editor settings and themes', key: 'settings', picked: true },
        { label: 'Keybindings', key: 'keybindings', picked: true },
        { label: 'User snippets', key: 'snippets', picked: true },
        { label: 'Extensions list', description: 'Choose which extensions to install from Open VSX', key: 'extensions', picked: true }
    ], { canPickMany: true, title: 'Copy into this Code-OSS profile' });
    if (!parts?.length) return;
    const keys = new Set(parts.map(part => part.key));
    let copied = 0;
    if (keys.has('settings')) {
        const settings = await optionalJson(path.join(source, 'settings.json')) || {};
        for (const [name, value] of Object.entries(settings)) {
            if (!safeSettings.has(name)) continue;
            await vscode.workspace.getConfiguration().update(name, value, vscode.ConfigurationTarget.Global);
            copied++;
        }
    }
    if (keys.has('keybindings') || keys.has('snippets')) {
        await vscode.commands.executeCommand('workbench.action.openGlobalKeybindingsFile');
        const editor = vscode.window.activeTextEditor;
        if (!editor || path.basename(editor.document.uri.path) !== 'keybindings.json') {
            throw new Error('The active profile keybindings file could not be located');
        }
        const resource = editor.document.uri;
        if (keys.has('keybindings')) {
            const bindings = await optionalJson(path.join(source, 'keybindings.json'));
            if (Array.isArray(bindings)) {
                const current = parseJsonc(editor.document.getText() || '[]');
                const entries = new Map(current.map(item => [JSON.stringify(item), item]));
                for (const item of bindings) {
                    if (typeof item.key !== 'string' || typeof item.command !== 'string' || item.args !== undefined) continue;
                    if (/(terminal\.(sendSequence|runSelectedText)|tasks\.|executeCommand|command:)/i.test(item.command)) continue;
                    entries.set(JSON.stringify(item), item);
                }
                const range = new vscode.Range(new vscode.Position(0, 0), editor.document.positionAt(editor.document.getText().length));
                await editor.edit(builder => builder.replace(range, JSON.stringify([...entries.values()], null, 2) + '\n'));
                await editor.document.save();
            }
        }
        if (keys.has('snippets')) {
            const snippets = path.join(source, 'snippets');
            const names = await fs.readdir(snippets, { withFileTypes: true }).catch(error => {
                if (error.code === 'ENOENT') return [];
                throw error;
            });
            const target = vscode.Uri.joinPath(resource, '..', 'snippets');
            await vscode.workspace.fs.createDirectory(target);
            for (const item of names) {
                if (!item.isFile() || !/^[\w.-]+\.(json|code-snippets)$/.test(item.name)) continue;
                const contents = await optionalJson(path.join(snippets, item.name));
                const uri = vscode.Uri.joinPath(target, item.name);
                const previous = await vscode.workspace.fs.readFile(uri).then(bytes => parseJsonc(Buffer.from(bytes).toString('utf8')),
                    error => { if (error.code !== 'FileNotFound') throw error; return {}; });
                await vscode.workspace.fs.writeFile(uri, Buffer.from(JSON.stringify({ ...contents, ...previous }, null, 2)));
            }
        }
    }
    if (keys.has('extensions')) {
        const sourceInstallation = candidates.find(([directory]) => {
            const relative = path.relative(directory, source);
            return relative === '' || (relative.startsWith('profiles' + path.sep) && !path.isAbsolute(relative));
        });
        const locations = [
            path.join(source, 'extensions.json'),
            path.join(source, '..', '..', 'extensions', 'extensions.json')
        ];
        if (sourceInstallation) locations.push(path.resolve(os.homedir(), sourceInstallation[1], 'extensions', 'extensions.json'));
        let extensions;
        let listPath;
        for (const file of locations) {
            if ((extensions = await optionalJson(file))) {
                listPath = file;
                break;
            }
        }
        const byId = new Map((Array.isArray(extensions) ? extensions : []).filter(item => extensionId.test(item.identifier?.id || ''))
            .map(item => [item.identifier.id, item]));
        output.appendLine('Extensions from VS Code (' + byId.size + ')');
        const extensionFolders = listPath ? [path.dirname(listPath), ...locations.map(location => path.dirname(location))] : [];
        const options = [];
        for (const [id, entry] of byId) {
            output.appendLine(id);
            if (vscode.extensions.getExtension(id)) continue;
            const local = await installedExtension(entry, extensionFolders);
            options.push({ label: id, description: local ? 'From this computer · ' + local.metadata.version : 'Open VSX', local });
        }
        if (options.length) {
            const pick = await vscode.window.showQuickPick(options.sort((a, b) => a.label.localeCompare(b.label)), {
                canPickMany: true, title: 'Install selected extensions',
                placeHolder: 'This Minecraft profile uses its own extension folder'
            });
            let failed = 0;
            for (const choice of pick || []) {
                try {
                    if (choice.local) await installLocal(vscode, choice.local);
                    else await vscode.commands.executeCommand('workbench.extensions.installExtension', choice.label);
                } catch (error) {
                    failed++;
                    output.appendLine(choice.label + ' · ' + error.message);
                }
            }
            if (failed) {
                const action = await vscode.window.showWarningMessage(failed + ' extensions could not be installed.',
                    'View details', 'Install local VSIX');
                if (action === 'View details') output.show(true);
                if (action === 'Install local VSIX') await vscode.commands.executeCommand('expertdata.vsix');
            }
        }
    }
    vscode.window.showInformationMessage('Profile imported · ' + copied + ' settings');
}

module.exports = { parseJsonc, run };
