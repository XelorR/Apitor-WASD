// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.util.ArrayList;
import java.util.List;

/** Запись макроса: движение — отрезками с секундами, паузы — ожиданием (порт MacroRecorder). */
public final class MacroRecorder {
    public static final double MIN_ACTION = 0.05;
    public static final double MIN_WAIT = 0.1;
    public static final int PRECISION = 3;

    public List<Step> steps = new ArrayList<Step>();
    private int speed = Program.DEFAULT_SPEED;
    private String kind;          // открытый отрезок движения
    private double started;
    private Double idleSince;     // с какого момента стоим

    public void start(int speed) {
        steps = new ArrayList<Step>();
        this.speed = speed;
        kind = null;
        started = 0.0;
        idleSince = null;
    }

    /** Поехали (kind — fwd/back/left/right) или остановились (null). */
    public void move(String newKind, double now, int newSpeed) {
        boolean wasMoving = close(now);
        if (newKind == null) return;
        if (!wasMoving) flushWait(now);
        noteSpeed(newSpeed);
        kind = newKind;
        started = now;
    }

    /** Мгновенное действие (цвет, мигание): движение при этом не рвётся. */
    public void event(String eventKind, int value, double now) {
        String moving = kind;
        if (!close(now)) flushWait(now);
        steps.add(new Step(eventKind, value));
        if (moving != null) {
            kind = moving;
            started = now;
            idleSince = null;
        } else {
            idleSince = now;
        }
    }

    /** Скорость поменяли на ходу: отрезок рвётся на этом месте. */
    public void speedChanged(int newSpeed, double now) {
        if (kind == null || newSpeed == speed) return;
        String moving = kind;
        close(now);
        steps.add(new Step("speed", newSpeed));
        speed = newSpeed;
        kind = moving;
        started = now;
        idleSince = null;
    }

    public List<Step> stop(double now) {
        close(now);
        idleSince = null;
        return steps;
    }

    private void noteSpeed(int newSpeed) {
        if (newSpeed != speed) {
            steps.add(new Step("speed", newSpeed));
            speed = newSpeed;
        }
    }

    private boolean close(double now) {
        if (kind == null) return false;
        String k = kind;
        double s = started;
        kind = null;
        idleSince = now;
        double duration = now - s;
        if (duration >= MIN_ACTION) steps.add(new Step(k, 1, Tr.round(duration, PRECISION)));
        return true;
    }

    private void flushWait(double now) {
        if (idleSince == null) return;
        double duration = now - idleSince;
        idleSince = null;
        if (duration >= MIN_WAIT) steps.add(new Step("pause", 1, Tr.round(duration, PRECISION)));
    }
}
