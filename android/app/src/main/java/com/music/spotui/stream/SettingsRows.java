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

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.view.ViewCompat;
import com.music.spotui.ui.components.Haptics;

/**
 * The rows, cards, chips and sliders that the pages of Settings are built from, with their colours.
 *
 * <p>Settings uses its own fixed black palette ({@link SettingsKit}); it does not follow the theme
 * of the app.
 */
final class SettingsRows {
    interface Pick {
        void pick(int index);
    }

    interface Move {
        void move(int value, boolean user);
    }

    interface Label {
        String label(int value);
    }

    /** How long a slider rests after a key moved it before the change is finished. */
    static final long KEYS_DONE_MS = 400;

    private SettingsRows() {}

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static int text() {
        return SettingsKit.TEXT;
    }

    static int muted() {
        return SettingsKit.MUTED;
    }

    static int brand() {
        return SettingsKit.ACCENT;
    }

    static int surface() {
        return SettingsKit.GROUP;
    }

    static int raised() {
        return SettingsKit.PRESSED;
    }

    static int outline() {
        return 0xff3a3a3c;
    }

    static int background() {
        return SettingsKit.BACKGROUND;
    }

    static int ink(int color) {
        double luminance = 0.2126 * channel((color >> 16) & 255)
                + 0.7152 * channel((color >> 8) & 255)
                + 0.0722 * channel(color & 255);
        return luminance > 0.4 ? 0xff101418 : 0xffffffff;
    }

    private static double channel(int value) {
        double share = value / 255.0;
        return share <= 0.03928 ? share / 12.92 : Math.pow((share + 0.055) / 1.055, 2.4);
    }

    /**
     * The pressed look of a row: a lighter shade while touched, with no ripple ({@link
     * SettingsKit#press}).
     */
    static Drawable ripple() {
        return SettingsKit.press();
    }

