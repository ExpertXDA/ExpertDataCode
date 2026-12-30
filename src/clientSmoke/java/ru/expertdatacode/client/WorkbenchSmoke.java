package ru.expertdatacode.client;

import static ru.expertdatacode.client.WorkbenchProbe.click;
import static ru.expertdatacode.client.WorkbenchProbe.clickRow;
import static ru.expertdatacode.client.WorkbenchProbe.eval;
import static ru.expertdatacode.client.WorkbenchProbe.mouse;
import static ru.expertdatacode.client.WorkbenchProbe.pointer;
import static ru.expertdatacode.client.WorkbenchProbe.shortcut;
import static ru.expertdatacode.client.WorkbenchProbe.waitForEditor;
import static ru.expertdatacode.client.WorkbenchProbe.waitForExpression;
import static ru.expertdatacode.client.WorkbenchProbe.waitForWorkbench;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.resources.Identifier;
import org.cef.browser.CefDevToolsClient;
import org.lwjgl.glfw.GLFW;
import ru.expertdatacode.ExpertDataCode;
import ru.expertdatacode.PackWorkspace;

public final class WorkbenchSmoke implements FabricClientGameTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String DATA = "datapacks/demo";
    private static final String RESOURCES = "resourcepacks/demo";
    private static final String FUNCTION = "data/demo/function/hello.mcfunction";
    private static final Path DRAFT = ExpertDataCode.localDraft();

    @Override public void runTest(ClientGameTestContext context) {
        try {
            String peerDirectory = System.getProperty("expertdata.smoke.peer");
            if (peerDirectory == null) run(context);
            else CollaborationSmoke.peer(context, Path.of(peerDirectory));
        } catch (Exception error) {
            throw new AssertionError("ExpertDataCode integration failed", error);
        }
    }

    private void run(ClientGameTestContext context) throws Exception {
        if (new WorkbenchWebviews(Path.of(".")).handler("https://file+.vscode-resource.vscode-cdn.net/secret.txt") == null) {
            throw new AssertionError("Private webview URL could reach the network");
        }
        context.getInput().resizeWindow(1400, 850);
        if (Boolean.getBoolean("expertdata.smoke.sharedExplorer")) {
            try (var world = context.worldBuilder().create()) {
                var packs = new PackWorkspace(DRAFT);
                packs.createPack(DATA);
                packs.createPack(RESOURCES);
                Path live = context.computeOnClient(game -> game.getSingleplayerServer()
                        .getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR));
                PackWorkspace.move(packs.snapshot(DATA, live.getParent()), live.resolve("demo"), false);
                context.getInput().pressKey(GLFW.GLFW_KEY_F8);
                context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null, 1800);
                call(context, "create", "datapacks/shared", false);
                CollaborationSmoke.host(context, () -> {
                    var peer = call(context, "players", "", false).getAsJsonArray().get(0).getAsJsonObject();
                    var invite = new JsonObject();
                    invite.addProperty("op", "invite");
                    invite.add("target", peer.get("id"));
                    call(context, invite);
                }, () -> {});
                context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
                context.waitForScreen(null);
            }
            return;
        }
        if (Boolean.getBoolean("expertdata.smoke.worlds")) {
            String id;
            try (var first = context.worldBuilder().create()) {
                context.getInput().pressKey(GLFW.GLFW_KEY_F8);
                context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null, 1200);
                call(context, "worldCreate", "datapacks/demo", false);
                id = call(context, "status", "", false).getAsJsonObject().get("workspace").getAsString();
                context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
                context.waitForScreen(null);
            }
            RecoverySmoke.run(context, id);
            return;
        }
        if (Boolean.getBoolean("expertdata.smoke.repair")) {
            verifyRepair(context);
            return;
        }
        if (Boolean.getBoolean("expertdata.smoke.cold")) verifyFirstInstall(context);
        else if (Boolean.getBoolean("expertdata.smoke.title")) {
            context.waitForScreen(TitleScreen.class);
            context.getInput().pressKey(GLFW.GLFW_KEY_F8);
            context.waitForScreen(WorkbenchScreen.class);
            verifyTitleWorkbench(context);
        }
        try (var world = context.worldBuilder().create()) {
            Path worldRoot = context.computeOnClient(game -> game.getSingleplayerServer()
                    .getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).toAbsolutePath().normalize());
            var packs = new PackWorkspace(DRAFT);
            if (!Files.exists(packs.resolve(DATA))) packs.createPack(DATA);
            if (!Files.exists(packs.resolve(RESOURCES))) packs.createPack(RESOURCES);
            Path liveRoot = worldRoot;
            worldRoot = worldRoot.getParent().resolve("expertdata/world-drafts/datapacks");
            Path draftRoot = worldRoot;
            Path file = worldRoot.resolve("demo").resolve(FUNCTION);
            Files.createDirectories(file.getParent());
            Files.copy(packs.resolve(DATA + "/pack.mcmeta"), worldRoot.resolve("demo/pack.mcmeta"));
            String original = "say Hello from ExpertDataCode\n# " + "Long line for horizontal scrolling · ".repeat(45)
                    + "\n" + "# scroll row\n".repeat(180);
            Files.writeString(file, original);
            BufferedImage icon = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
            var painter = icon.createGraphics();
            painter.setColor(new java.awt.Color(0x3aea78));
            painter.fillRect(0, 0, icon.getWidth(), icon.getHeight());
            painter.dispose();
            ImageIO.write(icon, "png", worldRoot.resolve("demo/pack.png").toFile());

            context.getInput().pressKey(GLFW.GLFW_KEY_F8);
            context.waitForScreen(WorkbenchScreen.class);
            if (!context.computeOnClient(game -> ((WorkbenchScreen) game.screen).folder().equals(draftRoot))) {
                throw new AssertionError("F8 did not select the active world's datapacks directory");
            }
            context.waitFor(game -> game.screen instanceof WorkbenchScreen screen
                    && screen.session() != null && screen.session().browser().getTextureView() != null, 6000);
            var browser = context.computeOnClient(game -> ((WorkbenchScreen) game.screen).session().browser().getCefBrowser());
            var devtools = browser.getDevToolsClient();
            {
                waitForWorkbench(devtools, context);
                if (Boolean.getBoolean("expertdata.smoke.tour") && (Boolean.getBoolean("expertdata.smoke.title") || Boolean.getBoolean("expertdata.smoke.cold"))) {
                    OnboardingSmoke.verifyReopen(context, devtools);
                } else {
                    OnboardingSmoke.dismiss(context, devtools, Boolean.getBoolean("expertdata.smoke.tour"));
                }
                if (!waitForExpression(context, devtools,
                        "!!document.querySelector('.monaco-workbench.vs-dark') "
                        + "&& [...document.querySelectorAll('.menubar-menu-button')].filter(e => e.getBoundingClientRect().width > 0).length >= 5", 70)) {
                    context.takeScreenshot("expertdata-defaults-failure");
                    throw new AssertionError("Dark theme or horizontal Workbench menu did not activate");
                }
                System.out.println("ExpertDataCode verified Code-OSS Workbench inside Minecraft");
                context.takeScreenshot("expertdata-workbench");
                context.getInput().pressKey(GLFW.GLFW_KEY_F1);
                boolean palette = false;
                for (int attempt = 0; attempt < 30; attempt++) {
                    if ("true".equals(eval(devtools, "document.querySelector('.quick-input-widget input:focus')?.value === '>'"))) {
                        palette = true;
                        break;
                    }
                    context.waitTicks(4);
                }
                if (!palette) throw new AssertionError("F1 did not open the Workbench Command Palette");
                context.getInput().typeChars("ExpertDataCode");
                context.waitTicks(8);
                if (!"true".equals(eval(devtools, "document.querySelector('.quick-input-widget input:focus')?.value === '>ExpertDataCode'"))) {
                    throw new AssertionError("Workbench Command Palette did not receive Minecraft text input");
                }
                devtools.executeDevToolsMethod("Input.dispatchKeyEvent", "{\"type\":\"rawKeyDown\",\"key\":\"Escape\",\"code\":\"Escape\",\"windowsVirtualKeyCode\":27}")
                        .get(4, TimeUnit.SECONDS);
                context.waitTicks(5);

                for (String folder : new String[]{"demo", "data", "demo", "function"}) {
                    clickRow(context, devtools, folder, false);
                }
                clickRow(context, devtools, "hello.mcfunction", true);
                waitForEditor(devtools, context);
                verifyContextMenu(context, devtools);
                eval(devtools, "(window.__expertdataKeys = [], window.addEventListener('keydown', e => "
                        + "window.__expertdataKeys.push([e.key,e.code,e.ctrlKey,e.target?.className]), true), true)");
                shortcut(context, GLFW.GLFW_KEY_END);
                context.waitTicks(4);
                context.getInput().typeChars("# edited from Minecraft");
                context.waitTicks(25);
                if (!Files.readString(file).equals(original)) throw new AssertionError("AutoSave wrote the editor buffer");
                shortcut(context, GLFW.GLFW_KEY_S);
                context.waitTicks(20);
                if (!Files.readString(file).contains("# edited from Minecraft")) {
                    context.takeScreenshot("expertdata-save-failure");
                    throw new AssertionError("The in-game editor did not save its text to the draft. "
                            + eval(devtools, "JSON.stringify(window.__expertdataKeys) + ' | ' + document.querySelector('.view-lines')?.innerText"));
                }
                context.takeScreenshot("expertdata-editor");
                verifyInput(context, devtools);
                verifyImage(context, devtools);
                if (Boolean.getBoolean("expertdata.smoke.profile")) {
                    clickRow(context, devtools, "hello.mcfunction", true);
                    verifyProfile(context, devtools);
                }
            }

            String edited = Files.readString(file);
            call(context, "worldCreate", "datapacks/created_by_workbench", false);
            String archive = callWorld(context, "worldExport", "created_by_workbench").getAsString();
            JsonObject imported = new JsonObject();
            imported.addProperty("op", "worldImport");
            imported.addProperty("path", "datapacks/imported_by_workbench");
            imported.addProperty("data", archive);
            call(context, imported);
            if (!Files.isRegularFile(worldRoot.resolve("imported_by_workbench/pack.mcmeta"))) {
                throw new AssertionError("World create/export/import did not produce the pack in the workspace");
            }
            var stale = new JsonObject();
            stale.addProperty("op", "worldApply");
            stale.addProperty("name", "demo");
            stale.addProperty("workspace", java.util.UUID.randomUUID().toString());
            denied(() -> call(context, stale), "world");
            var slow = new java.util.concurrent.atomic.AtomicInteger();
            if (Boolean.getBoolean("expertdata.smoke.slow")) {
                slow.set(1);
                net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.START_DATA_PACK_RELOAD.register((server, resources) -> {
                    int phase = slow.getAndSet(0);
                    if (phase == 0) return;
                    try {
                        if (phase == 1) Files.writeString(file, edited + "\nsay saved during reload\n");
                        Thread.sleep(20_000);
                    } catch (IOException | InterruptedException error) {
                        throw new AssertionError(error);
                    }
                });
            }
            callWorld(context, "worldApply", "demo");
            if (Boolean.getBoolean("expertdata.smoke.slow")) {
                if (slow.get() != 0 || !Files.readString(file).contains("saved during reload")
                        || !Files.readString(liveRoot.resolve("demo").resolve(FUNCTION)).equals(edited)) {
                    throw new AssertionError("Slow Apply did not preserve the checked snapshot and the new draft");
                }
            }
            Files.writeString(file, "this_command_does_not_exist\n");
            denied(() -> callWorld(context, "worldApply", "demo"), "hello.mcfunction");
            if (!Files.readString(liveRoot.resolve("demo").resolve(FUNCTION)).equals(edited)) throw new AssertionError("Preflight failure left the active world pack invalid");
            Files.writeString(file, edited + "\nsay second direct version\n");
            callWorld(context, "worldApply", "demo");
            if (Boolean.getBoolean("expertdata.smoke.slow")) slow.set(2);
            callWorld(context, "worldRollback", "demo");
            if (Boolean.getBoolean("expertdata.smoke.slow")) {
                if (slow.get() != 0) throw new AssertionError("Slow rollback was not exercised");
                System.out.println("ExpertDataCode verified 20-second Apply and rollback with a concurrent draft");
            }
            if (!Files.readString(file).contains("second direct version")) throw new AssertionError("Rollback lost the draft");
            if (!Files.readString(liveRoot.resolve("demo").resolve(FUNCTION)).equals(edited)) throw new AssertionError("World data pack rollback did not restore the validated version");

            Files.writeString(packs.resolve(DATA + "/" + FUNCTION), edited);
            call(context, "apply", DATA, true);
            if (!context.computeOnClient(game -> game.getSingleplayerServer().getFunctions()
                    .get(Identifier.fromNamespaceAndPath("demo", "hello")).isPresent())) {
                throw new AssertionError("Minecraft did not load the edited function");
            }
            Files.writeString(packs.resolve(DATA + "/" + FUNCTION), "this_command_does_not_exist\n");
            denied(() -> call(context, "apply", DATA, true), "hello.mcfunction");
            Files.writeString(packs.resolve(DATA + "/" + FUNCTION), edited + "\nsay second version\n");
            call(context, "apply", DATA, true);
            call(context, "rollback", DATA, true);
            if (!Files.readString(liveRoot.resolve("expertdata-local-demo").resolve(FUNCTION)).equals(edited)) {
                throw new AssertionError("Rollback did not restore the validated version");
            }

            call(context, "preview", RESOURCES, true);
            context.waitFor(game -> game.getOverlay() == null, 200);
            if (!context.computeOnClient(game -> game.getResourcePackRepository()
                    .getSelectedIds().contains("file/expertdata-local-demo"))) {
                throw new AssertionError("The resource pack was not selected after preview");
            }
            if (!context.computeOnClient(game -> net.minecraft.client.resources.language.I18n.exists("demo.hello"))) {
                throw new AssertionError("The resource reload did not expose the pack's language key");
            }
            JsonObject status = call(context, "status", "", false).getAsJsonObject();
            if (!status.get("rights").toString().contains("APPLY")) throw new AssertionError("Integrated owner rights missing");
            verifyCommandService(context);
            call(context, "create", "datapacks/shared", false);
            call(context, "document", "datapacks/shared/data/shared/function/hello.mcfunction", false);
            JsonObject search = new JsonObject();
            search.addProperty("op", "search");
            search.addProperty("query", "say");
            if (call(context, search).getAsJsonArray().isEmpty()) throw new AssertionError("Shared pack search did not return the function");
            if (Boolean.getBoolean("expertdata.smoke.peers")) {
                {
                    waitForWorkbench(devtools, context);
                    String tabs = eval(devtools, "(() => {const e=document.querySelector('.tabs-container');"
                            + "if(!e)return '';const b=e.getBoundingClientRect();return (b.x+b.width*.75)+','+(b.y+b.height/2)})()");
                    if (!tabs.isEmpty()) click(context, tabs, false);
                    context.runOnClient(game -> {
                        KeyEvent event = new KeyEvent(GLFW.GLFW_KEY_F1, 0, 0);
                        game.screen.keyPressed(event);
                        game.screen.keyReleased(event);
                    });
                    if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget input:focus')?.value === '>'", 30)) {
                        context.takeScreenshot("expertdata-shared-palette-failure");
                        throw new AssertionError("Could not open the Command Palette for the shared file: " +
                                eval(devtools, "document.activeElement?.outerHTML.slice(0,200)"));
                    }
                    context.getInput().typeChars("ExpertDataCode: Open Shared File");
                    if (!waitForExpression(context, devtools,
                            "document.querySelector('.quick-input-widget .monaco-list-row.focused')?.innerText.includes('Open Shared File') === true", 30)) {
                        throw new AssertionError("The Open Shared File command is missing");
                    }
                    context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
                    if (!waitForExpression(context, devtools, "document.body.innerText.includes('Enter the file path starting with')", 30)) {
                        throw new AssertionError("The shared file path prompt did not open");
                    }
                    context.getInput().typeChars("datapacks/shared/data/shared/function/hello.mcfunction");
                    context.waitTicks(8);
                    context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
                    waitForEditor(devtools, context);
                    CollaborationSmoke.host(context, () -> grantViaWorkbench(context, devtools), () -> {
                        if (!waitForExpression(context, devtools,
                                "document.querySelector('.view-lines')?.innerText.includes('SmokePeer') === true"
                                + " || [...document.querySelectorAll('.view-lines span')].some(element => "
                                + "getComputedStyle(element, '::after').content.includes('SmokePeer'))", 26)) {
                            throw new AssertionError("The live peer cursor was not drawn by the editor");
                        }
                        context.takeScreenshot("expertdata-collaboration");
                    });
                }
            }
            {
                String position = eval(devtools, "(() => {const e=document.querySelector('[id=\"expertdatacode.minecraft\"],"
                        + ".statusbar-item[aria-label*=ExpertDataCode]');if(!e)return '';"
                        + "const r=e.getBoundingClientRect();return (r.x+r.width/2)+','+(r.y+r.height/2)})()");
                if (position.isEmpty()) throw new AssertionError("ExpertDataCode status bar action was missing");
                click(context, position, false);
                if (!waitForExpression(context, devtools, "document.body.innerText.toLowerCase().includes('minecraft · shared')", 50)) {
                    context.takeScreenshot("expertdata-shared-failure");
                    throw new AssertionError("The virtual shared folder was not mounted: "
                            + eval(devtools, "document.body.innerText.slice(0, 600)"));
                }
                context.takeScreenshot("expertdata-shared");
            }

            context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
            context.waitForScreen(null);
            context.getInput().pressKey(GLFW.GLFW_KEY_F8);
            context.waitForScreen(WorkbenchScreen.class);
            context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null, 300);
            var reopened = context.computeOnClient(game -> ((WorkbenchScreen) game.screen).session().browser().getCefBrowser());
            if (reopened != browser) throw new AssertionError("The browser session was restarted");
            context.getInput().pressKey(GLFW.GLFW_KEY_F8);
            context.waitForScreen(null);
            System.out.println("ExpertDataCode verified pack apply, rejected invalid function, rollback, resource preview and shared network channel");
        }
        context.getInput().pressKey(GLFW.GLFW_KEY_F8);
        context.waitForScreen(WorkbenchScreen.class);
        if (!context.computeOnClient(game -> ((WorkbenchScreen) game.screen).folder()
                .equals(FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize()))) {
            throw new AssertionError("F8 without a world did not select the launcher instance directory");
        }
        context.runOnClient(game -> {
            var close = game.screen.children().getFirst();
            var button = (AbstractWidget) close;
            game.screen.mouseClicked(mouse(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0, 0), false);
        });
        context.waitFor(game -> !(game.screen instanceof WorkbenchScreen), 50);
    }

    private static void verifyRepair(ClientGameTestContext context) throws Exception {
        Path gameDir = FabricLoader.getInstance().getGameDir();
        var plan = RuntimeAssets.plan(gameDir.resolve("expertdata"));
        if (!plan.cache().equals(gameDir.resolve("runtime-cache")) || !plan.downloads().isEmpty()) {
            throw new AssertionError("Repair requires a disposable copy of a verified cache");
        }
        var editor = plan.files().getFirst();
        Path missing = editor.destination().resolve("out/vs/workbench/contrib/webview/browser/pre/fake.html");
        Files.delete(missing);
        if (!plan.downloads().equals(java.util.List.of(editor))) throw new AssertionError("Wrong repair download");
        context.waitForScreen(TitleScreen.class);
        context.getInput().pressKey(GLFW.GLFW_KEY_F8);
        context.waitForScreen(WorkbenchScreen.class);
        setupAction(context, "screen.expertdata.repair");
        context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null, 12000);
        if (!Files.isRegularFile(missing) || !plan.downloads().isEmpty()) throw new AssertionError("Cache repair failed");
        verifyTitleWorkbench(context);
        System.out.println("ExpertDataCode verified repair of a missing Code-OSS file with Chromium reuse");
    }

    private static void verifyFirstInstall(ClientGameTestContext context) throws Exception {
        Path gameDir = FabricLoader.getInstance().getGameDir();
        RuntimeAssets.Plan plan = RuntimeAssets.plan(gameDir.resolve("expertdata"));
        long total = plan.downloads().stream().mapToLong(RuntimeAssets.Asset::bytes).sum();
        if (plan.downloads().size() != 2) throw new AssertionError("Use a fresh run-smoke-cold directory for this scenario");
        context.waitForScreen(TitleScreen.class);
        context.getInput().pressKey(GLFW.GLFW_KEY_F8);
        context.waitForScreen(WorkbenchScreen.class);
        if (!context.computeOnClient(game -> ((WorkbenchScreen) game.screen).awaitingConsent())) {
            throw new AssertionError("Missing first-download consent");
        }
        context.takeScreenshot("expertdata-download-consent");
        setupAction(context, "screen.expertdata.later");
        context.waitForScreen(TitleScreen.class);
        if (Files.exists(plan.cache())) throw new AssertionError("The runtime cache was written after declining downloads");
        context.getInput().pressKey(GLFW.GLFW_KEY_F8);
        context.waitForScreen(WorkbenchScreen.class);
        setupAction(context, "screen.expertdata.download");
        context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.setupProgress().current() >= 8 * 1024 * 1024
                && screen.setupProgress().downloaded() < total && screen.setupProgress().total() == total, 1200);
        context.takeScreenshot("expertdata-download-progress");
        context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null, 12000);
        if (!RuntimeAssets.plan(gameDir.resolve("second-test-profile/expertdata")).downloads().isEmpty()) {
            throw new AssertionError("The second profile cannot reuse the shared runtime");
        }
        Path check = Files.createTempDirectory("expertdata-integrity-");
        try {
            Path sample = Files.writeString(check.resolve("nested-file"), "contents");
            String initial = RuntimeAssets.inventory(check, "test");
            Files.delete(sample);
            if (initial.equals(RuntimeAssets.inventory(check, "test"))) throw new AssertionError("Missing runtime file went unnoticed");
            Files.writeString(sample, "modified");
            if (initial.equals(RuntimeAssets.inventory(check, "test"))) throw new AssertionError("Modified runtime file went unnoticed");
        } finally {
            PackWorkspace.deleteTree(check);
        }
        System.out.println("ExpertDataCode verified first-download approval, aggregate progress and cached runtime reuse across profiles");
        verifyTitleWorkbench(context);
    }

    private static void verifyTitleWorkbench(ClientGameTestContext context) throws Exception {
        context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null
                && screen.session().browser().getTextureView() != null, 1200);
        Path launcher = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!context.computeOnClient(game -> ((WorkbenchScreen) game.screen).folder().equals(launcher))) {
            throw new AssertionError("Title screen did not select the active launcher profile");
        }
        var devtools = context.computeOnClient(game -> ((WorkbenchScreen) game.screen).session().browser().getCefBrowser().getDevToolsClient());
        waitForWorkbench(devtools, context);
        OnboardingSmoke.dismiss(context, devtools, Boolean.getBoolean("expertdata.smoke.tour"));
        if (!waitForExpression(context, devtools, "!!document.querySelector('.monaco-workbench.vs-dark') "
                + "&& [...document.querySelectorAll('.menubar-menu-button')].filter(e => e.getBoundingClientRect().width > 0).length >= 5", 50)) {
            throw new AssertionError("The launcher's workspace did not load the Workbench defaults");
        }
        context.takeScreenshot("expertdata-launcher-workspace");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(TitleScreen.class);
        System.out.println("ExpertDataCode verified the launcher workspace and defaults from the title screen");
    }

    private static void setupAction(ClientGameTestContext context, String key) {
        context.runOnClient(game -> {
            for (var child : game.screen.children()) {
                if (child instanceof AbstractWidget button && button.getMessage().getContents()
                        instanceof net.minecraft.network.chat.contents.TranslatableContents text && text.getKey().equals(key)) {
                    game.screen.mouseClicked(mouse(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0, 0), false);
                    return;
                }
            }
            throw new AssertionError("Missing installation action " + key);
        });
    }

    static JsonElement callWorld(ClientGameTestContext context, String op, String name) throws Exception {
        var args = new JsonObject();
        args.addProperty("op", op);
        args.addProperty("name", name);
        return call(context, args);
    }

    private static void verifyCommandService(ClientGameTestContext context) throws Exception {
        if (!call(context, "commands", "", false).getAsJsonArray().toString().contains("gamemode")) {
            throw new AssertionError("The command service did not list registered commands");
        }
        String identity = call(context, "status", "", false).getAsJsonObject().get("workspace").getAsString();
        var local = new JsonObject();
        local.addProperty("local", true);
        local.addProperty("op", "validateFunction");
        local.addProperty("text", "# local-only");
        denied(() -> call(context, local), "shared workspace");
        local.addProperty("op", "suggest");
        local.addProperty("line", "say local-only");
        denied(() -> call(context, local), "shared workspace");
        var suggest = new JsonObject();
        suggest.addProperty("workspace", identity);
        suggest.addProperty("path", "datapacks/shared/data/shared/function/hello.mcfunction");
        suggest.addProperty("op", "suggest");
        suggest.addProperty("line", "gamem");
        if (!call(context, suggest).getAsJsonArray().toString().contains("gamemode")) {
            throw new AssertionError("Brigadier completion did not suggest gamemode");
        }
        var validate = new JsonObject();
        validate.addProperty("workspace", identity);
        validate.addProperty("path", "datapacks/shared/data/shared/function/hello.mcfunction");
        validate.addProperty("op", "validateFunction");
        validate.addProperty("text", "this_command_does_not_exist");
        if (!call(context, validate).getAsJsonObject().has("error")) {
            throw new AssertionError("The command service accepted an invalid function");
        }
        var command = new JsonObject();
        command.addProperty("op", "command");
        command.addProperty("command", "say workspace smoke test");
        if (!call(context, command).isJsonArray()) throw new AssertionError("The command did not return its output envelope");
    }

    private static void verifyContextMenu(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        eval(devtools, "(window.__edcMouse=[], ['mousedown','mouseup','contextmenu'].forEach(k => "
                + "window.addEventListener(k,e=>window.__edcMouse.push([k,e.button,e.clientX,e.clientY,e.target?.className]),true)), true)");
        String row = eval(devtools, "(() => {const e=[...document.querySelectorAll('.explorer-folders-view .monaco-list-row')]"
                + ".find(r=>r.innerText.trim()==='hello.mcfunction'); if(!e)return '';const b=e.getBoundingClientRect();return (b.x+90)+','+(b.y+b.height/2)})()");
        pointer(context, row, 0, 0, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        if (!waitForExpression(context, devtools, "[...document.querySelectorAll('.context-view .action-label')]"
                + ".some(e=>e.innerText.includes('Rename'))", 32)) {
            context.takeScreenshot("expertdata-context-menu-failure");
            throw new AssertionError("Right-click did not open the native Explorer context menu: "
                    + eval(devtools, "JSON.stringify(window.__edcMouse) + ' | ' + document.hasFocus() + ' | ' + "
                        + "JSON.stringify([...document.querySelectorAll('.context-view')].map(e=>e.innerText))"));
        }
        context.takeScreenshot("expertdata-context-menu");
        devtools.executeDevToolsMethod("Input.dispatchKeyEvent", "{\"type\":\"rawKeyDown\",\"key\":\"Escape\",\"code\":\"Escape\",\"windowsVirtualKeyCode\":27}")
                .get(4, TimeUnit.SECONDS);
        String text = eval(devtools, "(() => {const b=document.querySelector('.view-lines .view-line').getBoundingClientRect();return (b.x+15)+','+(b.y+b.height/2)})()");
        click(context, text, false);
    }

    private static void verifyInput(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        String text = eval(devtools, "(() => {const b=document.querySelector('.view-lines .view-line').getBoundingClientRect();return (b.x+27)+','+(b.y+b.height/2)})()");
        pointer(context, text, 135, 0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        if (!waitForExpression(context, devtools, "[...document.querySelectorAll('.view-overlays .selected-text')]"
                + ".some(e=>e.getBoundingClientRect().width>40)", 32)) {
            context.takeScreenshot("expertdata-selection-failure");
            throw new AssertionError("Dragging over text did not make a selection");
        }
        for (String axis : new String[]{"vertical", "horizontal"}) {
            String track = "'.monaco-editor.focused .editor-scrollable .scrollbar." + axis + " .slider'";
            String handle = eval(devtools, "(() => {const b=document.querySelector(" + track + ")?.getBoundingClientRect();"
                    + "return b ? (b.x+b.width/2)+','+(b.y+b.height/2) : ''})()");
            String property = axis.equals("vertical") ? "top" : "left";
            String start = eval(devtools, "document.querySelector(" + track + ")?.style." + property);
            pointer(context, handle, axis.equals("horizontal") ? 30 : 0, axis.equals("vertical") ? 36 : 0, GLFW.GLFW_MOUSE_BUTTON_LEFT);
            if (!waitForExpression(context, devtools, "document.querySelector(" + track + ")?.style." + property + " !== '" + start + "'", 24)) {
                context.takeScreenshot("expertdata-scrollbar-failure");
                throw new AssertionError("Dragging the " + axis + " scrollbar did not scroll the editor");
            }
        }
        String scale = eval(devtools, "window.devicePixelRatio");
        shortcut(context, GLFW.GLFW_KEY_EQUAL);
        if (!waitForExpression(context, devtools, "window.devicePixelRatio > " + scale, 32)) throw new AssertionError("Ctrl+Plus did not zoom the browser");
        String zoomed = eval(devtools, "window.devicePixelRatio");
        int gui = context.computeOnClient(game -> game.options.guiScale().get());
        context.runOnClient(game -> { game.options.guiScale().set(gui == 1 ? 2 : 1); game.resizeDisplay(); });
        context.waitTicks(8);
        if (!zoomed.equals(eval(devtools, "window.devicePixelRatio"))) throw new AssertionError("Minecraft GUI scale changed the Workbench zoom");
        context.runOnClient(game -> { game.options.guiScale().set(gui); game.resizeDisplay(); });
        shortcut(context, GLFW.GLFW_KEY_MINUS);
        if (!waitForExpression(context, devtools, "window.devicePixelRatio === " + scale, 32)) throw new AssertionError("Ctrl+Minus did not zoom back");
        long shots = screenshotCount();
        boolean debug = context.computeOnClient(game -> game.getDebugOverlay().showDebugScreen());
        context.getInput().pressKey(GLFW.GLFW_KEY_F2);
        context.getInput().pressKey(GLFW.GLFW_KEY_F3);
        context.waitTicks(15);
        if (shots != screenshotCount() || debug != context.computeOnClient(game -> game.getDebugOverlay().showDebugScreen())) {
            throw new AssertionError("F2 or F3 leaked to Minecraft while the Workbench was open");
        }
        if (!"true".equals(eval(devtools, "['F2','F3'].every(k => window.__expertdataKeys.some(row => row[0]===k))"))) {
            throw new AssertionError("Workbench did not receive F2 and F3");
        }
        System.out.println("ExpertDataCode verified text selection, both scrollbar drags, zoom independence and F2/F3 isolation");
    }

    private static long screenshotCount() throws IOException {
        try (var files = Files.list(FabricLoader.getInstance().getGameDir().resolve("screenshots"))) { return files.count(); }
    }

    private static void verifyImage(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        clickRow(context, devtools, "pack.png", true);
        for (int attempt = 0; attempt < 8; attempt++) {
            context.waitTicks(15);
            Path screenshot = context.takeScreenshot("expertdata-image-" + attempt);
            BufferedImage image = ImageIO.read(screenshot.toFile());
            int green = 0;
            for (int y = 110; y < image.getHeight() - 20; y += 3) {
                for (int x = image.getWidth() / 4; x < image.getWidth() - 20; x += 3) {
                    if ((image.getRGB(x, y) & 0xffffff) == 0x3aea78) green++;
                }
            }
            if (green > 40) {
                context.takeScreenshot("expertdata-image");
                System.out.println("ExpertDataCode verified PNG pixels in the built-in Workbench preview");
                return;
            }
        }
        throw new AssertionError("Image preview did not paint the test PNG: " + eval(devtools, "document.body?.innerText.slice(-650)"));
    }

    private static void grantViaWorkbench(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        if (!"true".equals(eval(devtools, "/Invite a player|Пригласить игрока/.test(document.body.innerText)"))) {
            String header = eval(devtools, "(() => {const e=[...document.querySelectorAll('.pane-header')]"
                    + ".find(e=>e.innerText.toLowerCase().includes('minecraft collaboration'));if(!e)return '';"
                    + "const b=e.getBoundingClientRect();return (b.x+18)+','+(b.y+b.height/2)})()");
            if (header.isEmpty()) throw new AssertionError("Minecraft Collaboration is missing from Explorer");
            click(context, header, false);
        }
        if (!waitForExpression(context, devtools, "/Invite a player|Пригласить игрока/.test(document.body.innerText)", 30)) {
            throw new AssertionError("Invite a player is missing from Minecraft Collaboration");
        }
        String item = eval(devtools, "(() => {const e=[...document.querySelectorAll('.monaco-list-row')]"
                + ".find(e=>/^(Invite a player|Пригласить игрока)$/.test(e.innerText.trim()));if(!e)return '';"
                + "const b=e.getBoundingClientRect();return (b.x+80)+','+(b.y+b.height/2)})()");
        click(context, item, false);
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget')?.innerText.includes('SmokePeer') === true", 35)) {
            throw new AssertionError("Add developer did not list the online player");
        }
        context.takeScreenshot("expertdata-add-developer");
        context.getInput().typeChars("SmokePeer");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "/Invitation sent to SmokePeer|Приглашение отправлено игроку SmokePeer/.test(document.body.innerText)", 40)) {
            throw new AssertionError("The Workbench did not confirm delivery");
        }
    }

    private static void verifyProfile(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        Path profile = Files.createTempDirectory(FabricLoader.getInstance().getGameDir(), "sample-profile-");
        Files.writeString(profile.resolve("settings.json"), """
                {
                  "editor.fontSize": 17,
                  "editor.minimap.enabled": false,
                  "terminal.integrated.env.windows": {"TEST_IGNORE": "fixture"},
                }
                """);
        Files.writeString(profile.resolve("keybindings.json"), """
                [
                    {"key": "ctrl+alt+u", "command": "editor.action.commentLine"}
                ]
                """);
        String fixture = "local-" + profile.getFileName().toString().substring("sample-profile-".length());
        String verify = "ExpertDataCode Fixture " + fixture;
        Path installed = Files.createDirectory(profile.resolve("fixture." + fixture + "-1.0.0"));
        Files.writeString(profile.resolve("extensions.json"), """
                [{"identifier":{"id":"fixture.%s"},"relativeLocation":"fixture.%s-1.0.0"}]
                """.formatted(fixture, fixture));
        Files.writeString(installed.resolve("package.json"), """
                {"name":"%s","publisher":"fixture","displayName":"ExpertDataCode local extension test","version":"1.0.0",
                "engines":{"vscode":"^1.100.0"},"main":"index.js","extensionKind":["workspace"],
                "capabilities":{"untrustedWorkspaces":{"supported":true}},
                "contributes":{"commands":[{"command":"fixture.%s.verify","title":"%s"}]}}
                """.formatted(fixture, fixture, verify));
        Files.writeString(installed.resolve("index.js"), """
                const vscode = require('vscode');
                module.exports.activate = context => context.subscriptions.push(vscode.commands.registerCommand('fixture.%s.verify',
                    () => vscode.window.showInformationMessage('Local extension executed in the Minecraft Extension Host')));
                """.formatted(fixture));
        Files.createDirectory(profile.resolve("snippets"));
        Files.writeString(profile.resolve("snippets/mcfunction.json"),
                "{\"Demo\":{\"prefix\":\"demo\",\"body\":[\"say hello\"]}}");
        context.getInput().pressKey(GLFW.GLFW_KEY_F1);
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget input:focus')?.value === '>'", 30)) {
            context.takeScreenshot("expertdata-profile-palette-failure");
            throw new AssertionError("Profile import could not open the Command Palette: " + eval(devtools,
                    "JSON.stringify([document.activeElement?.outerHTML.slice(0,200),"
                    + " document.querySelector('.quick-input-widget input')?.value, window.__expertdataKeys?.slice(-5)])"));
        }
        context.getInput().typeChars("ExpertDataCode: Import VS Code Profile");
        if (!waitForExpression(context, devtools, "!!document.querySelector('.quick-input-widget .monaco-list-row.focused')"
                + " && document.querySelector('.quick-input-widget .monaco-list-row.focused').innerText.includes('Import VS Code Profile')", 30)) {
            throw new AssertionError("The profile import command was not selectable");
        }
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Paste the path of a local VS Code User')", 40)) {
            throw new AssertionError("Profile directory input did not open");
        }
        shortcut(context, GLFW.GLFW_KEY_A);
        context.getInput().typeChars(profile.toString());
        context.waitTicks(8);
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Copy into this Code-OSS profile')", 40)) {
            throw new AssertionError("Profile import category picker did not open");
        }
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('From this computer')", 60)) {
            context.takeScreenshot("expertdata-local-extension-failure");
            throw new AssertionError("Locally installed extension was not offered as an offline import");
        }
        String check = eval(devtools, "(() => {const e=document.querySelector('.quick-input-widget .monaco-list-row [role=checkbox]');"
                + "if(!e)return '';const b=e.getBoundingClientRect();return (b.x+b.width/2)+','+(b.y+b.height/2)})()");
        if (check.isEmpty()) throw new AssertionError("Missing local extension checkbox");
        click(context, check, false);
        if (!waitForExpression(context, devtools,
                "document.querySelector('.quick-input-widget .monaco-list-row [role=checkbox]')?.getAttribute('aria-checked') === 'true'", 15)) {
            throw new AssertionError("The local extension was not selected");
        }
        String confirm = eval(devtools, "(() => {const e=[...document.querySelectorAll('.quick-input-widget .monaco-button')]"
                + ".find(e=>e.innerText.trim()==='OK');if(!e)return '';const b=e.getBoundingClientRect();return (b.x+b.width/2)+','+(b.y+b.height/2)})()");
        if (confirm.isEmpty()) throw new AssertionError("Missing local extension confirmation button");
        click(context, confirm, false);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Profile imported · 2 settings')", 60)) {
            context.takeScreenshot("expertdata-profile-failure");
            throw new AssertionError("Profile import did not complete: " + eval(devtools, "document.body.innerText.slice(-800)"));
        }
        context.takeScreenshot("expertdata-profile");
        context.getInput().pressKey(GLFW.GLFW_KEY_F1);
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget input:focus')?.value === '>'", 30)) {
            throw new AssertionError("Could not look up the imported extension's command");
        }
        context.getInput().typeChars(verify);
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget .monaco-list-row.focused')?.innerText.includes('" + verify + "') === true", 45)) {
            throw new AssertionError("The locally installed extension did not contribute its command");
        }
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Local extension executed in the Minecraft Extension Host')", 40)) {
            throw new AssertionError("The locally installed extension could not run in the actual Extension Host");
        }
        context.takeScreenshot("expertdata-local-extension");
        System.out.println("ExpertDataCode verified selective profile import and execution of an offline local VS Code extension");
    }

    static JsonElement call(ClientGameTestContext context, String operation, String path, boolean local) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("op", operation);
        request.addProperty("local", local);
        request.addProperty("path", path);
        return call(context, request);
    }

    static JsonElement call(ClientGameTestContext context, JsonObject request) throws Exception {
        if (request.get("op").getAsString().startsWith("world") && !request.has("workspace")) {
            request.addProperty("workspace", call(context, "status", "", false).getAsJsonObject().get("workspace").getAsString());
        }
        var result = CompletableFuture.supplyAsync(() -> {
            try {
                return call(request);
            } catch (Exception error) {
                throw new CompletionException(error);
            }
        });
        context.waitFor(game -> result.isDone(), 2000);
        try {
            return result.get();
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        }
    }

    private static JsonElement call(JsonObject request) throws Exception {
        var clientHome = FabricLoader.getInstance().getGameDir().resolve("expertdata");
        var endpoint = JsonParser.parseString(Files.readString(clientHome.resolve("endpoint.json"))).getAsJsonObject();
        HttpRequest operation = HttpRequest.newBuilder(URI.create(endpoint.get("url").getAsString()))
                .header("Authorization", "Bearer " + endpoint.get("token").getAsString())
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(110))
                .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build();
        HttpResponse<String> reply = HTTP.send(operation, HttpResponse.BodyHandlers.ofString());
        for (int delay = 50; reply.statusCode() == 429 && delay <= 400; delay *= 2) {
            Thread.sleep(delay);
            reply = HTTP.send(operation, HttpResponse.BodyHandlers.ofString());
        }
        if (reply.statusCode() != 200) throw new IOException("Bridge returned HTTP " + reply.statusCode());
        var message = JsonParser.parseString(reply.body()).getAsJsonObject();
        if (message.has("error")) throw new IOException(message.get("error").getAsString());
        return message.get("result");
    }

    private static void denied(Checked runnable, String expected) throws Exception {
        try {
            runnable.run();
        } catch (IOException error) {
            if (error.getMessage().contains(expected)) return;
            throw error;
        }
        throw new AssertionError("Invalid pack was applied");
    }

    @FunctionalInterface interface Checked { Object run() throws Exception; }
}
