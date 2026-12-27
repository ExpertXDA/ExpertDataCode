'use strict';

function delta(before, after) {
    let offset = 0;
    while (offset < before.length && offset < after.length && before[offset] === after[offset]) offset++;
    // VS Code positions count UTF-16 units. Keep a surrogate pair inside an edit.
    if (offset > 0 && /[\uD800-\uDBFF]/.test(before[offset - 1])) offset--;
    let oldEnd = before.length;
    let newEnd = after.length;
    while (oldEnd > offset && newEnd > offset && before[oldEnd - 1] === after[newEnd - 1]) {
        oldEnd--;
        newEnd--;
    }
    if (oldEnd < before.length && /[\uDC00-\uDFFF]/.test(before[oldEnd])) {
        oldEnd++;
        newEnd++;
    }
    return { offset, removed: oldEnd - offset, inserted: after.slice(offset, newEnd) };
}

function compose(base, edits, changes) {
    const pieces = [];
    let start = 0;
    for (const edit of edits) {
        pieces.push({ start, text: base.slice(start, edit.offset) }, { text: edit.inserted });
        start = edit.offset + edit.removed;
    }
    pieces.push({ start, text: base.slice(start) });
    function split(position) {
        for (let i = 0; i < pieces.length; i++) {
            const piece = pieces[i];
            if (!position) return i;
            if (position < piece.text.length) {
                const right = { text: piece.text.slice(position) };
                if (piece.start !== undefined) right.start = piece.start + position;
                piece.text = piece.text.slice(0, position);
                pieces.splice(i + 1, 0, right);
                return i + 1;
            }
            position -= piece.text.length;
        }
        return pieces.length;
    }
    for (const change of [...changes].sort((a, b) => b.rangeOffset - a.rangeOffset)) {
        const first = split(change.rangeOffset);
        const end = split(change.rangeOffset + change.rangeLength);
        pieces.splice(first, end - first, { text: change.text });
    }
    const result = [];
    let offset = 0;
    let inserted = '';
    for (const piece of [...pieces, { start: base.length, text: '' }]) {
        if (piece.start === undefined) {
            inserted += piece.text;
            continue;
        }
        if (piece.start > offset || inserted) result.push({ offset, removed: piece.start - offset, inserted });
        offset = piece.start + piece.text.length;
        inserted = '';
    }
    return result;
}

function operation(length, edits) {
    const runs = [];
    let offset = 0;
    for (const edit of edits) {
        runs.push(edit.offset - offset, -edit.removed, edit.inserted);
        offset = edit.offset + edit.removed;
    }
    return [...runs, length - offset].filter(Boolean);
}

function rebase(base, draft, incoming, pending) {
    if (base === incoming || draft === incoming) return draft;
    if (base === draft) return incoming;
    const mine = operation(base.length, pending || [delta(base, draft)]);
    const theirs = operation(base.length, [delta(base, incoming)]);
    let myIndex = 0;
    let theirIndex = 0;
    let targetOffset = 0;
    let result = '';
    while (myIndex < mine.length || theirIndex < theirs.length) {
        const a = mine[myIndex];
        const b = theirs[theirIndex];
        if (typeof b === 'string') {
            result += incoming.slice(targetOffset, targetOffset + b.length);
            targetOffset += b.length;
            theirIndex++;
        } else if (typeof a === 'string') {
            result += a;
            myIndex++;
        } else {
            const count = Math.min(Math.abs(a), Math.abs(b));
            if (!count) throw new Error('Diverging text revisions');
            if (b > 0) {
                if (a > 0) result += incoming.slice(targetOffset, targetOffset + count);
                targetOffset += count;
            }
            mine[myIndex] -= Math.sign(a) * count;
            theirs[theirIndex] -= Math.sign(b) * count;
            if (!mine[myIndex]) myIndex++;
            if (!theirs[theirIndex]) theirIndex++;
        }
    }
    return result;
}

module.exports = { delta, compose, rebase };
