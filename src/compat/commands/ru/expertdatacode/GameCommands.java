package ru.expertdatacode;

import com.mojang.brigadier.suggestion.Suggestions;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.ParseContext;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

final class GameCommands {
    private GameCommands() {}

    static List<String> roots(MinecraftServer server) {
        var source = server.createCommandSourceStack().withPermission(server.getFunctionCompilationPermissions());
        var parsed = server.getCommands().parseBox().parse("", ParseContext.of(source));
        return server.getCommands().parseBox().getSmartUsage(parsed, ParseContext.of(source)).keySet()
                .stream().map(node -> node.getName()).toList();
    }

    static CompletableFuture<Suggestions> suggest(MinecraftServer server, ServerPlayer player, String line) {
        return server.getCommands().suggestionBox().parse(line, new ServerPlayerSuggestionContext(player))
                .computeSuggestions();
    }

    static void compile(Identifier id, MinecraftServer server, List<String> lines) {
        var source = server.createCommandSourceStack().withPermission(server.getFunctionCompilationPermissions());
        var parser = server.getCommands().parseBox();
        CommandFunction.fromLines(id, name -> reader -> parser.parse(reader, ParseContext.of(source)).unpack(), lines);
    }
}
