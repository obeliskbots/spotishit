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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Checks the gain, harmonics and limits of {@link BassBoost}. */
public class BassBoostTest {
    private static final int RATE = 48000;

    /** Output of one second of a stereo signal made by [source] through a boost of [db]. */
    private static float[] run(float db, java.util.function.IntToDoubleFunction source) {
        BassBoost boost = new BassBoost();
        boost.configure(db, RATE);
        float[] out = new float[RATE];
        float[] frame = new float[2];
        for (int n = 0; n < RATE; n++) {
            float x = (float) source.applyAsDouble(n);
            frame[0] = x; frame[1] = x;
            // The processor skips the stage while no boost is set, as here.
            if (boost.active()) boost.process(frame, 2);
            assertFalse(Float.isNaN(frame[0]) || Float.isInfinite(frame[0]));
            assertEquals("channels stay equal for a centred signal", frame[0], frame[1], 1e-6f);
            out[n] = frame[0];
        }
        return out;
    }

    private static double sine(double hz, double amplitude, int n) { return amplitude * Math.sin(2 * Math.PI * hz * n / RATE); }

    /** RMS gain in dB of a sine at [hz] and [amplitude], measured over its second half second. */
    private static double gainDb(float db, double hz, double amplitude) {
        float[] out = run(db, n -> sine(hz, amplitude, n));
        double in = 0, sum = 0;
        for (int n = RATE / 2; n < RATE; n++) { double x = sine(hz, amplitude, n); in += x * x; sum += out[n] * out[n]; }
        return 10 * Math.log10(sum / in);
    }

    /** Amplitude of the [hz] component in the second half second of [signal] (Goertzel). */
    private static double amplitudeAt(float[] signal, double hz) {
        int start = RATE / 2, count = RATE / 2;
        double w = 2 * Math.PI * hz / RATE, coefficient = 2 * Math.cos(w), s1 = 0, s2 = 0;
        for (int n = start; n < start + count; n++) { double s = signal[n] + coefficient * s1 - s2; s2 = s1; s1 = s; }
        double power = s1 * s1 + s2 * s2 - coefficient * s1 * s2;
        return 2 * Math.sqrt(Math.max(0, power)) / count;
    }

    @Test
    public void responseRaisesTheBassBandAndNotTheSubRumble() {
        double bass = BassBoost.responseDb(9f, 55, RATE);
        double mids = BassBoost.responseDb(9f, 1000, RATE);
        double rumble = BassBoost.responseDb(9f, 15, RATE);
        assertTrue("bass over mids " + (bass - mids), bass - mids >= 10);
        // The bass band and the 330 Hz cut leak a few tenths of a dB into 1 kHz.
        assertEquals("mids only lose the headroom", -BassBoost.HEADROOM_PER_DB * 9, mids, 0.6);
        assertTrue("rumble below bass", rumble < bass - 4);
        assertEquals(0, BassBoost.responseDb(0f, 55, RATE), 1e-9);
    }

    @Test
    public void lowFrequenciesAreClearlyLouderThanTheMids() {
        double mids = gainDb(9f, 1000, 0.3);
        assertEquals("mids only lose the headroom", -BassBoost.HEADROOM_PER_DB * 9, mids, 0.6);
        for (double hz : new double[] {40, 55, 70, 90}) {
            double low = gainDb(9f, hz, 0.05);
            assertTrue(hz + " Hz over mids: " + (low - mids), low - mids >= 9);
        }
        double punch = gainDb(9f, 150, 0.05);
        assertTrue("150 Hz over mids: " + (punch - mids), punch - mids >= 3);
    }

    @Test
    public void theLargestBoostAddsAtLeastTwelveDecibelsOfQuietBass() {
        double mids = gainDb(12f, 1000, 0.3);
        double bass = gainDb(12f, 60, 0.04);
        assertTrue("bass over mids at 12 dB: " + (bass - mids), bass - mids >= 12);
    }

    @Test
    public void harmonicsLandWhereSmallSpeakersPlay() {
        float[] boosted = run(12f, n -> sine(50, 0.1, n));
        float[] off = run(0f, n -> sine(50, 0.1, n));
        double second = amplitudeAt(boosted, 100), third = amplitudeAt(boosted, 150);
        assertTrue("second harmonic " + second, 20 * Math.log10(second / 0.1) > -12);
        assertTrue("third harmonic " + third, 20 * Math.log10(third / 0.1) > -16);
        assertTrue("no harmonics when off", amplitudeAt(off, 100) < 1e-4 && amplitudeAt(off, 150) < 1e-4);
    }

