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
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Renders DJ announcements with the phone's installed text-to-speech engine.
 *
 * <p>Used when the user picks the phone voice, and as the fallback whenever
 * the KittenTTS voice pack is not installed or fails. Google's engine is
 * preferred when it is installed; otherwise Android picks the default engine.
 */
final class DjPhoneVoice {
    private static final String GOOGLE = "com.google.android.tts";
    private static final ScheduledExecutorService IDLE = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread worker = new Thread(r, "dj-phone-voice-idle");
        worker.setDaemon(true);
        return worker;
    });
    private static TextToSpeech engine;
    private static ScheduledFuture<?> release;
    private static int counter;

    private DjPhoneVoice() {
    }

    static synchronized boolean render(Context context, DjSettings settings, String raw, File out) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Log.w(DjSource.TAG, "Phone DJ voice must not render on the main thread");
            return false;
        }
        String text = DjLlm.stripDirections(raw == null ? "" : raw);
        if (text.isEmpty()) {
            return false;
        }
        text = text.substring(0, Math.min(text.length(), Math.min(3000, TextToSpeech.getMaxSpeechInputLength())));
        long started = SystemClock.elapsedRealtime();
        File temporary = null;
        try {
            if (release != null) {
                release.cancel(false);
            }
            TextToSpeech tts = engine(context);
            if (tts == null) {
                return false;
            }
            int language = tts.setLanguage(Locale.US);
            if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.getDefault());
            }
            tts.setSpeechRate(Math.max(0.7f, Math.min(1.5f, settings.speechRate())));
            temporary = File.createTempFile("dj-phone-", ".wav", out.getParentFile());
            String id = "dj-" + (++counter);
            CountDownLatch done = new CountDownLatch(1);
            AtomicBoolean ok = new AtomicBoolean(false);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(String utterance) {
                }

                @Override
                public void onDone(String utterance) {
                    if (id.equals(utterance)) {
                        ok.set(true);
                        done.countDown();
                    }
                }

                @Override
                public void onError(String utterance) {
                    if (id.equals(utterance)) {
                        done.countDown();
                    }
                }

                @Override
                public void onError(String utterance, int code) {
                    onError(utterance);
                }
            });
            if (tts.synthesizeToFile(text, new Bundle(), temporary, id) != TextToSpeech.SUCCESS) {
                return false;
            }
            if (!done.await(30, TimeUnit.SECONDS) || !ok.get() || temporary.length() <= 44) {
                Log.w(DjSource.TAG, "Phone DJ voice produced no audio");
                return false;
            }
            Files.move(temporary.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Log.d(DjSource.TAG, "Phone DJ voice rendered in " + (SystemClock.elapsedRealtime() - started)
                    + " ms with " + tts.getDefaultEngine());
            return true;
        } catch (Exception error) {
            Log.w(DjSource.TAG, "Phone DJ voice failed", error);
            return false;
        } finally {
            if (temporary != null) {
                temporary.delete();
            }
            release = IDLE.schedule(DjPhoneVoice::releaseIdle, 90, TimeUnit.SECONDS);
        }
    }

    private static TextToSpeech engine(Context context) throws InterruptedException {
        if (engine != null) {
            return engine;
        }
        CountDownLatch ready = new CountDownLatch(1);
        int[] status = {TextToSpeech.ERROR};
        TextToSpeech created = new TextToSpeech(context.getApplicationContext(), result -> {
            status[0] = result;
            ready.countDown();
        }, GOOGLE);
        if (!ready.await(10, TimeUnit.SECONDS) || status[0] != TextToSpeech.SUCCESS) {
            Log.w(DjSource.TAG, "No text-to-speech engine is available for the DJ voice");
            created.shutdown();
            return null;
        }
        engine = created;
        return engine;
    }

    private static synchronized void releaseIdle() {
        if (engine != null) {
            try {
                engine.shutdown();
            } catch (Exception error) {
                Log.w(DjSource.TAG, "Could not release the phone voice", error);
            } finally {
                engine = null;
            }
        }
    }
}
