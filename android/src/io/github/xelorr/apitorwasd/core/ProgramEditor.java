// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.util.ArrayList;
import java.util.List;

import static io.github.xelorr.apitorwasd.core.Tr.tr;

/** Набор шагов программы: клавиши редактора и живая строка (порт ProgramEditor). */
public final class ProgramEditor {
    public static final double DIGIT_GAP = 1.0;
    public static final double CAPTURE_WINDOW = 1.5;

    public double stepTime, turnTime, pauseTime, blinkTime;
    public int maxSteps;
    public int speed;
    public List<Step> steps = new ArrayList<Step>();
    public int repeat = 1;

    private String digitRun = "";
    private double lastDigit = -1e9;
    private String capture;          // speed | repeat | color
    private double captureDeadline;
    private String captureDigits = "";

    public ProgramEditor(double stepTime, double turnTime, double pauseTime, double blinkTime,
                         int maxSteps, int speed) {
        this.stepTime = stepTime;
        this.turnTime = turnTime;
        this.pauseTime = pauseTime;
        this.blinkTime = blinkTime;
        this.maxSteps = Math.max(0, maxSteps);
        this.speed = Tr.clamp(speed, Program.SPEED_MIN, Program.SPEED_MAX);
    }

    public ProgramEditor() {
        this(Program.DEFAULT_STEP_TIME, Program.DEFAULT_TURN_TIME, Program.DEFAULT_PAUSE_TIME,
                Program.DEFAULT_BLINK_TIME, 0, Program.DEFAULT_SPEED);
    }

    // -- состояние ----------------------------------------------------------
    public boolean isEmpty() {
        return steps.isEmpty();
    }

    public void clear() {
        steps.clear();
        repeat = 1;
        capture = null;
        digitRun = "";
    }

    public void setProgram(List<Step> newSteps, int newRepeat, Integer newSpeed) {
        steps = Program.copy(newSteps);
        repeat = Tr.clamp(newRepeat <= 0 ? 1 : newRepeat, 1, 99);
        if (newSpeed != null) speed = Tr.clamp(newSpeed, Program.SPEED_MIN, Program.SPEED_MAX);
        capture = null;
        digitRun = "";
    }

    public boolean hasTimed() {
        return Program.stepsAreTimed(steps);
    }

    public double stepSeconds(Step step) {
        if (step.seconds != null) return step.seconds;
        if ("fwd".equals(step.kind) || "back".equals(step.kind)) return step.value * stepTime;
        if ("left".equals(step.kind) || "right".equals(step.kind)) return step.value * turnTime;
        if ("pause".equals(step.kind)) return step.value * pauseTime;
        if ("blink".equals(step.kind)) return step.value * 2.0 * blinkTime;
        return 0.0;
    }

    public double estimate() {
        double sum = 0;
        for (Step s : steps) sum += stepSeconds(s);
        return sum * repeat;
    }

    // -- живая строка --------------------------------------------------------
    public String line() {
        if (steps.isEmpty()) {
            return tr("(пусто) · скор. " + speed + " — w/a/s/d — шаги, Enter — запуск, Esc — пульт, h — справка",
                    "(empty) · speed " + speed + " — w/a/s/d — steps, Enter — run, Esc — remote, h — help");
        }
        List<String> words = new ArrayList<String>();
        for (Step s : steps) words.add(Program.stepText(s));
        if (words.size() > 8) {
            List<String> tail = new ArrayList<String>(words.subList(words.size() - 8, words.size()));
            tail.add(0, "…+" + (words.size() - 8));
            words = tail;
        }
        int n = steps.size();
        String count = maxSteps > 0 ? n + "/" + maxSteps + " " + Tr.stepsWord(n) : n + " " + Tr.stepsWord(n);
        String status = count + " · ~" + Program.secsText(estimate()) + " " + tr("с", "s")
                + " · " + tr("скор.", "speed") + " " + speed;
        if (repeat > 1) status += " · " + tr("повтор", "repeat") + " " + repeat;
        return Tr.join(" · ", words) + " (" + status + ")";
    }

    /** Файл программы: «вперёд 5», «вперёд 1.2с» на языке интерфейса. */
    public String serialize() {
        List<String> lines = new ArrayList<String>();
        if (repeat > 1) lines.add(tr("повтор", "repeat") + " " + repeat);
        lines.add(tr("скорость", "speed") + " " + speed);
        for (Step step : steps) {
            String word = Program.word(step.kind);
            if (step.seconds != null) {
                lines.add(word + " " + Program.secsText(step.seconds) + tr("с", "s"));
            } else if ("color".equals(step.kind) || "speed".equals(step.kind) || step.value != 1) {
                lines.add(word + " " + step.value);
            } else {
                lines.add(word);
            }
        }
        return Tr.join("\n", lines) + "\n";
    }

    // -- правка --------------------------------------------------------------
    private EditorResult warnIfFull() {
        if (maxSteps > 0 && steps.size() >= maxSteps) {
            return new EditorResult("warn", tr(
                    "лимит " + maxSteps + " команд — больше нельзя (--max-steps)",
                    "limit of " + maxSteps + " steps reached (--max-steps)"));
        }
        return null;
    }

