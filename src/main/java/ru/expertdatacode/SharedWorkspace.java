package ru.expertdatacode;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class SharedWorkspace {
    public static final Gson JSON = new Gson();
    private static final int TEXT_LIMIT = 256 * 1024;
    private static final int HISTORY_LIMIT = 128;
    private static final int MAX_DOCUMENTS = 64;
    private final Path state;
    private final PackWorkspace packs;
    private final UUID workspaceId;
    private final Map<UUID, EnumSet<Right>> grants = new HashMap<>();
    private final Map<UUID, String> requests = new LinkedHashMap<>();
    private final Map<UUID, Invitation> invitations = new ConcurrentHashMap<>();
    private static final EnumSet<Right> EDITOR = EnumSet.of(Right.VIEW, Right.EDIT, Right.CREATE);
    private final Map<UUID, Presence> presence = new ConcurrentHashMap<>();
    private final Map<String, Document> documents = new LinkedHashMap<>(16, .75F, true);
    private volatile Set<UUID> grantedActors = Set.of();
    private long tree;

    public SharedWorkspace(Path state) throws IOException {
        this.state = state;
        packs = new PackWorkspace(state.resolve("draft"));
        Path acl = state.resolve("access.json");
        if (Files.exists(acl)) {
            Stored stored = JSON.fromJson(Files.readString(acl), Stored.class);
            workspaceId = stored.id;
            grants.putAll(stored.grants);
        } else {
            workspaceId = UUID.randomUUID();
            saveGrants();
        }
        refreshGrantedActors();
    }

    public PackWorkspace packs() { return packs; }

    public void verifyIdentity(JsonObject request) throws IOException {
        String identity = optional(request, "workspace", null);
        if (identity != null && !workspaceId.toString().equals(identity)) {
            throw new IOException("This folder belongs to a different Minecraft world");
        }
    }

    public enum Right { VIEW, EDIT, CREATE, DELETE, APPLY, COMMAND, LOGS, MANAGE }

    public record Actor(UUID id, String name, boolean owner) {}
    record Stored(UUID id, Map<UUID, EnumSet<Right>> grants) {}
    record Presence(UUID id, String name, String path, int revision, int anchor, int active, long time) {}

    public void require(Actor actor, Right right) throws IOException {
        if (!allowed(actor, right)) throw new IOException("Permission required: " + right);
    }

    boolean hasAccess(Actor actor) {
        return actor.owner || grantedActors.contains(actor.id);
    }

    private boolean allowed(Actor actor, Right right) {
        return actor.owner || grants.getOrDefault(actor.id, EnumSet.noneOf(Right.class)).contains(right);
    }

    public void disconnected(UUID actor) {
        presence.remove(actor);
        invitations.remove(actor);
        invitations.values().removeIf(invitation -> invitation.sender.equals(actor));
    }

    record Invitation(UUID token, UUID sender, long issued) {
        boolean expired() {
            return System.nanoTime() - issued >= java.util.concurrent.TimeUnit.MINUTES.toNanos(2);
        }
    }

    WorkspaceWire.Invitation invite(Actor sender, UUID target) throws IOException {
        require(sender, Right.MANAGE);
        if (sender.id.equals(target)) throw new IOException("You cannot invite yourself");
        if (grants.containsKey(target)) throw new IOException("Use permissions to change this player's existing access");
        if (!sender.owner && !grants.getOrDefault(sender.id, EnumSet.noneOf(Right.class)).containsAll(EDITOR)) {
            throw new IOException("You need VIEW, EDIT and CREATE to invite an editor");
        }
        invitations.values().removeIf(Invitation::expired);
        if (invitations.size() >= 128) throw new IOException("Too many pending invitations");
        var invitation = new Invitation(UUID.randomUUID(), sender.id, System.nanoTime());
        if (invitations.putIfAbsent(target, invitation) != null) throw new IOException("This player already has an invitation");
        return new WorkspaceWire.Invitation(invitation.token, workspaceId, sender.name);
    }

    Invitation invitation(UUID recipient, UUID token) throws IOException {
        Invitation pending = invitations.get(recipient);
        if (pending == null || !pending.token.equals(token) || pending.expired()) {
            throw new IOException("This invitation has expired or was cancelled");
        }
        return pending;
    }

    void cancel(UUID recipient, UUID token) {
        invitations.computeIfPresent(recipient, (id, value) -> value.token.equals(token) ? null : value);
    }

    void answer(Actor recipient, UUID token, Actor sender, boolean accepted) throws IOException {
        Invitation pending = invitation(recipient.id, token);
        if (!pending.sender.equals(sender.id) || !invitations.remove(recipient.id, pending)) {
            throw new IOException("This invitation was cancelled");
        }
        if (!accepted) return;
        if (grants.containsKey(recipient.id)) throw new IOException("This player's permissions have changed");
        var grant = new JsonObject();
        grant.addProperty("op", "grant");
        grant.addProperty("target", recipient.id.toString());
        grant.add("rights", JSON.toJsonTree(EDITOR));
        action(sender, grant);
    }

    public JsonElement action(Actor actor, JsonObject request) throws IOException {
        String op = string(request, "op");
        if (op.equals("status")) {
            return JSON.toJsonTree(Map.of("workspace", workspaceId, "player", actor.id,
                    "rights", actor.owner ? EnumSet.allOf(Right.class)
                            : grants.getOrDefault(actor.id, EnumSet.noneOf(Right.class)), "tree", tree));
        }
        if (op.equals("request")) {
            if (requests.size() >= 128 && !requests.containsKey(actor.id)) throw new IOException("Request queue is full");
            requests.put(actor.id, actor.name);
            return JSON.toJsonTree(Map.of("requested", true));
        }
        if (op.equals("requests") || op.equals("access") || op.equals("grant") || op.equals("deny")) {
            require(actor, Right.MANAGE);
            if (op.equals("requests")) return JSON.toJsonTree(requests);
            if (op.equals("access")) return JSON.toJsonTree(grants);
            UUID target = UUID.fromString(string(request, "target"));
            if (op.equals("grant")) {
                EnumSet<Right> rights = EnumSet.noneOf(Right.class);
                for (var item : request.getAsJsonArray("rights")) rights.add(Right.valueOf(item.getAsString()));
                if (!actor.owner && (rights.contains(Right.MANAGE)
                        || grants.getOrDefault(target, EnumSet.noneOf(Right.class)).contains(Right.MANAGE)
                        || !grants.getOrDefault(actor.id, EnumSet.noneOf(Right.class)).containsAll(rights))) {
                    throw new IOException("Only the owner may delegate management or rights you do not have");
                }
                EnumSet<Right> previous = rights.isEmpty() ? grants.remove(target) : grants.put(target, rights);
                try {
                    saveGrants();
                } catch (IOException failure) {
                    if (previous == null) grants.remove(target);
                    else grants.put(target, previous);
                    throw failure;
                }
                refreshGrantedActors();
                invitations.values().removeIf(invitation -> invitation.sender.equals(target));
                if (!rights.contains(Right.VIEW)) presence.remove(target);
            }
            invitations.remove(target);
            requests.remove(target);
            return JSON.toJsonTree(true);
        }
        require(actor, Right.VIEW);
        String path = optional(request, "path", "");
        return switch (op) {
            case "list" -> JSON.toJsonTree(packs.list(path));
            case "stat" -> JSON.toJsonTree(packs.stat(path));
            case "read" -> {
                byte[] bytes = packs.read(path);
                yield JSON.toJsonTree(Map.of("data", encode(bytes), "digest", PackWorkspace.digest(bytes)));
            }
            case "write" -> write(actor, path, request);
            case "mkdir", "create", "delete", "rename", "import" -> changeTree(actor, op, path, request);
            case "export" -> JSON.toJsonTree(encode(packs.exportZip(path)));
            case "references" -> JSON.toJsonTree(packs.functionReferences(string(request, "id")));
            case "search" -> JSON.toJsonTree(packs.search(string(request, "query")));
            case "document", "patch" -> edit(actor, op, path, request);
            case "presence" -> updatePresence(actor, path, request);
            default -> throw new IOException("Unknown workspace operation");
        };
    }

    private JsonElement write(Actor actor, String path, JsonObject request) throws IOException {
        boolean exists = Files.exists(packs.resolve(path));
        require(actor, exists ? Right.EDIT : Right.CREATE);
        String expected = optional(request, "digest", null);
        String digest = packs.write(path, decode(string(request, "data")), !exists, expected);
        documents.remove(path);
        tree++;
        return JSON.toJsonTree(digest);
    }

    private JsonElement changeTree(Actor actor, String op, String path, JsonObject request) throws IOException {
        switch (op) {
            case "create" -> {
                require(actor, Right.CREATE);
                packs.createPack(path);
            }
            case "mkdir" -> {
                require(actor, Right.CREATE);
                packs.mkdir(path);
            }
            case "delete" -> {
                require(actor, Right.DELETE);
                packs.delete(path, request.get("recursive").getAsBoolean());
            }
            case "rename" -> {
                require(actor, Right.CREATE);
                require(actor, Right.DELETE);
                packs.rename(path, string(request, "to"));
            }
            case "import" -> {
                require(actor, Right.CREATE);
                packs.importZip(path, decode(string(request, "data")));
            }
            default -> throw new IOException("Unknown file operation");
        }
        documents.keySet().removeIf(key -> key.equals(path) || key.startsWith(path + "/"));
        tree++;
        return JSON.toJsonTree(tree);
    }

    private JsonElement edit(Actor actor, String op, String path, JsonObject request) throws IOException {
        if (!path.matches(".+\\.(mcfunction|json|mcmeta|txt|lang|fsh|vsh|glsl|properties)")) {
            throw new IOException("Live editing is only available for supported UTF-8 text files");
        }
        Document doc = documents.get(path);
        if (doc == null) {
            byte[] contents = packs.read(path);
            if (contents.length > TEXT_LIMIT) throw new IOException("Live text limit is 256 KiB");
            if (documents.size() >= MAX_DOCUMENTS) {
                Iterator<String> oldest = documents.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
            doc = new Document(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(contents)).toString(), contents);
            documents.put(path, doc);
        }
        String epoch = optional(request, "epoch", "");
        int base = request.has("revision") ? request.get("revision").getAsInt() : -1;
        if (op.equals("document")) {
            boolean changed = doc.revision != base || !doc.epoch.equals(epoch);
            return doc.response(changed, false);
        }
        require(actor, Right.EDIT);
        if (!workspaceId.toString().equals(string(request, "workspace"))) throw new IOException("The workspace has changed");
        if (!doc.epoch.equals(epoch) || base > doc.revision || base < 0) {
            throw new IOException("The live document changed identity. Keep a local copy of any pending edits.");
        }
        int offset = request.get("offset").getAsInt();
        int removed = request.get("removed").getAsInt();
        String inserted = string(request, "inserted");
        if (inserted.length() > TEXT_LIMIT || !StandardCharsets.UTF_8.newEncoder().canEncode(inserted)) {
            throw new IOException("Invalid inserted text");
        }
        int length = doc.text.length();
        if (base != doc.revision) {
            History previous = doc.history.stream().filter(edit -> edit.base == base).findFirst()
                    .orElseThrow(() -> new IOException("Too many changes since this revision. Keep a local copy."));
            length = previous.length;
        }
        List<TextEdits.Run> changes = TextEdits.replace(length, offset, removed, inserted);
        boolean concurrent = base != doc.revision;
        for (History accepted : doc.history) {
            if (accepted.base >= base) changes = TextEdits.transform(changes, accepted.runs);
        }
        String updated = TextEdits.apply(doc.text, changes);
        ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(updated));
        if (encoded.remaining() > TEXT_LIMIT) throw new IOException("Live text limit is 256 KiB");
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        if (!updated.equals(doc.text)) {
            doc.digest = packs.write(path, bytes, false, doc.digest);
            doc.history.addLast(new History(doc.revision, doc.text.length(), changes));
            if (doc.history.size() > HISTORY_LIMIT) doc.history.removeFirst();
            doc.text = updated;
            doc.revision++;
        } else if (!concurrent) {
            concurrent = true;
        }
        return doc.response(concurrent, concurrent);
    }

    private JsonElement updatePresence(Actor actor, String path, JsonObject request) throws IOException {
        if (!path.isEmpty()) packs.resolve(path);
        long now = System.currentTimeMillis();
        presence.values().removeIf(value -> now - value.time > 6000);
        presence.put(actor.id, new Presence(actor.id, actor.name, path,
                integer(request, "revision"), integer(request, "anchor"), integer(request, "active"), now));
        return JSON.toJsonTree(presence.values());
    }

    private void saveGrants() throws IOException {
        PackWorkspace.writeAtomic(state.resolve("access.json"),
                JSON.toJson(new Stored(workspaceId, grants)).getBytes(StandardCharsets.UTF_8));
    }

    private void refreshGrantedActors() {
        Set<UUID> actors = new HashSet<>();
        grants.forEach((id, rights) -> {
            if (rights != null && !rights.isEmpty()) actors.add(id);
        });
        grantedActors = Set.copyOf(actors);
    }

    public static String string(JsonObject object, String key) throws IOException {
        var value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IOException("Missing " + key);
        }
        return value.getAsString();
    }

    public static String optional(JsonObject object, String key, String fallback) throws IOException {
        return !object.has(key) || object.get(key).isJsonNull() ? fallback : string(object, key);
    }

    private static int integer(JsonObject object, String key) {
        return object.has(key) ? object.get(key).getAsInt() : -1;
    }

    public static String encode(byte[] bytes) { return Base64.getEncoder().encodeToString(bytes); }
    public static byte[] decode(String value) { return Base64.getDecoder().decode(value); }

    private record History(int base, int length, List<TextEdits.Run> runs) {}

    private static final class Document {
        private final String epoch = UUID.randomUUID().toString();
        private final ArrayDeque<History> history = new ArrayDeque<>();
        private String text;
        private String digest;
        private int revision;

        private Document(String text, byte[] bytes) {
            this.text = text;
            this.digest = PackWorkspace.digest(bytes);
        }

        private JsonObject response(boolean includeText, boolean concurrent) {
            JsonObject response = new JsonObject();
            response.addProperty("epoch", epoch);
            response.addProperty("revision", revision);
            response.addProperty("digest", digest);
            response.addProperty("concurrent", concurrent);
            if (includeText) response.addProperty("text", text);
            return response;
        }
    }
}
