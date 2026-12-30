package ru.expertdatacode.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.storage.LevelResource;
import net.fabricmc.loader.api.FabricLoader;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.GameDiagnostics;
import ru.expertdatacode.PackWorkspace;
import ru.expertdatacode.SharedWorkspace;
import ru.expertdatacode.WorkspaceWire;

final class LocalBridge implements AutoCloseable {
    private final HttpServer http;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore slots = new Semaphore(8);
    private final String token = WorkbenchRuntime.token();
    private final Path endpoint;
    private final RemoteWorkspace remote;
    private final ResourcePreview preview;
    private final GameDiagnostics diagnostics = new GameDiagnostics("ExpertDataCode client");

    private final java.util.function.Supplier<WorkbenchBrowser> browser;

    LocalBridge(Path home, RemoteWorkspace remote, java.util.function.Supplier<WorkbenchBrowser> browser) throws IOException {
        this.browser = browser;
        this.remote = remote;
        Files.createDirectories(home);
        endpoint = home.resolve("endpoint.json");
        PackWorkspace disk = new PackWorkspace(ExpertDataCode.localDraft());
        preview = new ResourcePreview(home.resolve("resource-preview"), diagnostics, disk);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        http.createContext("/api", this::request);
        http.setExecutor(executor);
        String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/api";
        try {
            PackWorkspace.writeAtomic(endpoint, SharedWorkspace.JSON.toJson(Map.of("url", url, "token", token))
                    .getBytes(StandardCharsets.UTF_8));
            http.start();
        } catch (IOException | RuntimeException error) {
            close();
            throw error;
        }
    }

    Path endpoint() { return endpoint; }

    private void request(HttpExchange exchange) throws IOException {
        try (exchange) {
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            String host = exchange.getRequestHeaders().getFirst("Host");
            if (!exchange.getRequestMethod().equals("POST") || !exchange.getRequestURI().getPath().equals("/api")
                    || !("127.0.0.1:" + http.getAddress().getPort()).equals(host)
                    || exchange.getRequestHeaders().containsKey("Origin")
                    || header == null || !MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8),
                            ("Bearer " + token).getBytes(StandardCharsets.UTF_8))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            if (!slots.tryAcquire()) {
                exchange.sendResponseHeaders(429, -1);
                return;
            }
            JsonObject response = new JsonObject();
            try {
                byte[] incoming = exchange.getRequestBody().readNBytes(WorkspaceWire.MAX_MESSAGE + 1);
                if (incoming.length > WorkspaceWire.MAX_MESSAGE) throw new IOException("Request too large");
                var args = JsonParser.parseString(new String(incoming, StandardCharsets.UTF_8)).getAsJsonObject();
                response.add("result", route(args));
            } catch (Exception error) {
                String code = ru.expertdatacode.WorkspaceFailure.code(error);
                if (code != null) response.addProperty("code", code);
                response.addProperty("error", ExpertDataCode.errorText(error instanceof java.util.concurrent.ExecutionException
                        && error.getCause() != null ? error.getCause() : error));
            } finally {
                slots.release();
            }
            byte[] data = response.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    private JsonElement route(JsonObject args) throws Exception {
        boolean local = args.has("local") && args.get("local").getAsBoolean();
        String op = SharedWorkspace.string(args, "op");
        if (op.startsWith("world") && !op.equals("worldPrepare") && !remote.worldId.equals(SharedWorkspace.string(args, "workspace"))) {
            throw new IOException("The active world has changed");
        }
        if (op.equals("suggest") || op.equals("validateFunction")) {
            if (local || !args.has("workspace") || !args.has("path")) {
                throw new IOException("Command checks require a shared workspace file");
            }
        }
        if (local && op.equals("editorPointer")) {
            WorkbenchBrowser current = browser.get();
            return current == null ? com.google.gson.JsonNull.INSTANCE : current.editorPointer();
        }
        if (op.equals("status") && local) {
            Map<String, Object> status = Minecraft.getInstance().submit(() -> {
                Minecraft game = Minecraft.getInstance();
                var server = game.getSingleplayerServer();
                return Map.<String, Object>of("integrated", server != null, "connected", game.getConnection() != null,
                        "language", game.options.languageCode,
                        "profileRoot", FabricLoader.getInstance().getGameDir().toString(),
                        "worldId", remote.worldId,
                        "worldRoot", server == null || game.level == null ? "" : WorkbenchSession.folder(game)
                                .toAbsolutePath().normalize().toString());
            }).get(5, TimeUnit.SECONDS);
            return SharedWorkspace.JSON.toJsonTree(status);
        }
        if (op.equals("preview") || op.equals("previewRollback")) {
            String path = SharedWorkspace.string(args, "path");
            byte[] download = null;
            if (!local && op.equals("preview")) {
                JsonObject export = args.deepCopy();
                export.addProperty("op", "export");
                download = SharedWorkspace.decode(remote.request(export).get(20, TimeUnit.SECONDS).getAsString());
            }
            return preview.apply(path, local, download, op.equals("previewRollback")).get(100, TimeUnit.SECONDS);
        }
        if (local && op.equals("clientLogs")) {
            return SharedWorkspace.JSON.toJsonTree(diagnostics.since(args.has("after") ? args.get("after").getAsLong() : 0));
        }
        if (local && List.of("create", "import", "export", "list", "stat", "references").contains(op)) {
            PackWorkspace packs = preview.drafts();
            String path = SharedWorkspace.optional(args, "path", "");
            synchronized (packs) {
                return switch (op) {
                    case "create" -> { packs.createPack(path); yield SharedWorkspace.JSON.toJsonTree(true); }
                    case "import" -> {
                        packs.importZip(path, SharedWorkspace.decode(SharedWorkspace.string(args, "data")));
                        yield SharedWorkspace.JSON.toJsonTree(true);
                    }
                    case "export" -> SharedWorkspace.JSON.toJsonTree(SharedWorkspace.encode(packs.exportZip(path)));
                    case "list" -> SharedWorkspace.JSON.toJsonTree(packs.list(path));
                    case "references" -> SharedWorkspace.JSON.toJsonTree(packs.functionReferences(SharedWorkspace.string(args, "id")));
                    default -> SharedWorkspace.JSON.toJsonTree(packs.stat(path));
                };
            }
        }
        var reply = remote.request(args);
        return RemoteWorkspace.isDeployment(op) ? reply.get() : reply.get(109, TimeUnit.SECONDS);
    }

    @Override public void close() {
        http.stop(0);
        executor.shutdownNow();
        diagnostics.close();
        try {
            Files.deleteIfExists(endpoint);
        } catch (IOException error) {
            ExpertDataCode.LOG.debug("Could not remove ExpertDataCode bridge endpoint", error);
        }
    }
}
