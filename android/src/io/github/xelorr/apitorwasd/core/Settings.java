// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

/**
 * Настройки пульта — те же, что флаги apitor_remote.py и ключи config.json.
 * На телефоне они живут в экране «Настройки» (SharedPreferences).
 */
public final class Settings {
    public String product = "r";           // --product
    public String address = "";            // --address
    public int speed = Program.DEFAULT_SPEED;      // --speed
    public double holdTimeout = 0.8;       // --hold-timeout
    public boolean cruise = false;         // --cruise
    public boolean simulate = false;       // --simulate
    public boolean useCache = true;        // --no-cache (наоборот)
    public double scanTimeout = 15.0;      // --scan-timeout
    public int leftMotor = 0;              // --left-motor (0 — как в профиле)
    public int rightMotor = 0;             // --right-motor
    public boolean flipLeft = false;       // --flip-left
    public boolean flipRight = false;      // --flip-right
    public String lang = "ru";             // --lang
    public double stepTime = Program.DEFAULT_STEP_TIME;   // --step-time
    public double turnTime = Program.DEFAULT_TURN_TIME;   // --turn-time
    public double pauseTime = Program.DEFAULT_PAUSE_TIME; // --pause-time
    public double blinkTime = Program.DEFAULT_BLINK_TIME; // --blink-time
    public int maxSteps = 0;               // --max-steps
    public boolean journal = false;        // --log / config "journal"
    public boolean autosave = true;        // config "autosave"
    public boolean keyState = true;        // --no-key-state (наоборот)
    public boolean verbose = false;        // --verbose

    public Settings copy() {
        Settings s = new Settings();
        s.product = product; s.address = address; s.speed = speed; s.holdTimeout = holdTimeout;
        s.cruise = cruise; s.simulate = simulate; s.useCache = useCache; s.scanTimeout = scanTimeout;
        s.leftMotor = leftMotor; s.rightMotor = rightMotor; s.flipLeft = flipLeft; s.flipRight = flipRight;
        s.lang = lang; s.stepTime = stepTime; s.turnTime = turnTime; s.pauseTime = pauseTime;
        s.blinkTime = blinkTime; s.maxSteps = maxSteps; s.journal = journal; s.autosave = autosave;
        s.keyState = keyState; s.verbose = verbose;
        return s;
    }
}
