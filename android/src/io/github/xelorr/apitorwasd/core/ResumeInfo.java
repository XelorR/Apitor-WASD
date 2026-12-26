// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.util.ArrayList;
import java.util.List;

/** Где остановился прогон и что делать, если на паузе нажать Enter (порт ResumeInfo). */
public final class ResumeInfo {
    public final List<Step> steps;
    public final int index;
    public final double used;
    public final ProgramEditor editor;
    public final String source;
    public final Integer speed;
    public final Integer led;
    public final int repeat;
    public final int rep;

    public ResumeInfo(List<Step> steps, int index, double used, ProgramEditor editor) {
        this(steps, index, used, editor, "editor", null, null, 1, 1);
    }

    public ResumeInfo(List<Step> steps, int index, double used, ProgramEditor editor, String source,
                      Integer speed, Integer led, int repeat, int rep) {
        this.steps = Program.copy(steps);
        this.index = Tr.clamp(index, 0, this.steps.size());
        this.used = Math.max(0.0, used);
        this.editor = editor;
        this.source = source;
        this.speed = speed;
        this.led = led;
        this.repeat = Math.max(1, repeat);
        this.rep = Tr.clamp(rep, 1, this.repeat);
    }

    /** Остаток текущего круга от точки паузы (шаг и всё, что после него). */
    public List<Step> remaining() {
        if (index >= steps.size()) return new ArrayList<Step>();
        Step current = steps.get(index);
        double duration = editor.stepSeconds(current);
        List<Step> out = new ArrayList<Step>();
        double u = Math.min(used, duration);
        if (Program.isMove(current.kind)) {
            double left = duration - u;
            if (left >= Program.MIN_STEP_SECONDS) {
                out.add(new Step(current.kind, 1, Tr.round(left, Program.STEP_PRECISION)));
            }
        } else if ("pause".equals(current.kind)) {
            double left = duration - u;
            if (left >= Program.MIN_PAUSE_SECONDS) {
                out.add(new Step("pause", 1, Tr.round(left, Program.STEP_PRECISION)));
            }
        }
        for (int i = index + 1; i < steps.size(); i++) out.add(steps.get(i).copy());
        return Program.mergeMoves(out);
    }

    /** Остаток текущего круга и все оставшиеся повторы программы. */
    public List<Step> remainingAll() {
        List<Step> out = remaining();
        for (int r = 0; r < repeat - rep; r++) {
            for (Step s : steps) out.add(s.copy());
        }
        return Program.mergeMoves(out);
    }
}
