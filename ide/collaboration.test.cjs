'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const { delta, rebase } = require('./collaboration.cjs');
const { parseJsonc } = require('./profile.cjs');

test('different pending and remote changes preserve both edits', () => {
    assert.equal(rebase('one\ntwo\n', '# alice\none\ntwo\n', 'one\ntwo\n# bob\n'), '# alice\none\ntwo\n# bob\n');
    assert.equal(rebase('abcdef', 'aBef', 'abXef'), 'aXBef');
    assert.equal(rebase('', 'draft', 'other'), 'otherdraft');
});

test('surrogate pairs stay together when sending UTF-16 offsets', () => {
    assert.deepEqual(delta('say 😸\n', 'say 😺\n'), { offset: 4, removed: 2, inserted: '😺' });
});

test('profile JSONC retains URLs and strings and removes trailing commas', () => {
    assert.deepEqual(parseJsonc('{"test":"https://example.test/a//b", /* text */ "x": [1,], // trailing\n}'),
        { test: 'https://example.test/a//b', x: [1] });
});
