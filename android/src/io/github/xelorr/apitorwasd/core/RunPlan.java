// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

import java.util.List;

/** Что запускаем: шаги, скорость, повтор и вид прогона (порт RunPlan). */
public final class RunPlan {
    public final List<Step> steps;
    public final int speed;
    public final int repeat;
    /** null — обычный прогон, "back" — задним ходом, "front" — робота развернули. */
    public final String rev;
    public final boolean dropPauses;
    public final boolean partial;
    public final ProgramEditor editor;
    /** "editor" или "once". */
    public final String source;
    public final ResumeInfo origin;

    public RunPlan(List<Step> steps, int speed, int repeat, String rev, boolean dropPauses,
                   boolean partial, ProgramEditor editor, String source, ResumeInfo origin) {
        this.steps = steps;
        this.speed = speed;
        this.repeat = repeat;
        this.rev = rev;
        this.dropPauses = dropPauses;
        this.partial = partial;
        this.editor = editor;
        this.source = source == null ? "editor" : source;
        this.origin = origin;
    }
}
