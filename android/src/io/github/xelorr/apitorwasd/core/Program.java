// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.github.xelorr.apitorwasd.core.Tr.tr;

/**
 * Формат программы и всё, что с ним связано: значки, разбор файла, обратный
 * проезд, продолжение с места. Порт одноимённых функций apitor_remote.py —
 * поведение и тексты совпадают один в один.
 */
public final class Program {
    private Program() {}

    public static final int SPEED_MIN = 1, SPEED_MAX = 12, DEFAULT_SPEED = 6;
    public static final double DEFAULT_STEP_TIME = 0.6;
    public static final double DEFAULT_TURN_TIME = 0.6;
    public static final double DEFAULT_PAUSE_TIME = 1.0;
    public static final double DEFAULT_BLINK_TIME = 0.25;

    public static final double MIN_STEP_SECONDS = 0.05;
    public static final double MIN_PAUSE_SECONDS = 0.1;
    public static final double MAX_STEP_SECONDS = 600.0;
    public static final int STEP_PRECISION = 3;

    /** Виды шагов, у которых есть число (1..99). */
    public static boolean isCountKind(String kind) {
        return "fwd".equals(kind) || "back".equals(kind) || "left".equals(kind)
                || "right".equals(kind) || "pause".equals(kind) || "blink".equals(kind);
    }

    /** Движения: (левое колесо вперёд?, правое колесо вперёд?). */
    public static boolean isMove(String kind) {
        return "fwd".equals(kind) || "back".equals(kind) || "left".equals(kind) || "right".equals(kind);
    }

    public static boolean leftForward(String move) {
        return "fwd".equals(move) || "right".equals(move);
    }

    public static boolean rightForward(String move) {
        return "fwd".equals(move) || "left".equals(move);
    }

    public static String moveLabel(String move) {
        if (Tr.en()) {
            if ("fwd".equals(move)) return "forward";
            if ("back".equals(move)) return "back";
            if ("left".equals(move)) return "turn left (in place)";
            return "turn right (in place)";
        }
        if ("fwd".equals(move)) return "вперёд";
        if ("back".equals(move)) return "назад";
        if ("left".equals(move)) return "поворот влево (на месте)";
        return "поворот вправо (на месте)";
    }

    // ---------------------------------------------------------------- значки и слова
    public static String symbol(String kind) {
        switch (kind) {
            case "fwd": return "↑";
            case "back": return "↓";
            case "left": return "←";
            case "right": return "→";
            case "pause": return "‖";
            case "blink": return "✦";
            case "color": return "●";
            case "speed": return "»";
            default: return "?";
        }
    }

    public static String word(String kind) {
        boolean en = Tr.en();
        switch (kind) {
            case "fwd": return en ? "forward" : "вперёд";
            case "back": return en ? "back" : "назад";
            case "left": return en ? "left" : "влево";
            case "right": return en ? "right" : "вправо";
            case "pause": return en ? "pause" : "пауза";
            case "color": return en ? "color" : "цвет";
            case "blink": return en ? "blink" : "мигнуть";
            case "speed": return en ? "speed" : "скорость";
            default: return kind;
        }
    }

    private static final Map<String, String> STEP_SYNONYMS = new HashMap<String, String>();
    private static final Map<String, String> HEADER_SYNONYMS = new HashMap<String, String>();

    static {
        String[][] steps = {
                {"вперёд", "fwd"}, {"вперед", "fwd"}, {"forward", "fwd"}, {"forwards", "fwd"},
                {"ahead", "fwd"}, {"up", "fwd"},
                {"назад", "back"}, {"back", "back"}, {"backward", "back"}, {"backwards", "back"},
                {"down", "back"},
                {"влево", "left"}, {"left", "left"},
                {"вправо", "right"}, {"right", "right"}, {"rght", "right"},
                {"пауза", "pause"}, {"pause", "pause"}, {"wait", "pause"},
                {"цвет", "color"}, {"color", "color"}, {"colour", "color"},
                {"мигнуть", "blink"}, {"blink", "blink"}, {"flash", "blink"},
                {"↑", "fwd"}, {"↓", "back"}, {"←", "left"}, {"→", "right"},
                {"‖", "pause"}, {"✦", "blink"}, {"●", "color"}, {"»", "speed"},
        };
        for (String[] p : steps) STEP_SYNONYMS.put(p[0], p[1]);
        HEADER_SYNONYMS.put("повтор", "repeat");
        HEADER_SYNONYMS.put("repeat", "repeat");
        HEADER_SYNONYMS.put("скорость", "speed");
        HEADER_SYNONYMS.put("speed", "speed");
    }

