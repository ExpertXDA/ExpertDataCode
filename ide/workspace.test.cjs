'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const Module = require('node:module');

const requests = [];
let validate;
let completion;
let applied;
let clipboard;
const vscode = {
    Range: class {},
    WorkspaceEdit: class { replace(uri, range, text) { this.uri = uri; this.text = text; } },
    workspace: {
        onDidOpenTextDocument(handler) { validate = handler; },
        onDidSaveTextDocument() {},
        onDidChangeTextDocument() {},
        onDidCloseTextDocument() {},
        async applyEdit(edit) { applied = edit; return true; }
    },
    languages: {
        createDiagnosticCollection: () => ({ delete() {}, set() {} }),
        registerCompletionItemProvider(selector, provider) { completion = provider; },
        registerDefinitionProvider() {},
        registerReferenceProvider() {}
    },
    window: { visibleTextEditors: [], showWarningMessage: async () => 'Copy draft' },
    env: { clipboard: { writeText(text) { clipboard = text; } } }
};
const original = Module._load;
Module._load = function (name, ...args) {
    if (name === 'vscode') return vscode;
    if (name === './workspace.cjs' && args[0].filename.endsWith('minecraft-language.cjs')) return { scheme: 'expertdata', rpc: async (op, args) => {
        requests.push({ op, args });
        return op === 'suggest' ? [] : {};
    } };
    return original.call(this, name, ...args);
};
const { SharedFiles } = require('./workspace.cjs');
const { registerMinecraftLanguage } = require('./minecraft-language.cjs');
Module._load = original;

test('only a shared function sends text and completion context', async () => {
    registerMinecraftLanguage([], { activePack: uri => ({ local: uri.scheme === 'file' }) });
    const doc = {
        languageId: 'mcfunction', version: 1, uri: { scheme: 'file', path: '/private.mcfunction' },
        getText: () => 'say secret', lineAt: () => ({ text: 'say secret' })
    };
    validate(doc);
    await completion.provideCompletionItems(doc, { line: 0, character: 10 });
    await new Promise(resolve => setTimeout(resolve, 750));
    assert.deepEqual(requests, []);
    doc.uri = { scheme: 'expertdata', authority: 'world', path: '/datapacks/test/hello.mcfunction' };
    validate(doc);
    await completion.provideCompletionItems(doc, { line: 0, character: 10 });
    await new Promise(resolve => setTimeout(resolve, 750));
    assert.deepEqual(requests.map(request => request.op), ['suggest', 'validateFunction']);
    assert.ok(requests.every(request => request.args.workspace === 'world'));
});

test('hidden document is updated by URI and conflicts stop retrying', async () => {
    const uri = { path: '/file', toString: () => 'file' };
    const state = { text: 'one', draft: 'one', epoch: 'first', revision: 1 };
    const doc = { uri, getText: () => applied?.text || 'one', positionAt: offset => offset };
    const files = Object.assign(Object.create(SharedFiles.prototype), {
        documents: new Map([['file', state]]), versions: new Map(), applying: new Map(),
        output: { appendLine() {} }, status: { rights: ['EDIT'] },
        call: async () => ({ text: 'two', epoch: 'first', revision: 2 })
    });
    await files.syncDocument(doc, true);
    assert.equal(applied.uri, uri);
    assert.equal(state.text, 'two');
    files.call = async () => { throw Object.assign(new Error('Conflict'), { code: 'HISTORY_EXPIRED' }); };
    await assert.rejects(files.syncDocument(doc, true), /Conflict/);
    assert.equal(clipboard, 'two');
    await assert.rejects(files.syncDocument(doc, true), /Conflict/);
});
