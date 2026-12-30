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

import static com.music.spotui.stream.SettingsRows.card;
import static com.music.spotui.stream.SettingsRows.chips;
import static com.music.spotui.stream.SettingsRows.dp;
import static com.music.spotui.stream.SettingsRows.fillChips;
import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.label;
import static com.music.spotui.stream.SettingsRows.muted;
import static com.music.spotui.stream.SettingsRows.navRow;
import static com.music.spotui.stream.SettingsRows.radioRow;
import static com.music.spotui.stream.SettingsRows.raised;
import static com.music.spotui.stream.SettingsRows.slider;
import static com.music.spotui.stream.SettingsRows.style;
import static com.music.spotui.stream.SettingsRows.switchRow;
import static com.music.spotui.stream.SettingsRows.text;
import static com.music.spotui.stream.SettingsRows.toast;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import com.music.spotui.ui.components.Haptics;
import java.util.Locale;

/**
 * The page "Speed and pitch". A choice is kept for all music, for the playlist or for the song.
 */
final class SpeedPage {
    static void open(Context context, SoundSettings.Host host) {
        host.open(
                SoundSettings.SPEED, SoundSettings.SOUND,
                () -> new SpeedPage(context, host).build());
    }

    private static final String[] PRESET_NAMES = {
        "Normal", "Slowed", "Sped up", "Nightcore", "Practice", "Quick"
    };
    private static final float[] PRESET_SPEEDS = {1f, 0.85f, 1.15f, 1.3f, 0.75f, 1.25f};

    /** Whether the pitch of a preset follows its speed. */
    private static final boolean[] PRESET_LINKED = {false, true, true, true, false, false};

    private static final int ALL_MUSIC = 0;
    private static final int THIS_CONTEXT = 1;
    private static final int THIS_SONG = 2;
    private static final float STEP = 0.05f;

    private final Context context;
    private final SoundSettings.Host host;
    private final LinearLayout content;
    private final SharedPreferences prefs;
    private PlayingSong now;

    /** True for a podcast episode or an audiobook, whose speed is kept apart from music. */
    private boolean spoken;

    /** The playlist or album whose speed can be set, or null. An episode has none. */
    private String list;

    /**
     * What the speed is kept for: {@link #ALL_MUSIC}, {@link #THIS_CONTEXT} or {@link
     * #THIS_SONG}.
     */
    private int scope;

    private float speed;
    private float pitch;

    /** Whether the pitch follows the speed, as on a record. */
    private boolean linked;

    private final TextView slower;
    private final TextView faster;
    private final TextView readout;
    private final TextView mood;
    private final SeekBar speedBar;
    private LinearLayout presets;
    private Switch link;
    private LinearLayout pitchBlock;
    private SeekBar pitchBar;
    private LinearLayout scopes;

    /** True while the page moves its own controls, which the listener did not do. */
    private boolean syncing;

    SpeedPage(Context context, SoundSettings.Host host) {
        this.context = context;
        this.host = host;
        content = host.content();
        prefs = SoundFx.prefs(context);
        now = PlayingSong.now();
        spoken = SongTag.isSpoken(now.track);
        list = spoken ? null : now.context;
        scope = SpeedsAndEffects.speedScope(context, now.track, list);
        float[] saved = SpeedsAndEffects.speedFor(context, now.track, list);
        speed = saved[0];
        pitch = saved[1];
        linked = prefs.getBoolean("pitch_link", false);
        boolean together = Math.abs(speed - pitch) < 0.001f;
        boolean apart = Math.abs(speed - pitch) > 0.001f;
        if (Math.abs(speed - 1) > 0.001f && together) linked = true;
        if (Math.abs(pitch - 1) > 0.001f && apart) linked = false;
        slower = roundButton(SoundIcons.MINUS, "Slower");
        faster = roundButton(SoundIcons.PLUS, "Faster");
        readout = label(context, speedText(speed), 44, 2, text());
        mood = label(context, "", 13, 0, muted());
        speedBar = new SeekBar(context);
    }

    void build() {
        addDial();
        group(context, content, "Quick picks");
        presets = chips(context, content, PRESET_NAMES, -1, i -> {}, null);
        addPitch();
        group(context, content, "Remember this speed for");
        scopes = new LinearLayout(context);
        scopes.setOrientation(LinearLayout.VERTICAL);
        content.addView(scopes, new LinearLayout.LayoutParams(-1, -2));
        renderScopes();
        addReset();
        render();
    }

    private void refreshNow() {
        now = PlayingSong.now();
        spoken = SongTag.isSpoken(now.track);
        list = spoken ? null : now.context;
        if (scope == THIS_SONG && now.track == null) scope = ALL_MUSIC;
        if (scope == THIS_CONTEXT && list == null) scope = ALL_MUSIC;
    }

    private void store() {
        refreshNow();
        SpeedsAndEffects.setSpeed(context, scope, now.track, list, speed, pitch);
    }

