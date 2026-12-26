// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import io.github.xelorr.apitorwasd.core.Protocol;
import io.github.xelorr.apitorwasd.core.Remote;

import static io.github.xelorr.apitorwasd.core.Tr.tr;

/**
 * Пульт на телефоне. Главное управление — внешняя клавиатура (те же клавиши,
 * что на компьютере); без неё — джойстик, WASD и экранные клавиши, которые
 * посылают пульту ровно те же нажатия.
 */
public final class MainActivity extends Activity implements Session.Ui, TouchKey.Sink {
    private static final int REQ_PERMS = 1, REQ_BT = 2, REQ_IMPORT = 3;

    private Session session;
    private final Keys keys = new Keys();
    private final Handler h = new Handler(Looper.getMainLooper());
    private float dp;

    private TextView statusView, hintView, programTitle, programLine, promptTitle;
    private ProgressBar progress;
    private LinearLayout programPanel, promptPanel;
    private FlowLayout promptButtons, keyStrip;
    private ListView logList;
    private LogAdapter logAdapter;
    private JoystickView joystick;
    private View controls;
    private TextView toggleTouch;
    private String stripSignature = "";
    private String promptSignature = "";
    private long lastBack;
    private boolean stickyBottom = true;
    private boolean builtTouch;
    private Remote builtFor;
    private final List<TouchKey> touchKeys = new ArrayList<TouchKey>();

    // ================================================================ жизненный цикл
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        session = Session.get(this);
        if (session.remote == null || session.remote.snapshot().closed) {
            session.installExamples();
            session.start();
        }
        logAdapter = new LogAdapter();
        build();
        if (!Prefs.sp(this).getBoolean("perms_asked", false) || !Perms.bluetoothGranted(this)) {
            Prefs.sp(this).edit().putBoolean("perms_asked", true).apply();
            if (Perms.missing(this).length > 0) {
                Perms.request(this, REQ_PERMS);
            } else {
                askBluetoothOn();
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        session.ui = this;
        if (builtTouch != touchVisible() || builtFor != session.remote) {
            build();   // после настроек: другая раскладка экрана или новый пульт
        }
        onLog();
        onChanged();
        Remote.Status s = session.remote.snapshot();
        if (s.externalEditor && !EditorActivity.open) onOpenEditor(session.pendingEditorText);
    }

    @Override protected void onPause() {
        releaseAll();
        super.onPause();
    }

    @Override protected void onStop() {
        final Remote r = session.remote;
        new Thread(new Runnable() {
            @Override public void run() {
                r.autosaveDraft();
            }
        }).start();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (session.ui == this) session.ui = null;
        if (isFinishing() && !session.remote.snapshot().closed) session.remote.shutdown();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) releaseAll();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        releaseAll();
        build();   // поворот или клавиатура: пульт живёт дальше, меняется только раскладка экрана
        onLog();
        onChanged();
    }

