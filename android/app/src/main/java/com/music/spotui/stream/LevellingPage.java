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

import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.hint;
import static com.music.spotui.stream.SettingsRows.navRow;
import static com.music.spotui.stream.SettingsRows.radioRow;
import static com.music.spotui.stream.SettingsRows.switchRow;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.LinearLayout;

/** The page "Volume levelling": how songs of different loudness are brought together. */
final class LevellingPage {
    private static final String TITLE = "Volume levelling";

    private LevellingPage() {}

    static void open(Context context, SoundSettings.Host host) {
        host.open(TITLE, SoundSettings.SOUND, () -> {
            LinearLayout content = host.content();
            SharedPreferences prefs = SoundFx.prefs(context);
            int level = prefs.getInt("level", 0);
            Runnable changed = () -> {
                SoundFx.changed();
                open(context, host);
            };
            switchRow(
                    context, content, SoundIcons.LEVEL, "Volume levelling",
                    level == 0 ? "Off" : "On", level != 0,
                    (button, on) -> {
                        prefs.edit().putInt("level", on ? lastLevel(prefs) : 0).apply();
                        changed.run();
                    });
            group(context, content, "How to level");
            radioRow(
                    context, content, SoundIcons.SONG, "Each song", "Every song plays equally loud",
                    level == 1, level != 0,
                    () -> {
                        prefs.edit().putInt("level", 1).putInt("level_mode", 1).apply();
                        changed.run();
                    });
            radioRow(
                    context, content, SoundIcons.ALBUM, "Whole albums",
                    "Keeps an album's quiet and loud moments as the artist intended", level == 2,
                    level != 0,
                    () -> {
                        prefs.edit().putInt("level", 2).putInt("level_mode", 2).apply();
                        changed.run();
                    });
            addLoudness(context, content, prefs, changed);
            addLearnedSongs(context, content, () -> open(context, host));
        });
    }

    /** The way of levelling that was in use before it was switched off. */
    private static int lastLevel(SharedPreferences prefs) {
        return Math.max(1, prefs.getInt("level_mode", 1));
    }

    private static void addLoudness(
            Context context, LinearLayout content, SharedPreferences prefs, Runnable changed) {
        int[] icons = {SoundIcons.MINUS, SoundIcons.LEVEL, SoundIcons.PLUS};
        String[] details = {
            "Calm listening with the most headroom",
            "Balanced, like most streaming apps",
            "Punchier, good for noisy places"
        };
        int loudness = prefs.getInt("loudness", 1);
        boolean on = prefs.getInt("level", 0) != 0;
        group(context, content, "Loudness");
        for (int i = 0; i < details.length; i++) {
            int pick = i;
            radioRow(
                    context, content, icons[i], SoundConfig.LOUDNESS[i], details[i],
                    loudness == i, on,
                    () -> {
                        SharedPreferences.Editor editor = prefs.edit().putInt("loudness", pick);
                        if (prefs.getInt("level", 0) == 0) editor.putInt("level", lastLevel(prefs));
                        editor.apply();
                        changed.run();
                    });
        }
    }

    private static void addLearnedSongs(Context context, LinearLayout content, Runnable reopen) {
        int learned = MeasuredLoudness.learned(context);
        String measured = learned == 0
                ? "No songs measured yet."
                : "Spotishit has measured " + learned + (learned == 1 ? " song." : " songs.");
        group(context, content, "Learned songs");
        hint(
                context, content,
                measured
                        + " The first time a song plays it settles within a couple of seconds. After that it starts at the right volume.");
        if (learned == 0) return;
        navRow(
                context, content, SoundIcons.TRASH, "Forget measured volumes",
                "Songs are measured again as you listen",
                () -> AppAlert.confirm(
                        context, "Forget measured volumes?",
                        "Spotishit measures each song again the next time it plays.", "Forget",
                        () -> {
                            MeasuredLoudness.forgetAll(context);
                            reopen.run();
                        }));
    }
}
