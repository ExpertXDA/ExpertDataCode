package ru.expertdatacode;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class PackWorkspace {
    public static final int MAX_FILE = 4 * 1024 * 1024;
    public static final int MAX_ARCHIVE = 16 * 1024 * 1024;
    private static final long MAX_TREE = 64L * 1024 * 1024;
    private static final int MAX_ENTRIES = 4096;
    private static final int MAX_DIRECTORIES = MAX_ENTRIES;
    static final int MAX_PACKS = 128;
    private static final long MAX_WORKSPACE_BYTES = MAX_TREE * 2;
    private static final int MAX_WORKSPACE_ENTRIES = MAX_ENTRIES * 2;
    private static final int MAX_WORKSPACE_DIRECTORIES = MAX_DIRECTORIES * 2;
    private static final Gson GSON = new Gson();
    private static final Set<String> DEVICE_NAMES = Set.of("con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");
    private final Path root;
    private final List<String> kinds;
    private final boolean workspaceLimits;

    public PackWorkspace(Path directory) throws IOException {
        this(directory, List.of("datapacks", "resourcepacks"), true);
    }

    PackWorkspace(Path directory, List<String> kinds) throws IOException {
        this(directory, kinds, false);
    }

    private PackWorkspace(Path directory, List<String> kinds, boolean workspaceLimits) throws IOException {
        Files.createDirectories(directory);
        root = directory.toRealPath();
        this.kinds = List.copyOf(kinds);
        this.workspaceLimits = workspaceLimits;
        for (String kind : this.kinds) {
            Files.createDirectories(resolve(kind));
        }
    }

    public Path root() {
        return root;
    }

    public Path resolve(String relative) throws IOException {
        checkPath(relative);
        Path current = root;
        if (relative.isEmpty()) return current;
        for (String part : relative.split("/")) {
            current = current.resolve(part);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)
                    && (Files.isSymbolicLink(current) || !current.toRealPath().equals(current))) {
                throw new IOException("Links and differently cased paths are blocked: " + relative);
            }
        }
        return current;
    }

    private static void checkPath(String relative) throws IOException {
        if (relative.isEmpty()) return;
        String[] parts = relative.split("/", -1);
        if (relative.length() > 420 || parts.length > 32
                || !(parts[0].equals("datapacks") || parts[0].equals("resourcepacks"))) {
            throw new IOException("Choose a path inside datapacks or resourcepacks");
        }
        for (String part : parts) {
            if (!part.matches("[a-z0-9_][a-z0-9_.-]{0,79}") || part.endsWith(".")
                    || DEVICE_NAMES.contains(part.split("\\.", 2)[0])) {
                throw new IOException("Unsupported path: " + relative);
            }
        }
        if (parts.length >= 2 && !parts[1].matches("[a-z0-9_][a-z0-9_-]{0,59}")) {
            throw new IOException("Unsupported pack ID: " + parts[1]);
        }
        if (parts.length >= 3) {
            String content = parts[0].equals("datapacks") ? "data" : "assets";
            boolean standard = parts[2].equals(content);
            boolean metadata = Set.of("pack.mcmeta", "pack.png").contains(parts[2]);
            boolean overlay = parts[2].matches("[a-z0-9_][a-z0-9_-]*")
                    && (parts.length == 3 || parts[3].equals(content));
            if (!standard && !(metadata && parts.length == 3) && !overlay) {
                throw new IOException("Unsupported pack entry: " + relative);
            }
        }
    }

    public boolean isPack(String path) {
        return path.split("/", -1).length == 2;
    }

    private Path entry(String path) throws IOException {
        if (path.split("/", -1).length < 2) throw new IOException("Select a pack or its contents");
        return resolve(path);
    }

    synchronized void importDirectory(String path, Path source) throws IOException {
        Path destination = entry(path);
        if (!isPack(path) || !Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)
                || !source.toRealPath().equals(source.toAbsolutePath().normalize())) {
            throw new IOException("Choose a pack directory without links");
        }
        CheckedTree tree = inspectTree(source, destination);
        checkWorkspaceQuota(workspaceUsage().plus(tree.usage.adjust(0, 0, 0, 1)));
        Path stage = Files.createTempDirectory(destination.getParent(), ".edc-import-");
        try {
            for (Path file : tree.paths) {
                Path target = stage.resolve(source.relativize(file));
                if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(target);
                else Files.copy(file, target, LinkOption.NOFOLLOW_LINKS);
            }
            inspectTree(stage, destination);
            checkWorkspaceQuota(workspaceUsage());
            validate(stage);
            move(stage, destination, false);
        } finally {
            deleteTree(stage);
        }
    }

    public synchronized void createPack(String path) throws IOException {
        Path target = entry(path);
        if (!isPack(path)) throw new IOException("Select a pack ID");
        Usage before = workspaceUsage();
        checkWorkspaceQuota(before.adjust(1, 0, 1, 1));
        Path stage = Files.createTempDirectory(target.getParent(), ".edc-create-");
        try {
            boolean data = path.startsWith("datapacks/");
            String id = target.getFileName().toString();
            Files.writeString(stage.resolve("pack.mcmeta"), packMetadata(id, data));
            if (data) {
                Path functions = Files.createDirectories(stage.resolve("data").resolve(id).resolve("function"));
                Files.writeString(functions.resolve("hello.mcfunction"), "say Hello from " + id + "\n");
            } else {
                Path lang = Files.createDirectories(stage.resolve("assets").resolve(id).resolve("lang"));
                Files.writeString(lang.resolve("en_us.json"), "{\n  \"" + id + ".hello\": \"Hello\"\n}\n");
            }
            checkedTree(stage, target);
            checkWorkspaceQuota(workspaceUsage());
            move(stage, target, false);
        } finally {
            deleteTree(stage);
        }
    }

    public List<Entry> list(String path) throws IOException {
        Path directory = resolve(path);
        if (!Files.isDirectory(directory)) throw new IOException("Directory not found: " + path);
        List<Entry> result = new ArrayList<>();
        try (Stream<Path> entries = Files.list(directory)) {
            for (Path child : entries.limit(MAX_ENTRIES + 1L).toList()) {
                String name = child.getFileName().toString();
                String relative = path.isEmpty() ? name : path + "/" + name;
                try {
                    if (resolve(relative).equals(child)) result.add(stat(relative));
                } catch (IOException ignored) {
                    // Physical workspaces may contain local editor metadata.
                }
            }
        }
        if (result.size() > MAX_ENTRIES) throw new IOException("Too many directory entries");
        return result;
    }

    public Entry stat(String path) throws IOException {
        Path file = resolve(path);
        if (!Files.exists(file)) throw new IOException("File not found: " + path);
        boolean directory = Files.isDirectory(file);
        return new Entry(file.getFileName().toString(), directory,
                directory ? 0 : Files.size(file), Files.getLastModifiedTime(file).toMillis());
    }

    public byte[] read(String path) throws IOException {
        Path file = entry(path);
        if (!Files.isRegularFile(file)) throw new IOException("File not found: " + path);
        try (var stream = Files.newInputStream(file)) {
            byte[] content = stream.readNBytes(MAX_FILE + 1);
            if (content.length > MAX_FILE) throw new IOException("File exceeds 4 MiB: " + path);
            return content;
        }
    }

    private static String packMetadata(String id, boolean data) throws IOException {
        try (var stream = net.minecraft.SharedConstants.class.getResourceAsStream("/version.json")) {
            if (stream == null) throw new IOException("Missing Minecraft version metadata");
            var version = GSON.fromJson(new java.io.InputStreamReader(stream, StandardCharsets.UTF_8), JsonObject.class);
            var formats = version.getAsJsonObject("pack_version");
            String kind = data ? "data" : "resource";
            var pack = new JsonObject();
            pack.addProperty("description", id);
            if (formats.has(kind)) {
                pack.addProperty("pack_format", formats.get(kind).getAsInt());
            } else {
                var format = new com.google.gson.JsonArray();
                format.add(formats.get(kind + "_major").getAsInt());
                format.add(formats.get(kind + "_minor").getAsInt());
                pack.add("min_format", format);
                pack.add("max_format", format);
            }
            var root = new JsonObject();
            root.add("pack", pack);
            return new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root) + "\n";
        }
    }

    public synchronized String write(String path, byte[] bytes, boolean create, String expected) throws IOException {
        Path file = entry(path);
        if (isPack(path)) throw new IOException("Create a pack folder first, then create the file inside it");
        boolean exists = Files.exists(file, LinkOption.NOFOLLOW_LINKS);
        if (exists && (expected == null || !expected.equals(digest(read(path))))) {
            throw new WorkspaceFailure("FILE_CHANGED", "File changed. Reopen it before overwriting: " + path);
        }
        if (!exists && (!create || expected != null)) throw new WorkspaceFailure("FILE_REMOVED", "File was removed: " + path);
        if (bytes.length > MAX_FILE) throw new IOException("File exceeds 4 MiB");
        long previous = exists ? Files.readAttributes(file, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS).size() : 0;
        long entries = exists ? 0 : 1;
        long byteDelta = bytes.length - previous;
        checkPackQuota(treeUsage(packRoot(path)).adjust(entries, byteDelta, 0, 0));
        checkWorkspaceQuota(workspaceUsage().adjust(entries, byteDelta, 0, 0));
        writeAtomic(file, bytes);
        return digest(bytes);
    }

    public synchronized void mkdir(String path) throws IOException {
        Path directory = entry(path);
        checkPackQuota(treeUsage(packRoot(path)).adjust(1, 0, 1, 0));
        checkWorkspaceQuota(workspaceUsage().adjust(1, 0, 1, isPack(path) ? 1 : 0));
        Files.createDirectory(directory);
    }

    public synchronized void delete(String path, boolean recursive) throws IOException {
        Path file = entry(path);
        if (!Files.exists(file)) throw new IOException("File not found: " + path);
        if (recursive) {
            deleteTree(file);
        } else {
            Files.delete(file);
        }
    }

    public synchronized void rename(String from, String to) throws IOException {
        Path source = entry(from);
        Path target = entry(to);
        if (target.startsWith(source)) throw new IOException("Cannot move a directory into itself");
        CheckedTree moved = inspectTree(source, target);
        if (!packPath(from).equals(packPath(to))) {
            checkPackQuota(treeUsage(packRoot(to)).plus(moved.usage));
        }
        long packDelta = (isPack(to) ? 1 : 0) - (isPack(from) ? 1 : 0);
        checkWorkspaceQuota(workspaceUsage().adjust(0, 0, 0, packDelta));
        move(source, target, false);
    }

    public synchronized void importZip(String path, byte[] payload) throws IOException {
        Path destination = entry(path);
        if (!isPack(path) || payload.length > MAX_ARCHIVE) throw new IOException("Invalid ZIP import");
        Usage before = workspaceUsage();
        checkWorkspaceQuota(before.adjust(1, 0, 1, 1));
        Path stage = Files.createTempDirectory(destination.getParent(), ".edc-import-");
        Set<String> seen = new java.util.HashSet<>();
        Set<String> materialized = new java.util.HashSet<>();
        Set<String> directories = new java.util.HashSet<>();
        materialized.add("");
        directories.add("");
        long total = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(payload), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() && name.endsWith("/")) name = name.substring(0, name.length() - 1);
                checkPath(path + "/" + name);
                if (!seen.add(name) || seen.size() > MAX_ENTRIES) throw new IOException("Duplicate or too many ZIP entries");
                registerZipPath(name, entry.isDirectory(), materialized, directories);
                Path file = stage.resolve(name);
                if (entry.isDirectory()) {
                    checkWorkspaceQuota(before.plus(new Usage(materialized.size(), total, directories.size(), 1)));
                    Files.createDirectories(file);
                } else {
                    byte[] content = zip.readNBytes(MAX_FILE + 1);
                    total += content.length;
                    if (content.length > MAX_FILE || total > MAX_TREE) throw new IOException("Unpacked ZIP exceeds limits");
                    checkWorkspaceQuota(before.plus(new Usage(materialized.size(), total, directories.size(), 1)));
                    Files.createDirectories(file.getParent());
                    Files.write(file, content, java.nio.file.StandardOpenOption.CREATE_NEW);
                }
            }
            checkedTree(stage, destination);
            validate(stage);
            checkWorkspaceQuota(workspaceUsage());
            move(stage, destination, false);
        } finally {
            deleteTree(stage);
        }
    }

    public byte[] exportZip(String path) throws IOException {
        Path source = entry(path);
        if (!isPack(path)) throw new IOException("Select a pack to export");
        return exportTree(source, checkedTree(source));
    }

    static byte[] exportTree(Path source, List<Path> paths) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        long total = 0;
        try (var zip = new ZipOutputStream(result, StandardCharsets.UTF_8)) {
            for (Path file : paths) {
                if (file.equals(source)) continue;
                boolean directory = Files.isDirectory(file);
                zip.putNextEntry(new ZipEntry(source.relativize(file).toString().replace('\\', '/')
                        + (directory ? "/" : "")));
                if (!directory) {
                    try (var input = Files.newInputStream(file)) {
                        byte[] bytes = input.readNBytes(MAX_FILE + 1);
                        total += bytes.length;
                        if (bytes.length > MAX_FILE || total > MAX_TREE) throw new IOException("Pack export exceeds limits");
                        zip.write(bytes);
                    }
                }
                zip.closeEntry();
                if (result.size() > MAX_ARCHIVE) throw new IOException("ZIP exceeds 16 MiB");
            }
        }
        return result.toByteArray();
    }

    public List<SourceReference> functionReferences(String id) throws IOException {
        if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || id.length() > 200) throw new IOException("Invalid function ID");
        Pattern target = Pattern.compile("\\bfunction\\s+(" + Pattern.quote(id) + ")(?![a-z0-9_./-])");
        List<SourceReference> result = new ArrayList<>();
        int examined = 0;
        for (Entry pack : list("datapacks")) {
            if (!pack.directory) continue;
            for (Path file : checkedTree(resolve("datapacks/" + pack.name))) {
                if (!file.toString().endsWith(".mcfunction") || !Files.isRegularFile(file)) continue;
                if (++examined > 1000) return result;
                String path = relative(file);
                String[] lines = new String(read(path), StandardCharsets.UTF_8).split("\\R", -1);
                for (int line = 0; line < lines.length; line++) {
                    if (lines[line].stripLeading().startsWith("#")) continue;
                    var matcher = target.matcher(lines[line]);
                    while (matcher.find()) {
                        result.add(new SourceReference(path, line, matcher.start(1), matcher.end(1)));
                        if (result.size() >= 250) return result;
                    }
                }
            }
        }
        return result;
    }

    List<TextMatch> search(String query) throws IOException {
        if (query.isBlank() || query.length() > 160 || query.indexOf('\n') != -1) {
            throw new IOException("Enter a single line of up to 160 characters");
        }
        Pattern term = Pattern.compile(query, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        List<TextMatch> matches = new ArrayList<>();
        long remaining = MAX_TREE;
        for (String kind : List.of("datapacks", "resourcepacks")) {
            for (Path file : checkedTree(resolve(kind))) {
                if (!Files.isRegularFile(file) || !file.getFileName().toString()
                        .matches(".*\\.(mcfunction|json|mcmeta|txt|lang|fsh|vsh|glsl|properties|md)$")) continue;
                String path = relative(file);
                byte[] bytes = read(path);
                remaining -= bytes.length;
                if (remaining < 0) return matches;
                String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\\R", -1);
                for (int line = 0; line < lines.length; line++) {
                    var match = term.matcher(lines[line]);
                    if (!match.find()) continue;
                    String preview = lines[line].substring(Math.max(0, match.start() - 24),
                            Math.min(lines[line].length(), match.end() + 32));
                    matches.add(new TextMatch(path, line, match.start(), match.end(), preview));
                    if (matches.size() >= 150) return matches;
                }
            }
        }
        return matches;
    }

    record TextMatch(String path, int line, int start, int end, String preview) {}

    public Path snapshot(String path, Path parent) throws IOException {
        Path source = entry(path);
        if (!isPack(path) || !Files.isDirectory(source)) throw new IOException("Pack directory not found");
        Path staged = Files.createTempDirectory(parent, "edc-stage-");
        try {
            for (Path file : checkedTree(source)) {
                Path destination = staged.resolve(source.relativize(file));
                if (Files.isDirectory(file)) Files.createDirectories(destination);
                else Files.write(destination, read(relative(file)));
            }
            validate(staged);
            return staged;
        } catch (IOException | RuntimeException error) {
            deleteTree(staged);
            throw error;
        }
    }

    private List<Path> checkedTree(Path source) throws IOException {
        return inspectTree(source, source).paths;
    }

    private List<Path> checkedTree(Path source, Path logicalRoot) throws IOException {
        return inspectTree(source, logicalRoot).paths;
    }

    private CheckedTree inspectTree(Path source, Path logicalRoot) throws IOException {
        try (var paths = Files.walk(source)) {
            List<Path> entries = paths.limit(MAX_ENTRIES + 1L).toList();
            if (entries.size() > MAX_ENTRIES) throw new IOException("Pack has too many entries");
            Usage usage = Usage.NONE;
            for (Path file : entries) {
                Path logical = logicalRoot.resolve(source.relativize(file));
                resolve(relative(logical));
                BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                if (attributes.isDirectory()) {
                    usage = usage.adjust(1, 0, 1, 0);
                    continue;
                }
                if (!attributes.isRegularFile()) throw new IOException("Unsupported file: " + relative(logical));
                if (attributes.size() > MAX_FILE) throw new IOException("Pack exceeds the workspace limits");
                usage = usage.adjust(1, attributes.size(), 0, 0);
            }
            checkPackQuota(usage);
            return new CheckedTree(entries, usage);
        }
    }

    private Path packRoot(String path) throws IOException {
        return resolve(packPath(path));
    }

    private static String packPath(String path) {
        String[] parts = path.split("/", -1);
        return parts[0] + "/" + parts[1];
    }

    private Usage treeUsage(Path source) throws IOException {
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) return Usage.NONE;
        Usage result = Usage.NONE;
        try (var paths = Files.walk(source)) {
            for (var iterator = paths.iterator(); iterator.hasNext();) {
                Path file = iterator.next();
                BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                result = result.adjust(1, attributes.isDirectory() ? 0 : attributes.size(),
                        attributes.isDirectory() ? 1 : 0, 0);
            }
        }
        return result;
    }

    private Usage workspaceUsage() throws IOException {
        if (!workspaceLimits) return Usage.NONE;
        Usage result = new Usage(1, 0, 1, 0);
        long packs = 0;
        for (String kind : kinds) {
            Path directory = root.resolve(kind);
            result = result.plus(treeUsage(directory));
            if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                try (var entries = Files.list(directory)) {
                    packs = cappedAdd(packs, entries.limit(MAX_PACKS + 1L).count());
                }
            }
        }
        return result.adjust(0, 0, 0, packs);
    }

    private static void registerZipPath(String name, boolean directory, Set<String> materialized,
                                        Set<String> directories) throws IOException {
        String current = "";
        String[] parts = name.split("/", -1);
        for (int index = 0; index < parts.length; index++) {
            current = current.isEmpty() ? parts[index] : current + "/" + parts[index];
            materialized.add(current);
            if (index < parts.length - 1 || directory) directories.add(current);
        }
        if (materialized.size() > MAX_ENTRIES) throw new IOException("ZIP materializes too many entries");
        if (directories.size() > MAX_DIRECTORIES) throw new IOException("ZIP materializes too many directories");
    }

    private static void checkPackQuota(Usage usage) throws IOException {
        if (usage.entries > MAX_ENTRIES) throw new IOException("Pack has too many entries");
        if (usage.directories > MAX_DIRECTORIES) throw new IOException("Pack has too many directories");
        if (usage.bytes > MAX_TREE) throw new IOException("Pack exceeds the workspace limits");
    }

    private void checkWorkspaceQuota(Usage usage) throws IOException {
        if (!workspaceLimits) return;
        if (usage.entries > MAX_WORKSPACE_ENTRIES) throw new IOException("Workspace has too many entries");
        if (usage.directories > MAX_WORKSPACE_DIRECTORIES) throw new IOException("Workspace has too many directories");
        if (usage.packs > MAX_PACKS) throw new IOException("Workspace has too many packs");
        if (usage.bytes > MAX_WORKSPACE_BYTES) throw new IOException("Workspace exceeds the storage limit");
    }

    private static long cappedAdd(long left, long right) {
        if (right > 0 && left > Long.MAX_VALUE - right) return Long.MAX_VALUE;
        if (right < 0 && left < -right) return 0;
        return left + right;
    }

    static void validate(Path pack) throws IOException {
        Path metadata = pack.resolve("pack.mcmeta");
        JsonElement config = Files.isRegularFile(metadata) ? parseJson(metadata) : null;
        if (config == null || !config.isJsonObject() || !config.getAsJsonObject().has("pack")
                || !config.getAsJsonObject().get("pack").isJsonObject()) {
            throw new IOException("pack.mcmeta must contain a pack object");
        }
        try (var paths = Files.walk(pack)) {
            for (Path path : paths.filter(Files::isRegularFile).toList()) {
                String name = path.getFileName().toString();
                if (name.endsWith(".json") || name.endsWith(".mcmeta")) {
                    try {
                        parseJson(path);
                    } catch (IOException e) {
                        throw new IOException(pack.relativize(path).toString().replace('\\', '/') + ": " + e.getMessage(), e);
                    }
                }
            }
        }
    }

    private static JsonElement parseJson(Path path) throws IOException {
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            var json = new com.google.gson.stream.JsonReader(reader);
            json.setStrictness(com.google.gson.Strictness.STRICT);
            JsonElement parsed = GSON.fromJson(json, JsonElement.class);
            if (parsed == null || json.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw new IOException("Expected one JSON value");
            }
            return parsed;
        } catch (RuntimeException error) {
            throw new IOException(error.getMessage(), error);
        }
    }

    private String relative(Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    public static void writeAtomic(Path file, byte[] bytes) throws IOException {
        Path staged = Files.createTempFile(file.getParent(), ".edc-", ".tmp");
        try {
            Files.write(staged, bytes);
            move(staged, file, true);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    public static void move(Path source, Path target, boolean replace) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                moveOnce(source, target, replace);
                return;
            } catch (AccessDeniedException error) {
                if (attempt == 2) throw error;
                try {
                    Thread.sleep(45L * (attempt + 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw error;
                }
            }
        }
    }

    private static void moveOnce(Path source, Path target, boolean replace) throws IOException {
        if (!replace) {
            Files.move(source, target);
            return;
        }
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    public record Entry(String name, boolean directory, long size, long modified) {}
    public record SourceReference(String path, int line, int start, int end) {}
    private record CheckedTree(List<Path> paths, Usage usage) {}
    private record Usage(long entries, long bytes, long directories, long packs) {
        private static final Usage NONE = new Usage(0, 0, 0, 0);

        private Usage adjust(long entryDelta, long byteDelta, long directoryDelta, long packDelta) {
            return new Usage(cappedAdd(entries, entryDelta), cappedAdd(bytes, byteDelta),
                    cappedAdd(directories, directoryDelta), cappedAdd(packs, packDelta));
        }

        private Usage plus(Usage other) {
            return adjust(other.entries, other.bytes, other.directories, other.packs);
        }
    }
}