    private void releaseAll() {
        Remote r = session.remote;
        keys.releaseAll(r);
        if (joystick != null) joystick.reset();
        for (TouchKey k : touchKeys) k.release();
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == REQ_PERMS) {
            if (!Perms.bluetoothGranted(this)) {
                session.log("warn", tr("без разрешения на Bluetooth робот не найдётся — разрешите его в настройках Android",
                        "without the Bluetooth permission the robot cannot be found — allow it in the Android settings"));
            } else {
                askBluetoothOn();
            }
        }
    }

    private void askBluetoothOn() {
        if (Prefs.load(this).simulate) return;
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter a = bm == null ? null : bm.getAdapter();
            if (a != null && !a.isEnabled()) {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT);
            }
        } catch (SecurityException ignored) {
        }
        if (Build.VERSION.SDK_INT < 31 && !Perms.locationOn(this)) {
            session.log("warn", tr("на Android до 12 поиск Bluetooth работает только с включённой геолокацией",
                    "on Android before 12 Bluetooth scanning works only with location turned on"));
        }
    }

    // ================================================================ клавиатура
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getRepeatCount() == 0 && Prefs.sp(this).getBoolean("verbose", false)) {
            session.log("dbg", (e.getAction() == KeyEvent.ACTION_DOWN ? "down " : "up ")
                    + KeyEvent.keyCodeToString(e.getKeyCode()) + " scan=" + e.getScanCode()
                    + " held=" + (e.getEventTime() - e.getDownTime()) + "ms dev=" + e.getDeviceId());
        }
        if (keys.dispatch(e, session.remote)) return true;
        return super.dispatchKeyEvent(e);
    }

    @Override public void onBackPressed() {
        Remote.Status s = session.remote.snapshot();
        if (!"remote".equals(s.mode) || s.prompt != null || s.recording) {
            session.remote.key("esc");   // как Esc: назад в пульт / отмена / стоп записи
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBack < 2000) {
            session.remote.key("\u0003");
            return;
        }
        lastBack = now;
        Toast.makeText(this, tr("ещё раз «Назад» — выход (как Ctrl+C)", "press Back again to quit (like Ctrl+C)"),
                Toast.LENGTH_SHORT).show();
    }

    // -- TouchKey.Sink
    @Override public void token(String token) {
        session.remote.key(token);
    }

    @Override public void state(String action, boolean pressed) {
        session.remote.keyState(action, pressed);
    }

    // ================================================================ Session.Ui
    @Override public void onLog() {
        if (logAdapter == null) return;
        logAdapter.items = session.logCopy();
        logAdapter.notifyDataSetChanged();
        if (stickyBottom && logList != null) logList.setSelection(logAdapter.getCount() - 1);
    }

    @Override public void onChanged() {
        if (statusView == null) return;
        Remote.Status s = session.remote.snapshot();
        renderStatus(s);
        renderProgram(s);
        renderPrompt(s);
        renderStrip(s);
    }

    @Override public void onOpenEditor(String text) {
        if (EditorActivity.open) return;
        releaseAll();
        Intent i = new Intent(this, EditorActivity.class);
        i.putExtra("text", text == null ? "" : text);
        startActivity(i);
    }

    @Override public void onQuit() {
        finish();
    }

    // ================================================================ экран
    private int px(float v) {
        return (int) (v * dp + 0.5f);
    }

    private boolean hardKeyboard() {
        Configuration c = getResources().getConfiguration();
        return c.keyboard == Configuration.KEYBOARD_QWERTY
                && c.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO;
    }

    private boolean touchVisible() {
        return !hardKeyboard() || Prefs.touchWithKeyboard(this);
    }

    private TextView text(float sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setFocusable(false);
        return t;
    }

    private TextView iconButton(String label, View.OnClickListener l) {
        TextView b = text(18, 0xFFE8E6EE);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setPadding(px(10), px(4), px(10), px(4));
        b.setMinWidth(px(44));
        b.setMinHeight(px(40));
        b.setOnClickListener(l);
        b.setFocusable(false);
        return b;
    }

    private void build() {
        touchKeys.clear();
        stripSignature = "";
        promptSignature = "";
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        boolean touch = touchVisible();
        builtTouch = touch;
        builtFor = session.remote;

        // -- верх: статус и кнопки
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        statusView = text(13, 0xFFE8E6EE);
        statusView.setPadding(px(8), px(4), px(4), px(4));
        top.addView(statusView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        toggleTouch = iconButton(touch ? "⌨" : "🎮", new View.OnClickListener() {
            @Override public void onClick(View v) {
                Prefs.setTouchWithKeyboard(MainActivity.this, !Prefs.touchWithKeyboard(MainActivity.this));
                build();
                onLog();
                onChanged();
            }
        });
        toggleTouch.setVisibility(hardKeyboard() ? View.VISIBLE : View.GONE);
        top.addView(toggleTouch);
        top.addView(iconButton("📂", new View.OnClickListener() {
            @Override public void onClick(View v) {
                filesMenu(v);
            }
        }));
        top.addView(iconButton("⚙", new View.OnClickListener() {
            @Override public void onClick(View v) {
                releaseAll();
                startActivity(new Intent(MainActivity.this, SettingsActivity.class));
            }
        }));

        hintView = text(11, 0xFF9AA3B2);
        hintView.setPadding(px(8), 0, px(8), px(4));
        hintView.setMaxLines(3);

        // -- программа / прогон
        programPanel = new LinearLayout(this);
        programPanel.setOrientation(LinearLayout.VERTICAL);
        programPanel.setPadding(px(8), px(6), px(8), px(6));
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(0xFF1A1E26);
        pbg.setCornerRadius(px(8));
        pbg.setStroke(px(1), 0xFF2D3442);
        programPanel.setBackground(pbg);
        programTitle = text(10, 0xFF9A8CCB);
        programTitle.setTypeface(Typeface.DEFAULT_BOLD);
        programLine = text(14, 0xFFFFFFFF);
        programLine.setTypeface(Typeface.MONOSPACE);
        programLine.setMaxLines(4);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        programPanel.addView(programTitle);
        programPanel.addView(programLine);
        programPanel.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(8)));

        // -- приглашение (имя файла / номер / y-n)
        promptPanel = new LinearLayout(this);
        promptPanel.setOrientation(LinearLayout.VERTICAL);
        promptPanel.setPadding(px(8), px(6), px(8), px(6));
        GradientDrawable qbg = new GradientDrawable();
        qbg.setColor(0xFF2A2416);
        qbg.setCornerRadius(px(8));
        qbg.setStroke(px(1), 0xFFD9A462);
        promptPanel.setBackground(qbg);
        promptTitle = text(14, 0xFFFFE2B0);
        promptTitle.setTypeface(Typeface.MONOSPACE);
        promptButtons = new FlowLayout(this);
        promptButtons.setPadding(0, px(6), 0, 0);
        promptPanel.addView(promptTitle);
        promptPanel.addView(promptButtons);

        // -- лог
        logList = new ListView(this);
        logList.setAdapter(logAdapter);
        logList.setDivider(null);
        logList.setFocusable(false);
        logList.setItemsCanFocus(false);
        logList.setStackFromBottom(true);
        logList.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int st) {
            }

            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                stickyBottom = first + visible >= total - 1;
            }
        });
        GradientDrawable lbg = new GradientDrawable();
        lbg.setColor(0xFF0E1015);
        lbg.setCornerRadius(px(8));
        logList.setBackground(lbg);
        logList.setPadding(px(6), px(4), px(6), px(4));
        logList.setClipToPadding(false);

        // -- сенсорное управление
        joystick = new JoystickView(this);
        joystick.setListener(new JoystickView.Listener() {
            @Override public void onDirection(String from, String to) {
                onJoystick(from, to);
            }
        });
        LinearLayout wasd = wasdCluster();
        keyStrip = new FlowLayout(this);
        keyStrip.setPadding(px(4), px(4), px(4), px(4));
        ScrollView stripScroll = new ScrollView(this);
        stripScroll.setFocusable(false);
        stripScroll.addView(keyStrip);

        LinearLayout root = new LinearLayout(this);
        root.setBackgroundColor(0xFF121418);
        root.setPadding(px(6), px(6), px(6), px(6));
        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.addView(top);
        center.addView(hintView);
        LinearLayout.LayoutParams gapLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        gapLp.bottomMargin = px(6);
        center.addView(programPanel, gapLp);
        LinearLayout.LayoutParams promptLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        promptLp.bottomMargin = px(6);
        center.addView(promptPanel, promptLp);
        center.addView(logList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        if (landscape) {
            root.setOrientation(LinearLayout.HORIZONTAL);
            if (touch) {
                LinearLayout left = new LinearLayout(this);
                left.setOrientation(LinearLayout.VERTICAL);
                left.setGravity(Gravity.CENTER);
                left.addView(joystick, new LinearLayout.LayoutParams(px(190), px(190)));
                root.addView(left, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
            root.addView(center, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            if (touch) {
                LinearLayout right = new LinearLayout(this);
                right.setOrientation(LinearLayout.VERTICAL);
                right.setPadding(px(6), 0, 0, 0);
                right.addView(wasd);
                right.addView(stripScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
                root.addView(right, new LinearLayout.LayoutParams(px(260), ViewGroup.LayoutParams.MATCH_PARENT));
            }
            controls = null;
        } else {
            root.setOrientation(LinearLayout.VERTICAL);
            root.addView(center, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            if (touch) {
                LinearLayout bottom = new LinearLayout(this);
                bottom.setOrientation(LinearLayout.VERTICAL);
                LinearLayout pads = new LinearLayout(this);
                pads.setOrientation(LinearLayout.HORIZONTAL);
                pads.setGravity(Gravity.CENTER_VERTICAL);
                pads.addView(joystick, new LinearLayout.LayoutParams(0, px(170), 1));
                LinearLayout wrap = new LinearLayout(this);
                wrap.setGravity(Gravity.CENTER);
                wrap.addView(wasd);
                pads.addView(wrap, new LinearLayout.LayoutParams(0, px(170), 1));
                bottom.addView(pads);
                bottom.addView(stripScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(150)));
                root.addView(bottom, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
                controls = bottom;
            }
        }
        setContentView(root);
    }

    private LinearLayout wasdCluster() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        LinearLayout row1 = new LinearLayout(this);
        row1.setGravity(Gravity.CENTER);
        LinearLayout row2 = new LinearLayout(this);
        row2.setGravity(Gravity.CENTER);
        row1.addView(bigKey("W", "▲", "w", "fwd"));
        row2.addView(bigKey("A", "◀", "a", "left"));
        row2.addView(bigKey("S", "▼", "s", "back"));
        row2.addView(bigKey("D", "▶", "d", "right"));
        box.addView(row1);
        box.addView(row2);
        return box;
    }

    private TouchKey bigKey(String cap, String label, String token, String state) {
        TouchKey k = new TouchKey(this, cap, label, token, state, true, this);
        k.setCapSize(22);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(66), px(66));
        lp.setMargins(px(3), px(3), px(3), px(3));
        k.setLayoutParams(lp);
        touchKeys.add(k);
        return k;
    }

    // -- джойстик = зажатая стрелка
    private final Runnable joyRepeat = new Runnable() {
        @Override public void run() {
            String d = joystick == null ? null : joystick.direction();
            if (d == null) return;
            Remote.Status s = session.remote.snapshot();
            if (!s.keyState && "remote".equals(s.mode)) {
                session.remote.key(arrow(d));   // без key-state — автоповтор, как у ОС
                h.postDelayed(this, TouchKey.REPEAT_RATE);
            }
        }
    };

    private static String arrow(String dir) {
        if ("fwd".equals(dir)) return "up";
        if ("back".equals(dir)) return "down";
        return dir;
    }

    private void onJoystick(String from, String to) {
        Remote r = session.remote;
        h.removeCallbacks(joyRepeat);
        if (from != null) r.keyState(from, false);
        if (to != null) {
            r.keyState(to, true);
            r.key(arrow(to));
            h.postDelayed(joyRepeat, TouchKey.REPEAT_DELAY);
        }
    }

    // -- экранные клавиши по режиму
    private static final class K {
        final String cap, ru, en, token, state;
        final int color;

        K(String cap, String ru, String en, String token) {
            this(cap, ru, en, token, null, 0);
        }

        K(String cap, String ru, String en, String token, String state, int color) {
            this.cap = cap;
            this.ru = ru;
            this.en = en;
            this.token = token;
            this.state = state;
            this.color = color;
        }
    }

    private List<K> stripKeys(Remote.Status s) {
        List<K> k = new ArrayList<K>();
        String mode = s.mode;
        if ("run".equals(mode)) {
            k.add(new K("␣", s.paused ? "дальше" : "пауза", s.paused ? "resume" : "pause", " "));
            if (s.paused) {
                k.add(new K("⏎", "с места", "from here", "enter"));
                k.add(new K("⇧⏎", "с места без пауз", "here, no pauses", "s-enter"));
                k.add(new K("r", "обратно", "back", "r"));
                k.add(new K("R", "обратно без пауз", "back, no pauses", "R"));
                k.add(new K("t", "развёрнут", "turned", "t"));
                k.add(new K("T", "развёрнут без пауз", "turned, no pauses", "T"));
            }
            k.add(new K("Esc", "прервать", "abort", "esc"));
            k.add(new K("p", "в редактор", "to editor", "p"));
            k.add(new K("Q", "отключить", "disconnect", "Q"));
            k.add(new K("h", "справка", "help", "h"));
            return k;
        }
        if ("editor".equals(mode) || "once".equals(mode)) {
            boolean once = "once".equals(mode);
            k.add(new K("⏎", "пуск", "run", "enter"));
            k.add(new K("⇧⏎", "без пауз", "no pauses", "s-enter"));
            k.add(new K("␣", "пауза", "pause", " "));
            k.add(new K("c", "цвет", "color", "c"));
            k.add(new K("b", "мигнуть", "blink", "b"));
            for (int i = 1; i <= 9; i++) k.add(new K(String.valueOf(i), "", "", String.valueOf(i)));
            k.add(new K("0", "", "", "0"));
            k.add(new K("[", "скор −", "speed −", "["));
            k.add(new K("]", "скор +", "speed +", "]"));
            k.add(new K("*", "повтор", "repeat", "*"));
            k.add(new K("⌫", "убрать", "delete", "backspace"));
            k.add(new K("x", "очистить", "clear", "x"));
            k.add(new K("r", "обратно", "back", "r"));
            k.add(new K("R", "без пауз", "no pauses", "R"));
            k.add(new K("t", "развёрнут", "turned", "t"));
            k.add(new K("T", "без пауз", "no pauses", "T"));
            if (!once) {
                k.add(new K("e", "текстом", "as text", "e"));
                k.add(new K("f", "сохранить", "save", "f"));
            }
            k.add(new K("g", "загрузить", "load", "g"));
            if (once) {
                k.add(new K("p", "программа", "program", "p"));
                k.add(new K("o", "в пульт", "remote", "o"));
            } else {
                k.add(new K("o", "разово", "one-time", "o"));
            }
            k.add(new K("Esc", "в пульт", "remote", "esc"));
            k.add(new K("h", "справка", "help", "h"));
            return k;
        }
        if (s.recording) {
            k.add(new K("n", "стоп записи", "stop rec", "n"));
            k.add(new K("Esc", "стоп записи", "stop rec", "esc"));
        }
        k.add(new K(s.connected ? "Q" : "q", s.connected ? "отключить" : "подключить",
                s.connected ? "disconnect" : "connect", s.connected ? "Q" : "q"));
        k.add(new K("␣", "стоп", "stop", " "));
        k.add(new K("⏎", "пуск", "run", "enter"));
        k.add(new K("⇧⏎", "без пауз", "no pauses", "s-enter"));
        k.add(new K("⇧", "буст", "boost", null, "boost", 0));
        k.add(new K("[", "скор −", "speed −", "["));
        k.add(new K("]", "скор +", "speed +", "]"));
        k.add(new K(s.latched ? "j" : "k", s.latched ? "удержание" : "круиз", s.latched ? "hold" : "cruise",
                s.latched ? "j" : "k"));
        if (!s.recording) k.add(new K("m", "макрос", "macro", "m"));
        k.add(new K("p", "программа", "program", "p"));
        k.add(new K("o", "разово", "one-time", "o"));
        k.add(new K("r", "обратно", "back", "r"));
        k.add(new K("R", "без пауз", "no pauses", "R"));
        k.add(new K("t", "развёрнут", "turned", "t"));
        k.add(new K("T", "без пауз", "no pauses", "T"));
        k.add(new K("f", "сохранить", "save", "f"));
        k.add(new K("g", "загрузить", "load", "g"));
        k.add(new K("x", "очистить", "clear", "x"));
        k.add(new K("e", "текстом", "as text", "e"));
        k.add(new K("0", "выкл", "off", "0", null, Protocol.screenColor(0)));
        for (int i = 1; i <= 8; i++) k.add(new K(String.valueOf(i), "", "", String.valueOf(i), null, Protocol.screenColor(i)));
        k.add(new K("b", "мигнуть", "blink", "b"));
        k.add(new K("v", "мотор 3 ▶", "motor 3 ▶", "v"));
        k.add(new K("V", "мотор 3 ◀", "motor 3 ◀", "V"));
        k.add(new K("y", "тест", "test", "y"));
        k.add(new K("i", "моторы", "motors", "i"));
        k.add(new K("h", "справка", "help", "h"));
        return k;
    }

    private void renderStrip(Remote.Status s) {
        if (keyStrip == null) return;
        List<K> list = stripKeys(s);
        StringBuilder sig = new StringBuilder(io.github.xelorr.apitorwasd.core.Tr.lang);
        for (K k : list) sig.append(k.cap).append('|').append(k.ru).append(';');
        if (sig.toString().equals(stripSignature)) return;
        stripSignature = sig.toString();
        for (int i = keyStrip.getChildCount() - 1; i >= 0; i--) {
            View v = keyStrip.getChildAt(i);
            if (v instanceof TouchKey) {
                ((TouchKey) v).release();
                touchKeys.remove(v);
            }
        }
        keyStrip.removeAllViews();
        for (K k : list) {
            boolean repeat = "backspace".equals(k.token);
            TouchKey t = new TouchKey(this, k.cap, tr(k.ru, k.en), k.token, k.state, repeat, this);
            if (k.color != 0) {
                t.setCapColor(k.color == 0xFF555B66 ? 0xFFB0B6C2 : k.color);
            }
            if (k.state != null) t.setColors(0xFF2A2440, 0xFF5F4BA0);
            keyStrip.addView(t);
            touchKeys.add(t);
        }
    }

    // -- статус и панели
    private void renderStatus(Remote.Status s) {
        SpannableStringBuilder b = new SpannableStringBuilder();
        int dotColor = s.connected ? 0xFF6FAE8E : (s.connecting ? 0xFFD9A462 : 0xFF6B6B6B);
        append(b, "● ", dotColor);
        append(b, s.robotName + (s.sim ? " (sim)" : ""), 0xFFFFFFFF);
        append(b, " · " + (s.connected ? tr("подключено", "connected")
                : s.connecting ? tr("подключаюсь…", "connecting…") : tr("нет связи", "offline")), dotColor);
        append(b, " · " + tr("скорость ", "speed ") + s.speed + (s.boost ? tr(" (буст)", " (boost)") : ""), 0xFFE8E6EE);
        String modeName;
        if ("editor".equals(s.mode)) modeName = tr("программа", "program");
        else if ("once".equals(s.mode)) modeName = tr("разовая", "one-time");
        else if ("run".equals(s.mode)) modeName = s.paused ? tr("прогон — пауза", "run — paused") : tr("прогон", "run");
        else modeName = tr("пульт", "remote");
        append(b, " · " + modeName, 0xFF9A8CCB);
        append(b, " · " + (s.latched ? tr("круиз", "cruise") : tr("удержание", "hold")), 0xFFE8E6EE);
        append(b, " · " + tr("свет ", "light "), 0xFFE8E6EE);
        append(b, "■", Protocol.screenColor(s.led));
        if (s.m3 != null) append(b, tr(" · мотор 3", " · motor 3"), 0xFFE8E6EE);
        if (s.recording) append(b, "  ● REC " + s.recSteps, 0xFFE04B3C);
        if (s.lowPower) append(b, tr("  ⚠ батарея", "  ⚠ battery"), 0xFFD9A462);
        statusView.setText(b);
        hintView.setText(s.hint);
    }

    private static void append(SpannableStringBuilder b, String text, int color) {
        int start = b.length();
        b.append(text);
        b.setSpan(new ForegroundColorSpan(color), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void renderProgram(Remote.Status s) {
        progress.setVisibility(View.GONE);
        if ("run".equals(s.mode) && s.runTotal > 0) {
            String rep = s.runRepeat > 1 ? tr(" · повтор " + s.runRep + "/" + s.runRepeat, " · repeat " + s.runRep + "/" + s.runRepeat) : "";
            programTitle.setText((s.paused ? tr("ПАУЗА", "PAUSED") : tr("ПРОГОН", "RUNNING"))
                    + tr(" · шаг ", " · step ") + Math.max(1, s.runStep) + "/" + s.runTotal + rep
                    + " · " + io.github.xelorr.apitorwasd.core.Tr.fixed(s.runElapsed, 1) + " / "
                    + io.github.xelorr.apitorwasd.core.Tr.fixed(s.runPlanned, 1) + tr(" с", " s"));
            programLine.setText(s.runCurrent == null ? "…" : "▶ " + s.runCurrent);
            progress.setVisibility(View.VISIBLE);
            progress.setProgress((int) (s.runFraction * 1000));
            programPanel.setVisibility(View.VISIBLE);
            return;
        }
        if ("once".equals(s.mode)) {
            programTitle.setText(tr("РАЗОВАЯ ПРОГРАММА", "ONE-TIME PROGRAM"));
            programLine.setText(s.onceLine);
            programPanel.setVisibility(View.VISIBLE);
            return;
        }
        if ("editor".equals(s.mode)) {
            programTitle.setText(tr("ПРОГРАММА", "PROGRAM") + (s.programName != null ? " · " + s.programName : ""));
            programLine.setText(s.programLine);
            programPanel.setVisibility(View.VISIBLE);
            return;
        }
        if (!s.programEmpty) {
            programTitle.setText(tr("ПРОГРАММА (Enter — пуск)", "PROGRAM (Enter — run)")
                    + (s.programName != null ? " · " + s.programName : ""));
            programLine.setText(s.programLine);
            programPanel.setVisibility(View.VISIBLE);
        } else {
            programPanel.setVisibility(View.GONE);
        }
    }

    private void renderPrompt(Remote.Status s) {
        final Remote.Prompt p = s.prompt;
        if (p == null) {
            promptPanel.setVisibility(View.GONE);
            promptSignature = "";
            return;
        }
        promptPanel.setVisibility(View.VISIBLE);
        if ("save".equals(p.kind)) {
            promptTitle.setText("[save] " + p.title + ": " + p.text + "▏");
        } else if ("load".equals(p.kind)) {
            promptTitle.setText("[load] " + p.title + ": " + p.text + "▏");
        } else {
            promptTitle.setText("[save] " + p.title);
        }
        String sig = p.kind + "|" + (p.files == null ? 0 : p.files.size()) + "|" + p.title;
        if (sig.equals(promptSignature)) return;
        promptSignature = sig;
        promptButtons.removeAllViews();
        if ("save".equals(p.kind)) {
            promptButtons.addView(promptButton(tr("Сохранить (Enter)", "Save (Enter)"), "enter"));
            TextView name = promptButton(tr("Ввести имя…", "Type a name…"), null);
            name.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    askName(p.def);
                }
            });
            promptButtons.addView(name);
            promptButtons.addView(promptButton(tr("Отмена (Esc)", "Cancel (Esc)"), "esc"));
        } else if ("confirm".equals(p.kind)) {
            promptButtons.addView(promptButton(tr("Да (y)", "Yes (y)"), "y"));
            promptButtons.addView(promptButton(tr("Нет (n)", "No (n)"), "n"));
        } else if ("load".equals(p.kind) && p.files != null) {
            for (int i = 0; i < p.files.size(); i++) {
                final String number = String.valueOf(i + 1);
                TextView b = promptButton(number + ") " + p.files.get(i).getName(), null);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        session.remote.promptSubmit(number);
                    }
                });
                promptButtons.addView(b);
            }
            promptButtons.addView(promptButton(tr("Отмена (Esc)", "Cancel (Esc)"), "esc"));
        }
    }

    private TextView promptButton(String label, final String token) {
        TextView b = text(13, 0xFFFFFFFF);
        b.setText(label);
        b.setPadding(px(10), px(8), px(10), px(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF3A3020);
        bg.setCornerRadius(px(6));
        b.setBackground(bg);
        if (token != null) {
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    session.remote.key(token);
                }
            });
        }
        return b;
    }

    private void askName(String def) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(def);
        input.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle(tr("Имя файла", "File name"))
                .setView(input)
                .setPositiveButton(tr("Сохранить", "Save"), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        session.remote.promptSubmit(input.getText().toString());
                    }
                })
                .setNegativeButton(tr("Отмена", "Cancel"), null)
                .show();
    }

    // -- файлы: импорт и «поделиться»
    private void filesMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        m.getMenu().add(0, 1, 0, tr("Импортировать программу (.txt)…", "Import a program (.txt)…"));
        m.getMenu().add(0, 2, 0, tr("Поделиться программой…", "Share the program…"));
        m.getMenu().add(0, 3, 0, tr("Где лежат программы", "Where programs are stored"));
        m.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override public boolean onMenuItemClick(android.view.MenuItem item) {
                if (item.getItemId() == 1) {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/plain", "text/*", "application/octet-stream"});
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    try {
                        startActivityForResult(i, REQ_IMPORT);
                    } catch (RuntimeException e) {
                        session.log("err", String.valueOf(e.getMessage()));
                    }
                } else if (item.getItemId() == 2) {
                    Remote.Status s = session.remote.snapshot();
                    if (s.programEmpty) {
                        session.log("warn", tr("нечего отправлять — программа пуста", "nothing to share — the program is empty"));
                        return true;
                    }
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_TEXT, s.programText);
                    i.putExtra(Intent.EXTRA_SUBJECT, s.programName != null ? s.programName : "program.txt");
                    startActivity(Intent.createChooser(i, tr("Программа Apitor", "Apitor program")));
                } else {
                    session.log("info", tr("программы: ", "programs: ") + session.remote.programDir);
                }
                return true;
            }
        });
        m.show();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQ_IMPORT || result != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<Uri>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        for (Uri u : uris) importUri(u);
    }

    private void importUri(Uri uri) {
        String name = "program.txt";
        try {
            Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
                } finally {
                    c.close();
                }
            }
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) throw new java.io.IOException("no stream");
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0 && buf.size() < 1 << 20) buf.write(b, 0, n);
            } finally {
                in.close();
            }
            name = name.trim().replace("/", "_").replace("\\", "_");
            if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".txt")) name += ".txt";
            if (name.startsWith("_")) name = name.substring(1);
            File target = new File(session.remote.programDir, name);
            Remote.writeText(target, new String(buf.toByteArray(), "UTF-8"));
            session.log("load", tr("импортировано: " + name + " — g, чтобы загрузить", "imported: " + name + " — g to load it"));
        } catch (Exception e) {
            session.log("err", tr("не импортировать " + name + ": " + e.getMessage(), "cannot import " + name + ": " + e.getMessage()));
        }
    }

    // ================================================================ лог
    private final class LogAdapter extends BaseAdapter {
        List<String[]> items = new ArrayList<String[]>();

        @Override public int getCount() {
            return items.size();
        }

        @Override public Object getItem(int i) {
            return items.get(i);
        }

        @Override public long getItemId(int i) {
            return i;
        }

        @Override public View getView(int i, View v, ViewGroup parent) {
            TextView t = (TextView) v;
            if (t == null) {
                t = new TextView(MainActivity.this);
                t.setTypeface(Typeface.MONOSPACE);
                t.setTextSize(12);
                t.setTextColor(0xFFD7DAE0);
                t.setFocusable(false);
            }
            String[] e = items.get(i);
            SpannableStringBuilder b = new SpannableStringBuilder();
            if (e[0] != null) append(b, "[" + e[0] + "] ", tagColor(e[0]));
            b.append(e[1]);
            t.setText(b);
            return t;
        }

        @Override public boolean isEnabled(int position) {
            return false;
        }
    }

    static int tagColor(String tag) {
        switch (tag) {
            case "ok": case "save": case "load": return 0xFF6FAE8E;
            case "warn": return 0xFFD9A462;
            case "err": case "rec": return 0xFFE06C5C;
            case "motor": case "robot": return 0xFF7FA6CF;
            case "run": return 0xFF5FB0E0;
            case "prog": case "mode": return 0xFF9A8CCB;
            case "led": return 0xFFE8C62C;
            case "speed": return 0xFF29B6D8;
            case "test": return 0xFFE8862C;
            case "hint": case "dbg": return 0xFF6B7385;
            default: return 0xFFB0B6C2;
        }
    }
}
