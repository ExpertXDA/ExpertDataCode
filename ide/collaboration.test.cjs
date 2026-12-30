'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const { delta, compose, rebase, reconcile } = require('./collaboration.cjs');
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

test('separate edits preserve a remote deletion between them', () => {
    const base = 'a\nb\nc\n';
    const edits = compose(base, [], [
        { rangeOffset: 0, rangeLength: 1, text: 'A' },
        { rangeOffset: 4, rangeLength: 1, text: 'C' }
    ]);
    assert.equal(edits.length, 2);
    assert.equal(rebase(base, 'A\nb\nC\n', 'a\nc\n', edits), 'A\nC\n');
    assert.deepEqual(compose(base, edits, [{ rangeOffset: 1, rangeLength: 0, text: '!' }]), [
        { offset: 0, removed: 1, inserted: 'A!' }, { offset: 4, removed: 1, inserted: 'C' }
    ]);
});

test('edits typed during a request survive separate remote changes', () => {
    const sent = 'one\ntwo\nthree\n';
    const pending = [{ offset: 4, removed: 3, inserted: 'draft' }];
    const updates = [
        [{ count: -3 }, { insert: 'ONE' }, { count: 11 }],
        [{ count: 8 }, { count: -5 }, { insert: 'THREE' }, { count: 1 }]
    ];
    assert.deepEqual(reconcile(sent, 'one\ndraft\nthree\n', 'ONE\ntwo\nTHREE\n', updates, pending), {
        display: [{ offset: 0, removed: 3, inserted: 'ONE' }, { offset: 10, removed: 5, inserted: 'THREE' }],
        pending,
        text: 'ONE\ndraft\nTHREE\n'
    });
});

test('remote insertions at the same offset keep arrival order', () => {
    assert.deepEqual(reconcile('', 'me', 'peer', [[{ insert: 'peer' }]], [
        { offset: 0, removed: 0, inserted: 'me' }
    ]), {
        display: [{ offset: 0, removed: 0, inserted: 'peer' }],
        pending: [{ offset: 4, removed: 0, inserted: 'me' }],
        text: 'peerme'
    });
});
