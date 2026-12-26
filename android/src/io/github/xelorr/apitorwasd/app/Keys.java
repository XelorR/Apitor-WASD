// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import java.util.HashSet;
import java.util.Set;

import io.github.xelorr.apitorwasd.core.Remote;

/**
 * Внешняя клавиатура → те же события, что у пульта на компьютере:
 * символ клавиши (как читает терминал, вместе с автоповтором) и реальное
 * нажатие/отпускание WASD, стрелок и Shift (как evdev/WinAPI key-state).
 * Привязка key-state — к физическим клавишам: раскладка не важна.
 */
final class Keys {
    private final Set<String> held = new HashSet<String>();
    private final Set<Integer> consumed = new HashSet<Integer>();

    /** Код клавиши → действие key-state или null. */
    static String stateAction(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_W: case KeyEvent.KEYCODE_DPAD_UP: return "fwd";
            case KeyEvent.KEYCODE_S: case KeyEvent.KEYCODE_DPAD_DOWN: return "back";
            case KeyEvent.KEYCODE_A: case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_D: case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_SHIFT_LEFT: return "boost";
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return "boost-r";
            default: return null;
        }
    }

    private static boolean systemKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_UP: case KeyEvent.KEYCODE_VOLUME_DOWN: case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER: case KeyEvent.KEYCODE_HOME: case KeyEvent.KEYCODE_APP_SWITCH:
            case KeyEvent.KEYCODE_CAMERA: case KeyEvent.KEYCODE_SEARCH: case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_MEDIA_NEXT: case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_BRIGHTNESS_DOWN: case KeyEvent.KEYCODE_BRIGHTNESS_UP:
            case KeyEvent.KEYCODE_META_LEFT: case KeyEvent.KEYCODE_META_RIGHT:
            case KeyEvent.KEYCODE_LANGUAGE_SWITCH: case KeyEvent.KEYCODE_SYSRQ:
                return true;
            default:
                return false;
        }
    }

    /** Токен символа (как его выдал бы терминал) или null. */
    static String token(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: case KeyEvent.KEYCODE_DPAD_CENTER:
                return e.isShiftPressed() ? "s-enter" : "enter";
            case KeyEvent.KEYCODE_ESCAPE: return "esc";
            case KeyEvent.KEYCODE_DEL: return "backspace";
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_SPACE: return " ";
            default: break;
        }
        if (e.isCtrlPressed()) {
            return code == KeyEvent.KEYCODE_C ? "\u0003" : null;   // Ctrl+C — выход
        }
        int ch = e.getUnicodeChar(e.getMetaState());
        if (ch == 0 || (ch & KeyCharacterMap.COMBINING_ACCENT) != 0) return null;
        if (Character.isISOControl(ch)) return null;
        return new String(Character.toChars(ch));
    }

    /** true — событие съедено пультом. */
    boolean dispatch(KeyEvent e, Remote remote) {
        int code = e.getKeyCode();
        if (systemKey(code) || e.isMetaPressed()) return false;
        // Esc на некоторых клавиатурах приходит как BACK со скан-кодом KEY_ESC
        if (code == KeyEvent.KEYCODE_BACK && e.getScanCode() != 1) return false;
        if (code == KeyEvent.KEYCODE_BACK) code = KeyEvent.KEYCODE_ESCAPE;
        String state = stateAction(code);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (state != null && e.getRepeatCount() == 0 && held.add(state)) {
                remote.keyState(state.startsWith("boost") ? "boost" : state, true);
            }
            String tok = code == KeyEvent.KEYCODE_ESCAPE ? "esc" : token(e);
            if (tok != null) remote.key(tok);
            boolean eat = tok != null || state != null || KeyEvent.isModifierKey(code)
                    || code == KeyEvent.KEYCODE_TAB || code == KeyEvent.KEYCODE_FORWARD_DEL
                    || code == KeyEvent.KEYCODE_CAPS_LOCK;
            if (eat) consumed.add(code);
            return eat;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) {
            if (state != null && held.remove(state)) {
                remote.keyState(state.startsWith("boost") ? "boost" : state, false);
            }
            return consumed.remove(code) || state != null;
        }
        return false;
    }

    /** Окно потеряло фокус: отпустить всё зажатое, чтобы робот не уехал сам. */
    void releaseAll(Remote remote) {
        for (String s : held) remote.keyState(s.startsWith("boost") ? "boost" : s, false);
        held.clear();
        consumed.clear();
    }
}
