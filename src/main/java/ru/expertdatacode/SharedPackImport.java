package ru.expertdatacode;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class SharedPackImport {
    private SharedPackImport() {}

    static List<String> run(PackWorkspace workspace, Path state, Path datapacks, Path resources) {
        var warnings = new ArrayList<String>();
        Path ledgerPath = state.resolve("imported-packs.json");
        var ledger = new JsonObject();
        try {
            if (Files.isRegularFile(ledgerPath)) {
                ledger = JsonParser.parseString(Files.readString(ledgerPath)).getAsJsonObject();
            }
            Path drafts = state.resolve("world-drafts/datapacks");
            copy(workspace, ledger, "datapacks", drafts, warnings);
            copy(workspace, ledger, "datapacks", datapacks, warnings);
            if (resources != null) copy(workspace, ledger, "resourcepacks", resources, warnings);
            PackWorkspace.writeAtomic(ledgerPath, ledger.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException error) {
            ExpertDataCode.LOG.warn("Could not import world packs into the shared workspace", error);
            warnings.add("Some existing packs could not be imported. See the host log.");
        }
        return warnings;
    }

    private static void copy(PackWorkspace workspace, JsonObject ledger, String kind, Path directory,
                             List<String> warnings) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (var entries = Files.list(directory.toRealPath())) {
            for (Path source : entries.sorted().limit(PackWorkspace.MAX_PACKS).toList()) {
                String filename = source.getFileName().toString();
                boolean folder = Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS);
                boolean zip = Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                        && filename.toLowerCase(Locale.ROOT).endsWith(".zip");
                if ((!folder && !zip) || filename.startsWith(".")
                        || filename.startsWith("expertdata-local-") || filename.startsWith("expertdata-shared-")) continue;
                if (folder && !Files.isRegularFile(source.resolve("pack.mcmeta"), LinkOption.NOFOLLOW_LINKS)) continue;
                String key = kind + "/" + filename;
                if (ledger.has(key)) continue;
                String base = zip ? filename.substring(0, filename.length() - 4) : filename;
                String id = safeId(base);
                String target = kind + "/" + id;
                try {
                    if (Files.exists(workspace.resolve(target), LinkOption.NOFOLLOW_LINKS)) {
                        target = kind + "/" + id.substring(0, Math.min(51, id.length())) + "-"
                                + PackWorkspace.digest(filename.getBytes(StandardCharsets.UTF_8)).substring(0, 8);
                        if (Files.exists(workspace.resolve(target), LinkOption.NOFOLLOW_LINKS)) {
                            throw new IOException("A shared pack already uses this name");
                        }
                    }
                    if (folder) workspace.importDirectory(target, source);
                    else {
                        try (var bytes = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
                            workspace.importZip(target, bytes.readNBytes(PackWorkspace.MAX_ARCHIVE + 1));
                        }
                    }
                    ledger.addProperty(key, target);
                } catch (IOException | RuntimeException error) {
                    if (warnings.size() < 12) warnings.add(filename + ": " + ExpertDataCode.errorText(error));
                    ExpertDataCode.LOG.warn("Could not import {} into the shared workspace", key, error);
                }
            }
        } catch (IOException error) {
            warnings.add("Could not read " + kind + " on the host");
            ExpertDataCode.LOG.warn("Could not list {} on the host", kind, error);
        }
    }

    private static String safeId(String name) {
        String id = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-").replaceFirst("^-+", "");
        if (id.isEmpty() || id.matches("con|prn|aux|nul|com[0-9]|lpt[0-9]")) {
            id = "pack-" + PackWorkspace.digest(name.getBytes(StandardCharsets.UTF_8)).substring(0, 8);
        }
        return id.substring(0, Math.min(60, id.length()));
    }
}
