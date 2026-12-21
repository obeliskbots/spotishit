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

import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class SoundProcessor extends BaseAudioProcessor {
    static final int MAX_FILTERS = 11;
    static final int HISTOGRAM = 160;
    static final float GATE_FLOOR = -70f;
    static final float BIN = 0.5f;
    private SoundFx.Config applied;
    private int rate, channels, encoding;
    private final double[][] coefficients = new double[MAX_FILTERS][5];
    private int filters;
    private double[][] state1 = new double[MAX_FILTERS][2], state2 = new double[MAX_FILTERS][2];
    private final double[][] weighting = new double[2][5];
    private double[][] weight1 = new double[2][2], weight2 = new double[2][2];
    private boolean mono, neutral = true;
    private float left = 1f, right = 1f, preamp = 1f;
    private double gain = 1, goal = 1, slew = 1;
    private double envelope, release;
    private double blockEnergy;
    private int blockFrames, blockSize;
    private final double[] binEnergy = new double[HISTOGRAM];
    private final int[] binCount = new int[HISTOGRAM];
    private long measuredFrames;
    private volatile SoundFx.Tag wanted;
    private SoundFx.Tag current;
    private volatile long confirmed;
    private long flushedAt;
    private boolean awaiting = true;
    private float known = Float.NaN, album = Float.NaN;
    private SoundFx.Fx fx = SoundFx.Fx.OFF;
    private boolean fxOn;
    private int revision = -1;
    private double trackGain = 1, master = 1, masterStep = 1;
    private float[] frameBuf = new float[2];
    private int measuredBlocksCached = -1;
    private float integratedCached = Float.NaN;
    private final double[][] fxCoefficients = new double[3][5];
    private final double[][] fx1 = new double[3][2], fx2 = new double[3][2];
    private int fxFilters;
    /** The Sound effects reverb (mix, decay, pre-delay, damping, width). */
    private final Reverb reverb = new Reverb();
    private float widen, feed, vocal, drive, driveNorm, feedLow, vocalLow, lowCoefficient;
    private double panPhase, panStep, compEnv, compGain = 1, compAttack, compRelease, compThreshold, compSlope, compMakeup;
    private int compCount;
    private boolean compress;
    /** The equalizer's Bass boost slider and the Extra bass effect (see {@link BassBoost}). */
    private final BassBoost eqBass = new BassBoost(), fxBass = new BassBoost();
    /** Measures each song for Automix while it is on (see {@link com.music.spotui.automix.Automix}). */
    final com.music.spotui.automix.AutomixMeter meter = new com.music.spotui.automix.AutomixMeter();

    void tag(SoundFx.Tag tag) {
        SoundFx.Tag old = wanted;
        if (old == null || !old.same(tag)) wanted = tag;
        confirmed = System.nanoTime();
    }

    /**
     * The effect for the song on this processor's player. During a crossfade the two players
     * play different songs, so each processor keeps its own; null uses the shared value.
     */
    private volatile SoundFx.Fx own;

    void fx(SoundFx.Fx value) { own = value; }

    /**
     * The processing settings for the song on this processor's player when that song has an
     * equalizer of its own, or null to follow the shared settings. Each crossfade side keeps its own.
     */
    private volatile SoundFx.Config ownConfig;

    void config(SoundFx.Config value) { ownConfig = value; }

    SoundFx.Tag currentTag() { return current; }

    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat input) {
        if (input.encoding != 2 && input.encoding != 4 || input.channelCount < 1 || input.channelCount > 8) return AudioProcessor.AudioFormat.NOT_SET;
        return input;
    }

    @Override
    protected void onFlush() {
        AudioProcessor.AudioFormat format = inputAudioFormat;
        if (format != null && format != AudioProcessor.AudioFormat.NOT_SET && (format.sampleRate != rate || format.channelCount != channels || format.encoding != encoding)) {
            rate = format.sampleRate; channels = format.channelCount; encoding = format.encoding;
            state1 = new double[MAX_FILTERS][channels]; state2 = new double[MAX_FILTERS][channels];
            weight1 = new double[2][channels]; weight2 = new double[2][channels];
            if (frameBuf.length != channels) frameBuf = new float[channels];
            applied = null;
            kWeighting(rate, weighting);
            blockSize = Math.max(1, rate * 2 / 5);
            release = Math.exp(-1.0 / (0.12 * rate));
            slew = Math.pow(10, 6.0 / 20 / rate);
            masterStep = 1.0 / (0.7 * rate);
            fx = null;
        } else {
            clearStates();
        }
        flushedAt = System.nanoTime();
        awaiting = true;
        meter.flush(rate);
        com.music.spotui.karaoke.Karaoke.flushed(this);
        SoundFx.poke();
    }

    @Override
    protected void onQueueEndOfStream() {
        meter.end();
    }

    @Override
    protected void onReset() {
        save();
        meter.reset();
        rate = 0; channels = 0; encoding = 0; applied = null; current = null; awaiting = true;
        clearMeasure();
    }

    private void clearStates() {
        for (double[] row : state1) java.util.Arrays.fill(row, 0);
        for (double[] row : state2) java.util.Arrays.fill(row, 0);
        for (double[] row : weight1) java.util.Arrays.fill(row, 0);
        for (double[] row : weight2) java.util.Arrays.fill(row, 0);
        envelope = 0;
        clearFx();
    }

    private void clearFx() {
        for (double[] row : fx1) java.util.Arrays.fill(row, 0);
        for (double[] row : fx2) java.util.Arrays.fill(row, 0);
        reverb.clear();
        feedLow = 0; vocalLow = 0; compEnv = 0; compGain = 1; compCount = 0;
        eqBass.reset(); fxBass.reset();
    }

    private void clearMeasure() {
        java.util.Arrays.fill(binEnergy, 0); java.util.Arrays.fill(binCount, 0);
        blockEnergy = 0; blockFrames = 0; measuredFrames = 0;
        measuredBlocksCached = -1; integratedCached = Float.NaN;
    }

    @Override
    public void queueInput(ByteBuffer input) {
        int bytes = input.remaining();
        if (bytes == 0) return;
        ByteBuffer output = replaceOutputBuffer(bytes);
        input.order(ByteOrder.nativeOrder());
        if (channels == 0) { output.put(input); output.flip(); return; }
        SoundFx.Config songConfig = ownConfig;
        SoundFx.Config config = songConfig != null ? songConfig : SoundFx.config;
        if (config != applied) configure(config);
        SoundFx.Fx assigned = own;
        SoundFx.Fx effects = assigned != null ? assigned : SoundFx.fx;
        if (effects != fx) effects(effects);
        // The bass stages use their phone speaker tuning while the built-in speaker plays.
        boolean onSpeaker = SoundFx.route().kind == SoundFx.SPEAKER;
        eqBass.speaker(onSpeaker);
        fxBass.speaker(onSpeaker);
        follow(config);
        if (revision != SoundFx.revision) { revision = SoundFx.revision; trackGain = current == null ? 1 : Math.pow(10, SoundFx.trackGainDb(current.track) / 20); }
        double fade = SoundFx.master;
        int width = encoding == 4 ? 4 : 2;
        int frames = bytes / (width * channels);
        if (frameBuf.length < channels) frameBuf = new float[channels];
        float[] frame = frameBuf;
        boolean measure = config.level != 0 && !awaiting;
        boolean metering = com.music.spotui.automix.Automix.metering;
        if (metering) {
            SoundFx.Tag want = wanted;
            meter.wanted(want == null ? null : want.track);
        }
        com.music.spotui.karaoke.KaraokeStage karaoke = com.music.spotui.karaoke.Karaoke.stageFor(this);
        if (karaoke != null) karaoke.begin(rate);
        boolean quiet = neutral && !fxOn && trackGain == 1 && fade == 1 && master == 1 && Math.abs(goal - 1) < 1e-4 && Math.abs(gain - 1) < 1e-4;
        if (quiet && !measure && karaoke == null) {
            // Nothing changes the samples: copy whole frames instead of converting each sample to
            // float and back, which gives the same bytes at a fraction of the CPU time.
            if (metering) meter.feed(input, input.position(), frames, channels, width == 4);
            int whole = frames * width * channels;
            int limit = input.limit();
            input.limit(input.position() + whole);
            output.put(input);
            input.limit(limit);
            input.position(input.position() + (bytes - whole));
            output.flip();
            return;
        }
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < channels; c++) frame[c] = width == 4 ? input.getFloat() : input.getShort() / 32768f;
            if (metering) meter.add(frame, channels);
            if (measure) measure(frame);
            if (karaoke != null) karaoke.process(frame, channels);
            process(frame);
            if (master != fade) master = master < fade ? Math.min(fade, master + masterStep) : Math.max(fade, master - masterStep);
            if (master != 1) for (int c = 0; c < channels; c++) frame[c] *= (float) master;
            for (int c = 0; c < channels; c++) {
                float v = frame[c];
                if (width == 4) output.putFloat(v);
                else output.putShort((short) Math.max(-32768, Math.min(32767, Math.round(v * 32768f))));
            }
        }
        input.position(input.position() + (bytes - frames * width * channels));
        output.flip();
    }

    private void process(float[] frame) {
        if (channels >= 2) {
            float l = frame[0], r = frame[1];
            if (mono) { float m = (l + r) * 0.5f; l = m; r = m; }
            frame[0] = l * left; frame[1] = r * right;
        }
        for (int c = 0; c < channels; c++) {
            double x = frame[c];
            for (int i = 0; i < filters; i++) {
                double[] k = coefficients[i];
                double y = k[0] * x + state1[i][c];
                state1[i][c] = k[1] * x - k[3] * y + state2[i][c];
                state2[i][c] = k[2] * x - k[4] * y;
                x = y;
            }
            frame[c] = (float) x;
        }
        if (eqBass.active() || fxBass.active()) {
            // The bass stages leave room for their added bass according to the level that
            // reaches the output after the gains below.
            double after = gain * preamp * trackGain;
            eqBass.outputGain(after);
            fxBass.outputGain(after);
        }
        if (eqBass.active()) eqBass.process(frame, Math.min(channels, 2));
        if (fxOn) effect(frame);
        if (gain < goal) gain = Math.min(goal, gain * slew);
        else if (gain > goal) gain = Math.max(goal, gain / slew);
        double total = gain * preamp * trackGain, peak = 0;
        for (int c = 0; c < channels; c++) { frame[c] *= total; peak = Math.max(peak, Math.abs(frame[c])); }
        if (compress) {
            compEnv = peak > compEnv ? compEnv + (peak - compEnv) * compAttack : compEnv + (peak - compEnv) * compRelease;
            if (++compCount >= 16) {
                compCount = 0;
                double over = 20 * Math.log10(compEnv + 1e-9) - compThreshold;
                compGain = Math.pow(10, ((over > 0 ? -over * compSlope : 0) + compMakeup) / 20);
            }
            peak *= compGain;
            for (int c = 0; c < channels; c++) frame[c] *= (float) compGain;
        }
        envelope = peak > envelope ? peak : envelope * release + peak * (1 - release);
        if (envelope > 0.944) {
            float reduce = (float) (0.944 / envelope);
            for (int c = 0; c < channels; c++) frame[c] *= reduce;
        }
        for (int c = 0; c < channels; c++) frame[c] = Math.max(-1f, Math.min(1f, frame[c]));
    }

    private void effects(SoundFx.Fx next) {
        fx = next;
        float[] v = next.v;
        fxFilters = 0;
        if (rate > 0) {
            if (v[SoundFx.HIGHPASS] >= 20 && v[SoundFx.HIGHPASS] < rate * 0.45f) pass(v[SoundFx.HIGHPASS], true, rate, fxCoefficients[fxFilters++]);
            if (v[SoundFx.LOWPASS] >= 200 && v[SoundFx.LOWPASS] < rate * 0.45f) pass(v[SoundFx.LOWPASS], false, rate, fxCoefficients[fxFilters++]);
            // A cut stays a plain shelf; a boost uses the bass band processing in BassBoost.
            if (v[SoundFx.BASS] <= -0.05f) shelf(90, v[SoundFx.BASS], rate, fxCoefficients[fxFilters++]);
        }
        fxBass.configure(Math.max(0f, v[SoundFx.BASS]), rate);
        float amount = Math.max(0f, Math.min(1f, v[SoundFx.REVERB]));
        reverb.configure(rate, amount, v[SoundFx.ROOM], v[SoundFx.PREDELAY], v[SoundFx.DAMPING], v[SoundFx.REVERB_WIDTH]);
        widen = Math.max(-1f, Math.min(1f, v[SoundFx.WIDTH]));
        feed = Math.max(0f, Math.min(1f, v[SoundFx.CROSSFEED])) * 0.45f;
        vocal = Math.max(0f, Math.min(1f, v[SoundFx.VOCAL]));
        drive = Math.max(0f, Math.min(1f, v[SoundFx.DRIVE]));
        driveNorm = drive > 0 ? (float) (1 / Math.tanh(1 + 4 * drive)) : 1f;
        lowCoefficient = rate > 0 ? (float) (1 - Math.exp(-2 * Math.PI * 180.0 / rate)) : 0f;
        panStep = rate > 0 ? 2 * Math.PI * Math.max(0f, Math.min(2f, v[SoundFx.PAN])) / rate : 0;
        float squeeze = Math.max(0f, Math.min(1f, v[SoundFx.COMPRESS]));
        compress = squeeze > 0 && rate > 0;
        if (compress) {
            compThreshold = -12 - 16 * squeeze; compSlope = 1 - 1 / (1.5 + 3.5 * squeeze); compMakeup = -compThreshold * compSlope * 0.55;
            compAttack = 1 - Math.exp(-1.0 / (0.008 * rate)); compRelease = 1 - Math.exp(-1.0 / (0.3 * rate));
        } else { compGain = 1; compEnv = 0; }
        fxOn = fxFilters > 0 || fxBass.active() || amount > 0 || widen != 0 || feed > 0 || vocal > 0 || drive > 0 || panStep > 0 || compress;
        for (double[] row : fx1) java.util.Arrays.fill(row, 0);
        for (double[] row : fx2) java.util.Arrays.fill(row, 0);
    }

    private void effect(float[] frame) {
        int count = Math.min(channels, 2);
        if (fxBass.active()) fxBass.process(frame, count);
        for (int c = 0; c < count; c++) {
            double x = frame[c];
            for (int i = 0; i < fxFilters; i++) {
                double[] k = fxCoefficients[i];
                double y = k[0] * x + fx1[i][c];
                fx1[i][c] = k[1] * x - k[3] * y + fx2[i][c];
                fx2[i][c] = k[2] * x - k[4] * y;
                x = y;
            }
            if (drive > 0) x = Math.tanh(x * (1 + 4 * drive)) * driveNorm;
            frame[c] = (float) x;
        }
        float l = frame[0], r = count > 1 ? frame[1] : frame[0];
        if (count > 1) {
            if (vocal > 0) {
                float mid = (l + r) * 0.5f, side = (l - r) * 0.5f;
                vocalLow += (mid - vocalLow) * lowCoefficient;
                l = l * (1 - vocal) + (side + vocalLow) * vocal; r = r * (1 - vocal) + (vocalLow - side) * vocal;
            }
            if (widen != 0) {
                float mid = (l + r) * 0.5f, side = (l - r) * 0.5f * (widen > 0 ? 1 + widen * 1.6f : 1 + widen);
                if (widen > 0) mid *= 1 - widen * 0.12f;
                l = mid + side; r = mid - side;
            }
            if (feed > 0) {
                float cross = (l + r) * 0.5f;
                feedLow += (cross - feedLow) * lowCoefficient * 4f;
                float a = l * (1 - feed * 0.5f) + (r - l) * feed * 0.5f + feedLow * feed * 0.3f, b = r * (1 - feed * 0.5f) + (l - r) * feed * 0.5f + feedLow * feed * 0.3f;
                l = a; r = b;
            }
        }
        if (reverb.on()) {
            reverb.run(l, r);
            float keep = reverb.dry();
            l = l * keep + reverb.outL; r = r * keep + reverb.outR;
        }
        if (panStep > 0 && count > 1) {
            panPhase += panStep; if (panPhase > 2 * Math.PI) panPhase -= 2 * Math.PI;
            double position = (0.5 + 0.46 * Math.sin(panPhase)) * Math.PI / 2;
            float mix = (l + r) * 0.5f, a = l * 0.45f + mix * 0.55f, b = r * 0.45f + mix * 0.55f;
            l = a * (float) (Math.cos(position) * 1.3); r = b * (float) (Math.sin(position) * 1.3);
        }
        frame[0] = l; if (count > 1) frame[1] = r;
    }

    static void pass(double frequency, boolean high, double fs, double[] out) {
        double w = 2 * Math.PI * frequency / fs, cos = Math.cos(w), alpha = Math.sin(w) / (2 * 0.7071);
        double a0 = 1 + alpha;
        if (high) { out[0] = (1 + cos) / 2 / a0; out[1] = -(1 + cos) / a0; out[2] = (1 + cos) / 2 / a0; }
        else { out[0] = (1 - cos) / 2 / a0; out[1] = (1 - cos) / a0; out[2] = (1 - cos) / 2 / a0; }
        out[3] = -2 * cos / a0; out[4] = (1 - alpha) / a0;
    }

    private void measure(float[] frame) {
        double sum = 0;
        int count = Math.min(channels, 2);
        for (int c = 0; c < count; c++) {
            double x = frame[c];
            for (int s = 0; s < 2; s++) {
                double[] k = weighting[s];
                double y = k[0] * x + weight1[s][c];
                weight1[s][c] = k[1] * x - k[3] * y + weight2[s][c];
                weight2[s][c] = k[2] * x - k[4] * y;
                x = y;
            }
            sum += x * x;
        }
        if (channels == 1) sum *= 2;
        blockEnergy += sum;
        if (++blockFrames >= blockSize) {
            add(blockEnergy / blockFrames);
            blockEnergy = 0; blockFrames = 0;
        }
        measuredFrames++;
    }

    private void add(double energy) {
        if (energy <= 0) return;
        double loudness = -0.691 + 10 * Math.log10(energy);
        if (loudness < GATE_FLOOR) return;
        int bin = (int) Math.min(HISTOGRAM - 1, Math.max(0, (loudness - GATE_FLOOR) / BIN));
        binEnergy[bin] += energy; binCount[bin]++;
    }

    static float integrated(double[] energy, int[] count) {
        double total = 0; int blocks = 0;
        for (int i = 0; i < energy.length; i++) { total += energy[i]; blocks += count[i]; }
        if (blocks == 0) return Float.NaN;
        double relative = -0.691 + 10 * Math.log10(total / blocks) - 10;
        double gated = 0; int kept = 0;
        for (int i = 0; i < energy.length; i++) {
            if (count[i] == 0) continue;
            double level = -0.691 + 10 * Math.log10(energy[i] / count[i]);
            if (level >= relative) { gated += energy[i]; kept += count[i]; }
        }
        return kept == 0 ? Float.NaN : (float) (-0.691 + 10 * Math.log10(gated / kept));
    }

    int blocks() { int n = 0; for (int c : binCount) n += c; return n; }

    private void follow(SoundFx.Config config) {
        SoundFx.Tag tag = wanted;
        if (awaiting && tag != null && confirmed > flushedAt) {
            awaiting = false;
            meter.track(tag.track);
            if (current == null || !current.same(tag)) {
                save();
                clearMeasure();
                current = tag;
                known = SoundFx.loudness(tag.track);
                album = SoundFx.albumLoudness(tag.album);
                double target = goalFor(config, Float.NaN);
                gain = target; goal = target;
                trackGain = Math.pow(10, SoundFx.trackGainDb(tag.track) / 20);
            }
        }
        if (config.level == 0) {
            goal = 1;
            return;
        }
        int blockCount = blocks();
        if (blockCount != measuredBlocksCached) {
            measuredBlocksCached = blockCount;
            integratedCached = blockCount >= 3 ? integrated(binEnergy, binCount) : Float.NaN;
        }
        goal = goalFor(config, integratedCached);
    }

    private double goalFor(SoundFx.Config config, float live) {
        if (config.level == 0) return 1;
        float source = config.level == 2 && !Float.isNaN(album) ? album : !Float.isNaN(known) ? known : live;
        if (Float.isNaN(source)) return current == null ? 1 : gain;
        return Math.pow(10, SoundFx.levelGain(config.target, source) / 20);
    }

    private void save() {
        SoundFx.Tag tag = current;
        if (tag == null || rate <= 0 || measuredFrames < (long) rate * 15) return;
        float value = integrated(binEnergy, binCount);
        if (!Float.isNaN(value)) SoundFx.remember(tag, value, (int) (measuredFrames / rate));
    }

    private void configure(SoundFx.Config config) {
        applied = config;
        mono = config.mono;
        left = config.balance > 0 ? 1f - config.balance : 1f;
        right = config.balance < 0 ? 1f + config.balance : 1f;
        filters = 0;
        if (config.eq && rate > 0) {
            for (int i = 0; i < SoundFx.BANDS.length && filters < MAX_FILTERS; i++) {
                float g = config.bands[i];
                if (Math.abs(g) < 0.05f || SoundFx.BANDS[i] >= rate * 0.45f) continue;
                peaking(SoundFx.BANDS[i], g, 1.41, rate, coefficients[filters++]);
            }
            if (config.bass <= -0.05f && filters < MAX_FILTERS) shelf(105, config.bass, rate, coefficients[filters++]);
        }
        eqBass.configure(config.eq ? Math.max(0f, config.bass) : 0f, rate);
        preamp = config.eq ? (float) Math.pow(10, config.preamp / 20) : 1f;
        neutral = filters == 0 && !eqBass.active() && !mono && left == 1f && right == 1f && preamp == 1f;
        for (double[] row : state1) java.util.Arrays.fill(row, 0);
        for (double[] row : state2) java.util.Arrays.fill(row, 0);
    }

    static void peaking(double frequency, double db, double q, double fs, double[] out) {
        double a = Math.pow(10, db / 40), w = 2 * Math.PI * frequency / fs, cos = Math.cos(w), alpha = Math.sin(w) / (2 * q);
        double a0 = 1 + alpha / a;
        out[0] = (1 + alpha * a) / a0; out[1] = -2 * cos / a0; out[2] = (1 - alpha * a) / a0;
        out[3] = -2 * cos / a0; out[4] = (1 - alpha / a) / a0;
    }

    static void shelf(double frequency, double db, double fs, double[] out) {
        double a = Math.pow(10, db / 40), w = 2 * Math.PI * frequency / fs, cos = Math.cos(w), sin = Math.sin(w);
        double alpha = sin / 2 * Math.sqrt(2), root = 2 * Math.sqrt(a) * alpha;
        double a0 = (a + 1) + (a - 1) * cos + root;
        out[0] = a * ((a + 1) - (a - 1) * cos + root) / a0;
        out[1] = 2 * a * ((a - 1) - (a + 1) * cos) / a0;
        out[2] = a * ((a + 1) - (a - 1) * cos - root) / a0;
        out[3] = -2 * ((a - 1) + (a + 1) * cos) / a0;
        out[4] = ((a + 1) + (a - 1) * cos - root) / a0;
    }

    static void kWeighting(double fs, double[][] out) {
        double k = Math.tan(Math.PI * 1681.974450955533 / fs), q = 0.7071752369554196;
        double vh = Math.pow(10, 3.999843853973347 / 20), vb = Math.pow(vh, 0.4996667741545416);
        double a0 = 1 + k / q + k * k;
        out[0][0] = (vh + vb * k / q + k * k) / a0;
        out[0][1] = 2 * (k * k - vh) / a0;
        out[0][2] = (vh - vb * k / q + k * k) / a0;
        out[0][3] = 2 * (k * k - 1) / a0;
        out[0][4] = (1 - k / q + k * k) / a0;
        k = Math.tan(Math.PI * 38.13547087602444 / fs); q = 0.5003270373238773;
        a0 = 1 + k / q + k * k;
        out[1][0] = 1; out[1][1] = -2; out[1][2] = 1;
        out[1][3] = 2 * (k * k - 1) / a0;
        out[1][4] = (1 - k / q + k * k) / a0;
    }

    static double response(double[] k, double frequency, double fs) {
        double w = 2 * Math.PI * frequency / fs;
        double c1 = Math.cos(w), s1 = Math.sin(w), c2 = Math.cos(2 * w), s2 = Math.sin(2 * w);
        double nr = k[0] + k[1] * c1 + k[2] * c2, ni = -(k[1] * s1 + k[2] * s2);
        double dr = 1 + k[3] * c1 + k[4] * c2, di = -(k[3] * s1 + k[4] * s2);
        return 10 * Math.log10((nr * nr + ni * ni) / (dr * dr + di * di));
    }
}
