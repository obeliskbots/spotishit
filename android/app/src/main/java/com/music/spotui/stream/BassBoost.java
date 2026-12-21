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

/**
 * The bass boost used by the equalizer's Bass boost slider (also set by the Bass boost preset)
 * and by the Extra bass effect (and the Bass boosted effect, which sets it).
 *
 * <p>A plain low shelf raises everything under its corner frequency, so most of its gain lands
 * below 60 Hz, which phone speakers and many earbuds cannot play, while the louder low end makes
 * the output limiter turn the whole mix down on every kick. This boost works on the bass band
 * and on the octaves just above it, and adds the result to the signal:
 *
 * <ol>
 *   <li>The band from about 30 Hz to 120 Hz is taken out with two second-order filters (a low
 *       pass and a high pass whose phase shifts mostly cancel in that band, so adding it back
 *       does not hollow out the crossover) and summed to mono, so the boost stays centred.</li>
 *   <li>A gentle compressor evens the band out (quiet bass lines get the full boost, loud kicks
 *       a little less) and a soft saturator rounds its loudest peaks. The saturator's ceiling
 *       rises with the boost, so a large boost is not flattened back to the level of a small
 *       one.</li>
 *   <li>The second and third harmonics of the boosted band are made with Chebyshev polynomials
 *       of the band divided by its own envelope, so their level follows the bass line instead of
 *       its square or cube. A band pass from 90 Hz to 520 Hz keeps them in the range that small
 *       speakers play; the ear hears the missing fundamental from them, so the boost is heard
 *       on a phone as well as on headphones.</li>
 *   <li>The untouched signal gets a broad lift around 150 Hz, which gives kicks and bass notes
 *       their punch, and a small cut around 330 Hz, where a bass boost sounds muddy.</li>
 *   <li>The sum is lowered by a small fixed amount for headroom. When a peak would still pass
 *       the ceiling, only the added bass and the lift are turned down for that moment, at once,
 *       so the music itself keeps its level and the output limiter after this stage, which would
 *       lower the whole song, has nothing to do. The headroom takes into account the gain
 *       applied after this stage ({@link #outputGain}): when loudness normalization, a song's own
 *       volume or the equalizer's preamp already lowers the level afterwards, this stage does
 *       not lower it again, and more of the added bass fits.</li>
 * </ol>
 *
 * <p>Most released music is mastered close to full scale, so some of the extra bass can only be
 * made audible by lowering the rest of the mix. Listeners hear a lower mix as the song getting
 * quieter, so the headroom is kept small and the bass-only limiting takes the peaks instead: on
 * a loud master at 12 dB ({@link #FULL_DB}) the mids are about 2.5 dB quieter, and at 18 dB
 * ({@link #MAX_DB}, the Bass boosted effect) about 4 dB, while the bass band stands about 10 dB
 * and the octaves that small speakers play about 15 dB above the mids.
 *
 * <p>A phone's built-in speaker plays almost nothing below about 180 Hz, so on the speaker
 * ({@link #configure(float, int, boolean)}) the boost is made where the speaker plays: the band
 * is taken up to 150 Hz, its second, third and fourth harmonics are added between 150 Hz and
 * 700 Hz at a higher level, the lift moves from 150 Hz to 200 Hz, and only part of the added
 * fundamental is kept, since it would use headroom without being heard. Through a model of a
 * phone speaker, the bass it plays (150 Hz to 400 Hz) of a loud master is about 13 dB louder at
 * 12 dB and 14 dB louder at 18 dB, against 8 dB with the tuning for other outputs.
 *
 * <p>One instance processes one player's stream; it is not thread safe.
 */
