package ru.expertdatacode.client;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.PackWorkspace;

final class WorkbenchRuntime implements AutoCloseable {
    private static final Pattern LISTENING = Pattern.compile("Extension host agent listening on (\\d+)");
    private final Path home;
    private volatile Process process;
    private Path installation;
    private volatile boolean closed;

    WorkbenchRuntime(Path home) { this.home = home; }

    URI start(Path endpoint, Path installation) throws Exception {
        this.installation = installation;
        Files.createDirectories(home);
        new PackWorkspace(ExpertDataCode.localDraft());
        Path profile = profilePath(installation);
        migrateProfile(home.resolve("profile"), profile);
        Files.createDirectories(profile);
        Path extensions = Files.createDirectories(profile.resolve("extensions"));
        Path binary = installation.resolve(isWindows() ? "node.exe" : "node");
        Path entry = installation.resolve("out/server-main.js");
        installExtension(binary, entry, profile, extensions);
        Path tokenFile = profile.resolve("workbench.token");
        Path savedPort = profile.resolve("workbench.port");
        Path guardian = profile.resolve("watch-minecraft.cjs");
        String token = token();
        PackWorkspace.writeAtomic(tokenFile, token.getBytes(StandardCharsets.US_ASCII));
        try (var source = getClass().getResourceAsStream("/expertdata/watch-minecraft.cjs")) {
            if (source == null) throw new IOException("Missing Workbench process guardian");
            PackWorkspace.writeAtomic(guardian, source.readAllBytes());
        }
        var args = new ArrayList<>(List.of(binary.toString(), "--require", guardian.toString(), entry.toString(),
                "--host", "127.0.0.1", "--port", preferredPort(savedPort), "--connection-token-file", tokenFile.toString(),
                "--server-data-dir", profile.resolve("server").toString(),
                "--user-data-dir", profile.resolve("user").toString(), "--extensions-dir", extensions.toString(),
                "--telemetry-level", "off", "--accept-server-license-terms"));
        ProcessBuilder builder = new ProcessBuilder(args).directory(home.toFile()).redirectErrorStream(true);
        builder.environment().put("EXPERTDATA_ENDPOINT", endpoint.toString());
        builder.environment().put("EXPERTDATA_LOCAL_ROOT", ExpertDataCode.localDraft().toString());
        builder.environment().put("EXPERTDATA_WORKBENCH_ROOT", installation.toString());
        builder.environment().put("EXPERTDATA_MINECRAFT_PID", Long.toString(ProcessHandle.current().pid()));
        if (closed) throw new IOException("Minecraft is shutting down");
        process = builder.start();
        if (closed) {
            close();
            throw new IOException("Minecraft is shutting down");
        }
        var port = new CompletableFuture<Integer>();
        Process current = process;
        Thread.ofPlatform().daemon().name("ExpertDataCode Workbench output").start(() -> {
            try (var reader = new BufferedReader(new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    var match = LISTENING.matcher(line);
                    if (match.find()) port.complete(Integer.parseInt(match.group(1)));
                    else if (!line.contains("http:") && !line.contains(token)) ExpertDataCode.LOG.debug("Code-OSS: {}", line);
                }
                port.completeExceptionally(new IOException("Code-OSS exited before opening a port (see latest.log)"));
            } catch (IOException error) {
                port.completeExceptionally(error);
            }
        });
        int listening = port.get(45, TimeUnit.SECONDS);
        PackWorkspace.writeAtomic(savedPort, Integer.toString(listening).getBytes(StandardCharsets.US_ASCII));
        return URI.create("http://127.0.0.1:" + listening + "/?tkn=" + token);
    }

    private static String preferredPort(Path savedPort) {
        try {
            int port = Integer.parseInt(Files.readString(savedPort).strip());
            if (port > 1024 && port < 65515) return port + "-" + (port + 20);
        } catch (IOException | NumberFormatException ignored) {
        }
        return "0";
    }

