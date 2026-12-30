package ru.expertdatacode.client;

import static ru.expertdatacode.client.WorkbenchProbe.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.cef.browser.CefDevToolsClient;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.lwjgl.glfw.GLFW;

final class SharedExplorerSmoke {
    static final String CREATED = "datapacks/demo/data/demo/function/guest-created.mcfunction";

    private SharedExplorerSmoke() {}

    static void key(ClientGameTestContext context, int key) {
        context.runOnClient(game -> {
            var event = new net.minecraft.client.input.KeyEvent(key, 0, 0);
            game.screen.keyPressed(event);
            game.screen.keyReleased(event);
        });
    }

    static void type(ClientGameTestContext context, String text) {
        context.runOnClient(game -> text.codePoints().forEach(codePoint ->
                game.screen.charTyped(new net.minecraft.client.input.CharacterEvent(codePoint, 0))));
        context.waitTicks(4);
    }

    static void run(ClientGameTestContext context, Path exchange) throws Exception {
        context.getInput().resizeWindow(1400, 850);
        context.getInput().pressKey(GLFW.GLFW_KEY_F8);
        context.waitFor(game -> game.screen instanceof WorkbenchScreen screen && screen.session() != null
                && screen.session().browser().getTextureView() != null
                && screen.session().browser().getCefBrowser().getDevToolsClient() != null
                && !screen.session().browser().getCefBrowser().getDevToolsClient().isClosed(), 1800);
        var devtools = context.computeOnClient(game ->
                ((WorkbenchScreen) game.screen).session().browser().getCefBrowser().getDevToolsClient());
        waitForWorkbench(devtools, context);
        OnboardingSmoke.dismiss(context, devtools, false);
        if (!waitForExpression(context, devtools,
                "[...document.querySelectorAll('.explorer-folders-view .monaco-list-row')].slice(0, 3)"
                        + ".some(row=>row.innerText.trim()==='Minecraft · Shared')"
                        + " && !!document.querySelector('.statusbar-item[aria-label*=ExpertDataCode]')", 120)) {
            throw new AssertionError("Invite did not expose a shared Explorer folder");
        }
        context.waitTicks(15);
        var data = WorkbenchSmoke.call(context, "list", "datapacks", false).getAsJsonArray();
        var resources = WorkbenchSmoke.call(context, "list", "resourcepacks", false).getAsJsonArray();
        if (!data.toString().contains("demo") || !resources.toString().contains("owner-assets")) {
            throw new AssertionError("Guest cannot see the data and resource packs in the shared workspace");
        }
        expandSharedRow(context, devtools, "Minecraft · Shared", 1);
        expandSharedRow(context, devtools, "datapacks", 2);
        String pack = sharedRow("demo", 3);
        if (!waitForExpression(context, devtools, "!!" + pack, 80)) {
            throw new AssertionError("The host pack did not appear in Explorer: " + explorerRows(devtools));
        }
        pointer(context, eval(devtools, "((row)=>{const box=row.getBoundingClientRect();"
                + "return [box.x+90,box.y+box.height/2].join(',')})(" + pack + ")"),
                0, 0, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        String action = "[...document.querySelectorAll('.context-view .action-label')]"
                + ".find(item=>/^New File/.test(item.textContent.trim()))";
        if (!waitForExpression(context, devtools, "!!" + action, 60)) {
            throw new AssertionError("Explorer did not offer New File: " + eval(devtools,
                    "document.querySelector('.context-view')?.innerText || ''"));
        }
        click(context, eval(devtools, "((item)=>{const box=item.getBoundingClientRect();"
                + "return [box.x+box.width/2,box.y+box.height/2].join(',')})(" + action + ")"), false);
        String input = "document.querySelector('.explorer-folders-view input:focus')";
        if (!waitForExpression(context, devtools, "!!" + input, 60)) {
            throw new AssertionError("Explorer did not focus the inline name field");
        }
        type(context, "data/demo/function/guest-created.mcfunction");
        if (!waitForExpression(context, devtools,
                input + "?.value === 'data/demo/function/guest-created.mcfunction'", 40)) {
            throw new AssertionError("Explorer did not receive the typed name: " + eval(devtools, input + "?.value || ''"));
        }
        key(context, GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "!!document.querySelector('.tab.active[aria-label*=guest-created]')", 60)) {
            throw new AssertionError("The new shared file did not open: " + eval(devtools, "document.body.innerText.slice(-1000)"));
        }
        String editorLine = "document.querySelector('.monaco-editor[data-uri^=\"expertdata:\"] .view-line')";
        if (!waitForExpression(context, devtools, "!!" + editorLine, 80)) {
            throw new AssertionError("The new tab did not load a shared text editor: " + eval(devtools,
                    "JSON.stringify([...document.querySelectorAll('.monaco-editor')].map(e=>e.dataset.uri))"));
        }
        click(context, eval(devtools, "((line)=>{const box=line.getBoundingClientRect();"
                + "return [box.x+2,box.y+box.height/2].join(',')})(" + editorLine + ")"), false);
        type(context, "say guest saved");
        awaitText(context, devtools, "say guest saved");
        shortcut(context, GLFW.GLFW_KEY_S);
        awaitSave(context, devtools);
        shortcut(context, GLFW.GLFW_KEY_A);
        String hover = eval(devtools, "((line)=>{const range=document.createRange();range.setStart(line.querySelector('span span').firstChild,1);"
                + "range.setEnd(line.querySelector('span span').firstChild,2);const box=range.getBoundingClientRect();"
                + "return [box.x+box.width/2,box.y+box.height/2].join(',')})(" + editorLine + ")");
        move(context, hover);
        Files.createFile(exchange.resolve("saved"));
        awaitText(context, devtools, "say host");
        shortcut(context, GLFW.GLFW_KEY_END);
        type(context, " again");
        awaitText(context, devtools, "say host again");
        shortcut(context, GLFW.GLFW_KEY_S);
        awaitSave(context, devtools);
        Files.createFile(exchange.resolve("merged"));
        context.waitFor(game -> Files.exists(exchange.resolve("observed")), 1200);
        context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
        context.waitForScreen(null);
        System.out.println("ExpertDataCode guest mounted both host pack types and created and saved a file in Workbench");
    }

