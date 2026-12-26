// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.app;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Ряды клавиш с переносом: столько, сколько влезает по ширине. */
final class FlowLayout extends ViewGroup {
    private final int gap;

    FlowLayout(Context c) {
        super(c);
        gap = (int) (4 * c.getResources().getDisplayMetrics().density);
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int width = MeasureSpec.getSize(wSpec);
        if (MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED) width = Integer.MAX_VALUE;
        int x = getPaddingLeft(), y = getPaddingTop(), rowH = 0, maxX = 0;
        int limit = width - getPaddingRight();
        for (int i = 0; i < getChildCount(); i++) {
            View ch = getChildAt(i);
            if (ch.getVisibility() == GONE) continue;
            ch.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int w = ch.getMeasuredWidth(), h = ch.getMeasuredHeight();
            if (x > getPaddingLeft() && x + w > limit) {
                x = getPaddingLeft();
                y += rowH + gap;
                rowH = 0;
            }
            x += w + gap;
            maxX = Math.max(maxX, x);
            rowH = Math.max(rowH, h);
        }
        int totalH = y + rowH + getPaddingBottom();
        int w = MeasureSpec.getMode(wSpec) == MeasureSpec.UNSPECIFIED ? maxX : MeasureSpec.getSize(wSpec);
        setMeasuredDimension(w, resolveSize(totalH, hSpec));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = r - l;
        int x = getPaddingLeft(), y = getPaddingTop(), rowH = 0;
        int limit = width - getPaddingRight();
        for (int i = 0; i < getChildCount(); i++) {
            View ch = getChildAt(i);
            if (ch.getVisibility() == GONE) continue;
            int w = ch.getMeasuredWidth(), h = ch.getMeasuredHeight();
            if (x > getPaddingLeft() && x + w > limit) {
                x = getPaddingLeft();
                y += rowH + gap;
                rowH = 0;
            }
            ch.layout(x, y, x + w, y + h);
            x += w + gap;
            rowH = Math.max(rowH, h);
        }
    }
}
