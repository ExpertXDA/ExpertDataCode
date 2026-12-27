package ru.expertdatacode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** A pending replacement remains recoverable until the game accepts it. */
public final class PackDeployment {
    private final Path active;
    private final Path previous;
    private final Path pending;
    private final Path marker;

    public PackDeployment(Path liveRoot, Path state, String key) throws IOException {
        Files.createDirectories(liveRoot);
        Files.createDirectories(state);
        active = liveRoot.resolve("expertdata-" + key);
        previous = state.resolve(key + ".previous");
        pending = state.resolve(key + ".pending");
        marker = state.resolve(key + ".owned");
        if (Files.exists(active, LinkOption.NOFOLLOW_LINKS)
                && (!Files.isRegularFile(marker) || Files.isSymbolicLink(active) || !active.toRealPath().equals(active.toAbsolutePath()))) {
            throw new IOException("Pack destination belongs to another pack: " + active.getFileName());
        }
        if (Files.exists(pending)) {
            if (!Files.isRegularFile(marker) || !Files.isDirectory(pending, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Unsafe interrupted deployment in " + state);
            }
            abort();
        }
    }

    static void recover(Path liveRoot, Path state) throws IOException {
        if (!Files.isDirectory(state)) return;
        try (var files = Files.list(state)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (name.matches("(local|shared)-[a-z0-9_-]+\\.pending")) {
                    new PackDeployment(liveRoot, state, name.substring(0, name.length() - ".pending".length()));
                }
            }
        }
    }

    public String packId() { return "file/" + active.getFileName(); }

    public void stage(Path candidate) throws IOException {
        if (Files.exists(active)) PackWorkspace.move(active, pending, false);
        try {
            if (!Files.exists(marker)) Files.createFile(marker);
            PackWorkspace.move(candidate, active, false);
        } catch (IOException failure) {
            if (Files.exists(pending)) PackWorkspace.move(pending, active, false);
            throw failure;
        }
    }

    public void commit() throws IOException {
        PackWorkspace.deleteTree(previous);
        if (Files.exists(pending)) PackWorkspace.move(pending, previous, false);
    }

    public void abort() throws IOException {
        PackWorkspace.deleteTree(active);
        if (Files.exists(pending)) PackWorkspace.move(pending, active, false);
    }

    public void stagePrevious() throws IOException {
        if (!Files.isDirectory(previous)) throw new IOException("No previous version was published");
        Path candidate = Files.createTempDirectory(previous.getParent(), "edc-rollback-");
        try {
            try (var paths = Files.walk(previous)) {
                for (Path path : paths.toList()) {
                    if (Files.isSymbolicLink(path) || !path.toRealPath().equals(path.toAbsolutePath())) {
                        throw new IOException("The backup contains a link");
                    }
                    Path target = candidate.resolve(previous.relativize(path));
                    if (Files.isDirectory(path)) Files.createDirectories(target);
                    else Files.copy(path, target);
                }
            }
            stage(candidate);
        } finally {
            PackWorkspace.deleteTree(candidate);
        }
    }
}
