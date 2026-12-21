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

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Synthesizes DJ announcements on the device with the Supertonic 3 speech model (Supertone Inc.,
 * OpenRAIL-M), from the downloaded voice pack or from files bundled into the APK.
 *
 * <p>{@link SupertonicEngine} runs the model; this class finds its files, loads ONNX Runtime,
 * writes the result as a WAV file, and keeps one engine open between announcements. The engine
 * is closed after 90 seconds without an announcement, so the model does not hold memory while
 * the DJ is quiet.
 */
final class DjOfflineVoice {
    /** Voice names shown in DJ settings, in the order of {@link SupertonicEngine#STYLES}. */
    static final String[] NAMES = {"Otis", "Eleanor", "Frank", "Edith", "Miles", "June", "Theo", "Iris", "Felix", "Nora"};
    /** A file every complete pack contains, used to tell whether the voice is present. */
    static final String MARKER_MODEL = SupertonicEngine.MODELS[2];
    static final String[] MODELS = SupertonicEngine.MODELS;
    private static final String BUNDLED = "dj-voice-bundled";
    private static final ScheduledExecutorService IDLE = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread worker = new Thread(r, "dj-voice-idle");
        worker.setDaemon(true);
        return worker;
    });
    private static DjOfflineVoice current;
    private static ScheduledFuture<?> release;

    private final SupertonicEngine engine;

    private DjOfflineVoice(Context context) throws Exception {
        // Two threads keep synthesis well ahead of playback without taking the cores the music
        // decoder and the interface use.
        engine = new SupertonicEngine(modelFolder(context), 2);
    }

    static boolean isAvailable(Context context) {
        if (context == null || !DjVoicePack.runtimeAvailable(context)) {
            return false;
        }
        return DjVoicePack.installed(context) || bundled(context);
    }

    /** Whether the APK itself carries the voice (builds made with spotishit.bundleDjVoice). */
    static boolean bundled(Context context) {
        try (InputStream ignored = context.getAssets().open("dj-voice/" + MARKER_MODEL)) {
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
                Log.d(DjSource.TAG, "Supertonic sessions ready in " + (SystemClock.elapsedRealtime() - started) + " ms");
            }
            float speed = Math.max(0.7f, Math.min(1.5f, settings.speechRate()));
            byte[] wav = wav(current.engine.synthesize(text.substring(0, Math.min(650, text.length())), settings.localVoice(), speed));
            if (wav.length <= 44) {
                return false;
            }
            temporary = File.createTempFile("dj-", ".wav", out.getParentFile());
            Files.write(temporary.toPath(), wav);
            Files.move(temporary.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Log.d(DjSource.TAG, "Offline DJ voice rendered " + (wav.length - 44) / (SupertonicEngine.RATE * 2 / 1000) + " ms of speech in "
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
                current.engine.close();
            } catch (Exception error) {
                Log.w(DjSource.TAG, "Could not close the offline speech model", error);
            } finally {
                current = null;
            }
        }
    }

    /**
     * The folder holding the model files: the installed pack, or for a build that bundles the
     * voice, a copy of the bundled files (ONNX Runtime reads models from a path, which keeps
     * them out of the Java heap).
     */
    private static File modelFolder(Context context) throws IOException {
        if (DjVoicePack.installed(context)) {
            return DjVoicePack.dir(context);
        }
        File folder = new File(context.getNoBackupFilesDir(), BUNDLED);
        File stamp = new File(folder, ".installed");
        // The copy is made once per installed APK, identified by its update time.
        String want;
        try {
            want = String.valueOf(context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime);
        } catch (android.content.pm.PackageManager.NameNotFoundException error) {
            want = "unknown";
        }
        if (stamp.isFile() && want.equals(new String(Files.readAllBytes(stamp.toPath()), StandardCharsets.UTF_8))) {
            return folder;
        }
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("Could not prepare the bundled voice folder");
        }
        String[] names = context.getAssets().list("dj-voice");
        if (names == null || names.length == 0) {
            throw new IOException("The bundled voice is missing");
        }
        byte[] buffer = new byte[65536];
        for (String name : names) {
            File part = new File(folder, name + ".part");
            try (InputStream in = context.getAssets().open("dj-voice/" + name); OutputStream copy = new FileOutputStream(part)) {
                for (int read; (read = in.read(buffer)) != -1; ) {
                    copy.write(buffer, 0, read);
                }
            }
            Files.move(part.toPath(), new File(folder, name).toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.write(stamp.toPath(), want.getBytes(StandardCharsets.UTF_8));
        return folder;
    }

    /** 16-bit mono WAV bytes of [samples] at the model's rate. */
    static byte[] wav(float[] samples) {
        int rate = SupertonicEngine.RATE;
        ByteBuffer wav = ByteBuffer.allocate(44 + samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + samples.length * 2);
        wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16);
        wav.putShort((short) 1).putShort((short) 1).putInt(rate).putInt(rate * 2);
        wav.putShort((short) 2).putShort((short) 16);
        wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(samples.length * 2);
        for (float sample : samples) {
            wav.putShort((short) Math.round(Math.max(-1f, Math.min(1f, sample)) * 32767));
        }
        return wav.array();
    }
}