    private void setSpeed(float value) {
        speed = SoundValues.clampSpeed(value);
        if (linked) pitch = speed;
        store();
        render();
    }

    private void pickPreset(int preset) {
        speed = PRESET_SPEEDS[preset];
        linked = PRESET_LINKED[preset];
        pitch = linked ? speed : 1f;
        prefs.edit().putBoolean("pitch_link", linked).apply();
        store();
        render();
    }

    /** Shows the speed and pitch as they are now. */
    private void render() {
        syncing = true;
        Lang.setText(readout, speedText(speed));
        speedBar.setProgress(speedStep());
        ViewCompat.setStateDescription(speedBar, speedText(speed));
        int preset = presetIndex();
        Lang.setText(mood, moodText(preset));
        fillChips(context, presets, PRESET_NAMES, preset, this::pickPreset, null);
        link.setChecked(linked);
        pitchBlock.setVisibility(linked ? View.GONE : View.VISIBLE);
        pitchBar.setProgress(Math.round(SoundValues.semitones(pitch)) + 12);
        slower.setEnabled(speed > 0.5f);
        slower.setAlpha(speed > 0.5f ? 1f : 0.4f);
        faster.setEnabled(speed < 2f);
        faster.setAlpha(speed < 2f ? 1f : 0.4f);
        syncing = false;
    }

    private int speedStep() {
        return Math.round((speed - 0.5f) / STEP);
    }

    private int presetIndex() {
        for (int i = 0; i < PRESET_SPEEDS.length; i++) {
            float presetPitch = PRESET_LINKED[i] ? PRESET_SPEEDS[i] : 1f;
            if (Math.abs(PRESET_SPEEDS[i] - speed) < 0.001f
                    && Math.abs(presetPitch - pitch) < 0.001f) {
                return i;
            }
        }
        return -1;
    }

    private String moodText(int preset) {
        String text = pitchText(speed, pitch);
        if (preset < 0) return text;
        return PRESET_NAMES[preset] + (preset == 0 ? " speed" : "") + " · " + text;
    }

    /** The speed in large figures with a button at each side, and the slider under it. */
    private void addDial() {
        LinearLayout dial = card(context, content);
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        readout.setGravity(Gravity.CENTER);
        int size = dp(context, 52);
        line.addView(slower, new LinearLayout.LayoutParams(size, size));
        line.addView(readout, new LinearLayout.LayoutParams(0, -2, 1));
        line.addView(faster, new LinearLayout.LayoutParams(size, size));
        dial.addView(line);
        mood.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams moodPlace = new LinearLayout.LayoutParams(-1, -2);
        moodPlace.topMargin = dp(context, 6);
        dial.addView(mood, moodPlace);
        speedBar.setMax(30);
        speedBar.setProgress(speedStep());
        style(speedBar);
        Lang.describe(speedBar, "Speed");
        LinearLayout.LayoutParams barPlace = new LinearLayout.LayoutParams(-1, dp(context, 44));
        barPlace.topMargin = dp(context, 10);
        dial.addView(speedBar, barPlace);
        LinearLayout scale = new LinearLayout(context);
        // From 0.5 to 2, normal speed lies at a third of the slider: in the middle of the second sixth and the third one.
        addScaleText(scale, "0.5×", Gravity.START, 1);
        addScaleText(scale, "1×", Gravity.CENTER, 2);
        addScaleText(scale, "2×", Gravity.END, 3);
        dial.addView(scale);
        slower.setOnClickListener(clicked -> setSpeed(speed - STEP));
        faster.setOnClickListener(clicked -> setSpeed(speed + STEP));
        speedBar.setOnSeekBarChangeListener(new SettingsRows.Moves() {
            @Override
            public void onProgressChanged(SeekBar moved, int step, boolean user) {
                if (syncing || !user) return;
                float next = SoundValues.clampSpeed(0.5f + step * STEP);
                if (Math.abs(next - 1f) < 0.001f) {
                    Haptics.play(moved, HapticFeedbackConstants.CLOCK_TICK);
                }
                setSpeed(next);
            }
        });
    }

    private void addScaleText(LinearLayout scale, String text, int gravity, int sixths) {
        TextView view = label(context, text, 12, 0, muted());
        if (gravity != Gravity.START) view.setGravity(gravity);
        scale.addView(view, new LinearLayout.LayoutParams(0, -2, sixths));
    }

    private TextView roundButton(int kind, String description) {
        TextView view = new TextView(context);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(raised());
        view.setBackground(
                new RippleDrawable(ColorStateList.valueOf(0x30ffffff), circle, null));
        Drawable glyph = new SoundIcons(kind, text(), dp(context, 24));
        glyph.setBounds(0, 0, dp(context, 24), dp(context, 24));
        view.setCompoundDrawablesRelative(glyph, null, null, null);
        view.setGravity(Gravity.CENTER);
        view.setPaddingRelative(dp(context, 14), 0, 0, 0);
        Lang.describe(view, description);
        view.setFocusable(true);
        view.setClickable(true);
        return view;
    }

