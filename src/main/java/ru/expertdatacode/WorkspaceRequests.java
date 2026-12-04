package ru.expertdatacode;

import static ru.expertdatacode.ExpertDataCode.localDraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

final class WorkspaceRequests {
    private final MinecraftServer server;
    private final GameDiagnostics diagnostics;
    private final DatapackPublisher packs;
    private final MinecraftCommandService commands;

    WorkspaceRequests(MinecraftServer server, Path state, Executor worker, GameDiagnostics diagnostics) {
        this.server = server;
        this.diagnostics = diagnostics;
        packs = new DatapackPublisher(server, state, worker, diagnostics);
        commands = new MinecraftCommandService(server);
    }

    CompletableFuture<JsonElement> dispatch(SharedWorkspace workspace, SharedWorkspace.Actor actor,
                                            ServerPlayer player, byte[] bytes) {
        try {
            JsonObject args = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            workspace.verifyIdentity(args);
            String op = SharedWorkspace.string(args, "op");
            return switch (op) {
                case "logs" -> {
                    workspace.require(actor, SharedWorkspace.Right.LOGS);
                    long after = args.has("after") ? args.get("after").getAsLong() : 0;
                    yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(diagnostics.since(after)));
                }
                case "players" -> {
                    workspace.require(actor, SharedWorkspace.Right.MANAGE);
                    yield server.submit(() -> SharedWorkspace.JSON.toJsonTree(server.getPlayerList().getPlayers().stream()
                            .filter(candidate -> !candidate.getUUID().equals(actor.id()))
                            .map(candidate -> Map.of("name", candidate.getGameProfile().name(), "id", candidate.getStringUUID()))
                            .toList()));
                }
                case "worldPrepare" -> {
                    checkWorldOwner(actor);
                    yield packs.checkpointWorld();
                }
                case "worldCreate", "worldImport" -> {
                    checkWorldOwner(actor);
                    String path = SharedWorkspace.string(args, "path");
                    PackWorkspace world = packs.worldPack(path);
                    if (op.equals("worldCreate")) world.createPack(path);
                    else world.importZip(path, SharedWorkspace.decode(SharedWorkspace.string(args, "data")));
                    yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(true));
                }
                case "worldExport" -> {
                    checkWorldOwner(actor);
                    byte[] archive = packs.exportWorldPack(SharedWorkspace.string(args, "name"));
                    yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(SharedWorkspace.encode(archive)));
                }
                case "worldApply", "worldRollback" -> {
                    checkWorldOwner(actor);
                    yield packs.applyWorld(SharedWorkspace.string(args, "name"), op.equals("worldRollback"));
                }
                case "commands" -> {
                    workspace.require(actor, SharedWorkspace.Right.VIEW);
                    yield commands.roots();
                }
                case "suggest" -> {
                    workspace.require(actor, SharedWorkspace.Right.VIEW);
                    yield commands.suggest(player, SharedWorkspace.string(args, "line"));
                }
                case "validateFunction" -> {
                    workspace.require(actor, SharedWorkspace.Right.VIEW);
                    yield CompletableFuture.completedFuture(commands.validate(SharedWorkspace.string(args, "text")));
                }
                case "command" -> {
                    workspace.require(actor, SharedWorkspace.Right.COMMAND);
                    yield commands.execute(player, SharedWorkspace.string(args, "command"));
                }
                case "apply", "rollback" -> {
                    workspace.require(actor, SharedWorkspace.Right.APPLY);
                    boolean local = args.has("local") && args.get("local").getAsBoolean();
                    if (local) checkWorldOwner(actor);
                    String path = SharedWorkspace.string(args, "path");
                    PackWorkspace drafts = local ? new PackWorkspace(localDraft()) : workspace.packs();
                    yield packs.apply(drafts, path, local, op.equals("rollback"));
                }
                default -> CompletableFuture.completedFuture(workspace.action(actor, args));
            };
        } catch (RuntimeException | IOException error) {
            return CompletableFuture.failedFuture(error);
        }
    }

    private void checkWorldOwner(SharedWorkspace.Actor actor) throws IOException {
        var profile = server.getSingleplayerProfile();
        if (server.isDedicatedServer() || profile == null || !profile.id().equals(actor.id())) {
            throw new IOException("Only the integrated world owner may manage local pack files");
        }
    }
}