    @Test
    public void harmonicLevelFollowsTheBassLevel() {
        double quiet = amplitudeAt(run(9f, n -> sine(50, 0.02, n)), 150) / 0.02;
        double louder = amplitudeAt(run(9f, n -> sine(50, 0.08, n)), 150) / 0.08;
        assertEquals("relative third harmonic", 20 * Math.log10(quiet), 20 * Math.log10(louder), 2.0);
    }

    @Test
    public void loudBassStaysUnderTheCeilingAndAboveTheMids() {
        float[] out = run(12f, n -> sine(50, 0.95, n) + sine(1000, 0.04, n));
        float peak = 0;
        for (int n = RATE / 20; n < RATE; n++) peak = Math.max(peak, Math.abs(out[n]));
        // The added bass is turned down within a millisecond; the output limiter after this
        // stage takes the little that is left above the ceiling, so the output never clips.
        assertTrue("peak " + peak, peak < 1.03f);
        double mids = gainDb(12f, 1000, 0.3), loud = gainDb(12f, 55, 0.6), quiet = gainDb(12f, 55, 0.05);
        assertTrue("loud bass over mids: " + (loud - mids), loud - mids >= 5);
        assertTrue("quiet " + quiet + " loud " + loud, quiet - loud >= 3);
    }

    /**
     * A loud test mix (kick, bass line, chords and hats, peaking at 0.99 like most released
     * music) through the Bass boosted effect and the processor's output limiter. The bass has to
     * stand out clearly against the mids, both in the bass band and in the octaves above it that
     * phone speakers and earbuds play, without the limiter pressing the whole mix down.
     */
    @Test
    public void bassBoostedIsClearlyHeardOnALoudMaster() {
        float db = SoundScenes.VALUES[SoundScenes.indexOf("Bass boosted")][SoundEffect.BASS];
        float[] mix = loudMix();
        double[] off = limited(mix, 0f), on = limited(mix, db);
        double sub = (on[0] - off[0]) - (on[2] - off[2]);
        double upper = (on[1] - off[1]) - (on[2] - off[2]);
        assertTrue("bass band over mids " + sub, sub >= 10);
        assertTrue("upper bass over mids " + upper, upper >= 15);
        assertTrue("average limiter reduction " + on[3] + " dB", on[3] < 2.0);
    }

    /**
     * Listeners hear a boost that lowers the whole song as the song getting quieter, so on a loud
     * master the mids, where the voice is, lose at most about 4.5 dB with Bass boosted, counting
     * the headroom and the output limiter together.
     */
    @Test
    public void bassBoostedKeepsTheMusicNearItsLevel() {
        float db = SoundScenes.VALUES[SoundScenes.indexOf("Bass boosted")][SoundEffect.BASS];
        float[] mix = loudMix();
        double[] off = limited(mix, 0f), on = limited(mix, db);
        assertTrue("mids change " + (on[2] - off[2]) + " dB", on[2] - off[2] > -4.5);
        float[] quiet = new float[mix.length];
        for (int n = 0; n < mix.length; n++) quiet[n] = mix[n] * 0.5f;
        double[] quietOff = limited(quiet, 0f), quietOn = limited(quiet, db);
        assertTrue("mids change on a quieter master " + (quietOn[2] - quietOff[2]) + " dB", quietOn[2] - quietOff[2] > -3.5);
    }

    @Test
    public void laterGainReplacesTheHeadroom() {
        assertEquals(1, BassBoost.appliedHeadroom(0.5, 0.4), 0);
        assertEquals(1, BassBoost.appliedHeadroom(0.5, 0.5), 1e-12);
        assertEquals(0.5, BassBoost.appliedHeadroom(0.5, 1), 1e-12);
        assertEquals(0.625, BassBoost.appliedHeadroom(0.5, 0.8), 1e-12);
    }

