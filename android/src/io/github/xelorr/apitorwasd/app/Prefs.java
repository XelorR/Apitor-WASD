// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.content.Context;
import android.content.SharedPreferences;

import io.github.xelorr.apitorwasd.core.Settings;

/** Настройки пульта (флаги apitor_remote.py) в SharedPreferences. */
final class Prefs {
    private Prefs() {}

    static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("apitor", Context.MODE_PRIVATE);
    }

    private static double d(SharedPreferences p, String k, double def) {
        try {
            return Double.parseDouble(p.getString(k, String.valueOf(def)));
        } catch (RuntimeException e) {
            return def;
        }
    }

    static Settings load(Context c) {
        SharedPreferences p = sp(c);
        Settings s = new Settings();
        s.product = p.getString("product", s.product);
        s.address = p.getString("address", s.address);
        s.speed = p.getInt("speed", s.speed);
        s.holdTimeout = d(p, "hold_timeout", s.holdTimeout);
        s.cruise = p.getBoolean("cruise", s.cruise);
        s.simulate = p.getBoolean("simulate", s.simulate);
        s.useCache = p.getBoolean("use_cache", s.useCache);
        s.scanTimeout = d(p, "scan_timeout", s.scanTimeout);
        s.leftMotor = p.getInt("left_motor", s.leftMotor);
        s.rightMotor = p.getInt("right_motor", s.rightMotor);
        s.flipLeft = p.getBoolean("flip_left", s.flipLeft);
        s.flipRight = p.getBoolean("flip_right", s.flipRight);
        s.lang = p.getString("lang", defaultLang());
        s.stepTime = d(p, "step_time", s.stepTime);
        s.turnTime = d(p, "turn_time", s.turnTime);
        s.pauseTime = d(p, "pause_time", s.pauseTime);
        s.blinkTime = d(p, "blink_time", s.blinkTime);
        s.maxSteps = p.getInt("max_steps", s.maxSteps);
        s.journal = p.getBoolean("journal", s.journal);
        s.autosave = p.getBoolean("autosave", s.autosave);
        s.keyState = p.getBoolean("key_state", s.keyState);
        s.verbose = p.getBoolean("verbose", s.verbose);
        return s;
    }

    static void save(Context c, Settings s) {
        sp(c).edit()
                .putString("product", s.product)
                .putString("address", s.address)
                .putInt("speed", s.speed)
                .putString("hold_timeout", String.valueOf(s.holdTimeout))
                .putBoolean("cruise", s.cruise)
                .putBoolean("simulate", s.simulate)
                .putBoolean("use_cache", s.useCache)
                .putString("scan_timeout", String.valueOf(s.scanTimeout))
                .putInt("left_motor", s.leftMotor)
                .putInt("right_motor", s.rightMotor)
                .putBoolean("flip_left", s.flipLeft)
                .putBoolean("flip_right", s.flipRight)
                .putString("lang", s.lang)
                .putString("step_time", String.valueOf(s.stepTime))
                .putString("turn_time", String.valueOf(s.turnTime))
                .putString("pause_time", String.valueOf(s.pauseTime))
                .putString("blink_time", String.valueOf(s.blinkTime))
                .putInt("max_steps", s.maxSteps)
                .putBoolean("journal", s.journal)
                .putBoolean("autosave", s.autosave)
                .putBoolean("key_state", s.keyState)
                .putBoolean("verbose", s.verbose)
                .apply();
    }

    /** Сенсорное управление при подключённой клавиатуре: показывать всегда? */
    static boolean touchWithKeyboard(Context c) {
        return sp(c).getBoolean("touch_with_keyboard", false);
    }

    static void setTouchWithKeyboard(Context c, boolean v) {
        sp(c).edit().putBoolean("touch_with_keyboard", v).apply();
    }

    private static String defaultLang() {
        String l = java.util.Locale.getDefault().getLanguage();
        return "ru".equals(l) || "uk".equals(l) || "be".equals(l) || "kk".equals(l) ? "ru" : "en";
    }
}
