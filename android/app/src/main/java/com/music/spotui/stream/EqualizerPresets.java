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
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The bands of the equalizer and its presets: the built-in ones and those of the listener. */
final class EqualizerPresets {
    /** The middle of each band in Hz. */
    static final int[] BANDS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

    static final String[] BAND_NAMES = {
        "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"
    };

    static final String[] PRESETS = {
        "Flat",
        "Bass boost",
        "Bass reducer",
        "Treble boost",
        "Treble reducer",
        "Vocal",
        "Rock",
        "Pop",
        "Hip-hop",
        "Electronic",
        "Acoustic",
        "Classical",
        "Jazz",
        "Loudness",
        "Late night",
        "Small speakers"
    };

    static final float[][] PRESET_BANDS = {
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {2.5f, 5.5f, 4.5f, 1, -1, -0.5f, 0, 0, 0.5f, 0.5f},
        {-6, -5, -4, -2, -0.5f, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0.5f, 2, 3.5f, 5, 6},
        {0, 0, 0, 0, 0, -0.5f, -2, -3.5f, -5, -6},
        {-2, -2, -1, 0.5f, 2.5f, 3.5f, 3.5f, 2, 0.5f, -1},
        {4.5f, 3.5f, 2, 0, -1, -0.5f, 1, 2.5f, 3.5f, 4},
        {-1, 0, 1.5f, 3, 3.5f, 2.5f, 1, 0, 0.5f, 1},
        {5, 4.5f, 3, 1, -0.5f, -0.5f, 0.5f, 0.5f, 1.5f, 2},
        {4.5f, 4, 2, 0, -1.5f, 0, 0.5f, 2, 3.5f, 4.5f},
        {3, 2.5f, 1.5f, 0.5f, 1, 1, 2, 2.5f, 2.5f, 1.5f},
        {3.5f, 3, 2, 1, -0.5f, -0.5f, 0, 1.5f, 2.5f, 3},
        {3, 2, 1, 1.5f, -1, -1, 0, 1, 2, 3},
        {5, 4, 2, 0, -1, -1, 0, 1.5f, 3.5f, 4.5f},
        {-3, -2, -1, 0, 1, 1.5f, 1, 0, -1.5f, -2.5f},
        {-4, -2, 1.5f, 3, 2.5f, 1.5f, 1, 1.5f, 2, 1}
    };

    static final String[] PRESET_HINTS = {
        "Untouched sound",
        "More low end",
        "Less boom",
        "More sparkle",
        "Softer highs",
        "Clearer voices",
        "Punchy and bright",
        "Bright mids",
        "Deep bass, crisp hats",
        "Big lows and highs",
        "Warm and natural",
        "Wide and airy",
        "Smooth and round",
        "Full sound at low volume",
        "Gentle, no harsh peaks",
        "Fuller on phone speakers"
    };

    /** The built-in preset that also turns on {@link BassBoost} through the Bass boost slider. */
    static final String BASS_PRESET = "Bass boost";

    /** The Bass boost slider value the {@link #BASS_PRESET} preset sets, in dB. */
    static final float PRESET_BASS_DB = 12f;

    /**
     * Values the preset set in earlier versions; leaving the preset at one of them also turns the
     * slider off.
     */
    static final float[] OLD_PRESET_BASS_DB = {6f, 8f};
    /** Where the presets of the listener are saved. */
    static final String USER_PRESETS = "user_presets";

    private EqualizerPresets() {}

    /** The bands of the preset [name], or null when there is none. */
    static float[] presetBands(Context c, String name) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (PRESETS[i].equals(name)) return PRESET_BANDS[i].clone();
        }
        JSONArray saved = userPresets(c);
        for (int i = 0; i < saved.length(); i++) {
            JSONObject preset = saved.optJSONObject(i);
            if (preset == null || !preset.optString("name").equals(name)) continue;
            float[] bands = new float[BANDS.length];
            readBands(preset, bands);
            return bands;
        }
        return null;
    }

    /** The name of the preset with these [bands], or "Custom". */
    static String matchPreset(Context c, float[] bands) {
        for (int i = 0; i < PRESETS.length; i++) {
            if (SoundValues.same(PRESET_BANDS[i], bands)) return PRESETS[i];
        }
        JSONArray saved = userPresets(c);
        for (int i = 0; i < saved.length(); i++) {
            JSONObject preset = saved.optJSONObject(i);
            String name = preset == null ? "" : preset.optString("name");
            float[] presetBands = presetBands(c, name);
            if (presetBands != null && SoundValues.same(presetBands, bands)) return name;
        }
        return "Custom";
    }

    /**
     * The Bass boost slider value after the preset changes from [from] to [to], when the slider was
     * at [bass]. The Bass boost preset raises the slider to {@link #PRESET_BASS_DB}; leaving that
     * preset puts the slider back to off only when it is still at the value the preset set, so a
     * boost the listener chose stays.
     */
    static float bassForPreset(String from, String to, float bass) {
        if (BASS_PRESET.equals(to)) return Math.max(bass, PRESET_BASS_DB);
        if (!BASS_PRESET.equals(from)) return bass;
        if (Math.abs(bass - PRESET_BASS_DB) < 0.01f) return 0f;
        for (float old : OLD_PRESET_BASS_DB) {
            if (Math.abs(bass - old) < 0.01f) return 0f;
        }
        return bass;
    }

    /** The presets that the listener saved. */
    static JSONArray userPresets(Context c) {
        try {
            return new JSONArray(SoundFx.prefs(c).getString(USER_PRESETS, "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static void saveUserPreset(Context c, String name, float[] bands) {
        JSONArray next = new JSONArray();
        try {
            copyPresets(userPresets(c), next, saved -> !saved.equalsIgnoreCase(name));
            JSONObject preset = new JSONObject();
            preset.put("name", name);
            preset.put("bands", bandsJson(bands));
            next.put(preset);
        } catch (Exception ignored) {
        }
        SoundFx.prefs(c).edit().putString(USER_PRESETS, next.toString()).apply();
    }

    static void deleteUserPreset(Context c, String name) {
        JSONArray next = new JSONArray();
        try {
            copyPresets(userPresets(c), next, saved -> !saved.equals(name));
        } catch (Exception ignored) {
        }
        SoundFx.prefs(c).edit().putString(USER_PRESETS, next.toString()).apply();
    }

    private static void copyPresets(JSONArray from, JSONArray to, Predicate<String> keep)
            throws JSONException {
        for (int i = 0; i < from.length(); i++) {
            JSONObject preset = from.getJSONObject(i);
            if (keep.test(preset.optString("name"))) to.put(preset);
        }
    }

    static JSONArray bandsJson(float[] bands) throws JSONException {
        JSONArray json = new JSONArray();
        for (float band : bands) {
            json.put((double) band);
        }
        return json;
    }

    /** Fills [bands] with the values that [json] holds. */
    static void readBands(JSONObject json, float[] bands) {
        JSONArray saved = json.optJSONArray("bands");
        if (saved == null) return;
        for (int i = 0; i < Math.min(saved.length(), bands.length); i++) {
            bands[i] = SoundValues.clampBand((float) saved.optDouble(i, 0));
        }
    }
}
