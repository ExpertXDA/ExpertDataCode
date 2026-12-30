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
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.ClientLevel;
import ru.expertdatacode.ExpertDataCode;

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

        Path resourcePack = context.computeOnClient(game -> game.getResourcePackDirectory())
                .resolve("Owner Assets");
        Files.createDirectories(resourcePack.resolve("assets/owner/lang"));
        Files.copy(ExpertDataCode.localDraft().resolve("resourcepacks/demo/pack.mcmeta"),
                resourcePack.resolve("pack.mcmeta"));
        Files.writeString(resourcePack.resolve("assets/owner/lang/en_us.json"), "{\"owner.example\":\"Shared from host\"}");
        Path launch = Files.createTempDirectory(FabricLoader.getInstance().getGameDir(), "peer-");
        Files.writeString(launch.resolve("port"), Integer.toString(port));
        Process peer = startPeer(launch);
        try {
            Path identity = signal(context, launch, "requested", peer);
            String player = Files.readString(identity);
            JsonObject requests = WorkbenchSmoke.call(context, request("requests")).getAsJsonObject();
            if (!requests.has(player)) throw new AssertionError("The live access request didn't reach the owner");
            var invitation = request("invite");
            invitation.addProperty("target", player);
            WorkbenchSmoke.call(context, invitation);
            signal(context, launch, "declined", peer);
            assertNoAccess(context, player);
            grant.verify();
            signal(context, launch, "invited", peer);
            assertNoAccess(context, player);
            JsonObject initial = WorkbenchSmoke.call(context, request("document")).getAsJsonObject();
            String id = WorkbenchSmoke.call(context, request("status")).getAsJsonObject().get("workspace").getAsString();
            var seed = patch(id, initial, 0, "a\nb\nc\n");
            seed.addProperty("removed", initial.get("text").getAsString().length());
            WorkbenchSmoke.call(context, seed);
            Files.createFile(launch.resolve("accept"));
            if (Boolean.getBoolean("expertdata.smoke.sharedExplorer")) {
                signal(context, launch, "saved", peer);
                verifyGuestFile(context, "say guest saved");
                var devtools = context.computeOnClient(game ->
                        ((WorkbenchScreen) game.screen).session().browser().getCefBrowser().getDevToolsClient());
                SharedExplorerSmoke.openOnHost(context, devtools);
                if (!WorkbenchProbe.waitForExpression(context, devtools,
                        "[...document.querySelectorAll('.view-lines span')].some(element => "
                        + "getComputedStyle(element,'::after').content.includes('↖ SmokePeer'))", 90)) {
                    throw new AssertionError("The guest mouse pointer did not render on the host. Presence: "
                            + WorkbenchSmoke.call(context, request("presence")));
                }
                if (!WorkbenchProbe.waitForExpression(context, devtools,
                        "[...document.querySelectorAll('.view-lines span')].some(element => "
                        + "getComputedStyle(element,'::after').content.includes('│ SmokePeer'))", 40)) {
                    throw new AssertionError("The guest text caret did not render on the host");
                }
                WorkbenchProbe.shortcut(context, org.lwjgl.glfw.GLFW.GLFW_KEY_END);
                SharedExplorerSmoke.key(context, org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER);
                SharedExplorerSmoke.type(context, "say host");
                signal(context, launch, "merged", peer);
                SharedExplorerSmoke.awaitText(context, devtools, "say host again");
                verifyGuestFile(context, "say guest saved\nsay host again");
                Files.createFile(launch.resolve("observed"));
                grant(context, player);
                Files.createFile(launch.resolve("revoked"));
                signal(context, launch, "done", peer);
                System.out.println("ExpertDataCode verified the invited player's Workbench save on the host");
                return;
            }

            signal(context, launch, "reading", peer);
            JsonObject status = WorkbenchSmoke.call(context, request("status")).getAsJsonObject();
            JsonObject base = WorkbenchSmoke.call(context, request("document")).getAsJsonObject();
            String workspace = status.get("workspace").getAsString();
            var remove = patch(workspace, base, 2, "");
            remove.addProperty("removed", 2);
            WorkbenchSmoke.call(context, remove);
            Files.createFile(launch.resolve("edited"));

            signal(context, launch, "presence", peer);
            JsonObject merged = WorkbenchSmoke.call(context, request("document")).getAsJsonObject();
            String text = merged.get("text").getAsString();
            if (!text.equals(HOST_LINE + PEER_LINE)) {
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
            if (Boolean.getBoolean("expertdata.smoke.recovery")) {
                RecoverySmoke.queuedRevoke(context, player);
            } else grant(context, player);
            Files.createFile(launch.resolve("revoked"));
            signal(context, launch, "done", peer);
            context.waitFor(game -> !peer.isAlive(), 1500);
            if (peer.exitValue() != 0) throw new AssertionError("The test Minecraft peer failed, see " + launch.resolve("peer.log"));
            System.out.println("ExpertDataCode verified two live Minecraft players: request, invitation, decline, accept, merge, selection and revoke");
        } finally {
            if (peer.isAlive()) {
                peer.descendants().forEach(ProcessHandle::destroyForcibly);
                peer.destroyForcibly();
            }
        }
    }

    private static void verifyGuestFile(ClientGameTestContext context, String expected) throws Exception {
        JsonObject created = request("read");
        created.addProperty("path", SharedExplorerSmoke.CREATED);
        String edited = WorkbenchSmoke.call(context, created).getAsJsonObject().get("data").getAsString();
        String text = new String(java.util.Base64.getDecoder().decode(edited), java.nio.charset.StandardCharsets.UTF_8);
        if (!text.replace("\r\n", "\n").equals(expected)) {
            throw new AssertionError("Unexpected shared file contents on the host: " + text.replace("\n", "\\n"));
        }
    }

    static void peer(ClientGameTestContext context, Path launch) throws Exception {
        boolean editor = Boolean.getBoolean("expertdata.smoke.sharedExplorer");
        runPeer(context, launch, editor);
        Files.createFile(launch.resolve("done"));
    }

    private static void runPeer(ClientGameTestContext context, Path launch, boolean editor) throws Exception {
        String address = "127.0.0.1:" + Files.readString(launch.resolve("port"));
        context.runOnClient(game -> ConnectScreen.startConnecting(new TitleScreen(), game, ServerAddress.parseString(address),
                new ServerData("ExpertDataCode smoke", address, ServerData.Type.OTHER), false, null));
        context.waitFor(game -> game.player != null && game.level != null && game.screen == null, 1800);

        RemoteWorkspace remote = ExpertDataClient.remote;
        try {
            JsonObject initial = peerCall(context, remote, request("status")).getAsJsonObject();
            denied(context, remote, "VIEW");
            peerCall(context, remote, request("request"));
            Files.writeString(launch.resolve("requested"), initial.get("player").getAsString());
            respondToInvite(context, false);
            denied(context, remote, "VIEW");
            Files.createFile(launch.resolve("declined"));
            context.waitFor(game -> game.screen instanceof ConfirmScreen, 400);
            Files.createFile(launch.resolve("invited"));
            signal(context, launch, "accept", null);
            respondToInvite(context, true);
            context.waitFor(game -> game.screen == null, 100);
            for (int attempt = 0; attempt < 30; attempt++) {
                var status = peerCall(context, remote, request("status")).getAsJsonObject();
                if (status.getAsJsonArray("rights").size() == 3) break;
                context.waitTicks(2);
            }

            if (editor) {
                SharedExplorerSmoke.run(context, launch);
                signal(context, launch, "revoked", null);
                denied(context, remote, "VIEW");
                return;
            }
            JsonObject base = peerCall(context, remote, request("document")).getAsJsonObject();
            Files.createFile(launch.resolve("reading"));
            signal(context, launch, "edited", null);

            String workspace = initial.get("workspace").getAsString();
            var change = patch(workspace, base, 0, HOST_LINE);
            change.addProperty("removed", 2);
            var tail = patch(workspace, base, 4, PEER_LINE);
            tail.addProperty("removed", 2);
            var edits = new JsonArray();
            edits.add(change.deepCopy());
            edits.add(tail);
            change.add("edits", edits);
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
    }

    private static void assertNoAccess(ClientGameTestContext context, String player) throws Exception {
        if (WorkbenchSmoke.call(context, request("access")).getAsJsonObject().has(player)) {
            throw new AssertionError("The invitation granted access without consent");
        }
    }

    private static void respondToInvite(ClientGameTestContext context, boolean accept) {
        context.waitFor(game -> game.screen instanceof ConfirmScreen, 400);
        context.runOnClient(game -> {
            var buttons = game.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
            if (buttons.size() != 2 || !game.screen.getTitle().getString().contains("ExpertDataCode")) {
                throw new AssertionError("Missing invitation controls");
            }
            buttons.get(accept ? 0 : 1).onPress(new net.minecraft.client.input.KeyEvent(org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER, 0, 0));
        });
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
        context.waitFor(game -> Files.exists(file) || (peer != null && !peer.isAlive()), 3000);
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
        if (Boolean.getBoolean("expertdata.smoke.sharedExplorer")) command.add("-Dexpertdata.smoke.sharedExplorer=true");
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