    private void addPitch() {
        group(context, content, "Pitch");
        link = switchRow(
                context, content, SoundIcons.PITCH, "Pitch follows speed",
                "Like a record: slower sounds deeper, faster sounds higher", linked,
                (button, on) -> {
                    if (syncing) return;
                    linked = on;
                    pitch = on ? speed : 1f;
                    prefs.edit().putBoolean("pitch_link", on).apply();
                    store();
                    render();
                });
        pitchBlock = new LinearLayout(context);
        pitchBlock.setOrientation(LinearLayout.VERTICAL);
        content.addView(pitchBlock, new LinearLayout.LayoutParams(-1, -2));
        pitchBar = slider(
                context, pitchBlock, SoundIcons.PITCH, "Pitch", 24,
                Math.round(SoundValues.semitones(pitch)) + 12,
                step -> step == 12
                        ? "Natural"
                        : String.format(Locale.ROOT, "%+d semitones", step - 12),
                (step, user) -> {
                    if (syncing || !user) return;
                    if (step == 12) {
                        Haptics.play(pitchBar, HapticFeedbackConstants.CLOCK_TICK);
                    }
                    pitch = SoundValues.pitchOf(step - 12);
                    store();
                    render();
                },
                null);
    }

    private void renderScopes() {
        refreshNow();
        scopes.removeAllViews();
        boolean hasContext = list != null;
        boolean hasSong = now.track != null;
        addScope(
                ALL_MUSIC, SoundIcons.ALL, spoken ? "All podcasts" : "All music",
                spoken
                        ? "Applies to all podcasts and books"
                        : "Used unless a playlist or song has its own speed",
                true);
        if (!spoken) addScope(
                THIS_CONTEXT, SoundIcons.PLAYLIST,
                now.contextKind == null ? "This playlist" : now.contextKind,
                hasContext
                        ? "Only while playing from here"
                        : "Play a playlist, album or Liked Songs first",
                hasContext);
        String artist = now.artist.isEmpty() ? "" : " · " + Lang.name(now.artist);
        addScope(
                THIS_SONG, SoundIcons.SONG, songScope(),
                hasSong ? Lang.name(now.title) + artist : "Play a song first", hasSong);
    }

    private String songScope() {
        if (!spoken) return "This song";
        return now.track.startsWith(SongTag.AUDIOBOOK) ? "This book" : "This episode";
    }

    private void addScope(int pick, int icon, String title, String detail, boolean enabled) {
        radioRow(context, scopes, icon, title, detail, scope == pick, enabled, () -> {
            if (!enabled) {
                toast(
                        context,
                        pick == THIS_CONTEXT ? "Play a playlist first" : "Play a song first");
                return;
            }
            // A narrower choice made before would still come first.
            if (pick < THIS_SONG && now.track != null) {
                SpeedsAndEffects.clearSpeed(context, THIS_SONG, now.track, list);
            }
            if (pick < THIS_CONTEXT && list != null) {
                SpeedsAndEffects.clearSpeed(context, THIS_CONTEXT, now.track, list);
            }
            scope = pick;
            store();
            renderScopes();
            render();
        });
    }

    private void addReset() {
        group(context, content, "Start fresh");
        navRow(
                context, content, SoundIcons.RESET, "Back to normal speed",
                "1× with natural pitch",
                () -> {
                    refreshNow();
                    if (scope > ALL_MUSIC) {
                        SpeedsAndEffects.clearSpeed(context, scope, now.track, list);
                    }
                    SpeedsAndEffects.setSpeed(context, ALL_MUSIC, spoken ? now.track : null, null, 1f, 1f);
                    open(context, host);
                });
        int saved = SpeedsAndEffects.savedSpeeds(context);
        if (saved == 0) return;
        String owners = saved == 1 ? " song or playlist has" : " songs and playlists have";
        navRow(
                context, content, SoundIcons.TRASH, "Clear saved speeds",
                saved + owners + " their own speed",
                () -> AppAlert.confirm(
                        context, "Clear saved speeds?",
                        "Songs and playlists go back to your All music speed.", "Clear",
                        () -> {
                            SpeedsAndEffects.clearSavedSpeeds(context);
                            open(context, host);
                        }));
    }

    // ---- Texts ----

    static String speedText(float speed) {
        return String.format(Locale.ROOT, "%.2f×", speed);
    }

    static String pitchText(float speed, float pitch) {
        if (Math.abs(pitch - 1) < 0.001f) return "natural pitch";
        if (Math.abs(pitch - speed) < 0.001f) return pitch > 1 ? "higher pitch" : "deeper pitch";
        return String.format(Locale.ROOT, "pitch %+d", Math.round(SoundValues.semitones(pitch)));
    }
}
