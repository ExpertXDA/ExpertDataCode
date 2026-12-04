package ru.expertdatacode.client;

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
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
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
        context.getInput().resizeWindow(1400, 850);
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
            if (!context.computeOnClient(game -> ((WorkbenchScreen) game.screen).folder().equals(worldRoot))) {
                throw new AssertionError("F8 did not select the active world's datapacks directory");
            }
            context.waitFor(game -> game.screen instanceof WorkbenchScreen screen
                    && screen.session() != null && screen.session().browser().getTextureView() != null, 6000);
            var browser = context.computeOnClient(game -> ((WorkbenchScreen) game.screen).session().browser().getCefBrowser());
            var devtools = browser.getDevToolsClient();
            {
                waitForWorkbench(devtools, context);
                if (Boolean.getBoolean("expertdata.smoke.tour") && Boolean.getBoolean("expertdata.smoke.title")) {
                    verifyTourReopen(context, devtools);
                } else {
                    dismissTour(context, devtools, Boolean.getBoolean("expertdata.smoke.tour"));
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
            callWorld(context, "worldApply", "demo");
            Files.writeString(file, "this_command_does_not_exist\n");
            denied(() -> callWorld(context, "worldApply", "demo"), "hello.mcfunction");
            if (!Files.readString(file).equals(edited)) throw new AssertionError("Preflight failure left the active world pack invalid");
            Files.writeString(file, edited + "\nsay second direct version\n");
            callWorld(context, "worldApply", "demo");
            callWorld(context, "worldRollback", "demo");
            if (!Files.readString(file).equals(edited)) throw new AssertionError("World data pack rollback did not restore the validated version");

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
            if (!Files.readString(worldRoot.resolve("expertdata-local-demo").resolve(FUNCTION)).equals(edited)) {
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
        dismissTour(context, devtools, Boolean.getBoolean("expertdata.smoke.tour"));
        if (!waitForExpression(context, devtools, "!!document.querySelector('.monaco-workbench.vs-dark') "
                + "&& [...document.querySelectorAll('.menubar-menu-button')].filter(e => e.getBoundingClientRect().width > 0).length >= 5", 50)) {
            throw new AssertionError("The launcher's workspace did not load the Workbench defaults");
        }
        context.takeScreenshot("expertdata-launcher-workspace");
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(TitleScreen.class);
        System.out.println("ExpertDataCode verified the launcher workspace and defaults from the title screen");
    }

    private static final String TOUR_TAB = "[...document.querySelectorAll('.tab')].some(e => /ExpertDataCode · (Getting started|Первое знакомство)/.test(e.innerText))";
    private static void dismissTour(ClientGameTestContext context, CefDevToolsClient devtools, boolean required) throws Exception {
        if (!waitForExpression(context, devtools, TOUR_TAB, required ? 60 : 14)) {
            if (required) throw new AssertionError("The first Workbench launch after the update did not offer onboarding");
            return;
        }
        waitForTour(context, devtools);
        if (required) {
            context.takeScreenshot("expertdata-tour-start");
            click(context, tourButton(context, devtools, "[data-step='3']"), false);
            if (tourButton(context, devtools, "[data-page='3']:not([hidden]) [data-action='add']").isEmpty()) {
                throw new AssertionError("The tutorial did not show how to invite a developer");
            }
            context.takeScreenshot("expertdata-tour-invite");
            context.getInput().resizeWindow(1000, 760);
            boolean narrow = false;
            for (int attempt = 0; attempt < 16; attempt++) {
                if ("true".equals(evalTour(context, devtools, "innerWidth <= 660 && document.documentElement.scrollWidth <= innerWidth"))) {
                    narrow = true;
                    break;
                }
                context.waitTicks(4);
            }
            if (!narrow) throw new AssertionError("The narrow walkthrough had horizontal overflow or did not resize");
            context.takeScreenshot("expertdata-tour-narrow");
            context.getInput().resizeWindow(1400, 850);
            for (int attempt = 0; attempt < 16; attempt++) {
                if ("true".equals(evalTour(context, devtools, "innerWidth > 660"))) break;
                context.waitTicks(4);
            }
            evalTour(context, devtools, "(document.querySelector('#skip').scrollIntoView({block:'nearest'}), true)");
            context.waitTicks(5);
        }
        click(context, tourButton(context, devtools, "#skip"), false);
        if (!waitForExpression(context, devtools, "!(" + TOUR_TAB + ")", 30)) {
            throw new AssertionError("Skip tutorial did not close the walkthrough");
        }
    }

    private static void verifyTourReopen(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        if (waitForExpression(context, devtools, TOUR_TAB, 14)) throw new AssertionError("The walkthrough repeated on a different workspace");
        context.getInput().pressKey(GLFW.GLFW_KEY_F1);
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget input:focus')?.value === '>'", 30)) {
            throw new AssertionError("Could not look up the walkthrough command");
        }
        context.getInput().typeChars("ExpertDataCode: Getting Started");
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget .monaco-list-row.focused')?.innerText.includes('Getting Started') === true", 30)) {
            throw new AssertionError("The walkthrough command is missing");
        }
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, TOUR_TAB, 45)) throw new AssertionError("The walkthrough did not reopen manually");
        waitForTour(context, devtools);
        click(context, tourButton(context, devtools, "[data-step='4']"), false);
        click(context, tourButton(context, devtools, "[data-page='4']:not([hidden]) [data-action='extensions']"), false);
        if (!waitForExpression(context, devtools, "[...document.querySelectorAll('.activitybar .action-item.checked')].some(e=>e.innerHTML.includes('extensions'))", 30)) {
            throw new AssertionError("The walkthrough did not open the actual Extensions view");
        }
        click(context, tourButton(context, devtools, "[data-step='0']"), false);
        click(context, tourButton(context, devtools, "[data-page='0']:not([hidden]) [data-action='explorer']"), false);
        click(context, tourButton(context, devtools, "[data-step='4']"), false);
        click(context, tourButton(context, devtools, "#next"), false);
        if (!waitForExpression(context, devtools, "!(" + TOUR_TAB + ")", 30)) throw new AssertionError("Finish did not close the walkthrough");
        System.out.println("ExpertDataCode verified first-run onboarding, manual replay and real Workbench actions");
    }

    private static String tourButton(ClientGameTestContext context, CefDevToolsClient devtools, String selector) throws Exception {
        String offset = eval(devtools, "(() => {const a=document.querySelector('iframe.webview.ready,iframe.webview')?.getBoundingClientRect();"
                + "return a ? a.x+','+a.y : ''})()");
        String position = evalTour(context, devtools, "(() => {const e=document.querySelector(\"" + selector + "\");"
                + "if(!e)return '';const b=e.getBoundingClientRect();return (b.x+b.width/2)+','+(b.y+b.height/2)})()");
        if (offset.isEmpty() || position.isEmpty()) return "";
        String[] outer = offset.split(",");
        String[] inner = position.split(",");
        return (Double.parseDouble(outer[0]) + Double.parseDouble(inner[0])) + ","
                + (Double.parseDouble(outer[1]) + Double.parseDouble(inner[1]));
    }

    private static void waitForTour(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        for (int attempt = 0; attempt < 36; attempt++) {
            if (!evalTour(context, devtools, "document.querySelector('#progress')?.textContent").isEmpty()) return;
            context.waitTicks(4);
        }
        context.takeScreenshot("expertdata-tour-failure");
        throw new AssertionError("Could not inspect the onboarding webview from the native test");
    }

    private static String evalTour(ClientGameTestContext context, CefDevToolsClient devtools, String expression) throws Exception {
        var browser = context.computeOnClient(game -> ((WorkbenchScreen) game.screen).session().browser().getCefBrowser());
        var frames = browser.getFrameIdentifiers();
        for (String id : frames) {
            var frame = browser.getFrameByIdentifier(id);
            if (frame == null) continue;
            String url = frame.getURL();
            if (!url.contains("/webview/browser/pre/")) continue;
            String token = "expertdata-tour-smoke-" + java.util.UUID.randomUUID();
            eval(devtools, "(window.addEventListener('message', function receive(e) {if(e.data?.id === '" + token
                    + "') {window.__expertdataTour = e.data; window.removeEventListener('message', receive)} }), true)");
            String document = url.contains("/fake.html") ? "document" : "document.querySelector('#active-frame')?.contentDocument";
            frame.executeJavaScript("top.postMessage({id:'" + token + "', value:((document) => document ? ("
                    + expression + ") : '')(" + document + ") ?? ''}, '*')", "", 0);
            for (int attempt = 0; attempt < 10; attempt++) {
                String response = eval(devtools, "window.__expertdataTour?.id === '" + token + "'"
                        + " ? JSON.stringify(window.__expertdataTour.value) : ''");
                if (!response.isEmpty()) return JsonParser.parseString(response).getAsString();
                context.waitTicks(1);
            }
        }
        return "";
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

    private static JsonElement callWorld(ClientGameTestContext context, String op, String name) throws Exception {
        var args = new JsonObject();
        args.addProperty("op", op);
        args.addProperty("name", name);
        return call(context, args);
    }

    private static void waitForWorkbench(CefDevToolsClient devtools, ClientGameTestContext context) throws Exception {
        for (int attempt = 0; attempt < 120; attempt++) {
            if ("true".equals(eval(devtools, "!!document.querySelector('.monaco-workbench')"
                    + " && !!document.querySelector('.statusbar-item[aria-label*=ExpertDataCode], [id=\"expertdatacode.minecraft\"]')"))) return;
            context.waitTicks(5);
        }
        context.takeScreenshot("expertdata-workbench-failure");
        throw new AssertionError("No Code-OSS Workbench: " + eval(devtools, "document.body?.innerText.slice(0, 600)"));
    }

    private static void shortcut(ClientGameTestContext context, int key) {
        context.runOnClient(game -> {
            KeyEvent event = new KeyEvent(key, 0, GLFW.GLFW_MOD_CONTROL);
            game.screen.keyPressed(event);
            game.screen.keyReleased(event);
        });
    }

    private static void clickRow(ClientGameTestContext context, CefDevToolsClient devtools,
                                 String label, boolean doubled) throws Exception {
        String expression = "(() => {const rows=[...document.querySelectorAll('.explorer-folders-view .monaco-list-row')];"
                + "const row=rows.reverse().find(r=>r.innerText.trim().split(/[\\\\/]/).includes('" + label + "'));"
                + "if(row?.getAttribute('aria-expanded')==='true' && !" + doubled + ")return 'expanded';"
                + "if(!row)return '';const b=row.querySelector(" + (doubled ? "'.monaco-icon-label'" : "'.monaco-tl-twistie'")
                + ")?.getBoundingClientRect()||row.getBoundingClientRect();return (b.x+Math.min(10,b.width/2))+','+(b.y+b.height/2)})()";
        for (int attempt = 0; attempt < 40; attempt++) {
            String position = eval(devtools, expression);
            if (position.equals("expanded")) return;
            if (!position.isEmpty()) {
                click(context, position, doubled);
                return;
            }
            context.waitTicks(4);
        }
        context.takeScreenshot("expertdata-explorer-failure");
        throw new AssertionError("Missing Explorer row " + label + ". " + eval(devtools, "document.body?.innerText.slice(0, 500)"));
    }

    private static void click(ClientGameTestContext context, String position, boolean doubled) {
        String[] xy = position.split(",");
        context.runOnClient(game -> {
            WorkbenchScreen screen = (WorkbenchScreen) game.screen;
            double x = screen.screenX(Double.parseDouble(xy[0]));
            double y = screen.screenY(Double.parseDouble(xy[1]));
            var event = new MouseButtonEvent(x, y, new MouseButtonInfo(GLFW.GLFW_MOUSE_BUTTON_LEFT, 0));
            game.screen.mouseMoved(x, y);
            game.screen.mouseClicked(event, false);
            game.screen.mouseReleased(event);
            if (doubled) {
                game.screen.mouseClicked(event, true);
                game.screen.mouseReleased(event);
            }
        });
        context.waitTicks(5);
    }

    private static void waitForEditor(CefDevToolsClient devtools, ClientGameTestContext context) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            if ("true".equals(eval(devtools, "!!document.querySelector('.monaco-editor') && document.body.innerText.includes('hello.mcfunction')"))) return;
            context.waitTicks(4);
        }
        context.takeScreenshot("expertdata-editor-failure");
        throw new AssertionError("No editor tab appeared: " + eval(devtools, "document.body?.innerText.slice(0, 600)"));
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

    private static MouseButtonEvent mouse(double x, double y, int button) {
        return new MouseButtonEvent(x, y, new MouseButtonInfo(button, 0));
    }

    private static void pointer(ClientGameTestContext context, String position, int dx, int dy, int button) {
        if (position.isEmpty()) throw new AssertionError("Workbench pointer target is missing");
        String[] parts = position.split(",");
        double x = Double.parseDouble(parts[0]);
        double y = Double.parseDouble(parts[1]);
        context.runOnClient(game -> {
            WorkbenchScreen screen = (WorkbenchScreen) game.screen;
            var event = mouse(screen.screenX(x), screen.screenY(y), button);
            screen.mouseMoved(event.x(), event.y());
            screen.mouseClicked(event, false);
        });
        for (int step = 1; step <= 3 && (dx != 0 || dy != 0); step++) {
            final double factor = step / 3.0;
            context.runOnClient(game -> {
                WorkbenchScreen screen = (WorkbenchScreen) game.screen;
                screen.mouseDragged(mouse(screen.screenX(x + dx * factor), screen.screenY(y + dy * factor), button), dx / 3.0, dy / 3.0);
            });
            context.waitTicks(2);
        }
        context.runOnClient(game -> {
            WorkbenchScreen screen = (WorkbenchScreen) game.screen;
            screen.mouseReleased(mouse(screen.screenX(x + dx), screen.screenY(y + dy), button));
        });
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
        if (!"true".equals(eval(devtools, "document.body.innerText.includes('Add developer')"))) {
            String header = eval(devtools, "(() => {const e=[...document.querySelectorAll('.pane-header')]"
                    + ".find(e=>e.innerText.toLowerCase().includes('minecraft collaboration'));if(!e)return '';"
                    + "const b=e.getBoundingClientRect();return (b.x+18)+','+(b.y+b.height/2)})()");
            if (header.isEmpty()) throw new AssertionError("Minecraft Collaboration is missing from Explorer");
            click(context, header, false);
        }
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Add developer')", 30)) {
            throw new AssertionError("Add developer is missing from Minecraft Collaboration");
        }
        String item = eval(devtools, "(() => {const e=[...document.querySelectorAll('.monaco-list-row')]"
                + ".find(e=>e.innerText.trim()==='Add developer');if(!e)return '';"
                + "const b=e.getBoundingClientRect();return (b.x+80)+','+(b.y+b.height/2)})()");
        click(context, item, false);
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget')?.innerText.includes('SmokePeer') === true", 35)) {
            throw new AssertionError("Add developer did not list the online player");
        }
        context.takeScreenshot("expertdata-add-developer");
        context.getInput().typeChars("SmokePeer");
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Permissions for SmokePeer')", 30)) {
            throw new AssertionError("Add developer did not open the permission picker");
        }
        context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Minecraft workspace permissions updated')", 40)) {
            throw new AssertionError("Grant from the Workbench was not applied");
        }
    }

    private static void verifyProfile(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        Path profile = Files.createTempDirectory(FabricLoader.getInstance().getGameDir(), "sample-profile-");
        Files.writeString(profile.resolve("settings.json"), """
                {
                  // Only the two supported settings should be imported.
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

    private static boolean waitForExpression(ClientGameTestContext context, CefDevToolsClient devtools,
                                             String expression, int attempts) throws Exception {
        for (int attempt = 0; attempt < attempts; attempt++) {
            if ("true".equals(eval(devtools, expression))) return true;
            context.waitTicks(4);
        }
        return false;
    }

    private static String eval(CefDevToolsClient devtools, String expression) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("expression", expression);
        args.addProperty("returnByValue", true);
        String reply = devtools.executeDevToolsMethod("Runtime.evaluate", args.toString()).get(4, TimeUnit.SECONDS);
        JsonObject value = JsonParser.parseString(reply).getAsJsonObject().getAsJsonObject("result");
        if (value == null || !value.has("value")) return "";
        return value.get("value").getAsString();
    }

    private static JsonElement call(ClientGameTestContext context, String operation, String path, boolean local) throws Exception {
        JsonObject request = new JsonObject();
        request.addProperty("op", operation);
        request.addProperty("local", local);
        request.addProperty("path", path);
        return call(context, request);
    }

    static JsonElement call(ClientGameTestContext context, JsonObject request) throws Exception {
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
        HttpResponse<String> reply = HTTP.send(HttpRequest.newBuilder(URI.create(endpoint.get("url").getAsString()))
                .header("Authorization", "Bearer " + endpoint.get("token").getAsString())
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(110))
                .POST(HttpRequest.BodyPublishers.ofString(request.toString())).build(), HttpResponse.BodyHandlers.ofString());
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
