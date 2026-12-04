package ru.expertdatacode;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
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
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

public final class ExpertDataCode implements ModInitializer {
    public static final Logger LOG = LogUtils.getLogger();
    public static final String MOD_ID = "expertdata";
    private static Session active;

    public static Path localDraft() {
        return FabricLoader.getInstance().getGameDir().resolve("expertdata").resolve("local");
    }

    @Override public void onInitialize() {
        PayloadTypeRegistry.playC2S().register(WorkspaceWire.Request.TYPE, WorkspaceWire.Request.CODEC);
        PayloadTypeRegistry.playS2C().register(WorkspaceWire.Response.TYPE, WorkspaceWire.Response.CODEC);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> active = new Session(server));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (active != null) active.close();
            active = null;
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (active != null) active.assemblies.values().removeIf(WorkspaceWire.Assembly::expired);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((listener, server) -> {
            if (active != null) active.disconnect(listener.player.getUUID());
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
        Session session = active;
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
        session.workspace.thenApplyAsync(workspace -> {
            try {
                return workspace.action(actor, request);
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        }, session.worker).whenCompleteAsync((outcome, error) -> {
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

    private static final class Session {
        private final MinecraftServer server;
        private final Path state;
        private final ExecutorService worker = Executors.newSingleThreadExecutor(
                Thread.ofPlatform().daemon().name("ExpertDataCode workspace").factory());
        private final GameDiagnostics diagnostics = new GameDiagnostics("ExpertDataCode server");
        private final Map<UUID, WorkspaceWire.Assembly> assemblies = new HashMap<>();
        private final Map<UUID, CompletableFuture<JsonElement>> inFlight = new HashMap<>();
        private final Map<UUID, RequestBudget> budgets = new HashMap<>();
        private final AtomicBoolean applying = new AtomicBoolean();
        private final CompletableFuture<SharedWorkspace> workspace;

        private Session(MinecraftServer server) {
            this.server = server;
            state = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().resolve("expertdata");
            workspace = CompletableFuture.supplyAsync(() -> {
                try {
                    return new SharedWorkspace(state);
                } catch (IOException error) {
                    throw new CompletionException(error);
                }
            }, worker);
        }

        private SharedWorkspace.Actor actor(ServerPlayer player) {
            return new SharedWorkspace.Actor(player.getUUID(), player.getGameProfile().name(),
                    server.isSingleplayerOwner(new NameAndId(player.getGameProfile()))
                            || Commands.LEVEL_OWNERS.check(player.permissions()));
        }

        private void receive(ServerPlayer player, WorkspaceWire.Request packet) {
            UUID id = player.getUUID();
            if (!ServerPlayNetworking.canSend(player, WorkspaceWire.Response.TYPE)) return;
            try {
                if (packet.offset() == 0) {
                    if (inFlight.containsKey(id) || assemblies.containsKey(id)) {
                        respond(player, packet.message(), null, new IOException("Workspace request already in progress"));
                        return;
                    }
                    if (!budgets.computeIfAbsent(id, key -> new RequestBudget()).take()) {
                        respond(player, packet.message(), null, new IOException("Workspace request rate exceeded"));
                        return;
                    }
                    if (assemblies.size() >= 4 || inFlight.size() >= 32) {
                        respond(player, packet.message(), null, new IOException("Too many concurrent uploads"));
                        return;
                    }
                    assemblies.put(id, new WorkspaceWire.Assembly(packet.message(), packet.total()));
                }
                WorkspaceWire.Assembly assembly = assemblies.get(id);
                if (assembly == null) return;
                byte[] bytes = assembly.add(packet.message(), packet.offset(), packet.total(), packet.bytes());
                if (bytes == null) return;
                assemblies.remove(id);
                var actor = actor(player);
                var response = workspace.thenComposeAsync(ws -> call(ws, actor, player, bytes), worker);
                inFlight.put(id, response);
                response.whenCompleteAsync((result, error) -> {
                    if (!inFlight.remove(id, response)) return;
                    if (server.getPlayerList().getPlayer(id) == player) respond(player, packet.message(), result, error);
                }, server);
            } catch (IOException error) {
                assemblies.remove(id);
                respond(player, packet.message(), null, error);
            }
        }

        private CompletableFuture<JsonElement> call(SharedWorkspace ws, SharedWorkspace.Actor actor,
                                                     ServerPlayer player, byte[] bytes) {
            try {
                JsonObject args = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                ws.verifyIdentity(args);
                String op = SharedWorkspace.string(args, "op");
                return switch (op) {
                    case "logs" -> {
                        ws.require(actor, SharedWorkspace.Right.LOGS);
                        long after = args.has("after") ? args.get("after").getAsLong() : 0;
                        yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(diagnostics.since(after)));
                    }
                    case "players" -> {
                        ws.require(actor, SharedWorkspace.Right.MANAGE);
                        yield server.submit(() -> SharedWorkspace.JSON.toJsonTree(server.getPlayerList().getPlayers().stream()
                                .filter(candidate -> !candidate.getUUID().equals(actor.id()))
                                .map(candidate -> Map.of("name", candidate.getGameProfile().name(), "id", candidate.getStringUUID()))
                                .toList()));
                    }
                    case "worldPrepare" -> {
                        checkWorldOwner(actor);
                        yield server.submit(() -> List.copyOf(server.getPackRepository().getSelectedIds()))
                                .thenApplyAsync(selected -> {
                                    try {
                                        worldHistory().remember(selected);
                                        return SharedWorkspace.JSON.toJsonTree(true);
                                    } catch (IOException error) {
                                        throw new CompletionException(error);
                                    }
                                }, worker);
                    }
                    case "worldCreate", "worldImport" -> {
                        checkWorldOwner(actor);
                        PackWorkspace disk = new PackWorkspace(server.getWorldPath(LevelResource.ROOT), List.of("datapacks"));
                        String path = SharedWorkspace.string(args, "path");
                        if (!path.startsWith("datapacks/") || !disk.isPack(path)) throw new IOException("Choose a world data pack");
                        if (op.equals("worldCreate")) disk.createPack(path);
                        else disk.importZip(path, SharedWorkspace.decode(SharedWorkspace.string(args, "data")));
                        yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(true));
                    }
                    case "worldExport" -> {
                        checkWorldOwner(actor);
                        var record = worldHistory().record(SharedWorkspace.string(args, "name"));
                        Path snapshot = record.saveCurrent();
                        try (var files = Files.walk(snapshot)) {
                            yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(
                                    SharedWorkspace.encode(PackWorkspace.exportTree(snapshot, files.sorted().toList()))));
                        } finally {
                            PackWorkspace.deleteTree(snapshot);
                        }
                    }
                    case "worldApply", "worldRollback" -> {
                        checkWorldOwner(actor);
                        yield applyWorld(SharedWorkspace.string(args, "name"), op.equals("worldRollback"));
                    }
                    case "commands" -> {
                        ws.require(actor, SharedWorkspace.Right.VIEW);
                        yield server.submit(() -> SharedWorkspace.JSON.toJsonTree(server.getCommands().getDispatcher()
                                .getRoot().getChildren().stream()
                                .filter(node -> node.canUse(Commands.createCompilationContext(server.getFunctionCompilationPermissions())))
                                .map(node -> node.getName()).sorted().toList()));
                    }
                    case "suggest" -> {
                        ws.require(actor, SharedWorkspace.Right.VIEW);
                        String line = SharedWorkspace.string(args, "line");
                        if (line.length() > 1024 || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                            throw new IOException("Command completion line is too large");
                        }
                        yield server.submit(() -> {
                            var dispatcher = server.getCommands().getDispatcher();
                            var source = player.createCommandSourceStack().withPermission(server.getFunctionCompilationPermissions());
                            return dispatcher.getCompletionSuggestions(dispatcher.parse(line, source));
                        }).thenCompose(future -> future).thenApply(suggestions -> SharedWorkspace.JSON.toJsonTree(
                                suggestions.getList().stream().limit(120)
                                        .map(value -> Map.of("text", value.getText(),
                                                "start", value.getRange().getStart(), "end", value.getRange().getEnd(),
                                                "description", value.getTooltip() == null ? "" : value.getTooltip().getString()))
                                        .toList()));
                    }
                    case "validateFunction" -> {
                        ws.require(actor, SharedWorkspace.Right.VIEW);
                        String text = SharedWorkspace.string(args, "text");
                        if (text.length() > 64 * 1024) throw new IOException("Function validation limit is 64 KiB");
                        var dispatcher = server.getCommands().getDispatcher();
                        var source = Commands.createCompilationContext(server.getFunctionCompilationPermissions());
                        try {
                            CommandFunction.fromLines(Identifier.fromNamespaceAndPath(MOD_ID, "draft"), dispatcher, source, text.lines().toList());
                            yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(Map.of()));
                        } catch (RuntimeException error) {
                            yield CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(Map.of("error", errorText(error))));
                        }
                    }
                    case "command" -> {
                        ws.require(actor, SharedWorkspace.Right.COMMAND);
                        String command = SharedWorkspace.string(args, "command");
                        if (command.isBlank() || command.length() > 512 || command.indexOf('\n') >= 0
                                || command.indexOf('\r') >= 0) throw new IOException("Invalid Minecraft command");
                        yield server.submit(() -> {
                            if (server.getPlayerList().getPlayer(actor.id()) != player) {
                                throw new CompletionException(new IOException("Player disconnected"));
                            }
                            var lines = new ArrayList<String>();
                            var output = new net.minecraft.commands.CommandSource() {
                                @Override public void sendSystemMessage(Component text) { lines.add(text.getString()); }
                                @Override public boolean acceptsSuccess() { return true; }
                                @Override public boolean acceptsFailure() { return true; }
                                @Override public boolean shouldInformAdmins() { return true; }
                            };
                            CommandSourceStack source = player.createCommandSourceStack().withSource(output);
                            server.getCommands().performPrefixedCommand(source, command);
                            return SharedWorkspace.JSON.toJsonTree(lines);
                        });
                    }
                    case "apply", "rollback" -> {
                        ws.require(actor, SharedWorkspace.Right.APPLY);
                        boolean local = args.has("local") && args.get("local").getAsBoolean();
                        if (local) checkWorldOwner(actor);
                        String path = SharedWorkspace.string(args, "path");
                        PackWorkspace packs = local ? new PackWorkspace(localDraft()) : ws.packs();
                        yield apply(packs, path, local, op.equals("rollback"));
                    }
                    default -> CompletableFuture.completedFuture(ws.action(actor, args));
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

        private WorldPackHistory worldHistory() throws IOException {
            return new WorldPackHistory(server.getWorldPath(LevelResource.DATAPACK_DIR).toAbsolutePath().normalize(),
                    state.resolve("world-pack-history"));
        }

        private CompletableFuture<JsonElement> applyWorld(String name, boolean rollback) throws IOException {
            if (!applying.compareAndSet(false, true)) throw new IOException("Another pack is being applied");
            try {
                var record = worldHistory().record(name);
                if (rollback && !Files.isDirectory(record.previous())) throw new IOException("This pack has no previous applied version");
                Path candidate = rollback ? WorldPackHistory.copy(record.previous(), record.home()) : record.saveCurrent();
                try {
                    PackWorkspace.validate(candidate);
                    preflight(candidate, server.getCommands().getDispatcher(), server);
                    if (rollback) record.replaceLive(candidate, true);
                } catch (IOException | RuntimeException error) {
                    PackWorkspace.deleteTree(candidate);
                    if (!rollback && Files.isDirectory(record.last())) {
                        record.replaceLive(record.last(), true);
                        throw new IOException(errorText(error) + "\nLast good pack restored. The rejected draft was kept in the world history.", error);
                    }
                    throw error;
                }
                long cursor = diagnostics.cursor();
                List<String> before = new ArrayList<>();
                String packId = "file/" + name;
                var reload = server.<List<String>>submit(() -> {
                    var repository = server.getPackRepository();
                    before.addAll(repository.getSelectedIds());
                    repository.reload();
                    if (repository.getPack(packId) == null) throw new CompletionException(new IOException("Minecraft rejected " + name));
                    List<String> selected = new ArrayList<>(before);
                    if (!selected.contains(packId)) selected.add(packId);
                    return selected;
                }).thenComposeAsync(server::reloadResources, worker);
                return reload.handleAsync((unused, failure) -> {
                    var logs = diagnostics.since(cursor);
                    try {
                        if (failure == null && logs.stream().noneMatch(GameDiagnostics::dataReloadError)) {
                            record.commit(candidate);
                            return CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(Map.of("pack", name, "logs", logs)));
                        }
                        String problem = failure == null
                                ? logs.stream().filter(GameDiagnostics::dataReloadError).map(GameDiagnostics.Message::text)
                                        .findFirst().orElse("Minecraft reported errors")
                                : errorText(failure);
                        boolean restored = Files.isDirectory(record.last());
                        if (restored) record.replaceLive(record.last(), true);
                        else before.remove(packId);
                        return server.submit(() -> server.getPackRepository().reload())
                                .thenComposeAsync(value -> server.reloadResources(before), worker)
                                .thenCompose(value -> CompletableFuture.<JsonElement>failedFuture(new IOException(
                                        problem + (restored ? "\nLast good pack restored. The rejected draft was kept in the world history." : ""))));
                    } catch (IOException error) {
                        return CompletableFuture.<JsonElement>failedFuture(error);
                    } finally {
                        try {
                            PackWorkspace.deleteTree(candidate);
                        } catch (IOException cleanup) {
                            LOG.debug("Could not remove temporary pack snapshot", cleanup);
                        }
                    }
                }, worker).thenCompose(future -> future).whenComplete((value, error) -> applying.set(false));
            } catch (IOException | RuntimeException error) {
                applying.set(false);
                throw error;
            }
        }

        private CompletableFuture<JsonElement> apply(PackWorkspace packs, String path, boolean local, boolean rollback) throws IOException {
            if (!path.startsWith("datapacks/") || !packs.isPack(path)) throw new IOException("Choose a data pack");
            Path pack = packs.resolve(path);
            if (!applying.compareAndSet(false, true)) throw new IOException("Another pack is being applied");
            try {
                Path deploymentRoot = Files.createDirectories(state.resolve("published"));
                PackDeployment deployment = new PackDeployment(server.getWorldPath(LevelResource.DATAPACK_DIR).toAbsolutePath().normalize(),
                        deploymentRoot, (local ? "local-" : "shared-") + pack.getFileName());
                Path candidate = rollback ? null : packs.snapshot(path, deploymentRoot);
                var dispatcher = server.getCommands().getDispatcher();
                try {
                    if (candidate == null) deployment.stagePrevious();
                    else {
                        preflight(candidate, dispatcher, server);
                        deployment.stage(candidate);
                    }
                } finally {
                    if (candidate != null) PackWorkspace.deleteTree(candidate);
                }
                var oldSelection = new ArrayList<String>();
                long cursor = diagnostics.cursor();
                CompletableFuture<Void> reload = server.<List<String>>submit(() -> {
                    var repository = server.getPackRepository();
                    oldSelection.addAll(repository.getSelectedIds());
                    repository.reload();
                    if (repository.getPack(deployment.packId()) == null) {
                        throw new CompletionException(new IOException("Minecraft rejected pack metadata for " + path));
                    }
                    List<String> wanted = new ArrayList<>(oldSelection);
                    if (!wanted.contains(deployment.packId())) wanted.add(deployment.packId());
                    return wanted;
                }).thenComposeAsync(server::reloadResources, worker);
                return reload.handleAsync((unused, failure) -> {
                    List<GameDiagnostics.Message> notes = diagnostics.since(cursor);
                    boolean error = notes.stream().anyMatch(GameDiagnostics::dataReloadError);
                    if (failure == null && !error) {
                        try {
                            deployment.commit();
                            return CompletableFuture.completedFuture(SharedWorkspace.JSON.toJsonTree(Map.of("pack", path, "logs", notes)));
                        } catch (IOException e) {
                            return CompletableFuture.<JsonElement>failedFuture(e);
                        }
                    }
                    String reason = failure == null
                            ? notes.stream().filter(event -> event.level().equals("ERROR")).map(GameDiagnostics.Message::text)
                                .findFirst().orElse("Minecraft reported errors")
                            : errorText(failure);
                    try {
                        deployment.abort();
                    } catch (IOException e) {
                        return CompletableFuture.<JsonElement>failedFuture(new IOException(reason + "; disk rollback failed: " + errorText(e), e));
                    }
                    return server.submit(() -> server.getPackRepository().reload())
                            .thenComposeAsync(value -> server.reloadResources(oldSelection), worker)
                            .thenCompose(value -> CompletableFuture.<JsonElement>failedFuture(new IOException(reason + "\nPrevious pack restored")));
                }, worker).thenCompose(future -> future).whenComplete((value, error) -> applying.set(false));
            } catch (IOException | RuntimeException error) {
                applying.set(false);
                throw error;
            }
        }

        private static void preflight(Path candidate, com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher,
                                      MinecraftServer server) throws IOException {
            CommandSourceStack source = Commands.createCompilationContext(server.getFunctionCompilationPermissions());
            try (var files = Files.walk(candidate)) {
                for (Path file : files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".mcfunction")).toList()) {
                    Path path = candidate.relativize(file);
                    int data = -1;
                    for (int i = 0; i + 3 < path.getNameCount(); i++) {
                        if (path.getName(i).toString().equals("data") && path.getName(i + 2).toString().equals("function")) {
                            data = i;
                            break;
                        }
                    }
                    if (data < 0) continue;
                    String name = path.subpath(data + 3, path.getNameCount()).toString().replace('\\', '/');
                    try {
                        CommandFunction.fromLines(Identifier.fromNamespaceAndPath(path.getName(data + 1).toString(),
                                name.substring(0, name.length() - ".mcfunction".length())), dispatcher, source, Files.readAllLines(file));
                    } catch (RuntimeException error) {
                        throw new IOException(path.toString().replace('\\', '/') + ": " + errorText(error), error);
                    }
                }
            }
        }

        private void respond(ServerPlayer player, UUID request, JsonElement result, Throwable error) {
            JsonObject response = new JsonObject();
            if (error == null) response.add("result", result);
            else {
                LOG.debug("Workspace request {} failed", request, error);
                response.addProperty("error", errorText(error));
            }
            byte[] data = response.toString().getBytes(StandardCharsets.UTF_8);
            if (data.length > WorkspaceWire.MAX_MESSAGE) data = "{\"error\":\"Workspace response too large\"}".getBytes(StandardCharsets.UTF_8);
            for (int offset = 0; offset < data.length; offset += WorkspaceWire.SERVER_CHUNK) {
                int end = Math.min(offset + WorkspaceWire.SERVER_CHUNK, data.length);
                ServerPlayNetworking.send(player, new WorkspaceWire.Response(request, offset, data.length, Arrays.copyOfRange(data, offset, end)));
            }
        }

        private void disconnect(UUID player) {
            assemblies.remove(player);
            inFlight.remove(player);
            budgets.remove(player);
            workspace.thenAcceptAsync(value -> value.disconnected(player), worker);
        }

        private void close() {
            diagnostics.close();
            worker.shutdown();
        }

        private static final class RequestBudget {
            private long last = System.nanoTime();
            private double tokens = 24;

            private boolean take() {
                long now = System.nanoTime();
                tokens = Math.min(24, tokens + (now - last) / 5_000_000.0);
                last = now;
                if (tokens < 1) return false;
                tokens--;
                return true;
            }
        }
    }
}
