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

import java.util.Arrays;

/** The ready-made effects, such as "Slowed + reverb": their names, hints and values. */
final class SoundScenes {
    static final String[] NAMES = {
        "Slowed + reverb",
        "Nightcore",
        "Night mode",
        "8D audio",
        "Sped up",
        "Concert hall",
        "Bass boosted",
        "Wide stereo",
        "Karaoke",
        "Lo-fi",
        "Vaporwave",
        "Daycore",
        "Studio room",
        "Speakers in a room",
        "Underwater",
        "Old radio",
        "Next room",
        "Cinema",
        "Clear voice",
        "Chipmunk",
        "Deep voice",
        "Cathedral",
        "Warm tape",
        "Mono AM"
    };

    static final String[] HINTS = {
        "Slower, deeper and dreamy",
        "Faster and higher",
        "Quiet parts louder, loud parts softer",
        "Music circles around your head",
        "A little faster and brighter",
        "Big live space",
        "Heavy low end with punch",
        "Opens up the left and right",
        "Turns down centred vocals",
        "Soft, warm and relaxed",
        "Slow, hazy and nostalgic",
        "Slow and deep, no echo",
        "A small, tight room",
        "Headphones sound like speakers",
        "Muffled, like under water",
        "Thin and crunchy",
        "Like a party through the wall",
        "Wide with deep bass",
        "Tighter speech and vocals",
        "High, squeaky voices",
        "Low, heavy voices",
        "Huge, long echo",
        "Soft highs, gentle crunch",
        "Narrow, vintage sound"
    };

    static final float[][] VALUES = {
        {0.34f, 0.8f, 0, 0, 0, 0, 9000, 0, 0, 0, 0, 0.85f, 0, 1},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.25f, 0, 1},
        {0, 0, 1f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0.16f, 0.5f, 0, 0, 0, 0.11f, 0, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.15f, 0, 1},
        {0.4f, 0.9f, 0, 0.3f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 18f, 0, 0, 0, 0},
        {0, 0, 0, 0.7f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0.9f, 0, 0, 0, 0, 0},
        {0.1f, 0.4f, 0.3f, -0.2f, 0, 0, 3800, 120, 0, 2f, 0.3f, 0.95f, 0, 1},
        {0.3f, 0.75f, 0, 0.2f, 0, 0, 6000, 0, 0, 2f, 0.1f, 0.8f, 0, 1},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.8f, 0, 1},
        {0.14f, 0.25f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0.06f, 0.3f, 0, 0, 0.6f, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0.22f, 0.6f, 0, 0, 0, 0, 600, 0, 0, 3f, 0, 0, 0, 0},
        {0, 0, 0.5f, -1f, 0, 0, 3200, 400, 0, 0, 0.4f, 0, 0, 0},
        {0.25f, 0.5f, 0, -0.4f, 0, 0, 900, 0, 0, 5f, 0, 0, 0, 0},
        {0.2f, 0.7f, 0.3f, 0.4f, 0, 0, 0, 0, 0, 4f, 0, 0, 0, 0},
        {0, 0, 0.6f, 0, 0, 0, 0, 120, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 5, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -4, 0},
        {0.55f, 1f, 0, 0.2f, 0, 0, 7000, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0.25f, 0, 0, 0, 7500, 40, 0, 2f, 0.22f, 0, 0, 0},
        {0, 0, 0.4f, -1f, 0, 0, 4500, 250, 0, 0, 0.15f, 0, 0, 0}
    };

    static {
        // Scenes are written with the first fourteen values; the reverb values after them are 0
        // (automatic).
        for (int i = 0; i < VALUES.length; i++) {
            VALUES[i] = Arrays.copyOf(VALUES[i], SoundEffect.SIZE);
        }
    }

    /** The Bass boosted values before {@link BassBoost} (compressor 0.2, bass 8 dB, drive 0.15). */
    private static final float[] OLD_BASS_BOOSTED = {
        0, 0, 0.2f, 0, 0, 0, 0, 0, 0, 8f, 0.15f, 0, 0, 0
    };

    /**
     * The Bass boosted values from the first {@link BassBoost} until the stronger tuning (bass 9
     * dB).
     */
    private static final float[] NINE_DB_BASS_BOOSTED = {0, 0, 0, 0, 0, 0, 0, 0, 0, 9f, 0, 0, 0, 0};

    /** The Bass boosted values from the 12 dB tuning until the 18 dB range. */
    private static final float[] TWELVE_DB_BASS_BOOSTED = {
        0, 0, 0, 0, 0, 0, 0, 0, 0, 12f, 0, 0, 0, 0
    };

    private SoundScenes() {}

    /** Whether [values] are those that "Bass boosted" had in an earlier version. */
    static boolean isEarlierBassBoosted(float[] values) {
        return SoundValues.same(OLD_BASS_BOOSTED, values)
                || SoundValues.same(NINE_DB_BASS_BOOSTED, values)
                || SoundValues.same(TWELVE_DB_BASS_BOOSTED, values);
    }

    /** The name of the effect with the values [v], or "Custom". */
    static String nameOf(float[] v) {
        for (int i = 0; i < NAMES.length; i++) {
            if (SoundValues.same(VALUES[i], v)) return NAMES[i];
        }
        return "Custom";
    }

    static int indexOf(String name) {
        return Arrays.asList(NAMES).indexOf(name);
    }
}
