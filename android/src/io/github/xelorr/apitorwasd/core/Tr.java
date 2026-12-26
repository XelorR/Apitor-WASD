// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Язык интерфейса и мелкие помощники форматирования (как tr()/steps_word в apitor_remote.py). */
public final class Tr {
    private Tr() {}

    /** "ru" или "en"; меняется из настроек. */
    public static volatile String lang = "ru";

    public static boolean en() {
        return "en".equals(lang);
    }

    /** Строка интерфейса на текущем языке. */
    public static String tr(String ru, String en) {
        return en() ? en : ru;
    }

    /** «шаг»/«шага»/«шагов» (или step/steps). */
    public static String stepsWord(int n) {
        if (en()) {
            return (n % 10 == 1 && n % 100 != 11) ? "step" : "steps";
        }
        int n10 = n % 10, n100 = n % 100;
        if (n10 == 1 && n100 != 11) return "шаг";
        if (n10 >= 2 && n10 <= 4 && (n100 < 12 || n100 > 14)) return "шага";
        return "шагов";
    }

    /** Python f"{x:.Nf}": округление половины к чётному по точному двоичному значению. */
    public static String fixed(double x, int digits) {
        if (Double.isNaN(x) || Double.isInfinite(x)) return String.valueOf(x);
        String s = new BigDecimal(x).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
        if (s.startsWith("-") && isZero(s)) s = s.substring(1);
        return s;
    }

    private static boolean isZero(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '1' && c <= '9') return false;
        }
        return true;
    }

    /** Python round(x, digits). */
    public static double round(double x, int digits) {
        if (Double.isNaN(x) || Double.isInfinite(x)) return x;
        return new BigDecimal(x).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }

    /** «a · b · c» — join без String.join (его нет на API 21). */
    public static String join(String sep, List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    public static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
