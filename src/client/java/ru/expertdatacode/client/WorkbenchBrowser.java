package ru.expertdatacode.client;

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
    private volatile boolean showing;

    static CompletableFuture<MCEFApi> ready() {
        return MCEFApi.getInstanceFuture().copy().orTimeout(150, java.util.concurrent.TimeUnit.SECONDS);
    }

    WorkbenchBrowser(URI workbench, Path installation) {
        WorkbenchWebviews.register(installation);
        client = CefApp.getInstance().createClient();
        client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
            @Override public boolean onBeforePopup(CefBrowser source, CefFrame frame, String target, String name) {
                return true;
            }
        });
        client.addLoadHandler(new CefLoadHandlerAdapter() {
            @Override public void onLoadEnd(CefBrowser source, CefFrame frame, int status) {
                if (frame.isMain() && showing) source.setFocus(true);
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

    void visible(boolean visible) {
        showing = visible;
        browser.getCefBrowser().setWindowVisibility(visible);
        browser.setFocus(visible);
        if (!visible) browser.onMouseMoved(-1, -1);
    }

    @Override public void close() {
        browser.close();
        client.dispose();
    }
}
