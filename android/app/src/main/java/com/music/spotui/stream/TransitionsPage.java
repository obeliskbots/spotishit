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

import static com.music.spotui.stream.SettingsRows.brand;
import static com.music.spotui.stream.SettingsRows.dp;
import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.hint;
import static com.music.spotui.stream.SettingsRows.label;
import static com.music.spotui.stream.SettingsRows.muted;
import static com.music.spotui.stream.SettingsRows.outline;
import static com.music.spotui.stream.SettingsRows.shape;
import static com.music.spotui.stream.SettingsRows.slider;
import static com.music.spotui.stream.SettingsRows.surface;
import static com.music.spotui.stream.SettingsRows.switchRow;
import static com.music.spotui.stream.SettingsRows.text;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import com.music.spotui.automix.Automix;
import com.music.spotui.automix.TransitionStyle;
import com.music.spotui.automix.Transitions;
import com.music.spotui.ui.components.Haptics;
import java.util.ArrayList;
import java.util.List;

/**
 * The page "Crossfade and transitions". What only a blend uses is dimmed while there is none.
 */
final class TransitionsPage {
    static final String TITLE = "Crossfade and transitions";

    static void open(Context context, SoundSettings.Host host, String parent) {
        host.open(TITLE, parent, () -> new TransitionsPage(context, host.content()).build());
    }

    /** The crossfade setting in a word or two, for the value of its row. */
    static String summary(Context context) {
        int ms = context.getSharedPreferences("settings_prefs", 0)
                .getInt("crossfade_duration_ms", 0);
        if (Automix.enabled(context)) return "Automix";
        return ms <= 0 ? "Off" : ms / 1000 + " s";
    }

    private static final String[] CURVE_NAMES = {"Smooth", "Even", "Quick swap"};
    private static final String[] CURVE_HINTS = {
        "Steady loudness through the blend",
        "A simple straight fade",
        "Each song stays full, then they swap"
    };

    private final Context context;
    private final LinearLayout content;
    private final SharedPreferences settings;
    private final SharedPreferences prefs;

    /** The views that only matter with a crossfade or Automix. */
    private final List<View> dependents = new ArrayList<>();

    private Switch tempo;

    TransitionsPage(Context context, LinearLayout content) {
        this.context = context;
        this.content = content;
        settings = context.getSharedPreferences("settings_prefs", 0);
        prefs = SoundFx.prefs(context);
    }

    void build() {
        addLength();
        int first = content.getChildCount();
        addStyles();
        addExceptions();
        addCurves();
        for (int i = first; i < content.getChildCount(); i++) {
            dependents.add(content.getChildAt(i));
        }
        dim();
        group(context, content, "Silence");
        switchRow(
                context, content, SoundIcons.SILENCE, "Skip silence",
                "Trim long quiet gaps at the start and end of songs",
                prefs.getBoolean("trim", false),
                (button, on) -> {
                    prefs.edit().putBoolean("trim", on).apply();
                    SoundFx.changed();
                });
    }

    private void dim() {
        boolean automix = Automix.enabled(context);
        boolean on = settings.getInt("crossfade_duration_ms", 0) > 0 || automix;
        for (View view : dependents) view.setAlpha(on ? 1f : 0.5f);
        // Tempo match needs the tempo Automix measures.
        View tempoRow = (View) tempo.getParent();
        if (tempoRow != null) tempoRow.setAlpha(on && automix ? 1f : 0.5f);
    }

    private void addLength() {
        slider(
                context, content, SoundIcons.CROSSFADE, "Crossfade", 12,
                settings.getInt("crossfade_duration_ms", 0) / 1000,
                seconds -> seconds == 0
                        ? "Off"
                        : seconds + (seconds == 1 ? " second" : " seconds"),
                (seconds, user) -> {
                    if (!user) return;
                    settings.edit().putInt("crossfade_duration_ms", seconds * 1000).apply();
                    dim();
                },
                null);
        switchRow(
                context, content, SoundIcons.SPARK, "Automix",
                "Blend where each song winds down and skip silent intros",
                Automix.enabled(context),
                (button, on) -> {
                    Automix.setEnabled(context, on);
                    SoundFx.changed();
                    dim();
                });
        hint(
                context, content,
                "Automix learns how each song starts and ends while it plays, so blends get better once a song has played. Crossfade sets the longest blend, or 8 seconds when it is off. Automix listens to the decoded audio, which uses a little more battery.");
    }

