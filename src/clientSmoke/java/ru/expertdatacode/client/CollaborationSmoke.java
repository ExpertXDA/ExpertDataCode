package ru.expertdatacode.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.ClientLevel;
import ru.expertdatacode.WorkspaceWire;

final class CollaborationSmoke {
    private static final String DOCUMENT = "datapacks/shared/data/shared/function/hello.mcfunction";
    private static final String HOST_LINE = "# host\n";
    private static final String PEER_LINE = "# peer\n";

    private CollaborationSmoke() {}

    static void host(ClientGameTestContext context, Observation grant, Observation observe) throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, loopback)) {
            port = socket.getLocalPort();
        }
        var server = context.computeOnClient(game -> game.getSingleplayerServer());
        var listener = server.submit(() -> {
            try {
                server.setUsesAuthentication(false);
                server.getConnection().startTcpServerListener(loopback, port);
            } catch (IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        });
        context.waitFor(game -> listener.isDone(), 200);
        listener.get();

        Path launch = Files.createTempDirectory(FabricLoader.getInstance().getGameDir(), "peer-");
        Files.writeString(launch.resolve("port"), Integer.toString(port));
        Process peer = startPeer(launch);
        try {
            Path identity = signal(context, launch, "requested", peer);
            String player = Files.readString(identity);
            JsonObject requests = WorkbenchSmoke.call(context, request("requests")).getAsJsonObject();
            if (!requests.has(player)) throw new AssertionError("The live access request didn't reach the owner");
            grant.verify();
            Files.createFile(launch.resolve("granted"));

            signal(context, launch, "reading", peer);
            JsonObject status = WorkbenchSmoke.call(context, request("status")).getAsJsonObject();
            JsonObject base = WorkbenchSmoke.call(context, request("document")).getAsJsonObject();
            String workspace = status.get("workspace").getAsString();
            WorkbenchSmoke.call(context, patch(workspace, base, 0, HOST_LINE));
            Files.createFile(launch.resolve("edited"));

            signal(context, launch, "presence", peer);
            JsonObject merged = WorkbenchSmoke.call(context, request("document")).getAsJsonObject();
            String text = merged.get("text").getAsString();
            if (!text.equals(HOST_LINE + base.get("text").getAsString() + PEER_LINE)) {
                throw new AssertionError("Two actual players did not converge: " + text);
            }
            JsonArray presence = WorkbenchSmoke.call(context, request("presence")).getAsJsonArray();
            boolean selection = false;
            for (var entry : presence) {
                JsonObject item = entry.getAsJsonObject();
                if (item.get("id").getAsString().equals(player)
                        && item.get("path").getAsString().equals(DOCUMENT)
                        && item.get("anchor").getAsInt() == 0 && item.get("active").getAsInt() == 2) {
                    selection = true;
                }
            }
            if (!selection) throw new AssertionError("Peer selection did not reach the owner");
            observe.verify();
            grant(context, player);
            Files.createFile(launch.resolve("revoked"));
            signal(context, launch, "done", peer);
            context.waitFor(game -> !peer.isAlive(), 500);
            if (peer.exitValue() != 0) throw new AssertionError("The test Minecraft peer failed, see " + launch.resolve("peer.log"));
            System.out.println("ExpertDataCode verified two live Minecraft players: access request, grant, merge, selection and revoke");
        } finally {
            if (peer.isAlive()) {
                peer.descendants().forEach(ProcessHandle::destroyForcibly);
                peer.destroyForcibly();
            }
        }
    }

    static void peer(ClientGameTestContext context, Path launch) throws Exception {
        String address = "127.0.0.1:" + Files.readString(launch.resolve("port"));
        context.runOnClient(game -> ConnectScreen.startConnecting(new TitleScreen(), game, ServerAddress.parseString(address),
                new ServerData("ExpertDataCode smoke", address, ServerData.Type.OTHER), false, null));
        context.waitFor(game -> game.player != null && game.level != null && game.screen == null, 600);

        RemoteWorkspace remote = new RemoteWorkspace();
        context.runOnClient(game -> {
            ClientPlayNetworking.unregisterReceiver(WorkspaceWire.Response.TYPE.id());
            if (!ClientPlayNetworking.registerReceiver(WorkspaceWire.Response.TYPE, (packet, network) -> remote.receive(packet))) {
                throw new AssertionError("Could not register the peer response callback");
            }
        });
        try {
            JsonObject initial = peerCall(context, remote, request("status")).getAsJsonObject();
            denied(context, remote, "VIEW");
            peerCall(context, remote, request("request"));
            Files.writeString(launch.resolve("requested"), initial.get("player").getAsString());
            signal(context, launch, "granted", null);

            JsonObject base = peerCall(context, remote, request("document")).getAsJsonObject();
            Files.createFile(launch.resolve("reading"));
            signal(context, launch, "edited", null);

            var change = patch(initial.get("workspace").getAsString(), base, base.get("text").getAsString().length(), PEER_LINE);
            JsonObject merged = peerCall(context, remote, change).getAsJsonObject();
            if (!merged.get("text").getAsString().contains(HOST_LINE)) throw new AssertionError("Peer lost the owner's edit");
            var presence = request("presence");
            presence.add("revision", merged.get("revision"));
            presence.addProperty("anchor", 0);
            presence.addProperty("active", 2);
            peerCall(context, remote, presence);
            Files.createFile(launch.resolve("presence"));

            signal(context, launch, "revoked", null);
            denied(context, remote, "VIEW");
        } finally {
            context.runOnClient(game -> {
                if (game.level != null) game.level.disconnect(ClientLevel.DEFAULT_QUIT_MESSAGE);
                game.disconnect(new TitleScreen(), false);
            });
        }
        Files.createFile(launch.resolve("done"));
    }

    private static void grant(ClientGameTestContext context, String player, String... values) throws Exception {
        var request = request("grant");
        request.addProperty("target", player);
        var rights = new JsonArray();
        for (String value : values) rights.add(value);
        request.add("rights", rights);
        WorkbenchSmoke.call(context, request);
    }

    private static void denied(ClientGameTestContext context, RemoteWorkspace remote, String permission) throws Exception {
        try {
            peerCall(context, remote, request("document"));
        } catch (IOException error) {
            if (error.getMessage().contains(permission)) return;
            throw error;
        }
        throw new AssertionError("A peer read the workspace without " + permission);
    }

    private static JsonElement peerCall(ClientGameTestContext context, RemoteWorkspace remote, JsonObject request) throws Exception {
        CompletableFuture<JsonElement> future = context.computeOnClient(game -> remote.request(request));
        context.waitFor(game -> future.isDone(), 500);
        try {
            return future.get();
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        }
    }

    private static Path signal(ClientGameTestContext context, Path home, String name, Process peer) throws IOException {
        Path file = home.resolve(name);
        context.waitFor(game -> Files.exists(file) || (peer != null && !peer.isAlive()), 1400);
        if (!Files.exists(file)) throw new IOException("Missing peer signal " + name + " (see " + home.resolve("peer.log") + ")");
        return file;
    }

    private static JsonObject request(String op) {
        var request = new JsonObject();
        request.addProperty("op", op);
        request.addProperty("path", DOCUMENT);
        return request;
    }

    private static JsonObject patch(String workspace, JsonObject base, int offset, String insert) {
        var request = request("patch");
        request.addProperty("workspace", workspace);
        request.add("epoch", base.get("epoch"));
        request.add("revision", base.get("revision"));
        request.addProperty("offset", offset);
        request.addProperty("removed", 0);
        request.addProperty("inserted", insert);
        return request;
    }

    private static Process startPeer(Path launch) throws IOException {
        List<String> command = new ArrayList<>();
        String java = ProcessHandle.current().info().command()
                .orElseGet(() -> Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add(java);
        for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (!arg.startsWith("-Dexpertdata.smoke.")) command.add(arg);
        }
        command.add("-Dexpertdata.smoke.peer=" + launch);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), "net.fabricmc.loader.impl.launch.knot.KnotClient"));
        Path gameDir = Files.createDirectories(launch.resolve("game"));
        command.addAll(List.of("--username", "SmokePeer", "--gameDir", gameDir.toString(),
                "--accessToken", "FabricMC", "--version", "FabricMC", "--width", "800", "--height", "500"));
        String original = System.getProperty("sun.java.command", "");
        for (String key : List.of("--assetsDir", "--assetIndex")) {
            var value = Pattern.compile(Pattern.quote(key) + "\\s+(.+?)(?=\\s+--|$)").matcher(original);
            if (value.find()) command.addAll(List.of(key, value.group(1).strip().replaceFirst("^\"(.*)\"$", "$1")));
        }
        return new ProcessBuilder(command).directory(gameDir.toFile()).redirectErrorStream(true)
                .redirectOutput(launch.resolve("peer.log").toFile()).start();
    }

    @FunctionalInterface interface Observation { void verify() throws Exception; }
}
