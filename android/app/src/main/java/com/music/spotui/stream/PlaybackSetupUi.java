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

import android.app.AlertDialog;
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

final class PlaybackSetupUi {
    static final int BACKGROUND = 0xff182225;
    static final int SURFACE = 0xff202b2f;
    static final int OUTLINE = 0xff405158;
    static final int TEXT = 0xffc8ecfa;
    static final int MUTED = 0xffa6bcc6;
    static final int ACCENT = 0xffbeebff;
    private PlaybackSetupUi() { }
    static int dp(Context context, int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    static TextView text(Context context, String value, int size, boolean bold) {
        TextView view = new TextView(context); Lang.setText(view, value); view.setTextSize(size); view.setTextColor(ThemeStore.map(TEXT));
        if (bold) { view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); }
        view.setLineSpacing(dp(context, 3), 1f); return view;
    }
    static LinearLayout column(Context context, int padding) {
        LinearLayout view = new LinearLayout(context); view.setOrientation(LinearLayout.VERTICAL);
        int gap = dp(context, padding); view.setPadding(gap, gap, gap, gap); return view;
    }
    static GradientDrawable shape(Context context, int color, int radius, boolean border) {
        GradientDrawable result = new GradientDrawable(); result.setColor(color); result.setCornerRadius(dp(context, radius));
        if (border) { result.setStroke(dp(context, 1), ThemeStore.map(OUTLINE)); } return result;
    }
    static Button button(Context context, String label, boolean primary, Runnable click) {
        Button view = new Button(context); Lang.setText(view, label); view.setAllCaps(false); view.setTextSize(15);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); view.setTextColor(primary ? ThemeStore.map(BACKGROUND) : ThemeStore.map(ACCENT));
        view.setGravity(Gravity.CENTER); view.setMinHeight(dp(context, 52)); view.setMinimumHeight(dp(context, 52));
        view.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12));
        view.setBackgroundTintList(null); view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x30405158),
                shape(context, primary ? ThemeStore.map(ACCENT) : ThemeStore.map(SURFACE), 16, !primary), null));
        view.setOnClickListener(value -> click.run()); return view;
    }
    static void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(parent.getContext(), margin); parent.addView(child, layout);
    }
    static void roles(Context context, LinearLayout parent, String playback) {
        role(context, parent, "01  Your library", "Primary account · playlists, likes and browsing");
        role(context, parent, "02  Your playback", playback);
    }
    static void role(Context context, LinearLayout parent, String heading, String detail) {
        LinearLayout card = column(context, 16); card.setBackground(shape(context, ThemeStore.map(SURFACE), 18, true));
        card.addView(text(context, heading, 16, true)); TextView description = text(context, detail, 14, false);
        description.setTextColor(ThemeStore.map(MUTED)); add(card, description, 6); add(parent, card, 12);
    }
    static AlertDialog prompt(Context context, String heading, String detail, String accept, Runnable action,
            String cancel, Runnable cancelAction) {
        LinearLayout body = column(context, 24); body.setBackground(shape(context, ThemeStore.map(BACKGROUND), 24, true));
        TextView brand = text(context, "Spotishit", 14, true); brand.setTextColor(ThemeStore.map(ACCENT)); body.addView(brand);
        add(body, text(context, heading, 24, true), 16); TextView description = text(context, detail, 15, false);
        description.setTextColor(ThemeStore.map(MUTED)); add(body, description, 12);
        AlertDialog dialog = new AlertDialog.Builder(context).setView(body).create();
        add(body, button(context, accept, true, () -> { dialog.dismiss(); action.run(); }), 24);
        add(body, button(context, cancel, false, () -> { dialog.dismiss(); if (cancelAction != null) { cancelAction.run(); } }), 10);
        dialog.setOnShowListener(value -> { if (dialog.getWindow() != null) { dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent); } });
        return dialog;
    }
}
