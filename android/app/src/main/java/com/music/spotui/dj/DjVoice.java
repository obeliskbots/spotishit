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
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;

final class DjVoice {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static MediaPlayer speaking;
    private static TalkState breakState;
    private static boolean breakResume;

    interface TalkState {
        void set(boolean on);
    }
    private static final float DUCK = 0.16f;
    private static float baseVolume = -1f;
    private static boolean ducked;
    private static int rampToken;
    private static Object enhancer;
    private DjVoice() {
    }

    /** True when the next announcement will use the on-device Supertonic voice rather than the phone's voice. */
    static boolean usesOnDeviceVoice(Context context, DjSettings settings) {
        return settings.voiceEngine() == DjSettings.ENGINE_ON_DEVICE
                && DjOfflineVoice.isAvailable(context.getApplicationContext());
    }

    /**
     * Renders an announcement to an audio file. The online Gemini voice is used when it is
     * selected and a Gemini API key is saved, and the Supertonic voice when it is selected and
     * installed. When the online voice fails or there is no connection, the Supertonic voice is
     * used if it is installed.
     * The phone's text-to-speech engine is used otherwise and as the last fallback.
     */
    static boolean render(Context context, DjSettings settings, String text, File out) {
        Context app = context.getApplicationContext();
        if (settings.voiceEngine() == DjSettings.ENGINE_ONLINE) {
            if (DjGeminiTts.render(app, settings, text, out)) {
                return true;
            }
            if (DjOfflineVoice.isAvailable(app) && DjOfflineVoice.render(app, settings, text, out)) {
                return true;
            }
        }
        if (usesOnDeviceVoice(app, settings) && DjOfflineVoice.render(app, settings, text, out)) {
            return true;
        }
        return DjPhoneVoice.render(app, settings, text, out);
    }

    private static Object player() {
        try {
            return DjReflect.stat("com.music.spotui.di.SongPlayer", "access$getPlayer$p");
        } catch (Throwable error) {
            return null;
        }
    }

    private static float volume() {
        Object p = player();
        Object v = p == null ? null : DjReflect.quiet(p, "getVolume");
        return v instanceof Float ? (Float) v : -1f;
    }

    private static void ramp(final float from, final float to, final long ms, final boolean easeIn) {
        final int token = ++rampToken;
        final int steps = Math.max(4, (int) (ms / 30));
        for (int i = 1; i <= steps; i++) {
            final float x = i / (float) steps;
            final float shaped = easeIn ? (float) Math.sin(x * Math.PI / 2) : (float) (1 - Math.cos(x * Math.PI / 2));
            final float value = from + (to - from) * shaped;
            MAIN.postDelayed(() -> {
                if (token != rampToken) {
                    return;
                }
                Object p = player();
                if (p != null) {
                    DjReflect.quiet(p, "setVolume", value);
                }
            }, (long) (i * (ms / (float) steps)));
        }
    }

    static void duck() {
        if (ducked) {
            return;
        }
        if (Boolean.TRUE.equals(DjReflect.quiet(DjReflect.owner("com.music.spotui.di.SongPlayer"), "isCrossfadeActive"))) {
            return;
        }
        float v = volume();
        if (v <= 0.02f) {
            return;
        }
        baseVolume = v;
        ducked = true;
        ramp(v, v * DUCK, 420, false);
    }

    static void unduck(long ms) {
        if (!ducked) {
            return;
        }
        ducked = false;
        float target = baseVolume;
        baseVolume = -1f;
        float now = volume();
        if (target <= 0 || now < 0) {
            return;
        }
        ramp(now, target, ms, true);
    }

    static void play(final File file, final Runnable finished) {
        play(file, finished, 0);
    }

    private static void play(final File file, final Runnable finished, final int attempt) {
        MAIN.post(() -> {
            Object fading = DjReflect.quiet(DjReflect.owner("com.music.spotui.di.SongPlayer"), "isCrossfadeActive");
            if (Boolean.TRUE.equals(fading) && attempt < 12) {
                MAIN.postDelayed(() -> play(file, finished, attempt + 1), 400);
                return;
            }
            silence();
            if (file == null || !file.isFile()) {
                unduck(900);
                if (finished != null) {
                    finished.run();
                }
                return;
            }
            try {
                duck();
                final MediaPlayer mp = speaker(file);
                mp.setOnCompletionListener(player -> {
                    release(player);
                    unduck(1300);
                    if (finished != null) {
                        finished.run();
                    }
                });
                mp.setOnErrorListener((player, what, extra) -> {
                    release(player);
                    unduck(900);
                    if (finished != null) {
                        finished.run();
                    }
                    return true;
                });
                speaking = mp;
                MAIN.postDelayed(() -> {
                    if (speaking == mp) {
                        try {
                            mp.start();
                        } catch (Throwable error) {
                            release(mp);
                            unduck(900);
                            if (finished != null) {
                                finished.run();
                            }
                        }
                    }
                }, 380);
                MAIN.postDelayed(() -> {
                    if (speaking == mp) {
                        stopNow(true);
                    }
                }, 45000);
            } catch (Throwable error) {
                Log.w(DjSource.TAG, "voice play failed " + error);
                unduck(900);
                if (finished != null) {
                    finished.run();
                }
            }
        });
    }

