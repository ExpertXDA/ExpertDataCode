package ru.expertdatacode.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.gui.screens.TitleScreen;
import org.lwjgl.glfw.GLFW;
import java.util.concurrent.TimeUnit;

public final class EditorCheck implements ClientModInitializer {
    private long started = System.nanoTime();
    private boolean opening;
    private java.util.concurrent.CompletableFuture<String> ready;

    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(game -> {
            if (System.nanoTime() - started > TimeUnit.SECONDS.toNanos(120)) {
                throw new AssertionError("EditorCheck timed out");
            }
            if (!opening && game.getOverlay() == null && System.nanoTime() - started > TimeUnit.SECONDS.toNanos(5)) {
                if (!(game.screen instanceof TitleScreen)) game.setScreen(new TitleScreen());
                opening = true;
                System.out.println("EditorCheck: opening F8");
                game.keyboardHandler.keyPress(game.getWindow().getWindow(), GLFW.GLFW_KEY_F8, 0, GLFW.GLFW_PRESS, 0);
            }
            if (!(game.screen instanceof WorkbenchScreen screen)) return;
            if (screen.awaitingConsent()) {
                for (var child : screen.children()) {
                    if (child instanceof net.minecraft.client.gui.components.AbstractWidget button
                            && button.getMessage().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents text
                            && text.getKey().equals("screen.expertdata.download")) {
                        button.onClick(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0);
                        break;
                    }
                }
                return;
            }
            if (screen.session() == null) return;
            var browser = screen.session().browser();
            if (browser.getTextureView() == null || browser.getCefBrowser().getDevToolsClient() == null) return;
            if (ready == null || ready.isCompletedExceptionally()) {
                ready = browser.getCefBrowser().getDevToolsClient().executeDevToolsMethod("Runtime.evaluate",
                       "{\"expression\":\"!!document.querySelector('.monaco-workbench') && document.body.innerText.includes('ExpertDataCode')\",\"returnByValue\":true}");
            }
            if (ready.isDone() && ready.join().contains("\"value\":true")) {
                System.out.println("EditorCheck passed: title, F8, Chromium texture, Workbench and extension");
                game.stop();
            } else if (ready.isDone()) ready = null;
        });
    }
}