package ru.expertdatacode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;

/** Recovery copies for packs edited directly through the integrated world's filesystem. */
final class WorldPackHistory {
    private static final long MAX_BYTES = 192L * 1024 * 1024;
    private static final int MAX_ENTRIES = 12_000;
    private final Path datapacks;
    private final Path history;
    private final Path drafts;

    WorldPackHistory(Path datapacks, Path history) throws IOException {
        this.datapacks = Files.createDirectories(datapacks).toRealPath();
        this.history = Files.createDirectories(history);
        this.drafts = history.resolveSibling("world-drafts").resolve("datapacks");
    }

    void recover() throws IOException {
        try (var directories = Files.list(history)) {
            for (Path home : directories.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                Path journal = home.resolve("transaction");
                if (Files.isRegularFile(journal, LinkOption.NOFOLLOW_LINKS)) {
                    Record record = record(Files.readAllLines(journal).getFirst());
                    if (!home.equals(record.home)) throw new IOException("Invalid world pack recovery path");
                    record.restore();
                }
            }
        }
    }

    void remember(List<String> selected) throws IOException {
        Files.createDirectories(drafts);
        try (var folders = Files.list(datapacks)) {
            for (Path live : folders.filter(path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)).toList()) {
                String name = live.getFileName().toString();
                if (name.startsWith("expertdata-")) continue;
                Record record = record(name);
                if (Files.exists(record.last, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isDirectory(record.last, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Invalid world pack backup: " + name);
                }
                if (selected.contains("file/" + name) && !Files.exists(record.last)) {
                    snapshot(live, record.last);
                }
                if (!Files.exists(record.draft)) snapshot(live, record.draft);
                try (var files = Files.list(record.home)) {
                    if (files.anyMatch(file -> file.getFileName().toString().startsWith("working-"))) {
                        ExpertDataCode.LOG.warn("Older drafts are retained in {}. Review them before removing them.", record.home);
                    }
                }
            }
        }
    }

    private static void snapshot(Path source, Path target) throws IOException {
        Path copy = copy(source, target.getParent());
        try {
            PackWorkspace.move(copy, target, false);
        } finally {
            PackWorkspace.deleteTree(copy);
        }
    }

    Record record(String name) throws IOException {
        if (name.isBlank() || name.length() > 150 || name.equals(".") || name.equals("..")
                || name.codePoints().anyMatch(c -> c < 32 || c == '/' || c == '\\' || c == ':')) {
            throw new IOException("Choose a directory from the active world's datapacks");
        }
        Path live = datapacks.resolve(name);
        if (Files.exists(live, LinkOption.NOFOLLOW_LINKS) && !live.toRealPath().equals(live)) {
            throw new IOException("Linked data pack directories cannot be published");
        }
        Path home = Files.createDirectories(history.resolve(PackWorkspace.digest(name.getBytes(StandardCharsets.UTF_8))));
        return new Record(live, drafts.resolve(name), home, home.resolve("last-good"), home.resolve("previous"));
    }

    static Path copy(Path source, Path parent) throws IOException {
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Pack directory not found");
        Path target = Files.createTempDirectory(parent, ".edc-world-");
        try {
            long total = 0;
            try (var tree = Files.walk(source)) {
                List<Path> paths = tree.limit(MAX_ENTRIES + 1L).toList();
                if (paths.size() > MAX_ENTRIES) throw new IOException("World pack contains too many files");
                for (Path from : paths) {
                    if (Files.isSymbolicLink(from) || !from.toRealPath().equals(from.toAbsolutePath())) {
                        throw new IOException("Linked entries cannot be published: " + source.relativize(from));
                    }
                    var into = target.resolve(source.relativize(from));
                    if (Files.isDirectory(from)) Files.createDirectories(into);
                    else if (Files.isRegularFile(from)) {
                        total += Files.size(from);
                        if (total > MAX_BYTES) throw new IOException("World pack backup exceeds 192 MiB");
                        Files.copy(from, into);
                    } else throw new IOException("Unsupported world pack entry: " + source.relativize(from));
                }
            }
            return target;
        } catch (RuntimeException | IOException error) {
            PackWorkspace.deleteTree(target);
            throw error;
        }
    }

    record Record(Path live, Path draft, Path home, Path last, Path previous) {
        Path saveCurrent() throws IOException {
            return WorldPackHistory.copy(draft, home);
        }

        void replaceLive(Path contents) throws IOException {
            Path backup = home.resolve("pending");
            if (Files.exists(backup)) throw new IOException("Previous world deployment needs recovery: " + backup);
            Path stage = WorldPackHistory.copy(contents, home);
            try {
                Files.writeString(home.resolve("transaction"), live.getFileName().toString() + "\n" + Files.exists(live));
                if (Files.exists(live)) PackWorkspace.move(live, backup, false);
                try {
                    PackWorkspace.move(stage, live, false);
                } catch (IOException error) {
                    restore();
                    throw error;
                }
            } finally {
                PackWorkspace.deleteTree(stage);
            }
        }

        void restore() throws IOException {
            Path pending = home.resolve("pending");
            Path journal = home.resolve("transaction");
            if (!Files.exists(journal)) return;
            boolean existed = Boolean.parseBoolean(Files.readAllLines(journal).getLast());
            if (!existed || Files.exists(pending)) PackWorkspace.deleteTree(live);
            if (Files.exists(pending)) PackWorkspace.move(pending, live, false);
            Files.deleteIfExists(home.resolve("transaction"));
        }

        void commit(Path contents) throws IOException {
            if (Files.exists(last)) {
                PackWorkspace.deleteTree(previous);
                PackWorkspace.move(last, previous, false);
            }
            try {
                PackWorkspace.move(contents, last, false);
                Files.deleteIfExists(home.resolve("transaction"));
                PackWorkspace.deleteTree(home.resolve("pending"));
            } catch (IOException error) {
                if (Files.exists(previous) && !Files.exists(last)) PackWorkspace.move(previous, last, false);
                throw error;
            }
        }
    }
}
