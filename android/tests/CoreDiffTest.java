// SPDX-License-Identifier: GPL-3.0-only
import io.github.xelorr.apitorwasd.core.*;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Сверка Java-ядра с apitor_remote.py: читает cases.txt (gen_cases.py) и
 * сравнивает парсер, редактор, реверс, продолжение и макрос строка в строку.
 */
public final class CoreDiffTest {
    static String unhex(String h) throws Exception {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        return new String(b, "UTF-8");
    }

    static String fmt(List<Step> steps) {
        StringBuilder sb = new StringBuilder();
        for (Step s : steps) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s.kind).append(':').append(s.value).append(':')
                    .append(s.seconds == null ? "-" : Tr.fixed(s.seconds, 6));
        }
        return sb.toString();
    }

    static String py(Integer v) {
        return v == null ? "None" : String.valueOf(v);
    }

    static ProgramEditor editorFrom(int speed, String text) {
        Program.Parsed p = Program.parse(text, 0);
        ProgramEditor ed = new ProgramEditor(Program.DEFAULT_STEP_TIME, Program.DEFAULT_TURN_TIME,
                Program.DEFAULT_PAUSE_TIME, Program.DEFAULT_BLINK_TIME, 0, speed);
        ed.setProgram(p.steps, p.repeat, p.speed);
        return ed;
    }

    static Integer optInt(String s) {
        return "None".equals(s) ? null : Integer.valueOf(s);
    }

    static String run(String kind, String in) {
        if ("parse".equals(kind)) {
            int nl = in.indexOf('\n');
            Program.Parsed p = Program.parse(in.substring(nl + 1), Integer.parseInt(in.substring(0, nl)));
            return fmt(p.steps) + "|" + p.repeat + "|" + py(p.speed) + "|" + Tr.join("\n", p.errors);
        }
        if ("editor".equals(kind)) {
            String[] parts = in.split("\\|", 3);
            ProgramEditor ed = new ProgramEditor(Program.DEFAULT_STEP_TIME, Program.DEFAULT_TURN_TIME,
                    Program.DEFAULT_PAUSE_TIME, Program.DEFAULT_BLINK_TIME, Integer.parseInt(parts[0]),
                    Integer.parseInt(parts[1]));
            List<String> outs = new ArrayList<String>();
            for (String kv : parts[2].split("\t", -1)) {
                int eq = kv.indexOf('=');
                double now = Double.parseDouble(kv.substring(0, eq));
                EditorResult r = ed.key(kv.substring(eq + 1), now);
                outs.add(r == null ? "None" : r.action + "~" + r.text);
            }
            outs.add(ed.line());
            outs.add(ed.serialize());
            outs.add(Tr.fixed(ed.estimate(), 6));
            return Tr.join("\n", outs);
        }
        if ("reverse".equals(kind)) {
            String[] p = in.split("\\|", 5);
            ProgramEditor ed = editorFrom(Integer.parseInt(p[0]), p[4]);
            return fmt(Program.reversedSteps(ed, p[1], "1".equals(p[2]), optInt(p[3]), null));
        }
        if ("partial".equals(kind)) {
            String[] p = in.split("\\|", 8);
            ProgramEditor ed = editorFrom(Integer.parseInt(p[0]), p[7]);
            int idx = Integer.parseInt(p[4]);
            List<Step> done = new ArrayList<Step>(ed.steps.subList(0, idx));
            Step current = "1".equals(p[5]) ? ed.steps.get(idx) : null;
            return fmt(Program.partialReverseSteps(done, ed, p[1], current, Double.parseDouble(p[6]),
                    "1".equals(p[2]), optInt(p[3])));
        }
        if ("resume".equals(kind)) {
            String[] p = in.split("\\|", 5);
            ProgramEditor ed = editorFrom(Integer.parseInt(p[0]), p[4]);
            ResumeInfo info = new ResumeInfo(ed.steps, Integer.parseInt(p[1]), Double.parseDouble(p[2]), ed,
                    "editor", ed.speed, null, ed.repeat, Integer.parseInt(p[3]));
            return fmt(info.remaining()) + "|" + fmt(info.remainingAll()) + "|"
                    + fmt(Program.mergeMoves(info.remainingAll()));
        }
        if ("macro".equals(kind)) {
            String[] p = in.split("\\|", 2);
            MacroRecorder m = new MacroRecorder();
            m.start(Integer.parseInt(p[0]));
            List<Step> res = null;
            for (String op : p[1].split(";")) {
                String[] a = op.split(",");
                if ("move".equals(a[0])) {
                    m.move("None".equals(a[1]) ? null : a[1], Double.parseDouble(a[2]), Integer.parseInt(a[3]));
                } else if ("event".equals(a[0])) {
                    m.event(a[1], Integer.parseInt(a[2]), Double.parseDouble(a[3]));
                } else if ("speed".equals(a[0])) {
                    m.speedChanged(Integer.parseInt(a[1]), Double.parseDouble(a[2]));
                } else {
                    res = m.stop(Double.parseDouble(a[1]));
                }
            }
            return fmt(res);
        }
        throw new IllegalArgumentException(kind);
    }

    public static void main(String[] args) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(args[0]), "UTF-8"));
        int total = 0, failed = 0;
        String line;
        while ((line = r.readLine()) != null) {
            if (line.isEmpty()) continue;
            String[] f = line.split(" ", -1);
            Tr.lang = f[1];
            String in = unhex(f[2]);
            String exp = f.length > 3 ? unhex(f[3]) : "";
            String got;
            try {
                got = run(f[0], in);
            } catch (Exception e) {
                got = "EXCEPTION " + e;
            }
            total++;
            if (!got.equals(exp)) {
                failed++;
                if (failed <= 8) {
                    System.out.println("FAIL " + f[0] + " [" + f[1] + "]\n  in:  " + in.replace("\n", "⏎")
                            + "\n  exp: " + exp.replace("\n", "⏎") + "\n  got: " + got.replace("\n", "⏎"));
                }
            }
        }
        System.out.println("core diff: " + (total - failed) + "/" + total + " ok");
        if (failed > 0) System.exit(1);
    }
}
