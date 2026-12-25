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
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A card of the Now Playing page: a glass panel with an icon, a title and a line under it. While its
 * window is shown it follows the song: {@link #sync} runs on every change of the sound settings and
 * once a second.
 */
class GlassCard extends LinearLayout {
    private static final long POLL_MS = 1000;

    final Context context;
    final LinearLayout head;

    /** The line under the title; null in a card without a title. */
    final TextView info;

    private final Runnable poll = this::poll;
    private final Runnable changed = () -> post(this::sync);

    /** A card without a title. Its head is empty. */
    GlassCard(Context context) {
        super(context);
        this.context = context;
        CardStyle.panel(this);
        info = null;
        head = new LinearLayout(context);
        head.setGravity(Gravity.CENTER_VERTICAL);
        addView(head);
    }

    GlassCard(Context context, int icon, String title) {
        super(context);
        this.context = context;
        CardStyle.panel(this);
        info = PlaybackSettingsUi.text(context, "", 13, 0, CardStyle.DIM);
        head = CardStyle.head(context, icon, title, info);
        addView(head);
    }

    /** Brings the card up to date with the song that plays. */
    void sync() {}

    int dp(float value) {
        return CardStyle.dp(context, value);
    }

    /** Adds a row that scrolls sideways, [top] dp below the part before. */
    LinearLayout addRow(int top) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row);
        addView(scroll, CardStyle.below(context, top));
        return row;
    }

    /** Adds the heading [text] of a part of the card. */
    void addCaption(String text, int top) {
        TextView caption = PlaybackSettingsUi.text(context, text, 13, 1, CardStyle.DIM);
        addView(caption, CardStyle.below(context, top));
    }

    void addTo(LinearLayout row, View chip) {
        LayoutParams params = new LayoutParams(-2, -2);
        params.setMarginEnd(dp(8));
        row.addView(chip, params);
    }

    /** A chip of one line, with the {@link SoundIcons} kind [icon] before its text. */
    TextView chip(int icon, String label, boolean on, Runnable action) {
        TextView chip = CardStyle.chip(context, label, on, 40, action);
        chip.setMaxLines(1);
        CardStyle.addIcon(chip, icon, on);
        return chip;
    }

    private void poll() {
        if (!isAttachedToWindow()) return;
        if (getVisibility() == VISIBLE) sync();
        postDelayed(poll, POLL_MS);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        SoundFx.listen(changed);
    }

    /** Follows the song only while the window is shown, not with the display off or in the background. */
    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        removeCallbacks(poll);
        if (visibility != VISIBLE) return;
        sync();
        postDelayed(poll, POLL_MS);
    }

    @Override
    protected void onDetachedFromWindow() {
        SoundFx.unlisten(changed);
        removeCallbacks(poll);
        super.onDetachedFromWindow();
    }
}
