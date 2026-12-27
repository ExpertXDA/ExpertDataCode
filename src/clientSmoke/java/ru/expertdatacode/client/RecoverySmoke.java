package ru.expertdatacode.client;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.world.level.storage.LevelResource;
import org.lwjgl.glfw.GLFW;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.SharedWorkspace;

final class RecoverySmoke {
    private RecoverySmoke() {}

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = (owner == null ? ExpertDataCode.class : owner.getClass()).getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    static void queuedRevoke(ClientGameTestContext context, String id) throws Exception {
        var server = context.computeOnClient(game -> game.getSingleplayerServer());
        var session = field(null, "active");
        var worker = (ExecutorService) field(session, "worker");
        var space = (SharedWorkspace) ((CompletableFuture<?>) field(session, "workspace")).join();
        var gate = new CompletableFuture<Void>();
        var revoke = new JsonObject();
        revoke.addProperty("op", "grant");
        revoke.addProperty("target", id);
        revoke.add("rights", new com.google.gson.JsonArray());
        var owner = new SharedWorkspace.Actor(UUID.randomUUID(), "test", true);
        worker.submit(() -> {
            gate.get(10, TimeUnit.SECONDS);
            return space.action(owner, revoke);
        });
        var player = server.getPlayerList().getPlayer(UUID.fromString(id));
        var request = new JsonObject();
        request.addProperty("op", "list");
        request.addProperty("path", "datapacks");
        var method = session.getClass().getDeclaredMethod("workspaceAction",
                net.minecraft.server.level.ServerPlayer.class, SharedWorkspace.Actor.class, JsonObject.class);
        method.setAccessible(true);
        var actor = new SharedWorkspace.Actor(player.getUUID(), player.getGameProfile().name(), false);
        var result = (CompletableFuture<?>) method.invoke(session, player, actor, request);
        gate.complete(null);
        context.waitFor(game -> result.isDone(), 200);
        try {
            result.join();
            throw new AssertionError("Queued read survived revocation");
        } catch (java.util.concurrent.CompletionException expected) {
            if (!ExpertDataCode.errorText(expected).contains("VIEW")) throw expected;
        }
        System.out.println("ExpertDataCode verified queued request rejected after revoke");
    }

    static void run(ClientGameTestContext context, String firstWorld) throws Exception {
        var world = context.worldBuilder().create();
        try {
            Path live = context.computeOnClient(game -> game.getSingleplayerServer().getWorldPath(LevelResource.DATAPACK_DIR));
            context.getInput().pressKey(GLFW.GLFW_KEY_F8);
            context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null, 1200);
            WorkbenchSmoke.call(context, "worldCreate", "datapacks/demo", false);
            var stale = new JsonObject();
            stale.addProperty("op", "worldApply");
            stale.addProperty("workspace", firstWorld);
            stale.addProperty("name", "demo");
            try {
                WorkbenchSmoke.call(context, stale);
                throw new AssertionError("A request from another world was accepted");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("world")) throw expected;
            }
            if (Files.exists(live.resolve("demo"))) throw new AssertionError("Stale request changed the second world");
            WorkbenchSmoke.callWorld(context, "worldApply", "demo");
            Path draft = live.getParent().resolve("expertdata/world-drafts/datapacks/demo/data/demo/function/hello.mcfunction");
            Path original = live.resolve("demo/data/demo/function/hello.mcfunction");
            String before = Files.readString(original);
            Files.writeString(draft, "say new version");
            var stopped = new CompletableFuture<Void>();
            net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.START_DATA_PACK_RELOAD.register((server, resources) -> {
                if (stopped.complete(null)) server.halt(false);
            });
            try {
                WorkbenchSmoke.callWorld(context, "worldApply", "demo");
            } catch (IOException expected) {
                if (!stopped.isDone()) throw expected;
            }
            context.waitFor(game -> game.getSingleplayerServer() == null, 400);
            context.waitTicks(10);
            if (!Files.readString(original).equals(before) || !Files.readString(draft).equals("say new version")) {
                throw new AssertionError("Stopping during reload did not preserve the previous pack and draft");
            }
            context.runOnClient(game -> game.setScreen(new net.minecraft.client.gui.screens.TitleScreen()));
            context.waitForScreen(net.minecraft.client.gui.screens.TitleScreen.class);
            System.out.println("ExpertDataCode verified two worlds and shutdown during reload");
        } finally {
            if (context.computeOnClient(game -> game.getSingleplayerServer() != null)) world.close();
        }
    }
}