    private static MediaPlayer speaker(File file) throws Exception {
        MediaPlayer mp = new MediaPlayer();
        try {
            mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(file.getPath());
            mp.prepare();
            mp.setVolume(1f, 1f);
        } catch (Exception error) {
            // A file that cannot be prepared would otherwise leave the player's native decoder open.
            mp.release();
            throw error;
        }
        try {
            android.media.audiofx.LoudnessEnhancer boost = new android.media.audiofx.LoudnessEnhancer(mp.getAudioSessionId());
            boost.setTargetGain(650);
            boost.setEnabled(true);
            enhancer = boost;
        } catch (Throwable ignored) {
            enhancer = null;
        }
        return mp;
    }

    static void playBreak(final File file, final TalkState state) {
        playBreak(file, state, 0);
    }

    private static void playBreak(final File file, final TalkState state, final int attempt) {
        MAIN.post(() -> {
            Object owner = DjReflect.owner("com.music.spotui.di.SongPlayer");
            Object fading = DjReflect.quiet(owner, "isCrossfadeActive");
            if (Boolean.TRUE.equals(fading) && attempt < 12) {
                MAIN.postDelayed(() -> playBreak(file, state, attempt + 1), 400);
                return;
            }
            silence();
            if (file == null || !file.isFile()) {
                return;
            }
            try {
                DjReflect.quiet(owner, "pause");
                breakResume = true;
                breakState = state;
                if (state != null) {
                    state.set(true);
                }
                final MediaPlayer mp = speaker(file);
                mp.setOnCompletionListener(player -> endBreak(player, true));
                mp.setOnErrorListener((player, what, extra) -> {
                    endBreak(player, true);
                    return true;
                });
                speaking = mp;
                MAIN.postDelayed(() -> {
                    if (speaking == mp) {
                        try {
                            mp.start();
                        } catch (Throwable error) {
                            endBreak(mp, true);
                        }
                    }
                }, 180);
                MAIN.postDelayed(() -> {
                    if (speaking == mp) {
                        endBreak(mp, true);
                    }
                }, 45000);
            } catch (Throwable error) {
                Log.w(DjSource.TAG, "DJ break failed " + error);
                finishBreak(true);
            }
        });
    }

    private static void endBreak(MediaPlayer mp, boolean resume) {
        if (speaking == mp) {
            speaking = null;
        }
        releaseQuiet(mp);
        finishBreak(resume);
    }

    private static void finishBreak(boolean resume) {
        TalkState state = breakState;
        boolean wasBreak = state != null || breakResume;
        breakState = null;
        if (wasBreak && resume && breakResume) {
            DjReflect.quiet(DjReflect.owner("com.music.spotui.di.SongPlayer"), "play");
        }
        breakResume = false;
        if (state != null) {
            state.set(false);
        }
    }

    private static void releaseQuiet(MediaPlayer mp) {
        try {
            mp.release();
        } catch (Throwable ignored) {
        }
        Object boost = enhancer;
        enhancer = null;
        if (boost instanceof android.media.audiofx.AudioEffect) {
            try {
                ((android.media.audiofx.AudioEffect) boost).release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void release(MediaPlayer mp) {
        if (speaking == mp) {
            speaking = null;
        }
        releaseQuiet(mp);
    }

    private static void silence() {
        MediaPlayer mp = speaking;
        if (mp == null) {
            return;
        }
        try {
            mp.stop();
        } catch (Throwable ignored) {
        }
        if (breakState != null || breakResume) {
            endBreak(mp, true);
        } else {
            release(mp);
        }
    }

    static void stopNow() {
        stopNow(true);
    }

    static void stopNow(boolean resume) {
        MediaPlayer mp = speaking;
        if (mp != null) {
            try {
                mp.stop();
            } catch (Throwable ignored) {
            }
            if (breakState != null || breakResume) {
                endBreak(mp, resume);
            } else {
                release(mp);
                unduck(resume ? 700 : 250);
            }
        } else if (breakState != null || breakResume) {
            finishBreak(resume);
        } else {
            unduck(resume ? 700 : 250);
        }
    }
}
