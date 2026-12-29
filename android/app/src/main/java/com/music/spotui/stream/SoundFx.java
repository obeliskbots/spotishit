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

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.AudioProcessorChain;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor;
import com.music.spotui.AppContext;
import com.music.spotui.audio.BitPerfectWidener;
import com.music.spotui.audio.ChainWithLastStep;
import com.music.spotui.audio.SpeedChain;
import com.music.spotui.automix.Automix;
import com.music.spotui.automix.AutomixMeter;
import com.music.spotui.automix.Transitions;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.karaoke.Karaoke;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Applies the sound settings to the players: equalizer, effects, speed and pitch, and loudness. It
 * holds what is in use now, hands it to the {@link SoundProcessor} of each player and follows the
 * audio output. What is saved is read from {@link SavedEqualizers} and {@link SpeedsAndEffects}.
 */
public final class SoundFx {
    /** The effect playing now: the one saved for the current song, playlist or all songs. */
    static volatile SoundEffect fx = SoundEffect.OFF;

    static volatile SoundConfig config =
            new SoundConfig(
                    false, new float[EqualizerPresets.BANDS.length], 0, 0, false, 0, 0, -14f);
    static volatile int curveMode;

    /** Whether silence is skipped. */
    static volatile boolean trim;

    /** The volume of everything; the sleep timer lowers it at its end. */
    static volatile double master = 1;

    /** Counts the changes of single songs' volumes, so the processors read them again. */
    static volatile int revision;

    private static volatile Context app;
    private static volatile boolean loaded;
    private static volatile SoundRoute route =
            new SoundRoute("speaker", "Phone speaker", SoundRoute.SPEAKER);

    private static final WeakHashMap<Object, SoundProcessor> PLAYERS = new WeakHashMap<>();
    private static final WeakHashMap<ExoPlayer, SongTag> PLAYER_TAGS = new WeakHashMap<>();

    /**
     * Speed factor of each player for tempo match during a transition (see Transitions). It
     * multiplies the speed chosen in the sound settings and is 1 for players that are not listed.
     */
    private static final WeakHashMap<ExoPlayer, Float> TEMPO = new WeakHashMap<>();

    /** The parts that {@link #chain} made for the player that {@link #attach} is told next. */
    private static SoundProcessor pending;

    private static PlaybackStart.DirectPcmTap pendingTap;

    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private static Handler main;
    private static final Runnable TICK = SoundFx::tick;
    private static final Runnable REROUTE = SoundFx::reroute;

    /** Whether {@link #TICK} was started, and whether changes of the audio devices are watched. */
    private static boolean ticking;

    private static boolean callback;

    /** Fields of the player read by [staticField], each looked up once. */
    private static final ConcurrentHashMap<String, Field> FIELDS = new ConcurrentHashMap<>();

    private SoundFx() {}

    private static synchronized Handler main() {
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }

    public static void init(Context c) {
        if (c == null) return;
        app = c.getApplicationContext();
        main().post(() -> {
            ensure();
            start();
        });
    }

    private static void start() {
        if (!ticking) {
            ticking = true;
            main().post(TICK);
        }
        listenRoutes();
    }

    /** Reads the settings once, as soon as there is a context. */
    private static void ensure() {
        if (loaded) return;
        Context c = context();
        if (c == null) return;
        loaded = true;
        route = SoundRoute.detect(c);
        reload(c);
    }

    /** The application context SoundFx was started with, or null before playback set it up. */
    public static Context appContext() {
        return context();
    }

    static Context context() {
        Context c = app;
        if (c != null) return c;
        c = AppContext.get();
        if (c != null) app = c.getApplicationContext();
        return app;
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("spotishit_sound", 0);
    }

    static Object staticField(String name) throws Exception {
        Field field = FIELDS.get(name);
        if (field == null) {
            field = SongPlayer.class.getDeclaredField(name);
            field.setAccessible(true);
            FIELDS.put(name, field);
        }
        return field.get(null);
    }

    // ---- The players ----

