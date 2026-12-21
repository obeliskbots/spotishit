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

import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.AudioProcessorChain;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

/** Manages playback audio processing settings. */
public final class SoundFx {
    static final int[] BANDS = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    static final String[] BAND_NAMES = {"31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"};
    static final String[] PRESETS = {"Flat", "Bass boost", "Bass reducer", "Treble boost", "Treble reducer", "Vocal", "Rock", "Pop", "Hip-hop", "Electronic", "Acoustic", "Classical", "Jazz", "Loudness", "Late night", "Small speakers"};
    static final float[][] PRESET_BANDS = {
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {2.5f, 5.5f, 4.5f, 1, -1, -0.5f, 0, 0, 0.5f, 0.5f},
        {-6, -5, -4, -2, -0.5f, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0.5f, 2, 3.5f, 5, 6},
        {0, 0, 0, 0, 0, -0.5f, -2, -3.5f, -5, -6},
        {-2, -2, -1, 0.5f, 2.5f, 3.5f, 3.5f, 2, 0.5f, -1},
        {4.5f, 3.5f, 2, 0, -1, -0.5f, 1, 2.5f, 3.5f, 4},
        {-1, 0, 1.5f, 3, 3.5f, 2.5f, 1, 0, 0.5f, 1},
        {5, 4.5f, 3, 1, -0.5f, -0.5f, 0.5f, 0.5f, 1.5f, 2},
        {4.5f, 4, 2, 0, -1.5f, 0, 0.5f, 2, 3.5f, 4.5f},
        {3, 2.5f, 1.5f, 0.5f, 1, 1, 2, 2.5f, 2.5f, 1.5f},
        {3.5f, 3, 2, 1, -0.5f, -0.5f, 0, 1.5f, 2.5f, 3},
        {3, 2, 1, 1.5f, -1, -1, 0, 1, 2, 3},
        {5, 4, 2, 0, -1, -1, 0, 1.5f, 3.5f, 4.5f},
        {-3, -2, -1, 0, 1, 1.5f, 1, 0, -1.5f, -2.5f},
        {-4, -2, 1.5f, 3, 2.5f, 1.5f, 1, 1.5f, 2, 1}
    };
    /** The built-in preset that also turns on {@link BassBoost} through the Bass boost slider. */
    static final String BASS_PRESET = "Bass boost";
    /** The Bass boost slider value the {@link #BASS_PRESET} preset sets, in dB. */
    static final float PRESET_BASS_DB = 12f;
    /** Values the preset set in earlier versions; leaving the preset at one of them also turns the slider off. */
    static final float[] OLD_PRESET_BASS_DB = {6f, 8f};

