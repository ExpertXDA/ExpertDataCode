package ru.expertdatacode.client;

import com.google.gson.JsonElement;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LoadingOverlay;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.GameDiagnostics;
import ru.expertdatacode.PackDeployment;
import ru.expertdatacode.PackWorkspace;
import ru.expertdatacode.SharedWorkspace;

final class ResourcePreview {
    private static volatile CompletableFuture<Void> reloadSignal;
    private static volatile Throwable vanillaFailure;
    private final Path state;
    private final GameDiagnostics diagnostics;
    private final PackWorkspace drafts;
    private final AtomicBoolean applying = new AtomicBoolean();

    ResourcePreview(Path state, GameDiagnostics diagnostics, PackWorkspace drafts) {
        this.state = state;
        this.diagnostics = diagnostics;
        this.drafts = drafts;
    }

    PackWorkspace drafts() { return drafts; }

    CompletableFuture<JsonElement> apply(String path, boolean local, byte[] zip, boolean rollback) throws IOException {
        if (!path.startsWith("resourcepacks/") || !drafts.isPack(path)) throw new IOException("Choose a resource pack");
        Path pack = drafts.resolve(path);
        if (!applying.compareAndSet(false, true)) throw new IOException("Another resource pack is being applied");
        Minecraft game = Minecraft.getInstance();
        try {
            Files.createDirectories(state);
            PackDeployment deploy = new PackDeployment(game.getResourcePackDirectory().toAbsolutePath().normalize(),
                    state, (local ? "local-" : "shared-") + pack.getFileName());
            Path imported = zip == null ? null : Files.createTempDirectory(state, "preview-import-");
            try {
                if (rollback) deploy.stagePrevious();
                else {
                    PackWorkspace source = drafts;
                    if (imported != null) {
                        source = new PackWorkspace(imported.resolve("draft"));
                        source.importZip(path, zip);
                    }
                    Path staged = source.snapshot(path, state);
                    try {
                        deploy.stage(staged);
                    } finally {
                        PackWorkspace.deleteTree(staged);
                    }
                }
            } finally {
                if (imported != null) PackWorkspace.deleteTree(imported);
            }
            var old = new ArrayList<String>();
            long cursor = diagnostics.cursor();
            return game.submit(() -> {
                var repository = game.getResourcePackRepository();
                old.addAll(repository.getSelectedIds());
                repository.reload();
                if (repository.getPack(deploy.packId()) == null) {
                    return CompletableFuture.<Void>failedFuture(new IOException("Minecraft rejected pack metadata for " + path));
                }
                var selection = new ArrayList<>(old);
                if (!selection.contains(deploy.packId())) selection.add(deploy.packId());
                repository.setSelected(selection);
                return signalReload(game);
            }).thenCompose(future -> future).handleAsync((unused, failure) -> {
                List<GameDiagnostics.Message> notes = diagnostics.since(cursor);
                boolean rejected = notes.stream().anyMatch(GameDiagnostics::resourceReloadError);
                try {
                    if (failure == null && !rejected) {
                        deploy.commit();
                        return CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(Map.of("pack", path, "logs", notes)));
                    }
                    deploy.abort();
                    String reason = failure == null
                            ? notes.stream().filter(event -> event.level().equals("ERROR")).map(GameDiagnostics.Message::text)
                                .findFirst().orElse("Resource reload reported an error")
                            : ExpertDataCode.errorText(failure);
                    return game.submit(() -> {
                        var repository = game.getResourcePackRepository();
                        repository.reload();
                        repository.setSelected(old);
                        return signalReload(game);
                    }).thenCompose(future -> future)
                      .thenCompose(value -> CompletableFuture.<JsonElement>failedFuture(new IOException(reason + "\nPrevious pack restored")));
                } catch (IOException error) {
                    return CompletableFuture.<JsonElement>failedFuture(error);
                }
            }).thenCompose(future -> future).whenComplete((value, error) -> applying.set(false));
        } catch (IOException | RuntimeException error) {
            applying.set(false);
            throw error;
        }
    }

    private static CompletableFuture<Void> signalReload(Minecraft game) {
        CompletableFuture<Void> signal = new CompletableFuture<>();
        vanillaFailure = null;
        reloadSignal = signal;
        game.reloadResourcePacks().whenComplete((value, error) -> {
            if (error == null) signal.complete(null);
            else signal.completeExceptionally(error);
        });
        return signal.orTimeout(45, java.util.concurrent.TimeUnit.SECONDS);
    }

    static void failed(Throwable failure) {
        if (reloadSignal != null && !reloadSignal.isDone()) vanillaFailure = failure;
    }

    static void tick(Minecraft game) {
        if (vanillaFailure != null && reloadSignal != null && !(game.getOverlay() instanceof LoadingOverlay)) {
            Throwable error = vanillaFailure;
            vanillaFailure = null;
            reloadSignal.completeExceptionally(error);
        }
    }
}
