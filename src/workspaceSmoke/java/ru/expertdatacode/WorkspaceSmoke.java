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
            System.out.println("Workspace smoke passed: ACL, concurrent text, reconnect, ZIP containment, quotas, cleanup and pack rollback");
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
        check(space.hasAccess(owner), "owner lacks upload priority");
        check(!space.hasAccess(alice), "ungranted player has upload priority");
        checkDenied(() -> space.action(alice, action("list", "")), "VIEW");
        space.action(alice, action("request", ""));
        check(space.action(owner, action("requests", "")).getAsJsonObject().has(alice.id().toString()), "request missing");
        var invite = space.invite(owner, alice.id());
        checkDenied(() -> space.answer(bob, invite.token(), owner, true), "expired");
        checkDenied(() -> space.action(alice, action("list", "")), "VIEW");
        space.answer(alice, invite.token(), owner, false);
        checkDenied(() -> space.answer(alice, invite.token(), owner, true), "expired");
        var expired = space.invite(owner, alice.id());
        space.disconnected(alice.id());
        checkDenied(() -> space.answer(alice, expired.token(), owner, true), "expired");
        var accepted = space.invite(owner, alice.id());
        space.answer(alice, accepted.token(), owner, true);
        checkDenied(() -> space.answer(alice, accepted.token(), owner, true), "expired");
        grant(space, owner, bob, "VIEW", "EDIT");
        check(space.hasAccess(alice), "granted player lacks upload priority");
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
        check(!space.hasAccess(bob), "revoked player retains upload priority");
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
        importHostPacks(root.resolve("host-packs"));
        quotaChecks(root.resolve("quota"));
        concurrentChanges(space, owner, identity);
        worldSnapshots(root);
        backupFailure(root);
        diagnosticsRetention();
    }

    private static void concurrentChanges(SharedWorkspace space, SharedWorkspace.Actor owner, String identity) throws Exception {
        String base = "a\nb\nc\n";
        Files.writeString(space.packs().resolve(TEXT), base);
        checkDenied(() -> space.action(owner, action("document", TEXT)), "outside");
        var version = space.action(owner, action("document", TEXT)).getAsJsonObject();
        var delete = patch(identity, version, 2, "");
        delete.addProperty("removed", 2);
        space.action(owner, delete);
        var multi = patch(identity, version, 0, "A");
        multi.addProperty("removed", 1);
        var edits = new com.google.gson.JsonArray();
        edits.add(multi.deepCopy());
        var tail = patch(identity, version, 4, "C");
        tail.addProperty("removed", 1);
        edits.add(tail);
        multi.add("edits", edits);
        multi.addProperty("updates", true);
        var merged = space.action(owner, multi).getAsJsonObject();
        var remote = merged.getAsJsonArray("updates").get(0).getAsJsonArray();
        var runs = new java.util.ArrayList<TextEdits.Run>();
        for (var item : remote) {
            var run = item.getAsJsonObject();
            runs.add(new TextEdits.Run(run.get("count").getAsInt(), run.has("insert") ? run.get("insert").getAsString() : null));
        }
        check(TextEdits.apply("A\nb\nC\n", runs).equals("A\nC\n"), "Remote updates did not match the caller's edit");
        check(Files.readString(space.packs().resolve(TEXT)).equals("A\nC\n"), "Deleted middle line returned");
        for (int i = 0; i < 20; i++) {
            var current = space.action(owner, action("document", TEXT)).getAsJsonObject();
            var replace = patch(identity, current, 0, String.valueOf(i % 2).repeat(250_000));
            replace.addProperty("removed", current.get("text").getAsString().length());
            space.action(owner, replace);
        }
        try {
            space.action(owner, multi);
            throw new AssertionError("Stale history accepted");
        } catch (WorkspaceFailure error) {
            check(error.code.equals("HISTORY_EXPIRED"), "Incorrect history code");
        }
    }

    private static void backupFailure(Path root) throws Exception {
        Path live = Files.createDirectories(root.resolve("backup-test/demo"));
        Path original = Files.writeString(live.resolve("pack.mcmeta"), "original");
        var history = new WorldPackHistory(live.getParent(), root.resolve("backup-history"));
        var record = history.record("demo");
        Files.createFile(record.home().resolve("last-good"));
        checkDenied(() -> history.remember(java.util.List.of("file/demo")), "backup");
        check(Files.readString(original).equals("original"), "Failed checkpoint changed original pack");
    }

    private static void diagnosticsRetention() {
        try (var diagnostics = new GameDiagnostics("ExpertDataCode test")) {
            long cursor = diagnostics.cursor();
            var event = org.apache.logging.log4j.core.impl.Log4jLogEvent.newBuilder()
                    .setLoggerName("net.minecraft.server.ServerFunctionLibrary")
                    .setLevel(org.apache.logging.log4j.Level.ERROR)
                    .setMessage(new org.apache.logging.log4j.message.SimpleMessage("Test reload rejected")).build();
            diagnostics.append(event);
            var warning = event.asBuilder().setLevel(org.apache.logging.log4j.Level.WARN).build();
            for (int i = 0; i < 250; i++) diagnostics.append(warning);
            check(diagnostics.since(cursor).stream().anyMatch(GameDiagnostics::dataReloadError), "Reload error was lost");
            check(diagnostics.since(diagnostics.cursor()).isEmpty(), "Old error contaminated later reload");
        }
    }

    private static void worldSnapshots(Path root) throws Exception {
        var history = new WorldPackHistory(root.resolve("world-live"), root.resolve("history"));
        var record = history.record("demo");
        Files.createDirectories(record.live());
        Files.writeString(record.live().resolve("file"), "original");
        history.remember(java.util.List.of("file/demo"));
        Files.writeString(record.draft().resolve("file"), "A");
        var candidate = record.saveCurrent();
        record.replaceLive(candidate);
        Files.writeString(record.draft().resolve("file"), "B");
        record.commit(candidate);
        check(Files.readString(record.live().resolve("file")).equals("A"), "Live version changed");
        check(Files.readString(record.last().resolve("file")).equals("A"), "Incorrect last good");
        record.replaceLive(record.draft());
        history.recover();
        check(Files.readString(record.live().resolve("file")).equals("A"), "Interrupted reload lost A");
        check(Files.readString(record.draft().resolve("file")).equals("B"), "Interrupted reload lost B");
    }

    private static void importHostPacks(Path root) throws Exception {
        var host = new PackWorkspace(root.resolve("host"));
        host.createPack("datapacks/quest");
        host.createPack("resourcepacks/icons");
        Path archive = root.resolve("host/resourcepacks/Owner Assets.zip");
        Files.write(archive, host.exportZip("resourcepacks/icons"));
        host.delete("resourcepacks/icons", true);

        Path state = root.resolve("state");
        var shared = new SharedWorkspace(state);
        var owner = new SharedWorkspace.Actor(UUID.randomUUID(), "owner", true);
        var guest = new SharedWorkspace.Actor(UUID.randomUUID(), "guest", false);
        var invitation = shared.invite(owner, guest.id());
        shared.answer(guest, invitation.token(), owner, true);
        check(SharedPackImport.run(shared.packs(), state, host.root().resolve("datapacks"),
                host.root().resolve("resourcepacks")).isEmpty(), "Host pack import failed");
        check(shared.action(guest, action("list", "resourcepacks")).toString().contains("owner-assets"),
                "Accepted guest cannot list the host resource pack");
        shared.action(guest, action("mkdir", "datapacks/new-pack"));
        check(shared.action(guest, action("stat", "datapacks/new-pack/pack.mcmeta")).isJsonObject(),
                "Explorer pack folder didn't get metadata");
        String path = "datapacks/quest/data/quest/function/guest.mcfunction";
        var create = action("write", path);
        create.addProperty("data", SharedWorkspace.encode("say hello".getBytes(StandardCharsets.UTF_8)));
        shared.action(guest, create);
        check(new String(shared.packs().read(path), StandardCharsets.UTF_8).equals("say hello"),
                "Guest could not create the file");
        check(SharedPackImport.run(shared.packs(), state, host.root().resolve("datapacks"),
                host.root().resolve("resourcepacks")).isEmpty(), "Repeated import duplicated a pack");
        check(shared.packs().list("datapacks").size() == 2, "Repeated import changed existing drafts");
        check(!Files.exists(host.resolve(path)), "Editing the shared draft changed the running pack");
    }

    private static void quotaChecks(Path root) throws Exception {
        var packs = new PackWorkspace(root);
        checkDenied(() -> packs.importZip("datapacks/deep", deepZip()), "materializes too many entries");
        check(!Files.exists(packs.resolve("datapacks/deep")), "oversized physical ZIP tree was committed");

        for (int index = 0; index < PackWorkspace.MAX_PACKS; index++) {
            packs.createPack("datapacks/pack_" + index);
        }
        checkDenied(() -> packs.createPack("datapacks/one_too_many"), "too many packs");
        packs.delete("datapacks/pack_0", true);
        packs.createPack("datapacks/replacement");
        check(Files.isDirectory(packs.resolve("datapacks/replacement")), "deletion did not release pack quota");

        Path oversized = Files.createDirectories(packs.resolve("datapacks/oversized"));
        Files.write(oversized.resolve("large.bin"), new byte[PackWorkspace.MAX_FILE + 1]);
        packs.delete("datapacks/oversized", true);
        check(!Files.exists(oversized), "recursive cleanup rejected an over-limit pack");
    }

    private static byte[] deepZip() throws IOException {
        var out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("pack.mcmeta"));
            zip.write("{\"pack\":{}}".getBytes(StandardCharsets.UTF_8));
            for (int entry = 0; entry < 150; entry++) {
                StringBuilder name = new StringBuilder("data/n_").append(entry);
                for (int depth = 0; depth < 27; depth++) name.append("/d_").append(depth);
                zip.putNextEntry(new ZipEntry(name.append("/value.json").toString()));
                zip.write("{}".getBytes(StandardCharsets.UTF_8));
            }
        }
        return out.toByteArray();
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
