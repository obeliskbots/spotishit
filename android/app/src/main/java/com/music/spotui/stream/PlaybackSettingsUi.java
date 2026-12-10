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
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

public final class PlaybackSettingsUi {
    static final int BRAND = 0xffff5364;
    private static Typeface regular;
    private static Typeface bold;
    private static Typeface title;

    private PlaybackSettingsUi() {
    }

    public static Typeface font(Context context, int weight) {
        if (regular == null) {
            regular = load(context, com.music.spotui.R.font.montserrat_regular, Typeface.create("sans-serif", Typeface.NORMAL));
            bold = load(context, com.music.spotui.R.font.montserrat_bold, Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title = load(context, com.music.spotui.R.font.montserrat_extrabold, Typeface.create("sans-serif", Typeface.BOLD));
        }
        return weight == 2 ? title : weight == 1 ? bold : regular;
    }

    private static Typeface load(Context context, int id, Typeface fallback) {
        try {
            Typeface value = context.getResources().getFont(id);
            return value == null ? fallback : value;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    static TextView text(Context context, String value, int size, int weight, int color) {
        TextView view = new TextView(context);
        Lang.setText(view, value);
        view.setTextSize(size == 19 ? 16 : size == 15 ? 13 : size);
        view.setTextColor(color);
        view.setTypeface(font(context, weight));
        view.setIncludeFontPadding(false);
        view.setLineSpacing(PlaybackSetupUi.dp(context, 2), 1f);
        return view;
    }

    static void section(Context context, LinearLayout column, String label) {
        View line = new View(context); line.setBackgroundColor(ThemeStore.map(0xff344044));
        LinearLayout.LayoutParams divider = new LinearLayout.LayoutParams(-1, Math.max(1, PlaybackSetupUi.dp(context, 1)));
        divider.topMargin = PlaybackSetupUi.dp(context, 12); column.addView(line, divider);
        TextView view = text(context, label, 16, 1, ThemeStore.map(PlaybackSetupUi.TEXT));
        view.setPadding(PlaybackSetupUi.dp(context, 20), PlaybackSetupUi.dp(context, 12), PlaybackSetupUi.dp(context, 20), PlaybackSetupUi.dp(context, 10));
        column.addView(view, new LinearLayout.LayoutParams(-1, -2));
    }

    static LinearLayout card(Context context) {
        LinearLayout card = new LinearLayout(context); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(PlaybackSetupUi.dp(context, 20), 0, PlaybackSetupUi.dp(context, 20), 0); return card;
    }

    static void divider(Context context, LinearLayout card) {
        View line = new View(context);
        line.setBackgroundColor(0xff33424a);
        card.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, PlaybackSetupUi.dp(context, 1))));
    }

    static android.widget.Button button(Context context, String label, boolean primary, Runnable click) {
        android.widget.Button view = new android.widget.Button(context);
        Lang.setText(view, label);
        view.setAllCaps(false);
        view.setTextSize(14);
        view.setTypeface(font(context, 1));
        view.setTextColor(primary ? 0xffffffff : ThemeStore.map(BRAND));
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(PlaybackSetupUi.dp(context, 48));
        view.setMinimumHeight(PlaybackSetupUi.dp(context, 48));
        view.setStateListAnimator(null);
        view.setBackgroundTintList(null);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(primary ? ThemeStore.map(BRAND) : ThemeStore.map(PlaybackSetupUi.SURFACE));
        shape.setCornerRadius(PlaybackSetupUi.dp(context, 24));
        view.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x40ffffff), shape, null));
        view.setOnClickListener(value -> click.run());
        return view;
    }

    static void place(Context context, LinearLayout card, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = PlaybackSetupUi.dp(context, top);
        params.bottomMargin = PlaybackSetupUi.dp(context, 12);
        card.addView(child, params);
    }

    static TextView status(Context context) {
        TextView view = text(context, "", 15, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
        view.setCompoundDrawablePadding(PlaybackSetupUi.dp(context, 10));
        view.setPadding(0, PlaybackSetupUi.dp(context, 16), 0, PlaybackSetupUi.dp(context, 16));
        return view;
    }

    static void dot(Context context, TextView view, boolean live) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(live ? ThemeStore.map(BRAND) : ThemeStore.map(PlaybackSetupUi.OUTLINE));
        int size = PlaybackSetupUi.dp(context, 8);
        dot.setSize(size, size);
        dot.setBounds(0, 0, size, size);
        view.setCompoundDrawables(dot, null, null, null);
    }

    static Switch toggle(Context context, LinearLayout card, String heading, String detail, boolean checked,
            CompoundButton.OnCheckedChangeListener listener) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(PlaybackSetupUi.dp(context, 64));
        row.setPadding(0, PlaybackSetupUi.dp(context, 12), 0, PlaybackSetupUi.dp(context, 12));
        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(context, heading, 19, 2, ThemeStore.map(PlaybackSetupUi.TEXT));
        labels.addView(name);
        if (detail != null && !detail.isEmpty()) {
            TextView description = text(context, detail, 15, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
            description.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
            gap.topMargin = PlaybackSetupUi.dp(context, 4);
            labels.addView(description, gap);
        }
        LinearLayout.LayoutParams weight = new LinearLayout.LayoutParams(0, -2, 1f);
        weight.rightMargin = PlaybackSetupUi.dp(context, 12);
        row.addView(labels, weight);
        Switch control = new Switch(context);
        control.setChecked(checked);
        int[][] states = {{-android.R.attr.state_enabled, android.R.attr.state_checked}, {-android.R.attr.state_enabled}, {android.R.attr.state_checked}, {}};
        control.setThumbTintList(new ColorStateList(states, new int[] {0xffc9d2d6, 0xff4a5a61, 0xffffffff, ThemeStore.map(0xff829aa5)}));
        control.setTrackTintList(new ColorStateList(states, new int[] {0x88ff5364, 0xff1b2427, 0xccff5364, 0xff2c393e}));
        control.setOnCheckedChangeListener(listener);
        Lang.describe(control, heading);
        row.addView(control, new LinearLayout.LayoutParams(-2, -2));
        row.setOnClickListener(view -> { if (control.isEnabled()) { control.toggle(); } });
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return control;
    }

    static void detail(Switch control, String text) {
        View row = (View) control.getParent();
        if (!(row instanceof LinearLayout) || !(((LinearLayout) row).getChildAt(0) instanceof LinearLayout)) { return; }
        LinearLayout labels = (LinearLayout) ((LinearLayout) row).getChildAt(0);
        if (labels.getChildCount() > 1 && labels.getChildAt(1) instanceof TextView) {
            Lang.setText(((TextView) labels.getChildAt(1)), text);
            return;
        }
        Context context = control.getContext();
        TextView description = text(context, text, 15, 0, ThemeStore.map(PlaybackSetupUi.MUTED));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = PlaybackSetupUi.dp(context, 8);
        labels.addView(description, gap);
    }

    static void enabled(Switch control, boolean value) {
        control.setEnabled(value);
        View row = (View) control.getParent();
        if (row != null) { row.setAlpha(value ? 1f : 0.45f); }
    }

    static void add(Context context, LinearLayout column, View card) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = PlaybackSetupUi.dp(context, 12);
        params.leftMargin = 0;
        params.rightMargin = 0;
        params.bottomMargin = PlaybackSetupUi.dp(context, 8);
        column.addView(card, params);
    }
}
