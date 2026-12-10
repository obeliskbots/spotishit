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
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Synthesizes short English DJ announcements with the KittenTTS model, bundled or downloaded. */
final class DjOfflineVoice {
    static final String[] NAMES = {"Otis", "Eleanor", "Frank", "Edith"};
    private static final int RATE = 24000;
    private static final int STYLE_WIDTH = 256;
    private static final int CHUNK = 240;
    private static final String[] DIGITS = {"zero", "one", "two", "three", "four",
            "five", "six", "seven", "eight", "nine"};
    private static final Pattern PIECES = Pattern.compile("[A-Za-z]+(?:'[A-Za-z]+)*|[0-9]+|[.!?,:;]");
    private static final ScheduledExecutorService IDLE = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread worker = new Thread(r, "dj-voice-idle");
        worker.setDaemon(true);
        return worker;
    });
    private static DjOfflineVoice current;
    private static ScheduledFuture<?> release;

    private final Context context;
    private final OrtEnvironment ort = OrtEnvironment.getEnvironment();
    private final OrtSession pico;
    private final JSONObject dictionary;
    private final JSONObject vocab;
    private final String graphemes;
    private final String phonemes;
    private final Map<String, String> generated = new HashMap<>();
    private OrtSession g2p;
    private int speaker = -1;
    private ByteBuffer style;

    private DjOfflineVoice(Context context) throws Exception {
        this.context = context;
        dictionary = json("lexicon.json");
        vocab = json("vocab.json");
        JSONObject alphabet = json("g2p-alphabet.json");
        graphemes = alphabet.getString("graphemes");
        phonemes = alphabet.getString("phonemes");
        pico = session("pico.onnx");
    }

    static boolean isAvailable(Context context) {
        if (context == null) {
            return false;
        }
        if (!DjVoicePack.runtimeAvailable(context)) {
            return false;
        }
        File localModel = new File(new File(context.getFilesDir(), "dj-voice"), "pico.onnx");
        if (localModel.isFile() && localModel.length() > 0L) {
            return true;
        }
        try (InputStream ignored = context.getAssets().open("dj-voice/pico.onnx")) {
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static synchronized boolean render(Context context, DjSettings settings, String raw, File out) {
        if (!isAvailable(context)) {
            return false;
        }
        String text = DjLlm.stripDirections(raw == null ? "" : raw);
        if (text.isEmpty()) {
            return false;
        }
        long started = SystemClock.elapsedRealtime();
        File temporary = null;
        try {
            if (release != null) {
                release.cancel(false);
            }
            if (current == null) {
                DjVoicePack.loadRuntime(context);
                current = new DjOfflineVoice(context);
            }
            byte[] wav = current.synthesize(text.substring(0, Math.min(650, text.length())),
                    settings.localVoice(), Math.max(0.7f, Math.min(1.5f, settings.speechRate())));
            if (wav.length <= 44) {
                return false;
            }
            temporary = File.createTempFile("dj-", ".wav", out.getParentFile());
            Files.write(temporary.toPath(), wav);
            Files.move(temporary.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Log.d(DjSource.TAG, "Offline DJ voice rendered " + (wav.length - 44) / 48 + " ms of speech in "
                    + (SystemClock.elapsedRealtime() - started) + " ms");
            return true;
        } catch (Exception | LinkageError error) {
            Log.w(DjSource.TAG, "Offline DJ voice failed", error);
            return false;
        } finally {
            if (temporary != null) {
                temporary.delete();
            }
            release = IDLE.schedule(DjOfflineVoice::releaseIdle, 90, TimeUnit.SECONDS);
        }
    }

    private static synchronized void releaseIdle() {
        if (current != null) {
            try {
                current.pico.close();
                if (current.g2p != null) {
                    current.g2p.close();
                }
            } catch (Exception error) {
                Log.w(DjSource.TAG, "Could not close the offline speech model", error);
            } finally {
                current = null;
            }
        }
    }

    private byte[] asset(String name) throws Exception {
        File local = new File(new File(context.getFilesDir(), "dj-voice"), name);
        if (local.isFile() && local.length() > 0L) {
            return Files.readAllBytes(local.toPath());
        }
        try (InputStream in = context.getAssets().open("dj-voice/" + name);
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            for (int size; (size = in.read(buffer)) != -1; ) {
                bytes.write(buffer, 0, size);
            }
            return bytes.toByteArray();
        }
    }

    private JSONObject json(String name) throws Exception {
        return new JSONObject(new String(asset(name), StandardCharsets.UTF_8));
    }

    private OrtSession session(String model) throws Exception {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(1);
            return ort.createSession(asset(model), options);
        }
    }

    private String word(String text) throws Exception {
        String key = text.toLowerCase(Locale.ROOT);
        String known = dictionary.optString(key);
        if (!known.isEmpty()) {
            return known;
        }
        String previous = generated.get(text);
        if (previous != null) {
            return previous;
        }
        if (g2p == null) {
            g2p = session("g2p.onnx");
        }
        StringBuilder out = new StringBuilder();
        for (int offset = 0; offset < text.length(); offset += 62) {
            String part = text.substring(offset, Math.min(offset + 62, text.length()));
            long[] ids = new long[part.length() + 2];
            ids[0] = 1;
            for (int i = 0; i < part.length(); i++) {
                ids[i + 1] = Math.max(3, graphemes.indexOf(part.charAt(i)));
            }
            ids[ids.length - 1] = 2;
            try (OnnxTensor input = OnnxTensor.createTensor(ort, new long[][] {ids})) {
                Map<String, OnnxTensor> inputs = new HashMap<>();
                inputs.put("word", input);
                long[] decoded = new long[64];
                decoded[0] = 1;
                for (int i = 1; i < decoded.length; i++) {
                    int next;
                    try (OnnxTensor prefix = OnnxTensor.createTensor(ort, new long[][] {Arrays.copyOf(decoded, i)})) {
                        inputs.put("phonemes", prefix);
                        try (OrtSession.Result result = g2p.run(inputs)) {
                            next = (int) ((long[]) result.get(0).getValue())[0];
                        }
                    }
                    if (next == 2) {
                        break;
                    }
                    decoded[i] = next;
                    if (next > 3 && next < phonemes.length()) {
                        out.append(phonemes.charAt(next));
                    }
                }
            }
        }
        String spoken = out.toString().replace('ɾ', 'T').replace('ʔ', 't');
        if (generated.size() < 256) {
            generated.put(text, spoken);
        }
        return spoken;
    }

    private byte[] synthesize(String text, int voice, float rate) throws Exception {
        if (speaker != voice) {
            style = ByteBuffer.wrap(asset(NAMES[voice].toLowerCase(Locale.ROOT) + ".f32")).order(ByteOrder.LITTLE_ENDIAN);
            speaker = voice;
        }
        String normal = Normalizer.normalize(text, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
                .replace('’', '\'').replace("…", "...").replace(" & ", " and ");
        Matcher matcher = PIECES.matcher(normal);
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        StringBuilder chunk = new StringBuilder(CHUNK);
        boolean hasSpeech = false;
        while (matcher.find()) {
            String token = matcher.group();
            char first = token.charAt(0);
            if (first >= '0' && first <= '9') {
                StringBuilder number = new StringBuilder();
                for (int i = 0; i < token.length(); i++) {
                    number.append(word(DIGITS[token.charAt(i) - '0'])).append(' ');
                }
                chunk.append(' ').append(number);
                hasSpeech = true;
            } else if (Character.isLetter(first)) {
                String spoken = word(token);
                if (!spoken.isEmpty()) {
                    chunk.append(' ').append(spoken);
                    hasSpeech = true;
                }
            } else if (chunk.length() > 0) {
                chunk.append(token);
            }
            if (chunk.length() >= CHUNK || chunk.length() >= 45 && ".?!".indexOf(first) >= 0) {
                append(pcm, chunk.toString().trim(), rate);
                chunk.setLength(0);
            }
        }
        if (hasSpeech && chunk.length() > 0) {
            append(pcm, chunk.toString().trim(), rate);
        }
        byte[] audio = pcm.toByteArray();
        ByteBuffer wav = ByteBuffer.allocate(44 + audio.length).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + audio.length);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        wav.putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2);
        wav.putShort((short) 2).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(audio.length).put(audio);
        return wav.array();
    }

    private void append(ByteArrayOutputStream pcm, String sounds, float rate) throws Exception {
        long[] tokens = new long[Math.min(500, sounds.length()) + 3];
        int used = 1;
        for (int i = 0; i < sounds.length() && used < tokens.length - 2; i++) {
            int token = vocab.optInt(String.valueOf(sounds.charAt(i)), -1);
            if (token >= 0) {
                tokens[used++] = token;
            }
        }
        if (used == 1) {
            return;
        }
        tokens[used++] = 10;
        tokens = Arrays.copyOf(tokens, used + 1);
        float[][] voice = new float[1][STYLE_WIDTH];
        style.position((tokens.length - 1) * STYLE_WIDTH * Float.BYTES);
        style.asFloatBuffer().get(voice[0]);
        try (OnnxTensor ids = OnnxTensor.createTensor(ort, new long[][] {tokens});
             OnnxTensor embedding = OnnxTensor.createTensor(ort, voice);
             OnnxTensor speed = OnnxTensor.createTensor(ort, new float[] {rate})) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("input_ids", ids);
            inputs.put("style", embedding);
            inputs.put("speed", speed);
            try (OrtSession.Result result = pico.run(inputs)) {
                float[] waveform = (float[]) result.get("waveform").get().getValue();
                long[] durations = (long[]) result.get("durations").get().getValue();
                long frames = Arrays.stream(durations).sum();
                int samplesPerFrame = Math.max(1, Math.round(waveform.length / (float) Math.max(1, frames)));
                int start = pcm.size() == 0 ? 0 : (int) Math.max(0, durations[0] - 1) * samplesPerFrame;
                int end = waveform.length - (int) Math.max(0, durations[durations.length - 1] - 1) * samplesPerFrame;
                if (end - start <= samplesPerFrame) {
                    start = 0;
                    end = waveform.length;
                }
                if (pcm.size() > 0) {
                    pcm.write(new byte[7200]);
                }
                int fade = Math.max(1, Math.min(120, (end - start) / 8));
                for (int i = start; i < end; i++) {
                    float gain = Math.min(1f, Math.min(i - start, end - 1 - i) / (float) fade);
                    int sample = Math.round(Math.max(-1f, Math.min(1f, waveform[i])) * gain * 32767);
                    pcm.write(sample);
                    pcm.write(sample >> 8);
                }
            }
        }
    }
}
