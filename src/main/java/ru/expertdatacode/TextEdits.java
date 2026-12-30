package ru.expertdatacode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Retain/delete/insert runs in VS Code's UTF-16 coordinate space. */
public final class TextEdits {
    private TextEdits() {}

    public static List<Run> replace(int length, int offset, int removed, String inserted) throws IOException {
        if (offset < 0 || removed < 0 || offset > length || removed > length - offset) {
            throw new IOException("Text edit is outside the document");
        }
        List<Run> runs = new ArrayList<>();
        append(runs, new Run(offset, null));
        append(runs, new Run(-removed, null));
        append(runs, new Run(0, inserted));
        append(runs, new Run(length - offset - removed, null));
        return runs;
    }

    public static List<Run> transform(List<Run> proposed, List<Run> accepted) throws IOException {
        return transform(proposed, accepted, false);
    }

    static List<Run> transform(List<Run> proposed, List<Run> accepted, boolean proposedFirst) throws IOException {
        Cursor a = new Cursor(proposed);
        Cursor b = new Cursor(accepted);
        List<Run> result = new ArrayList<>();
        while (a.current != null || b.current != null) {
            if (b.inserts() && (!proposedFirst || !a.inserts())) {
                append(result, new Run(b.remaining, null));
                b.consume(b.remaining);
            } else if (a.inserts()) {
                append(result, a.current);
                a.consume(a.remaining);
            } else {
                if (a.current == null || b.current == null) throw new IOException("Mismatched text revision");
                int count = Math.min(a.remaining, b.remaining);
                if (b.current.count > 0) append(result, new Run(a.current.count > 0 ? count : -count, null));
                a.consume(count);
                b.consume(count);
            }
        }
        return result;
    }

    public static String apply(String text, List<Run> runs) throws IOException {
        StringBuilder result = new StringBuilder(text.length());
        int offset = 0;
        for (Run run : runs) {
            if (run.insert != null) {
                result.append(run.insert);
            } else {
                int end = offset + Math.abs(run.count);
                if (end > text.length()) throw new IOException("Mismatched text revision");
                if (run.count > 0) result.append(text, offset, end);
                offset = end;
            }
        }
        if (offset != text.length()) throw new IOException("Mismatched text revision");
        return result.toString();
    }

    private static void append(List<Run> result, Run run) {
        if (run.length() == 0) return;
        Run previous = result.isEmpty() ? null : result.getLast();
        if (previous != null && previous.insert == null && run.insert == null
                && Integer.signum(previous.count) == Integer.signum(run.count)) {
            result.set(result.size() - 1, new Run(previous.count + run.count, null));
        } else {
            result.add(run);
        }
    }

    public record Run(int count, String insert) {
        int length() {
            return insert == null ? Math.abs(count) : insert.length();
        }
    }

    private static final class Cursor {
        private final List<Run> runs;
        private int index;
        private Run current;
        private int remaining;

        private Cursor(List<Run> runs) {
            this.runs = runs;
            advance();
        }

        private boolean inserts() {
            return current != null && current.insert != null;
        }

        private void consume(int length) {
            remaining -= length;
            if (remaining == 0) advance();
        }

        private void advance() {
            current = index < runs.size() ? runs.get(index++) : null;
            remaining = current == null ? 0 : current.length();
        }
    }
}