    static GradientDrawable shape(Context context, int color, float radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radius));
        return drawable;
    }

    static ImageView icon(Context context, int kind, int color, int size) {
        ImageView image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER);
        // Settings rows use the line icons of SettingsGlyphs; kinds it has no drawing for keep
        // theirs.
        image.setImageDrawable(SettingsGlyphs.sound(kind, color, dp(context, size)));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    /** The row icon for a {@code SoundIcons} kind, or null for -1. */
    static Drawable glyph(Context context, int kind) {
        return kind < 0
                ? null
                : SettingsGlyphs.sound(kind, SettingsKit.TEXT, dp(context, SettingsKit.ICON));
    }

    static TextView label(Context context, String text, int size, int weight, int color) {
        return PlaybackSettingsUi.text(context, text, size, weight, color);
    }

    static void group(Context context, LinearLayout parent, String label) {
        SettingsKit.header(parent, label);
    }

    static LinearLayout labels(Context context, String heading, String detail, TextView[] out) {
        LinearLayout row = new LinearLayout(context);
        TextView[] made = SettingsKit.labels(row, heading, detail);
        LinearLayout column = (LinearLayout) made[0].getParent();
        row.removeView(column);
        Lang.setText(made[1], detail == null ? "" : detail);
        if (out != null) {
            out[0] = made[0];
            out[1] = made[1];
        }
        return column;
    }

    /**
     * The frame of a custom row: padding, height and the icon for {@code kind} (-1 for none).
     * Callers add their own views and then the row with {@link SettingsKit#block}, so it joins the
     * page's group.
     */
    static LinearLayout baseRow(Context context, int kind) {
        return SettingsKit.frame(context, glyph(context, kind));
    }

    /**
     * A row that opens a page: icon, title, the current value on the right and a chevron. A long
     * {@code detail} is shortened to its first part or kept for the tooltip ({@link
     * SettingsKit.Value}). Returns the value view.
     */
    static TextView navRow(
            Context context, LinearLayout parent, int kind, String heading, String detail,
            Runnable action) {
        return SettingsKit.row(parent, glyph(context, kind), heading, detail, action);
    }

    static Switch switchRow(
            Context context, LinearLayout parent, int kind, String heading, String detail,
            boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        return SettingsKit.switchRow(
                parent, glyph(context, kind), heading, detail, checked, listener);
    }

    /** A switch for the preference [key], which is [fallback] until it is set. */
    static void toggle(
            LinearLayout parent, SharedPreferences prefs, String key, String heading,
            String detail, boolean fallback) {
        SettingsKit.switchRow(
                parent,
                null,
                heading,
                detail,
                prefs.getBoolean(key, fallback),
                (button, checked) -> prefs.edit().putBoolean(key, checked).apply());
    }

    static View radioRow(
            Context context, LinearLayout parent, int kind, String heading, String detail,
            boolean selected, boolean enabled, Runnable action) {
        return SettingsKit.choice(
                parent, glyph(context, kind), heading, detail, selected, enabled, action);
    }

    /**
     * A note under a group. Settings keeps notes short: a long note is cut to its first sentence,
     * and left out when even that is long.
     */
    static TextView hint(Context context, LinearLayout parent, String message) {
        String shown = Lang.view(message == null ? "" : message).trim();
        if (shown.length() > 110) {
            int end = shown.indexOf(". ");
            shown = end > 0 && end < 110 ? shown.substring(0, end + 1) : "";
        }
        TextView view = SettingsKit.footer(parent, shown);
        if (shown.isEmpty()) view.setVisibility(View.GONE);
        return view;
    }

    /** A plain block in the group colour, for content that is not rows (a graph, a preview). */
    static LinearLayout card(Context context, LinearLayout parent) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(shape(context, SettingsKit.GROUP, 14));
        card.setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16));
        int count = parent.getChildCount();
        parent.addView(
                card,
                SettingsKit.groupSpacing(
                        context, count == 0 ? null : parent.getChildAt(count - 1)));
        return card;
    }

    /**
     * A one-row group that shows a state, such as the output device or a running timer: icon, title
     * and a short line under it. Returns [title, line]; the group is title.getParent() three times,
     * and its tag is the icon view.
     */
    static TextView[] status(
            Context context, LinearLayout parent, int kind, String title, String subtitle) {
        SettingsKit.Group group = SettingsKit.group(parent);
        LinearLayout row = baseRow(context, -1);
        ImageView image = icon(context, kind, SettingsKit.TEXT, SettingsKit.ICON);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(
                dp(context, SettingsKit.ICON), dp(context, SettingsKit.ICON));
        size.setMarginEnd(dp(context, 14));
        row.addView(image, size);
        TextView[] label = SettingsKit.labels(row, title, subtitle);
        Lang.setText(label[1], subtitle == null ? "" : subtitle);
        group.add(row, true);
        group.setTag(image);
        return label;
    }

    static LinearLayout chips(
            Context context, LinearLayout parent, String[] names, int selected, Pick pick,
            Pick hold) {
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 4));
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        fillChips(context, row, names, selected, pick, hold);
        scroll.addView(row);
        parent.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        if (selected > 2) {
            scroll.post(() -> {
                View chip = row.getChildAt(selected);
                if (chip != null) {
                    scroll.scrollTo(Math.max(0, chip.getLeft() - dp(context, 40)), 0);
                }
            });
        }
        return row;
    }

    static void fillChips(
            Context context, LinearLayout row, String[] names, int selected, Pick pick, Pick hold) {
        row.removeAllViews();
        for (int i = 0; i < names.length; i++) {
            int index = i;
            boolean on = i == selected;
            TextView chip =
                    label(context, names[i], 14, on ? 1 : 0, on ? 0xff000000 : SettingsKit.TEXT);
            chip.setGravity(Gravity.CENTER);
            chip.setMinHeight(dp(context, 36));
            chip.setPadding(dp(context, 14), 0, dp(context, 14), 0);
            chip.setBackground(
                    SettingsKit.pressShape(context, on ? 0xffffffff : SettingsKit.GROUP, 18));
            chip.setFocusable(true);
            chip.setClickable(true);
            Lang.describe(chip, names[i] + (on ? ", selected" : ""));
            chip.setOnClickListener(clicked -> {
                Haptics.play(clicked, HapticFeedbackConstants.CLOCK_TICK);
                pick.pick(index);
            });
            if (hold != null) {
                chip.setOnLongClickListener(clicked -> {
                    Haptics.follow(clicked);
                    hold.pick(index);
                    return true;
                });
            }
            LinearLayout.LayoutParams spacing = new LinearLayout.LayoutParams(-2, -2);
            spacing.setMarginEnd(dp(context, 8));
            row.addView(chip, spacing);
        }
    }

    /** A slider with its name and value above it, in the group that ends {@code parent}. */
    static SeekBar slider(
            Context context, LinearLayout parent, int kind, String heading, int max, int value,
            Label format, Move move, Runnable done) {
        LinearLayout block = new LinearLayout(context);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setPadding(
                dp(context, SettingsKit.INSET), dp(context, 12), dp(context, SettingsKit.INSET),
                dp(context, 2));
        TextView readout = label(context, format.label(value), 15, 0, muted());
        block.addView(sliderHeading(context, kind, heading, readout));
        SeekBar bar = new SeekBar(context);
        bar.setMax(max);
        bar.setProgress(value);
        style(bar);
        Lang.describe(bar, heading);
        ViewCompat.setStateDescription(bar, format.label(value));
        bar.setOnSeekBarChangeListener(new Moves() {
            private boolean held;

            @Override
            public void onProgressChanged(SeekBar moved, int step, boolean user) {
                Lang.setText(readout, format.label(step));
                ViewCompat.setStateDescription(moved, format.label(step));
                move.move(step, user);
                // Keys and screen readers move the slider without a touch that ends.
                if (user && !held && done != null) {
                    moved.removeCallbacks(done);
                    moved.postDelayed(done, KEYS_DONE_MS);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar touched) {
                held = true;
                if (done != null) touched.removeCallbacks(done);
            }

            @Override
            public void onStopTrackingTouch(SeekBar released) {
                held = false;
                if (done != null) done.run();
            }
        });
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, dp(context, 40));
        place.setMarginStart(kind >= 0 ? dp(context, 22) : -dp(context, 8));
        place.setMarginEnd(-dp(context, 8));
        block.addView(bar, place);
        SettingsKit.block(parent, block);
        return bar;
    }

    private static LinearLayout sliderHeading(
            Context context, int kind, String heading, TextView readout) {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        if (kind >= 0) {
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(
                    dp(context, SettingsKit.ICON), dp(context, SettingsKit.ICON));
            place.setMarginEnd(dp(context, 14));
            line.addView(icon(context, kind, text(), SettingsKit.ICON), place);
        }
        line.addView(
                label(context, heading, 16, 0, text()), new LinearLayout.LayoutParams(0, -2, 1));
        line.addView(readout);
        return line;
    }

    /** A listener for the moves of a slider only. */
    abstract static class Moves implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar touched) {}

        @Override
        public void onStopTrackingTouch(SeekBar released) {}
    }

    static void style(SeekBar bar) {
        bar.setProgressTintList(ColorStateList.valueOf(0xffffffff));
        bar.setThumbTintList(ColorStateList.valueOf(0xffffffff));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xff48484a));
        bar.setSplitTrack(false);
        bar.setBackground(null);
    }

    static void toast(Context context, String message) {
        Lang.toast(context, message, Toast.LENGTH_SHORT).show();
    }

    static void recreate(Context context) {
        Context owner = context;
        while (owner instanceof ContextWrapper && !(owner instanceof Activity)) {
            owner = ((ContextWrapper) owner).getBaseContext();
        }
        if (owner instanceof Activity) ((Activity) owner).recreate();
    }
}
