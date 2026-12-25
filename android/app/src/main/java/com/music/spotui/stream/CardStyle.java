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
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import com.music.spotui.ui.components.Haptics;
import java.util.function.IntConsumer;

/** The look that the cards of the Now Playing page share: colours, shapes and small parts. */
final class CardStyle {
    static final int WHITE = 0xffffffff;

    /** Text beside or under a white title. */
    static final int DIM = 0xb3ffffff;

    static final int CHIP = 0x24ffffff;

    /** Text and icons on a chip that is switched on, which is white. */
    static final int INK = 0xff101418;

    private static final int GLASS = 0x33000000;
    private static final int GLASS_EDGE = 0x1affffff;
    private static final int PRESSED = 0x40ffffff;
    private static final int BAR_TRACK = 0x4dffffff;

    private CardStyle() {}

    static int dp(Context c, float value) {
        return Math.round(value * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable round(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    /** [shape] with the light that shows a press. */
    static Drawable pressable(GradientDrawable shape) {
        return new RippleDrawable(ColorStateList.valueOf(PRESSED), shape, null);
    }

    /** Layout parameters for the full width, [top] dp below the part before. */
    static LinearLayout.LayoutParams below(Context c, float top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(c, top);
        return params;
    }

    /** Makes [card] a panel of dark glass whose parts stand below each other. */
    static void panel(LinearLayout card) {
        Context c = card.getContext();
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable glass = round(GLASS, dp(c, 25));
        glass.setStroke(Math.max(1, dp(c, 1)), GLASS_EDGE);
        card.setBackground(glass);
        card.setPadding(dp(c, 20), dp(c, 18), dp(c, 20), dp(c, 16));
    }

    /** The head of a card: the icon [icon], then [title] with the line [info] under it. */
    static LinearLayout head(Context c, int icon, String title, TextView info) {
        return head(c, icon, title, info, null);
    }

    /** A head with a [value] at its end, or without one when it is null. */
    static LinearLayout head(Context c, int icon, String title, TextView info, TextView value) {
        LinearLayout head = new LinearLayout(c);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(c);
        mark.setImageDrawable(new SoundIcons(icon, WHITE, dp(c, 24)));
        mark.setScaleType(ImageView.ScaleType.CENTER);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams markSize = new LinearLayout.LayoutParams(dp(c, 28), dp(c, 28));
        markSize.setMarginEnd(dp(c, 12));
        head.addView(mark, markSize);
        LinearLayout titles = new LinearLayout(c);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView name = PlaybackSettingsUi.text(c, title, 18, 2, WHITE);
        titles.addView(name);
        titles.addView(info, below(c, 4));
        View whole = value == null ? titles : new TitleAndValue(c, titles, name, value, dp(c, 12), 1);
        head.addView(whole, new LinearLayout.LayoutParams(0, -2, 1));
        return head;
    }

    /** A chip [height] dp high, which is white while it is [on]. */
    static TextView chip(Context c, String label, boolean on, int height, Runnable action) {
        TextView chip = PlaybackSettingsUi.text(c, label, 14, on ? 1 : 0, on ? INK : WHITE);
        chip.setGravity(Gravity.CENTER);
        chip.setMinHeight(dp(c, height));
        chip.setPadding(dp(c, 14), 0, dp(c, 14), 0);
        chip.setBackground(pressable(round(on ? WHITE : CHIP, dp(c, height / 2f))));
        chip.setFocusable(true);
        chip.setClickable(true);
        Lang.describe(chip, label + (on ? ", selected" : ""));
        chip.setOnClickListener(view -> {
            Haptics.play(view, HapticFeedbackConstants.CLOCK_TICK);
            action.run();
        });
        return chip;
    }

    /** Puts the icon [icon] before the text of a chip. */
    static void addIcon(TextView chip, int icon, boolean on) {
        Context c = chip.getContext();
        SoundIcons glyph = new SoundIcons(icon, on ? INK : WHITE, dp(c, 18));
        glyph.setBounds(0, 0, dp(c, 18), dp(c, 18));
        chip.setCompoundDrawablesRelative(glyph, null, null, null);
        chip.setCompoundDrawablePadding(dp(c, 8));
    }

    /** A white slider from 0 to [max], called [description] by screen readers. */
    static SeekBar slider(Context c, int max, String description) {
        SeekBar bar = new SeekBar(c);
        bar.setMax(max);
        Lang.describe(bar, description);
        bar.setProgressTintList(ColorStateList.valueOf(WHITE));
        bar.setThumbTintList(ColorStateList.valueOf(WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(BAR_TRACK));
        return bar;
    }

    /** Calls [moved] with the new position whenever the listener moves a slider. */
    static final class Moved implements SeekBar.OnSeekBarChangeListener {
        private final IntConsumer moved;

        Moved(IntConsumer moved) {
            this.moved = moved;
        }

        @Override
        public void onProgressChanged(SeekBar bar, int position, boolean fromUser) {
            if (fromUser) moved.accept(position);
        }

        @Override
        public void onStartTrackingTouch(SeekBar bar) {}

        @Override
        public void onStopTrackingTouch(SeekBar bar) {}
    }
}
