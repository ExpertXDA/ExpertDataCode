package ru.expertdatacode;

import static ru.expertdatacode.ExpertDataCode.LOG;
import static ru.expertdatacode.ExpertDataCode.errorText;

import com.google.gson.JsonElement;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

final class DatapackPublisher {
    private final MinecraftServer server;
    private final Path state;
    private final Executor worker;
    private final GameDiagnostics diagnostics;
    private boolean prepared;
    private final AtomicBoolean applying = new AtomicBoolean();

    DatapackPublisher(MinecraftServer server, Path state, Executor worker, GameDiagnostics diagnostics) {
        this.server = server;
        this.state = state;
        this.worker = worker;
        this.diagnostics = diagnostics;
    }

    void recover() throws IOException {
        worldHistory().recover();
        PackDeployment.recover(server.getWorldPath(LevelResource.DATAPACK_DIR).toAbsolutePath().normalize(), state.resolve("published"));
    }

    CompletableFuture<JsonElement> checkpointWorld() {
        prepared = false;
        return server.submit(() -> List.copyOf(server.getPackRepository().getSelectedIds()))
                .thenApplyAsync(selected -> {
                    try {
                        if (applying.get()) throw new IOException("Wait for the current reload before opening the editor");
                        worldHistory().remember(selected);
                        prepared = true;
                        return SharedWorkspace.JSON.toJsonTree(true);
                    } catch (IOException error) {
                        throw new CompletionException(new IOException("World backup failed. The editor was not opened: " + errorText(error), error));
                    }
                }, worker);
    }

    void requirePrepared() throws IOException {
        if (!prepared) throw new IOException("Open the editor and complete the world backup first");
    }

    PackWorkspace worldPack(String path) throws IOException {
        PackWorkspace disk = new PackWorkspace(state.resolve("world-drafts"), List.of("datapacks"));
        if (!path.startsWith("datapacks/") || !disk.isPack(path)) throw new IOException("Choose a world data pack");
        return disk;
    }

    byte[] exportWorldPack(String name) throws IOException {
        var record = worldHistory().record(name);
        Path snapshot = record.saveCurrent();
        try (var files = Files.walk(snapshot)) {
            return PackWorkspace.exportTree(snapshot, files.sorted().toList());
        } finally {
            PackWorkspace.deleteTree(snapshot);
        }
    }

    private WorldPackHistory worldHistory() throws IOException {
        return new WorldPackHistory(server.getWorldPath(LevelResource.DATAPACK_DIR).toAbsolutePath().normalize(),
                state.resolve("world-pack-history"));
    }

