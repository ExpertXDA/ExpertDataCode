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
    FileType: { File: 1, Directory: 2 },
    Range: class {},
    TextEdit: { replace: (range, text) => ({ range, text }) },
    WorkspaceEdit: class { set(uri, edits) { this.uri = uri; this.text = edits[0].text; } },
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
const { SharedFiles, rpc } = require('./workspace.cjs');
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

test('live text leaves save conflict detection to document revisions', async () => {
    const files = Object.assign(Object.create(SharedFiles.prototype), {
        call: async () => ({ directory: false, size: 23, modified: 1234 })
    });
    assert.equal((await files.stat({ path: '/datapacks/demo/hello.mcfunction' })).mtime, 0);
    assert.equal((await files.stat({ path: '/resourcepacks/demo/pack.png' })).mtime, 1234);
});

test('Explorer requests queue before reaching the bridge and retry rejected slots', async () => {
    const { createServer } = require('node:http');
    const { mkdtemp, writeFile, rm } = require('node:fs/promises');
    const { tmpdir } = require('node:os');
    const { join } = require('node:path');
    const { once } = require('node:events');
    const temp = await mkdtemp(join(tmpdir(), 'expertdata-bridge-'));
    const previous = process.env.EXPERTDATA_ENDPOINT;
    let active = 0;
    let highest = 0;
    let rejected = false;
    const server = createServer(async (request, response) => {
        if (!rejected) {
            rejected = true;
            response.writeHead(429).end();
            return;
        }
        active++;
        highest = Math.max(highest, active);
        let body = '';
        for await (const chunk of request) body += chunk;
        await new Promise(resolve => setTimeout(resolve, 20));
        active--;
        response.end(JSON.stringify({ result: JSON.parse(body).path }));
    });
    try {
        server.listen(0, '127.0.0.1');
        await once(server, 'listening');
        process.env.EXPERTDATA_ENDPOINT = join(temp, 'endpoint.json');
        await writeFile(process.env.EXPERTDATA_ENDPOINT, JSON.stringify({
            url: 'http://127.0.0.1:' + server.address().port + '/api', token: 'fixture'
        }));
        const paths = ['datapacks', 'resourcepacks', 'datapacks/demo', 'resourcepacks/owner-assets'];
        assert.deepEqual(await Promise.all(paths.map(path => rpc('list', { path }))), paths);
        assert.equal(highest, 1);
    } finally {
        if (previous === undefined) delete process.env.EXPERTDATA_ENDPOINT;
        else process.env.EXPERTDATA_ENDPOINT = previous;
        server.close();
        await rm(temp, { recursive: true, force: true });
    }
});
