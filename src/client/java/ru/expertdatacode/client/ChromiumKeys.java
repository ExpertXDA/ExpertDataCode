package ru.expertdatacode.client;

import com.google.gson.JsonObject;
import java.util.Locale;
import net.minecraft.client.input.KeyEvent;
import org.cef.browser.CefBrowser;
import org.lwjgl.glfw.GLFW;
import ru.expertdatacode.ExpertDataCode;

/** JCEF's AWT key conversion loses Windows scan codes when input comes from GLFW. */
final class ChromiumKeys {
    private ChromiumKeys() {}

    static void send(CefBrowser browser, KeyEvent event, boolean released) {
        int glfw = event.key();
        int gameModifiers = event.modifiers();
        boolean shifted = (gameModifiers & GLFW.GLFW_MOD_SHIFT) != 0;
        Key key = identify(glfw, shifted);
        if (key == null) return;
        JsonObject payload = new JsonObject();
        boolean enter = !released && (glfw == GLFW.GLFW_KEY_ENTER || glfw == GLFW.GLFW_KEY_KP_ENTER);
        payload.addProperty("type", released ? "keyUp" : enter ? "keyDown" : "rawKeyDown");
        if (enter) {
            // GLFW reports Enter only as a key event. Chromium needs its text
            // to insert a line break when a Workbench action doesn't consume it.
            payload.addProperty("text", "\r");
            payload.addProperty("unmodifiedText", "\r");
        }
        payload.addProperty("key", key.name);
        payload.addProperty("code", key.code);
        payload.addProperty("windowsVirtualKeyCode", key.virtualKey);
        if (System.getProperty("os.name").startsWith("Windows")) {
            payload.addProperty("nativeVirtualKeyCode", key.virtualKey);
        }
        payload.addProperty("modifiers", modifiers(gameModifiers));
        if (key.location == 3) payload.addProperty("isKeypad", true);
        else if (key.location != 0) payload.addProperty("location", key.location);
        dispatch(browser, "Input.dispatchKeyEvent", payload);
    }

    static void type(CefBrowser browser, int codePoint) {
        if (Character.isISOControl(codePoint)) return;
        JsonObject payload = new JsonObject();
        String text = Character.toString(codePoint);
        payload.addProperty("type", "char");
        payload.addProperty("text", text);
        payload.addProperty("unmodifiedText", text);
        dispatch(browser, "Input.dispatchKeyEvent", payload);
    }

    static int modifiers(int glfw) {
        int result = (glfw & GLFW.GLFW_MOD_ALT) != 0 ? 1 : 0;
        if ((glfw & GLFW.GLFW_MOD_CONTROL) != 0) result |= 2;
        if ((glfw & GLFW.GLFW_MOD_SUPER) != 0) result |= 4;
        if ((glfw & GLFW.GLFW_MOD_SHIFT) != 0) result |= 8;
        return result;
    }

    static void dispatch(CefBrowser browser, String method, JsonObject payload) {
        var devtools = browser.getDevToolsClient();
        if (devtools == null) return;
        devtools.executeDevToolsMethod(method, payload.toString())
                .exceptionally(error -> {
                    ExpertDataCode.LOG.debug("Chromium input dispatch failed", error);
                    return null;
                });
    }

