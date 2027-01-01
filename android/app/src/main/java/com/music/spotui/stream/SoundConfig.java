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
import com.music.spotui.auto.CarDevice;

/** The settings that a {@link SoundProcessor} works with. */
final class SoundConfig {
    /** The choices for the loudness and, in LUFS, what each of them reaches. */
    static final String[] LOUDNESS = {"Quiet", "Normal", "Loud"};
    static final float[] TARGETS = {-19f, -14f, -11f};

    final boolean eq;
    final float[] bands;
    final float preamp;
    final float bass;
    final boolean mono;
    final float balance;

    /** Loudness: 0 off, 1 the same for every song, 2 the same for every album. */
    final int level;

    /** The loudness to reach, in LUFS. */
    final float target;

    SoundConfig(
            boolean eq,
            float[] bands,
            float preamp,
            float bass,
            boolean mono,
            float balance,
            int level,
            float target) {
        this.eq = eq;
        this.bands = bands.clone();
        this.preamp = preamp;
        this.bass = bass;
        this.mono = mono;
        this.balance = balance;
        this.level = level;
        this.target = target;
    }

    /** The settings for the processors, with [profile] as the equalizer. */
    static SoundConfig of(Context c, EqualizerProfile profile) {
        SharedPreferences prefs = SoundFx.prefs(c);
        int loudness = Math.max(0, Math.min(2, prefs.getInt("loudness", 1)));
        return new SoundConfig(
                profile.on,
                profile.bands,
                profile.preamp,
                profile.bass,
                prefs.getBoolean("mono", false),
                Math.max(-1f, Math.min(1f, prefs.getFloat("balance", 0f))),
                level(c),
                TARGETS[loudness]);
    }

    /**
     * How songs are leveled: 0 not, 1 each song, 2 whole albums. Until the listener chooses, a car
     * levels each song, so that a driver need not reach for the volume.
     */
    static int level(Context c) {
        int usual = CarDevice.isCar(c) ? 1 : 0;
        return Math.max(0, Math.min(2, SoundFx.prefs(c).getInt("level", usual)));
    }

    /** Whether these settings change the sound at all. */
    boolean shapesSound() {
        if (mono || Math.abs(balance) > SoundValues.SAME || level != 0) return true;
        if (!eq) return false;
        if (Math.abs(preamp) >= SoundValues.AUDIBLE_DB) return true;
        if (Math.abs(bass) >= SoundValues.AUDIBLE_DB) return true;
        for (float band : bands) {
            if (Math.abs(band) >= SoundValues.AUDIBLE_DB) return true;
        }
        return false;
    }
}
