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

function operation(length, edit) {
    return [edit.offset, -edit.removed, edit.inserted, length - edit.offset - edit.removed].filter(Boolean);
}

function rebase(base, draft, incoming) {
    if (base === incoming || draft === incoming) return draft;
    if (base === draft) return incoming;
    const mine = operation(base.length, delta(base, draft));
    const theirs = operation(base.length, delta(base, incoming));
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

module.exports = { delta, rebase };
