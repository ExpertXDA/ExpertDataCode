'use strict';

const vscode = require('vscode');
const { rpc, scheme } = require('./workspace.cjs');

const basicCommands = 'advancement attribute clear damage data datapack effect enchant execute fill function give item kill locate loot particle playsound recipe return say schedule scoreboard setblock summon tag tellraw time title tp weather'.split(' ');

function registerMinecraftLanguage(subscriptions, packs) {
    const { activePack, roots, isWorldFolder } = packs;
    const validations = new Map();
    const parser = vscode.languages.createDiagnosticCollection('Minecraft commands');
    subscriptions.push(parser, { dispose: () => validations.forEach(clearTimeout) });

    function shared(doc) {
        const pack = activePack(doc.uri);
        if (!pack || pack.local || doc.uri.scheme !== scheme || !doc.uri.authority) return;
        return { workspace: doc.uri.authority, path: doc.uri.path.replace(/^\/+/, '') };
    }

    function validate(doc) {
        const key = doc.uri.toString();
        clearTimeout(validations.get(key));
        validations.delete(key);
        parser.delete(doc.uri);
        if (doc.languageId !== 'mcfunction' || !activePack(doc.uri) || Buffer.byteLength(doc.getText()) > 64 * 1024) return;
        validations.set(key, setTimeout(async () => {
            validations.delete(key);
            const version = doc.version;
            try {
                const scope = shared(doc);
                const text = doc.getText();
                const slash = text.split(/\r?\n/).findIndex(line => /^\s*\//.test(line));
                const note = scope ? await rpc('validateFunction', { ...scope, text })
                    : { error: slash < 0 ? undefined : 'Line ' + (slash + 1) + ': Remove the leading slash in a function' };
                if (doc.isClosed || doc.version !== version) return;
                if (!note.error) { parser.delete(doc.uri); return; }
                const line = Math.min(doc.lineCount - 1, Math.max(0,
                    Number(/(?:line|position)\s+(\d+)/i.exec(note.error)?.[1] || 1) - 1));
                const d = new vscode.Diagnostic(doc.lineAt(line).range, note.error, vscode.DiagnosticSeverity.Error);
                d.source = 'Minecraft';
                parser.set(doc.uri, [d]);
            } catch {
                if (!doc.isClosed && version === doc.version) parser.delete(doc.uri);
            }
        }, 700));
    }

    subscriptions.push(vscode.workspace.onDidOpenTextDocument(validate), vscode.workspace.onDidSaveTextDocument(validate),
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
                const scope = shared(doc);
                const suggestions = scope ? await rpc('suggest', { ...scope, line: trimmed }) : [];
                if (suggestions.length) return suggestions.map(suggestion => {
                    const item = new vscode.CompletionItem(suggestion.text, vscode.CompletionItemKind.Value);
                    item.range = new vscode.Range(position.line, suggestion.start + shift, position.line, suggestion.end + shift);
                    item.detail = suggestion.description;
                    return item;
                });
            } catch { }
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
                if (folder.uri.scheme !== doc.uri.scheme || folder.uri.authority !== doc.uri.authority) continue;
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
                if (folder.uri.scheme !== doc.uri.scheme || folder.uri.authority !== doc.uri.authority) continue;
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
}

module.exports = { registerMinecraftLanguage };
