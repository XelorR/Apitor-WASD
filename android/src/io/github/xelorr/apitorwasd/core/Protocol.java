// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.util.Locale;

import static io.github.xelorr.apitorwasd.core.Tr.tr;

/**
 * Протокол Apitor BLE: тот же, что в библиотеке apitor-ble 0.3.0
 * (protocol.py, constants.py, profiles.py), без внешних зависимостей.
 */
public final class Protocol {
    private Protocol() {}

    public static final String UUID_SERVICE = "0000f0ff-0000-1000-8000-00805f9b34fb";
    public static final String UUID_WRITE = "0000f001-0000-1000-8000-00805f9b34fb";
    public static final String UUID_NOTIFY = "0000f002-0000-1000-8000-00805f9b34fb";
    public static final String UUID_CCCD = "00002902-0000-1000-8000-00805f9b34fb";
    public static final int MAX_WRITE_CHUNK = 20;
    public static final String NAME_PREFIX = "apitort";

    // Моторы и направления
    public static final int M1 = 0x06, M2 = 0x07, M3 = 0x08, MOTOR_ALL = 0x09, STOP_ALL = 0x10;
    public static final int DIR_STOP = 0, D1 = 1, D2 = 2;

    // Цвета протокола (Color в apitor-ble): у белого — 10, а не 8!
    public static final int OFF = 0, RED = 1, ORANGE = 2, YELLOW = 3, GREEN = 4, CYAN = 5,
            BLUE = 6, PURPLE = 7, WHITE = 10;

    /** Номер цвета программы/клавиш (0..8) -> цвет протокола. */
    public static int colorByNumber(int number) {
        if (number == 8) return WHITE;
        if (number >= 0 && number <= 7) return number;
        return OFF;
    }

    /** Цвет протокола -> номер (0..8) или null. */
    public static Integer numberByColor(int color) {
        if (color == WHITE) return 8;
        if (color >= 0 && color <= 7) return color;
        return null;
    }

    public static String colorName(int color) {
        switch (color) {
            case OFF: return tr("выкл.", "off");
            case RED: return tr("красный", "red");
            case ORANGE: return tr("оранжевый", "orange");
            case YELLOW: return tr("жёлтый", "yellow");
            case GREEN: return tr("зелёный", "green");
            case CYAN: return tr("голубой", "cyan");
            case BLUE: return tr("синий", "blue");
            case PURPLE: return tr("фиолетовый", "purple");
            case WHITE: return tr("белый", "white");
            default: return null;
        }
    }

    /** Цвет для экрана (ARGB) по номеру 0..8. */
    public static int screenColor(int number) {
        switch (number) {
            case 1: return 0xFFE04B3C;
            case 2: return 0xFFE8862C;
            case 3: return 0xFFE8C62C;
            case 4: return 0xFF4CAF50;
            case 5: return 0xFF29B6D8;
            case 6: return 0xFF2C6FD8;
            case 7: return 0xFF8A4FD8;
            case 8: return 0xFFFFFFFF;
            default: return 0xFF555B66;
        }
    }

    // ---------------------------------------------------------------- кадры
    private static final String[][] KEYS = {
            {"j", "55aa1120436e354174675a4c4a7671723863447a"},
            {"s", "55aa11205572364f364d48524f6652416f4f5830"},
            {"q", "55aa112064796f7a574f50663035326757565034"},
            {"r", "55aa1120633942527a6161317850307136696b62"},
            {"x", "55aa112055494d384c5679526e75706973654276"},
            {"w", "55aa1180686c354174675b7d4a7276723863447a"},
    };

    public static byte[] authFrame(String product) {
        String p = product.trim().toLowerCase(Locale.ROOT);
        String hex = KEYS[4][1]; // как в приложении: неизвестный продукт — ключ Robot X
        for (String[] k : KEYS) {
            if (k[0].equals(p)) hex = k[1];
        }
        return fromHex(hex);
    }

    public static byte[] motor(int motor, int direction, int speed) {
        return new byte[]{0x55, (byte) 0xAA, 0x03, (byte) motor, (byte) direction, (byte) speed};
    }

    public static byte[] stopAll() {
        return motor(STOP_ALL, DIR_STOP, 0);
    }

    /** LED: 55 AA 04 <index> <color> 00 00; index 4 — «все светодиоды». */
    public static byte[] led(int color) {
        return new byte[]{0x55, (byte) 0xAA, 0x04, 0x04, (byte) color, 0x00, 0x00};
    }

