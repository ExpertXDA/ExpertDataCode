package ru.expertdatacode.client;

import static com.mojang.blaze3d.platform.InputConstants.*;
import static org.lwjgl.glfw.GLFW.*;

final class GameInput {
    private GameInput() {}

    static int modifiers(int bits) {
        int flags = 0;
        if ((bits & MOD_CONTROL) != 0) flags |= GLFW_MOD_CONTROL;
        if ((bits & MOD_SHIFT) != 0) flags |= GLFW_MOD_SHIFT;
        if ((bits & MOD_ALT) != 0) flags |= GLFW_MOD_ALT;
        if ((bits & MOD_SUPER) != 0) flags |= GLFW_MOD_SUPER;
        return flags;
    }

    static int button(int button) {
        return switch (button) {
            case MOUSE_BUTTON_LEFT -> GLFW_MOUSE_BUTTON_LEFT;
            case MOUSE_BUTTON_RIGHT -> GLFW_MOUSE_BUTTON_RIGHT;
            case MOUSE_BUTTON_MIDDLE -> GLFW_MOUSE_BUTTON_MIDDLE;
            default -> -1;
        };
    }

    static int key(int key) {
        if (key >= KEY_A && key <= KEY_Z) return GLFW_KEY_A + key - KEY_A;
        if (key >= KEY_1 && key <= KEY_9) return GLFW_KEY_1 + key - KEY_1;
        if (key >= KEY_F1 && key <= KEY_F12) return GLFW_KEY_F1 + key - KEY_F1;
        if (key >= KEY_F13 && key <= KEY_F24) return GLFW_KEY_F13 + key - KEY_F13;
        if (key >= KEY_NUMPAD1 && key <= KEY_NUMPAD9) return GLFW_KEY_KP_1 + key - KEY_NUMPAD1;
        return switch (key) {
            case KEY_0 -> GLFW_KEY_0;
            case KEY_NUMPAD0 -> GLFW_KEY_KP_0;
            case KEY_NUMPADENTER -> GLFW_KEY_KP_ENTER;
            case KEY_NUMPADEQUALS -> GLFW_KEY_KP_EQUAL;
            case KEY_ADD -> GLFW_KEY_KP_ADD;
            case KEY_MULTIPLY -> GLFW_KEY_KP_MULTIPLY;
            case 84 -> GLFW_KEY_KP_DIVIDE;
            case 86 -> GLFW_KEY_KP_SUBTRACT;
            case 99 -> GLFW_KEY_KP_DECIMAL;
            case KEY_RETURN -> GLFW_KEY_ENTER;
            case KEY_ESCAPE -> GLFW_KEY_ESCAPE;
            case KEY_SPACE -> GLFW_KEY_SPACE;
            case KEY_BACKSPACE -> GLFW_KEY_BACKSPACE;
            case KEY_TAB -> GLFW_KEY_TAB;
            case KEY_LEFT -> GLFW_KEY_LEFT;
            case KEY_RIGHT -> GLFW_KEY_RIGHT;
            case KEY_UP -> GLFW_KEY_UP;
            case KEY_DOWN -> GLFW_KEY_DOWN;
            case KEY_HOME -> GLFW_KEY_HOME;
            case KEY_END -> GLFW_KEY_END;
            case KEY_INSERT -> GLFW_KEY_INSERT;
            case KEY_DELETE -> GLFW_KEY_DELETE;
            case KEY_PAGEUP -> GLFW_KEY_PAGE_UP;
            case KEY_PAGEDOWN -> GLFW_KEY_PAGE_DOWN;
            case KEY_LSHIFT -> GLFW_KEY_LEFT_SHIFT;
            case KEY_RSHIFT -> GLFW_KEY_RIGHT_SHIFT;
            case KEY_LCONTROL -> GLFW_KEY_LEFT_CONTROL;
            case KEY_RCONTROL -> GLFW_KEY_RIGHT_CONTROL;
            case KEY_LALT -> GLFW_KEY_LEFT_ALT;
            case KEY_RALT -> GLFW_KEY_RIGHT_ALT;
            case KEY_LGUI -> GLFW_KEY_LEFT_SUPER;
            case KEY_RGUI -> GLFW_KEY_RIGHT_SUPER;
            case KEY_APOSTROPHE -> GLFW_KEY_APOSTROPHE;
            case KEY_COMMA -> GLFW_KEY_COMMA;
            case KEY_MINUS -> GLFW_KEY_MINUS;
            case KEY_PERIOD -> GLFW_KEY_PERIOD;
            case KEY_SLASH -> GLFW_KEY_SLASH;
            case KEY_SEMICOLON -> GLFW_KEY_SEMICOLON;
            case KEY_EQUALS -> GLFW_KEY_EQUAL;
            case KEY_LBRACKET -> GLFW_KEY_LEFT_BRACKET;
            case KEY_RBRACKET -> GLFW_KEY_RIGHT_BRACKET;
            case KEY_BACKSLASH -> GLFW_KEY_BACKSLASH;
            case KEY_GRAVE -> GLFW_KEY_GRAVE_ACCENT;
            case KEY_CAPSLOCK -> GLFW_KEY_CAPS_LOCK;
            case KEY_SCROLLLOCK -> GLFW_KEY_SCROLL_LOCK;
            case KEY_PAUSE -> GLFW_KEY_PAUSE;
            case KEY_PRINTSCREEN -> GLFW_KEY_PRINT_SCREEN;
            default -> GLFW_KEY_UNKNOWN;
        };
    }
}