    /**
     * The same mix through the speaker tuning and a model of a phone's built-in speaker, which
     * plays almost nothing below 180 Hz. The bass the speaker can play (150 Hz to 400 Hz) has to
     * be much louder than without the effect and than with the tuning for other outputs.
     */
    @Test
    public void bassBoostedIsHeardOnAPhoneSpeaker() {
        float db = SoundScenes.VALUES[SoundScenes.indexOf("Bass boosted")][SoundEffect.BASS];
        float[] mix = loudMix();
        double[] off = limited(mix, 0f, true), speaker = limited(mix, db, true), other = limited(mix, db, false);
        double plays = speakerBand(speaker) - speakerBand(off);
        double overMids = plays - (speaker[2] - off[2]);
        assertTrue("speaker bass louder by " + plays, plays >= 12);
        assertTrue("speaker bass over mids " + overMids, overMids >= 14);
        assertTrue("speaker tuning over the other tuning " + (speakerBand(speaker) - speakerBand(other)), speakerBand(speaker) - speakerBand(other) >= 3);
        assertTrue("average limiter reduction " + speaker[3] + " dB", speaker[3] < 1.0);
    }

    @Test
    public void eighteenDecibelsIsStrongerThanTwelveAndLargerValuesAreCapped() {
        float[] mix = loudMix();
        double[] off = limited(mix, 0f), twelve = limited(mix, 12f), eighteen = limited(mix, 18f), more = limited(mix, 30f);
        double at12 = (twelve[1] - off[1]) - (twelve[2] - off[2]), at18 = (eighteen[1] - off[1]) - (eighteen[2] - off[2]);
        assertTrue("upper bass over mids at 12 dB " + at12 + ", at 18 dB " + at18, at18 >= at12 + 2.5);
        assertEquals("30 dB is treated as the largest boost", eighteen[1], more[1], 1e-9);
        assertEquals(18f, BassBoost.MAX_DB, 0);
    }

    @Test
    public void lowerOutputGainLeavesMoreRoomForTheAddedBass() {
        float[] mix = loudMix();
        BassBoost full = new BassBoost(), lowered = new BassBoost();
        full.configure(12f, RATE);
        lowered.configure(12f, RATE);
        lowered.outputGain(0.5);
        float[] a = new float[mix.length], b = new float[mix.length], frame = new float[2];
        for (int n = 0; n < mix.length; n++) {
            frame[0] = mix[n]; frame[1] = mix[n]; full.process(frame, 2); a[n] = frame[0];
            frame[0] = mix[n]; frame[1] = mix[n]; lowered.process(frame, 2); b[n] = frame[0];
        }
        assertTrue("more bass when the level is lowered afterwards", band(b, 30, 120) > band(a, 30, 120) + 1);
    }

    /** Eight seconds of a loud mono mix at 48 kHz. */
    private static float[] loudMix() {
        int count = RATE * 8;
        double[] raw = new double[count];
        double[] notes = {440, 554, 659, 880, 1108, 1318, 1760, 2637, 3520};
        java.util.Random random = new java.util.Random(7);
        double peak = 0;
        for (int n = 0; n < count; n++) {
            double t = (double) n / RATE, beat = t % 0.5;
            double kick = 0.75 * Math.exp(-beat / 0.18) * Math.sin(2 * Math.PI * (50 * beat + 2.1 * (1 - Math.exp(-beat / 0.03))));
            double bass = 0.3 * Math.sin(2 * Math.PI * (((int) t) % 2 == 0 ? 55 : 73.4) * t);
            double chords = 0;
            for (int k = 0; k < notes.length; k++) chords += 0.06 * Math.sin(2 * Math.PI * notes[k] * t + k) * (0.6 + 0.4 * Math.sin(2 * Math.PI * 0.7 * t + k));
            double hats = (t % 0.25 < 0.02 ? 0.15 : 0.02) * (random.nextDouble() * 2 - 1);
            raw[n] = kick + bass + chords + hats;
            peak = Math.max(peak, Math.abs(raw[n]));
        }
        float[] out = new float[count];
        for (int n = 0; n < count; n++) out[n] = (float) (raw[n] / peak * 0.99);
        return out;
    }

    /**
     * Band levels in dB (30-120 Hz, 100-300 Hz, 500-4000 Hz) of [mix] through a boost of [db]
     * and the processor's output limiter, and the limiter's average reduction in dB.
     */
    private static double[] limited(float[] mix, float db) { return limited(mix, db, false); }

