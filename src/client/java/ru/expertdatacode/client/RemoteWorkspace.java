package ru.expertdatacode.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import ru.expertdatacode.WorkspaceWire;

final class RemoteWorkspace {
    volatile String worldId = "";
    private Pending pending;
    private volatile long generation;
    private CompletableFuture<?> tail = CompletableFuture.completedFuture(null);

    synchronized CompletableFuture<JsonElement> request(JsonObject request) {
        long session = generation;
        CompletableFuture<JsonElement> next = tail.handle((value, error) -> null)
                .thenCompose(unused -> Minecraft.getInstance().submit(() -> session == generation
                        ? send(request) : CompletableFuture.<JsonElement>failedFuture(new IOException("Minecraft disconnected")))
                        .thenCompose(value -> value));
        tail = next;
        return next;
    }

    private CompletableFuture<JsonElement> send(JsonObject request) {
        if (Minecraft.getInstance().getConnection() == null || !ClientPlayNetworking.canSend(WorkspaceWire.Request.TYPE)) {
            return CompletableFuture.failedFuture(new IOException("Join a world with ExpertDataCode installed"));
        }
        byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > WorkspaceWire.MAX_MESSAGE) return CompletableFuture.failedFuture(new IOException("Message too large"));
        UUID message = UUID.randomUUID();
        CompletableFuture<JsonElement> result = new CompletableFuture<>();
        pending = new Pending(message, result);
        for (int offset = 0; offset < bytes.length; offset += WorkspaceWire.CLIENT_CHUNK) {
            int end = Math.min(offset + WorkspaceWire.CLIENT_CHUNK, bytes.length);
            ClientPlayNetworking.send(new WorkspaceWire.Request(message, offset, bytes.length, Arrays.copyOfRange(bytes, offset, end)));
        }
        String op = request.get("op").getAsString();
        return isDeployment(op) ? result : result.orTimeout(15, TimeUnit.SECONDS);
    }

    static boolean isDeployment(String op) {
        return switch (op) {
            case "apply", "rollback", "worldApply", "worldRollback" -> true;
            default -> false;
        };
    }

    void receive(WorkspaceWire.Response response) {
        if (pending == null || !pending.id.equals(response.message())) return;
        try {
            if (response.offset() == 0) pending.assembly = new WorkspaceWire.Assembly(response.message(), response.total());
            if (pending.assembly == null) throw new IOException("Missing response header");
            byte[] data = pending.assembly.add(response.message(), response.offset(), response.total(), response.bytes());
            if (data == null) return;
            JsonObject message = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
            Pending done = pending;
            pending = null;
            if (message.has("error")) done.future.completeExceptionally(new ru.expertdatacode.WorkspaceFailure(message.has("code") ? message.get("code").getAsString() : null, message.get("error").getAsString()));
            else done.future.complete(message.get("result"));
        } catch (RuntimeException | IOException error) {
            disconnected(error);
        }
    }

    void disconnected(Exception error) {
        generation++;
        worldId = "";
        Pending old = pending;
        pending = null;
        if (old != null) old.future.completeExceptionally(error);
    }

    private static final class Pending {
        private final UUID id;
        private final CompletableFuture<JsonElement> future;
        private WorkspaceWire.Assembly assembly;
        private Pending(UUID id, CompletableFuture<JsonElement> future) {
            this.id = id;
            this.future = future;
        }
    }
}