    CompletableFuture<JsonElement> applyWorld(String name, boolean rollback) throws IOException {
        if (!applying.compareAndSet(false, true)) throw new IOException("Another pack is being applied");
        try {
            var record = worldHistory().record(name);
            if (rollback && !Files.isDirectory(record.previous())) throw new IOException("This pack has no previous applied version");
            Path candidate = rollback ? WorldPackHistory.copy(record.previous(), record.home()) : record.saveCurrent();
            try {
                PackWorkspace.validate(candidate);
                preflight(candidate);
                record.replaceLive(candidate);
            } catch (IOException | RuntimeException error) {
                PackWorkspace.deleteTree(candidate);
                if (!rollback && Files.isDirectory(record.last())) {
                    throw new IOException(errorText(error) + "\nLast good pack is still active. Your draft remains in the editor workspace.", error);
                }
                throw error;
            }
            long cursor = diagnostics.cursor();
            List<String> before = new ArrayList<>();
            String packId = "file/" + name;
            var reload = server.<List<String>>submit(() -> {
                var repository = server.getPackRepository();
                before.addAll(repository.getSelectedIds());
                repository.reload();
                if (repository.getPack(packId) == null) throw new CompletionException(new IOException("Minecraft rejected " + name));
                List<String> selected = new ArrayList<>(before);
                if (!selected.contains(packId)) selected.add(packId);
                return selected;
            }).thenComposeAsync(server::reloadResources, worker);
            return reload.handleAsync((unused, failure) -> {
                var logs = diagnostics.since(cursor);
                try {
                    if (!server.isRunning()) {
                        record.restore();
                        return CompletableFuture.<JsonElement>failedFuture(new IOException("Server stopped during reload"));
                    }
                    if (failure == null && server.getPackRepository().getSelectedIds().contains(packId)
                            && logs.stream().noneMatch(GameDiagnostics::dataReloadError)) {
                        record.commit(candidate);
                        return CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(Map.of("pack", name, "logs", logs)));
                    }
                    String problem = failure == null
                            ? logs.stream().filter(GameDiagnostics::dataReloadError).map(GameDiagnostics.Message::text)
                                    .findFirst().orElse("Minecraft reported errors")
                            : errorText(failure);
                    boolean restored = Files.isDirectory(record.last());
                    record.restore();

                    return server.submit(() -> server.getPackRepository().reload())
                            .thenComposeAsync(value -> server.reloadResources(before), worker)
                            .thenCompose(value -> CompletableFuture.<JsonElement>failedFuture(new IOException(
                                    problem + (restored ? "\nLast good pack is still active. Your draft remains in the editor workspace." : ""))));
                } catch (IOException error) {
                    return CompletableFuture.<JsonElement>failedFuture(error);
                } finally {
                    try {
                        PackWorkspace.deleteTree(candidate);
                    } catch (IOException cleanup) {
                        LOG.debug("Could not remove temporary pack snapshot", cleanup);
                    }
                }
            }, worker).thenCompose(future -> future).whenComplete((value, error) -> applying.set(false));
        } catch (IOException | RuntimeException error) {
            applying.set(false);
            throw error;
        }
    }

    CompletableFuture<JsonElement> apply(PackWorkspace packs, String path, boolean local, boolean rollback) throws IOException {
        if (!path.startsWith("datapacks/") || !packs.isPack(path)) throw new IOException("Choose a data pack");
        Path pack = packs.resolve(path);
        if (!applying.compareAndSet(false, true)) throw new IOException("Another pack is being applied");
        try {
            Path deploymentRoot = Files.createDirectories(state.resolve("published"));
            PackDeployment deployment = new PackDeployment(server.getWorldPath(LevelResource.DATAPACK_DIR).toAbsolutePath().normalize(),
                    deploymentRoot, (local ? "local-" : "shared-") + pack.getFileName());
            Path candidate = rollback ? null : packs.snapshot(path, deploymentRoot);
            try {
                if (candidate == null) deployment.stagePrevious();
                else {
                    preflight(candidate);
                    deployment.stage(candidate);
                }
            } finally {
                if (candidate != null) PackWorkspace.deleteTree(candidate);
            }
            var oldSelection = new ArrayList<String>();
            long cursor = diagnostics.cursor();
            CompletableFuture<Void> reload = server.<List<String>>submit(() -> {
                var repository = server.getPackRepository();
                oldSelection.addAll(repository.getSelectedIds());
                repository.reload();
                if (repository.getPack(deployment.packId()) == null) {
                    throw new CompletionException(new IOException("Minecraft rejected pack metadata for " + path));
                }
                List<String> wanted = new ArrayList<>(oldSelection);
                if (!wanted.contains(deployment.packId())) wanted.add(deployment.packId());
                return wanted;
            }).thenComposeAsync(server::reloadResources, worker);
            return reload.handleAsync((unused, failure) -> {
                boolean error = diagnostics.since(cursor).stream().anyMatch(GameDiagnostics::dataReloadError);
                if (!server.isRunning()) {
                    try {
                        deployment.abort();
                    } catch (IOException restoreError) {
                        return CompletableFuture.<JsonElement>failedFuture(restoreError);
                    }
                    return CompletableFuture.<JsonElement>failedFuture(new IOException("Server stopped during reload"));
                }
                if (failure == null && !error && server.getPackRepository().getSelectedIds().contains(deployment.packId())) {
                    try {
                        deployment.commit();
                        return CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(
                                Map.of("pack", path, "logs", List.of())));
                    } catch (IOException e) {
                        return CompletableFuture.<JsonElement>failedFuture(e);
                    }
                }
                String reason = failure != null ? errorText(failure) : diagnostics.since(cursor).stream()
                        .filter(GameDiagnostics::dataReloadError).map(GameDiagnostics.Message::text)
                        .findFirst().orElse("Minecraft could not reload the data pack");
                try {
                    deployment.abort();
                } catch (IOException e) {
                    return CompletableFuture.<JsonElement>failedFuture(
                            new IOException(reason + "; previous pack could not be restored on disk", e));
                }
                return server.submit(() -> server.getPackRepository().reload())
                        .thenComposeAsync(value -> server.reloadResources(oldSelection), worker)
                        .handle((value, restoreFailure) -> CompletableFuture.<JsonElement>failedFuture(new IOException(
                                reason + (restoreFailure == null
                                        ? "\nPrevious pack restored"
                                        : "\nPrevious pack files restored, but Minecraft could not reload them"),
                                restoreFailure)))
                        .thenCompose(future -> future);
            }, worker).thenCompose(future -> future).whenComplete((value, error) -> applying.set(false));
        } catch (IOException | RuntimeException error) {
            applying.set(false);
            throw error;
        }
    }

    private void preflight(Path candidate) throws IOException {
        var dispatcher = server.getCommands().getDispatcher();
        CommandSourceStack source = Commands.createCompilationContext(server.getFunctionCompilationPermissions());
        try (var files = Files.walk(candidate)) {
            for (Path file : files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".mcfunction")).toList()) {
                Path path = candidate.relativize(file);
                int data = -1;
                for (int i = 0; i + 3 < path.getNameCount(); i++) {
                    if (path.getName(i).toString().equals("data") && path.getName(i + 2).toString().equals("function")) {
                        data = i;
                        break;
                    }
                }
                if (data < 0) continue;
                String name = path.subpath(data + 3, path.getNameCount()).toString().replace('\\', '/');
                try {
                    CommandFunction.fromLines(Identifier.fromNamespaceAndPath(path.getName(data + 1).toString(),
                            name.substring(0, name.length() - ".mcfunction".length())), dispatcher, source, Files.readAllLines(file));
                } catch (RuntimeException error) {
                    throw new IOException(path.toString().replace('\\', '/') + ": " + errorText(error), error);
                }
            }
        }
    }
}
