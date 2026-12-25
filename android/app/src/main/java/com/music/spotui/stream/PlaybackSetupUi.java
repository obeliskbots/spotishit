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
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The parts that the pages for signing in to the playback account are made of. The colours are
 * those of the first theme; {@link ThemeStore#map} gives the ones of the chosen theme.
 */
final class PlaybackSetupUi {
    static final int BACKGROUND = 0xff182225;
    static final int SURFACE = 0xff202b2f;
    static final int OUTLINE = 0xff405158;
    static final int TEXT = 0xffc8ecfa;
    static final int MUTED = 0xffa6bcc6;
    static final int ACCENT = 0xffbeebff;
    private static final int PRESSED = 0x30405158;

    private PlaybackSetupUi() {}

    static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** A line or paragraph of the app's own text; [size] is in sp. */
    static TextView text(Context context, String value, int size, boolean bold) {
        TextView view = new TextView(context);
        Lang.setText(view, value);
        view.setTextSize(size);
        view.setTextColor(ThemeStore.map(TEXT));
        if (bold) {
            view.setTypeface(medium());
        }
        view.setLineSpacing(dp(context, 3), 1f);
        return view;
    }

    private static Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    /** Parts below each other, with [padding] dp around them. */
    static LinearLayout column(Context context, int padding) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        int gap = dp(context, padding);
        view.setPadding(gap, gap, gap, gap);
        return view;
    }

    private static GradientDrawable shape(Context context, int color, int radius, boolean border) {
        GradientDrawable result = new GradientDrawable();
        result.setColor(color);
        result.setCornerRadius(dp(context, radius));
        if (border) {
            result.setStroke(dp(context, 1), ThemeStore.map(OUTLINE));
        }
        return result;
    }

    /** A button for the whole width; the [primary] one is filled with the accent. */
    static Button button(Context context, String label, boolean primary, Runnable click) {
        Button view = new Button(context);
        Lang.setText(view, label);
        view.setAllCaps(false);
        view.setTextSize(15);
        view.setTypeface(medium());
        view.setTextColor(ThemeStore.map(primary ? BACKGROUND : ACCENT));
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(context, 52));
        view.setMinimumHeight(dp(context, 52));
        view.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12));
        view.setBackgroundTintList(null);
        view.setStateListAnimator(null);
        int fill = ThemeStore.map(primary ? ACCENT : SURFACE);
        view.setBackground(
                new RippleDrawable(
                        ColorStateList.valueOf(PRESSED),
                        shape(context, fill, 16, !primary),
                        null));
        view.setOnClickListener(clicked -> click.run());
        return view;
    }

    /** Adds [child] to [parent] in its full width, [margin] dp below the part before. */
    static void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(parent.getContext(), margin);
        parent.addView(child, layout);
    }

    /** Adds two cards that say what each account is for; [playback] describes the second one. */
    static void roles(Context context, LinearLayout parent, String playback) {
        String library = "Primary account · playlists, likes and browsing";
        role(context, parent, "01  Your library", library);
        role(context, parent, "02  Your playback", playback);
    }

    /** Adds a card with the title [heading] and the line [detail]. */
    static void role(Context context, LinearLayout parent, String heading, String detail) {
        LinearLayout card = column(context, 16);
        card.setBackground(shape(context, ThemeStore.map(SURFACE), 18, true));
        card.addView(text(context, heading, 16, true));
        TextView description = text(context, detail, 14, false);
        description.setTextColor(ThemeStore.map(MUTED));
        add(card, description, 6);
        add(parent, card, 12);
    }
}