    private static Key identify(int code, boolean shift) {
        if (code >= GLFW.GLFW_KEY_A && code <= GLFW.GLFW_KEY_Z) {
            String letter = Character.toString((char) code);
            return new Key(shift ? letter : letter.toLowerCase(Locale.ROOT), "Key" + letter, code, 0);
        }
        if (code >= GLFW.GLFW_KEY_0 && code <= GLFW.GLFW_KEY_9) {
            char digit = (char) code;
            return new Key(Character.toString(shift ? ")!@#$%^&*(".charAt(digit - '0') : digit), "Digit" + digit, code, 0);
        }
        if (code >= GLFW.GLFW_KEY_F1 && code <= GLFW.GLFW_KEY_F24) {
            int offset = code - GLFW.GLFW_KEY_F1;
            return named("F" + (offset + 1), 0x70 + offset);
        }
        if (code >= GLFW.GLFW_KEY_KP_0 && code <= GLFW.GLFW_KEY_KP_9) {
            int digit = code - GLFW.GLFW_KEY_KP_0;
            return new Key(Integer.toString(digit), "Numpad" + digit, 0x60 + digit, 3);
        }
        return switch (code) {
            case GLFW.GLFW_KEY_SPACE -> new Key(" ", "Space", 0x20, 0);
            case GLFW.GLFW_KEY_ESCAPE -> named("Escape", 0x1b);
            case GLFW.GLFW_KEY_ENTER -> named("Enter", 0x0d);
            case GLFW.GLFW_KEY_TAB -> named("Tab", 0x09);
            case GLFW.GLFW_KEY_BACKSPACE -> named("Backspace", 0x08);
            case GLFW.GLFW_KEY_INSERT -> named("Insert", 0x2d);
            case GLFW.GLFW_KEY_DELETE -> named("Delete", 0x2e);
            case GLFW.GLFW_KEY_LEFT -> named("ArrowLeft", 0x25);
            case GLFW.GLFW_KEY_UP -> named("ArrowUp", 0x26);
            case GLFW.GLFW_KEY_RIGHT -> named("ArrowRight", 0x27);
            case GLFW.GLFW_KEY_DOWN -> named("ArrowDown", 0x28);
            case GLFW.GLFW_KEY_PAGE_UP -> named("PageUp", 0x21);
            case GLFW.GLFW_KEY_PAGE_DOWN -> named("PageDown", 0x22);
            case GLFW.GLFW_KEY_HOME -> named("Home", 0x24);
            case GLFW.GLFW_KEY_END -> named("End", 0x23);
            case GLFW.GLFW_KEY_CAPS_LOCK -> named("CapsLock", 0x14);
            case GLFW.GLFW_KEY_SCROLL_LOCK -> named("ScrollLock", 0x91);
            case GLFW.GLFW_KEY_NUM_LOCK -> named("NumLock", 0x90);
            case GLFW.GLFW_KEY_PAUSE -> named("Pause", 0x13);
            case GLFW.GLFW_KEY_PRINT_SCREEN -> named("PrintScreen", 0x2c);
            case GLFW.GLFW_KEY_MENU -> named("ContextMenu", 0x5d);
            case GLFW.GLFW_KEY_LEFT_SHIFT -> new Key("Shift", "ShiftLeft", 0x10, 1);
            case GLFW.GLFW_KEY_RIGHT_SHIFT -> new Key("Shift", "ShiftRight", 0x10, 2);
            case GLFW.GLFW_KEY_LEFT_CONTROL -> new Key("Control", "ControlLeft", 0x11, 1);
            case GLFW.GLFW_KEY_RIGHT_CONTROL -> new Key("Control", "ControlRight", 0x11, 2);
            case GLFW.GLFW_KEY_LEFT_ALT -> new Key("Alt", "AltLeft", 0x12, 1);
            case GLFW.GLFW_KEY_RIGHT_ALT -> new Key("AltGraph", "AltRight", 0x12, 2);
            case GLFW.GLFW_KEY_LEFT_SUPER -> new Key("Meta", "MetaLeft", 0x5b, 1);
            case GLFW.GLFW_KEY_RIGHT_SUPER -> new Key("Meta", "MetaRight", 0x5c, 2);
            case GLFW.GLFW_KEY_APOSTROPHE -> printable(shift, "'", "\"", "Quote", 0xde);
            case GLFW.GLFW_KEY_COMMA -> printable(shift, ",", "<", "Comma", 0xbc);
            case GLFW.GLFW_KEY_MINUS -> printable(shift, "-", "_", "Minus", 0xbd);
            case GLFW.GLFW_KEY_PERIOD -> printable(shift, ".", ">", "Period", 0xbe);
            case GLFW.GLFW_KEY_SLASH -> printable(shift, "/", "?", "Slash", 0xbf);
            case GLFW.GLFW_KEY_SEMICOLON -> printable(shift, ";", ":", "Semicolon", 0xba);
            case GLFW.GLFW_KEY_EQUAL -> printable(shift, "=", "+", "Equal", 0xbb);
            case GLFW.GLFW_KEY_LEFT_BRACKET -> printable(shift, "[", "{", "BracketLeft", 0xdb);
            case GLFW.GLFW_KEY_RIGHT_BRACKET -> printable(shift, "]", "}", "BracketRight", 0xdd);
            case GLFW.GLFW_KEY_BACKSLASH -> printable(shift, "\\", "|", "Backslash", 0xdc);
            case GLFW.GLFW_KEY_GRAVE_ACCENT -> printable(shift, "\u0060", "~", "Backquote", 0xc0);
            case GLFW.GLFW_KEY_KP_ENTER -> new Key("Enter", "NumpadEnter", 0x0d, 3);
            case GLFW.GLFW_KEY_KP_ADD -> new Key("+", "NumpadAdd", 0x6b, 3);
            case GLFW.GLFW_KEY_KP_SUBTRACT -> new Key("-", "NumpadSubtract", 0x6d, 3);
            case GLFW.GLFW_KEY_KP_MULTIPLY -> new Key("*", "NumpadMultiply", 0x6a, 3);
            case GLFW.GLFW_KEY_KP_DIVIDE -> new Key("/", "NumpadDivide", 0x6f, 3);
            case GLFW.GLFW_KEY_KP_DECIMAL -> new Key(".", "NumpadDecimal", 0x6e, 3);
            case GLFW.GLFW_KEY_KP_EQUAL -> new Key("=", "NumpadEqual", 0xbb, 3);
            default -> null;
        };
    }

    private static Key named(String name, int virtualKey) {
        return new Key(name, name, virtualKey, 0);
    }

    private static Key printable(boolean shifted, String normal, String upper, String code, int virtualKey) {
        return new Key(shifted ? upper : normal, code, virtualKey, 0);
    }

    private record Key(String name, String code, int virtualKey, int location) {}
}
