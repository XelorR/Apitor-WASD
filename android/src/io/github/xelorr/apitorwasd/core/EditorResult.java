// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

/** Ответ редактора на клавишу: line | note | warn | run | save | load | remote. */
public final class EditorResult {
    public final String action;
    public final String text;

    public EditorResult(String action) {
        this(action, "");
    }

    public EditorResult(String action, String text) {
        this.action = action;
        this.text = text;
    }
}
