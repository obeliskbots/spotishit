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
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** Shared helpers of the Settings pages: the app font, text views, and rows in the [SettingsKit] style. */
public final class PlaybackSettingsUi {
    static final int BRAND = 0xffff5364;

    private PlaybackSettingsUi() {
    }

    public static Typeface font(Context context, int weight) {
        return com.music.spotui.ui.theme.AppFonts.face(context, weight == 2 ? 800 : weight == 1 ? 700 : 400, weight == 2);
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

    /** A section header in the Settings style ([SettingsKit#header]). */
    static void section(Context context, LinearLayout column, String label) {
        SettingsKit.header(column, label);
    }

    /** A group for rows, added to a page with [add]. */
    static LinearLayout card(Context context) {
        return new SettingsKit.Group(context);
    }

    /** Groups draw their own hairlines between rows; a divider is only drawn outside a group. */
    static void divider(Context context, LinearLayout card) {
        if (card instanceof SettingsKit.Group) return;
        View line = new View(context);
        line.setBackgroundColor(SettingsKit.LINE);
        card.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, PlaybackSetupUi.dp(context, 1))));
    }

    static android.widget.Button button(Context context, String label, boolean primary, Runnable click) {
        return SettingsKit.button(context, label, primary, click);
    }

    /** Adds a block that is not a row (a button, a status line) to [card], inset from its edges. */
    static void place(Context context, LinearLayout card, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = PlaybackSetupUi.dp(context, top);
        params.bottomMargin = PlaybackSetupUi.dp(context, 12);
        int side = PlaybackSetupUi.dp(context, SettingsKit.INSET);
        params.leftMargin = side; params.rightMargin = side;
        card.addView(child, params);
    }

    /** A line of a card that says how something is doing, in line with the titles of its rows. */
    static TextView status(Context context) {
        TextView view = text(context, "", 15, 0, SettingsKit.MUTED);
        int side = PlaybackSetupUi.dp(context, SettingsKit.INSET);
        view.setCompoundDrawablePadding(PlaybackSetupUi.dp(context, 10));
        view.setPadding(side, PlaybackSetupUi.dp(context, 16), side, PlaybackSetupUi.dp(context, 16));
        return view;
    }

    static void dot(Context context, TextView view, boolean live) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(live ? SettingsKit.ACCENT : 0xff3a3a3c);
        int size = PlaybackSetupUi.dp(context, 8);
        dot.setSize(size, size);
        dot.setBounds(0, 0, size, size);
        view.setCompoundDrawablesRelative(dot, null, null, null);
    }

    /** A switch row in [card] ([SettingsKit#switchRow]). A long [detail] is kept for the tooltip. */
    static Switch toggle(Context context, LinearLayout card, String heading, String detail, boolean checked,
            CompoundButton.OnCheckedChangeListener listener) {
        return SettingsKit.switchRow(card, null, heading, detail, checked, listener);
    }

    /** Changes the description under the switch [control]. */
    static void detail(Switch control, String text) {
        View row = (View) control.getParent();
        if (!(row instanceof LinearLayout)) { return; }
        LinearLayout frame = (LinearLayout) row;
        for (int i = 0; i < frame.getChildCount(); i++) {
            View child = frame.getChildAt(i);
            if (child instanceof LinearLayout && ((LinearLayout) child).getChildCount() > 1 && ((LinearLayout) child).getChildAt(1) instanceof TextView) {
                Lang.setText((TextView) ((LinearLayout) child).getChildAt(1), text);
                return;
            }
        }
    }

    static void enabled(Switch control, boolean value) {
        control.setEnabled(value);
        View row = (View) control.getParent();
        if (row != null) { row.setAlpha(value ? 1f : 0.45f); }
    }

    /** Adds [card] to the page [column] with the spacing of a group. */
    static void add(Context context, LinearLayout column, View card) {
        int count = column.getChildCount();
        column.addView(card, SettingsKit.groupSpacing(context, count == 0 ? null : column.getChildAt(count - 1)));
    }
}
