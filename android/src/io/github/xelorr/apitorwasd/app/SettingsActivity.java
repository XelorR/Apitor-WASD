// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

import io.github.xelorr.apitorwasd.core.Protocol;
import io.github.xelorr.apitorwasd.core.Settings;
import io.github.xelorr.apitorwasd.core.Tr;

import static io.github.xelorr.apitorwasd.core.Tr.tr;

/**
 * Настройки — то же, что флаги запуска apitor_remote.py (--product,
 * --flip-left, --step-time …). Сохранение перезапускает пульт.
 */
public final class SettingsActivity extends Activity {
    private Settings s;
    private float dp;
    private LinearLayout form;
    private Spinner lang, product, leftMotor, rightMotor;
    private EditText address, speed, holdTimeout, scanTimeout, stepTime, turnTime, pauseTime, blinkTime, maxSteps;
    private CheckBox cruise, keyState, simulate, useCache, flipLeft, flipRight, journal, autosave, verbose, touchKb;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        dp = getResources().getDisplayMetrics().density;
        s = Prefs.load(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF121418);
        form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * dp);
        form.setPadding(pad, pad, pad, pad);
        scroll.addView(form);

        header(tr("Настройки пульта", "Remote settings"));
        lang = spinner(tr("Язык интерфейса (--lang)", "Interface language (--lang)"),
                new String[]{"Русский", "English"}, "en".equals(s.lang) ? 1 : 0);
        String[] names = new String[Protocol.PRODUCTS.length];
        int sel = 0;
        for (int i = 0; i < names.length; i++) {
            Protocol.Profile p = Protocol.profile(Protocol.PRODUCTS[i]);
            names[i] = p.name + " (" + p.product + ")";
            if (p.product.equals(s.product)) sel = i;
        }
        product = spinner(tr("Модель робота (--product)", "Robot model (--product)"), names, sel);
        address = field(tr("Адрес Bluetooth (--address; пусто — поиск или кэш)", "Bluetooth address (--address; empty — scan or cache)"),
                s.address, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        useCache = check(tr("Запоминать адрес робота (кэш)", "Remember the robot's address (cache)"), s.useCache);
        Button forget = new Button(this);
        forget.setText(tr("Забыть запомненные адреса", "Forget remembered addresses"));
        forget.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean ok = new File(getFilesDir(), "addresses.txt").delete();
                Toast.makeText(SettingsActivity.this, ok ? tr("кэш адресов очищен", "address cache cleared")
                        : tr("кэш и так пуст", "the cache is already empty"), Toast.LENGTH_SHORT).show();
            }
        });
        form.addView(forget);
        scanTimeout = field(tr("Сколько секунд искать робота (--scan-timeout)", "Seconds to scan for the robot (--scan-timeout)"),
                num(s.scanTimeout), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        simulate = check(tr("Симуляция без Bluetooth (--simulate): кадры печатаются в лог", "Simulation without Bluetooth (--simulate): frames go to the log"), s.simulate);

        header(tr("Движение", "Driving"));
        speed = field(tr("Скорость при запуске 1..12 (--speed)", "Speed at start 1..12 (--speed)"),
                String.valueOf(s.speed), InputType.TYPE_CLASS_NUMBER);
        cruise = check(tr("Круиз-контроль при запуске (--cruise)", "Cruise control at start (--cruise)"), s.cruise);
        keyState = check(tr("key-state: стоп в момент отпускания клавиши (выключить — --no-key-state)",
                "key-state: stop the moment a key is released (off — --no-key-state)"), s.keyState);
        holdTimeout = field(tr("Авто-стоп без key-state, с (--hold-timeout)", "Auto-stop without key-state, s (--hold-timeout)"),
                num(s.holdTimeout), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);

        header(tr("Калибровка", "Calibration"));
        String[] motors = {tr("как в профиле", "as in the profile"), "1", "2", "3"};
        leftMotor = spinner(tr("Мотор левого колеса (--left-motor)", "Left wheel motor (--left-motor)"), motors, s.leftMotor);
        rightMotor = spinner(tr("Мотор правого колеса (--right-motor)", "Right wheel motor (--right-motor)"), motors, s.rightMotor);
        flipLeft = check(tr("Развернуть левое колесо (--flip-left)", "Flip the left wheel (--flip-left)"), s.flipLeft);
        flipRight = check(tr("Развернуть правое колесо (--flip-right)", "Flip the right wheel (--flip-right)"), s.flipRight);

        header(tr("Программы", "Programs"));
        stepTime = field(tr("Секунд на шаг вперёд/назад (--step-time)", "Seconds per forward/back step (--step-time)"),
                num(s.stepTime), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        turnTime = field(tr("Секунд на поворот (--turn-time)", "Seconds per turn (--turn-time)"),
                num(s.turnTime), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        pauseTime = field(tr("Секунд на паузу (--pause-time)", "Seconds per pause (--pause-time)"),
                num(s.pauseTime), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        blinkTime = field(tr("Секунд на половину мигания (--blink-time)", "Seconds per half blink (--blink-time)"),
                num(s.blinkTime), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        maxSteps = field(tr("Максимум команд в программе, 0 — без ограничения (--max-steps)", "Maximum program steps, 0 — unlimited (--max-steps)"),
                String.valueOf(s.maxSteps), InputType.TYPE_CLASS_NUMBER);
        autosave = check(tr("Черновик программы сохраняется сам (autosave)", "Autosave the program draft (autosave)"), s.autosave);
        journal = check(tr("Журнал прогонов runs.log (--log)", "Run journal runs.log (--log)"), s.journal);

        header(tr("Экран", "Screen"));
        touchKb = check(tr("Показывать сенсорное управление и при подключённой клавиатуре", "Show touch controls even with a keyboard connected"),
                Prefs.touchWithKeyboard(this));
        verbose = check(tr("Подробный журнал (--verbose)", "Verbose log (--verbose)"), s.verbose);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        Button cancel = new Button(this);
        cancel.setText(tr("Отмена", "Cancel"));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish();
            }
        });
        Button save = new Button(this);
        save.setText(tr("Сохранить и перезапустить пульт", "Save and restart the remote"));
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                save();
            }
        });
        buttons.addView(cancel);
        buttons.addView(save);
        form.addView(buttons);
        setContentView(scroll);
    }

    private static String num(double v) {
        String t = Tr.fixed(v, 3);
        while (t.contains(".") && (t.endsWith("0") || t.endsWith("."))) t = t.substring(0, t.length() - 1);
        return t;
    }

    private void header(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFF9A8CCB);
        t.setTextSize(13);
        t.setAllCaps(true);
        t.setPadding(0, (int) (16 * dp), 0, (int) (4 * dp));
        form.addView(t);
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xFFB0B6C2);
        t.setTextSize(13);
        t.setPadding(0, (int) (8 * dp), 0, 0);
        form.addView(t);
        return t;
    }

    private EditText field(String title, String value, int type) {
        label(title);
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(0xFFFFFFFF);
        form.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    private CheckBox check(String title, boolean value) {
        CheckBox c = new CheckBox(this);
        c.setText(title);
        c.setTextColor(0xFFE8E6EE);
        c.setChecked(value);
        form.addView(c);
        return c;
    }

    private Spinner spinner(String title, String[] items, int selected) {
        label(title);
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
        sp.setSelection(Math.max(0, Math.min(items.length - 1, selected)));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
            }

            @Override public void onNothingSelected(AdapterView<?> p) {
            }
        });
        form.addView(sp);
        return sp;
    }

    private static double dbl(EditText e, double def, double min) {
        try {
            double v = Double.parseDouble(e.getText().toString().trim().replace(',', '.'));
            if (Double.isNaN(v) || Double.isInfinite(v)) return def;
            return Math.max(min, v);
        } catch (RuntimeException ex) {
            return def;
        }
    }

    private static int integer(EditText e, int def) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (RuntimeException ex) {
            return def;
        }
    }

    private void save() {
        Settings n = s.copy();
        n.lang = lang.getSelectedItemPosition() == 1 ? "en" : "ru";
        n.product = Protocol.PRODUCTS[product.getSelectedItemPosition()];
        n.address = address.getText().toString().trim();
        n.useCache = useCache.isChecked();
        n.scanTimeout = dbl(scanTimeout, s.scanTimeout, 2.0);
        n.simulate = simulate.isChecked();
        n.speed = Math.max(1, Math.min(12, integer(speed, s.speed)));
        n.cruise = cruise.isChecked();
        n.keyState = keyState.isChecked();
        n.holdTimeout = dbl(holdTimeout, s.holdTimeout, 0.1);
        n.leftMotor = leftMotor.getSelectedItemPosition();
        n.rightMotor = rightMotor.getSelectedItemPosition();
        n.flipLeft = flipLeft.isChecked();
        n.flipRight = flipRight.isChecked();
        n.stepTime = dbl(stepTime, s.stepTime, 0.05);
        n.turnTime = dbl(turnTime, s.turnTime, 0.05);
        n.pauseTime = dbl(pauseTime, s.pauseTime, 0.05);
        n.blinkTime = dbl(blinkTime, s.blinkTime, 0.05);
        n.maxSteps = Math.max(0, integer(maxSteps, s.maxSteps));
        n.autosave = autosave.isChecked();
        n.journal = journal.isChecked();
        n.verbose = verbose.isChecked();
        if (!n.address.isEmpty() && !n.address.matches("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}")) {
            Toast.makeText(this, tr("адрес — вида AA:BB:CC:DD:EE:FF", "the address looks like AA:BB:CC:DD:EE:FF"),
                    Toast.LENGTH_LONG).show();
            return;
        }
        Prefs.save(this, n);
        Prefs.setTouchWithKeyboard(this, touchKb.isChecked());
        Session.get(this).start();
        finish();
    }
}