    private Path profilePath(Path installation) throws IOException {
        Path gameDir = home.getParent().toRealPath();
        Path profiles = installation.toAbsolutePath().normalize().getParent().getParent().resolve("profiles");
        // Code-OSS treats extensions installed under the open folder as workspace extensions.
        if (profiles.startsWith(gameDir) || profiles.startsWith(home.getParent().toAbsolutePath().normalize())) {
            String directory = System.getProperty("fabric.client.gametest") == null
                    ? ".expertdata-workbench-profiles" : "run-smoke-workbench-profiles";
            profiles = gameDir.resolveSibling(directory);
        }
        String identity = isWindows() ? gameDir.toString().toLowerCase(java.util.Locale.ROOT) : gameDir.toString();
        return profiles.resolve(PackWorkspace.digest(identity.getBytes(StandardCharsets.UTF_8)));
    }

    private static void migrateProfile(Path source, Path destination) throws IOException {
        if (!Files.isDirectory(source) || Files.exists(destination)) return;
        Path origin = source.toRealPath();
        Path temporary = Files.createTempDirectory(Files.createDirectories(destination.getParent()), "migrating-");
        try {
            try (var tree = Files.walk(source)) {
                for (Path original : tree.toList()) {
                    if (Files.isSymbolicLink(original) || !original.toRealPath().startsWith(origin)) continue;
                    Path target = temporary.resolve(source.relativize(original));
                    if (Files.isDirectory(original)) Files.createDirectories(target);
                    else if (Files.isRegularFile(original)
                            && !List.of("workbench.token", "vscode.lock").contains(original.getFileName().toString())) {
                        Files.copy(original, target);
                    }
                }
            }
            PackWorkspace.move(temporary, destination, false);
        } finally {
            PackWorkspace.deleteTree(temporary);
        }
    }

    private void installExtension(Path binary, Path server, Path profile, Path extensions) throws Exception {
        Path checksum = profile.resolve("expertdata-extension.sha256");
        byte[] packaged;
        try (var contents = getClass().getResourceAsStream("/expertdata/ExpertDataCode.vsix")) {
            if (contents == null) throw new IOException("Missing bundled ExpertDataCode.vsix");
            packaged = contents.readAllBytes();
        }
        String hash = "builtin:" + PackWorkspace.digest(packaged);
        if (Files.isRegularFile(checksum) && hash.equals(Files.readString(checksum))
                && Files.isRegularFile(extensions.resolve("extensions.json"))) return;
        Path vsix = profile.resolve("ExpertDataCode.vsix");
        PackWorkspace.writeAtomic(vsix, packaged);
        Path log = profile.resolve("extension-install.log");
        Process installation = new ProcessBuilder(binary.toString(), server.toString(),
                "--server-data-dir", profile.resolve("server").toString(),
                "--user-data-dir", profile.resolve("user").toString(), "--extensions-dir", extensions.toString(),
                "--install-builtin-extension", vsix.toString(), "--force")
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            if (!installation.waitFor(45, TimeUnit.SECONDS)) throw new IOException("Runtime installation timed out");
        } finally {
            if (installation.isAlive()) {
                installation.descendants().forEach(ProcessHandle::destroyForcibly);
                installation.destroyForcibly();
                installation.onExit().join();
            }
        }
        if (installation.exitValue() != 0) throw new IOException("Cannot install ExpertDataCode.vsix: " + Files.readString(log));
        PackWorkspace.writeAtomic(checksum, hash.getBytes(StandardCharsets.US_ASCII));
    }

    static URI folder(URI origin, Path path) {
        return URI.create(origin.toASCIIString() + "&folder=" + URLEncoder.encode(path.toUri().getPath(), StandardCharsets.UTF_8));
    }

    Path installation() { return installation; }

    static String token() {
        byte[] entropy = new byte[32];
        new SecureRandom().nextBytes(entropy);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
    }

    private static boolean isWindows() { return System.getProperty("os.name").startsWith("Windows"); }

    boolean running() { return process != null && process.isAlive(); }

    @Override public void close() {
        closed = true;
        Process current = process;
        if (current != null) {
            current.descendants().forEach(ProcessHandle::destroyForcibly);
            current.destroyForcibly();
        }
    }
}