    // \w и \b в Python понимают кириллицу — пишем классы явно, чтобы JVM и Android
    // (у которых \w разный) разбирали одинаково.
    private static final String W = "[\\p{L}\\p{Nd}_]";
    private static final String UNIT =
            "(?:секунд" + W + "*|seconds?|сек|sec|с(?!" + W + ")|s(?!" + W + "))";
    private static final Pattern NUMBER_RE =
            Pattern.compile("^([0-9]+(?:[.,][0-9]+)?)(\\s*" + UNIT + ")?$");
    private static final Pattern TOKEN_RE = Pattern.compile(
            "[а-яa-z]+|[0-9]+(?:[.,][0-9]+)?(?:\\s*" + UNIT + ")?|[↑↓←→‖✦●»]");
    private static final Pattern DECIMAL_COMMA = Pattern.compile("(?<=[0-9]),(?=[0-9])");
    private static final Pattern X_BEFORE_DIGIT = Pattern.compile("x(?=[0-9])");
    private static final Pattern LINES = Pattern.compile(
            "\\r\\n|[\\n\\r\\u000B\\u000C\\u001C\\u001D\\u001E\\u0085\\u2028\\u2029]");

    /** Токен числа: «5» → (5, null) шагов, «1.2с» → (null, 1.2) секунды; иначе (null, null). */
    public static Object[] splitNumber(String token) {
        Matcher m = NUMBER_RE.matcher(token);
        if (!m.matches()) return new Object[]{null, null};
        String text = m.group(1);
        String unit = m.group(2);
        if (unit != null || text.contains(".") || text.contains(",")) {
            return new Object[]{null, Double.parseDouble(text.replace(',', '.'))};
        }
        try {
            return new Object[]{Integer.parseInt(text), null};
        } catch (NumberFormatException e) {
            // очень длинное число: Python принял бы его целиком — для текста
            // ошибки сохраняем запись, а как значение оно всё равно «вне 1..99»
            return new Object[]{Integer.MAX_VALUE, null, new java.math.BigInteger(text).toString()};
        }
    }

    /** Длительность для строки и файла: «1.234», «0.5», «2» (до миллисекунд). */
    public static String secsText(double seconds) {
        String s = Tr.fixed(seconds, 3);
        if (s.contains(".")) {
            int end = s.length();
            while (end > 0 && s.charAt(end - 1) == '0') end--;
            if (end > 0 && s.charAt(end - 1) == '.') end--;
            s = s.substring(0, end);
        }
        return s;
    }

    /** Макрос ли это: есть шаги с секундами или смена скорости по ходу. */
    public static boolean stepsAreTimed(List<Step> steps) {
        for (Step s : steps) {
            if (s.seconds != null || "speed".equals(s.kind)) return true;
        }
        return false;
    }

    /** Шаг значком для строки редактора: ↑5, ‖, ●3, ↑1.2с, »12. */
    public static String stepText(Step step) {
        String symbol = symbol(step.kind);
        if (step.seconds != null) {
            return symbol + secsText(step.seconds) + tr("с", "s");
        }
        if ("color".equals(step.kind) || "speed".equals(step.kind) || step.value != 1) {
            return symbol + step.value;
        }
        return symbol;
    }

    public static List<Step> copy(List<Step> steps) {
        List<Step> out = new ArrayList<Step>(steps.size());
        for (Step s : steps) out.add(s.copy());
        return out;
    }

    // ---------------------------------------------------------------- обратный проезд
    /** back — задним ходом (реверс и вперёд/назад, и влево/вправо); front — робота развернули. */
    public static String mirror(String mode, String kind) {
        if ("left".equals(kind)) return "right";
        if ("right".equals(kind)) return "left";
        if ("back".equals(mode)) {
            if ("fwd".equals(kind)) return "back";
            if ("back".equals(kind)) return "fwd";
        }
        return kind;
    }

