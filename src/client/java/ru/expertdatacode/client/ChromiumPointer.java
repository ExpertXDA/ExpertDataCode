package ru.expertdatacode.client;

import com.google.gson.JsonObject;
import org.cef.browser.CefBrowser;
import org.lwjgl.glfw.GLFW;

final class ChromiumPointer {
    private final CefBrowser browser;
    private int buttons;
    private double lastX = Double.NaN;
    private double lastY = Double.NaN;

    ChromiumPointer(CefBrowser browser) { this.browser = browser; }

    void press(double x, double y, int button, int modifiers, boolean twice) {
        buttons |= bit(button);
        send("mousePressed", x, y, button, modifiers, twice ? 2 : 1, 0, 0);
    }

    void release(double x, double y, int button, int modifiers) {
        int bit = bit(button);
        if ((buttons & bit) == 0) return;
        buttons &= ~bit;
        send("mouseReleased", x, y, button, modifiers, 1, 0, 0);
    }

    void move(double x, double y, int modifiers) {
        if (x == lastX && y == lastY) return;
        lastX = x;
        lastY = y;
        send("mouseMoved", x, y, -1, modifiers, 0, 0, 0);
    }

    void wheel(double x, double y, double horizontal, double vertical) {
        if (horizontal != 0 || vertical != 0) {
            send("mouseWheel", x, y, -1, 0, 0, -horizontal * 100, -vertical * 100);
        }
    }

    void clear() {
        for (int button : new int[]{GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_MOUSE_BUTTON_MIDDLE}) {
            release(Double.isFinite(lastX) ? lastX : 0, Double.isFinite(lastY) ? lastY : 0, button, 0);
        }
        lastX = Double.NaN;
        lastY = Double.NaN;
    }

    private void send(String type, double x, double y, int button, int modifiers, int count, double dx, double dy) {
        JsonObject payload = new JsonObject();
        payload.addProperty("type", type);
        payload.addProperty("x", x);
        payload.addProperty("y", y);
        payload.addProperty("button", switch (button) {
            case GLFW.GLFW_MOUSE_BUTTON_LEFT -> "left";
            case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> "right";
            case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> "middle";
            default -> "none";
        });
        payload.addProperty("buttons", buttons);
        payload.addProperty("modifiers", ChromiumKeys.modifiers(modifiers));
        if (count != 0) payload.addProperty("clickCount", count);
        if (type.equals("mouseWheel")) {
            payload.addProperty("deltaX", dx);
            payload.addProperty("deltaY", dy);
        }
        ChromiumKeys.dispatch(browser, "Input.dispatchMouseEvent", payload);
    }

    private static int bit(int button) {
        return switch (button) {
            case GLFW.GLFW_MOUSE_BUTTON_LEFT -> 1;
            case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> 2;
            case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> 4;
            default -> 0;
        };
    }
}