    /** The steps that decoded sound of a new player goes through. */
    public static AudioProcessorChain chain(AudioProcessor filter, AudioProcessor visualizer) {
        SoundProcessor sound = null;
        try {
            PlaybackStart.DirectPcmTap pcmTap = new PlaybackStart.DirectPcmTap();
            sound = new SoundProcessor();
            synchronized (PLAYERS) {
                pending = sound;
                pendingTap = pcmTap;
            }
            SilenceSkippingAudioProcessor silence =
                    new SilenceSkippingAudioProcessor(1000000L, 0f, 250000L, 0, (short) 48);
            // The bit-perfect widening step comes after the speed step, which accepts 16-bit
            // samples only; it is inactive unless a wider bit-perfect USB mixer is in use.
            return new ChainWithLastStep(
                    new SpeedChain(new AudioProcessor[] {pcmTap, sound, filter, visualizer}, silence, sound::goOn),
                    new BitPerfectWidener());
        } catch (Throwable error) {
            synchronized (PLAYERS) {
                if (pending == sound) {
                    pending = null;
                    pendingTap = null;
                }
            }
            return new DefaultAudioSink.DefaultAudioProcessorChain(filter, visualizer);
        }
    }

    /** Takes [player] into care, with the parts that {@link #chain} made for it. */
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
            ensure();
            start();
            tick();
            try {
                player.addListener(new PlayerWatch());
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Applies speed, pitch and trims at once when playback starts or the song changes; the tick
     * runs slowly while nothing plays.
     */
    private static final class PlayerWatch implements Player.Listener {
        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            if (isPlaying) update();
        }

        @Override
        public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
            if (playWhenReady) update();
        }

        @Override
        public void onPlaybackStateChanged(int playbackState) {
            if (playbackState == Player.STATE_READY) update();
        }

        @Override
        public void onMediaItemTransition(MediaItem item, int reason) {
            update();
        }

        /** The song ends sooner or later at another speed, so the next blend is timed again. */
        @Override
        public void onPlaybackParametersChanged(PlaybackParameters parameters) {
            CrossfadeStart.watch();
        }

