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
import androidx.media3.exoplayer.ExoPlayer;
import com.music.spotui.audio.PlayerVolume;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import java.io.File;

final class DjVoice {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long LONGEST_MS = 45_000L;
    /** Ends a line that takes too long. */
    private static final Runnable LIMIT = () -> stopNow(true);
    private static MediaPlayer speaking;
    /** Runs once when the line ends, is skipped or is called off; null when none is due. */
    private static Runnable onEnd;
    /** Raised by every line and every stop, so that a line still waiting for a blend to end is called off. */
    private static int turn;
    /** Whether the line is spoken over a song and waits while that is paused; a sample of the voice is not. */
    private static boolean overSong;
    /** Whether the line waits for the song under it. */
    private static boolean held;
    /** Whether the short pause before the line's first word is still running. */
    private static boolean leadIn;
    private static TalkState breakState;
    private static boolean breakResume;
    /** A break whose voice became ready while the listener had paused the music; null when none waits. */
    private static Runnable waitingBreak;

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

    /** The music player's volume, or -1 without a player. */
    private static float volume() {
        ExoPlayer player = SongPlayer.INSTANCE.getExoPlayer();
        return player == null ? -1f : player.getVolume();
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
                PlayerVolume.exo(SongPlayer.INSTANCE.getExoPlayer(), value);
            }, (long) (i * (ms / (float) steps)));
        }
    }

    static void duck() {
        if (ducked) {
            return;
        }
        if (SongPlayer.INSTANCE.isCrossfadeActive()) {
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

    /** Speaks a sample of the voice, also while no music plays. [finished] runs once, however the sample ends. */
    static void play(File file, Runnable finished) {
        begin(file, finished, false);
    }

    /** Speaks a line over the song that plays, and waits while that is paused. [finished] runs once, however the line ends. */
    static void playOverSong(File file, Runnable finished) {
        begin(file, finished, true);
    }

    private static void begin(File file, Runnable finished, boolean song) {
        silence();
        onEnd = finished;
        overSong = song;
        held = song && !musicPlays();
        final int mine = turn;
        MAIN.post(() -> speak(file, mine, 0));
    }

    private static void speak(final File file, final int mine, final int attempt) {
        if (mine != turn) {
            return;
        }
        if (SongPlayer.INSTANCE.isCrossfadeActive() && attempt < 12) {
            MAIN.postDelayed(() -> speak(file, mine, attempt + 1), 400);
            return;
        }
        if (file == null || !file.isFile()) {
            finish(900);
            return;
        }
        try {
            duck();
            final MediaPlayer mp = speaker(file);
            mp.setOnCompletionListener(player -> finish(player, 1300));
            mp.setOnErrorListener((player, what, extra) -> {
                finish(player, 900);
                return true;
            });
            speaking = mp;
            leadIn = true;
            MAIN.postDelayed(() -> {
                if (speaking == mp) {
                    leadIn = false;
                    follow();
                }
            }, 380);
            if (!held) {
                MAIN.postDelayed(LIMIT, LONGEST_MS);
            }
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "voice play failed " + error);
            finish(900);
        }
    }

    /** Speaks or waits, as [held] says. */
    private static void follow() {
        try {
            if (held) {
                speaking.pause();
            } else {
                speaking.start();
            }
        } catch (RuntimeException error) {
            finish(900);
        }
    }

    /**
     * The music was started or paused: a line over a song waits with it, and Play during a break ends
     * the DJ's talk. Returns whether the line now waits or goes on.
     */
    static boolean musicChanged() {
        boolean plays = musicPlays();
        if (waitingBreak != null) {
            if (!plays) {
                return false;
            }
            MAIN.post(waitingBreak);
            waitingBreak = null;
            return true;
        }
        if (breakResume) {
            // The start of the song under a break reports "playing" too, while the player stays paused.
            ExoPlayer music = SongPlayer.INSTANCE.getExoPlayer();
            if (plays && music != null && music.getPlayWhenReady()) {
                stopNow(false);
            }
            return false;
        }
        if (!overSong || held != plays) {
            return false;
        }
        held = !plays;
        if (speaking != null) {
            MAIN.removeCallbacks(LIMIT);
            if (plays) {
                MAIN.postDelayed(LIMIT, LONGEST_MS);
            }
            // A pause takes effect at once, also during the short lead-in before the first word.
            if (!leadIn || !plays) {
                follow();
            }
        }
        return true;
    }

    /** Whether the DJ's line waits because the music is paused. */
    static boolean waits() {
        return held || waitingBreak != null;
    }

    /** Whether the music is asked to play; a song that still loads is not paused. */
    private static boolean musicPlays() {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        return state != null && state.getPlayingState().getValue() || SongPlayer.INSTANCE.playsOrWaits();
    }

    /** Ends the line of [mp], unless another one took its place. */
    private static void finish(MediaPlayer mp, long unduckMs) {
        if (speaking == mp) {
            finish(unduckMs);
        }
    }

    /** Ends the line: the music comes back to its volume within [unduckMs], and whoever asked for the line is told. */
    private static void finish(long unduckMs) {
        close();
        unduck(unduckMs);
        tellEnd();
    }

    private static void tellEnd() {
        Runnable end = onEnd;
        onEnd = null;
        if (end != null) {
            end.run();
        }
    }

    /** Lets go of the voice's player. */
    private static void close() {
        MediaPlayer mp = speaking;
        speaking = null;
        overSong = false;
        held = false;
        leadIn = false;
        waitingBreak = null;
        MAIN.removeCallbacks(LIMIT);
        if (mp != null) {
            releaseQuiet(mp);
        }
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

    /** Pauses the music, speaks, and plays the music again. [state] is told of the beginning and the end. */
    static void playBreak(File file, TalkState state) {
        silence();
        final int mine = turn;
        MAIN.post(() -> speakBreak(file, state, mine, 0));
    }

    private static void speakBreak(final File file, final TalkState state, final int mine, final int attempt) {
        if (mine != turn) {
            return;
        }
        if (SongPlayer.INSTANCE.isCrossfadeActive() && attempt < 12) {
            MAIN.postDelayed(() -> speakBreak(file, state, mine, attempt + 1), 400);
            return;
        }
        if (file == null || !file.isFile()) {
            return;
        }
        if (!musicPlays()) {
            // The break waits for Play, as a line over a song does, and does not start the music by itself.
            waitingBreak = () -> speakBreak(file, state, mine, 0);
            return;
        }
        try {
            SongPlayer.INSTANCE.pause();
            breakResume = true;
            breakState = state;
            if (state != null) {
                state.set(true);
            }
            final MediaPlayer mp = speaker(file);
            mp.setOnCompletionListener(player -> endBreak(player));
            mp.setOnErrorListener((player, what, extra) -> {
                endBreak(player);
                return true;
            });
            speaking = mp;
            MAIN.postDelayed(() -> {
                if (speaking == mp) {
                    try {
                        mp.start();
                    } catch (Throwable error) {
                        endBreak(mp);
                    }
                }
            }, 180);
            MAIN.postDelayed(LIMIT, LONGEST_MS);
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "DJ break failed " + error);
            finishBreak(true);
        }
    }

    /** Ends the break of [mp], unless another line took its place. */
    private static void endBreak(MediaPlayer mp) {
        if (speaking == mp) {
            finishBreak(true);
        }
    }

    private static void finishBreak(boolean resume) {
        close();
        TalkState state = breakState;
        boolean plays = resume && breakResume;
        breakState = null;
        breakResume = false;
        if (plays) {
            SongPlayer.INSTANCE.play();
        }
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

    private static boolean inBreak() {
        return breakState != null || breakResume;
    }

    /** Ends what is spoken before another line, which keeps the music lowered. */
    private static void silence() {
        turn++;
        if (inBreak()) {
            finishBreak(true);
        } else {
            close();
            tellEnd();
        }
    }

    static void stopNow() {
        stopNow(true);
    }

    static void stopNow(boolean resume) {
        turn++;
        if (inBreak()) {
            finishBreak(resume);
        } else {
            finish(resume ? 700 : 250);
        }
    }
}