    private void addStyles() {
        group(context, content, "Transition style");
        TextView[] note = new TextView[1];
        TransitionCards.styles(context, content, () -> showStyle(note[0]));
        note[0] = hint(context, content, "");
        showStyle(note[0]);
        tempo = switchRow(
                context, content, SoundIcons.SPARK, "Match tempo",
                "Lines up the beats, up to 8 % faster or slower", Transitions.tempoMatch(),
                (button, on) -> {
                    Transitions.setTempoMatch(context, on);
                    SoundFx.changed();
                });
        hint(
                context, content,
                "Needs Automix. After the blend the song eases back to its own speed.");
        TransitionCards.next(context, content);
    }

    private static void showStyle(TextView note) {
        TransitionStyle style = Transitions.style();
        String text;
        if (style == TransitionStyle.SMART) {
            text =
                    "Smart picks a style for each pair of songs. It works best with Automix, which learns their tempo.";
        } else if (style.getShapesSound()) {
            text = style.getTitle()
                    + " shapes the sound during the blend, so the audio stays decoded (a little more battery).";
        } else {
            text = style.getTitle() + " changes only the volume of the two songs.";
        }
        note.setText(Lang.view(text));
        note.setVisibility(View.VISIBLE);
    }

    private void addExceptions() {
        group(context, content, "When to crossfade");
        switchRow(
                context, content, SoundIcons.SHUFFLE, "Only when shuffling",
                "Albums and playlists in order play back to back",
                prefs.getBoolean("xf_shuffle_only", false),
                (button, on) -> prefs.edit().putBoolean("xf_shuffle_only", on).apply());
        switchRow(
                context, content, SoundIcons.ALBUM, "Keep albums seamless",
                "No crossfade between songs from the same album",
                prefs.getBoolean("xf_album", false),
                (button, on) -> prefs.edit().putBoolean("xf_album", on).apply());
    }

    private void addCurves() {
        group(context, content, "Fade curve");
        LinearLayout curves = new LinearLayout(context);
        curves.setPadding(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 8));
        content.addView(curves, new LinearLayout.LayoutParams(-1, -2));
        showCurves(curves);
    }

    private void showCurves(LinearLayout curves) {
        curves.removeAllViews();
        int selected = Math.max(0, Math.min(2, prefs.getInt("xf_curve", 0)));
        for (int i = 0; i < CURVE_NAMES.length; i++) {
            int pick = i;
            LinearLayout card = curveCard(i, i == selected);
            card.setOnClickListener(clicked -> {
                Haptics.play(clicked, HapticFeedbackConstants.CLOCK_TICK);
                prefs.edit().putInt("xf_curve", pick).apply();
                SoundFx.changed();
                showCurves(curves);
            });
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0, -1, 1);
            place.setMargins(dp(context, 4), 0, dp(context, 4), 0);
            curves.addView(card, place);
        }
    }

    /** A drawing of the curve with its name and a line about it. */
    private LinearLayout curveCard(int curve, boolean selected) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 12));
        GradientDrawable fill = shape(context, surface(), 16);
        fill.setStroke(dp(context, selected ? 2 : 1), selected ? brand() : outline());
        card.setBackground(new RippleDrawable(ColorStateList.valueOf(0x24ffffff), fill, null));
        ImageView drawing = new ImageView(context);
        drawing.setImageDrawable(new SoundIcons.Curve(curve, muted(), brand()));
        card.addView(drawing, new LinearLayout.LayoutParams(-1, dp(context, 56)));
        addCentered(card, label(context, CURVE_NAMES[curve], 14, 1, text()), 6);
        addCentered(card, label(context, CURVE_HINTS[curve], 11, 0, muted()), 4);
        card.setFocusable(true);
        card.setClickable(true);
        Lang.describe(
                card,
                CURVE_NAMES[curve]
                        + ", "
                        + CURVE_HINTS[curve]
                        + (selected ? ", selected" : ""));
        return card;
    }

    private void addCentered(LinearLayout card, TextView text, int gap) {
        text.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        place.topMargin = dp(context, gap);
        card.addView(text, place);
    }
}
