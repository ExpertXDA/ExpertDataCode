package org.cef.browser;

import java.awt.Component;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import me.friwi.jcefmaven.CefAppBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import org.cef.CefApp;
import org.cef.CefBrowserSettings;
import org.cef.CefClient;
import org.cef.callback.CefDragData;
import org.cef.handler.CefRenderHandler;
import org.cef.handler.CefScreenInfo;
import ru.expertdatacode.client.RuntimeAssets;

/** Off-screen Chromium surface for game versions without MCEF Modern. */
public final class EditorBrowser extends CefBrowser_N implements CefRenderHandler {
    private static CompletableFuture<CefApp> runtime;
    private final Component component = new Component() {};
    private final CopyOnWriteArrayList<Consumer<CefPaintEvent>> listeners = new CopyOnWriteArrayList<>();
    private volatile Rectangle bounds = new Rectangle(1, 1);
    private final ResourceLocation id = ResourceLocation.fromNamespaceAndPath("expertdata", "workbench");
    private DynamicTexture texture;
    private int[] pixels;
    private int width;
    private int height;
    private boolean dirty;
    private boolean closed;

    public static synchronized CompletableFuture<CefApp> start() {
        if (runtime == null || runtime.isCompletedExceptionally()) {
            runtime = CompletableFuture.supplyAsync(() -> {
                try {
                    var builder = new CefAppBuilder();
                    builder.setInstallDir(RuntimeAssets.chromiumDirectory(null));
                    builder.getCefSettings().windowless_rendering_enabled = true;
                    builder.getCefSettings().root_cache_path = Minecraft.getInstance().gameDirectory.toPath()
                            .resolve("expertdata/chromium-cache").toAbsolutePath().toString();
                    builder.addJcefArgs("--autoplay-policy=no-user-gesture-required");
                    return builder.build();
                } catch (Exception error) {
                    throw new java.util.concurrent.CompletionException(error);
                }
            });
        }
        return runtime;
    }

    public static synchronized void shutdown() {
        if (runtime != null) runtime.thenAccept(CefApp::dispose);
    }

    public EditorBrowser(CefClient client, String url, boolean transparent, CefRequestContext context, CefBrowserSettings settings) {
        super(client, url, context, null, null, settings);
    }

    public CefBrowser getCefBrowser() { return this; }
    @Override public Component getUIComponent() { return component; }
    @Override public CefRenderHandler getRenderHandler() { return this; }
    @Override public void createImmediately() {
        createBrowser(getClient(), 0, getUrl(), true, false, null, getRequestContext());
    }

    public void resize(int width, int height) {
        bounds = new Rectangle(width, height);
        component.setSize(width, height);
        wasResized(width, height);
    }

    @Override public Rectangle getViewRect(CefBrowser browser) { return new Rectangle(bounds); }
    @Override public Point getScreenPoint(CefBrowser browser, Point point) { return new Point(point); }
    @Override public boolean getScreenInfo(CefBrowser browser, CefScreenInfo info) {
        info.Set(1, 32, 8, false, bounds, bounds);
        return true;
    }

    @Override public synchronized void onPaint(CefBrowser browser, boolean popup, Rectangle[] areas,
                                                ByteBuffer data, int w, int h) {
        if (closed || popup || w != bounds.width || h != bounds.height) return;
        if (pixels == null || width != w || height != h) {
            width = w;
            height = h;
            pixels = new int[w * h];
        }
        data.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(pixels);
        dirty = true;
        for (var listener : listeners) listener.accept(new CefPaintEvent(browser, popup, areas, data, w, h));
    }

    public synchronized ResourceLocation getTextureView() {
        if (closed || pixels == null) return null;
        if (!dirty) return id;
        var manager = Minecraft.getInstance().getTextureManager();
        if (texture == null || texture.getPixels().getWidth() != width || texture.getPixels().getHeight() != height) {
            if (texture != null) manager.release(id);
            texture = new DynamicTexture(width, height, false);
            manager.register(id, texture);
        }
        var image = texture.getPixels();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int argb = pixels[y * width + x];
                image.setPixelRGBA(x, y, (argb & 0xff00ff00) | ((argb & 255) << 16) | ((argb >>> 16) & 255));
            }
        }
        texture.upload();
        dirty = false;
        return id;
    }

    @Override public synchronized void close(boolean force) {
        closed = true;
        pixels = null;
        if (texture != null) Minecraft.getInstance().getTextureManager().release(id);
        texture = null;
        super.close(force);
    }

    @Override public synchronized CompletableFuture<BufferedImage> createScreenshot(boolean nativeResolution) {
        if (pixels == null) return CompletableFuture.failedFuture(new IllegalStateException("No Chromium frame"));
        var result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        result.setRGB(0, 0, width, height, pixels, 0, width);
        return CompletableFuture.completedFuture(result);
    }

    @Override public void addOnPaintListener(Consumer<CefPaintEvent> listener) { listeners.add(listener); }
    @Override public void setOnPaintListener(Consumer<CefPaintEvent> listener) {
        listeners.clear();
        listeners.add(listener);
    }
    @Override public void removeOnPaintListener(Consumer<CefPaintEvent> listener) { listeners.remove(listener); }
    @Override public boolean onCursorChange(CefBrowser browser, int cursor) { return false; }
    @Override public void onPopupShow(CefBrowser browser, boolean show) { if (!show) invalidate(); }
    @Override public void onPopupSize(CefBrowser browser, Rectangle size) { invalidate(); }
    @Override public boolean startDragging(CefBrowser browser, CefDragData data, int mask, int x, int y) { return false; }
    @Override public void updateDragCursor(CefBrowser browser, int operation) { }
    @Override protected CefBrowser_N createDevToolsBrowser(CefClient client, String url, CefRequestContext context,
                                                            CefBrowser_N parent, Point point) {
        throw new UnsupportedOperationException("The editor uses the browser's DevTools protocol");
    }
}
