package ru.expertdatacode;

import io.netty.buffer.ByteBuf;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public final class WorkspaceWire {
    public static final int CLIENT_CHUNK = 28_000;
    public static final int SERVER_CHUNK = 250_000;
    public static final int MAX_MESSAGE = 23 * 1024 * 1024;
    private WorkspaceWire() {}

    public record Invitation(UUID token, UUID workspace, String sender) implements CustomPacketPayload {
        public static final Type<Invitation> TYPE = new Type<>(Identifier.fromNamespaceAndPath("expertdata", "invite"));
        public static final StreamCodec<FriendlyByteBuf, Invitation> CODEC = StreamCodec.of(
                (buf, packet) -> {
                    buf.writeUUID(packet.token);
                    buf.writeUUID(packet.workspace);
                    buf.writeUtf(packet.sender, 64);
                },
                buf -> new Invitation(buf.readUUID(), buf.readUUID(), buf.readUtf(64)));
        @Override public Type<Invitation> type() { return TYPE; }
    }

    public record Request(UUID message, int offset, int total, byte[] bytes) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(Identifier.fromNamespaceAndPath("expertdata", "request"));
        public static final StreamCodec<FriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, packet) -> write(buf, packet.message, packet.offset, packet.total, packet.bytes),
                buf -> new Request(buf.readUUID(), buf.readVarInt(), buf.readVarInt(), buf.readByteArray(CLIENT_CHUNK)));
        @Override public Type<Request> type() { return TYPE; }
    }

    public record Response(UUID message, int offset, int total, byte[] bytes) implements CustomPacketPayload {
        public static final Type<Response> TYPE = new Type<>(Identifier.fromNamespaceAndPath("expertdata", "response"));
        public static final StreamCodec<FriendlyByteBuf, Response> CODEC = StreamCodec.of(
                (buf, packet) -> write(buf, packet.message, packet.offset, packet.total, packet.bytes),
                buf -> new Response(buf.readUUID(), buf.readVarInt(), buf.readVarInt(), buf.readByteArray(SERVER_CHUNK)));
        @Override public Type<Response> type() { return TYPE; }
    }

    private static void write(FriendlyByteBuf buf, UUID id, int offset, int total, byte[] bytes) {
        buf.writeUUID(id);
        buf.writeVarInt(offset);
        buf.writeVarInt(total);
        buf.writeByteArray(bytes);
    }

    public static final class Assembly {
        private final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        private final UUID message;
        private final int total;
        private final long started = System.nanoTime();

        public Assembly(UUID message, int total) throws IOException {
            if (total <= 0 || total > MAX_MESSAGE) throw new IOException("Invalid workspace message size");
            this.message = message;
            this.total = total;
        }

        public boolean expired() {
            return System.nanoTime() - started > 20_000_000_000L;
        }

        public byte[] add(UUID id, int offset, int length, byte[] bytes) throws IOException {
            if (!message.equals(id) || length != total || offset != stream.size()
                    || bytes.length == 0 || bytes.length > total - offset || expired()) {
                throw new IOException("Invalid workspace message sequence");
            }
            stream.writeBytes(bytes);
            return stream.size() == total ? stream.toByteArray() : null;
        }
    }
}
