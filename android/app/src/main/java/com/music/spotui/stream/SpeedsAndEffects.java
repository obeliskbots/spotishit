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
import com.music.spotui.di.SongPlayer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The speeds, pitches and effects that are saved. Each is saved for one of three scopes: all songs
 * (0), the playlist, album or other list that plays (1), or one song (2).
 */
public final class SpeedsAndEffects {
    /** The scopes of a saved speed or effect. */
    private static final int ALL_SONGS = 0;

    private static final int LIST = 1;
    private static final int SONG = 2;

    /** Where the speed for every podcast episode is stored. */
    static final String PODCAST_SPEED = "speed_podcast";

    /** Names of the saved settings; those that end with ":" are followed by a key. */
    private static final String SPEED_ALL = "speed";

    private static final String SPEED_LIST = "speed_c:";
    private static final String SPEED_SONG = "speed_t:";
    private static final String FX_LIST = "fx_c:";
    private static final String FX_SONG = "fx_t:";
    private static final String FX_ON = "fx_on";
    private static final String FX_VALUES = "fx_values";
    private static final String SCOPE = "np_scope";

    /** The effect saved for all songs (Settings > Sound effects, or "All music" in Now Playing). */
    static volatile SoundEffect globalFx = SoundEffect.OFF;

    /** Effects saved for songs and lists, by their saved text. */
    private static final Map<String, SoundEffect> SCOPED_FX = new ConcurrentHashMap<>();

    private SpeedsAndEffects() {}

    /** Reads the effect for all songs again. */
    static void read(Context c) {
        float[] values =
                fxOn(c) ? SoundEffect.parse(SoundFx.prefs(c).getString(FX_VALUES, null)) : null;
        globalFx = values == null ? SoundEffect.OFF : new SoundEffect(values);
        migrateScope(c);
    }

    /**
     * True while "All music" is the chosen mode in Now Playing: the speed and effect saved for all
     * songs apply everywhere. In the other modes each song uses its own choice, then its
     * playlist's, and songs without one play normally (an all-songs effect that does not change
     * speed, such as extra bass, still applies to them).
     */
    static boolean allSongs(Context c) {
        return SoundFx.prefs(c).getInt(SCOPE, SONG) == ALL_SONGS;
    }

    /**
     * Builds without separate modes applied the all-songs speed underneath every song. On the first
     * start after the update, a user who had an all-songs speed or speed effect keeps hearing it:
     * the "All music" mode is turned on once.
     */
    private static void migrateScope(Context c) {
        SharedPreferences prefs = SoundFx.prefs(c);
        if (prefs.getBoolean("scope_v2", false)) return;
        SharedPreferences.Editor edit = prefs.edit().putBoolean("scope_v2", true);
        float[] all = parseSpeed(prefs.getString(SPEED_ALL, null));
        boolean speed =
                all != null
                        && (Math.abs(all[0] - 1) > SoundValues.SAME
                                || Math.abs(all[1] - 1) > SoundValues.SAME);
        if (speed || globalFx.changesSpeed()) edit.putInt(SCOPE, ALL_SONGS);
        edit.apply();
    }

    // ---- Effects ----

    static boolean fxOn(Context c) {
        return SoundFx.prefs(c).getBoolean(FX_ON, false);
    }

    /** The values of the effect for all songs, also while it is switched off. */
    static float[] fxValues(Context c) {
        float[] saved = SoundEffect.parse(SoundFx.prefs(c).getString(FX_VALUES, null));
        return saved != null ? saved : SoundScenes.VALUES[0].clone();
    }

    /** Saves the effect for all songs. */
    static void setFx(Context c, boolean on, float[] values) {
        SharedPreferences.Editor edit = SoundFx.prefs(c).edit();
        edit.putBoolean(FX_ON, on);
        edit.putString(FX_VALUES, SoundEffect.format(values));
        edit.putString("fx_scene", SoundScenes.nameOf(values));
        // An effect that changes speed, chosen for all songs, turns on the "All music" mode so it
        // is heard; per-song choices are kept and return when another mode is picked.
        if (on && new SoundEffect(values).changesSpeed()) edit.putInt(SCOPE, ALL_SONGS);
        edit.apply();
        SoundFx.reload(c);
        SoundFx.tellListeners();
    }

