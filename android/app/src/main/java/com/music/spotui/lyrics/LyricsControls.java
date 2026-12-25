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

package com.music.spotui.lyrics;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.stream.Lang;
import java.util.Locale;
import java.util.function.ObjDoubleConsumer;

/**
 * The controls below the lyrics: times, bar and buttons in the full screen, and only the button that
 * opens it on the card in Now Playing. {@code action} is called with the name of what was chosen, as
 * {@link SpicyLyrics.Bridge} knows it.
 */
final class LyricsControls extends LinearLayout {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int ON_PLAY_BUTTON = 0xFF2C1826;

    private final LyricsMeasures measures;
    private final LyricsFonts fonts;
    private final ObjDoubleConsumer<String> action;
    private final TextView elapsedView;
    private final TextView durationView;
    private final LyricsScrubber scrubber;
    private final ImageView playButton;
    private boolean playing;
    private String elapsed = "";
    private String duration = "";

    /** The controls of the card in Now Playing. */
    LyricsControls(Context context, LyricsMeasures measures, LyricsFonts fonts, ObjDoubleConsumer<String> action) {
        super(context);
        this.measures = measures;
        this.fonts = fonts;
        this.action = action;
        elapsedView = null;
        durationView = null;
        scrubber = null;
        playButton = null;
        setOrientation(VERTICAL);
        setPadding(measures.dp(14), measures.dp(4), measures.dp(14), measures.dp(12));
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ImageView expand = makeButton(LyricsIcon.EXPAND, WHITE, 8, "Open full screen lyrics", v -> action.accept("expand", 0));
        expand.setBackground(circle(0x14FFFFFF));
        row.addView(expand, square(36));
        addView(row, new LayoutParams(-1, -2));
    }

    /** The controls on the wide page of a TV, which has a bar of its own for the player: only the settings. */
    LyricsControls(Context context, LyricsMeasures measures, LyricsFonts fonts, Runnable openSettings) {
        super(context);
        this.measures = measures;
        this.fonts = fonts;
        this.action = null;
        elapsedView = null;
        durationView = null;
        scrubber = null;
        playButton = null;
        setPadding(measures.dp(20), measures.dp(12), measures.dp(20), measures.dp(12));
        ImageView settings = makeButton(LyricsIcon.SETTINGS, WHITE, 6, "Lyrics settings", v -> openSettings.run());
        settings.setBackground(circle(0x14FFFFFF));
        settings.setAlpha(0.85f);
        addView(settings, new LayoutParams(measures.dp(36), measures.dp(44)));
    }

    /** The controls of the full screen of a phone. */
    LyricsControls(
            Context context,
            LyricsMeasures measures,
            LyricsFonts fonts,
            ObjDoubleConsumer<String> action,
            Runnable openSettings,
            LyricsScrubber scrubber) {
        super(context);
        this.measures = measures;
        this.fonts = fonts;
        this.action = action;
        this.scrubber = scrubber;
        setOrientation(VERTICAL);
        setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x00100D19, 0x50100D19}));
        setPadding(measures.dp(25), measures.dp(20), measures.dp(25), measures.dp(24));

        LinearLayout times = new LinearLayout(context);
        times.setOrientation(HORIZONTAL);
        elapsedView = makeTime();
        durationView = makeTime();
        durationView.setGravity(Gravity.END);
        times.addView(elapsedView, new LayoutParams(0, -2, 1f));
        times.addView(durationView, new LayoutParams(0, -2, 1f));
        addView(times, new LayoutParams(-1, -2));
        addView(scrubber, new LayoutParams(-1, measures.dp(25)));

        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        ImageView settings = makeButton(LyricsIcon.SETTINGS, WHITE, 10, "Lyrics settings", v -> openSettings.run());
        settings.setAlpha(0.65f);
        buttons.addView(settings, square(44));
        buttons.addView(new View(context), new LayoutParams(0, 1, 1f));
        buttons.addView(makeButton(LyricsIcon.PREVIOUS, WHITE, 10, "Previous track", v -> action.accept("previous", 0)), square(45));
        playButton = makePlayButton();
        LayoutParams playLp = square(64);
        playLp.leftMargin = measures.dp(18);
        playLp.rightMargin = measures.dp(18);
        buttons.addView(playButton, playLp);
        buttons.addView(makeButton(LyricsIcon.NEXT, WHITE, 10, "Next track", v -> action.accept("next", 0)), square(45));
        buttons.addView(new View(context), new LayoutParams(0, 1, 1f));
        ImageView collapse = makeButton(LyricsIcon.COLLAPSE, WHITE, 10, "Return to player", v -> action.accept("close", 0));
        collapse.setAlpha(0.65f);
        buttons.addView(collapse, square(44));
        LayoutParams buttonsLp = new LayoutParams(-1, -2);
        buttonsLp.topMargin = measures.dp(8);
        addView(buttons, buttonsLp);
    }

    /** Shows whether the song plays, and how long it is. */
    void setPlayback(boolean nowPlaying, long durationMs) {
        if (playButton != null && nowPlaying != playing) {
            playing = nowPlaying;
            playButton.setContentDescription(nowPlaying ? Lang.t("Pause") : Lang.t("Play"));
            playButton.setImageDrawable(new LyricsIcon(nowPlaying ? LyricsIcon.PAUSE : LyricsIcon.PLAY, ON_PLAY_BUTTON));
        }
        if (durationView == null) return;
        String formatted = formatClock(durationMs);
        if (formatted.equals(duration)) return;
        duration = formatted;
        durationView.setText(formatted);
    }

    /** Shows how far the song has played, where there is room for it. */
    void setPosition(double positionMs, long durationMs) {
        if (scrubber == null) return;
        String formatted = formatClock(Math.round(positionMs));
        if (!formatted.equals(elapsed)) {
            elapsed = formatted;
            elapsedView.setText(formatted);
        }
        scrubber.updateProgress(durationMs > 0 ? (float) (positionMs / durationMs) : 0f);
    }

    /** Fades the controls out, or in again. */
    void setFaded(boolean faded) {
        if (faded) {
            animate().alpha(0f).translationY(measures.dpF(12)).setDuration(350L).start();
        } else {
            animate().alpha(1f).translationY(0f).setDuration(250L).start();
        }
    }

    private TextView makeTime() {
        TextView view = new TextView(getContext());
        view.setTypeface(fonts.regular);
        view.setTextColor(0x89FFFFFF);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        view.setFontFeatureSettings("tnum");
        view.setText("0:00");
        view.setIncludeFontPadding(false);
        return view;
    }

    private ImageView makeButton(int icon, int color, int padDp, String description, OnClickListener click) {
        ImageView btn = new ImageView(getContext());
        btn.setImageDrawable(new LyricsIcon(icon, color));
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = measures.dp(padDp);
        btn.setPadding(pad, pad, pad, pad);
        Lang.describe(btn, description);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setOnClickListener(click);
        return btn;
    }

    private ImageView makePlayButton() {
        ImageView btn = makeButton(LyricsIcon.PLAY, ON_PLAY_BUTTON, 18, "Play", v -> action.accept("play", 0));
        btn.setBackground(circle(0xEDFFFFFF));
        btn.setElevation(measures.dpF(8));
        return btn;
    }

    private static GradientDrawable circle(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        return shape;
    }

    private LayoutParams square(int sizeDp) {
        return new LayoutParams(measures.dp(sizeDp), measures.dp(sizeDp));
    }

    private static String formatClock(long ms) {
        long clamped = Math.max(0L, ms);
        long minutes = clamped / 60000L;
        long seconds = (clamped / 1000L) % 60L;
        return String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }
}
