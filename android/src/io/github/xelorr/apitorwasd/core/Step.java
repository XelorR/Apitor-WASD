// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

/**
 * Шаг программы: вид + число (или секунды для шагов макроса).
 * kind: fwd/back/left/right — «шаги» движения, pause, blink, color (0..8), speed (1..12).
 */
public final class Step {
    public final String kind;
    public int value;
    /** Длительность вместо числа шагов («вперёд 1.2с»); null — шаг считается числом. */
    public Double seconds;

    public Step(String kind) {
        this(kind, 1, null);
    }

    public Step(String kind, int value) {
        this(kind, value, null);
    }

    public Step(String kind, int value, Double seconds) {
        this.kind = kind;
        this.value = value;
        this.seconds = seconds;
    }

    public Step copy() {
        return new Step(kind, value, seconds);
    }

    public boolean isMove() {
        return Program.isMove(kind);
    }

    @Override
    public String toString() {
        return Program.stepText(this);
    }
}
