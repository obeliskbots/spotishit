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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The equalizers that are saved: the shared one, one for each device that sound came out of, and
 * those of single songs.
 */
final class SavedEqualizers {
    private static final String EQ_DEVICE = "eq:";
    static final String EQ_ALL = "eq:all";
    private static final String EQ_DEVICE_NAME = "eqname:";
    private static final String EQ_DEVICE_KIND = "eqkind:";
    private static final String EQ_SONG = "eq_t:";
    private static final String EQ_SONG_NAME = "eqsong:";

    private SavedEqualizers() {}

    // ---- For each device ----

    static boolean perDevice(Context c) {
        return SoundFx.prefs(c).getBoolean("per_device", true);
    }

    static String profileKey(Context c) {
        return perDevice(c) ? EQ_DEVICE + SoundFx.route().key : EQ_ALL;
    }

    static boolean ownProfile(Context c) {
        return perDevice(c) && SoundFx.prefs(c).contains(EQ_DEVICE + SoundFx.route().key);
    }

    static EqualizerProfile profile(Context c) {
        SharedPreferences prefs = SoundFx.prefs(c);
        String own = perDevice(c) ? prefs.getString(EQ_DEVICE + SoundFx.route().key, null) : null;
        return EqualizerProfile.parse(own != null ? own : prefs.getString(EQ_ALL, null));
    }

    static void saveProfile(Context c, EqualizerProfile profile) {
        SoundRoute device = SoundFx.route();
        SharedPreferences.Editor edit = SoundFx.prefs(c).edit();
        edit.putString(profileKey(c), profile.json().toString());
        if (perDevice(c)) {
            edit.putString(EQ_DEVICE_NAME + device.key, device.name);
            edit.putInt(EQ_DEVICE_KIND + device.key, device.kind);
        }
        edit.apply();
        SoundFx.reload(c);
    }

    /** Devices with an equalizer of their own: key, name, kind and preset name. */
    static List<String[]> savedDevices(Context c) {
        SharedPreferences prefs = SoundFx.prefs(c);
        List<String[]> devices = new ArrayList<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String name = entry.getKey();
            if (!name.startsWith(EQ_DEVICE) || name.equals(EQ_ALL)) continue;
            String key = name.substring(EQ_DEVICE.length());
            devices.add(new String[] {
                key,
                prefs.getString(EQ_DEVICE_NAME + key, key),
                String.valueOf(prefs.getInt(EQ_DEVICE_KIND + key, SoundRoute.OTHER)),
                presetOf(entry.getValue())
            });
        }
        Collections.sort(devices, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return devices;
    }

    /** The preset of the saved equalizer [json], or "Off". */
    private static String presetOf(Object json) {
        EqualizerProfile profile = EqualizerProfile.parse(String.valueOf(json));
        return profile.on ? profile.preset : "Off";
    }

    static void forgetDevice(Context c, String key) {
        SoundFx.prefs(c).edit()
                .remove(EQ_DEVICE + key)
                .remove(EQ_DEVICE_NAME + key)
                .remove(EQ_DEVICE_KIND + key)
                .apply();
        SoundFx.reload(c);
    }

    // ---- For single songs ----

    /** Preference key of the equalizer saved for one song. */
    static String songEqKey(String track) {
        return EQ_SONG + track;
    }

    /** True when [track] has an equalizer of its own. */
    static boolean hasSongEq(Context c, String track) {
        return c != null && track != null && SoundFx.prefs(c).contains(songEqKey(track));
    }

    /** The equalizer saved for [track], or null when it follows the device or default equalizer. */
    static EqualizerProfile songProfile(Context c, String track) {
        if (c == null || track == null) return null;
        String text = SoundFx.prefs(c).getString(songEqKey(track), null);
        return text == null ? null : EqualizerProfile.parse(text);
    }

    /**
     * Saves [profile] as the equalizer of [track] (with its title and artist for the list of saved
     * songs) and applies it to every player that plays that song.
     */
    static void saveSongProfile(
            Context c, String track, String title, String artist, EqualizerProfile profile) {
        if (c == null || track == null) return;
        String names = (title == null ? "" : title) + "\n" + (artist == null ? "" : artist);
        SoundFx.prefs(c).edit()
                .putString(songEqKey(track), profile.json().toString())
                .putString(EQ_SONG_NAME + track, names)
                .apply();
        SoundFx.reload(c);
    }

    /** Removes the equalizer saved for [track]; the song follows the shared equalizer again. */
    static void forgetSongProfile(Context c, String track) {
        if (c == null || track == null) return;
        SoundFx.prefs(c).edit().remove(songEqKey(track)).remove(EQ_SONG_NAME + track).apply();
        SoundFx.reload(c);
    }

    /** Songs with an equalizer of their own: track key, title, artist and preset name. */
    static List<String[]> savedSongEqs(Context c) {
        SharedPreferences prefs = SoundFx.prefs(c);
        List<String[]> songs = new ArrayList<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (!entry.getKey().startsWith(EQ_SONG)) continue;
            String track = entry.getKey().substring(EQ_SONG.length());
            String[] names = prefs.getString(EQ_SONG_NAME + track, "").split("\n", 2);
            songs.add(new String[] {
                track,
                names.length > 0 && !names[0].isEmpty() ? names[0] : track,
                names.length > 1 ? names[1] : "",
                presetOf(entry.getValue())
            });
        }
        Collections.sort(songs, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return songs;
    }
}
