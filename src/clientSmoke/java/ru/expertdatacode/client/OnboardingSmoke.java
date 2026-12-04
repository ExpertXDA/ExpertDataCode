package ru.expertdatacode.client;

import static ru.expertdatacode.client.WorkbenchProbe.click;
import static ru.expertdatacode.client.WorkbenchProbe.eval;
import static ru.expertdatacode.client.WorkbenchProbe.waitForExpression;

import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.cef.browser.CefDevToolsClient;
import org.lwjgl.glfw.GLFW;

final class OnboardingSmoke {
    private OnboardingSmoke() {}

    private static final String TOUR_TAB = "[...document.querySelectorAll('.tab')].some(e => /ExpertDataCode · (Getting started|Первое знакомство)/.test(e.innerText))";
    static void dismiss(ClientGameTestContext context, CefDevToolsClient devtools, boolean required) throws Exception {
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

    static void verifyReopen(ClientGameTestContext context, CefDevToolsClient devtools) throws Exception {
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
}