    /**
     * Программа обратного проезда: те же участки пути в обратном порядке.
     * Свет и скорость ставятся там, где они менялись (см. reversed_steps в Python).
     *
     * @param baseLight номер цвета, который горит сейчас, или null — неизвестен
     * @param steps     готовый маршрут вместо editor.steps (частичный реверс) или null
     */
    public static List<Step> reversedSteps(ProgramEditor editor, String mode, boolean dropPauses,
                                           Integer baseLight, List<Step> steps) {
        List<Step> source = steps == null ? editor.steps : steps;
        List<Step> routeSteps = new ArrayList<Step>();
        List<Double> routeSeconds = new ArrayList<Double>();
        List<Integer> routeLight = new ArrayList<Integer>();
        List<Integer> routeSpeed = new ArrayList<Integer>();
        Integer light = null;
        int speed = editor.speed;
        for (Step step : source) {
            if ("color".equals(step.kind)) {
                light = step.value;
                continue;
            }
            if ("speed".equals(step.kind)) {
                speed = Tr.clamp(step.value, SPEED_MIN, SPEED_MAX);
                continue;
            }
            routeSteps.add(step);
            routeSeconds.add(editor.stepSeconds(step));
            routeLight.add(light);
            routeSpeed.add(speed);
        }
        List<Step> out = new ArrayList<Step>();
        Integer curLight = baseLight;
        int curSpeed = editor.speed;
        for (int i = routeSteps.size() - 1; i >= 0; i--) {
            Step step = routeSteps.get(i);
            if ("pause".equals(step.kind) && dropPauses) continue;
            Integer wantLight = routeLight.get(i) == null ? baseLight : routeLight.get(i);
            if (wantLight != null && !wantLight.equals(curLight)) {
                out.add(new Step("color", wantLight));
                curLight = wantLight;
            }
            int sp = routeSpeed.get(i);
            if (sp != curSpeed) {
                out.add(new Step("speed", sp));
                curSpeed = sp;
            }
            if ("blink".equals(step.kind)) {
                out.add(new Step("blink", step.value));
            } else {
                out.add(new Step(mirror(mode, step.kind), 1,
                        Tr.round(routeSeconds.get(i), STEP_PRECISION)));
            }
        }
        return out;
    }

    /** Реверс только проеханной части: done — проехано целиком, current/used — шаг на паузе. */
    public static List<Step> partialReverseSteps(List<Step> done, ProgramEditor editor, String mode,
                                                 Step current, double used, boolean dropPauses,
                                                 Integer baseLight) {
        List<Step> prefix = copy(done);
        if (current != null && isMove(current.kind)) {
            double seconds = Math.min(Math.min(Math.max(used, 0.0), editor.stepSeconds(current)),
                    MAX_STEP_SECONDS);
            if (seconds >= MIN_STEP_SECONDS) {
                prefix.add(new Step(current.kind, 1, Tr.round(seconds, STEP_PRECISION)));
            }
        }
        return reversedSteps(editor, mode, dropPauses, baseLight, prefix);
    }

