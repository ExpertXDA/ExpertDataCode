package ru.expertdatacode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Recovery copies for packs edited directly through the integrated world's filesystem. */
final class WorldPackHistory {
    private static final long MAX_BYTES = 192L * 1024 * 1024;
    private static final int MAX_ENTRIES = 12_000;
    private final Path datapacks;
    private final Path history;

    WorldPackHistory(Path datapacks, Path history) throws IOException {
        this.datapacks = Files.createDirectories(datapacks).toRealPath();
        this.history = Files.createDirectories(history);
    }

    void remember(List<String> selected) throws IOException {
        for (String id : selected) {
            if (!id.startsWith("file/")) continue;
            String name = id.substring("file/".length());
            try {
                Record record = record(name);
                if (!Files.exists(record.last) && Files.isDirectory(record.live)) {
                    Path snapshot = copy(record.live, record.home);
                    try {
                        PackWorkspace.move(snapshot, record.last, false);
                    } finally {
                        PackWorkspace.deleteTree(snapshot);
                    }
                }
            } catch (IOException error) {
                ExpertDataCode.LOG.warn("Could not checkpoint data pack {} in this world", name, error);
            }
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
        return new Record(live, home, home.resolve("last-good"), home.resolve("previous"));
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

    record Record(Path live, Path home, Path last, Path previous) {
        Path saveCurrent() throws IOException {
            return WorldPackHistory.copy(live, home);
        }

        void replaceLive(Path contents, boolean preserveDraft) throws IOException {
            Path stage = WorldPackHistory.copy(contents, home);
            Path backup = home.resolve("working-" + UUID.randomUUID());
            try {
                if (Files.exists(live)) PackWorkspace.move(live, backup, false);
                try {
                    PackWorkspace.move(stage, live, false);
                } catch (IOException error) {
                    if (Files.exists(backup)) PackWorkspace.move(backup, live, false);
                    throw error;
                }
                if (!preserveDraft) PackWorkspace.deleteTree(backup);
            } finally {
                PackWorkspace.deleteTree(stage);
            }
        }

        void commit(Path contents) throws IOException {
            if (Files.exists(last)) {
                PackWorkspace.deleteTree(previous);
                PackWorkspace.move(last, previous, false);
            }
            try {
                PackWorkspace.move(contents, last, false);
            } catch (IOException error) {
                if (Files.exists(previous) && !Files.exists(last)) PackWorkspace.move(previous, last, false);
                throw error;
            }
        }
    }
}
