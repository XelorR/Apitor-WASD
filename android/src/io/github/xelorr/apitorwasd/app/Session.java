// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import io.github.xelorr.apitorwasd.core.Remote;
import io.github.xelorr.apitorwasd.core.Settings;

/**
 * Живёт дольше экрана: пульт (Remote), лог и связь с текущей Activity.
 * Поворот экрана и подключение клавиатуры пульт не перезапускают.
 */
final class Session implements Remote.Listener {
    interface Ui {
        void onLog();

        void onChanged();

        void onOpenEditor(String text);

        void onQuit();
    }

    static final int LOG_LIMIT = 600;

    private static Session instance;

    final Context app;
    final Handler main = new Handler(Looper.getMainLooper());
    final List<String[]> log = new ArrayList<String[]>();
    Remote remote;
    Ui ui;
    private boolean changedPosted, logPosted;
    String pendingEditorText;

    static synchronized Session get(Context c) {
        if (instance == null) instance = new Session(c.getApplicationContext());
        return instance;
    }

    private Session(Context app) {
        this.app = app;
    }

    File programDir() {
        File d = app.getExternalFilesDir("programs");
        if (d == null) d = new File(app.getFilesDir(), "programs");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** Пример программ из репозитория (assets/programs) — один раз при первом запуске. */
    void installExamples() {
        if (Prefs.sp(app).getBoolean("examples_installed", false)) return;
        File dir = programDir();
        AssetManager am = app.getAssets();
        try {
            String[] names = am.list("programs");
            if (names != null) {
                for (String name : names) {
                    File target = new File(dir, name);
                    if (target.exists()) continue;
                    InputStream in = am.open("programs/" + name);
                    OutputStream out = new FileOutputStream(target);
                    try {
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    } finally {
                        in.close();
                        out.close();
                    }
                }
            }
        } catch (IOException ignored) {
        }
        Prefs.sp(app).edit().putBoolean("examples_installed", true).apply();
    }

    /** Запустить пульт с текущими настройками (или перезапустить после их смены). */
    void start() {
        Remote old = remote;
        Settings s = Prefs.load(app);
        remote = new Remote(s, new BleTransport(app), programDir(), app.getFilesDir(), this);
        if (old != null) {
            synchronized (log) {
                log.add(new String[]{"info", "—"});
            }
            old.shutdown();
        }
        remote.start();
    }

    // -- Remote.Listener (любые потоки)
    @Override public void log(String tag, String text) {
        synchronized (log) {
            log.add(new String[]{tag, text});
            if (log.size() > LOG_LIMIT) log.subList(0, log.size() - LOG_LIMIT).clear();
            if (logPosted) return;
            logPosted = true;
        }
        main.post(new Runnable() {
            @Override public void run() {
                synchronized (log) {
                    logPosted = false;
                }
                if (ui != null) ui.onLog();
            }
        });
    }

    @Override public void changed() {
        synchronized (this) {
            if (changedPosted) return;
            changedPosted = true;
        }
        main.post(new Runnable() {
            @Override public void run() {
                synchronized (Session.this) {
                    changedPosted = false;
                }
                if (ui != null) ui.onChanged();
            }
        });
    }

    @Override public void openEditor(final String text) {
        main.post(new Runnable() {
            @Override public void run() {
                pendingEditorText = text;
                if (ui != null) ui.onOpenEditor(text);
            }
        });
    }

    @Override public void quit() {
        final Remote which = remote;
        main.post(new Runnable() {
            @Override public void run() {
                // Ctrl+C у старого пульта (смена настроек) приложение не закрывает
                if (ui != null && which != null && which == remote && which.snapshot().closed) ui.onQuit();
            }
        });
    }

    List<String[]> logCopy() {
        synchronized (log) {
            return new ArrayList<String[]>(log);
        }
    }
}
