package ru.expertdatacode.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.cef.browser.CefDevToolsClient;
import org.lwjgl.glfw.GLFW;

final class WorkbenchProbe {
    private WorkbenchProbe() {}

    static void waitForWorkbench(CefDevToolsClient devtools, ClientGameTestContext context) throws Exception {
        for (int attempt = 0; attempt < 120; attempt++) {
            try {
                if ("true".equals(eval(devtools, "!!document.querySelector('.monaco-workbench')"
                        + " && !!document.querySelector('.statusbar-item[aria-label*=ExpertDataCode], [id=\"expertdatacode.minecraft\"]')"))) return;
            } catch (java.util.concurrent.ExecutionException error) {
                if (!String.valueOf(error.getCause()).contains("Inspected target navigated or closed")) throw error;
            }
            context.waitTicks(5);
        }
        context.takeScreenshot("expertdata-workbench-failure");
        throw new AssertionError("No Code-OSS Workbench: " + eval(devtools, "document.body?.innerText.slice(0, 600)"));
    }

    static void shortcut(ClientGameTestContext context, int key) {
        context.runOnClient(game -> {
            KeyEvent event = new KeyEvent(key, 0, GLFW.GLFW_MOD_CONTROL);
            game.screen.keyPressed(event);
            game.screen.keyReleased(event);
        });
    }

    static void clickRow(ClientGameTestContext context, CefDevToolsClient devtools,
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

    static void click(ClientGameTestContext context, String position, boolean doubled) {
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

    static void waitForEditor(CefDevToolsClient devtools, ClientGameTestContext context) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            if ("true".equals(eval(devtools, "!!document.querySelector('.monaco-editor') && document.body.innerText.includes('hello.mcfunction')"))) return;
            context.waitTicks(4);
        }
        context.takeScreenshot("expertdata-editor-failure");
        throw new AssertionError("No editor tab appeared: " + eval(devtools, "document.body?.innerText.slice(0, 600)"));
    }

    static MouseButtonEvent mouse(double x, double y, int button) {
        return new MouseButtonEvent(x, y, new MouseButtonInfo(button, 0));
    }

    static void pointer(ClientGameTestContext context, String position, int dx, int dy, int button) {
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

    static boolean waitForExpression(ClientGameTestContext context, CefDevToolsClient devtools,
                                             String expression, int attempts) throws Exception {
        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                if ("true".equals(eval(devtools, expression))) return true;
            } catch (java.util.concurrent.ExecutionException error) {
                if (!String.valueOf(error.getCause()).contains("Inspected target navigated or closed")) throw error;
            }
            context.waitTicks(4);
        }
        return false;
    }

    static String eval(CefDevToolsClient devtools, String expression) throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("expression", expression);
        args.addProperty("returnByValue", true);
        String reply = devtools.executeDevToolsMethod("Runtime.evaluate", args.toString()).get(4, TimeUnit.SECONDS);
        JsonObject value = JsonParser.parseString(reply).getAsJsonObject().getAsJsonObject("result");
        if (value == null || !value.has("value")) return "";
        return value.get("value").getAsString();
    }
}