    /** Saves an effect for one song (scope 2), one playlist (1) or all songs (0). */
    static void setFxAt(
            Context c, int scope, String track, String context, boolean on, float[] values) {
        String key = fxKey(scope, track, context);
        if (key == null) {
            setFx(c, on, values);
            return;
        }
        SoundFx.prefs(c).edit().putString(key, on ? SoundEffect.format(values) : "off").apply();
        SoundFx.updateFx(c);
        SoundFx.poke();
        // Effects run on decoded audio only, so the playing song leaves hardware offload when it
        // gets an effect of its own and may return to it when the effect is removed.
        SongPlayer.refreshAudioOffload();
        SoundFx.tellListeners();
    }

    /** The effect that applies to [track] in [context] in the current mode. */
    static SoundEffect fxFor(Context c, String track, String context) {
        if (c == null) return globalFx;
        if (allSongs(c)) return globalFx;
        SharedPreferences prefs = SoundFx.prefs(c);
        String saved = track == null ? null : prefs.getString(FX_SONG + track, null);
        if (saved == null && context != null) saved = prefs.getString(FX_LIST + context, null);
        if (saved != null) return parseScoped(saved);
        return globalFx.changesSpeed() ? SoundEffect.OFF : globalFx;
    }

    /** The effect that was saved as [text]; equal texts give the same object. */
    private static SoundEffect parseScoped(String text) {
        if (text == null || text.equals("off")) return SoundEffect.OFF;
        SoundEffect cached = SCOPED_FX.get(text);
        if (cached == null) {
            float[] values = SoundEffect.parse(text);
            cached = values == null ? SoundEffect.OFF : new SoundEffect(values);
            if (SCOPED_FX.size() > 64) SCOPED_FX.clear();
            SCOPED_FX.put(text, cached);
        }
        return cached;
    }

    /** Where an effect is saved for a song or a list, or null for all songs. */
    private static String fxKey(int scope, String track, String context) {
        if (scope == SONG && track != null) return FX_SONG + track;
        if (scope == LIST && context != null) return FX_LIST + context;
        return null;
    }

    // ---- Speed and pitch ----

    /** The speed and the pitch at which [track] plays in [context]. */
    static float[] speedFor(Context c, String track, String context) {
        SharedPreferences prefs = SoundFx.prefs(c);
        if (SongTag.isSpoken(track)) {
            float[] own = parseSpeed(prefs.getString(SPEED_SONG + track, null));
            return own != null ? own : podcastSpeed(c);
        }
        SoundEffect effect = fxFor(c, track, context);
        if (effect.changesSpeed()) return effect.speedAndPitch();
        float[] saved = null;
        if (allSongs(c)) {
            saved = parseSpeed(prefs.getString(SPEED_ALL, null));
        } else {
            if (track != null) saved = parseSpeed(prefs.getString(SPEED_SONG + track, null));
            if (saved == null && context != null)
                saved = parseSpeed(prefs.getString(SPEED_LIST + context, null));
        }
        return saved == null ? new float[] {1f, 1f} : saved;
    }

    /** Which saved choice applies to [track]: 2 its own, 1 its playlist's, 0 none or all songs. */
    static int speedScope(Context c, String track, String context) {
        SharedPreferences prefs = SoundFx.prefs(c);
        if (SongTag.isSpoken(track)) return prefs.contains(SPEED_SONG + track) ? SONG : ALL_SONGS;
        if (allSongs(c)) return ALL_SONGS;
        if (track != null
                && (prefs.contains(SPEED_SONG + track) || prefs.contains(FX_SONG + track)))
            return SONG;
        if (context != null
                && (prefs.contains(SPEED_LIST + context) || prefs.contains(FX_LIST + context)))
            return LIST;
        return ALL_SONGS;
    }

    /** Saves a speed and a pitch for one song (scope 2), one list (1) or all songs (0). */
    static void setSpeed(
            Context c, int scope, String track, String context, float speed, float pitch) {
        // An episode's speed is saved for that episode or for all podcasts, never for music.
        if (SongTag.isSpoken(track)) {
            SoundFx.prefs(c).edit()
                    .putString(episodeKey(scope, track), speedText(speed, pitch))
                    .apply();
            SoundFx.poke();
            return;
        }
        String key = fxKey(scope, track, context);
        replaceFxSpeed(c, key, scope, track, context);
        SharedPreferences.Editor edit = SoundFx.prefs(c).edit();
        edit.putString(speedKey(scope, track, context), speedText(speed, pitch));
        if (key == null) edit.putInt(SCOPE, ALL_SONGS);
        edit.apply();
        SoundFx.poke();
    }

