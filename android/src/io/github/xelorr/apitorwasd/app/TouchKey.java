// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Экранная клавиша — виртуальная клавиша клавиатуры: отдаёт пульту тот же
 * символ (с автоповтором при удержании, как у ОС) и то же нажатие/отпускание
 * key-state, что и настоящая клавиша.
 */
final class TouchKey extends LinearLayout {
    interface Sink {
        void token(String token);

        void state(String action, boolean pressed);
    }

    static final int REPEAT_DELAY = 400, REPEAT_RATE = 60;

    private final TextView cap, label;
    final String token, stateAction;
    private final boolean repeat;
    private final Sink sink;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean down;
    private final GradientDrawable bg = new GradientDrawable();
    private int fill = 0xFF232833, stroke = 0xFF343B48;

    private final Runnable repeater = new Runnable() {
        @Override public void run() {
            if (!down || token == null) return;
            sink.token(token);
            h.postDelayed(this, REPEAT_RATE);
        }
    };

    TouchKey(Context c, String capText, String labelText, String token, String stateAction, boolean repeat, Sink sink) {
        super(c);
        this.token = token;
        this.stateAction = stateAction;
        this.repeat = repeat;
        this.sink = sink;
        float d = c.getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        int pad = (int) (6 * d);
        setPadding(pad, (int) (4 * d), pad, (int) (4 * d));
        setMinimumWidth((int) (44 * d));
        setMinimumHeight((int) (44 * d));
        bg.setCornerRadius(8 * d);
        applyColors();
        setBackground(bg);
        cap = new TextView(c);
        cap.setText(capText);
        cap.setTextColor(0xFFFFFFFF);
        cap.setTextSize(16);
        cap.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        cap.setGravity(Gravity.CENTER);
        addView(cap);
        label = new TextView(c);
        label.setTextColor(0xFF9AA3B2);
        label.setTextSize(10);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        if (labelText == null || labelText.isEmpty()) {
            label.setVisibility(GONE);
        } else {
            label.setText(labelText);
        }
        addView(label);
        setFocusable(false);
        setClickable(true);
        setContentDescription(labelText == null ? capText : capText + " " + labelText);
        setHapticFeedbackEnabled(true);
    }

    void setColors(int fill, int stroke) {
        this.fill = fill;
        this.stroke = stroke;
        applyColors();
    }

    void setCapColor(int color) {
        cap.setTextColor(color);
    }

    private void applyColors() {
        float d = getResources().getDisplayMetrics().density;
        bg.setColor(down ? 0xFF5F4BA0 : fill);
        bg.setStroke((int) Math.max(1, d), down ? 0xFF9A8CCB : stroke);
    }

    void setCapSize(float sp) {
        cap.setTextSize(sp);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                press();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                release();
                return true;
            default:
                return true;
        }
    }

    private void press() {
        if (down) return;
        down = true;
        applyColors();
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        if (stateAction != null) sink.state(stateAction, true);
        if (token != null) sink.token(token);
        if (repeat && token != null) h.postDelayed(repeater, REPEAT_DELAY);
    }

    void release() {
        if (!down) return;
        down = false;
        applyColors();
        h.removeCallbacks(repeater);
        if (stateAction != null) sink.state(stateAction, false);
    }

    @Override protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    @Override public void setVisibility(int v) {
        if (v != VISIBLE) release();
        super.setVisibility(v);
    }

    static View spacer(Context c) {
        return new View(c);
    }
}
