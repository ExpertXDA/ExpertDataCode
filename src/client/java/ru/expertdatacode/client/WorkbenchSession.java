package ru.expertdatacode.client;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.storage.LevelResource;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.PackWorkspace;

final class WorkbenchSession implements AutoCloseable {
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("ExpertDataCode runtime").factory());
    private final RemoteWorkspace remote;
    private final Path home;
    private LocalBridge bridge;
    private boolean closed;
    private WorkbenchRuntime runtime;
    private CompletableFuture<URI> startup;
    private WorkbenchBrowser browser;
    private Path browserFolder;
    private volatile RuntimeAssets.Progress progress = RuntimeAssets.Progress.stage("starting");
    private int zoom;

    WorkbenchSession(Path home, RemoteWorkspace remote) {
        this.remote = remote;
        this.home = home;
        try {
            zoom = Math.clamp(Integer.parseInt(Files.readString(home.resolve("zoom")).strip()), -4, 6);
        } catch (IOException | NumberFormatException ignored) {
            zoom = 0;
        }
    }

    RuntimeAssets.Progress progress() { return progress; }
    RuntimeAssets.Plan plan() throws IOException { return RuntimeAssets.plan(home); }
    int zoom() { return zoom; }
    boolean preparing() { return startup != null && !startup.isDone(); }

    CompletableFuture<Void> checkpoint(Path workspace) {
        Minecraft game = Minecraft.getInstance();
        if (game.getSingleplayerServer() == null || game.level == null || !workspace.equals(folder(game))) {
            return CompletableFuture.completedFuture(null);
        }
        var request = new JsonObject();
        request.addProperty("op", "worldPrepare");
        return remote.request(request).handle((value, error) -> {
            if (error != null) ExpertDataCode.LOG.debug("Could not checkpoint the current world's packs", error);
            return null;
        });
    }

    void zoom(int value) {
        zoom = Math.clamp(value, -4, 6);
        if (browser != null) browser.browser().getCefBrowser().setZoomLevel(zoom);
        int saved = zoom;
        worker.execute(() -> {
            try {
                PackWorkspace.writeAtomic(home.resolve("zoom"), Integer.toString(saved).getBytes(StandardCharsets.US_ASCII));
            } catch (IOException error) {
                ExpertDataCode.LOG.debug("Could not save Workbench zoom", error);
            }
        });
    }

    static Path folder(Minecraft game) {
        var integrated = game.getSingleplayerServer();
        return (integrated == null || game.level == null ? FabricLoader.getInstance().getGameDir()
                : integrated.getWorldPath(LevelResource.DATAPACK_DIR)).toAbsolutePath().normalize();
    }

    CompletableFuture<URI> prepare(RuntimeAssets.Plan plan, boolean allowDownload) {
        if (startup != null && !startup.isCompletedExceptionally()
                && (!startup.isDone() || (runtime != null && runtime.running()))) return startup;
        if (browser != null) {
            browser.close();
            browser = null;
            browserFolder = null;
        }
        if (runtime != null) runtime.close();
        runtime = new WorkbenchRuntime(home);
        WorkbenchRuntime running = runtime;
        startup = CompletableFuture.supplyAsync(() -> {
            try {
                Path installation = RuntimeAssets.ensure(plan, allowDownload, value -> progress = value);
                progress = RuntimeAssets.Progress.stage("chromium");
                WorkbenchBrowser.ready().get();
                Path endpoint = endpoint();
                progress = RuntimeAssets.Progress.stage("starting");
                return running.start(endpoint, installation);
            } catch (Exception error) {
                running.close();
                ExpertDataCode.LOG.error("ExpertDataCode Workbench could not start", error);
                throw new CompletionException(error);
            }
        }, worker);
        return startup;
    }

    WorkbenchBrowser browser(URI origin, Path folder) {
        URI target = WorkbenchRuntime.folder(origin, folder);
        if (browser == null) browser = new WorkbenchBrowser(target, runtime.installation());
        else if (!folder.equals(browserFolder)) browser.browser().getCefBrowser().loadURL(target.toASCIIString());
        browserFolder = folder;
        return browser;
    }

    private synchronized Path endpoint() throws IOException {
        if (closed) throw new IOException("Minecraft is shutting down");
        if (bridge == null) bridge = new LocalBridge(home, remote);
        return bridge.endpoint();
    }

    @Override public void close() {
        LocalBridge activeBridge;
        synchronized (this) {
            if (closed) return;
            closed = true;
            activeBridge = bridge;
        }
        if (browser != null) browser.close();
        if (runtime != null) runtime.close();
        if (activeBridge != null) activeBridge.close();
        worker.shutdownNow();
    }
}