final class BassBoost {
    static final double SPLIT_HZ = 120, FLOOR_HZ = 30, HARMONIC_LOW_HZ = 90, HARMONIC_HIGH_HZ = 520;
    static final double PUNCH_HZ = 150, MUD_HZ = 330;
    /** The band, harmonic range, lift and cut on a phone speaker. */
    static final double SPEAKER_SPLIT_HZ = 150, SPEAKER_HARMONIC_LOW_HZ = 150, SPEAKER_HARMONIC_HIGH_HZ = 700;
    static final double SPEAKER_PUNCH_HZ = 200, SPEAKER_MUD_HZ = 420;
    /** Harmonic levels at {@link #FULL_DB} and above on a phone speaker, relative to the boosted band. */
    static final double SPEAKER_SECOND_MIX = 1.0, SPEAKER_THIRD_MIX = 0.7, SPEAKER_FOURTH_MIX = 0.45;
    /** The lift around 200 Hz at {@link #FULL_DB} on a phone speaker, in dB; it grows in proportion above. */
    static final double SPEAKER_PUNCH_DB = 8.0;
    /** Share of the added fundamental kept on a phone speaker. */
    static final double SPEAKER_FUNDAMENTAL = 0.4;
    /** The largest boost, in dB, the sliders offer; larger values are treated as this. */
    static final float MAX_DB = 18f;
    /**
     * The boost, in dB, at which the harmonics and the compressor make-up reach their full level.
     * Above it the band gain, the lift, the saturator ceiling and the headroom keep growing, up to
     * {@link #MAX_DB}.
     */
    static final float FULL_DB = 12f;
    /** Level of the bass band, as a linear peak, above which the compressor reduces the boost. */
    static final double THRESHOLD = 0.4;
    static final double RATIO = 1.6;
    /** Levels of the added second and third harmonics at {@link #FULL_DB} and above, relative to the boosted band. */
    static final double SECOND_MIX = 0.7, THIRD_MIX = 0.45;
    /** The lift around 150 Hz (growing in proportion above {@link #FULL_DB}) and the cut around 330 Hz at {@link #FULL_DB}, in dB. */
    static final double PUNCH_DB = 6.0, MUD_DB = -1.0;
    /** Quality factor of the cut, narrow enough to leave the voice range above 450 Hz alone. */
    static final double MUD_Q = 1.6;
    /**
     * The fixed level change for headroom, in dB per dB of boost: {@link #HEADROOM_PER_DB} up to
     * {@link #FULL_DB} and {@link #HEADROOM_ABOVE_FULL_PER_DB} for each dB above it, where the added
     * bass needs the whole of the extra room.
     */
    static final double HEADROOM_PER_DB = 0.2, HEADROOM_ABOVE_FULL_PER_DB = 0.3;
    /** Output peak above which the added bass is turned down. */
    static final double CEILING = 0.94;
    /**
     * The saturator's ceiling for the added bass: {@link #SATURATION_BASE} plus
     * {@link #SATURATION_PER_DB} per dB of boost up to {@link #FULL_DB} and
     * {@link #SATURATION_ABOVE_FULL_PER_DB} per dB above it.
     */
    static final double SATURATION_BASE = 1.2, SATURATION_PER_DB = 0.05, SATURATION_ABOVE_FULL_PER_DB = 0.3;
    /** Share of the boost, from 0 to 1, by which the boost gain is raised to make up for the compressor. */
    static final double MAKEUP = 1.0;

    private final double[] low = new double[5], floor = new double[5], punch = new double[5], mud = new double[5];
    private final double[] harmonicLow = new double[5], harmonicHigh = new double[5];
    /** Filter state: [channel] for the band and the untouched signal; one for the harmonics. */
    private final double[] low1 = new double[2], low2 = new double[2], floor1 = new double[2], floor2 = new double[2];
    private final double[] punch1 = new double[2], punch2 = new double[2], mud1 = new double[2], mud2 = new double[2];
    private final double[] base1 = new double[2], base2 = new double[2];
    /** Per channel: the signal with the cut only, and what the lift adds to it. */
    private final double[] dry = new double[2], lift = new double[2];
    private double hl1, hl2, hh1, hh2;
    private double boost, saturation, second, third, fourth, fundamental = 1, headroom, applied = 1, limit, after = 1;
    private boolean speaker;
    private double envelope, attack, release, follow, followAttack, followRelease, duck = 1, duckRelease;
    private boolean active;
    private float amount = Float.NaN;
    private int rate;

    /** Whether a boost is set, so the caller can skip this stage. */
    boolean active() { return active; }

    /** Sets the boost to [db] (0 turns it off) for audio at [sampleRate], keeping the output kind. */
    void configure(float db, int sampleRate) { configure(db, sampleRate, speaker); }

