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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.LevelResource;

final class WorkspaceSession implements AutoCloseable {
    private static final int MAX_ASSEMBLIES = 4;
    private static final int MAX_PENDING_REQUESTS = 32;
    private static final long MAX_PENDING_BYTES = 4L * WorkspaceWire.MAX_MESSAGE;
    private static final long BUDGET_RETENTION = TimeUnit.MINUTES.toNanos(1);
    private final MinecraftServer server;
    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_PENDING_REQUESTS),
            Thread.ofPlatform().daemon().name("ExpertDataCode workspace").factory());
    private final GameDiagnostics diagnostics = new GameDiagnostics("ExpertDataCode server");
    private final Map<UUID, PendingUpload> assemblies = new LinkedHashMap<>();
    private final Map<UUID, Connection> inFlight = new HashMap<>();
    private final Map<UUID, RequestBudget> budgets = new HashMap<>();
    private final Map<UUID, RequestBudget> guests = new HashMap<>();
    private final Map<UUID, Connection> connections = new HashMap<>();
    private final WorkspaceRequests requests;
    private final CompletableFuture<SharedWorkspace> workspace;
    private int pendingRequests;
    private long pendingBytes;

    WorkspaceSession(MinecraftServer server) {
        this.server = server;
        Path state = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().resolve("expertdata");
        requests = new WorkspaceRequests(server, state, worker, diagnostics);
        workspace = CompletableFuture.supplyAsync(() -> {
            try {
                requests.recover();
                return new SharedWorkspace(state);
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        }, worker);
    }

    SharedWorkspace.Actor actor(ServerPlayer player) {
        return actor(server, player);
    }

    static SharedWorkspace.Actor actor(MinecraftServer server, ServerPlayer player) {
        return new SharedWorkspace.Actor(player.getUUID(), player.getGameProfile().name(),
                server.isSingleplayerOwner(new NameAndId(player.getGameProfile()))
                        || Commands.LEVEL_OWNERS.check(player.permissions()));
    }

    void receive(ServerPlayer player, WorkspaceWire.Request packet) {
        UUID id = player.getUUID();
        if (server.getPlayerList().getPlayer(id) != player
                || !ServerPlayNetworking.canSend(player, WorkspaceWire.Response.TYPE)) return;
        Connection previous = connections.get(id);
        if (previous != null && previous.player != player) disconnect(previous.player);
        try {
            if (packet.offset() == 0) {
                startRequest(player, packet);
                return;
            }
            PendingUpload upload = assemblies.get(id);
            if (upload == null || upload.connection.player != player) return;
            byte[] bytes = upload.assembly.add(packet.message(), packet.offset(), packet.total(), packet.bytes());
            if (bytes == null) return;
            assemblies.remove(id);
            dispatch(upload.connection, packet.message(), bytes);
        } catch (IOException error) {
            if (packet.offset() != 0) {
                PendingUpload upload = assemblies.remove(id);
                if (upload != null) release(upload.bytes);
            }
            respond(player, packet.message(), null, error);
        }
    }

    private void startRequest(ServerPlayer player, WorkspaceWire.Request packet) throws IOException {
        UUID id = player.getUUID();
        if (inFlight.containsKey(id) || assemblies.containsKey(id)) {
            throw new IOException("Workspace request already in progress");
        }
        boolean guest = !hasUploadPriority(actor(player));
        if (guest && (packet.total() > 4096 || pendingRequests >= 4)) {
            throw new IOException("Guest request limit exceeded");
        }
        var limits = guest ? guests : budgets;
        if (!limits.computeIfAbsent(id, key -> new RequestBudget(guest)).take()) {
            throw new IOException("Workspace request rate exceeded");
        }
        var assembly = new WorkspaceWire.Assembly(packet.message(), packet.total());
        byte[] bytes = assembly.add(packet.message(), 0, packet.total(), packet.bytes());
        if (bytes == null && assemblies.size() >= MAX_ASSEMBLIES && !makeRoomFor(actor(player), packet.total())) {
            throw new IOException("Too many concurrent uploads");
        }
        reserve(packet.total());
        Connection connection = connections.computeIfAbsent(id, key -> new Connection(player));
        if (bytes == null) {
            assemblies.put(id, new PendingUpload(assembly, connection, packet.message(), packet.total()));
        } else {
            dispatch(connection, packet.message(), bytes);
        }
    }

    private void dispatch(Connection connection, UUID message, byte[] bytes) {
        ServerPlayer player = connection.player;
        UUID id = player.getUUID();
        int size = bytes.length;
        inFlight.put(id, connection);
        CompletableFuture<JsonElement> response;
        try {

            response = workspace.thenComposeAsync(ws -> connection.disconnected
                    ? CompletableFuture.failedFuture(new IOException("Player disconnected"))
                    : requests.dispatch(ws, currentActor(player), player, bytes), worker);
        } catch (RuntimeException error) {
            response = CompletableFuture.failedFuture(error);
        }
        response.whenCompleteAsync((result, error) -> {
            inFlight.remove(id, connection);
            release(size);
            if (connection.disconnected) clearPresence(id);
            else if (server.getPlayerList().getPlayer(id) == player) respond(player, message, result, error);
        }, server);
    }

    void expireRequests() {
        var uploads = assemblies.values().iterator();
        while (uploads.hasNext()) {
            PendingUpload upload = uploads.next();
            if (!upload.assembly.expired()) continue;
            uploads.remove();
            release(upload.bytes);
        }
        long now = System.nanoTime();
        guests.entrySet().removeIf(entry -> now - entry.getValue().last > BUDGET_RETENTION);
        budgets.entrySet().removeIf(entry -> !assemblies.containsKey(entry.getKey())
                && !inFlight.containsKey(entry.getKey()) && now - entry.getValue().last > BUDGET_RETENTION);
    }

    private boolean makeRoomFor(SharedWorkspace.Actor actor, int bytes) {
        if (!hasUploadPriority(actor)) return false;
        var uploads = assemblies.entrySet().iterator();
        while (uploads.hasNext()) {
            var entry = uploads.next();
            PendingUpload upload = entry.getValue();
            if (pendingBytes - upload.bytes + bytes > MAX_PENDING_BYTES
                    || hasUploadPriority(actor(upload.connection.player))) continue;
            uploads.remove();
            release(upload.bytes);
            ServerPlayer displaced = upload.connection.player;
            if (server.getPlayerList().getPlayer(entry.getKey()) == displaced) {
                respond(displaced, upload.message, null,
                        new IOException("Workspace upload yielded to an authorized request"));
            }
            return true;
        }
        return false;
    }

    private boolean hasUploadPriority(SharedWorkspace.Actor actor) {
        if (actor.owner()) return true;
        if (!workspace.isDone() || workspace.isCompletedExceptionally()) return false;
        return workspace.getNow(null).hasAccess(actor);
    }

    private SharedWorkspace.Actor currentActor(ServerPlayer player) {
        return server.submit(() -> {
            if (server.getPlayerList().getPlayer(player.getUUID()) != player) {
                throw new CompletionException(new IOException("Player disconnected"));
            }
            return actor(player);
        }).orTimeout(10, TimeUnit.SECONDS).join();
    }

    CompletableFuture<JsonElement> workspaceAction(ServerPlayer player, SharedWorkspace.Actor actor, JsonObject request) {
        try {
            reserve(0);
        } catch (IOException error) {
            return CompletableFuture.failedFuture(error);
        }
        return workspace.thenApplyAsync(ws -> {
            try {
                return ws.action(player == null ? actor : currentActor(player), request);
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        }, worker).whenCompleteAsync((result, error) -> release(0), server);
    }

    private void respond(ServerPlayer player, UUID request, JsonElement result, Throwable error) {
        JsonObject response = new JsonObject();
        if (error == null) response.add("result", result);
        else {
            LOG.debug("Workspace request {} failed", request, error);
            response.addProperty("error", errorText(error));
            String code = WorkspaceFailure.code(error);
            if (code != null) response.addProperty("code", code);
        }
        byte[] data = response.toString().getBytes(StandardCharsets.UTF_8);
        if (data.length > WorkspaceWire.MAX_MESSAGE) data = "{\"error\":\"Workspace response too large\"}".getBytes(StandardCharsets.UTF_8);
        for (int offset = 0; offset < data.length; offset += WorkspaceWire.SERVER_CHUNK) {
            int end = Math.min(offset + WorkspaceWire.SERVER_CHUNK, data.length);
            ServerPlayNetworking.send(player, new WorkspaceWire.Response(request, offset, data.length, Arrays.copyOfRange(data, offset, end)));
        }
    }

    void disconnect(ServerPlayer player) {
        UUID id = player.getUUID();
        Connection connection = connections.get(id);
        if (connection == null) {
            clearPresence(id);
            return;
        }
        if (connection.player != player) return;
        connection.disconnected = true;
        connections.remove(id);
        PendingUpload upload = assemblies.remove(id);
        if (upload != null) release(upload.bytes);
        clearPresence(id);
    }

    private void clearPresence(UUID player) {
        if (workspace.isDone() && !workspace.isCompletedExceptionally()) workspace.join().disconnected(player);
    }

    @Override public void close() {
        diagnostics.close();
        worker.shutdownNow();
        try {
            if (worker.awaitTermination(5, TimeUnit.SECONDS)) requests.recover();
        } catch (IOException error) {
            LOG.error("Could not restore pending pack deployment", error);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void reserve(int bytes) throws IOException {
        if (pendingRequests >= MAX_PENDING_REQUESTS || pendingBytes + bytes > MAX_PENDING_BYTES) {
            throw new IOException("Too many concurrent workspace requests");
        }
        pendingRequests++;
        pendingBytes += bytes;
    }

    private void release(int bytes) {
        pendingRequests--;
        pendingBytes -= bytes;
    }

    private static final class RequestBudget {
        private long last = System.nanoTime();
        private final int capacity;
        private final double interval;
        private double tokens;

        private RequestBudget(boolean guest) {
            capacity = guest ? 6 : 24;
            interval = guest ? 500_000_000.0 : 5_000_000.0;
            tokens = capacity;
        }

        private boolean take() {
            long now = System.nanoTime();
            tokens = Math.min(capacity, tokens + (now - last) / interval);
            last = now;
            if (tokens < 1) return false;
            tokens--;
            return true;
        }
    }

    private static final class Connection {
        private final ServerPlayer player;
        private volatile boolean disconnected;

        private Connection(ServerPlayer player) {
            this.player = player;
        }
    }

    private record PendingUpload(WorkspaceWire.Assembly assembly, Connection connection, UUID message, int bytes) {}
}