    private void arm(String what, double now) {
        capture = what;
        captureDeadline = now + CAPTURE_WINDOW;
        captureDigits = "";
    }

    private EditorResult changeSpeed(int delta, double now) {
        arm("speed", now);
        int newSpeed = Tr.clamp(speed + delta, Program.SPEED_MIN, Program.SPEED_MAX);
        if (newSpeed == speed) {
            return new EditorResult("warn", tr(
                    "скорость уже " + speed + " (предел " + Program.SPEED_MIN + ".." + Program.SPEED_MAX + ")",
                    "speed is already " + speed + " (range " + Program.SPEED_MIN + ".." + Program.SPEED_MAX + ")"));
        }
        speed = newSpeed;
        return new EditorResult("line", line());
    }

    private static int parseIntCapped(String digits) {
        // Python int() не переполняется; нам хватит «очень большого».
        if (digits.length() > 9) return Integer.MAX_VALUE;
        return Integer.parseInt(digits);
    }

    private EditorResult digit(String d, double now) {
        if (capture != null && now > captureDeadline) capture = null;
        if ("speed".equals(capture)) {
            captureDigits += d;
            captureDeadline = now + CAPTURE_WINDOW;
            int value = parseIntCapped(captureDigits);
            if (value != 0) speed = Math.min(Program.SPEED_MAX, value);
            return new EditorResult("line", line());
        }
        if ("repeat".equals(capture)) {
            captureDigits += d;
            captureDeadline = now + CAPTURE_WINDOW;
            int value = parseIntCapped(captureDigits);
            if (value != 0) repeat = Math.min(99, value);
            return new EditorResult("line", line());
        }
        if ("color".equals(capture)) {
            int value = Integer.parseInt(d);
            if (value >= 0 && value <= 8) steps.get(steps.size() - 1).value = value;
            capture = null;
            return new EditorResult("line", line());
        }
        if (now - lastDigit > DIGIT_GAP) digitRun = "";
        lastDigit = now;
        digitRun += d;
        int value = "0".equals(digitRun) ? 10 : parseIntCapped(digitRun);
        while (value > 99 && digitRun.length() > 1) {
            digitRun = digitRun.substring(0, digitRun.length() - 1);
            value = parseIntCapped(digitRun);
        }
        Step last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (last == null || !Program.isCountKind(last.kind)) {
            digitRun = "";
            return new EditorResult("warn", tr(
                    "число — к последнему шагу; добавьте шаг (w/a/s/d, пробел, b) или наберите c и цифру цвета",
                    "a number applies to the last step; add one (w/a/s/d, space, b) or use c + color digit"));
        }
        if (last.seconds != null) {
            digitRun = "";
            return new EditorResult("warn", tr(
                    "этот шаг задан в секундах — число его не меняет (уберите Backspace или добавьте новый шаг)",
                    "this step is set in seconds — a number does not change it (remove it with Backspace or add a new step)"));
        }
        last.value = Tr.clamp(value, 1, 99);
        return new EditorResult("line", line());
    }

    private EditorResult addStep(String kind) {
        Step last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (last != null && last.kind.equals(kind) && last.seconds == null) {
            last.value = Math.min(99, last.value + 1);
            return new EditorResult("line", line());
        }
        EditorResult full = warnIfFull();
        if (full != null) return full;
        steps.add(new Step(kind, 1));
        return new EditorResult("line", line());
    }

    private EditorResult addColor(double now) {
        Step last = steps.isEmpty() ? null : steps.get(steps.size() - 1);
        if (last != null && "color".equals(last.kind)) {
            last.value = last.value >= 8 ? 0 : last.value + 1;
        } else {
            EditorResult full = warnIfFull();
            if (full != null) return full;
            steps.add(new Step("color", 1));
        }
        arm("color", now);
        return new EditorResult("line", line());
    }

    /** Клавиша редактора; null — клавиша редактору не принадлежит. */
    public EditorResult key(String key, double now) {
        if (key.length() == 1 && key.charAt(0) >= '0' && key.charAt(0) <= '9') return digit(key, now);
        capture = null;
        switch (key) {
            case "w": case "up": return addStep("fwd");
            case "s": case "down": return addStep("back");
            case "a": case "left": return addStep("left");
            case "d": case "right": return addStep("right");
            case " ": return addStep("pause");
            case "b": return addStep("blink");
            case "c": return addColor(now);
            case "]": case "+": case "=": return changeSpeed(+1, now);
            case "[": case "-": case "_": return changeSpeed(-1, now);
            case "*":
                repeat = repeat >= 99 ? 1 : repeat + 1;
                arm("repeat", now);
                return new EditorResult("line", line());
            case "backspace":
                if (!steps.isEmpty()) steps.remove(steps.size() - 1);
                return new EditorResult("line", line());
            case "esc": return new EditorResult("remote");
            case "enter": return new EditorResult("run");
            case "f": return new EditorResult("save");
            case "g": return new EditorResult("load");
            default: return null;
        }
    }
}
