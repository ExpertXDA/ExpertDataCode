package ru.expertdatacode;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

public final class ExpertDataCode implements ModInitializer {
    public static final Logger LOG = LogUtils.getLogger();
    public static final String MOD_ID = "expertdata";
    private static WorkspaceSession active;

    public static Path localDraft() {
        return FabricLoader.getInstance().getGameDir().resolve("expertdata").resolve("local");
    }

    @Override public void onInitialize() {
        PayloadTypeRegistry.playC2S().register(WorkspaceWire.Request.TYPE, WorkspaceWire.Request.CODEC);
        PayloadTypeRegistry.playS2C().register(WorkspaceWire.Response.TYPE, WorkspaceWire.Response.CODEC);
        PayloadTypeRegistry.playS2C().register(WorkspaceWire.Invitation.TYPE, WorkspaceWire.Invitation.CODEC);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> active = new WorkspaceSession(server));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (active != null) active.close();
            active = null;
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (active != null) active.expireRequests();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((listener, server) -> {
            if (active != null) active.disconnect(listener.player);
        });
        ServerPlayNetworking.registerGlobalReceiver(WorkspaceWire.Request.TYPE, (packet, context) -> {
            if (active != null) active.receive(context.player(), packet);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
            dispatcher.register(Commands.literal("expertdata")
                .then(Commands.literal("request").executes(context -> gameAction(context.getSource(), "request", "", "")))
                .then(Commands.literal("requests").executes(context -> gameAction(context.getSource(), "requests", "", "")))
                .then(Commands.literal("access").executes(context -> gameAction(context.getSource(), "access", "", "")))
                .then(Commands.literal("grant")
                    .then(Commands.argument("player", StringArgumentType.word())
                        .then(Commands.argument("rights", StringArgumentType.greedyString()).executes(context ->
                            gameAction(context.getSource(), "grant", StringArgumentType.getString(context, "player"),
                                    StringArgumentType.getString(context, "rights"))))))
                .then(Commands.literal("revoke").then(Commands.argument("player", StringArgumentType.word()).executes(context ->
                    gameAction(context.getSource(), "grant", StringArgumentType.getString(context, "player"), ""))))
                .then(Commands.literal("deny").then(Commands.argument("player", StringArgumentType.word()).executes(context ->
                    gameAction(context.getSource(), "deny", StringArgumentType.getString(context, "player"), ""))))));
    }

    private static int gameAction(CommandSourceStack source, String op, String player, String rights) {
        WorkspaceSession session = active;
        if (session == null) return 0;
        var target = source.getServer().getPlayerList().getPlayerByName(player);
        String identity = target == null ? player : target.getStringUUID();
        SharedWorkspace.Actor actor = source.getPlayer() == null
                ? new SharedWorkspace.Actor(new UUID(0, 0), "console", Commands.LEVEL_OWNERS.check(source.permissions()))
                : session.actor(source.getPlayer());
        JsonObject request = new JsonObject();
        request.addProperty("op", op);
        if (!identity.isEmpty()) request.addProperty("target", identity);
        var permissions = new com.google.gson.JsonArray();
        for (String value : rights.split("[, ]+")) {
            if (!value.isBlank()) permissions.add(value.toUpperCase(java.util.Locale.ROOT));
        }
        request.add("rights", permissions);
        session.workspaceAction(source.getPlayer(), actor, request).whenCompleteAsync((outcome, error) -> {
            if (error == null) source.sendSuccess(() -> Component.literal("ExpertDataCode " + outcome), false);
            else source.sendFailure(Component.literal(errorText(error)));
        }, source.getServer());
        return 1;
    }

    public static String errorText(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        if (failure instanceof java.nio.file.FileSystemException fs) {
            if (fs instanceof java.nio.file.AccessDeniedException) return "The operating system denied access to the pack file";
            if (fs instanceof java.nio.file.FileAlreadyExistsException) return "The destination already exists";
            if (fs instanceof java.nio.file.NoSuchFileException) return "The requested workspace file does not exist";
            return "Workspace file operation failed" + (fs.getReason() == null ? "" : ": " + fs.getReason());
        }
        String message = failure.getMessage();
        if (message == null) return failure.getClass().getSimpleName();
        return message.length() > 4000 ? message.substring(0, 4000) : message;
    }
}