    static void awaitText(ClientGameTestContext context, CefDevToolsClient devtools, String text) throws Exception {
        if (!waitForExpression(context, devtools, "[...document.querySelectorAll('.monaco-editor .view-line')]"
                + ".some(line=>line.textContent.replaceAll('\\u00a0',' ')==='" + text + "')", 125)) {
            throw new AssertionError("Missing editor text " + text + ": " + eval(devtools,
                    "JSON.stringify([document.activeElement?.outerHTML.slice(0,200),document.body.innerText.slice(-1000)])"));
        }
    }

    private static void awaitSave(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        if (!waitForExpression(context, devtools, "!!document.querySelector('.tab.active[aria-label*=guest-created]:not(.dirty)')", 120)) {
            throw new AssertionError("The guest editor could not save: " + eval(devtools, "document.body.innerText.slice(-1200)"));
        }
    }

    private static void move(ClientGameTestContext context, String position) {
        String[] parts = position.split(",");
        if (parts.length != 2) throw new AssertionError("No visible editor text for the guest pointer");
        context.runOnClient(game -> {
            WorkbenchScreen screen = (WorkbenchScreen) game.screen;
            screen.mouseMoved(screen.screenX(Double.parseDouble(parts[0])), screen.screenY(Double.parseDouble(parts[1])));
        });
    }

    static void openOnHost(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
        String tabs = eval(devtools, "(()=>{const box=document.querySelector('.tabs-container').getBoundingClientRect();"
                + "return [box.x+box.width*.8,box.y+box.height/2].join(',')})()");
        click(context, tabs, false);
        key(context, GLFW.GLFW_KEY_F1);
        if (!waitForExpression(context, devtools, "document.querySelector('.quick-input-widget input:focus')?.value==='>'", 40)) {
            throw new AssertionError("The host could not open the command palette: " + eval(devtools,
                    "JSON.stringify([document.hasFocus(),document.activeElement?.outerHTML.slice(0,200)])"));
        }
        type(context, "ExpertDataCode: Open Shared File");
        if (!waitForExpression(context, devtools,
                "document.querySelector('.quick-input-widget .monaco-list-row.focused')?.innerText.includes('Open Shared File')", 40)) {
            throw new AssertionError("The Open Shared File command is missing");
        }
        key(context, GLFW.GLFW_KEY_ENTER);
        if (!waitForExpression(context, devtools, "document.body.innerText.includes('Enter the file path starting with')", 40)) {
            throw new AssertionError("The shared file path prompt did not open");
        }
        type(context, CREATED);
        key(context, GLFW.GLFW_KEY_ENTER);
        awaitText(context, devtools, "say guest saved");
    }

    private static String sharedRow(String label, int level) {
        return "(()=>{const rows=[...document.querySelectorAll('.explorer-folders-view .monaco-list-row')];"
                + "const root=rows.findIndex(row=>row.innerText.trim()==='Minecraft · Shared');"
                + "if(root<0)return null;"
                + "for(let index=root;index<rows.length;index++){const row=rows[index];"
                + "const level=Number(row.getAttribute('aria-level'));"
                + "if(index>root && level===1)break;"
                + "if(level===" + level + " && row.innerText.trim()==='" + label + "')return row;}return null;})()";
    }

    private static void expandSharedRow(ClientGameTestContext context, org.cef.browser.CefDevToolsClient devtools,
                                        String label, int level) throws Exception {
        String row = sharedRow(label, level);
        if (!waitForExpression(context, devtools, "!!" + row, 80)) {
            throw new AssertionError("Missing shared Explorer row " + label + ": " + explorerRows(devtools));
        }
        if ("true".equals(eval(devtools, row + "?.getAttribute('aria-expanded')==='true'"))) return;
        click(context, eval(devtools, "((row)=>{const box=row.querySelector('.monaco-tl-twistie').getBoundingClientRect();"
                + "return [box.x+box.width/2,box.y+box.height/2].join(',')})(" + row + ")"), false);
    }

    private static String explorerRows(org.cef.browser.CefDevToolsClient devtools) throws Exception {
        return eval(devtools, "JSON.stringify([...document.querySelectorAll('.explorer-folders-view .monaco-list-row')]"
                + ".map(row=>[row.innerText.trim(),row.getAttribute('aria-level'),row.getAttribute('aria-expanded')]))");
    }
}
