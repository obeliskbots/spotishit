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
import android.content.SharedPreferences;
import java.util.Iterator;
import java.util.Locale;
import org.json.JSONObject;

/** The loudness measured for each song that played, which volume levelling starts from. */
final class MeasuredLoudness {
    private static final String LOUDNESS_SONG = "t:";
    private static final String LOUDNESS_ALBUM = "a:";
    private static final Object LOUDNESS_LOCK = new Object();

    private MeasuredLoudness() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_sound_loudness", 0);
    }

    /** The gain in dB that brings a song of loudness [source] to [target]. */
    static float levelGain(float target, float source) {
        return Math.max(-15f, Math.min(10f, target - source));
    }

    /** The loudness measured for a song, or NaN. */
    static float ofSong(String track) {
        Context c = SoundFx.context();
        if (c == null || track == null) return Float.NaN;
        String saved = prefs(c).getString(LOUDNESS_SONG + track, null);
        if (saved == null) return Float.NaN;
        try {
            return Float.parseFloat(saved.split(",")[0]);
        } catch (Exception e) {
            return Float.NaN;
        }
    }

    static float ofAlbum(String album) {
        Context c = SoundFx.context();
        if (c == null || album == null) return Float.NaN;
        try {
            JSONObject songs = new JSONObject(prefs(c).getString(LOUDNESS_ALBUM + album, "{}"));
            double energy = 0;
            int count = 0;
            for (Iterator<String> tracks = songs.keys(); tracks.hasNext(); ) {
                energy += Math.pow(10, songs.getDouble(tracks.next()) / 10);
                count++;
            }
            return count == 0 ? Float.NaN : (float) (10 * Math.log10(energy / count));
        } catch (Exception e) {
            return Float.NaN;
        }
    }

    /** Saves the loudness of a song after [seconds] of it, unless more was measured before. */
    static void remember(SongTag tag, float value, int seconds) {
        Context c = SoundFx.context();
        if (c == null || tag == null || tag.track == null) return;
        // Two songs of an album can end their measurements at once, each on its own thread, and
        // both write the entry of the album.
        synchronized (LOUDNESS_LOCK) {
            remember(prefs(c), tag, value, seconds);
        }
    }

    private static void remember(SharedPreferences saved, SongTag tag, float value, int seconds) {
        if (measuredSeconds(saved.getString(LOUDNESS_SONG + tag.track, null)) > seconds) return;
        SharedPreferences.Editor edit = saved.edit();
        String entry = String.format(Locale.ROOT, "%.2f,%d", value, seconds);
        edit.putString(LOUDNESS_SONG + tag.track, entry);
        if (tag.album != null) {
            String album = LOUDNESS_ALBUM + tag.album;
            try {
                JSONObject songs = new JSONObject(saved.getString(album, "{}"));
                songs.put(tag.track, Math.round(value * 100) / 100.0);
                edit.putString(album, songs.toString());
            } catch (Exception ignored) {
            }
        }
        edit.apply();
    }

    /** How much of a song its saved loudness [entry] stands for; the smallest number for none. */
    private static int measuredSeconds(String entry) {
        if (entry == null) return Integer.MIN_VALUE;
        try {
            return Integer.parseInt(entry.split(",")[1]);
        } catch (Exception ignored) {
            return Integer.MIN_VALUE;
        }
    }

    /** The number of songs whose loudness is known. */
    static int learned(Context c) {
        int count = 0;
        for (String name : prefs(c).getAll().keySet()) {
            if (name.startsWith(LOUDNESS_SONG)) count++;
        }
        return count;
    }

    static void forgetAll(Context c) {
        synchronized (LOUDNESS_LOCK) {
            prefs(c).edit().clear().apply();
        }
    }
}
