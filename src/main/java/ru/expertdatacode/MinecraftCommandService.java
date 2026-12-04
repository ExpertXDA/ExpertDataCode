package ru.expertdatacode;

import static ru.expertdatacode.ExpertDataCode.MOD_ID;
import static ru.expertdatacode.ExpertDataCode.errorText;

import com.google.gson.JsonElement;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.Commands;
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

final class MinecraftCommandService {
    private final MinecraftServer server;

    MinecraftCommandService(MinecraftServer server) {
        this.server = server;
    }

    CompletableFuture<JsonElement> roots() {
        return server.submit(() -> {
            var source = Commands.createCompilationContext(server.getFunctionCompilationPermissions());
            return SharedWorkspace.JSON.toJsonTree(server.getCommands().getDispatcher().getRoot().getChildren().stream()
                    .filter(node -> node.canUse(source)).map(node -> node.getName()).sorted().toList());
        });
    }

    CompletableFuture<JsonElement> suggest(ServerPlayer player, String line) throws IOException {
        if (line.length() > 1024 || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
            throw new IOException("Command completion line is too large");
        }
        return server.submit(() -> {
            var dispatcher = server.getCommands().getDispatcher();
            var source = player.createCommandSourceStack().withPermission(server.getFunctionCompilationPermissions());
            return dispatcher.getCompletionSuggestions(dispatcher.parse(line, source));
        }).thenCompose(future -> future).thenApply(suggestions -> SharedWorkspace.JSON.toJsonTree(
                suggestions.getList().stream().limit(120)
                        .map(value -> Map.of("text", value.getText(), "start", value.getRange().getStart(),
                                "end", value.getRange().getEnd(),
                                "description", value.getTooltip() == null ? "" : value.getTooltip().getString()))
                        .toList()));
    }

    JsonElement validate(String text) throws IOException {
        if (text.length() > 64 * 1024) throw new IOException("Function validation limit is 64 KiB");
        var dispatcher = server.getCommands().getDispatcher();
        var source = Commands.createCompilationContext(server.getFunctionCompilationPermissions());
        try {
            CommandFunction.fromLines(Identifier.fromNamespaceAndPath(MOD_ID, "draft"), dispatcher, source, text.lines().toList());
            return SharedWorkspace.JSON.toJsonTree(Map.of());
        } catch (RuntimeException error) {
            return SharedWorkspace.JSON.toJsonTree(Map.of("error", errorText(error)));
        }
    }

    CompletableFuture<JsonElement> execute(ServerPlayer player, String command) throws IOException {
        if (command.isBlank() || command.length() > 512 || command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0) {
            throw new IOException("Invalid Minecraft command");
        }
        return server.submit(() -> {
            if (server.getPlayerList().getPlayer(player.getUUID()) != player) {
                throw new CompletionException(new IOException("Player disconnected"));
            }
            var lines = new ArrayList<String>();
            var output = new CommandSource() {
                @Override public void sendSystemMessage(Component text) { lines.add(text.getString()); }
                @Override public boolean acceptsSuccess() { return true; }
                @Override public boolean acceptsFailure() { return true; }
                @Override public boolean shouldInformAdmins() { return true; }
            };
            server.getCommands().performPrefixedCommand(player.createCommandSourceStack().withSource(output), command);
            return SharedWorkspace.JSON.toJsonTree(lines);
        });
    }
}
