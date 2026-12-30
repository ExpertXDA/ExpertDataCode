package ru.expertdatacode.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.dimaskama.mcef.api.MCEFApi;
import net.dimaskama.mcef.api.MCEFBrowser;
import net.dimaskama.mcef.impl.MCEFBrowserImpl;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.browser.CefRequestContext;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefLoadHandlerAdapter;
import org.cef.handler.CefContextMenuHandlerAdapter;
import org.cef.handler.CefResourceHandler;
import org.cef.handler.CefRequestHandlerAdapter;
import org.cef.handler.CefResourceRequestHandler;
import org.cef.handler.CefResourceRequestHandlerAdapter;
import org.cef.misc.BoolRef;
import org.cef.network.CefRequest;

final class WorkbenchBrowser implements AutoCloseable {
    private final CefClient client;
    private final MCEFBrowser browser;
    private final URI workbench;
    private volatile boolean showing;
    private volatile Pointer pointer;

    private record Pointer(int x, int y) {}

    // Monaco renders only visible lines. A matching gutter row and text line
    // let the extension map a pointer to a position in the actual document.
    private static final String POINTER_AT = """
            (() => {
                const x = %d, y = %d;
                const row = document.elementFromPoint(x, y)?.closest('.view-line');
                const editor = row?.closest('.monaco-editor[data-uri]');
                if (!editor?.dataset.uri.startsWith('expertdata:')) return null;
                const top = row.getBoundingClientRect().top;
                const gutter = [...editor.querySelectorAll('.line-numbers')]
                    .find(item => Math.abs(item.getBoundingClientRect().top - top) < 1);
                const line = Number(gutter?.textContent);
                const caret = document.caretRangeFromPoint(x, y);
                if (!line || !caret || !row.contains(caret.startContainer)) return null;
                const prefix = document.createRange();
                prefix.selectNodeContents(row);
                prefix.setEnd(caret.startContainer, caret.startOffset);
                return { uri: editor.dataset.uri, line: line - 1, column: prefix.toString().length,
                    text: row.textContent.replaceAll('\u00a0', ' ') };
            })()
            """;

    static CompletableFuture<MCEFApi> ready() {
        return MCEFApi.getInstanceFuture().copy().orTimeout(150, java.util.concurrent.TimeUnit.SECONDS);
    }