    /**
     * Sets the boost to [db] (0 turns it off) for audio at [sampleRate]; [onSpeaker] selects the
     * tuning for a phone's built-in speaker.
     */
    void configure(float db, int sampleRate, boolean onSpeaker) {
        db = Math.max(0f, Math.min(MAX_DB, db));
        if (db == amount && sampleRate == rate && onSpeaker == speaker) return;
        amount = db; rate = sampleRate; speaker = onSpeaker;
        active = db >= 0.05f && sampleRate > 0;
        if (!active) { reset(); return; }
        double t = share(db);
        boost = boostFor(db);
        saturation = saturationFor(db);
        second = (speaker ? SPEAKER_SECOND_MIX : SECOND_MIX) * t;
        third = (speaker ? SPEAKER_THIRD_MIX : THIRD_MIX) * t;
        fourth = speaker ? SPEAKER_FOURTH_MIX * t : 0;
        fundamental = speaker ? SPEAKER_FUNDAMENTAL : 1;
        headroom = headroomFor(db);
        room();
        attack = coefficient(0.005, sampleRate);
        release = coefficient(0.14, sampleRate);
        followAttack = coefficient(0.001, sampleRate);
        followRelease = coefficient(0.06, sampleRate);
        duckRelease = coefficient(0.08, sampleRate);
        SoundProcessor.pass(speaker ? SPEAKER_SPLIT_HZ : SPLIT_HZ, false, sampleRate, low);
        SoundProcessor.pass(FLOOR_HZ, true, sampleRate, floor);
        SoundProcessor.pass(speaker ? SPEAKER_HARMONIC_LOW_HZ : HARMONIC_LOW_HZ, true, sampleRate, harmonicLow);
        SoundProcessor.pass(speaker ? SPEAKER_HARMONIC_HIGH_HZ : HARMONIC_HIGH_HZ, false, sampleRate, harmonicHigh);
        SoundProcessor.peaking(speaker ? SPEAKER_PUNCH_HZ : PUNCH_HZ, punchFor(db, speaker), 0.8, sampleRate, punch);
        SoundProcessor.peaking(speaker ? SPEAKER_MUD_HZ : MUD_HZ, mudFor(db), MUD_Q, sampleRate, mud);
        reset();
    }

    /** Switches between the speaker tuning and the tuning for every other output. */
    void speaker(boolean onSpeaker) {
        if (onSpeaker == speaker) return;
        if (Float.isNaN(amount)) { speaker = onSpeaker; return; }
        float db = amount;
        amount = Float.NaN;
        configure(db, rate, onSpeaker);
    }

    /**
     * Sets the gain that the processor applies after this stage (loudness normalization, the
     * song's own volume and the equalizer's preamp), so that the ceiling of the added bass refers
     * to the level that reaches the output. Gains above 1 count as 1.
     */
    void outputGain(double gain) {
        double next = Math.max(0.05, Math.min(1, gain));
        if (Math.abs(next - after) < 1e-4) return;
        after = next;
        if (active) room();
    }

    /**
     * Sets the level change this stage applies and the ceiling of the added bass from the
     * headroom for the boost and the gain applied afterwards. The headroom is meant for a signal
     * that reaches the output at full scale; when a later gain already lowers the level by as
     * much, this stage keeps the music at its own level instead of lowering it a second time.
     */
    private void room() {
        applied = appliedHeadroom(headroom, after);
        limit = CEILING / (applied * after);
    }

    /**
     * The level change applied for [headroom] when the gain after this stage is [after]: the
     * headroom less what that gain already provides, never a raise.
     */
    static double appliedHeadroom(double headroom, double after) { return Math.min(1, headroom / Math.max(1e-3, after)); }

    /** Clears the filter, compressor and limiter state, for a seek or a new stream. */
    void reset() {
        java.util.Arrays.fill(low1, 0); java.util.Arrays.fill(low2, 0);
        java.util.Arrays.fill(floor1, 0); java.util.Arrays.fill(floor2, 0);
        java.util.Arrays.fill(punch1, 0); java.util.Arrays.fill(punch2, 0);
        java.util.Arrays.fill(mud1, 0); java.util.Arrays.fill(mud2, 0);
        java.util.Arrays.fill(base1, 0); java.util.Arrays.fill(base2, 0);
        hl1 = 0; hl2 = 0; hh1 = 0; hh2 = 0; envelope = 0; follow = 0; duck = 1;
    }