        private static void update() {
            poke();
            CrossfadeStart.watch();
        }
    }

    /** The sound processor attached to [player], or null; typed as Object outside this package. */
    public static Object processorFor(Object player) {
        synchronized (PLAYERS) {
            return PLAYERS.get(player);
        }
    }

    /** The Automix meter of [player]'s sound processor, or null when the player has none. */
    public static AutomixMeter meterOf(ExoPlayer player) {
        synchronized (PLAYERS) {
            SoundProcessor processor = PLAYERS.get(player);
            return processor == null ? null : processor.meter;
        }
    }

    /**
     * Key under which Automix keeps what it learns about [song]; the same key the sound processor
     * confirms.
     */
    public static String automixKey(Object song) {
        return SongTag.trackOf(SongTag.of(song));
    }

    /**
     * Returns true when any SoundFx DSP, loudness normalization, per-track gain, sleep fade, or
     * silence skipping requires decoded PCM samples for [player].
     */
    public static boolean isProcessingActive(Context c, ExoPlayer player) {
        // Karaoke changes the decoded samples of the player it is on.
        if (Karaoke.active()) return true;
        if (config != null && config.shapesSound()) return true;
        SongTag tag = null;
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
        SoundEffect active = fx;
        if (tag != null && c != null) {
            String list = PlayingSong.contextKey(SongPlayer.INSTANCE.currentState());
            active = SpeedsAndEffects.fxFor(c, tag.track, list);
        }
        if (active != null && (active.changesSound() || active.changesSpeed())) return true;
        if (master < 0.999) return true;
        if (trim) return true;
        // Automix measures each song from its decoded samples.
        if (Automix.needsPcm()) return true;
        return tag != null && Math.abs(trackGainDb(tag.track)) >= SoundValues.AUDIBLE_DB;
    }

    /** Applies a track's speed and pitch before its audio starts on this player. */
    public static void prepareTrack(Context context, ExoPlayer player, Object song) {
        // A tempo match belongs to the song that was blended in on this player.
        synchronized (TEMPO) {
            TEMPO.remove(player);
        }
        SongTag tag = SongTag.of(song);
        String track = SongTag.trackOf(tag);
        String list = PlayingSong.contextKey(SongPlayer.INSTANCE.currentState());
        SoundEffect trackFx = SpeedsAndEffects.fxFor(context, track, list);
        synchronized (PLAYERS) {
            PLAYER_TAGS.put(player, tag);
            SoundProcessor processor = PLAYERS.get(player);
            if (processor != null) {
                if (tag != null) processor.tag(tag);
                // This player's processor uses its own song's effect, so preparing a crossfade
                // standby does not change the effect of the song that is still playing.
                processor.fx(trackFx);
                // The same holds for an equalizer saved for one song.
                processor.config(songConfig(context, track));
            }
        }
        fx = trackFx;
        float[] speed = SpeedsAndEffects.speedFor(context, track, list);
        apply(player, speed[0], speed[1], trim);
        // A new track on this player is evaluated for hardware offload again.
        SongPlayer.releaseDecodedHold(player);
        SongPlayer.applyAudioOffloadForPlayer(context, player);
        poke();
    }

    /** Runs {@link #tick} soon. */
    static void poke() {
        try {
            main().removeCallbacks(TICK);
            main().post(TICK);
        } catch (Throwable ignored) {
        }
    }

    /** Brings every player up to date, and comes back when the sleep timer or a trim needs it. */
    private static void tick() {
        main().removeCallbacks(TICK);
        long delay = -1L;
        try {
            Context c = context();
            if (c == null) return;
            ensure();
            ExoPlayer first = SongPlayer.INSTANCE.activeExoPlayer();
            ExoPlayer second = SongPlayer.INSTANCE.standbyExoPlayer();
            CurrentSongState state = SongPlayer.INSTANCE.currentState();
            try {
                Tune.tick(c, state);
            } catch (Throwable ignored) {
            }
            boolean anyPlaying = isPlaying(first) || isPlaying(second);
            updatePlayers(c, state, first, second);
            // Schedule the next tick only when an active sleep timer or per-track trim requires
            // periodic position checks. All other updates (playback start, track transitions,
            // route changes via AudioDeviceCallback, and settings edits) call poke() directly.
            delay = Tune.nextTickDelayMs(c, state, anyPlaying);
        } catch (Throwable ignored) {
        } finally {
            if (delay > 0L) main().postDelayed(TICK, delay);
        }
    }

    private static boolean isPlaying(ExoPlayer player) {
        return player != null && player.isPlaying();
    }

    /**
     * Gives the playing player [first] and the standby player [second] the effect and the speed of
     * their songs. A player that was not told its song yet takes the current or the next one.
     */
    private static void updatePlayers(
            Context c, CurrentSongState state, ExoPlayer first, ExoPlayer second) {
        Map<Object, SoundProcessor> players;
        synchronized (PLAYERS) {
            players = new LinkedHashMap<>(PLAYERS);
        }
        if (players.isEmpty()) return;
        SongTag now = state == null ? null : SongTag.of(PlayingSong.inQueue(state, 0));
        SongTag upcoming = state == null ? null : SongTag.of(PlayingSong.inQueue(state, 1));
        String list = PlayingSong.contextKey(state);
        fx = SpeedsAndEffects.fxFor(c, SongTag.trackOf(now), list);
        for (Map.Entry<Object, SoundProcessor> entry : players.entrySet()) {
            Object player = entry.getKey();
            if (player != first && player != second) continue;
            SongTag tag;
            synchronized (PLAYERS) {
                tag = PLAYER_TAGS.getOrDefault(player, player == first ? now : upcoming);
            }
            SoundProcessor processor = entry.getValue();
            if (tag != null) processor.tag(tag);
            processor.fx(SpeedsAndEffects.fxFor(c, SongTag.trackOf(tag), list));
            float[] speed = SpeedsAndEffects.speedFor(c, SongTag.trackOf(tag), list);
            apply((ExoPlayer) player, speed[0], speed[1], trim);
        }
    }

    /** Sets speed, pitch and the skipping of silence on the thread of [player]. */
    private static void apply(ExoPlayer player, float chosenSpeed, float pitch, boolean skip) {
        // Tempo match changes the speed only; the pitch stays where the sound settings put it.
        float speed = chosenSpeed * tempoOf(player);
        Runnable set = () -> {
            try {
                setPlayback(player, speed, pitch, skip);
            } catch (Throwable ignored) {
            }
        };
        try {
            Looper looper = player.getApplicationLooper();
            if (looper == null || looper == Looper.myLooper()) {
                set.run();
            } else {
                new Handler(looper).post(set);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setPlayback(ExoPlayer player, float speed, float pitch, boolean skip) {
        PlaybackParameters current = player.getPlaybackParameters();
        boolean changed = false;
        if (current == null
                || Math.abs(current.speed - speed) > SoundValues.SAME
                || Math.abs(current.pitch - pitch) > SoundValues.SAME) {
            player.setPlaybackParameters(new PlaybackParameters(speed, pitch));
            changed = true;
        }
        if (player.getSkipSilenceEnabled() != skip) {
            player.setSkipSilenceEnabled(skip);
            changed = true;
        }
        Context c = context();
        if (changed && c != null) SongPlayer.applyAudioOffloadForPlayer(c, player);
    }

    // ---- Tempo match ----

    /**
     * Sets the tempo match factor of [player] (1 restores its own speed) and applies it at once.
     * Main thread.
     */
    public static void tempo(ExoPlayer player, float factor) {
        if (player == null) return;
        float value = Math.max(0.5f, Math.min(2f, factor));
        synchronized (TEMPO) {
            if (Math.abs(value - 1f) < 0.0005f) {
                TEMPO.remove(player);
            } else {
                TEMPO.put(player, value);
            }
        }
        Context c = context();
        if (c == null) return;
        ensure();
        SongTag tag;
        synchronized (PLAYERS) {
            tag = PLAYER_TAGS.get(player);
        }
        String list = PlayingSong.contextKey(SongPlayer.INSTANCE.currentState());
        float[] speed = SpeedsAndEffects.speedFor(c, SongTag.trackOf(tag), list);
        apply(player, speed[0], speed[1], trim);
    }

    /** The tempo match factor of [player], 1 when none is set. */
    public static float tempoOf(ExoPlayer player) {
        synchronized (TEMPO) {
            Float value = player == null ? null : TEMPO.get(player);
            return value == null ? 1f : value;
        }
    }

    // ---- Where the sound comes out ----

    private static void listenRoutes() {
        if (callback) return;
        Context c = context();
        if (c == null) return;
        try {
            AudioManager manager = c.getSystemService(AudioManager.class);
            manager.registerAudioDeviceCallback(new RouteWatch(), main());
            callback = true;
        } catch (Throwable ignored) {
        }
    }

    /** Looks for another output a moment after a device came or went. */
    private static final class RouteWatch extends AudioDeviceCallback {
        private static final long SETTLE_MS = 600;

        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            later();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            later();
        }

        private static void later() {
            main().removeCallbacks(REROUTE);
            main().postDelayed(REROUTE, SETTLE_MS);
        }
    }

    /** Changes to the equalizer of the output that is used now, when that is another one. */
    static void reroute() {
        Context c = context();
        if (c == null) return;
        SoundRoute next = SoundRoute.detect(c);
        if (next.key.equals(route.key)) return;
        route = next;
        reload(c);
        tellListeners();
    }

    static SoundRoute route() {
        return route;
    }

    /** Runs [r] whenever the output or an effect changes, until {@link #unlisten}. */
    static void listen(Runnable r) {
        LISTENERS.add(r);
    }

    static void unlisten(Runnable r) {
        LISTENERS.remove(r);
    }

    static void tellListeners() {
        for (Runnable listener : LISTENERS) {
            try {
                listener.run();
            } catch (Throwable ignored) {
            }
        }
    }

    // ---- Applying the settings ----

    /** Reads every sound setting again and applies it. */
    static void reload(Context c) {
        if (c == null) return;
        SharedPreferences prefs = prefs(c);
        config = SoundConfig.of(c, SavedEqualizers.profile(c));
        curveMode = Math.max(0, Math.min(2, prefs.getInt("xf_curve", 0)));
        trim = prefs.getBoolean("trim", false);
        Automix.refresh(c);
        Transitions.refresh(c);
        SpeedsAndEffects.read(c);
        updateFx(c);
        refreshSongConfigs(c);
        loaded = true;
        SongPlayer.refreshAudioOffload();
        poke();
    }

    /** To be called after a sound setting was saved. */
    static void changed() {
        Context c = context();
        if (c != null) reload(c);
    }

    /**
     * Reloads the sound settings after another component replaced them (for example a paired
     * phone).
     */
    public static void applyExternal(Context c) {
        if (c != null) main().post(() -> reload(c.getApplicationContext()));
    }

    /** Makes the effect of the song that plays the current one. */
    static void updateFx(Context c) {
        PlayingSong now = PlayingSong.now();
        fx = SpeedsAndEffects.fxFor(c, now.track, now.context);
    }

    /**
     * The processing settings for a player that plays [track]: built from the song's own equalizer
     * when it has one, or null so the player follows the shared settings.
     */
    static SoundConfig songConfig(Context c, String track) {
        EqualizerProfile own = SavedEqualizers.songProfile(c, track);
        return own == null ? null : SoundConfig.of(c, own);
    }

    /** Gives every attached player the equalizer of the song it plays, or the shared one. */
    private static void refreshSongConfigs(Context c) {
        synchronized (PLAYERS) {
            for (Map.Entry<Object, SoundProcessor> entry : PLAYERS.entrySet()) {
                entry.getValue().config(songConfig(c, trackOn(entry.getKey())));
            }
        }
    }

    /** Plays [profile] on the players of [track] while its equalizer is being changed. */
    static void previewSong(Context c, String track, EqualizerProfile profile) {
        if (c == null || track == null) return;
        SoundConfig song = SoundConfig.of(c, profile);
        synchronized (PLAYERS) {
            for (Map.Entry<Object, SoundProcessor> entry : PLAYERS.entrySet()) {
                if (track.equals(trackOn(entry.getKey()))) entry.getValue().config(song);
            }
        }
        SongPlayer.refreshAudioOffload();
    }

    /** The key of the song on [player], or null; call it while holding {@link #PLAYERS}. */
    private static String trackOn(Object player) {
        return player instanceof ExoPlayer ? SongTag.trackOf(PLAYER_TAGS.get(player)) : null;
    }

    /** Plays [profile] while the shared equalizer is being changed. */
    static void preview(Context c, EqualizerProfile profile) {
        if (c == null) return;
        config = SoundConfig.of(c, profile);
        SongPlayer.refreshAudioOffload();
    }

    /** To be called after the volume of a single song changed. */
    static void touch() {
        revision++;
        SongPlayer.refreshAudioOffload();
    }

    /** The volume chosen for a song, in dB. */
    static float trackGainDb(String track) {
        Context c = app;
        if (c == null || track == null) return 0f;
        try {
            return Tune.gain(c, track);
        } catch (Throwable e) {
            return 0f;
        }
    }

    /** Puts every sound setting back; the presets that the listener saved stay. */
    static void resetAll(Context c) {
        SharedPreferences prefs = prefs(c);
        SharedPreferences.Editor edit = prefs.edit();
        for (String name : prefs.getAll().keySet()) {
            if (!name.equals(EqualizerPresets.USER_PRESETS)) edit.remove(name);
        }
        edit.commit();
        c.getSharedPreferences("settings_prefs", 0)
                .edit()
                .putInt("crossfade_duration_ms", 0)
                .apply();
        reload(c);
    }

    // ---- Between two songs ----

    /** How long the current song is blended into the next one: [ms], or 0 when it is not. */
    public static int fade(Context c, int ms, CurrentSongState state) {
        if (ms <= 0 || state == null || c == null) return ms;
        SongsModel current = PlayingSong.inQueue(state, 0);
        SongsModel next = PlayingSong.inQueue(state, 1);
        // Spoken word (podcast episodes and audiobook chapters) never overlaps the next item.
        if (spoken(current) || spoken(next)) return 0;
        // The sleep timer stops the music at the end of this song, so the next one is not blended
        // into it.
        if (Tune.sleepMode == Tune.SLEEP_SONG) return 0;
        SharedPreferences prefs = prefs(c);
        if (prefs.getBoolean("xf_shuffle_only", false) && !state.getShuffle().getValue()) return 0;
        boolean keepsAlbums = prefs.getBoolean("xf_album", false);
        if (keepsAlbums && sameAlbum(SongTag.of(current), SongTag.of(next))) return 0;
        return ms;
    }

    private static boolean sameAlbum(SongTag a, SongTag b) {
        return a != null && b != null && a.album != null && a.album.equals(b.album);
    }

    private static boolean spoken(SongsModel song) {
        if (song == null) return false;
        String url = song.getUrl();
        return url.startsWith(SongTag.EPISODE) || url.startsWith(SongTag.AUDIOBOOK);
    }

    public static float curve(float progress, boolean incoming) {
        return curve(curveMode, progress, incoming);
    }

    static float curve(int mode, float progress, boolean incoming) {
        return Transitions.fadeCurve(mode, progress, incoming);
    }

    /** The fade curve chosen in the sound settings (0 equal power, 1 linear, 2 smooth). */
    public static int curveMode() {
        return curveMode;
    }
}
