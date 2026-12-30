package ru.expertdatacode;

import static ru.expertdatacode.ExpertDataCode.localDraft;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.chat.Component;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

final class WorkspaceRequests {
    private final MinecraftServer server;
    private final Path state;
    private final GameDiagnostics diagnostics;
    private final DatapackPublisher packs;
    private final MinecraftCommandService commands;
    private final Executor worker;

    WorkspaceRequests(MinecraftServer server, Path state, Executor worker, GameDiagnostics diagnostics) {
        this.server = server;
        this.state = state;
        this.worker = worker;
        this.diagnostics = diagnostics;
        packs = new DatapackPublisher(server, state, worker, diagnostics);
        commands = new MinecraftCommandService(server);
    }

    void recover() throws IOException { packs.recover(); }

    CompletableFuture<JsonElement> dispatch(SharedWorkspace workspace, SharedWorkspace.Actor actor,
                                            ServerPlayer player, byte[] bytes) {
        try {
            JsonObject args = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            workspace.verifyIdentity(args);
            String op = SharedWorkspace.string(args, "op");
            if (op.equals("suggest") || op.equals("validateFunction")) {
                workspace.require(actor, SharedWorkspace.Right.VIEW);
                String path = SharedWorkspace.string(args, "path");
                if (!args.has("workspace") || !path.startsWith("datapacks/") || !path.endsWith(".mcfunction")) {
                    throw new IOException("Command checks require a shared workspace file");
                }
                workspace.packs().resolve(path);
            }
            if (op.startsWith("world") && !op.equals("worldPrepare")) {
                SharedWorkspace.string(args, "workspace");
                packs.requirePrepared();
            }
            return switch (op) {
                case "mount" -> {
                    workspace.require(actor, SharedWorkspace.Right.VIEW);
                    Path data = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).toAbsolutePath().normalize();
                    Path resources = server.isDedicatedServer() ? null : net.fabricmc.loader.api.FabricLoader.getInstance()
                            .getGameDir().resolve("resourcepacks").toAbsolutePath().normalize();
                    workspace.importedPacks(SharedPackImport.run(workspace.packs(), state, data, resources));
                    yield CompletableFuture.completedFuture(workspace.actionStatus(actor));
                }
                case "logs" -> {
                    workspace.require(actor, SharedWorkspace.Right.LOGS);
                    long after = args.has("after") ? args.get("after").getAsLong() : 0;
                    yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(diagnostics.since(after)));
                }
                case "players" -> {
                    workspace.require(actor, SharedWorkspace.Right.MANAGE);
                    yield server.submit(() -> SharedWorkspace.JSON.toJsonTree(server.getPlayerList().getPlayers().stream()
                            .filter(candidate -> !candidate.getUUID().equals(actor.id()))
                            .map(candidate -> Map.of("name", candidate.getGameProfile().name(), "id", candidate.getStringUUID(),
                                    "canInvite", canInvite(candidate)))
                            .toList()));
                }
                case "invite" -> invite(workspace, actor, player, UUID.fromString(SharedWorkspace.string(args, "target")));
                case "answerInvite" -> answer(workspace, actor, player,
                        UUID.fromString(SharedWorkspace.string(args, "token")), args.get("accepted").getAsBoolean());
                case "worldPrepare" -> {
                    checkWorldOwner(actor);
                    yield packs.checkpointWorld().thenApply(value -> workspace.actionStatus(actor));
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

    private static boolean canInvite(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, WorkspaceWire.Invitation.TYPE)
                && ServerPlayNetworking.canSend(player, WorkspaceWire.Response.TYPE);
    }

    private CompletableFuture<JsonElement> invite(SharedWorkspace workspace, SharedWorkspace.Actor actor,
                                                  ServerPlayer sender, UUID target) throws IOException {
        var packet = workspace.invite(actor, target);
        return server.submit(() -> {
            ServerPlayer recipient = server.getPlayerList().getPlayer(target);
            if (server.getPlayerList().getPlayer(actor.id()) != sender || recipient == null || !canInvite(recipient)) {
                throw new IllegalStateException("The player is offline or needs an updated ExpertDataCode client");
            }
            if (WorkspaceSession.actor(server, recipient).owner()) {
                throw new IllegalStateException("This player already has full access");
            }
            ServerPlayNetworking.send(recipient, packet);
            return SharedWorkspace.JSON.toJsonTree(true);
        }).whenComplete((result, error) -> {
            if (error != null) workspace.cancel(target, packet.token());
        });
    }

    private CompletableFuture<JsonElement> answer(SharedWorkspace workspace, SharedWorkspace.Actor recipient,
                                                  ServerPlayer player, UUID token, boolean accepted) throws IOException {
        var invitation = workspace.invitation(recipient.id(), token);
        return server.submit(() -> {
            var sender = server.getPlayerList().getPlayer(invitation.sender());
            if (sender == null || server.getPlayerList().getPlayer(recipient.id()) != player) {
                throw new IllegalStateException("A player disconnected");
            }
            return WorkspaceSession.actor(server, sender);
        }).thenApplyAsync(sender -> {
            try {
                workspace.answer(recipient, token, sender, accepted);
                return sender;
            } catch (IOException error) {
                throw new java.util.concurrent.CompletionException(error);
            }
        }, worker).thenApplyAsync(sender -> {
            var online = server.getPlayerList().getPlayer(sender.id());
            if (online != null) online.sendSystemMessage(Component.translatable(
                    "invite.expertdata." + (accepted ? "accepted" : "declined"), recipient.name()));
            return SharedWorkspace.JSON.toJsonTree(accepted);
        }, server);
    }

    private void checkWorldOwner(SharedWorkspace.Actor actor) throws IOException {
        var profile = server.getSingleplayerProfile();
        if (server.isDedicatedServer() || profile == null || !profile.id().equals(actor.id())) {
            throw new IOException("Only the integrated world owner may manage local pack files");
        }
    }
}