    /** Boosts the first [count] (1 or 2) channels of [frame] in place. */
    void process(float[] frame, int count) {
        double band = 0;
        for (int c = 0; c < count; c++) {
            double x = frame[c];
            double y = low[0] * x + low1[c];
            low1[c] = low[1] * x - low[3] * y + low2[c];
            low2[c] = low[2] * x - low[4] * y;
            double z = floor[0] * y + floor1[c];
            floor1[c] = floor[1] * y - floor[3] * z + floor2[c];
            floor2[c] = floor[2] * y - floor[4] * z;
            band += z;
            double p = punch[0] * x + punch1[c];
            punch1[c] = punch[1] * x - punch[3] * p + punch2[c];
            punch2[c] = punch[2] * x - punch[4] * p;
            double d = mud[0] * p + mud1[c];
            mud1[c] = mud[1] * p - mud[3] * d + mud2[c];
            mud2[c] = mud[2] * p - mud[4] * d;
            // The same cut without the lift. The difference is the lift alone, which is limited
            // together with the added bass, so a lifted kick turns down only the lift and the
            // output limiter does not lower the whole song on every beat.
            double b = mud[0] * x + base1[c];
            base1[c] = mud[1] * x - mud[3] * b + base2[c];
            base2[c] = mud[2] * x - mud[4] * b;
            dry[c] = b;
            lift[c] = d - b;
        }
        band /= count;
        double level = Math.abs(band);
        envelope += (level - envelope) * (level > envelope ? attack : release);
        double squeeze = envelope > THRESHOLD ? Math.pow(THRESHOLD / envelope, 1 - 1 / RATIO) : 1;
        double added = saturation * Math.tanh(band * boost * squeeze / saturation);

        // Harmonics: with n = added / envelope, a sine sin(w) gives n^2 = (1 - cos 2w) / 2 and
        // 3n - 4n^3 = sin 3w, so both terms have the band's own level at two and three times its
        // frequency. The constant part of the second term is removed by the band pass.
        double magnitude = Math.abs(added);
        follow += (magnitude - follow) * (magnitude > follow ? followAttack : followRelease);
        double n = follow > 1e-7 ? Math.max(-1, Math.min(1, added / follow)) : 0;
        // The fourth harmonic uses 8n^4 - 8n^2 (cos 4w less its constant), on the speaker only.
        double n2 = n * n;
        double harmonics = (second * -2 * n2 + third * (3 * n - 4 * n2 * n) + fourth * (8 * n2 * n2 - 8 * n2)) * follow;
        double h = harmonicLow[0] * harmonics + hl1;
        hl1 = harmonicLow[1] * harmonics - harmonicLow[3] * h + hl2;
        hl2 = harmonicLow[2] * harmonics - harmonicLow[4] * h;
        double shaped = harmonicHigh[0] * h + hh1;
        hh1 = harmonicHigh[1] * h - harmonicHigh[3] * shaped + hh2;
        hh2 = harmonicHigh[2] * h - harmonicHigh[4] * shaped;
        double extra = fundamental * added + shaped;

        // Bass-only limiting: the share of the added bass that keeps every channel under the ceiling.
        double allowed = 1;
        for (int c = 0; c < count; c++) allowed = Math.min(allowed, allowedShare(dry[c], lift[c] + extra, limit));
        // The share drops at once, so no peak passes the ceiling and the output limiter, which
        // would lower the whole song, has nothing to do; it then recovers over about 80 ms.
        duck = allowed < duck ? allowed : duck + (allowed - duck) * duckRelease;
        for (int c = 0; c < count; c++) frame[c] = (float) ((dry[c] + duck * (lift[c] + extra)) * applied);
    }

    /**
     * The share, from 0 to 1, of [extra] that can be added to [dry] without the sum passing
     * [limit] in size. An addition that makes the sum smaller is always allowed in full.
     */
    static double allowedShare(double dry, double extra, double limit) {
        double sum = dry + extra;
        if (Math.abs(sum) <= limit || extra == 0) return 1;
        if (Math.abs(dry) >= limit) return Math.signum(extra) == Math.signum(dry) ? 0 : 1;
        double share = (Math.copySign(limit, sum) - dry) / extra;
        return Math.max(0, Math.min(1, share));
    }

    private static double coefficient(double seconds, int sampleRate) { return 1 - Math.exp(-1.0 / (seconds * sampleRate)); }

    /** How far [db] is towards {@link #FULL_DB}, from 0 to 1. */
    private static double share(float db) { return Math.max(0, Math.min(1, db / FULL_DB)); }

