/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.stream;

import android.content.Context;
import android.text.Layout;
import android.text.StaticLayout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * A title with its value at the end of the line. The value takes the room that the title leaves;
 * beside a long title it gets a share of the line. Where the title would then be cut or broken
 * inside a word, as with large text on a small phone, the value stands beneath it instead.
 */
final class TitleAndValue extends ViewGroup {
    private final View titles;
    private final TextView title;
    private final TextView value;
    private final int gap;
    private final float share;
    private boolean beneath;

    /**
     * [titles] is the view that holds [title], or the title itself. [gap] pixels lie between it and
     * [value], which gets at least [share] of the line when it needs that much.
     */
    TitleAndValue(Context c, View titles, TextView title, TextView value, int gap, float share) {
        super(c);
        this.titles = titles;
        this.title = title;
        this.value = value;
        this.gap = gap;
        this.share = share;
        addView(titles);
        addView(value);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int line = MeasureSpec.getSize(widthSpec);
        int left = line;
        beneath = false;
        if (value.getVisibility() != GONE) {
            int room = Math.max(0, line - gap);
            int whole = (int) Math.ceil(Layout.getDesiredWidth(title.getText(), title.getPaint()));
            measureValue(Math.max(room - whole, Math.round(room * share)));
            left = room - value.getMeasuredWidth();
            beneath = !readable(left);
            if (beneath) {
                measureValue(line);
                left = line;
            }
        }
        titles.measure(MeasureSpec.makeMeasureSpec(left, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED);
        int high = value.getVisibility() == GONE ? 0 : value.getMeasuredHeight();
        setMeasuredDimension(
                line, beneath ? titles.getMeasuredHeight() + high : Math.max(titles.getMeasuredHeight(), high));
    }

    private void measureValue(int most) {
        value.measure(MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
    }

    /** Whether the title shows all of its words, each on one line, when it is [width] pixels wide. */
    private boolean readable(int width) {
        CharSequence text = title.getText();
        for (String word : text.toString().split("\\s+")) {
            if (title.getPaint().measureText(word) > width) return false;
        }
        return StaticLayout.Builder.obtain(text, 0, text.length(), title.getPaint(), Math.max(1, width)).build().getLineCount()
                <= title.getMaxLines();
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        place(titles, false, beneath ? 0 : (b - t - titles.getMeasuredHeight()) / 2);
        if (value.getVisibility() == GONE) return;
        place(value, !beneath, beneath ? titles.getMeasuredHeight() : (b - t - value.getMeasuredHeight()) / 2);
    }

    private void place(View view, boolean atEnd, int top) {
        boolean onRight = atEnd != (getLayoutDirection() == LAYOUT_DIRECTION_RTL);
        int x = onRight ? getWidth() - view.getMeasuredWidth() : 0;
        view.layout(x, top, x + view.getMeasuredWidth(), top + view.getMeasuredHeight());
    }
}
