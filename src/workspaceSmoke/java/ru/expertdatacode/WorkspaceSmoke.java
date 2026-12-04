package ru.expertdatacode;

import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class WorkspaceSmoke {
    private static final String PACK = "datapacks/demo";
    private static final String TEXT = PACK + "/data/demo/function/hello.mcfunction";

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("expertdata-check-");
        try {
            run(root);
            System.out.println("Workspace smoke passed: ACL, concurrent text, reconnect, ZIP containment, binary revision and pack rollback");
        } finally {
            PackWorkspace.deleteTree(root);
        }
    }

    private static void run(Path root) throws Exception {
        Path state = root.resolve("world");
        var space = new SharedWorkspace(state);
        var owner = new SharedWorkspace.Actor(UUID.randomUUID(), "Owner", true);
        var alice = new SharedWorkspace.Actor(UUID.randomUUID(), "Alice", false);
        var bob = new SharedWorkspace.Actor(UUID.randomUUID(), "Bob", false);
        checkDenied(() -> space.action(alice, action("list", "")), "VIEW");
        space.action(alice, action("request", ""));
        check(space.action(owner, action("requests", "")).getAsJsonObject().has(alice.id().toString()), "request missing");
        grant(space, owner, alice, "VIEW", "EDIT", "CREATE");
        grant(space, owner, bob, "VIEW", "EDIT");
        space.action(alice, action("create", PACK));
        checkDenied(() -> space.require(alice, SharedWorkspace.Right.APPLY), "APPLY");
        checkDenied(() -> space.require(alice, SharedWorkspace.Right.COMMAND), "COMMAND");
        var initial = space.action(alice, action("document", TEXT)).getAsJsonObject();
        String identity = space.action(owner, action("status", "")).getAsJsonObject().get("workspace").getAsString();
        String text = initial.get("text").getAsString();
        space.action(alice, patch(identity, initial, 0, "# alice\n"));
        var merged = space.action(bob, patch(identity, initial, text.length(), "# bob\n")).getAsJsonObject();
        check(merged.get("text").getAsString().equals("# alice\n" + text + "# bob\n"), "concurrent edits lost text");
        space.disconnected(bob.id());
        var reconnected = space.action(bob, action("document", TEXT)).getAsJsonObject();
        check(reconnected.get("revision").getAsInt() == 2, "reconnected document differs");
        grant(space, owner, bob);
        checkDenied(() -> space.action(bob, action("read", TEXT)), "VIEW");
        var reopened = new SharedWorkspace(state);
        checkDenied(() -> reopened.action(bob, action("read", TEXT)), "VIEW");
        check(reopened.action(alice, action("status", "")).getAsJsonObject().get("workspace").getAsString().equals(identity),
                "workspace identity changed after restart");
        checkDenied(() -> space.packs().read("../access.json"), "inside datapacks");
        checkDenied(() -> space.packs().importZip("datapacks/bad", zip("../escape.json")), "Unsupported path");
        check(!Files.exists(root.resolve("escape.json")), "zip entry escaped");
        byte[] zip = space.packs().exportZip(PACK);
        space.packs().importZip("datapacks/copy", zip);
        check(Files.readString(space.packs().resolve(TEXT.replace("/demo/", "/copy/").replace("/data/copy/", "/data/demo/")))
                .equals(merged.get("text").getAsString()), "ZIP roundtrip differs");
        String asset = PACK + "/pack.png";
        String digest = space.packs().write(asset, new byte[]{1, 2}, true, null);
        space.packs().write(asset, new byte[]{3, 4}, false, digest);
        checkDenied(() -> space.packs().write(asset, new byte[]{5}, false, digest), "File changed");
        Path published = Files.createDirectories(root.resolve("published"));
        Path live = root.resolve("datapacks");
        var deployment = new PackDeployment(live, published, "demo");
        deployment.stage(space.packs().snapshot(PACK, published));
        deployment.commit();
        byte[] valid = Files.readAllBytes(live.resolve("expertdata-demo/pack.mcmeta"));
        Path bad = Files.createTempDirectory(published, "bad-");
        Files.writeString(bad.resolve("pack.mcmeta"), "{\"draft\":2}");
        deployment.stage(bad);
        deployment.abort();
        check(java.util.Arrays.equals(valid, Files.readAllBytes(live.resolve("expertdata-demo/pack.mcmeta"))),
                "aborting deployment did not restore previous contents");
        String overlap = TextEdits.apply("abXef",
                TextEdits.transform(TextEdits.replace(6, 1, 3, "B"), TextEdits.replace(6, 2, 2, "X")));
        check(overlap.equals("aXBef"), "overlapping edits discarded a concurrent insertion");
    }

    private static byte[] zip(String name) throws IOException {
        var out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write("{}".getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private static void grant(SharedWorkspace space, SharedWorkspace.Actor owner, SharedWorkspace.Actor target, String... rights)
            throws IOException {
        var request = action("grant", "");
        request.addProperty("target", target.id().toString());
        var values = new com.google.gson.JsonArray();
        for (String right : rights) values.add(right);
        request.add("rights", values);
        space.action(owner, request);
    }

    private static JsonObject patch(String id, JsonObject from, int offset, String inserted) {
        var request = action("patch", TEXT);
        request.addProperty("workspace", id);
        request.add("epoch", from.get("epoch"));
        request.add("revision", from.get("revision"));
        request.addProperty("offset", offset);
        request.addProperty("removed", 0);
        request.addProperty("inserted", inserted);
        return request;
    }

    private static JsonObject action(String op, String path) {
        var request = new JsonObject();
        request.addProperty("op", op);
        request.addProperty("path", path);
        return request;
    }

    private static void check(boolean value, String failure) {
        if (!value) throw new AssertionError(failure);
    }

    private static void checkDenied(Throwing task, String reason) throws IOException {
        try {
            task.run();
        } catch (IOException error) {
            check(error.getMessage().contains(reason), "unexpected error: " + error.getMessage());
            return;
        }
        throw new AssertionError("Operation succeeded without " + reason);
    }

    @FunctionalInterface interface Throwing { void run() throws IOException; }
}
