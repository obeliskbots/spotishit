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

package com.music.spotui.dj;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Runs the Supertonic 3 speech model (Supertone Inc., OpenRAIL-M) with ONNX Runtime and returns
 * 44.1 kHz mono samples. It uses no Android classes, so the same code can be checked on a
 * desktop JVM against the reference implementation.
 *
 * <p>The model has four graphs, used as in the MIT-licensed reference implementation: the
 * duration predictor gives the length of the speech in seconds, the text encoder reads the
 * characters, the vector estimator turns Gaussian noise into a speech latent over a fixed number
 * of flow-matching steps (each call returns the latent for the next step), and the vocoder turns
 * the latent into audio. A voice is a pair of style arrays. Long text is synthesized in chunks
 * with a short silence between them.
 *
 * <p>The files are the ones scripts/prepare_dj_voice.py writes: the four graphs, the character
 * index as 65536 little-endian int16 values ({@code indexer.bin}), and one style file per voice
 * ({@code m1.f32} to {@code f5.f32}: style_ttl 50x256 then style_dp 8x16, little-endian float32).
 * One instance is not thread safe.
 */
final class SupertonicEngine implements AutoCloseable {
    static final int RATE = 44100;
    static final String[] MODELS = DjVoicePack.VOICE_MODELS;
    /** Voice style files: Supertonic's male (m) and female (f) voices 1 to 5. */
    static final String[] STYLES = {"m1", "f1", "m2", "f2", "m3", "f3", "m4", "f4", "m5", "f5"};
    /** Audio samples per latent frame: the base chunk of 512 samples times the compression factor 6. */
    private static final int FRAME = 512 * 6;
    /** Channels of the speech latent: 24 times the compression factor 6. */
    private static final int LATENT = 144;
    private static final int STYLE_TTL = 50 * 256;
    private static final int STYLE_DP = 8 * 16;
    /** Flow-matching steps; the reference uses 8 and suggests up to 10 for its best quality. */
    static final int STEPS = 8;
    /** Silence between chunks: the reference uses 0.3 s, a little less suits a DJ's pace. */
    private static final int GAP = RATE / 4;

    private final OrtEnvironment ort = OrtEnvironment.getEnvironment();
    private final File folder;
    private final OrtSession duration;
    private final OrtSession encoder;
    private final OrtSession estimator;
    private final OrtSession vocoder;
    private final short[] index;
    private final Random noise;
    private int speaker = -1;
    private float[] styleTtl;
    private float[] styleDp;

    /** Opens the model in [folder] with [threads] threads per graph. */
    SupertonicEngine(File folder, int threads) throws OrtException, IOException {
        this(folder, threads, new Random());
    }

    /** As {@link #SupertonicEngine(File, int)}, drawing the starting noise from [noise]. */
    SupertonicEngine(File folder, int threads, Random noise) throws OrtException, IOException {
        this.folder = folder;
        this.noise = noise;
        ByteBuffer bytes = ByteBuffer.wrap(Files.readAllBytes(new File(folder, "indexer.bin").toPath()))
                .order(ByteOrder.LITTLE_ENDIAN);
        index = new short[bytes.remaining() / 2];
        bytes.asShortBuffer().get(index);
        OrtSession[] sessions = new OrtSession[MODELS.length];
        try {
            for (int i = 0; i < MODELS.length; i++) sessions[i] = session(MODELS[i], threads);
        } catch (OrtException | RuntimeException error) {
            for (OrtSession opened : sessions) if (opened != null) opened.close();
            throw error;
        }
        duration = sessions[0];
        encoder = sessions[1];
        estimator = sessions[2];
        vocoder = sessions[3];
    }