    /** Имя в эфире: «apitort» + буква продукта, без учёта регистра. */
    public static boolean nameMatches(String name, String product) {
        if (name == null) return false;
        return name.trim().toLowerCase(Locale.ROOT).startsWith((NAME_PREFIX + product).toLowerCase(Locale.ROOT));
    }

    /** Уведомление робота: низкий заряд (как decode_notification в apitor-ble). */
    public static boolean lowPower(byte[] f) {
        if (f == null || f.length < 2) return false;
        boolean header = (f[0] & 0xFF) == 0x55 && (f[1] & 0xFF) == 0xAA;
        boolean sensor = header && f.length >= 4 && f[2] == 0x05 && (f[3] & 0xFF) == 0x80;
        if (sensor) return f.length > 7 && f[7] == 2;
        // Wheels: кадр движения 55 AA 03|02 …, байт 5 == 2
        if (header && f.length >= 9 && (f[2] == 0x03 || f[2] == 0x02)) return f[5] == 2;
        return false;
    }

    public static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (byte b : data) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        return sb.toString();
    }

    public static byte[] fromHex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    // ---------------------------------------------------------------- профили
    /** Как робот едет: какие порты — колёса и какое направление — «вперёд». */
    public static final class Profile {
        public final String product, name;
        public final int leftMotor, rightMotor, leftForward, rightForward;
        public final boolean calibrated;

        Profile(String product, String name, int leftMotor, int leftForward, int rightMotor,
                int rightForward, boolean calibrated) {
            this.product = product;
            this.name = name;
            this.leftMotor = leftMotor;
            this.leftForward = leftForward;
            this.rightMotor = rightMotor;
            this.rightForward = rightForward;
            this.calibrated = calibrated;
        }

        /** --left-motor/--right-motor (0 — как в профиле) и --flip-left/--flip-right. */
        public Profile withOverrides(int leftNumber, int rightNumber, boolean flipLeft, boolean flipRight) {
            boolean changed = false;
            int lm = leftMotor, rm = rightMotor, lf = leftForward, rf = rightForward;
            if (leftNumber >= 1 && leftNumber <= 3) { lm = motorFromNumber(leftNumber); changed = true; }
            if (rightNumber >= 1 && rightNumber <= 3) { rm = motorFromNumber(rightNumber); changed = true; }
            if (flipLeft) { lf = opposite(lf); changed = true; }
            if (flipRight) { rf = opposite(rf); changed = true; }
            return new Profile(product, name, lm, lf, rm, rf, calibrated || changed);
        }
    }

    public static int motorFromNumber(int number) {
        switch (number) {
            case 1: return M1;
            case 2: return M2;
            case 3: return M3;
            default: throw new IllegalArgumentException("Motor number must be 1, 2, or 3.");
        }
    }

    public static int opposite(int direction) {
        if (direction == D1) return D2;
        if (direction == D2) return D1;
        return DIR_STOP;
    }

    public static final String[] PRODUCTS = {"r", "j", "s", "q", "x", "w"};

    public static Profile profile(String product) {
        String key = product == null ? "" : product.trim().toLowerCase(Locale.ROOT);
        switch (key) {
            case "j": return new Profile("j", "Robot J", M2, D1, M1, D2, true);
            case "s": return new Profile("s", "Robot S", M1, D2, M2, D1, false);
            case "q": return new Profile("q", "Robot Q", M1, D2, M2, D1, false);
            case "r": return new Profile("r", "Robot R", M1, D1, M2, D2, false);
            case "x": return new Profile("x", "Robot X", M1, D2, M2, D1, false);
            case "w": return new Profile("w", "Wheels", M1, D2, M2, D1, false);
            default: throw new IllegalArgumentException("I don't have a robot called '" + product
                    + "'. Supported robots: 'j' (Robot J), 's' (Robot S), 'q' (Robot Q), 'r' (Robot R), "
                    + "'x' (Robot X), 'w' (Wheels).");
        }
    }

    /** {leftMotor, leftDir, rightMotor, rightDir} для движения. */
    public static int[] driveDirections(Profile p, boolean forwardLeft, boolean forwardRight) {
        int dl = forwardLeft ? p.leftForward : opposite(p.leftForward);
        int dr = forwardRight ? p.rightForward : opposite(p.rightForward);
        return new int[]{p.leftMotor, dl, p.rightMotor, dr};
    }
}