    /** [db] relative to {@link #FULL_DB}, from 0 up to {@link #MAX_DB} / {@link #FULL_DB}. */
    private static double reach(float db) { return Math.max(0, Math.min(MAX_DB, db)) / FULL_DB; }

    /** Gain of the added bass band before compression: the boost plus some make-up. */
    static double boostFor(float db) {
        return (Math.pow(10, db / 20.0) - 1) * (1 + MAKEUP * share(db));
    }

    /** Overall level change for headroom, as a linear gain (see {@link #HEADROOM_PER_DB}). */
    static double headroomFor(float db) {
        double up = Math.max(0, Math.min(db, FULL_DB)), above = Math.max(0, Math.min(db, MAX_DB) - FULL_DB);
        return Math.pow(10, -(HEADROOM_PER_DB * up + HEADROOM_ABOVE_FULL_PER_DB * above) / 20.0);
    }

    /** The saturator's ceiling for the added bass (see {@link #SATURATION_BASE}). */
    static double saturationFor(float db) {
        double up = Math.max(0, Math.min(db, FULL_DB)), above = Math.max(0, Math.min(db, MAX_DB) - FULL_DB);
        return SATURATION_BASE + SATURATION_PER_DB * up + SATURATION_ABOVE_FULL_PER_DB * above;
    }

    /** The lift around 150 Hz: {@link #PUNCH_DB} at {@link #FULL_DB}, in proportion to the boost. */
    static double punchFor(float db) { return punchFor(db, false); }

    /** The lift; around 200 Hz and {@link #SPEAKER_PUNCH_DB} at {@link #FULL_DB} on a phone speaker. */
    static double punchFor(float db, boolean onSpeaker) { return (onSpeaker ? SPEAKER_PUNCH_DB : PUNCH_DB) * reach(db); }

    /** The cut around 330 Hz, up to {@link #MUD_DB} at {@link #FULL_DB}. */
    static double mudFor(float db) { return MUD_DB * share(db); }

    /**
     * The boost's response in dB at [frequency] for quiet signals (no compression, saturation or
     * harmonics), for the equalizer graph.
     */
    static double responseDb(float db, double frequency, double fs) { return responseDb(db, frequency, fs, false); }

    /** {@link #responseDb(float, double, double)} for the speaker tuning when [onSpeaker] is true. */
    static double responseDb(float db, double frequency, double fs, boolean onSpeaker) {
        if (db < 0.05f) return 0;
        double[] lowK = new double[5], floorK = new double[5], punchK = new double[5], mudK = new double[5];
        SoundProcessor.pass(onSpeaker ? SPEAKER_SPLIT_HZ : SPLIT_HZ, false, fs, lowK);
        SoundProcessor.pass(FLOOR_HZ, true, fs, floorK);
        SoundProcessor.peaking(onSpeaker ? SPEAKER_PUNCH_HZ : PUNCH_HZ, punchFor(db, onSpeaker), 0.8, fs, punchK);
        SoundProcessor.peaking(onSpeaker ? SPEAKER_MUD_HZ : MUD_HZ, mudFor(db), MUD_Q, fs, mudK);
        double[] band = multiply(complex(lowK, frequency, fs), complex(floorK, frequency, fs));
        double[] direct = multiply(complex(punchK, frequency, fs), complex(mudK, frequency, fs));
        double b = boostFor(db) * (onSpeaker ? SPEAKER_FUNDAMENTAL : 1), re = direct[0] + band[0] * b, im = direct[1] + band[1] * b;
        return 10 * Math.log10(re * re + im * im) + 20 * Math.log10(headroomFor(db));
    }

    private static double[] complex(double[] k, double frequency, double fs) {
        double w = 2 * Math.PI * frequency / fs;
        double c1 = Math.cos(w), s1 = Math.sin(w), c2 = Math.cos(2 * w), s2 = Math.sin(2 * w);
        double nr = k[0] + k[1] * c1 + k[2] * c2, ni = -(k[1] * s1 + k[2] * s2);
        double dr = 1 + k[3] * c1 + k[4] * c2, di = -(k[3] * s1 + k[4] * s2);
        double den = dr * dr + di * di;
        return new double[] {(nr * dr + ni * di) / den, (ni * dr - nr * di) / den};
    }

    private static double[] multiply(double[] a, double[] b) {
        return new double[] {a[0] * b[0] - a[1] * b[1], a[0] * b[1] + a[1] * b[0]};
    }
}
