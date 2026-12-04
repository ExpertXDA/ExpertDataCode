package ru.expertdatacode;

import static ru.expertdatacode.ExpertDataCode.LOG;
import static ru.expertdatacode.ExpertDataCode.errorText;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.LevelResource;

final class WorkspaceSession implements AutoCloseable {
    private final MinecraftServer server;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("ExpertDataCode workspace").factory());
    private final GameDiagnostics diagnostics = new GameDiagnostics("ExpertDataCode server");
    private final Map<UUID, WorkspaceWire.Assembly> assemblies = new HashMap<>();
    private final Map<UUID, CompletableFuture<JsonElement>> inFlight = new HashMap<>();
    private final Map<UUID, RequestBudget> budgets = new HashMap<>();
    private final WorkspaceRequests requests;
    private final CompletableFuture<SharedWorkspace> workspace;

    WorkspaceSession(MinecraftServer server) {
        this.server = server;
        Path state = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().resolve("expertdata");
        requests = new WorkspaceRequests(server, state, worker, diagnostics);
        workspace = CompletableFuture.supplyAsync(() -> {
            try {
                return new SharedWorkspace(state);
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        }, worker);
    }

    SharedWorkspace.Actor actor(ServerPlayer player) {
        return new SharedWorkspace.Actor(player.getUUID(), player.getGameProfile().name(),
                server.isSingleplayerOwner(new NameAndId(player.getGameProfile()))
                        || Commands.LEVEL_OWNERS.check(player.permissions()));
    }

    void receive(ServerPlayer player, WorkspaceWire.Request packet) {
        UUID id = player.getUUID();
        if (!ServerPlayNetworking.canSend(player, WorkspaceWire.Response.TYPE)) return;
        try {
            if (packet.offset() == 0) {
                if (inFlight.containsKey(id) || assemblies.containsKey(id)) {
                    respond(player, packet.message(), null, new IOException("Workspace request already in progress"));
                    return;
                }
                if (!budgets.computeIfAbsent(id, key -> new RequestBudget()).take()) {
                    respond(player, packet.message(), null, new IOException("Workspace request rate exceeded"));
                    return;
                }
                if (assemblies.size() >= 4 || inFlight.size() >= 32) {
                    respond(player, packet.message(), null, new IOException("Too many concurrent uploads"));
                    return;
                }
                assemblies.put(id, new WorkspaceWire.Assembly(packet.message(), packet.total()));
            }
            WorkspaceWire.Assembly assembly = assemblies.get(id);
            if (assembly == null) return;
            byte[] bytes = assembly.add(packet.message(), packet.offset(), packet.total(), packet.bytes());
            if (bytes == null) return;
            assemblies.remove(id);
            var actor = actor(player);
            var response = workspace.thenComposeAsync(ws -> requests.dispatch(ws, actor, player, bytes), worker);
            inFlight.put(id, response);
            response.whenCompleteAsync((result, error) -> {
                if (!inFlight.remove(id, response)) return;
                if (server.getPlayerList().getPlayer(id) == player) respond(player, packet.message(), result, error);
            }, server);
        } catch (IOException error) {
            assemblies.remove(id);
            respond(player, packet.message(), null, error);
        }
    }

    void expireRequests() {
        assemblies.values().removeIf(WorkspaceWire.Assembly::expired);
    }

    CompletableFuture<JsonElement> workspaceAction(SharedWorkspace.Actor actor, JsonObject request) {
        return workspace.thenApplyAsync(ws -> {
            try {
                return ws.action(actor, request);
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        }, worker);
    }

    private void respond(ServerPlayer player, UUID request, JsonElement result, Throwable error) {
        JsonObject response = new JsonObject();
        if (error == null) response.add("result", result);
        else {
            LOG.debug("Workspace request {} failed", request, error);
            response.addProperty("error", errorText(error));
        }
        byte[] data = response.toString().getBytes(StandardCharsets.UTF_8);
        if (data.length > WorkspaceWire.MAX_MESSAGE) data = "{\"error\":\"Workspace response too large\"}".getBytes(StandardCharsets.UTF_8);
        for (int offset = 0; offset < data.length; offset += WorkspaceWire.SERVER_CHUNK) {
            int end = Math.min(offset + WorkspaceWire.SERVER_CHUNK, data.length);
            ServerPlayNetworking.send(player, new WorkspaceWire.Response(request, offset, data.length, Arrays.copyOfRange(data, offset, end)));
        }
    }

    void disconnect(UUID player) {
        assemblies.remove(player);
        inFlight.remove(player);
        budgets.remove(player);
        workspace.thenAcceptAsync(value -> value.disconnected(player), worker);
    }

    @Override public void close() {
        diagnostics.close();
        worker.shutdown();
    }

    private static final class RequestBudget {
        private long last = System.nanoTime();
        private double tokens = 24;

        private boolean take() {
            long now = System.nanoTime();
            tokens = Math.min(24, tokens + (now - last) / 5_000_000.0);
            last = now;
            if (tokens < 1) return false;
            tokens--;
            return true;
        }
    }
}