    /** {@link #limited(float[], float)} with the speaker tuning when [onSpeaker] is true; index 4 is {@link #speakerLevel}. */
    private static double[] limited(float[] mix, float db, boolean onSpeaker) {
        BassBoost boost = new BassBoost();
        boost.configure(db, RATE, onSpeaker);
        float[] out = new float[mix.length], frame = new float[2];
        double envelope = 0, release = Math.exp(-1.0 / (0.12 * RATE)), reduction = 0;
        for (int n = 0; n < mix.length; n++) {
            frame[0] = mix[n]; frame[1] = mix[n];
            if (boost.active()) boost.process(frame, 2);
            double peak = Math.abs(frame[0]);
            envelope = peak > envelope ? peak : envelope * release + peak * (1 - release);
            float value = frame[0];
            if (envelope > 0.944) { value *= (float) (0.944 / envelope); reduction += 20 * Math.log10(envelope / 0.944); }
            out[n] = Math.max(-1f, Math.min(1f, value));
        }
        return new double[] {band(out, 30, 120), band(out, 100, 300), band(out, 500, 4000), reduction / mix.length, speakerLevel(out)};
    }

    /** The speaker band level stored by {@link #limited}. */
    private static double speakerBand(double[] result) { return result[4]; }

    /**
     * RMS level in dB between 150 Hz and 400 Hz of [signal] played through a model of a phone
     * speaker: two second-order high passes at 180 Hz.
     */
    private static double speakerLevel(float[] signal) {
        double[] k = new double[5];
        SoundProcessor.pass(180, true, RATE, k);
        double[][] state = new double[2][2];
        float[] played = new float[signal.length];
        for (int n = 0; n < signal.length; n++) {
            double v = signal[n];
            for (int i = 0; i < 2; i++) {
                double y = k[0] * v + state[i][0];
                state[i][0] = k[1] * v - k[3] * y + state[i][1];
                state[i][1] = k[2] * v - k[4] * y;
                v = y;
            }
            played[n] = (float) v;
        }
        return band(played, 150, 400);
    }

    /** RMS level in dB of [signal] between [low] and [high] Hz, after its first second. */
    private static double band(float[] signal, double low, double high) {
        double[] hp = new double[5], lp = new double[5];
        SoundProcessor.pass(low, true, RATE, hp);
        SoundProcessor.pass(high, false, RATE, lp);
        double[][] k = {hp, lp, hp, lp};
        double[][] state = new double[4][2];
        double sum = 0;
        for (int n = 0; n < signal.length; n++) {
            double v = signal[n];
            for (int i = 0; i < 4; i++) {
                double y = k[i][0] * v + state[i][0];
                state[i][0] = k[i][1] * v - k[i][3] * y + state[i][1];
                state[i][1] = k[i][2] * v - k[i][4] * y;
                v = y;
            }
            if (n >= RATE) sum += v * v;
        }
        return 10 * Math.log10(sum / (signal.length - RATE) + 1e-20);
    }

    @Test
    public void onlyTheAddedBassIsLimited() {
        assertEquals(1, BassBoost.allowedShare(0.3, 0.4, 1.0), 0);
        assertEquals(0.5, BassBoost.allowedShare(0.6, 0.8, 1.0), 1e-9);
        assertEquals(0, BassBoost.allowedShare(1.2, 0.3, 1.0), 0);
        assertEquals("an opposite addition makes the sum smaller", 1, BassBoost.allowedShare(1.2, -0.3, 1.0), 0);
        assertEquals(0.5, BassBoost.allowedShare(-0.6, -0.8, 1.0), 1e-9);
    }

    @Test
    public void bassPresetTurnsTheSliderOnAndLeavingItTurnsItBackOff() {
        assertEquals(EqualizerPresets.PRESET_BASS_DB, EqualizerPresets.bassForPreset("Flat", "Bass boost", 0f), 0);
        assertEquals("a larger boost the listener chose stays", 15f, EqualizerPresets.bassForPreset("Flat", "Bass boost", 15f), 0);
        assertEquals(0f, EqualizerPresets.bassForPreset("Bass boost", "Rock", EqualizerPresets.PRESET_BASS_DB), 0);
        assertEquals("a changed boost stays", 7f, EqualizerPresets.bassForPreset("Bass boost", "Rock", 7f), 0);
        for (float old : EqualizerPresets.OLD_PRESET_BASS_DB) assertEquals("a value the preset used to set", 0f, EqualizerPresets.bassForPreset("Bass boost", "Rock", old), 0);
        assertEquals(3f, EqualizerPresets.bassForPreset("Rock", "Pop", 3f), 0);
    }

    @Test
    public void zeroTurnsItOff() {
        BassBoost boost = new BassBoost();
        boost.configure(0f, RATE);
        assertFalse(boost.active());
        boost.configure(6f, RATE);
        assertTrue(boost.active());
    }
}
