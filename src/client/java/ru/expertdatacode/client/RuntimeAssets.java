package ru.expertdatacode.client;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.zip.ZipFile;
import net.fabricmc.loader.api.FabricLoader;
import ru.expertdatacode.PackWorkspace;

/** Verified runtimes are shared by all launcher instances for the same OS, architecture and runtime ABI. */
public final class RuntimeAssets {
    public static final String WORKBENCH = "1.143.17232";
    private static final String NATIVE = "jcef-d3de827+cef-146.0.10+g8219561+chromium-146.0.7680.179";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private static volatile Path preparedChromium;

    record Asset(String label, boolean chromium, Path destination, Path legacy, URI source, long bytes, String hash) {}
    record Plan(Path cache, List<Asset> files) {
        List<Asset> downloads() { return files.stream().filter(asset -> !ready(asset, asset.destination) && !ready(asset, asset.legacy)).toList(); }
    }
    record Progress(String stage, String file, long current, long fileTotal, long downloaded, long total) {
        static Progress stage(String stage) { return new Progress(stage, "", 0, 0, 0, 0); }
    }

    private RuntimeAssets() {}

    static Plan plan(Path home) throws IOException {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        boolean windows = os.startsWith("windows");
        String arch = System.getProperty("os.arch");
        if (!(windows || os.startsWith("linux")) || !(arch.equals("amd64") || arch.equals("x86_64"))) {
            throw new IOException("ExpertDataCode requires Windows or Linux x86-64");
        }
        Path cache = cache(windows);
        String target = windows ? "win32-x64" : "linux-x64";
        String platform = windows ? "windows-amd64" : "linux-amd64";
        String workbenchName = "vscodium-reh-web-" + target + "-" + WORKBENCH + ".tar.gz";
        String nativeName = "jcef-natives-" + platform;
        return new Plan(cache, List.of(
                new Asset("Code-OSS Workbench", false, cache.resolve("vscodium-" + WORKBENCH + "-" + target),
                        home.resolve("vscodium-" + WORKBENCH), URI.create("https://github.com/VSCodium/vscodium/releases/download/"
                        + WORKBENCH + "/" + workbenchName), windows ? 95_599_178 : 102_751_725,
                        windows ? "391348e8fcecce9a6a14907d9663d5d0a67726abb2a001a71aaabe2616613489"
                                : "0d1e00fa4e3564617aba798a88395d9a5fb507d771d711e0454bb1065a030f7c"),
                new Asset("Chromium / JCEF", true, cache.resolve(NATIVE + "-" + platform),
                        FabricLoader.getInstance().getConfigDir().resolve("mcef-modern/jcef"),
                        URI.create("https://repo.maven.apache.org/maven2/me/friwi/" + nativeName + "/" + NATIVE
                                + "/" + nativeName + "-" + NATIVE + ".jar"), windows ? 162_120_546 : 147_903_463,
                        windows ? "e9a2d4ef3c33b372c24655ee4cdaf9ef23fe2de5f7e57410576569977299c4b4"
                                : "b089370c3bf8f853183ec822817e1b58348d90d1236bb6a26e921f513449dac2")));
    }

    private static Path cache(boolean windows) {
        String override = System.getProperty("expertdata.runtimeCache");
        if (FabricLoader.getInstance().isDevelopmentEnvironment() || System.getProperty("fabric.client.gametest") != null) {
            if (override != null && !override.isBlank()) return Path.of(override).toAbsolutePath().normalize();
        }
        String variable = System.getenv(windows ? "LOCALAPPDATA" : "XDG_DATA_HOME");
        Path home = Path.of(System.getProperty("user.home"));
        Path base = variable == null || variable.isBlank() ? home.resolve(windows ? "AppData/Local" : ".local/share") : Path.of(variable);
        return base.resolve("ExpertDataCode/runtime").toAbsolutePath().normalize();
    }

