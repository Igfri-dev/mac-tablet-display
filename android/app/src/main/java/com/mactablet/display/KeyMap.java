package com.mactablet.display;

import android.view.KeyEvent;

final class KeyMap {
    private static final int[] LETTERS = {0, 11, 8, 2, 14, 3, 5, 4, 34, 38, 40, 37, 46, 45, 31, 35,
        12, 15, 1, 17, 32, 9, 13, 7, 16, 6};
    private static final int[] NUMBERS = {29, 18, 19, 20, 21, 23, 22, 26, 28, 25};
    private static final int[] FUNCTION_KEYS = {122, 120, 99, 118, 96, 97, 98, 100, 101, 109, 103, 111};
    private KeyMap() {}

    static int macCode(int key) {
        if (key >= KeyEvent.KEYCODE_A && key <= KeyEvent.KEYCODE_Z) {
            return LETTERS[key - KeyEvent.KEYCODE_A];
        }
        if (key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) {
            return NUMBERS[key - KeyEvent.KEYCODE_0];
        }
        if (key >= KeyEvent.KEYCODE_F1 && key <= KeyEvent.KEYCODE_F12) {
            return FUNCTION_KEYS[key - KeyEvent.KEYCODE_F1];
        }
        return switch (key) {
            case KeyEvent.KEYCODE_ENTER -> 36;
            case KeyEvent.KEYCODE_TAB -> 48;
            case KeyEvent.KEYCODE_SPACE -> 49;
            case KeyEvent.KEYCODE_DEL -> 51;
            case KeyEvent.KEYCODE_ESCAPE -> 53;
            case KeyEvent.KEYCODE_FORWARD_DEL -> 117;
            case KeyEvent.KEYCODE_DPAD_LEFT -> 123;
            case KeyEvent.KEYCODE_DPAD_RIGHT -> 124;
            case KeyEvent.KEYCODE_DPAD_DOWN -> 125;
            case KeyEvent.KEYCODE_DPAD_UP -> 126;
            case KeyEvent.KEYCODE_MOVE_HOME -> 115;
            case KeyEvent.KEYCODE_MOVE_END -> 119;
            case KeyEvent.KEYCODE_PAGE_UP -> 116;
            case KeyEvent.KEYCODE_PAGE_DOWN -> 121;
            case KeyEvent.KEYCODE_MINUS -> 27;
            case KeyEvent.KEYCODE_EQUALS -> 24;
            case KeyEvent.KEYCODE_LEFT_BRACKET -> 33;
            case KeyEvent.KEYCODE_RIGHT_BRACKET -> 30;
            case KeyEvent.KEYCODE_BACKSLASH -> 42;
            case KeyEvent.KEYCODE_SEMICOLON -> 41;
            case KeyEvent.KEYCODE_APOSTROPHE -> 39;
            case KeyEvent.KEYCODE_GRAVE -> 50;
            case KeyEvent.KEYCODE_COMMA -> 43;
            case KeyEvent.KEYCODE_PERIOD -> 47;
            case KeyEvent.KEYCODE_SLASH -> 44;
            case KeyEvent.KEYCODE_SHIFT_LEFT -> 56;
            case KeyEvent.KEYCODE_SHIFT_RIGHT -> 60;
            case KeyEvent.KEYCODE_ALT_LEFT -> 58;
            case KeyEvent.KEYCODE_ALT_RIGHT -> 61;
            case KeyEvent.KEYCODE_CTRL_LEFT -> 59;
            case KeyEvent.KEYCODE_CTRL_RIGHT -> 62;
            case KeyEvent.KEYCODE_META_LEFT -> 55;
            case KeyEvent.KEYCODE_META_RIGHT -> 54;
            case KeyEvent.KEYCODE_CAPS_LOCK -> 57;
            default -> -1;
        };
    }

    static int modifiers(KeyEvent event) {
        return (event.isShiftPressed() ? 1 : 0) | (event.isAltPressed() ? 2 : 0)
                | (event.isCtrlPressed() ? 4 : 0) | (event.isMetaPressed() ? 8 : 0);
    }
}
