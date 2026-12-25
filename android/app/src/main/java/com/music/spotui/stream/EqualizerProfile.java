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

import org.json.JSONObject;

/** An equalizer: its bands, levels and the name of its preset. */
final class EqualizerProfile {
    boolean on;
    String preset = "Flat";
    float[] bands = new float[EqualizerPresets.BANDS.length];
    float preamp;
    float bass;

    /** The headphones whose correction was chosen last ({@link HeadphoneProfiles}), or "". */
    String phones = "";

    /** What that correction added to {@link #preamp}. */
    float phonesLevel;

    /**
     * Whether {@link #preset} names the correction for {@link #phones}. It has a mark of its own
     * because a preset of the listener's may have the name of the same model.
     */
    private boolean corrected;

    /** Whether the bands are the correction for {@link #phones}, unchanged. */
    boolean corrected() {
        return corrected && phones.equals(preset);
    }

    /** Names the preset that the bands are now, which is not a correction. */
    void name(String preset) {
        this.preset = preset;
        corrected = false;
    }

    /** Takes the bands, their name and the switch back from {@code earlier}. */
    void restore(EqualizerProfile earlier) {
        on = earlier.on;
        bands = earlier.bands;
        preset = earlier.preset;
        corrected = earlier.corrected;
    }

    /** Sets the correction for the headphones {@code name} and switches the equalizer on. */
    void correct(String name, float[] gains, float level) {
        bass = EqualizerPresets.bassForPreset(preset, name, bass);
        endCorrection();
        for (int i = 0; i < bands.length; i++) {
            bands[i] = SoundValues.clampBand(gains[i]);
        }
        float before = preamp;
        preamp = SoundValues.clampBand(preamp + level);
        preset = name;
        phones = name;
        corrected = true;
        phonesLevel = preamp - before;
        on = true;
    }

    /**
     * Before another preset is set: the overall level goes back to what it was without the
     * correction.
     */
    void endCorrection() {
        preamp = Math.min(6f, SoundValues.clampBand(preamp - phonesLevel));
        phones = "";
        phonesLevel = 0;
        corrected = false;
    }

    JSONObject json() {
        JSONObject json = new JSONObject();
        try {
            json.put("on", on);
            json.put("preset", preset);
            json.put("pre", (double) preamp);
            json.put("bass", (double) bass);
            if (!phones.isEmpty()) {
                json.put("phones", phones);
                json.put("phonesPre", (double) phonesLevel);
                json.put("corrected", corrected());
            }
            json.put("bands", EqualizerPresets.bandsJson(bands));
        } catch (Exception ignored) {
        }
        return json;
    }

    /** The equalizer that {@link #json} wrote; what is missing in [text] keeps its default. */
    static EqualizerProfile parse(String text) {
        EqualizerProfile profile = new EqualizerProfile();
        if (text == null) return profile;
        try {
            JSONObject json = new JSONObject(text);
            profile.on = json.optBoolean("on");
            profile.preset = json.optString("preset", "Flat");
            profile.preamp = (float) json.optDouble("pre", 0);
            profile.bass = (float) json.optDouble("bass", 0);
            profile.phones = json.optString("phones");
            profile.phonesLevel = (float) json.optDouble("phonesPre", 0);
            // Earlier versions saved no mark; there the name of the model was the only one.
            profile.corrected = !profile.phones.isEmpty() && json.optBoolean("corrected", true);
            EqualizerPresets.readBands(json, profile.bands);
        } catch (Exception ignored) {
        }
        return profile;
    }

    EqualizerProfile copy() {
        return parse(json().toString());
    }
}
