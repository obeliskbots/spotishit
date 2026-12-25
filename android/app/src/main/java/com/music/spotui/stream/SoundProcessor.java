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

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import com.music.spotui.automix.Automix;
import com.music.spotui.automix.AutomixMeter;
import com.music.spotui.karaoke.Karaoke;
import com.music.spotui.karaoke.KaraokeStage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Applies the sound settings to the decoded samples of one player: balance, equalizer, effects,
 * the loudness and volume of the song, the fade of the sleep timer, and a limiter that keeps the
 * result below full scale. It also measures the loudness of each song.
 *
 * <p>The samples are changed on the playback thread. What the app says from other threads arrives
 * through the volatile fields {@link #wanted}, {@link #ownFx} and {@link #ownConfig}, and through
 * the shared settings in {@link SoundFx}.
 */
final class SoundProcessor extends BaseAudioProcessor {
    /** The ten bands and the bass cut. */
    private static final int MAX_FILTERS = 11;

    private static final int MAX_CHANNELS = 8;

    /** The limiter keeps the samples below this level. */
    private static final double CEILING = 0.944;

    /** Gains closer to 1 than this change nothing. */
    private static final double NO_GAIN = 1e-4;

    /** The shortest part of a song whose measured loudness is saved. */
    private static final long SHORTEST_MEASURE_SECONDS = 15;

    // The format of the samples; all 0 while there is none.
    private int rate;
    private int channels;
    private int encoding;
    private float[] frame = new float[2];

    // The equalizer, as it follows from the settings in [applied].
    private SoundConfig applied;
    private final FilterBank equalizer = new FilterBank(MAX_FILTERS);
    private final BassBoost equalizerBass = new BassBoost();
    private boolean mono;
    private float leftGain = 1f;
    private float rightGain = 1f;
    private float preamp = 1f;

    /** True when these settings leave every sample as it is. */
    private boolean neutral = true;

    private SoundEffect appliedFx = SoundEffect.OFF;
    private final EffectStage effects = new EffectStage();

    /**
     * The effect for the song on this processor's player. During a crossfade the two players play
     * different songs, so each processor keeps its own; null uses the shared value.
     */
    private volatile SoundEffect ownFx;

    /**
     * The processing settings for the song on this processor's player when that song has an
     * equalizer of its own, or null to follow the shared settings. Each crossfade side keeps its
     * own.
     */
    private volatile SoundConfig ownConfig;

    /** The song that the app says is on this player, and when it said so last. */
    private volatile SongTag wanted;

    private volatile long confirmed;

    /** The song whose samples arrive, as far as it is known. */
    private SongTag current;

    /** True from a flush until the app has confirmed which song follows it. */
    private boolean awaiting = true;

    private long flushedAt;

    /** Whether all samples so far were played out, and whether the same sound goes on after the next flush. */
    private boolean ended;

    private boolean goesOn;

    // Loudness: the gain moves by [slew] per frame until it is at [goal].
    private final LoudnessMeter loudness = new LoudnessMeter();
    private double gain = 1;
    private double goal = 1;
    private double slew = 1;

    /** The loudness saved for the song and for its album, or NaN. */
    private float songLoudness = Float.NaN;

    private float albumLoudness = Float.NaN;

    /** The volume chosen for the song; read again when {@link SoundFx#revision} has moved on. */
    private double trackGain = 1;

    private int revision = -1;

    /** The volume of everything, which follows {@link SoundFx#master} in small steps. */
    private double master = 1;

    private double masterStep = 1;

    /** The level that the limiter follows, and how much of it is left after one frame. */
    private double envelope;

    private double release;

    /** Measures each song for Automix while it is on (see {@link Automix}). */
    final AutomixMeter meter = new AutomixMeter();

    /** Says that the song [tag] is on this processor's player. */
    void tag(SongTag tag) {
        SongTag old = wanted;
        if (old == null || !old.same(tag)) wanted = tag;
        confirmed = System.nanoTime();
    }

    void fx(SoundEffect value) {
        ownFx = value;
    }

    void config(SoundConfig value) {
        ownConfig = value;
    }

    /**
     * Says that the next flush only sets another speed or pitch. The player plays out what its steps
     * hold before that, so the next samples follow the last ones, and the equalizer, the reverb, the
     * limiter and karaoke go on from where they are. Starting them again would be heard as a click. Playback thread.
     */
    void goOn() {
        goesOn = ended;
    }

    // ---- The format ----

    @Override
    protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat input) {
        boolean readable =
                input.encoding == C.ENCODING_PCM_16BIT || input.encoding == C.ENCODING_PCM_FLOAT;
        boolean fits = input.channelCount >= 1 && input.channelCount <= MAX_CHANNELS;
        return readable && fits ? input : AudioProcessor.AudioFormat.NOT_SET;
    }

    @Override
    protected void onFlush() {
        boolean follows = goesOn && !isNew(inputAudioFormat);
        if (isNew(inputAudioFormat)) {
            setFormat(inputAudioFormat);
        } else if (!follows) {
            equalizer.clear();
            equalizerBass.reset();
            effects.clear();
            loudness.clearFilters();
            envelope = 0;
        }
        ended = false;
        goesOn = false;
        flushedAt = System.nanoTime();
        awaiting = true;
        meter.flush(rate);
        // Karaoke would have to find its place in the song again, with the vocal heard until then.
        if (!follows) Karaoke.flushed(this);
        SoundFx.poke();
    }

    private boolean isNew(AudioProcessor.AudioFormat format) {
        if (format == null || format == AudioProcessor.AudioFormat.NOT_SET) return false;
        return format.sampleRate != rate
                || format.channelCount != channels
                || format.encoding != encoding;
    }

    private void setFormat(AudioProcessor.AudioFormat format) {
        rate = format.sampleRate;
        channels = format.channelCount;
        encoding = format.encoding;
        frame = new float[channels];
        equalizer.setChannels(channels);
        loudness.setFormat(rate, channels);
        release = Math.exp(-1.0 / (0.12 * rate));
        slew = Math.pow(10, 6.0 / 20 / rate);
        masterStep = 1.0 / (0.7 * rate);
        applied = null;
        appliedFx = null;
    }

    @Override
    protected void onQueueEndOfStream() {
        ended = true;
        meter.end();
    }

    @Override
    protected void onReset() {
        saveLoudness();
        meter.reset();
        rate = 0;
        channels = 0;
        encoding = 0;
        applied = null;
        current = null;
        awaiting = true;
        loudness.clear();
    }

    // ---- The samples ----

    @Override
    public void queueInput(ByteBuffer input) {
        int bytes = input.remaining();
        if (bytes == 0) return;
        ByteBuffer output = replaceOutputBuffer(bytes);
        input.order(ByteOrder.nativeOrder());
        if (channels == 0) {
            output.put(input);
            output.flip();
            return;
        }
        SoundConfig config = takeSettings();
        followSong(config);
        boolean floats = encoding == C.ENCODING_PCM_FLOAT;
        int frameBytes = (floats ? 4 : 2) * channels;
        int frames = bytes / frameBytes;
        boolean metering = Automix.metering;
        if (metering) {
            SongTag song = wanted;
            meter.wanted(song == null ? null : song.track);
        }
        KaraokeStage karaoke = Karaoke.stageFor(this);
        if (karaoke != null) karaoke.begin(rate);
        boolean measuring = config.level != 0 && !awaiting;
        double volume = SoundFx.master;
        int end = input.limit();
        if (karaoke == null && !measuring && changesNothing(volume)) {
            // Nothing changes the samples: copy whole frames instead of converting each sample to
            // float and back, which gives the same bytes at a fraction of the CPU time.
            if (metering) meter.feed(input, input.position(), frames, channels, floats);
            input.limit(input.position() + frames * frameBytes);
            output.put(input);
            input.limit(end);
        } else {
            for (int i = 0; i < frames; i++) {
                read(input, floats);
                if (metering) meter.add(frame, channels);
                if (measuring) loudness.add(frame, channels);
                if (karaoke != null) karaoke.process(frame, channels);
                process();
                if (master != volume) moveMaster(volume);
                if (master != 1) scale((float) master);
                write(output, floats);
            }
        }
        input.position(end);
        output.flip();
    }

    /** Whether a frame leaves this processor as it came, with [volume] as the volume to reach. */
    private boolean changesNothing(double volume) {
        return neutral
                && !effects.on()
                && trackGain == 1
                && volume == 1
                && master == 1
                && Math.abs(goal - 1) < NO_GAIN
                && Math.abs(gain - 1) < NO_GAIN;
    }

    private void read(ByteBuffer input, boolean floats) {
        for (int c = 0; c < channels; c++) {
            frame[c] = floats ? finite(input.getFloat()) : input.getShort() / 32768f;
        }
    }

    /**
     * {@code sample}, or silence for one that is not a number or infinite. The equalizer and the
     * reverb use their own output again, so one such sample would silence everything after it.
     */
    private static float finite(float sample) {
        return sample - sample == 0 ? sample : 0;
    }

    private void write(ByteBuffer output, boolean floats) {
        for (int c = 0; c < channels; c++) {
            if (floats) {
                output.putFloat(frame[c]);
            } else {
                int value = Math.round(frame[c] * 32768f);
                output.putShort((short) Math.max(-32768, Math.min(32767, value)));
            }
        }
    }

    private void scale(float factor) {
        for (int c = 0; c < channels; c++) {
            frame[c] *= factor;
        }
    }

    private void moveMaster(double volume) {
        if (master < volume) {
            master = Math.min(volume, master + masterStep);
        } else {
            master = Math.max(volume, master - masterStep);
        }
    }

    /** Applies the settings to {@link #frame}. */
    private void process() {
        if (channels >= 2) balance();
        if (equalizer.count() > 0) equalize();
        BassBoost effectBass = effects.bass;
        if (equalizerBass.active() || effectBass.active()) {
            // The bass stages leave room for their added bass according to the level that
            // reaches the output after the gains below.
            double after = gain * preamp * trackGain;
            equalizerBass.outputGain(after);
            effectBass.outputGain(after);
        }
        if (equalizerBass.active()) equalizerBass.process(frame, Math.min(channels, 2));
        if (effects.on()) effects.run(frame, channels);
        double peak = applyGain();
        if (effects.compressor.active()) peak = effects.compressor.run(frame, channels, peak);
        limit(peak);
    }

    private void balance() {
        float left = frame[0];
        float right = frame[1];
        if (mono) {
            float middle = (left + right) * 0.5f;
            left = middle;
            right = middle;
        }
        frame[0] = left * leftGain;
        frame[1] = right * rightGain;
    }

    private void equalize() {
        for (int c = 0; c < channels; c++) {
            frame[c] = (float) equalizer.run(frame[c], c);
        }
    }

    /** Applies the gains, with the loudness one step nearer to its goal; returns the peak. */
    private double applyGain() {
        if (gain < goal) {
            gain = Math.min(goal, gain * slew);
        } else if (gain > goal) {
            gain = Math.max(goal, gain / slew);
        }
        double total = gain * preamp * trackGain;
        double peak = 0;
        for (int c = 0; c < channels; c++) {
            frame[c] *= total;
            peak = Math.max(peak, Math.abs(frame[c]));
        }
        return peak;
    }

    /** Turns the sound down for as long as its [peak] is, or just was, above the ceiling. */
    private void limit(double peak) {
        envelope = peak > envelope ? peak : envelope * release + peak * (1 - release);
        if (envelope > CEILING) scale((float) (CEILING / envelope));
        for (int c = 0; c < channels; c++) {
            frame[c] = Math.max(-1f, Math.min(1f, frame[c]));
        }
    }

    // ---- Taking over the settings ----

    /** Takes over what changed since the last buffer and returns the settings to play with. */
    private SoundConfig takeSettings() {
        SoundConfig songConfig = ownConfig;
        SoundConfig config = songConfig != null ? songConfig : SoundFx.config;
        if (config != applied) configure(config);
        SoundEffect songFx = ownFx;
        SoundEffect fx = songFx != null ? songFx : SoundFx.fx;
        if (fx != appliedFx) {
            appliedFx = fx;
            effects.configure(fx, rate);
        }
        // The bass stages use their phone speaker tuning while the built-in speaker plays.
        boolean onSpeaker = SoundFx.route().kind == SoundRoute.SPEAKER;
        equalizerBass.speaker(onSpeaker);
        effects.bass.speaker(onSpeaker);
        return config;
    }

    private void configure(SoundConfig config) {
        applied = config;
        mono = config.mono;
        leftGain = config.balance > 0 ? 1f - config.balance : 1f;
        rightGain = config.balance < 0 ? 1f + config.balance : 1f;
        configureEqualizer(config);
        equalizerBass.configure(config.eq ? Math.max(0f, config.bass) : 0f, rate);
        preamp = config.eq ? (float) Math.pow(10, config.preamp / 20) : 1f;
        neutral =
                equalizer.count() == 0
                        && !equalizerBass.active()
                        && !mono
                        && leftGain == 1f
                        && rightGain == 1f
                        && preamp == 1f;
    }

    private void configureEqualizer(SoundConfig config) {
        equalizer.empty();
        if (!config.eq || rate <= 0) return;
        for (int i = 0; i < EqualizerPresets.BANDS.length && !equalizer.isFull(); i++) {
            float level = config.bands[i];
            if (Math.abs(level) < 0.05f || EqualizerPresets.BANDS[i] >= rate * 0.45f) continue;
            peaking(EqualizerPresets.BANDS[i], level, 1.41, rate, equalizer.add());
        }
        if (config.bass <= -0.05f && !equalizer.isFull())
            shelf(105, config.bass, rate, equalizer.add());
    }

    // ---- The song and its loudness ----

    /** Notices the beginning of another song and works out the gain for its loudness. */
    private void followSong(SoundConfig config) {
        SongTag tag = wanted;
        if (awaiting && tag != null && confirmed > flushedAt) {
            awaiting = false;
            meter.track(tag.track);
            if (current == null || !current.same(tag)) begin(tag, config);
        }
        goal = config.level == 0 ? 1 : gainFor(config, loudness.current());
        if (revision != SoundFx.revision) {
            revision = SoundFx.revision;
            trackGain = current == null ? 1 : chosenGain(current);
        }
    }

    private void begin(SongTag tag, SoundConfig config) {
        saveLoudness();
        loudness.clear();
        current = tag;
        songLoudness = MeasuredLoudness.ofSong(tag.track);
        albumLoudness = MeasuredLoudness.ofAlbum(tag.album);
        gain = gainFor(config, Float.NaN);
        trackGain = chosenGain(tag);
    }

    /** The volume that the listener chose for the song [tag], as a factor. */
    private static double chosenGain(SongTag tag) {
        return Math.pow(10, SoundFx.trackGainDb(tag.track) / 20);
    }

    /**
     * The gain that brings the song to the chosen loudness. [measured] is its loudness so far; what
     * was saved for the album or the song before goes first.
     */
    private double gainFor(SoundConfig config, float measured) {
        if (config.level == 0) return 1;
        float source = Float.isNaN(songLoudness) ? measured : songLoudness;
        if (config.level == 2 && !Float.isNaN(albumLoudness)) source = albumLoudness;
        if (Float.isNaN(source)) return current == null ? 1 : gain;
        return Math.pow(10, MeasuredLoudness.levelGain(config.target, source) / 20);
    }

    /** Saves the loudness of the song that ends, when enough of it was heard. */
    private void saveLoudness() {
        if (current == null || rate <= 0) return;
        long frames = loudness.measuredFrames();
        if (frames < rate * SHORTEST_MEASURE_SECONDS) return;
        float value = loudness.integrated();
        if (!Float.isNaN(value)) MeasuredLoudness.remember(current, value, (int) (frames / rate));
    }

    // ---- Filter design; the values are written in the order that FilterBank uses ----

    /** A filter that lets the sound above (or below) a frequency pass. */
    static void pass(double frequency, boolean high, double fs, double[] out) {
        double w = 2 * Math.PI * frequency / fs;
        double cos = Math.cos(w);
        double alpha = Math.sin(w) / (2 * 0.7071);
        double a0 = 1 + alpha;
        if (high) {
            out[0] = (1 + cos) / 2 / a0;
            out[1] = -(1 + cos) / a0;
            out[2] = (1 + cos) / 2 / a0;
        } else {
            out[0] = (1 - cos) / 2 / a0;
            out[1] = (1 - cos) / a0;
            out[2] = (1 - cos) / 2 / a0;
        }
        out[3] = -2 * cos / a0;
        out[4] = (1 - alpha) / a0;
    }

    /** A filter that raises or lowers the sound around a frequency by [db]. */
    static void peaking(double frequency, double db, double q, double fs, double[] out) {
        double a = Math.pow(10, db / 40);
        double w = 2 * Math.PI * frequency / fs;
        double cos = Math.cos(w);
        double alpha = Math.sin(w) / (2 * q);
        double a0 = 1 + alpha / a;
        out[0] = (1 + alpha * a) / a0;
        out[1] = -2 * cos / a0;
        out[2] = (1 - alpha * a) / a0;
        out[3] = -2 * cos / a0;
        out[4] = (1 - alpha / a) / a0;
    }

    /** A filter that raises or lowers everything below a frequency by [db]. */
    static void shelf(double frequency, double db, double fs, double[] out) {
        double a = Math.pow(10, db / 40);
        double w = 2 * Math.PI * frequency / fs;
        double cos = Math.cos(w);
        double sin = Math.sin(w);
        double alpha = sin / 2 * Math.sqrt(2);
        double root = 2 * Math.sqrt(a) * alpha;
        double a0 = (a + 1) + (a - 1) * cos + root;
        out[0] = a * ((a + 1) - (a - 1) * cos + root) / a0;
        out[1] = 2 * a * ((a - 1) - (a + 1) * cos) / a0;
        out[2] = a * ((a + 1) - (a - 1) * cos - root) / a0;
        out[3] = -2 * ((a - 1) + (a + 1) * cos) / a0;
        out[4] = ((a + 1) + (a - 1) * cos - root) / a0;
    }

    /** The two filters of ITU-R BS.1770 that follow the sensitivity of the ear. */
    static void kWeighting(double fs, double[][] out) {
        double k = Math.tan(Math.PI * 1681.974450955533 / fs);
        double q = 0.7071752369554196;
        double vh = Math.pow(10, 3.999843853973347 / 20);
        double vb = Math.pow(vh, 0.4996667741545416);
        double a0 = 1 + k / q + k * k;
        out[0][0] = (vh + vb * k / q + k * k) / a0;
        out[0][1] = 2 * (k * k - vh) / a0;
        out[0][2] = (vh - vb * k / q + k * k) / a0;
        out[0][3] = 2 * (k * k - 1) / a0;
        out[0][4] = (1 - k / q + k * k) / a0;
        k = Math.tan(Math.PI * 38.13547087602444 / fs);
        q = 0.5003270373238773;
        a0 = 1 + k / q + k * k;
        out[1][0] = 1;
        out[1][1] = -2;
        out[1][2] = 1;
        out[1][3] = 2 * (k * k - 1) / a0;
        out[1][4] = (1 - k / q + k * k) / a0;
    }

    /** The gain in dB of the filter [k] at a frequency. */
    static double response(double[] k, double frequency, double fs) {
        double w = 2 * Math.PI * frequency / fs;
        double cos1 = Math.cos(w);
        double sin1 = Math.sin(w);
        double cos2 = Math.cos(2 * w);
        double sin2 = Math.sin(2 * w);
        double topReal = k[0] + k[1] * cos1 + k[2] * cos2;
        double topImaginary = -(k[1] * sin1 + k[2] * sin2);
        double bottomReal = 1 + k[3] * cos1 + k[4] * cos2;
        double bottomImaginary = -(k[3] * sin1 + k[4] * sin2);
        double top = topReal * topReal + topImaginary * topImaginary;
        double bottom = bottomReal * bottomReal + bottomImaginary * bottomImaginary;
        return 10 * Math.log10(top / bottom);
    }
}
