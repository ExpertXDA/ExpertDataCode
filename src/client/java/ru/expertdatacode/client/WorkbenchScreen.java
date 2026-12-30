package ru.expertdatacode.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.BlitRenderState;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import org.joml.Matrix3x2f;
import org.lwjgl.glfw.GLFW;
import ru.expertdatacode.ExpertDataCode;

final class WorkbenchScreen extends Screen {
    private static final int BACKGROUND = 0xff14161a;
    private static final int PANEL = 0xff1e2128;
    private static final int BORDER = 0xff343943;
    private static final int TEXT = 0xffedf0f5;
    private static final int MUTED = 0xffa7afbf;
    private static final int BLUE = 0xff80adff;
    private final WorkbenchSession workbench;
    private final KeyMapping toggleKey;
    private final Screen parent;
    private final Path folder;
    private WorkbenchBrowser session;
    private ChromiumPointer pointer;
    private RuntimeAssets.Plan plan;
    private List<RuntimeAssets.Asset> remaining = List.of();
    private String error;
    private boolean started;
    private boolean consent;
    private int bar;
    private int pixelsX;
    private int pixelsY;
    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;

    WorkbenchScreen(WorkbenchSession workbench, KeyMapping toggleKey, Screen parent, Path folder) {
        super(Component.literal("ExpertDataCode"));
        this.workbench = workbench;
        this.toggleKey = toggleKey;
        this.parent = parent;
        this.folder = folder;
    }

    @Override protected void init() {
        var window = minecraft.getWindow();
        bar = Math.max(7, (int) Math.round(28 * height / (double) Math.max(1, window.getHeight())));
        int closeWidth = Math.max(14, (int) Math.round(40 * width / (double) Math.max(1, window.getWidth())));
        addRenderableWidget(new Action(width - closeWidth, 0, closeWidth, bar, label("close"), false, this::onClose, true));
        panelWidth = Math.min(380, Math.max(132, width - 18));
        panelHeight = consent ? 164 : 128;
        panelX = (width - panelWidth) / 2;
        panelY = Math.max(bar + 4, (height + bar - panelHeight) / 2);
        if (session != null) {
            resizeBrowser();
            return;
        }
        if (!started && plan == null && error == null) {
            try {
                plan = workbench.plan();
                remaining = plan.downloads();
                consent = !remaining.isEmpty() && !workbench.preparing();
                if (!consent) start(false);
                else panelHeight = 164;
            } catch (IOException failure) {
                error = ExpertDataCode.errorText(failure);
            }
        }
        if (consent) {
            panelY = Math.max(bar + 4, (height + bar - panelHeight) / 2);
            int button = Math.min(98, (panelWidth - 37) / 2);
            int y = Math.min(panelY + panelHeight - 33, height - 23);
            addRenderableWidget(new Action(panelX + panelWidth - 14 - button, y, button, 20, label(remaining.stream().anyMatch(asset -> Files.exists(asset.destination())) ? "repair" : "download"), true, () -> {
                consent = false;
                rebuildWidgets();
                start(true);
            }, false));
            addRenderableWidget(new Action(panelX + panelWidth - 21 - button * 2, y, button, 20, label("later"), false, this::onClose, false));
        }
    }

    private void start(boolean allowDownload) {
        if (started) return;
        started = true;
        var checkpoint = workbench.checkpoint(folder);
        checkpoint.thenCompose(unused -> workbench.prepare(plan, allowDownload))
                .whenComplete((origin, failure) -> minecraft.execute(() -> {
            if (minecraft.screen != this) return;
            if (failure != null) error = ExpertDataCode.errorText(failure);
            else {
                try {
                    session = workbench.browser(origin, folder);
                    pointer = new ChromiumPointer(session.browser().getCefBrowser());
                    resizeBrowser();
                } catch (RuntimeException | LinkageError problem) {
                    error = ExpertDataCode.errorText(problem);
                    ExpertDataCode.LOG.error("ExpertDataCode could not create the Chromium view", problem);
                }
            }
        }));
    }

    private void resizeBrowser() {
        var window = minecraft.getWindow();
        pixelsX = Math.max(1, window.getWidth());
        pixelsY = Math.max(1, Math.round(window.getHeight() * (height - bar) / (float) Math.max(1, height)));
        session.browser().resize(pixelsX, pixelsY);
        session.visible(true);
        session.browser().getCefBrowser().setZoomLevel(workbench.zoom());
    }

    WorkbenchBrowser session() { return session; }
    Path folder() { return folder; }
    boolean awaitingConsent() { return consent; }
    RuntimeAssets.Progress setupProgress() { return workbench.progress(); }
    double screenX(double cssX) { return cssX * zoomFactor() * width / pixelsX; }
    double screenY(double cssY) { return bar + cssY * zoomFactor() * (height - bar) / pixelsY; }
    private double cssX(double screenX) { return screenX * pixelsX / width / zoomFactor(); }
    private double cssY(double screenY) { return (screenY - bar) * pixelsY / Math.max(1, height - bar) / zoomFactor(); }
    private double zoomFactor() { return Math.pow(1.2, workbench.zoom()); }

