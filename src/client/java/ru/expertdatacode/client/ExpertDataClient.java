package ru.expertdatacode.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelResource;
import org.lwjgl.glfw.GLFW;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.WorkspaceWire;

public final class ExpertDataClient implements ClientModInitializer {
    private final RemoteWorkspace remote = new RemoteWorkspace();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("ExpertDataCode runtime").factory());
    private final Path home = FabricLoader.getInstance().getGameDir().resolve("expertdata");
    private volatile LocalBridge bridge;
    private WorkbenchRuntime runtime;
    private CompletableFuture<URI> startup;
    private WorkbenchBrowser browser;
    private Path browserFolder;
    private KeyMapping open;
    private boolean openRequested;
    private volatile RuntimeAssets.Progress progress = RuntimeAssets.Progress.stage("starting");
    private int zoom;

    @Override public void onInitializeClient() {
        try {
            zoom = Math.clamp(Integer.parseInt(Files.readString(home.resolve("zoom")).strip()), -4, 6);
        } catch (IOException | NumberFormatException ignored) {
            zoom = 0;
        }
        open = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.expertdata.open", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_F8, KeyMapping.Category.register(Identifier.fromNamespaceAndPath("expertdata", "ide"))));
        ClientTickEvents.END_CLIENT_TICK.register(game -> {
            ResourcePreview.tick(game);
            if (openRequested) {
                openRequested = false;
                open(game, game.screen);
            }
            while (open.consumeClick()) if (game.screen == null) open(game, null);
        });
        ScreenEvents.AFTER_INIT.register((game, screen, width, height) -> {
            if (screen instanceof TitleScreen) {
                ScreenKeyboardEvents.afterKeyPress(screen).register((current, event) -> {
                    if (open.matches(event)) open(game, current);
                });
            }
        });
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
            dispatcher.register(ClientCommandManager.literal("expertide").executes(context -> {
                openRequested = true;
                return 1;
            })));
        ClientPlayNetworking.registerGlobalReceiver(WorkspaceWire.Response.TYPE, (packet, context) -> remote.receive(packet));
        ClientPlayConnectionEvents.DISCONNECT.register((listener, game) -> remote.disconnected(new IOException("Minecraft disconnected")));
        Identifier releaseBrowser = Identifier.fromNamespaceAndPath("expertdata", "release_browser");
        ClientLifecycleEvents.CLIENT_STOPPING.addPhaseOrdering(releaseBrowser, Event.DEFAULT_PHASE);
        ClientLifecycleEvents.CLIENT_STOPPING.register(releaseBrowser, game -> {
            if (browser != null) browser.close();
            if (runtime != null) runtime.close();
            if (bridge != null) bridge.close();
            worker.shutdownNow();
        });
    }

    RuntimeAssets.Progress progress() { return progress; }
    KeyMapping key() { return open; }
    RuntimeAssets.Plan plan() throws IOException { return RuntimeAssets.plan(home); }
    int zoom() { return zoom; }
    boolean preparing() { return startup != null && !startup.isDone(); }

    CompletableFuture<Void> checkpoint(Path workspace) {
        Minecraft game = Minecraft.getInstance();
        if (game.getSingleplayerServer() == null || game.level == null || !workspace.equals(folder(game))) {
            return CompletableFuture.completedFuture(null);
        }
        var request = new com.google.gson.JsonObject();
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
                ru.expertdatacode.PackWorkspace.writeAtomic(home.resolve("zoom"), Integer.toString(saved).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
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

    private void open(Minecraft game, Screen parent) {
        if (!(parent instanceof WorkbenchScreen)) {
            KeyMapping.releaseAll();
            game.setScreen(new WorkbenchScreen(this, parent, folder(game)));
        }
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
                if (bridge == null) bridge = new LocalBridge(home, remote);
                return running.start(bridge.endpoint(), installation, value -> progress = RuntimeAssets.Progress.stage("starting"));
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

    public static boolean routeKey(Minecraft game, KeyEvent event, int action) {
        if (!(game.screen instanceof WorkbenchScreen ide)) return false;
        if (action == GLFW.GLFW_RELEASE) ide.keyReleased(event);
        else if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) ide.keyPressed(event);
        return true;
    }

    public static void resourceReloadFailed(Throwable failure) { ResourcePreview.failed(failure); }
}
