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
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.TextView;

/**
 * The large title at the top of a Settings page, on at most two lines. Where one of its words has no
 * room on a line, or the title none on two lines, as with large text on a small phone, the text gets
 * smaller until it is whole.
 */
final class PageTitle extends TextView {
    private static final int LINES = 2;

    /** The smallest size, as a share of the usual one. */
    private static final float LEAST = 0.5f;

    private final float usual;

    PageTitle(Context c) {
        super(c);
        SettingsKit.style(this, 30, 2, SettingsKit.TEXT);
        usual = getTextSize();
        setMaxLines(LINES);
        setEllipsize(TextUtils.TruncateAt.END);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int line = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && line > 0) {
            float size = usual;
            float step = getResources().getDisplayMetrics().density;
            while (size - step >= usual * LEAST && !whole(size, line)) size -= step;
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    /** Whether a text of [size] pixels shows all of its words on lines that are [line] pixels wide. */
    private boolean whole(float size, int line) {
        TextPaint paint = new TextPaint(getPaint());
        paint.setTextSize(size);
        CharSequence text = getText();
        for (String word : text.toString().split("\\s+")) {
            if (Layout.getDesiredWidth(word, paint) > line) return false;
        }
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, line)
                .setBreakStrategy(getBreakStrategy()).setHyphenationFrequency(getHyphenationFrequency())
                .build().getLineCount() <= LINES;
    }
}