    WorkbenchBrowser(URI workbench, Path installation) {
        this.workbench = workbench;
        client = CefApp.getInstance().createClient();
        WorkbenchWebviews.register(installation);
        client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
            @Override public boolean onBeforePopup(CefBrowser source, CefFrame frame, String target, String name) {
                return true;
            }
        });
        client.addLoadHandler(new CefLoadHandlerAdapter() {
            @Override public void onLoadEnd(CefBrowser source, CefFrame frame, int status) {
                if (frame.isMain() && showing) {
                    source.setFocus(true);
                    emulateFocus(source, true);
                }
                if (frame.isMain() && local(workbench, frame.getURL()) && source.getDevToolsClient() != null) {
                    var params = new com.google.gson.JsonObject();
                    params.addProperty("origin", "http://127.0.0.1:" + workbench.getPort());
                    var permissions = new com.google.gson.JsonArray();
                    permissions.add("clipboardReadWrite");
                    permissions.add("clipboardSanitizedWrite");
                    params.add("permissions", permissions);
                    source.getDevToolsClient().executeDevToolsMethod("Browser.grantPermissions", params.toString()).exceptionally(error -> {
                        ru.expertdatacode.ExpertDataCode.LOG.warn("Could not enable the Workbench clipboard", error);
                        return null;
                    });
                }
            }
        });
        client.addContextMenuHandler(new CefContextMenuHandlerAdapter() {
            @Override public void onBeforeContextMenu(CefBrowser source, CefFrame frame,
                    org.cef.callback.CefContextMenuParams params, org.cef.callback.CefMenuModel model) {
                model.clear();
            }
        });
        client.addRequestHandler(new CefRequestHandlerAdapter() {
            @Override public boolean onBeforeBrowse(CefBrowser source, CefFrame frame, CefRequest request, boolean gesture, boolean redirect) {
                return frame.isMain() ? !local(workbench, request.getURL()) : !allowed(workbench, request.getURL());
            }

            @Override public CefResourceRequestHandler getResourceRequestHandler(CefBrowser source, CefFrame frame,
                    CefRequest request, boolean navigation, boolean download, String initiator, BoolRef disableDefaultHandling) {
                return new CefResourceRequestHandlerAdapter() {
                    @Override public boolean onBeforeResourceLoad(CefBrowser source, CefFrame frame, CefRequest request) {
                        return !allowed(workbench, request.getURL());
                    }

                    @Override public CefResourceHandler getResourceHandler(CefBrowser source, CefFrame frame, CefRequest request) {
                        return WorkbenchWebviews.privateResourceFallback(request.getURL());
                    }
                };
            }
        });
        MCEFBrowserImpl instance = new MCEFBrowserImpl(client, workbench.toASCIIString(), false,
                CefRequestContext.getGlobalContext(), null);
        instance.setCloseAllowed();
        instance.createImmediately();
        browser = instance;
    }

    private static boolean local(URI workbench, String url) {
        try {
            URI parsed = URI.create(url);
            return (parsed.getScheme().equals("http") || parsed.getScheme().equals("ws"))
                    && "127.0.0.1".equals(parsed.getHost()) && workbench.getPort() == parsed.getPort()
                    && parsed.getUserInfo() == null;
        } catch (RuntimeException error) {
            return false;
        }
    }

    private static boolean allowed(URI workbench, String url) {
        if (local(workbench, url) || WorkbenchWebviews.virtualResource(url)
                || url.equals("about:blank") || url.startsWith("data:") || url.startsWith("blob:")) return true;
        try {
            URI parsed = URI.create(url);
            String host = parsed.getHost().toLowerCase(Locale.ROOT);
            return parsed.getScheme().equals("https") && parsed.getUserInfo() == null
                    && (parsed.getPort() == -1 || parsed.getPort() == 443)
                    && (host.equals("open-vsx.org") || host.equals("cdn.open-vsx.org")
                        || host.equals("raw.githubusercontent.com") || host.endsWith(".vscode-cdn.net")
                        || host.endsWith(".vscode-unpkg.net"));
        } catch (RuntimeException error) {
            return false;
        }
    }

    MCEFBrowser browser() { return browser; }

    private static void emulateFocus(CefBrowser browser, boolean active) {
        var request = new com.google.gson.JsonObject();
        request.addProperty("enabled", active);
        ChromiumKeys.dispatch(browser, "Emulation.setFocusEmulationEnabled", request);
    }

    void mousePosition(double x, double y) {
        pointer = x >= 0 && y >= 0 ? new Pointer((int) x, (int) y) : null;
    }

    JsonElement editorPointer() {
        var response = new JsonObject();
        response.addProperty("visible", showing);
        Pointer point = pointer;
        if (!showing || point == null) return response;
        CefBrowser cef = browser.getCefBrowser();
        var tools = cef.getDevToolsClient();
        if (tools == null || tools.isClosed() || !local(workbench, cef.getURL())) return response;
        var args = new JsonObject();
        args.addProperty("expression", POINTER_AT.formatted(point.x(), point.y()));
        args.addProperty("returnByValue", true);
        try {
            var result = tools.executeDevToolsMethod("Runtime.evaluate", args.toString())
                    .get(350, java.util.concurrent.TimeUnit.MILLISECONDS);
            var value = JsonParser.parseString(result).getAsJsonObject().getAsJsonObject("result");
            if (showing && value != null && value.has("value")) response.add("point", value.get("value"));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RuntimeException error) {
            return response;
        }
        response.addProperty("visible", showing);
        return response;
    }

    void visible(boolean visible) {
        showing = visible;
        browser.getCefBrowser().setWindowVisibility(visible);
        browser.setFocus(visible);
        if (browser.getTextureView() != null) emulateFocus(browser.getCefBrowser(), visible);
        if (!visible) {
            pointer = null;
            browser.onMouseMoved(-1, -1);
        }
    }

    @Override public void close() {
        browser.close();
        client.dispose();
    }
}