    static Path ensure(Plan plan, boolean allowed, Consumer<Progress> progress) throws Exception {
        Files.createDirectories(plan.cache);
        try (FileChannel channel = FileChannel.open(plan.cache.resolve(".install.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var ignored = channel.lock()) {
            List<Asset> downloads = plan.downloads();
            if (!downloads.isEmpty() && !allowed) throw new IOException("Runtime download needs confirmation");
            long total = downloads.stream().mapToLong(Asset::bytes).sum();
            long done = 0;
            Path workbench = null;
            for (Asset asset : plan.files) {
                if (!ready(asset, asset.destination)) {
                    if (Files.exists(asset.destination)) {
                        Path invalid = asset.destination.resolveSibling(asset.destination.getFileName() + ".incomplete");
                        PackWorkspace.deleteTree(invalid);
                        PackWorkspace.move(asset.destination, invalid, false);
                    }
                    if (ready(asset, asset.legacy)) {
                        progress.accept(Progress.stage("reusing"));
                        migrate(plan.cache, asset);
                    } else {
                        install(plan.cache, asset, done, total, progress);
                        done += asset.bytes;
                    }
                }
                if (asset.chromium) preparedChromium = asset.destination;
                else workbench = asset.destination;
            }
            return workbench;
        }
    }

    public static java.io.File chromiumDirectory(java.io.File original) {
        Path cache = preparedChromium;
        return cache == null ? original : cache.toFile();
    }

    private static boolean ready(Asset asset, Path path) {
        try {
            if (!Files.readString(path.resolve(".edc-integrity")).equals(inventory(path, asset.hash))) return false;
            if (!asset.chromium) {
                return Files.isRegularFile(path.resolve("out/server-main.js"))
                        && Files.readString(path.resolve(".verified")).strip().equals(asset.hash);
            }
            if (!Files.isRegularFile(path.resolve("install.lock"))
                    || !Files.isRegularFile(path.resolve(asset.destination.toString().endsWith("windows-amd64") ? "libcef.dll" : "libcef.so"))) return false;
            var metadata = JsonParser.parseString(Files.readString(path.resolve("build_meta.json"))).getAsJsonObject();
            return NATIVE.equals(metadata.get("release_tag").getAsString())
                    && asset.destination.toString().endsWith("-" + metadata.get("platform").getAsString());
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    static String inventory(Path root, String archiveHash) throws IOException {
        StringBuilder manifest = new StringBuilder(archiveHash).append('\n');
        try (var tree = Files.walk(root)) {
            for (Path file : tree.sorted().toList()) {
                if (Files.isSymbolicLink(file)) throw new IOException("Linked runtime file: " + file);
                if (!Files.isRegularFile(file) || file.equals(root.resolve(".edc-integrity"))) continue;
                try (var stream = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
                    stream.transferTo(java.io.OutputStream.nullOutputStream());
                    manifest.append(HexFormat.of().formatHex(stream.getMessageDigest().digest()))
                            .append(' ').append(root.relativize(file)).append('\n');
                } catch (java.security.NoSuchAlgorithmException error) {
                    throw new IOException(error);
                }
            }
        }
        return manifest.toString();
    }

    private static void migrate(Path cache, Asset asset) throws IOException {
        Path stage = Files.createTempDirectory(cache, "reuse-");
        try {
            try (var tree = Files.walk(asset.legacy)) {
                for (Path file : tree.toList()) {
                    if (Files.isSymbolicLink(file)) throw new IOException("Linked runtime cannot be copied: " + file);
                    Path path = stage.resolve(asset.legacy.relativize(file));
                    if (Files.isDirectory(file)) Files.createDirectories(path);
                    else if (!file.getFileName().toString().endsWith(".temp")) {
                        Files.copy(file, path, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                    }
                }
            }
            PackWorkspace.move(stage, asset.destination, false);
        } finally {
            PackWorkspace.deleteTree(stage);
        }
    }

    private static void install(Path cache, Asset asset, long done, long total, Consumer<Progress> progress) throws Exception {
        Path stage = Files.createTempDirectory(cache, "download-");
        try {
            Path archive = stage.resolve("download");
            download(asset, archive, done, total, progress);
            progress.accept(new Progress("extracting", asset.label, asset.bytes, asset.bytes, done + asset.bytes, total));
            Path tar = archive;
            if (asset.chromium) {
                tar = stage.resolve("native.tar.gz");
                try (var zip = new ZipFile(archive.toFile())) {
                    var entries = zip.stream().filter(entry -> entry.getName().endsWith(".tar.gz") && !entry.isDirectory()).toList();
                    if (entries.size() != 1) throw new IOException("JCEF native bundle has an unexpected layout");
                    try (var input = zip.getInputStream(entries.getFirst())) { Files.copy(input, tar); }
                }
            }
            Path contents = Files.createDirectory(stage.resolve("contents"));
            extract(tar, contents, stage.resolve("extract.log"));
            if (asset.chromium) Files.createFile(contents.resolve("install.lock"));
            else {
                if (!Files.isRegularFile(contents.resolve("out/server-main.js"))) {
                    try (var entries = Files.list(contents)) {
                        contents = entries.filter(path -> Files.isRegularFile(path.resolve("out/server-main.js")))
                                .findFirst().orElseThrow(() -> new IOException("Code-OSS server entry point is missing"));
                    }
                }
                Files.writeString(contents.resolve(".verified"), asset.hash);
            }
            Files.writeString(contents.resolve(".edc-integrity"), inventory(contents, asset.hash));
            if (!ready(asset, contents)) throw new IOException("Runtime archive did not match the expected build");
            PackWorkspace.move(contents, asset.destination, false);
        } finally {
            PackWorkspace.deleteTree(stage);
        }
    }

    private static void download(Asset asset, Path archive, long done, long total, Consumer<Progress> progress) throws Exception {
        progress.accept(new Progress("downloading", asset.label, 0, asset.bytes, done, total));
        HttpRequest request = HttpRequest.newBuilder(asset.source).timeout(Duration.ofMinutes(5)).GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        long length = 0;
        AtomicLong lastByte = new AtomicLong(System.nanoTime());
        AtomicBoolean stalled = new AtomicBoolean();
        try (var timer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().factory());
             var input = new DigestInputStream(response.body(), sha256);
             var output = Files.newOutputStream(archive)) {
            if (response.statusCode() != 200) throw new IOException(asset.label + " (HTTP " + response.statusCode() + ")");
            var timeout = timer.scheduleWithFixedDelay(() -> {
                if (System.nanoTime() - lastByte.get() >= TimeUnit.MINUTES.toNanos(1)) {
                    stalled.set(true);
                    try { response.body().close(); }
                    catch (IOException ignored) { }
                }
            }, 10, 10, TimeUnit.SECONDS);
            byte[] buffer = new byte[128 * 1024];
            int count;
            try {
                while ((count = input.read(buffer)) != -1) {
                    lastByte.set(System.nanoTime());
                    length += count;
                    if (length > asset.bytes || Thread.currentThread().isInterrupted()) throw new IOException("Download interrupted");
                    output.write(buffer, 0, count);
                    progress.accept(new Progress("downloading", asset.label, length, asset.bytes, done + length, total));
                }
            } finally {
                timeout.cancel(false);
            }
        } catch (IOException error) {
            if (stalled.get()) throw new IOException(asset.label + ": no data received for one minute", error);
            throw error;
        }
        if (stalled.get()) throw new IOException(asset.label + ": no data received for one minute");
        if (length != asset.bytes || !asset.hash.equals(HexFormat.of().formatHex(sha256.digest()))) {
            throw new IOException(asset.label + " failed size or SHA-256 verification");
        }
    }

    private static void extract(Path archive, Path contents, Path log) throws IOException, InterruptedException {
        Process unpack = new ProcessBuilder("tar", "-xf", archive.toString(), "-C", contents.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            if (!unpack.waitFor(120, TimeUnit.SECONDS)) throw new IOException("Runtime installation timed out");
        } finally {
            if (unpack.isAlive()) {
                unpack.descendants().forEach(ProcessHandle::destroyForcibly);
                unpack.destroyForcibly();
                unpack.onExit().join();
            }
        }
        if (unpack.exitValue() != 0) throw new IOException("Runtime extraction failed: " + Files.readString(log));
    }
}