    @Override public void render(GuiGraphics graphics, int x, int y, float ticks) {
        graphics.fill(0, 0, width, height, BACKGROUND);
        var texture = session == null ? null : session.browser().getTextureView();
        if (texture != null) {
            graphics.guiRenderState.submitGuiElement(new BlitRenderState(RenderPipelines.GUI_TEXTURED,
                    TextureSetup.singleTexture(texture, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)),
                    new Matrix3x2f(graphics.pose()), 0, bar, width, height,
                    0f, 1f, 0f, 1f, 0xffffffff, graphics.scissorStack.peek()));
            if (y >= bar) graphics.requestCursor(session.browser().getCursorType());
        } else {
            renderSetup(graphics);
        }
        graphics.fill(0, 0, width, bar, 0xff1a1d23);
        graphics.fill(0, bar - 1, width, bar, BORDER);
        graphics.fill(6, Math.max(2, bar / 2 - 2), 9, Math.max(2, bar / 2 - 2) + 4, BLUE);
        float titleScale = Math.min(1, (bar - 2f) / font.lineHeight);
        graphics.pose().pushMatrix();
        graphics.pose().translate(14, (bar - font.lineHeight * titleScale) / 2);
        graphics.pose().scale(titleScale);
        graphics.drawString(font, "ExpertDataCode", 0, 0, MUTED, false);
        graphics.pose().popMatrix();
        super.render(graphics, x, y, ticks);
    }

    private void renderSetup(GuiGraphics graphics) {
        graphics.fill(panelX, panelY, panelX + panelWidth, Math.min(height - 2, panelY + panelHeight), BORDER);
        graphics.fill(panelX + 1, panelY + 1, panelX + panelWidth - 1, Math.min(height - 3, panelY + panelHeight - 1), PANEL);
        int left = panelX + 14;
        int top = panelY + 13;
        int inner = panelWidth - 28;
        graphics.enableScissor(left, Math.max(0, top - 4), left + inner, Math.max(top, Math.min(height - 2, panelY + panelHeight - 4)));
        graphics.drawString(font, label(error != null ? "error" : consent ? "setup" : "opening"), left, top, TEXT, false);
        if (error != null) {
            graphics.drawWordWrap(font, Component.literal(error), left, top + 23, inner, 0xffffb1ae);
        } else if (consent) {
            long total = remaining.stream().mapToLong(RuntimeAssets.Asset::bytes).sum();
            graphics.drawWordWrap(font, label("consent", mib(total)), left, top + 19, inner, MUTED);
            int row = top + 46;
            for (RuntimeAssets.Asset asset : remaining) {
                graphics.drawString(font, asset.label(), left, row, TEXT, false);
                String size = mib(asset.bytes());
                graphics.drawString(font, size, left + inner - font.width(size), row, BLUE, false);
                row += 13;
            }
            graphics.drawString(font, label("cache"), left, row + 4, MUTED, false);
            graphics.drawString(font, cachePath(inner), left, row + 16, TEXT, false);
        } else {
            RuntimeAssets.Progress status = workbench.progress();
            graphics.drawString(font, label(status.stage()), left, top + 19, MUTED, false);
            if (status.total() > 0) {
                String current = status.file() + "   " + mib(status.current()) + " / " + mib(status.fileTotal());
                graphics.drawString(font, font.plainSubstrByWidth(current, inner), left, top + 38, TEXT, false);
                drawProgress(graphics, left, top + 51, inner, 3, status.current(), status.fileTotal());
                graphics.drawString(font, label("total", mib(status.downloaded()), mib(status.total()),
                        Math.round(status.downloaded() * 100.0 / status.total())), left, top + 66, MUTED, false);
                drawProgress(graphics, left, top + 79, inner, 5, status.downloaded(), status.total());
            } else {
                graphics.drawWordWrap(font, label("cache"), left, top + 43, inner, MUTED);
                if (plan != null) graphics.drawString(font, cachePath(inner), left, top + 58, TEXT, false);
            }
        }
        graphics.disableScissor();
    }

    private String cachePath(int width) {
        String path = plan.cache().toString();
        if (font.width(path) <= width) return path;
        int left = width * 45 / 100;
        return font.plainSubstrByWidth(path, left) + "…"
                + font.plainSubstrByWidth(path, width - left - font.width("…"), true);
    }

    private static void drawProgress(GuiGraphics graphics, int x, int y, int width, int height, long value, long total) {
        graphics.fill(x, y, x + width, y + height, BORDER);
        if (value > 0) graphics.fill(x, y, x + Math.max(1, (int) (width * Math.min(1, value / (double) total))), y + height, BLUE);
    }

    private static Component label(String key, Object... args) {
        return Component.translatable("screen.expertdata." + key, args);
    }

    private static String mib(long bytes) { return String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0); }

    @Override public boolean keyPressed(KeyEvent event) {
        if (toggleKey.matches(event) || event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (session == null) return super.keyPressed(event);
        if ((event.modifiers() & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_SUPER)) != 0) {
            switch (event.key()) {
                case GLFW.GLFW_KEY_EQUAL, GLFW.GLFW_KEY_KP_ADD -> { workbench.zoom(workbench.zoom() + 1); return true; }
                case GLFW.GLFW_KEY_MINUS, GLFW.GLFW_KEY_KP_SUBTRACT -> { workbench.zoom(workbench.zoom() - 1); return true; }
                case GLFW.GLFW_KEY_0, GLFW.GLFW_KEY_KP_0 -> { workbench.zoom(0); return true; }
                default -> { }
            }
        }
        ChromiumKeys.send(session.browser().getCefBrowser(), event, false);
        return true;
    }

    @Override public boolean keyReleased(KeyEvent event) {
        if (session == null) return super.keyReleased(event);
        ChromiumKeys.send(session.browser().getCefBrowser(), event, true);
        return true;
    }

    @Override public boolean charTyped(CharacterEvent event) {
        if (session == null) return super.charTyped(event);
        if ((event.modifiers() & (GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_SUPER)) == 0) {
            ChromiumKeys.type(session.browser().getCefBrowser(), event.codepoint());
        }
        return true;
    }

    @Override public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (pointer == null || event.y() < bar) return super.mouseClicked(event, doubled);
        session.browser().setFocus(true);
        pointer.press(cssX(event.x()), cssY(event.y()), event.button(), event.modifiers(), doubled);
        return true;
    }

    @Override public boolean mouseReleased(MouseButtonEvent event) {
        if (pointer == null) return super.mouseReleased(event);
        pointer.release(cssX(event.x()), cssY(event.y()), event.button(), event.modifiers());
        return true;
    }

    @Override public void mouseMoved(double x, double y) {
        if (pointer != null) {
            session.mousePosition(cssX(x), cssY(y));
            pointer.move(cssX(x), cssY(y), 0);
        }
        super.mouseMoved(x, y);
    }

    @Override public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (pointer == null) return super.mouseDragged(event, deltaX, deltaY);
        session.mousePosition(cssX(event.x()), cssY(event.y()));
        pointer.move(cssX(event.x()), cssY(event.y()), event.modifiers());
        return true;
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (pointer == null || y < bar) return false;
        pointer.wheel(cssX(x), cssY(y), horizontal, vertical);
        return true;
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public void removed() {
        if (pointer != null) pointer.clear();
        if (session != null) session.visible(false);
    }

    private final class Action extends AbstractWidget {
        private final Runnable click;
        private final boolean primary;
        private final boolean close;

        private Action(int x, int y, int width, int height, Component text, boolean primary, Runnable click, boolean close) {
            super(x, y, width, height, text);
            this.click = click;
            this.primary = primary;
            this.close = close;
            if (close) setTooltip(net.minecraft.client.gui.components.Tooltip.create(text));
        }

        @Override public void onClick(MouseButtonEvent event, boolean doubled) { click.run(); }

        @Override public boolean keyPressed(KeyEvent event) {
            if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_SPACE) {
                click.run();
                return true;
            }
            return false;
        }

        @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float tick) {
            boolean hot = isHoveredOrFocused();
            if (close) {
                if (hot) graphics.fill(getX(), getY(), getRight(), getBottom(), 0xff3b414d);
                int x = getX() + getWidth() / 2;
                int y = getY() + getHeight() / 2;
                int size = getHeight() > 20 ? 4 : 3;
                for (int i = -size; i <= size; i++) {
                    graphics.fill(x + i, y + i, x + i + 1, y + i + 1, hot ? TEXT : MUTED);
                    graphics.fill(x + i, y - i, x + i + 1, y - i + 1, hot ? TEXT : MUTED);
                }
                return;
            }
            graphics.fill(getX(), getY(), getRight(), getBottom(), hot ? BLUE : BORDER);
            graphics.fill(getX() + 1, getY() + 1, getRight() - 1, getBottom() - 1,
                    primary ? (hot ? 0xffa0c3ff : BLUE) : (hot ? 0xff363d4a : PANEL));
            graphics.drawString(font, getMessage(), getX() + (getWidth() - font.width(getMessage())) / 2,
                    getY() + (getHeight() - font.lineHeight) / 2, primary ? BACKGROUND : TEXT, false);
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
    }
}