    /**
     * Takes the speed out of the effect that is saved as [key], because a speed set by hand at the
     * same place replaces it.
     */
    private static void replaceFxSpeed(
            Context c, String key, int scope, String track, String context) {
        SoundEffect saved = globalFx;
        if (key != null) {
            SharedPreferences prefs = SoundFx.prefs(c);
            saved = prefs.contains(key) ? parseScoped(prefs.getString(key, null)) : SoundEffect.OFF;
        }
        if (!saved.changesSpeed()) return;
        float[] values = saved.values.clone();
        values[SoundEffect.SPEED] = 0;
        values[SoundEffect.SEMITONES] = 0;
        values[SoundEffect.LINKED] = 0;
        setFxAt(c, scope, track, context, new SoundEffect(values).changesSound(), values);
    }

    /** Removes what is saved for a song or a list, both its speed and its effect. */
    static void clearSpeed(Context c, int scope, String track, String context) {
        if (SongTag.isSpoken(track)) {
            SoundFx.prefs(c).edit().remove(episodeKey(scope, track)).apply();
            SoundFx.poke();
            return;
        }
        SharedPreferences.Editor edit =
                SoundFx.prefs(c).edit().remove(speedKey(scope, track, context));
        String key = fxKey(scope, track, context);
        if (key != null) edit.remove(key);
        edit.apply();
        SoundFx.updateFx(c);
        SoundFx.poke();
        SongPlayer.refreshAudioOffload();
    }

    /** Where a speed is saved: for a song, for a list, or for all songs. */
    static String speedKey(int scope, String track, String context) {
        if (scope == SONG && track != null) return SPEED_SONG + track;
        if (scope == LIST && context != null) return SPEED_LIST + context;
        return SPEED_ALL;
    }

    /** Speed and pitch from their saved text, or null when it cannot be read. */
    static float[] parseSpeed(String text) {
        if (text == null) return null;
        try {
            String[] parts = text.split(",");
            float speed = Float.parseFloat(parts[0]);
            float pitch = Float.parseFloat(parts[1]);
            return new float[] {SoundValues.clampSpeed(speed), SoundValues.clampPitch(pitch)};
        } catch (Exception e) {
            return null;
        }
    }

    private static String speedText(float speed, float pitch) {
        return String.format(
                Locale.ROOT, "%.3f,%.4f",
                SoundValues.clampSpeed(speed), SoundValues.clampPitch(pitch));
    }

    // ---- Podcasts ----

    /**
     * The speed and pitch for podcast episodes, used by every episode that has no speed of its own.
     * Music speeds, playlist speeds and sound-effect speeds never apply to episodes.
     */
    public static float[] podcastSpeed(Context c) {
        float[] saved = parseSpeed(SoundFx.prefs(c).getString(PODCAST_SPEED, null));
        return saved == null ? new float[] {1f, 1f} : saved;
    }

    /** Saves the podcast speed (pitch unchanged) and applies it to an episode that is playing. */
    public static void setPodcastSpeed(Context c, float speed) {
        String text = speedText(speed, podcastSpeed(c)[1]);
        SoundFx.prefs(c).edit().putString(PODCAST_SPEED, text).apply();
        SoundFx.poke();
    }

    private static String episodeKey(int scope, String track) {
        return scope == SONG ? SPEED_SONG + track : PODCAST_SPEED;
    }

    // ---- Everything that was saved ----

    /** The number of songs and lists with a speed or an effect of their own. */
    static int savedSpeeds(Context c) {
        Set<String> owners = new HashSet<>();
        for (String name : SoundFx.prefs(c).getAll().keySet()) {
            if (scopedKey(name)) owners.add(name.substring(name.indexOf('_') + 2));
        }
        return owners.size();
    }

    static void clearSavedSpeeds(Context c) {
        SharedPreferences prefs = SoundFx.prefs(c);
        SharedPreferences.Editor edit = prefs.edit();
        for (String name : prefs.getAll().keySet()) {
            if (scopedKey(name)) edit.remove(name);
        }
        edit.apply();
        SoundFx.updateFx(c);
        SoundFx.poke();
        SongPlayer.refreshAudioOffload();
    }

    /** Whether the setting [name] belongs to one song or one list. */
    private static boolean scopedKey(String name) {
        return name.startsWith(SPEED_SONG)
                || name.startsWith(SPEED_LIST)
                || name.startsWith(FX_SONG)
                || name.startsWith(FX_LIST);
    }
}
