package ru.expertdatacode.client;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import org.cef.CefApp;
import org.cef.callback.CefCallback;
import org.cef.handler.CefResourceHandler;
import org.cef.handler.CefResourceHandlerAdapter;
import org.cef.misc.IntRef;
import org.cef.misc.StringRef;
import org.cef.network.CefRequest;
import org.cef.network.CefResponse;

/** Provides Code-OSS's webview bootstrap without a round trip to a third-party host. */
final class WorkbenchWebviews {
    private static final String CDN = ".vscode-cdn.net";
    private static final String PREFIX = "/out/vs/workbench/contrib/webview/browser/pre/";
    private static final Set<String> FILES = Set.of("index.html", "fake.html", "service-worker.js");
    private final Path directory;
    private static volatile WorkbenchWebviews current;

    WorkbenchWebviews(Path workbench) { directory = workbench.resolve(PREFIX.substring(1)); }

    static synchronized void register(Path workbench) {
        if (current != null) return;
        WorkbenchWebviews assets = new WorkbenchWebviews(workbench);
        // Service worker requests have no CefBrowser and bypass its request handler.
        if (!CefApp.getInstance().registerSchemeHandlerFactory("https", "", (browser, frame, scheme, request) ->
                assets.handler(request.getURL()))) {
            throw new IllegalStateException("Could not register the Workbench webview resource handler");
        }
        current = assets;
    }

    static boolean virtualResource(String url) {
        try {
            URI uri = URI.create(url);
            String authority = uri.getRawAuthority();
            return "https".equals(uri.getScheme()) && authority != null && authority.toLowerCase(Locale.ROOT)
                    .matches("(file|vscode-remote|expertdata)\\+[a-z0-9._-]*\\.vscode-resource\\.vscode-cdn\\.net");
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    CefResourceHandler handler(String url) {
        CefResourceHandler fallback = privateResourceFallback(url);
        if (fallback != null) return fallback;
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null || !host.endsWith(CDN)
                    || !host.substring(0, host.length() - CDN.length()).matches("[0-9a-v]{52}") || uri.getRawUserInfo() != null
                    || uri.getPort() != -1) return null;
            String path = uri.getRawPath();
            int prefix = path.indexOf(PREFIX);
            if (prefix == -1 || !path.substring(0, prefix).matches("/(?:stable|insider)/[a-f0-9]{40}")) return null;
            String name = path.substring(prefix + PREFIX.length());
            if (!FILES.contains(name)) return null;
            byte[] data = Files.readAllBytes(directory.resolve(name));
            return new Content(data, name.endsWith(".js") ? "application/javascript" : "text/html", 200);
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    static CefResourceHandler privateResourceFallback(String url) {
        // The Workbench service worker resolves private files. Never send paths to the network.
        return virtualResource(url) ? new Content(new byte[0], "text/plain", 404) : null;
    }

    private static final class Content extends CefResourceHandlerAdapter {
        private final byte[] data;
        private final String mime;
        private final int status;
        private int offset;

        private Content(byte[] data, String mime, int status) {
            this.data = data;
            this.mime = mime;
            this.status = status;
        }

        @Override public boolean processRequest(CefRequest request, CefCallback callback) {
            callback.Continue();
            return true;
        }

        @Override public void getResponseHeaders(CefResponse response, IntRef length, StringRef redirect) {
            response.setStatus(status);
            response.setMimeType(mime);
            response.setHeaderByName("Cache-Control", "no-store", true);
            response.setHeaderByName("X-Content-Type-Options", "nosniff", true);
            length.set(data.length);
        }

        @Override public boolean readResponse(byte[] buffer, int bytes, IntRef read, CefCallback callback) {
            int count = Math.min(bytes, data.length - offset);
            if (count < 1) return false;
            System.arraycopy(data, offset, buffer, 0, count);
            offset += count;
            read.set(count);
            return true;
        }
    }
}