    /** Склеить соседние движения одного вида: ↑16с + ↑4с → ↑20с. */
    public static List<Step> mergeMoves(List<Step> steps) {
        List<Step> out = new ArrayList<Step>();
        for (Step step : steps) {
            Step last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && isMove(step.kind) && last.kind.equals(step.kind)
                    && step.seconds != null && last.seconds != null) {
                out.set(out.size() - 1, new Step(step.kind, 1,
                        Tr.round(last.seconds + step.seconds, STEP_PRECISION)));
            } else {
                out.add(step.copy());
            }
        }
        return out;
    }

    /** Скорость и цвет в конце готового маршрута: {speed, led-or-null}. */
    public static Object[] routeEndState(List<Step> steps, int speed, Integer led) {
        for (Step step : steps) {
            if ("speed".equals(step.kind)) {
                speed = Tr.clamp(step.value, SPEED_MIN, SPEED_MAX);
            } else if ("color".equals(step.kind)) {
                led = step.value;
            }
        }
        return new Object[]{speed, led};
    }

    // ---------------------------------------------------------------- разбор файла
    public static final class Parsed {
        public final List<Step> steps;
        public final int repeat;
        public final Integer speed;
        public final List<String> errors;

        Parsed(List<Step> steps, int repeat, Integer speed, List<String> errors) {
            this.steps = steps;
            this.repeat = repeat;
            this.speed = speed;
            this.errors = errors;
        }
    }

    /**
     * Прощающий парсер файла: русский и английский, е/ё, регистр, «× x *»,
     * запятые, значки действий; «#» — комментарий. Число — шаги, «1.2с» — секунды.
     */
    public static Parsed parse(String text, int maxSteps) {
        List<Step> steps = new ArrayList<Step>();
        int repeat = 1;
        Integer speed = null;
        List<String> errors = new ArrayList<String>();
        String[] lines = LINES.split(text);
        for (int idx = 0; idx < lines.length; idx++) {
            int lineno = idx + 1;
            String raw = lines[idx];
            if (lineno == 1) {
                while (raw.startsWith("\ufeff")) raw = raw.substring(1);
            }
            int hash = raw.indexOf('#');
            String line = (hash >= 0 ? raw.substring(0, hash) : raw)
                    .toLowerCase(Locale.ROOT).replace("ё", "е");
            line = DECIMAL_COMMA.matcher(line).replaceAll(".");
            line = line.replace("×", " ").replace("*", " ").replace(",", " ");
            line = X_BEFORE_DIGIT.matcher(line).replaceAll(" ");
            List<String> tokens = new ArrayList<String>();
            Matcher m = TOKEN_RE.matcher(line);
            while (m.find()) tokens.add(m.group());
            int i = 0;
            while (i < tokens.size()) {
                String tok = tokens.get(i);
                String kind = STEP_SYNONYMS.get(tok);
                String header = HEADER_SYNONYMS.get(tok);
                if (kind == null && header == null) {
                    Object[] ns = splitNumber(tok);
                    if (ns[0] != null || ns[1] != null) {
                        errors.add(tr("строка " + lineno + ": число " + tok + " без команды",
                                "line " + lineno + ": number " + tok + " without a command"));
                    } else {
                        errors.add(tr("строка " + lineno + ": не понимаю «" + tok + "»",
                                "line " + lineno + ": don't understand «" + tok + "»"));
                    }
                    i++;
                    continue;
                }
                Integer number = null;
                Double seconds = null;
                String numberText = null;
                if (i + 1 < tokens.size()) {
                    Object[] ns = splitNumber(tokens.get(i + 1));
                    number = (Integer) ns[0];
                    seconds = (Double) ns[1];
                    if (ns.length > 2) numberText = (String) ns[2];
                    if (number != null || seconds != null) i++;
                }
                i++;
                if ("repeat".equals(header)) {
                    if (number == null || number < 1 || number > 99) {
                        errors.add(tr("строка " + lineno + ": «" + tok + "» требует число 1..99",
                                "line " + lineno + ": «" + tok + "» needs a number 1..99"));
                    } else {
                        repeat = number;
                    }
                    continue;
                }
                if ("speed".equals(header) || "speed".equals(kind)) {
                    if (number == null || number < 1 || number > SPEED_MAX) {
                        errors.add(tr("строка " + lineno + ": «" + tok + "» требует число 1.." + SPEED_MAX,
                                "line " + lineno + ": «" + tok + "» needs a number 1.." + SPEED_MAX));
                    } else if (!steps.isEmpty()) {
                        steps.add(new Step("speed", number));
                    } else {
                        speed = number;
                    }
                    continue;
                }
                if ("color".equals(kind)) {
                    if (seconds != null) {
                        errors.add(tr("строка " + lineno + ": «цвет» не бывает в секундах",
                                "line " + lineno + ": «color» is not measured in seconds"));
                        continue;
                    }
                    if (number == null || number < 0 || number > 8) {
                        errors.add(tr("строка " + lineno + ": «" + tok + "» требует число 0..8",
                                "line " + lineno + ": «" + tok + "» needs a number 0..8"));
                        continue;
                    }
                } else if (seconds != null) {
                    if ("blink".equals(kind)) {
                        errors.add(tr("строка " + lineno + ": «мигнуть» не бывает в секундах",
                                "line " + lineno + ": «blink» is not measured in seconds"));
                        continue;
                    }
                    if (seconds < MIN_STEP_SECONDS || seconds > MAX_STEP_SECONDS) {
                        errors.add(tr("строка " + lineno + ": «" + tok + " " + secsText(seconds) + "с» — от "
                                        + secsText(MIN_STEP_SECONDS) + " до " + secsText(MAX_STEP_SECONDS) + " с",
                                "line " + lineno + ": «" + tok + " " + secsText(seconds) + "s» — from "
                                        + secsText(MIN_STEP_SECONDS) + " to " + secsText(MAX_STEP_SECONDS) + " s"));
                        continue;
                    }
                    steps.add(new Step(kind, 1, Tr.round(seconds, STEP_PRECISION)));
                    continue;
                } else {
                    if (number == null) number = 1;
                    if (number < 1 || number > 99) {
                        String nt = numberText != null ? numberText : String.valueOf(number);
                        errors.add(tr("строка " + lineno + ": «" + tok + " " + nt + "» — допустимо 1..99",
                                "line " + lineno + ": «" + tok + " " + nt + "» — allowed 1..99"));
                        continue;
                    }
                }
                steps.add(new Step(kind, number));
            }
        }
        if (maxSteps > 0 && steps.size() > maxSteps) {
            errors.add(tr("в программе " + steps.size() + " команд, а лимит " + maxSteps + " (--max-steps)",
                    "the program has " + steps.size() + " steps, limit is " + maxSteps + " (--max-steps)"));
        }
        return new Parsed(steps, repeat, speed, errors);
    }
}
