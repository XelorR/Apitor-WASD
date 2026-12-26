// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * Сенсорный джойстик: отклонение = «зажатая» клавиша направления
 * (вперёд/назад/влево/вправо по большей оси), отпустили — клавиша отпущена.
 * Робот на Apitor умеет только эти четыре движения, поэтому джойстик
 * дискретный: так же, как стрелки на клавиатуре.
 */
final class JoystickView extends View {
    interface Listener {
        /** Направление сменилось: from/to — fwd/back/left/right или null. */
        void onDirection(String from, String to);
    }

    private final Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float kx, ky;          // смещение ручки от центра, px
    private String dir;
    private Listener listener;
    private final float density;

    JoystickView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        base.setColor(0xFF1E232B);
        ring.setColor(0xFF3A4352);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(2 * density);
        knob.setColor(0xFF5F4BA0);
        arrow.setColor(0xFF9AA3B2);
        arrow.setTextAlign(Paint.Align.CENTER);
        setFocusable(false);
        setContentDescription("joystick");
    }

    void setListener(Listener l) {
        listener = l;
    }

    String direction() {
        return dir;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        int s = Math.min(w, h);
        if (MeasureSpec.getMode(hSpec) == MeasureSpec.UNSPECIFIED) s = w;
        if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) s = h;
        setMeasuredDimension(MeasureSpec.getMode(wSpec) == MeasureSpec.EXACTLY ? w : s,
                MeasureSpec.getMode(hSpec) == MeasureSpec.EXACTLY ? h : s);
    }

    private float radius() {
        return Math.min(getWidth(), getHeight()) / 2f - 6 * density;
    }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = radius();
        if (r <= 0) return;
        c.drawCircle(cx, cy, r, base);
        c.drawCircle(cx, cy, r, ring);
        c.drawCircle(cx, cy, r * 0.25f, ring);
        arrow.setTextSize(r * 0.22f);
        float off = r * 0.72f, dy = arrow.getTextSize() / 3f;
        arrow.setColor("fwd".equals(dir) ? 0xFFFFFFFF : 0xFF6B7385);
        c.drawText("▲ W", cx, cy - off + dy, arrow);
        arrow.setColor("back".equals(dir) ? 0xFFFFFFFF : 0xFF6B7385);
        c.drawText("▼ S", cx, cy + off + dy, arrow);
        arrow.setColor("left".equals(dir) ? 0xFFFFFFFF : 0xFF6B7385);
        c.drawText("◀A", cx - off, cy + dy, arrow);
        arrow.setColor("right".equals(dir) ? 0xFFFFFFFF : 0xFF6B7385);
        c.drawText("D▶", cx + off, cy + dy, arrow);
        knob.setColor(dir == null ? 0xFF5F4BA0 : 0xFF9A8CCB);
        c.drawCircle(cx + kx, cy + ky, r * 0.34f, knob);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, r = radius();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE: {
                getParent().requestDisallowInterceptTouchEvent(true);
                float dx = e.getX() - cx, dy = e.getY() - cy;
                float len = (float) Math.hypot(dx, dy);
                float max = r * 0.66f;
                if (len > max) {
                    dx = dx * max / len;
                    dy = dy * max / len;
                }
                kx = dx;
                ky = dy;
                String nd = null;
                if (len > r * 0.25f) {   // мёртвая зона в центре
                    if (Math.abs(dx) > Math.abs(dy)) nd = dx > 0 ? "right" : "left";
                    else nd = dy > 0 ? "back" : "fwd";
                }
                setDir(nd);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                kx = ky = 0;
                setDir(null);
                invalidate();
                return true;
            default:
                return true;
        }
    }

    void reset() {
        kx = ky = 0;
        setDir(null);
        invalidate();
    }

    private void setDir(String nd) {
        if (nd == null ? dir == null : nd.equals(dir)) return;
        String old = dir;
        dir = nd;
        if (nd != null) performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        if (listener != null) listener.onDirection(old, nd);
    }
}