    private OrtSession session(String model, int threads) throws OrtException {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(threads);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            // ONNX Runtime reads the file itself, which keeps the model out of the Java heap.
            return ort.createSession(new File(folder, model).getAbsolutePath(), options);
        }
    }

    @Override
    public void close() throws OrtException {
        duration.close();
        encoder.close();
        estimator.close();
        vocoder.close();
    }

    /**
     * Speaks English [text] in [voice] (an index into {@link #STYLES}) at [speed] (1.05 is the
     * reference's default; higher is faster) and returns the samples.
     */
    float[] synthesize(String text, int voice, float speed) throws OrtException, IOException {
        loadStyle(voice);
        List<String> chunks = SupertonicText.chunks(text.replace(" & ", " and "), SupertonicText.MAX_CHUNK);
        float[][] parts = new float[chunks.size()][];
        int total = 0;
        for (int i = 0; i < chunks.size(); i++) {
            parts[i] = speak(SupertonicText.prepare(chunks.get(i), "en"), speed);
            total += parts[i].length + (i > 0 ? GAP : 0);
        }
        float[] out = new float[total];
        int at = 0;
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) at += GAP;
            float[] part = parts[i];
            // Short fades keep the cut at either end of a chunk from clicking.
            int fade = Math.max(1, Math.min(220, part.length / 8));
            for (int s = 0; s < part.length; s++) {
                out[at + s] = part[s] * Math.min(1f, Math.min(s, part.length - 1 - s) / (float) fade);
            }
            at += part.length;
        }
        return out;
    }

    private void loadStyle(int voice) throws IOException {
        int chosen = Math.max(0, Math.min(STYLES.length - 1, voice));
        if (speaker == chosen) {
            return;
        }
        FloatBuffer values = ByteBuffer.wrap(Files.readAllBytes(new File(folder, STYLES[chosen] + ".f32").toPath()))
                .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        styleTtl = new float[STYLE_TTL];
        styleDp = new float[STYLE_DP];
        values.get(styleTtl);
        values.get(styleDp);
        speaker = chosen;
    }

    /** Synthesizes one prepared chunk and returns its samples, trimmed to the predicted length. */
    private float[] speak(String prepared, float speed) throws OrtException {
        long[] ids = SupertonicText.ids(prepared, index);
        if (ids.length == 0) {
            return new float[0];
        }
        float[] ones = new float[ids.length];
        Arrays.fill(ones, 1f);
        try (OnnxTensor textIds = OnnxTensor.createTensor(ort, LongBuffer.wrap(ids), new long[] {1, ids.length});
             OnnxTensor textMask = OnnxTensor.createTensor(ort, FloatBuffer.wrap(ones), new long[] {1, 1, ids.length});
             OnnxTensor ttl = OnnxTensor.createTensor(ort, FloatBuffer.wrap(styleTtl), new long[] {1, 50, 256});
             OnnxTensor dp = OnnxTensor.createTensor(ort, FloatBuffer.wrap(styleDp), new long[] {1, 8, 16})) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("text_ids", textIds);
            inputs.put("style_dp", dp);
            inputs.put("text_mask", textMask);
            float seconds;
            try (OrtSession.Result result = duration.run(inputs)) {
                seconds = ((OnnxTensor) result.get(0)).getFloatBuffer().get(0) / speed;
            }
            int samples = Math.max(FRAME, (int) (seconds * RATE));
            int frames = (samples + FRAME - 1) / FRAME;
            inputs.clear();
            inputs.put("text_ids", textIds);
            inputs.put("style_ttl", ttl);
            inputs.put("text_mask", textMask);
            try (OrtSession.Result encoded = encoder.run(inputs)) {
                return denoise((OnnxTensor) encoded.get(0), ttl, textMask, frames, samples);
            }
        }
    }

    /** Runs the flow-matching steps and the vocoder for a latent of [frames] frames. */
    private float[] denoise(OnnxTensor embedding, OnnxTensor ttl, OnnxTensor textMask, int frames, int samples)
            throws OrtException {
        float[] start = new float[LATENT * frames];
        for (int i = 0; i < start.length; i++) start[i] = (float) noise.nextGaussian();
        float[] fullMask = new float[frames];
        Arrays.fill(fullMask, 1f);
        try (OnnxTensor latentMask = OnnxTensor.createTensor(ort, FloatBuffer.wrap(fullMask), new long[] {1, 1, frames});
             OnnxTensor totalStep = OnnxTensor.createTensor(ort, FloatBuffer.wrap(new float[] {STEPS}), new long[] {1})) {
            OnnxTensor latent = OnnxTensor.createTensor(ort, FloatBuffer.wrap(start), new long[] {1, LATENT, frames});
            OrtSession.Result previous = null;
            try {
                Map<String, OnnxTensor> inputs = new HashMap<>();
                inputs.put("text_emb", embedding);
                inputs.put("style_ttl", ttl);
                inputs.put("latent_mask", latentMask);
                inputs.put("text_mask", textMask);
                inputs.put("total_step", totalStep);
                for (int step = 0; step < STEPS; step++) {
                    try (OnnxTensor currentStep = OnnxTensor.createTensor(ort, FloatBuffer.wrap(new float[] {step}), new long[] {1})) {
                        inputs.put("noisy_latent", latent);
                        inputs.put("current_step", currentStep);
                        OrtSession.Result next = estimator.run(inputs);
                        // The output of one step is the input of the next, without a copy.
                        if (previous != null) previous.close();
                        else latent.close();
                        previous = next;
                        latent = (OnnxTensor) next.get(0);
                    }
                }
                Map<String, OnnxTensor> vocoderInputs = new HashMap<>();
                vocoderInputs.put("latent", latent);
                try (OrtSession.Result audio = vocoder.run(vocoderInputs)) {
                    FloatBuffer wave = ((OnnxTensor) audio.get(0)).getFloatBuffer();
                    float[] out = new float[Math.min(samples, wave.remaining())];
                    wave.get(out);
                    return out;
                }
            } finally {
                if (previous != null) previous.close();
                else latent.close();
            }
        }
    }
}