    /**
     * The Bass boost slider value after the preset changes from [from] to [to], when the slider was
     * at [bass]. The Bass boost preset raises the slider to {@link #PRESET_BASS_DB}; leaving that
     * preset puts the slider back to off only when it is still at the value the preset set, so a
     * boost the listener chose stays.
     */
    static float bassForPreset(String from, String to, float bass) {
        if (BASS_PRESET.equals(to)) return Math.max(bass, PRESET_BASS_DB);
        if (BASS_PRESET.equals(from)) {
            if (Math.abs(bass - PRESET_BASS_DB) < 0.01f) return 0f;
            for (float old : OLD_PRESET_BASS_DB) if (Math.abs(bass - old) < 0.01f) return 0f;
        }
        return bass;
    }
    static final String[] PRESET_HINTS = {"Untouched sound", "More low end", "Less boom", "More sparkle", "Softer highs", "Clearer voices", "Punchy and bright", "Bright mids", "Deep bass, crisp hats", "Big lows and highs", "Warm and natural", "Wide and airy", "Smooth and round", "Full sound at low volume", "Gentle, no harsh peaks", "Fuller on phone speakers"};
    static final String[] LOUDNESS = {"Quiet", "Normal", "Loud"};
    static final float[] TARGETS = {-19f, -14f, -11f};
    static final int SPEAKER = 0, WIRED = 1, BLUETOOTH = 2, USB = 3, CAR = 4, OTHER = 5;
    static final int REVERB = 0, ROOM = 1, COMPRESS = 2, WIDTH = 3, CROSSFEED = 4, PAN = 5, LOWPASS = 6, HIGHPASS = 7, VOCAL = 8, BASS = 9, DRIVE = 10, SPEED = 11, SEMITONES = 12, LINKED = 13,
            /** Reverb pre-delay in milliseconds, damping and width (0 = automatic); see {@link Reverb}. */
            PREDELAY = 14, DAMPING = 15, REVERB_WIDTH = 16, FX_SIZE = 17;
    static final String[] SCENES = {"Slowed + reverb", "Nightcore", "Night mode", "8D audio", "Sped up", "Concert hall", "Bass boosted", "Wide stereo", "Karaoke", "Lo-fi", "Vaporwave", "Daycore", "Studio room", "Speakers in a room", "Underwater", "Old radio", "Next room", "Cinema", "Clear voice", "Chipmunk", "Deep voice", "Cathedral", "Warm tape", "Mono AM"};
    static final String[] SCENE_HINTS = {"Slower, deeper and dreamy", "Faster and higher", "Quiet parts louder, loud parts softer", "Music circles around your head", "A little faster and brighter", "Big live space", "Heavy low end with punch", "Opens up the left and right", "Turns down centred vocals", "Soft, warm and relaxed", "Slow, hazy and nostalgic", "Slow and deep, no echo", "A small, tight room", "Headphones sound like speakers", "Muffled, like under water", "Thin and crunchy", "Like a party through the wall", "Wide with deep bass", "Tighter speech and vocals", "High, squeaky voices", "Low, heavy voices", "Huge, long echo", "Soft highs, gentle crunch", "Narrow, vintage sound"};
    static final float[][] SCENE_VALUES = {
        {0.34f, 0.8f, 0, 0, 0, 0, 9000, 0, 0, 0, 0, 0.85f, 0, 1},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.25f, 0, 1},
        {0, 0, 1f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0.16f, 0.5f, 0, 0, 0, 0.11f, 0, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.15f, 0, 1},
        {0.4f, 0.9f, 0, 0.3f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 18f, 0, 0, 0, 0},
        {0, 0, 0, 0.7f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0.9f, 0, 0, 0, 0, 0},
        {0.1f, 0.4f, 0.3f, -0.2f, 0, 0, 3800, 120, 0, 2f, 0.3f, 0.95f, 0, 1},
        {0.3f, 0.75f, 0, 0.2f, 0, 0, 6000, 0, 0, 2f, 0.1f, 0.8f, 0, 1},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0.8f, 0, 1},
        {0.14f, 0.25f, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0.06f, 0.3f, 0, 0, 0.6f, 0, 0, 0, 0, 0, 0, 0, 0, 0},
        {0.22f, 0.6f, 0, 0, 0, 0, 600, 0, 0, 3f, 0, 0, 0, 0},
        {0, 0, 0.5f, -1f, 0, 0, 3200, 400, 0, 0, 0.4f, 0, 0, 0},
        {0.25f, 0.5f, 0, -0.4f, 0, 0, 900, 0, 0, 5f, 0, 0, 0, 0},
        {0.2f, 0.7f, 0.3f, 0.4f, 0, 0, 0, 0, 0, 4f, 0, 0, 0, 0},
        {0, 0, 0.6f, 0, 0, 0, 0, 120, 0, 0, 0, 0, 0, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 5, 0},
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -4, 0},
        {0.55f, 1f, 0, 0.2f, 0, 0, 7000, 0, 0, 0, 0, 0, 0, 0},
        {0, 0, 0.25f, 0, 0, 0, 7500, 40, 0, 2f, 0.22f, 0, 0, 0},
        {0, 0, 0.4f, -1f, 0, 0, 4500, 250, 0, 0, 0.15f, 0, 0, 0}
    };

    static {
        // Scenes are written with the first fourteen values; the reverb values after them are 0 (automatic).
        for (int i = 0; i < SCENE_VALUES.length; i++) SCENE_VALUES[i] = java.util.Arrays.copyOf(SCENE_VALUES[i], FX_SIZE);
    }

    static final class Fx {
        static final Fx OFF = new Fx(new float[FX_SIZE]);
        final float[] v;
        Fx(float[] values) { v = java.util.Arrays.copyOf(values, FX_SIZE); }
        boolean speed() { return v[SPEED] > 0 || v[SEMITONES] != 0; }
        boolean sound() { for (int i = 0; i < SPEED; i++) if (v[i] != 0 && i != ROOM) return true; return false; }
    }

    /** The effect playing now: the one saved for the current song, playlist or all songs. */
    static volatile Fx fx = Fx.OFF;
    /** The effect saved for all songs (Settings > Sound effects, or "All music" in Now Playing). */
    static volatile Fx globalFx = Fx.OFF;
    private static final Map<String, Fx> SCOPED_FX = new java.util.concurrent.ConcurrentHashMap<>();
    static volatile double master = 1;
    static volatile int revision;

    static final class Config {
        final boolean eq, mono;
        final float[] bands;
        final float preamp, bass, balance, target;
        final int level;
        Config(boolean eq, float[] bands, float preamp, float bass, boolean mono, float balance, int level, float target) {
            this.eq = eq; this.bands = bands.clone(); this.preamp = preamp; this.bass = bass; this.mono = mono;
            this.balance = balance; this.level = level; this.target = target;
        }
    }

    static final class Tag {
        final String track, album;
        Tag(String track, String album) { this.track = track; this.album = album; }
        boolean same(Tag other) { return other != null && eq(track, other.track) && eq(album, other.album); }
        private static boolean eq(String a, String b) { return a == null ? b == null : a.equals(b); }
    }

    static final class Profile {
        boolean on;
        String preset = "Flat";
        float[] bands = new float[BANDS.length];
        float preamp, bass;
        JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                o.put("on", on); o.put("preset", preset); o.put("pre", (double) preamp); o.put("bass", (double) bass);
                JSONArray a = new JSONArray(); for (float b : bands) a.put((double) b); o.put("bands", a);
            } catch (Exception ignored) { }
            return o;
        }
        static Profile parse(String text) {
            Profile p = new Profile();
            if (text == null) return p;
            try {
                JSONObject o = new JSONObject(text);
                p.on = o.optBoolean("on"); p.preset = o.optString("preset", "Flat");
                p.preamp = (float) o.optDouble("pre", 0); p.bass = (float) o.optDouble("bass", 0);
                JSONArray a = o.optJSONArray("bands");
                if (a != null) for (int i = 0; i < Math.min(a.length(), p.bands.length); i++) p.bands[i] = clampBand((float) a.optDouble(i, 0));
            } catch (Exception ignored) { }
            return p;
        }
        Profile copy() { return parse(json().toString()); }
    }

    static final class Route {
        final String key, name;
        final int kind;
        Route(String key, String name, int kind) { this.key = key; this.name = name; this.kind = kind; }
    }

    static final class Now {
        String track, title = "", artist = "", album = "", context, contextKind;
    }

    static volatile Config config = new Config(false, new float[BANDS.length], 0, 0, false, 0, 0, -14f);
    static volatile int curveMode;
    static volatile boolean trim;
    private static volatile Context app;
    private static volatile boolean loaded;
    private static volatile Route route = new Route("speaker", "Phone speaker", SPEAKER);
    private static Handler main;
    private static final WeakHashMap<Object, SoundProcessor> PLAYERS = new WeakHashMap<>();
    private static final WeakHashMap<ExoPlayer, Tag> PLAYER_TAGS = new WeakHashMap<>();
    /**
     * Speed factor of each player for tempo match during a transition (see
     * com.music.spotui.automix.Transitions). It multiplies the speed chosen in the sound settings
     * and is 1 for players that are not listed.
     */
    private static final WeakHashMap<ExoPlayer, Float> TEMPO = new WeakHashMap<>();
    private static SoundProcessor pending;
    private static PlaybackStart.DirectPcmTap pendingTap;
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Runnable TICK = SoundFx::tick;
    private static final Runnable REROUTE = SoundFx::reroute;
    private static boolean ticking, callback;

    private SoundFx() { }

    private static synchronized Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    public static void init(Context c) {
        if (c == null) return;
        app = c.getApplicationContext();
        main().post(() -> { ensure(); start(); });
    }

    /** The sound processor attached to [player], or null; typed as Object outside this package. */
    public static Object processorFor(Object player) {
        synchronized (PLAYERS) { return PLAYERS.get(player); }
    }

    /** The application context SoundFx was started with, or null before playback set it up. */
    public static Context appContext() { return context(); }

    static Context context() {
        Context c = app;
        if (c != null) return c;
        try { c = (Context) staticField("appCtx"); } catch (Throwable ignored) { }
        if (c != null) app = c.getApplicationContext();
        return app;
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("spotishit_sound", 0); }
    static SharedPreferences loudPrefs(Context c) { return c.getSharedPreferences("spotishit_sound_loudness", 0); }
    static SharedPreferences prefs() { Context c = context(); return c == null ? null : prefs(c); }

    public static AudioProcessorChain chain(AudioProcessor filter, AudioProcessor visualizer) {
        try {
            PlaybackStart.DirectPcmTap pcmTap = new PlaybackStart.DirectPcmTap();
            SoundProcessor sound = new SoundProcessor();
            synchronized (PLAYERS) {
                pending = sound;
                pendingTap = pcmTap;
            }
            SilenceSkippingAudioProcessor silence = new SilenceSkippingAudioProcessor(1000000L, 0f, 250000L, 0, (short) 48);
            // The bit-perfect widening step comes after the speed step, which accepts 16-bit
            // samples only; it is inactive unless a wider bit-perfect USB mixer is in use.
            return new com.music.spotui.audio.ChainWithLastStep(
                    new DefaultAudioSink.DefaultAudioProcessorChain(new AudioProcessor[] {pcmTap, sound, filter, visualizer}, silence, new SonicAudioProcessor()),
                    new com.music.spotui.audio.BitPerfectWidener());
        } catch (Throwable error) {
            return new DefaultAudioSink.DefaultAudioProcessorChain(filter, visualizer);
        }
    }

    public static void attach(ExoPlayer player) {
        if (player == null) return;
        PlaybackStart.DirectPcmTap tap;
        synchronized (PLAYERS) {
            if (pending != null) PLAYERS.put(player, pending);
            pending = null;
            tap = pendingTap;
            pendingTap = null;
        }
        if (tap != null) PlaybackStart.DirectPcmTap.attach(player, tap);
        main().post(() -> {
            ensure(); start(); tick();
            // The tick runs slowly while nothing plays; starting playback or changing the song
            // applies speed, pitch and trims at once.
            try {
                player.addListener(new androidx.media3.common.Player.Listener() {
                    @Override public void onIsPlayingChanged(boolean isPlaying) {
                        if (isPlaying) {
                            poke();
                            CrossfadeStart.watch();
                        }
                    }
                    @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                        if (playWhenReady) {
                            poke();
                            CrossfadeStart.watch();
                        }
                    }
                    @Override public void onPlaybackStateChanged(int playbackState) {
                        if (playbackState == androidx.media3.common.Player.STATE_READY) {
                            poke();
                            CrossfadeStart.watch();
                        }
                    }
                    @Override public void onMediaItemTransition(androidx.media3.common.MediaItem item, int reason) {
                        poke();
                        CrossfadeStart.watch();
                    }
                });
            } catch (Throwable ignored) { }
        });
    }

    static void poke() { try { main().removeCallbacks(TICK); main().post(TICK); } catch (Throwable ignored) { } }

    /** Applies a track's speed and pitch before its audio starts on this player. */
    public static void prepareTrack(Context context, ExoPlayer player, Object song) {
        Tag tag = tagOf(song);
        Object state = com.music.spotui.di.SongPlayer.INSTANCE.currentState();
        String ctxKey = contextKey(state);
        Fx trackFx = fxFor(context, tag == null ? null : tag.track, ctxKey);
        synchronized (PLAYERS) {
            PLAYER_TAGS.put(player, tag);
            SoundProcessor processor = PLAYERS.get(player);
            if (processor != null && tag != null) processor.tag(tag);
            // This player's processor uses its own song's effect, so preparing a crossfade
            // standby does not change the effect of the song that is still playing.
            if (processor != null) processor.fx(trackFx);
            // The same holds for an equalizer saved for one song.
            if (processor != null) processor.config(songConfig(context, tag == null ? null : tag.track));
        }
        fx = trackFx;
        float[] speed = speedFor(context, tag == null ? null : tag.track, ctxKey);
        apply(player, speed[0], speed[1], trim);
        // A new track on this player is evaluated for hardware offload again.
        com.music.spotui.di.SongPlayer.releaseSeekOffloadHold(player);
        com.music.spotui.di.SongPlayer.applyAudioOffloadForPlayer(context, player);
        poke();
    }

    /**
     * Returns true when any SoundFx DSP, loudness normalization, per-track gain, sleep fade, or
     * silence skipping requires decoded PCM samples for [player].
     */
    public static boolean isProcessingActive(Context c, ExoPlayer player) {
        // Karaoke changes the decoded samples of the player it is on.
        if (com.music.spotui.karaoke.Karaoke.active()) return true;
        Config cfg = config;
        if (cfg != null) {
            if (cfg.mono || Math.abs(cfg.balance) > 0.001f || cfg.level != 0) return true;
            if (cfg.eq) {
                if (Math.abs(cfg.preamp) >= 0.05f || Math.abs(cfg.bass) >= 0.05f) return true;
                for (float band : cfg.bands) {
                    if (Math.abs(band) >= 0.05f) return true;
                }
            }
        }
        Tag tag = null;
        if (player != null) {
            synchronized (PLAYERS) {
                tag = PLAYER_TAGS.get(player);
            }
        }
        // An equalizer saved for this player's song shapes its decoded audio as well.
        if (tag != null && c != null && songConfig(c, tag.track) != null) return true;
        // The effect is resolved for the song this player plays. The shared value follows the
        // queue's current song, which during and right after a crossfade can still be the
        // outgoing one, so a song with its own saved effect could otherwise be given offload.
        Fx activeFx = tag != null && c != null
                ? fxFor(c, tag.track, contextKey(com.music.spotui.di.SongPlayer.INSTANCE.currentState()))
                : fx;
        if (activeFx != null && (activeFx.sound() || activeFx.speed())) return true;
        if (master < 0.999) return true;
        if (trim) return true;
        // Automix measures each song from its decoded samples.
        if (com.music.spotui.automix.Automix.needsPcm()) return true;
        if (tag != null && Math.abs(trackGainDb(tag.track)) >= 0.05f) return true;
        return false;
    }

    private static void start() {
        if (!ticking) { ticking = true; main().post(TICK); }
        listenRoutes();
    }

    private static void ensure() {
        if (loaded) return;
        Context c = context();
        if (c == null) return;
        loaded = true;
        route = detect(c);
        reload(c);
    }

    /** Reflective lookups resolved once; the periodic tick reads the player state every half second. */
    private static final java.util.concurrent.ConcurrentHashMap<String, Field> FIELDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.ConcurrentHashMap<String, Method>> METHODS = new java.util.concurrent.ConcurrentHashMap<>();

    static Object staticField(String name) throws Exception {
        Field field = FIELDS.get(name);
        if (field == null) {
            field = Class.forName("com.music.spotui.di.SongPlayer").getDeclaredField(name);
            field.setAccessible(true);
            FIELDS.put(name, field);
        }
        return field.get(null);
    }

    static Object call(Object target, String name) throws Exception {
        Class<?> owner = target.getClass();
        java.util.concurrent.ConcurrentHashMap<String, Method> known = METHODS.get(owner);
        if (known == null) {
            known = new java.util.concurrent.ConcurrentHashMap<>();
            java.util.concurrent.ConcurrentHashMap<String, Method> raced = METHODS.putIfAbsent(owner, known);
            if (raced != null) known = raced;
        }
        Method cached = known.get(name);
        if (cached != null) return cached.invoke(target);
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterTypes().length == 0) { method.setAccessible(true); known.put(name, method); return method.invoke(target); }
            }
        }
        for (Method method : owner.getMethods()) if (method.getName().equals(name) && method.getParameterTypes().length == 0) { known.put(name, method); return method.invoke(target); }
        throw new NoSuchMethodException(name);
    }

    static Object value(Object state) throws Exception { return state == null ? null : call(state, "getValue"); }

    static String text(Object target, String name) {
        try { Object v = call(target, name); return v == null ? "" : String.valueOf(v); } catch (Throwable e) { return ""; }
    }

    static Object song(Object state, int offset) {
        try {
            List<?> queue = (List<?>) value(call(state, "getQueue"));
            if (queue == null || queue.isEmpty()) return null;
            Object idValue = value(call(state, "getSongId"));
            long id = idValue instanceof Number ? ((Number) idValue).longValue() : Long.MIN_VALUE;
            int index = -1;
            try { Object i = value(call(state, "getSongIndex")); if (i instanceof Number) index = ((Number) i).intValue(); } catch (Throwable ignored) { }
            if (index < 0 || index >= queue.size() || number(queue.get(index), "getId") != id) {
                // The index from the last full search is checked first, so a long queue is searched
                // only when the current song moved.
                int last = lastIndex;
                if (queue == lastQueue && lastId == id && last >= 0 && last < queue.size() && number(queue.get(last), "getId") == id) {
                    index = last;
                } else {
                    index = -1;
                    for (int i = 0; i < queue.size(); i++) if (number(queue.get(i), "getId") == id) { index = i; break; }
                }
            }
            lastQueue = queue; lastId = id; lastIndex = index;
            int target = index + offset;
            return index < 0 || target < 0 || target >= queue.size() ? null : queue.get(target);
        } catch (Throwable error) { return null; }
    }

    private static volatile List<?> lastQueue;
    private static volatile long lastId = Long.MIN_VALUE;
    private static volatile int lastIndex = -1;

    private static long number(Object target, String name) {
        try { Object v = call(target, name); return v instanceof Number ? ((Number) v).longValue() : Long.MIN_VALUE + 1; } catch (Throwable e) { return Long.MIN_VALUE + 1; }
    }

    static String lead(String singer) {
        if (singer == null) return "";
        String s = singer.trim();
        for (String split : new String[] {",", " & ", " feat", " ft.", " x ", ";"}) {
            int at = s.toLowerCase(Locale.ROOT).indexOf(split);
            if (at > 0) s = s.substring(0, at);
        }
        return s.trim();
    }

    static String trackKey(String id, String title, String singer) {
        if (id != null && !id.trim().isEmpty() && !"null".equals(id)) return id.trim();
        if (title == null || title.trim().isEmpty()) return null;
        return "x:" + title.trim().toLowerCase(Locale.ROOT) + "|" + lead(singer).toLowerCase(Locale.ROOT);
    }

    static String albumKey(String album, String singer) {
        if (album == null || album.trim().isEmpty() || "null".equals(album)) return null;
        return album.trim().toLowerCase(Locale.ROOT) + "|" + lead(singer).toLowerCase(Locale.ROOT);
    }

    /** Key under which Automix keeps what it learns about [song]; the same key the sound processor confirms. */
    public static String automixKey(Object song) {
        Tag tag = tagOf(song);
        return tag == null ? null : tag.track;
    }

    /** The Automix meter of [player]'s sound processor, or null when the player has none. */
    public static com.music.spotui.automix.AutomixMeter meterOf(ExoPlayer player) {
        synchronized (PLAYERS) {
            SoundProcessor processor = PLAYERS.get(player);
            return processor == null ? null : processor.meter;
        }
    }

    static Tag tagOf(Object song) {
        if (song == null) return null;
        String singer = text(song, "getSinger");
        // Podcast episodes are keyed by their episode id, which keeps their speed apart from music.
        // A free audiobook is keyed by its recording, so one speed holds for the whole book.
        String url = text(song, "getUrl");
        String book = com.music.spotui.audiobook.FreeAudiobooks.bookKey(url);
        String track = book != null ? book : url.startsWith(EPISODE) ? url : trackKey(text(song, "getSpotifyTrackId"), text(song, "getTitle"), singer);
        return track == null ? null : new Tag(track, albumKey(text(song, "getAlbum"), singer));
    }

    static String contextKey(Object state) {
        try {
            Object context = value(call(state, "getSpotifyPlaybackContext"));
            if (context == null) return null;
            String kind = text(context, "getKind"), id = text(context, "getId");
            if (kind.isEmpty() || "null".equals(kind) || "search".equals(kind)) return null;
            return kind + ":" + id;
        } catch (Throwable error) { return null; }
    }

    static String contextLabel(String key) {
        if (key == null) return null;
        if (key.startsWith("collection:")) return "Liked Songs";
        if (key.startsWith("playlist:")) return "This playlist";
        if (key.startsWith("album:")) return "This album";
        if (key.startsWith("artist:")) return "This artist";
        return null;
    }

    static Now now() {
        Now now = new Now();
        try {
            Object state = staticField("boundState");
            Object song = state == null ? null : song(state, 0);
            if (song != null) {
                now.title = text(song, "getTitle"); now.artist = text(song, "getSinger"); now.album = text(song, "getAlbum");
                Tag tag = tagOf(song); now.track = tag == null ? null : tag.track;
            }
            if (state != null) { now.context = contextKey(state); now.contextKind = contextLabel(now.context); }
        } catch (Throwable ignored) { }
        return now;
    }

    private static void tick() {
        main().removeCallbacks(TICK);
        long delay = -1L;
        try {
            Context c = context();
            if (c == null) { return; }
            ensure();
            Object main = staticField("player"), second = staticField("secondaryPlayer"), state = staticField("boundState");
            try { Tune.tick(c, state); } catch (Throwable ignored) { }
            List<Object> players = new ArrayList<>();
            List<SoundProcessor> processors = new ArrayList<>();
            synchronized (PLAYERS) { for (Map.Entry<Object, SoundProcessor> e : PLAYERS.entrySet()) { players.add(e.getKey()); processors.add(e.getValue()); } }
            boolean anyPlaying = (main instanceof ExoPlayer && ((ExoPlayer) main).isPlaying())
                    || (second instanceof ExoPlayer && ((ExoPlayer) second).isPlaying());
            if (!players.isEmpty()) {
                Object current = state == null ? null : song(state, 0), next = state == null ? null : song(state, 1);
                Tag now = tagOf(current), upcoming = tagOf(next);
                String context = state == null ? null : contextKey(state);
                fx = fxFor(c, now == null ? null : now.track, context);
                for (int i = 0; i < players.size(); i++) {
                    Object player = players.get(i);
                    boolean isMain = player == main, isSecond = player == second && player != main;
                    if (!isMain && !isSecond) continue;
                    Tag tag;
                    synchronized (PLAYERS) { tag = PLAYER_TAGS.getOrDefault(player, isSecond ? upcoming : now); }
                    if (tag != null) processors.get(i).tag(tag);
                    processors.get(i).fx(fxFor(c, tag == null ? null : tag.track, context));
                    float[] speed = speedFor(c, tag == null ? null : tag.track, context);
                    apply((ExoPlayer) player, speed[0], speed[1], trim);
                }
            }
            // Schedule the next tick only when an active sleep timer or per-track trim requires
            // periodic position checks. All other updates (playback start, track transitions,
            // route changes via AudioDeviceCallback, and settings edits) call poke() directly.
            delay = Tune.nextTickDelayMs(c, state, anyPlaying);
        } catch (Throwable ignored) {
        } finally {
            if (delay > 0L) main().postDelayed(TICK, delay);
        }
    }

    /**
     * Sets the tempo match factor of [player] (1 restores its own speed) and applies it at once.
     * Main thread.
     */
    public static void tempo(ExoPlayer player, float factor) {
        if (player == null) return;
        float value = Math.max(0.5f, Math.min(2f, factor));
        synchronized (TEMPO) {
            if (Math.abs(value - 1f) < 0.0005f) TEMPO.remove(player); else TEMPO.put(player, value);
        }
        Context c = context();
        if (c == null) return;
        ensure();
        Tag tag;
        synchronized (PLAYERS) { tag = PLAYER_TAGS.get(player); }
        Object state = null;
        try { state = staticField("boundState"); } catch (Throwable ignored) { }
        float[] speed = speedFor(c, tag == null ? null : tag.track, state == null ? null : contextKey(state));
        apply(player, speed[0], speed[1], trim);
    }

    /** The tempo match factor of [player], 1 when none is set. */
    public static float tempoOf(ExoPlayer player) {
        synchronized (TEMPO) {
            Float value = player == null ? null : TEMPO.get(player);
            return value == null ? 1f : value;
        }
    }

    private static void apply(ExoPlayer player, float chosenSpeed, float pitch, boolean skip) {
        // Tempo match changes the speed only; the pitch stays where the sound settings put it.
        float speed = chosenSpeed * tempoOf(player);
        Runnable run = () -> {
            try {
                PlaybackParameters current = player.getPlaybackParameters();
                boolean changed = false;
                if (current == null || Math.abs(current.speed - speed) > 0.001f || Math.abs(current.pitch - pitch) > 0.001f) {
                    player.setPlaybackParameters(new PlaybackParameters(speed, pitch));
                    changed = true;
                }
                if (player.getSkipSilenceEnabled() != skip) {
                    player.setSkipSilenceEnabled(skip);
                    changed = true;
                }
                if (changed) {
                    Context c = context();
                    if (c != null) com.music.spotui.di.SongPlayer.applyAudioOffloadForPlayer(c, player);
                }
            } catch (Throwable ignored) { }
        };
        try {
            Looper looper = player.getApplicationLooper();
            if (looper == null || looper == Looper.myLooper()) run.run(); else new Handler(looper).post(run);
        } catch (Throwable ignored) { }
    }

    private static void listenRoutes() {
        if (callback) return;
        Context c = context();
        if (c == null) return;
        try {
            AudioManager manager = c.getSystemService(AudioManager.class);
            manager.registerAudioDeviceCallback(new AudioDeviceCallback() {
                public void onAudioDevicesAdded(AudioDeviceInfo[] added) { main().removeCallbacks(REROUTE); main().postDelayed(REROUTE, 600); }
                public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { main().removeCallbacks(REROUTE); main().postDelayed(REROUTE, 600); }
            }, main());
            callback = true;
        } catch (Throwable ignored) { }
    }

    static void reroute() {
        Context c = context();
        if (c == null) return;
        Route next = detect(c);
        if (next.key.equals(route.key)) return;
        route = next;
        reload(c);
        for (Runnable r : LISTENERS) { try { r.run(); } catch (Throwable ignored) { } }
    }

    static Route route() { return route; }

    static Route detect(Context c) {
        try {
            UiModeManager ui = c.getSystemService(UiModeManager.class);
            if (ui != null && ui.getCurrentModeType() == Configuration.UI_MODE_TYPE_CAR) return new Route("car", "Car (Android Auto)", CAR);
        } catch (Throwable ignored) { }
        try {
            AudioManager manager = c.getSystemService(AudioManager.class);
            AudioDeviceInfo device = null;
            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    List<AudioDeviceInfo> list = manager.getAudioDevicesForAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
                    if (list != null && !list.isEmpty()) device = list.get(0);
                } catch (Throwable ignored) { }
            }
            if (device == null) {
                int best = -1;
                for (AudioDeviceInfo d : manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    int rank = rank(kind(d.getType()));
                    if (rank > best) { best = rank; device = d; }
                }
            }
            if (device == null) return new Route("speaker", "Phone speaker", SPEAKER);
            return routeOf(kind(device.getType()), String.valueOf(device.getProductName()));
        } catch (Throwable error) { return new Route("speaker", "Phone speaker", SPEAKER); }
    }

    static int rank(int kind) { return kind == BLUETOOTH ? 5 : kind == USB ? 4 : kind == WIRED ? 3 : kind == OTHER ? 1 : 0; }

    static int kind(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: case 24: return SPEAKER;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: case AudioDeviceInfo.TYPE_LINE_ANALOG: case AudioDeviceInfo.TYPE_AUX_LINE: return WIRED;
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: case AudioDeviceInfo.TYPE_HEARING_AID: case 26: case 27: case 30: return BLUETOOTH;
            case AudioDeviceInfo.TYPE_USB_DEVICE: case AudioDeviceInfo.TYPE_USB_ACCESSORY: case AudioDeviceInfo.TYPE_USB_HEADSET: case AudioDeviceInfo.TYPE_DOCK: return USB;
            case AudioDeviceInfo.TYPE_BUS: case AudioDeviceInfo.TYPE_TELEPHONY: case AudioDeviceInfo.TYPE_FM: case AudioDeviceInfo.TYPE_REMOTE_SUBMIX: return -1;
            default: return OTHER;
        }
    }

    static Route routeOf(int kind, String product) {
        String name = product == null ? "" : product.trim();
        switch (kind) {
            case WIRED: return new Route("wired", "Wired headphones", WIRED);
            case BLUETOOTH: return new Route("bt:" + name, name.isEmpty() ? "Bluetooth audio" : name, BLUETOOTH);
            case USB: return new Route("usb:" + name, name.isEmpty() ? "USB audio" : name, USB);
            case OTHER: return new Route("other:" + name, name.isEmpty() ? "External audio" : name, OTHER);
            default: return new Route("speaker", "Phone speaker", SPEAKER);
        }
    }

    static void listen(Runnable r) { LISTENERS.add(r); }
    static void unlisten(Runnable r) { LISTENERS.remove(r); }

    static boolean perDevice(Context c) { return prefs(c).getBoolean("per_device", true); }
    static String profileKey(Context c) { return perDevice(c) ? "eq:" + route.key : "eq:all"; }
    static boolean ownProfile(Context c) { return perDevice(c) && prefs(c).contains("eq:" + route.key); }

    static Profile profile(Context c) {
        SharedPreferences p = prefs(c);
        String own = perDevice(c) ? p.getString("eq:" + route.key, null) : null;
        return Profile.parse(own != null ? own : p.getString("eq:all", null));
    }

    static void saveProfile(Context c, Profile profile) {
        Route r = route;
        SharedPreferences.Editor e = prefs(c).edit().putString(profileKey(c), profile.json().toString());
        if (perDevice(c)) e.putString("eqname:" + r.key, r.name).putInt("eqkind:" + r.key, r.kind);
        e.apply();
        reload(c);
    }

    static List<String[]> savedDevices(Context c) {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            String k = e.getKey();
            if (!k.startsWith("eq:") || k.equals("eq:all")) continue;
            String key = k.substring(3);
            Profile p = Profile.parse(String.valueOf(e.getValue()));
            out.add(new String[] {key, prefs(c).getString("eqname:" + key, key), String.valueOf(prefs(c).getInt("eqkind:" + key, OTHER)), p.on ? p.preset : "Off"});
        }
        java.util.Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    static void forgetDevice(Context c, String key) {
        prefs(c).edit().remove("eq:" + key).remove("eqname:" + key).remove("eqkind:" + key).apply();
        reload(c);
    }

    static JSONArray userPresets(Context c) {
        try { return new JSONArray(prefs(c).getString("user_presets", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    static void saveUserPreset(Context c, String name, float[] bands) {
        JSONArray old = userPresets(c), next = new JSONArray();
        try {
            for (int i = 0; i < old.length(); i++) if (!old.getJSONObject(i).optString("name").equalsIgnoreCase(name)) next.put(old.getJSONObject(i));
            JSONObject o = new JSONObject(); o.put("name", name);
            JSONArray a = new JSONArray(); for (float b : bands) a.put((double) b); o.put("bands", a); next.put(o);
        } catch (Exception ignored) { }
        prefs(c).edit().putString("user_presets", next.toString()).apply();
    }

    static void deleteUserPreset(Context c, String name) {
        JSONArray old = userPresets(c), next = new JSONArray();
        try { for (int i = 0; i < old.length(); i++) if (!old.getJSONObject(i).optString("name").equals(name)) next.put(old.getJSONObject(i)); } catch (Exception ignored) { }
        prefs(c).edit().putString("user_presets", next.toString()).apply();
    }

    static float[] presetBands(Context c, String name) {
        for (int i = 0; i < PRESETS.length; i++) if (PRESETS[i].equals(name)) return PRESET_BANDS[i].clone();
        JSONArray user = userPresets(c);
        for (int i = 0; i < user.length(); i++) {
            JSONObject o = user.optJSONObject(i);
            if (o == null || !o.optString("name").equals(name)) continue;
            float[] out = new float[BANDS.length]; JSONArray a = o.optJSONArray("bands");
            for (int j = 0; a != null && j < Math.min(a.length(), out.length); j++) out[j] = clampBand((float) a.optDouble(j, 0));
            return out;
        }
        return null;
    }

    static String matchPreset(Context c, float[] bands) {
        for (int i = 0; i < PRESETS.length; i++) if (same(PRESET_BANDS[i], bands)) return PRESETS[i];
        JSONArray user = userPresets(c);
        for (int i = 0; i < user.length(); i++) { String name = user.optJSONObject(i) == null ? "" : user.optJSONObject(i).optString("name"); float[] b = presetBands(c, name); if (b != null && same(b, bands)) return name; }
        return "Custom";
    }

    /** Whether two value lists match; a missing value at the end of the shorter list counts as 0. */
    static boolean same(float[] a, float[] b) {
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            float x = i < a.length ? a[i] : 0f, y = i < b.length ? b[i] : 0f;
            if (Math.abs(x - y) > 0.01f) return false;
        }
        return true;
    }

    static float clampBand(float v) { return Math.max(-12f, Math.min(12f, Math.round(v * 2) / 2f)); }

    static Config build(Context c, Profile profile) {
        SharedPreferences p = prefs(c);
        int loud = Math.max(0, Math.min(2, p.getInt("loudness", 1)));
        return new Config(profile.on, profile.bands, profile.preamp, profile.bass, p.getBoolean("mono", false),
                Math.max(-1f, Math.min(1f, p.getFloat("balance", 0f))), Math.max(0, Math.min(2, p.getInt("level", 0))), TARGETS[loud]);
    }

    /** Plays [profile] on the players of [track] while its equalizer is being changed. */
    static void previewSong(Context c, String track, Profile profile) {
        if (c == null || track == null) return;
        Config song = build(c, profile);
        synchronized (PLAYERS) {
            for (Map.Entry<Object, SoundProcessor> e : PLAYERS.entrySet()) {
                Tag tag = e.getKey() instanceof ExoPlayer exo ? PLAYER_TAGS.get(exo) : null;
                if (tag != null && track.equals(tag.track)) e.getValue().config(song);
            }
        }
        com.music.spotui.di.SongPlayer.refreshAudioOffload();
    }

    static void preview(Context c, Profile profile) {
        if (c != null) {
            config = build(c, profile);
            com.music.spotui.di.SongPlayer.refreshAudioOffload();
        }
    }

    static void reload(Context c) {
        if (c == null) return;
        SharedPreferences p = prefs(c);
        config = build(c, profile(c));
        curveMode = Math.max(0, Math.min(2, p.getInt("xf_curve", 0)));
        trim = p.getBoolean("trim", false);
        com.music.spotui.automix.Automix.refresh(c);
        com.music.spotui.automix.Transitions.refresh(c);
        float[] values = p.getBoolean("fx_on", false) ? parseFx(p.getString("fx_values", null)) : null;
        globalFx = values == null ? Fx.OFF : new Fx(values);
        migrateScope(c);
        Now now = now();
        fx = fxFor(c, now.track, now.context);
        refreshSongConfigs(c);
        loaded = true;
        com.music.spotui.di.SongPlayer.refreshAudioOffload();
        poke();
    }

    /** Preference key of the equalizer saved for one song. */
    static String songEqKey(String track) { return "eq_t:" + track; }

    /** True when [track] has an equalizer of its own. */
    static boolean hasSongEq(Context c, String track) {
        return c != null && track != null && prefs(c).contains(songEqKey(track));
    }

    /** The equalizer saved for [track], or null when it follows the device or default equalizer. */
    static Profile songProfile(Context c, String track) {
        if (c == null || track == null) return null;
        String text = prefs(c).getString(songEqKey(track), null);
        return text == null ? null : Profile.parse(text);
    }

    /**
     * The processing settings for a player that plays [track]: built from the song's own
     * equalizer when it has one, or null so the player follows the shared settings.
     */
    static Config songConfig(Context c, String track) {
        Profile own = songProfile(c, track);
        return own == null ? null : build(c, own);
    }

    /**
     * Saves [profile] as the equalizer of [track] (with its title and artist for the list of saved
     * songs) and applies it to every player that plays that song.
     */
    static void saveSongProfile(Context c, String track, String title, String artist, Profile profile) {
        if (c == null || track == null) return;
        prefs(c).edit()
                .putString(songEqKey(track), profile.json().toString())
                .putString("eqsong:" + track, (title == null ? "" : title) + "\n" + (artist == null ? "" : artist))
                .apply();
        reload(c);
    }

    /** Removes the equalizer saved for [track]; the song follows the shared equalizer again. */
    static void forgetSongProfile(Context c, String track) {
        if (c == null || track == null) return;
        prefs(c).edit().remove(songEqKey(track)).remove("eqsong:" + track).apply();
        reload(c);
    }

    /** Songs with an equalizer of their own: track key, title, artist and preset name. */
    static List<String[]> savedSongEqs(Context c) {
        List<String[]> out = new ArrayList<>();
        SharedPreferences p = prefs(c);
        for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
            String k = e.getKey();
            if (!k.startsWith("eq_t:")) continue;
            String track = k.substring(5);
            String[] names = p.getString("eqsong:" + track, "").split("\n", 2);
            Profile profile = Profile.parse(String.valueOf(e.getValue()));
            out.add(new String[] {track, names.length > 0 && !names[0].isEmpty() ? names[0] : track,
                    names.length > 1 ? names[1] : "", profile.on ? profile.preset : "Off"});
        }
        java.util.Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    /** Gives every attached player the equalizer of the song it plays, or the shared one. */
    private static void refreshSongConfigs(Context c) {
        synchronized (PLAYERS) {
            for (Map.Entry<Object, SoundProcessor> e : PLAYERS.entrySet()) {
                Object player = e.getKey();
                Tag tag = player instanceof ExoPlayer exo ? PLAYER_TAGS.get(exo) : null;
                e.getValue().config(songConfig(c, tag == null ? null : tag.track));
            }
        }
    }

    static void changed() { Context c = context(); if (c != null) reload(c); }

    /** Reloads the sound settings after another component replaced them (for example a paired phone). */
    public static void applyExternal(Context c) { if (c != null) main().post(() -> reload(c.getApplicationContext())); }

    static boolean fxOn(Context c) { return prefs(c).getBoolean("fx_on", false); }

    static float[] parseFx(String text) {
        float[] out = new float[FX_SIZE];
        if (text == null) return null;
        try { String[] parts = text.split(","); for (int i = 0; i < Math.min(parts.length, FX_SIZE); i++) out[i] = Float.parseFloat(parts[i]); } catch (Exception e) { return null; }
        // Bass boosted used to add a full-mix compressor and drive, and later used a 9 dB and then
        // a 12 dB boost; saved copies of any of them take the current values.
        if (same(OLD_BASS_BOOSTED, out) || same(NINE_DB_BASS_BOOSTED, out) || same(TWELVE_DB_BASS_BOOSTED, out)) return SCENE_VALUES[sceneIndex("Bass boosted")].clone();
        return out;
    }

    /** The Bass boosted values from the first {@link BassBoost} until the stronger tuning (bass 9 dB). */
    private static final float[] NINE_DB_BASS_BOOSTED = {0, 0, 0, 0, 0, 0, 0, 0, 0, 9f, 0, 0, 0, 0};

    /** The Bass boosted values from the 12 dB tuning until the 18 dB range. */
    private static final float[] TWELVE_DB_BASS_BOOSTED = {0, 0, 0, 0, 0, 0, 0, 0, 0, 12f, 0, 0, 0, 0};

    /** The Bass boosted values before {@link BassBoost} (compressor 0.2, bass 8 dB, drive 0.15). */
    private static final float[] OLD_BASS_BOOSTED = {0, 0, 0.2f, 0, 0, 0, 0, 0, 0, 8f, 0.15f, 0, 0, 0};

    static String formatFx(float[] v) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < FX_SIZE; i++) { if (i > 0) b.append(','); b.append(String.format(Locale.ROOT, "%.3f", i < v.length ? v[i] : 0f)); }
        return b.toString();
    }

    static float[] fxValues(Context c) {
        float[] saved = parseFx(prefs(c).getString("fx_values", null));
        return saved != null ? saved : SCENE_VALUES[0].clone();
    }

    static String sceneFor(float[] v) {
        for (int i = 0; i < SCENES.length; i++) if (same(SCENE_VALUES[i], v)) return SCENES[i];
        return "Custom";
    }

    static int sceneIndex(String name) { for (int i = 0; i < SCENES.length; i++) if (SCENES[i].equals(name)) return i; return -1; }

    static void setFx(Context c, boolean on, float[] values) {
        SharedPreferences.Editor edit = prefs(c).edit().putBoolean("fx_on", on).putString("fx_values", formatFx(values)).putString("fx_scene", sceneFor(values));
        // An effect that changes speed, chosen for all songs, turns on the "All music" mode so it
        // is heard; per-song choices are kept and return when another mode is picked.
        if (on && new Fx(values).speed()) edit.putInt("np_scope", 0);
        edit.apply();
        reload(c);
        for (Runnable r : LISTENERS) { try { r.run(); } catch (Throwable ignored) { } }
    }

    static void touch() {
        revision++;
        com.music.spotui.di.SongPlayer.refreshAudioOffload();
    }

    static float trackGainDb(String track) {
        Context c = app;
        if (c == null || track == null) return 0f;
        try { return Tune.gain(c, track); } catch (Throwable e) { return 0f; }
    }

    static void resetAll(Context c) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet()) if (!k.equals("user_presets")) e.remove(k);
        e.commit();
        c.getSharedPreferences("settings_prefs", 0).edit().putInt("crossfade_duration_ms", 0).apply();
        reload(c);
    }

    public static int fade(Context c, int ms, Object state) {
        if (ms <= 0 || state == null || c == null) return ms;
        try {
            // Spoken word (podcast episodes and audiobook chapters) never overlaps the next item.
            if (spoken(song(state, 0)) || spoken(song(state, 1))) return 0;
            SharedPreferences p = prefs(c);
            if (p.getBoolean("xf_shuffle_only", false) && !Boolean.TRUE.equals(value(call(state, "getShuffle")))) return 0;
            if (p.getBoolean("xf_album", false)) {
                Tag a = tagOf(song(state, 0)), b = tagOf(song(state, 1));
                if (a != null && b != null && a.album != null && a.album.equals(b.album)) return 0;
            }
        } catch (Throwable ignored) { }
        return ms;
    }

    private static boolean spoken(Object song) {
        if (song == null) return false;
        String url = text(song, "getUrl");
        return url.startsWith(EPISODE) || url.startsWith(AUDIOBOOK);
    }

    public static float curve(float progress, boolean incoming) { return curve(curveMode, progress, incoming); }

    static float curve(int mode, float progress, boolean incoming) {
        return com.music.spotui.automix.Transitions.fadeCurve(mode, progress, incoming);
    }

    /** The fade curve chosen in the sound settings (0 equal power, 1 linear, 2 smooth). */
    public static int curveMode() { return curveMode; }

    static float levelGain(float target, float source) { return Math.max(-15f, Math.min(10f, target - source)); }

    static float loudness(String track) {
        Context c = context();
        if (c == null || track == null) return Float.NaN;
        String v = loudPrefs(c).getString("t:" + track, null);
        if (v == null) return Float.NaN;
        try { return Float.parseFloat(v.split(",")[0]); } catch (Exception e) { return Float.NaN; }
    }

    static float albumLoudness(String album) {
        Context c = context();
        if (c == null || album == null) return Float.NaN;
        try {
            JSONObject o = new JSONObject(loudPrefs(c).getString("a:" + album, "{}"));
            double energy = 0; int n = 0;
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) { energy += Math.pow(10, o.getDouble(it.next()) / 10); n++; }
            return n == 0 ? Float.NaN : (float) (10 * Math.log10(energy / n));
        } catch (Exception e) { return Float.NaN; }
    }

    static void remember(Tag tag, float value, int seconds) {
        Context c = context();
        if (c == null || tag == null || tag.track == null) return;
        SharedPreferences p = loudPrefs(c);
        String old = p.getString("t:" + tag.track, null);
        if (old != null) {
            try { if (Integer.parseInt(old.split(",")[1]) > seconds) return; } catch (Exception ignored) { }
        }
        SharedPreferences.Editor e = p.edit().putString("t:" + tag.track, String.format(Locale.ROOT, "%.2f,%d", value, seconds));
        if (tag.album != null) {
            try {
                JSONObject o = new JSONObject(p.getString("a:" + tag.album, "{}"));
                o.put(tag.track, Math.round(value * 100) / 100.0);
                e.putString("a:" + tag.album, o.toString());
            } catch (Exception ignored) { }
        }
        e.apply();
    }

    static int learned(Context c) { int n = 0; for (String k : loudPrefs(c).getAll().keySet()) if (k.startsWith("t:")) n++; return n; }
    static void forgetLearned(Context c) { loudPrefs(c).edit().clear().apply(); }

    static float[] parseSpeed(String v) {
        if (v == null) return null;
        try { String[] s = v.split(","); float a = Float.parseFloat(s[0]), b = Float.parseFloat(s[1]); return new float[] {clampSpeed(a), clampPitch(b)}; } catch (Exception e) { return null; }
    }

    static float clampSpeed(float v) { return Math.max(0.5f, Math.min(2f, Math.round(v * 100) / 100f)); }
    static float clampPitch(float v) { return Math.max(0.5f, Math.min(2f, v)); }

    static String speedKey(int scope, String track, String context) {
        return scope == 2 && track != null ? "speed_t:" + track : scope == 1 && context != null ? "speed_c:" + context : "speed";
    }

    /**
     * True while "All music" is the chosen mode in Now Playing: the speed and effect saved for all
     * songs apply everywhere. In the other modes each song uses its own choice, then its playlist's,
     * and songs without one play normally (an all-songs effect that does not change speed, such
     * as extra bass, still applies to them).
     */
    static boolean allSongs(Context c) { return prefs(c).getInt("np_scope", 2) == 0; }

    /**
     * Builds without separate modes applied the all-songs speed underneath every song. On the
     * first start after the update, a user who had an all-songs speed or speed effect keeps
     * hearing it: the "All music" mode is turned on once.
     */
    private static void migrateScope(Context c) {
        SharedPreferences p = prefs(c);
        if (p.getBoolean("scope_v2", false)) return;
        SharedPreferences.Editor e = p.edit().putBoolean("scope_v2", true);
        float[] g = parseSpeed(p.getString("speed", null));
        boolean speed = g != null && (Math.abs(g[0] - 1) > 0.001f || Math.abs(g[1] - 1) > 0.001f);
        if (speed || globalFx.speed()) e.putInt("np_scope", 0);
        e.apply();
    }

    private static String fxKey(int scope, String track, String context) {
        return scope == 2 && track != null ? "fx_t:" + track : scope == 1 && context != null ? "fx_c:" + context : null;
    }

    private static Fx parseScoped(String text) {
        if (text == null || text.equals("off")) return Fx.OFF;
        Fx cached = SCOPED_FX.get(text);
        if (cached == null) {
            float[] values = parseFx(text);
            cached = values == null ? Fx.OFF : new Fx(values);
            if (SCOPED_FX.size() > 64) SCOPED_FX.clear();
            SCOPED_FX.put(text, cached);
        }
        return cached;
    }

    /** The effect that applies to [track] in [context] in the current mode. */
    static Fx fxFor(Context c, String track, String context) {
        if (c == null) return globalFx;
        if (allSongs(c)) return globalFx;
        SharedPreferences p = prefs(c);
        String v = track == null ? null : p.getString("fx_t:" + track, null);
        if (v == null && context != null) v = p.getString("fx_c:" + context, null);
        if (v == null) return globalFx.speed() ? Fx.OFF : globalFx;
        return parseScoped(v);
    }

    /** Saves an effect for one song (scope 2), one playlist (1) or all songs (0). */
    static void setFxAt(Context c, int scope, String track, String context, boolean on, float[] values) {
        String key = fxKey(scope, track, context);
        if (key == null) { setFx(c, on, values); return; }
        prefs(c).edit().putString(key, on ? formatFx(values) : "off").apply();
        Now now = now();
        fx = fxFor(c, now.track, now.context);
        poke();
        // Effects run on decoded audio only, so the playing song leaves hardware offload when it
        // gets an effect of its own and may return to it when the effect is removed.
        com.music.spotui.di.SongPlayer.refreshAudioOffload();
        for (Runnable r : LISTENERS) { try { r.run(); } catch (Throwable ignored) { } }
    }

    /** The track key prefix of podcast episodes. */
    static final String EPISODE = "episode:";
    /** Where the speed for every podcast episode is stored. */
    static final String PODCAST_SPEED = "speed_podcast";

    /** The track key prefix of free audiobooks, which follow the podcast speed rules. */
    static final String AUDIOBOOK = "audiobook:";

    static boolean episode(String track) { return track != null && (track.startsWith(EPISODE) || track.startsWith(AUDIOBOOK)); }

    /**
     * The speed and pitch for podcast episodes, used by every episode that has no speed of its
     * own. Music speeds, playlist speeds and sound-effect speeds never apply to episodes.
     */
    public static float[] podcastSpeed(Context c) {
        float[] v = parseSpeed(prefs(c).getString(PODCAST_SPEED, null));
        return v == null ? new float[] {1f, 1f} : v;
    }

    /** Saves the podcast speed (pitch unchanged) and applies it to an episode that is playing. */
    public static void setPodcastSpeed(Context c, float speed) {
        float pitch = podcastSpeed(c)[1];
        prefs(c).edit().putString(PODCAST_SPEED, String.format(Locale.ROOT, "%.3f,%.4f", clampSpeed(speed), clampPitch(pitch))).apply();
        poke();
    }

    static float[] speedFor(Context c, String track, String context) {
        SharedPreferences p = prefs(c);
        if (episode(track)) {
            float[] own = parseSpeed(p.getString("speed_t:" + track, null));
            return own != null ? own : podcastSpeed(c);
        }
        Fx scene = fxFor(c, track, context);
        if (scene.speed()) {
            float speed = scene.v[SPEED] > 0 ? clampSpeed(scene.v[SPEED]) : 1f;
            return new float[] {speed, scene.v[LINKED] > 0 ? speed : clampPitch(pitchOf(scene.v[SEMITONES]))};
        }
        float[] v = null;
        if (allSongs(c)) {
            v = parseSpeed(p.getString("speed", null));
        } else {
            if (track != null) v = parseSpeed(p.getString("speed_t:" + track, null));
            if (v == null && context != null) v = parseSpeed(p.getString("speed_c:" + context, null));
        }
        return v == null ? new float[] {1f, 1f} : v;
    }

    /** Which saved choice applies to [track]: 2 its own, 1 its playlist's, 0 none or all songs. */
    static int speedScope(Context c, String track, String context) {
        if (episode(track)) return prefs(c).contains("speed_t:" + track) ? 2 : 0;
        if (allSongs(c)) return 0;
        SharedPreferences p = prefs(c);
        if (track != null && (p.contains("speed_t:" + track) || p.contains("fx_t:" + track))) return 2;
        if (context != null && (p.contains("speed_c:" + context) || p.contains("fx_c:" + context))) return 1;
        return 0;
    }

    static void setSpeed(Context c, int scope, String track, String context, float speed, float pitch) {
        // An episode's speed is saved for that episode or for all podcasts, never for music.
        if (episode(track)) {
            String key = scope == 2 ? "speed_t:" + track : PODCAST_SPEED;
            prefs(c).edit().putString(key, String.format(Locale.ROOT, "%.3f,%.4f", clampSpeed(speed), clampPitch(pitch))).apply();
            poke();
            return;
        }
        // A speed set by hand replaces the speed part of the effect saved at the same place.
        String key = fxKey(scope, track, context);
        Fx at = key == null ? globalFx : prefs(c).contains(key) ? parseScoped(prefs(c).getString(key, null)) : Fx.OFF;
        if (at.speed()) {
            float[] values = at.v.clone();
            values[SPEED] = 0; values[SEMITONES] = 0; values[LINKED] = 0;
            setFxAt(c, scope, track, context, new Fx(values).sound(), values);
        }
        SharedPreferences.Editor edit = prefs(c).edit().putString(speedKey(scope, track, context), String.format(Locale.ROOT, "%.3f,%.4f", clampSpeed(speed), clampPitch(pitch)));
        if (key == null) edit.putInt("np_scope", 0);
        edit.apply();
        poke();
    }

    static void clearSpeed(Context c, int scope, String track, String context) {
        if (episode(track)) {
            prefs(c).edit().remove(scope == 2 ? "speed_t:" + track : PODCAST_SPEED).apply();
            poke();
            return;
        }
        SharedPreferences.Editor edit = prefs(c).edit().remove(speedKey(scope, track, context));
        String key = fxKey(scope, track, context);
        if (key != null) edit.remove(key);
        edit.apply();
        Now now = now();
        fx = fxFor(c, now.track, now.context);
        poke();
    }

    private static boolean scopedKey(String k) { return k.startsWith("speed_t:") || k.startsWith("speed_c:") || k.startsWith("fx_t:") || k.startsWith("fx_c:"); }

    static int savedSpeeds(Context c) {
        java.util.Set<String> owners = new java.util.HashSet<>();
        for (String k : prefs(c).getAll().keySet()) if (scopedKey(k)) owners.add(k.substring(k.indexOf('_') + 2));
        return owners.size();
    }

    static void clearSavedSpeeds(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : prefs(c).getAll().keySet()) if (scopedKey(k)) e.remove(k);
        e.apply();
        Now now = now();
        fx = fxFor(c, now.track, now.context);
        poke();
    }

    static float semitones(float pitch) { return (float) (12 * Math.log(pitch) / Math.log(2)); }
    static float pitchOf(float semitones) { return (float) Math.pow(2, semitones / 12.0); }
}
