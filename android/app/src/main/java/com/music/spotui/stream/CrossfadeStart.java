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
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Framework component for crossfade start. */
public final class CrossfadeStart {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String OWNER = "com.music.spotui.di.SongPlayer";
    private static final Runnable TICK = CrossfadeStart::tick;
    private static volatile long epoch;
    private static volatile Pending pending;
    private static Pending adopted;
    private static Fade fading;
    private static Pending failed;
    private static volatile Pending directFallback;
    private static String ahead = "";
    private static long failedAt;
    private static int failedStreak;
    private CrossfadeStart() { }

    private static final class Pending {
        Object outgoing, state, song, bundle, player, identity;
        String query, source, bearer, account, quality, providerId, cacheKey;
        com.music.spotui.plugin.host.media.Media3StreamSource streamSource;
        int index, outgoingId;
        long epoch, begun;
        boolean ready, cachedLocal, directStandbyAttempted, directAuthRequested;
        /** True once [swapped] has handed the stream source and cache key to the main player. */
        boolean transferred;
        /** The owner of this standby's cache hold (see PlaybackCache.hold), or null. */
        Object cacheHold;
        ProtectedPreparation.Result directAsset;
        final DirectPreload.Offer directOffer = new DirectPreload.Offer();
        /** On the TV build: the paired phone's stream that this standby plays, or null. */
        com.music.spotui.tvsync.ConfirmedPhoneStream phoneStream;
        /** Position the standby player was moved to for an Automix blend; 0 until then. */
        long automixStart;
    }

    public static void watch() { MAIN.removeCallbacks(TICK); MAIN.post(TICK); }

    /**
     * True while the next track is being resolved or its standby player is still loading, or a
     * blend between two players runs. Main thread.
     */
    public static boolean busy() {
        if (fading != null) return true;
        Pending p = pending;
        if (p == null) return false;
        if (!p.ready || !(p.player instanceof androidx.media3.exoplayer.ExoPlayer player)) return true;
        return player.getPlaybackState() == androidx.media3.common.Player.STATE_BUFFERING;
    }
    public static void trigger(Context context, int milliseconds) { watch(); }

    /**
     * Commits the prepared next track when the request that is starting matches it. Playback with
     * crossfade off then begins at position 0 from a player that is already prepared, instead of
     * resolving the stream after the outgoing track's last sample. The queue rules that choose the
     * request have already run in the caller.
     *
     * Only a boundary transition is adopted: the outgoing player must have stopped playing, which
     * is the case after it reported the end of the track. Returns false when no prepared track
     * matches or it is not ready, and the caller then plays the request through the usual routes.
     */
    public static boolean adoptStandby(Context context, String query) {
        return adoptStandby(context, query, null);
    }

    /**
     * Commits the prepared next track when [query] matches and, if [requiredProviderId] is
     * specified, the standby was prepared by that exact provider.
     */
    public static boolean adoptStandby(Context context, String query, String requiredProviderId) {
        try {
            Pending p = pending;
            if (p == null || context == null || query == null || p.player == null || !p.ready) return false;
            if (requiredProviderId != null && !requiredProviderId.isEmpty() && !requiredProviderId.equals(p.providerId)) {
                return false;
            }
            if (!query.equals(p.query) || !followsOutgoing(p.outgoing)) return false;
            if (!p.bearer.equals(NbStream.bearer()) || !p.account.equals(NativePrefetch.account())) return false;
            // A parked outgoing session may play muted to finish its cache copy, so only the
            // outgoing player that is still the main player has to have stopped.
            if (p.outgoing == field("player") && Boolean.TRUE.equals(PlaybackReflect.call(p.outgoing, "isPlaying"))) return false;
            if (PlaybackReflect.call(p.player, "getPlayerError") != null) return false;
            long state = number(p.player, "getPlaybackState");
            if (state != androidx.media3.common.Player.STATE_READY &&
                    (p.directAsset == null || state != androidx.media3.common.Player.STATE_BUFFERING)) return false;
            Log.i("SpotishitCrossfade", "gapless handoff source=" + p.source
                    + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
            start(context, p, 0);
            boolean committed = field("player") == p.player || Boolean.TRUE.equals(field("isCrossfading"));
            if (!committed) {
                Log.w("SpotishitCrossfade", "handoff did not commit; falling back to normal start");
                try { PlaybackReflect.call(owner(), "cancelCrossfade"); } catch (Exception ignored) { cancel(); }
                return false;
            }
            return true;
        } catch (Throwable error) {
            Log.w("SpotishitCrossfade", "handoff " + error);
            try { PlaybackReflect.call(owner(), "cancelCrossfade"); } catch (Exception ignored) { cancel(); }
            return false;
        }
    }

    /** Reuses the prepared local player only when the saved track has been selected. */
    public static boolean adoptSavedStandby(Context context, String query) {
        Pending standby = pending;
        return standby != null && "Downloaded".equals(standby.source) && !standby.cachedLocal && adoptStandby(context, query, null);
    }

    /** Consumes a completed Direct preparation for the transition it was offered for. */
    public static boolean consumePreparedDirect(String query, int songId) {
        Pending fallback = directFallback;
        if (fallback == null || !fallback.directOffer.isReady() || !fallback.query.equals(query)) return false;
        try {
            if (!followsOutgoing(fallback.outgoing) || number(fallback.song, "getId") != songId
                    || !fallback.bearer.equals(NbStream.bearer()) || !fallback.account.equals(NativePrefetch.account())) return false;
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(fallback.state, "getQueue"));
            if (fallback.index >= queue.size() || number(queue.get(fallback.index - 1), "getId") != fallback.outgoingId
                    || number(queue.get(fallback.index), "getId") != songId) return false;
            directFallback = null;
            return true;
        } catch (Exception ignored) { return false; }
    }

    /**
     * Reports whether [outgoing] is the player the current transition leaves. That is the main
     * player, or the player that was the main player until the new request parked its Direct
     * session and put an empty player in its place.
     */
    private static boolean followsOutgoing(Object outgoing) throws Exception {
        Object current = field("player");
        return outgoing == current || PlaybackStart.replacedByParking(outgoing, current);
    }

    private static boolean matchesRow(Pending candidate, Object outgoing, Object state, int index,
                                      int outgoingId, String query) {
        return candidate != null && candidate.outgoing == outgoing && candidate.state == state
                && candidate.index == index && candidate.outgoingId == outgoingId && candidate.query.equals(query)
                && candidate.bearer.equals(NbStream.bearer()) && candidate.account.equals(NativePrefetch.account());
    }

    private static boolean isStillNext(Pending candidate) {
        try {
            if (directFallback != candidate || candidate.outgoing != field("player")
                    || candidate.state != field("boundState")
                    || Boolean.TRUE.equals(PlaybackReflect.value(PlaybackReflect.call(candidate.state, "getRepeat")))) return false;
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(candidate.state, "getQueue"));
            int id = ((Number) PlaybackReflect.value(PlaybackReflect.call(candidate.state, "getSongId"))).intValue();
            int index = ((Number) PlaybackReflect.value(PlaybackReflect.call(candidate.state, "getSongIndex"))).intValue();
            int next = nextIndex(queue, id, index, candidate.state);
            return next >= 0 && matchesRow(candidate, candidate.outgoing, candidate.state, next, id,
                    DownloadReuse.text(queue.get(next), "getUrl"));
        } catch (Exception ignored) { return false; }
    }

    /**
     * Drops the crossfade records that refer to [player] once it is released, so an old standby,
     * failure or Direct fallback record does not keep a released player reachable. When the
     * released player is the incoming side of a blend that was never promoted (a cancelled blend),
     * the blend's fade stops and the stream source and protected cache entry that the standby
     * still owns are released here, because no other owner took them. Main thread.
     */
    public static void retire(Object player) {
        if (player == null) return;
        Pending p = adopted;
        if (p != null) {
            if (p.player == player) {
                adopted = null;
                if (!p.transferred) abandon(p);
            } else if (p.outgoing == player) p.outgoing = null;
        }
        Fade fade = fading;
        if (fade != null && fade.track.player == player) {
            MAIN.removeCallbacks(fade);
            fading = null;
        }
        Pending f = failed;
        if (f != null && (f.outgoing == player || f.player == player)) failed = null;
        Pending d = directFallback;
        if (d != null && (d.outgoing == player || d.player == player)) directFallback = null;
    }

    /** Releases what an adopted standby still owns when its blend ends without a promotion. */
    private static void abandon(Pending p) {
        Fade fade = fading;
        if (fade != null && fade.track == p) {
            MAIN.removeCallbacks(fade);
            fading = null;
        }
        if (p.directAsset != null && p.player instanceof androidx.media3.exoplayer.ExoPlayer direct) {
            PlaybackStart.DirectPcmTap.discardStandbyCapture(direct);
        }
        if (p.streamSource != null) {
            try { p.streamSource.close(); } catch (Exception ignored) { }
            p.streamSource = null;
        }
        // Only this standby's own hold ends; an outgoing player that plays the same song keeps
        // its hold on the shared key.
        com.music.spotui.cache.PlaybackCache.INSTANCE.drop(p.cacheHold);
        p.cacheHold = null;
        p.cacheKey = null;
        Log.i("SpotishitCrossfade", "released the incoming standby of a cancelled blend");
    }

    public static void cancel() {
        epoch++;
        if (fading != null) MAIN.removeCallbacks(fading);
        fading = null;
        Pending old = pending; pending = null;
        if (old != null) {
            if (old.player != null) {
                if (old.directAsset != null && old.player instanceof androidx.media3.exoplayer.ExoPlayer direct) {
                    PlaybackStart.DirectPcmTap.discardStandbyCapture(direct);
                }
                try { ((Map<?, ?>) field("nativeIdentityByPlayer")).remove(old.player); } catch (Exception ignored) { }
                try { PlaybackReflect.call(old.player, "release"); } catch (Exception ignored) { }
            }
            if (old.streamSource != null) {
                try { old.streamSource.close(); } catch (Exception ignored) { }
                old.streamSource = null;
            }
            com.music.spotui.cache.PlaybackCache.INSTANCE.drop(old.cacheHold);
            old.cacheHold = null;
        }
    }

    private static Object owner() throws Exception { return PlaybackReflect.owner(OWNER); }
    private static Object field(String name) throws Exception { return PlaybackReflect.field(ownerClass(), name); }
    private static void set(String name, Object value) throws Exception {
        Field field = ownerClass().getDeclaredField(name); field.setAccessible(true); field.set(null, value);
    }
    /** The playback owner's class, looked up once: the watch reads its fields on every tick. */
    private static volatile Class<?> ownerClass;
    private static Class<?> ownerClass() throws ClassNotFoundException {
        Class<?> type = ownerClass;
        if (type == null) { type = Class.forName(OWNER); ownerClass = type; }
        return type;
    }
    private static long number(Object object, String method) throws Exception { return ((Number) PlaybackReflect.call(object, method)).longValue(); }
    static long prepareWindow(int fade) { return CrossfadeTiming.prepareWindow(fade); }

    public static Object directPlayer() {
        return nativeOwns() && adopted.directAsset != null ? adopted.player : null;
    }

    public static boolean nativeOwns() {
        try {
            Pending p = adopted;
            if (p == null || p.player != field("player") || !p.query.equals(field("currentRequest"))
                    || !p.bearer.equals(NbStream.bearer()) || !p.account.equals(NativePrefetch.account())) return false;
            if (ProviderBridge.current().browserActive()) return false;
            return true;
        } catch (Exception ignored) { return false; }
    }
    public static String source() { return nativeOwns() && !adopted.source.isEmpty() ? adopted.source : null; }
    public static String quality() { return nativeOwns() ? adopted.quality : null; }
    public static String directAsset() {
        return directPlayer() != null ? adopted.directAsset.assetId : null;
    }

    public static void swapped() {
        closeOutgoingAttempt();
        // The shared effect follows the queue's current song; it is evaluated again for the
        // promoted player.
        SoundFx.poke();
        Pending p = adopted;
        if (p == null) return;
        try {
            if (p.player != field("player")) return;
            set("currentRequest", p.query);
            NativePrefetch.claim(p.query);
            com.music.spotui.di.SongPlayer.INSTANCE.adoptCrossfadePluginSource(
                    p.query,
                    p.cachedLocal ? null : p.providerId,
                    p.source == null ? "" : p.source,
                    p.quality == null ? "" : p.quality,
                    p.cacheKey,
                    p.streamSource,
                    p.cachedLocal);
            p.streamSource = null;
            p.transferred = true;
            // The main player now holds the key; the standby's own hold ends.
            com.music.spotui.cache.PlaybackCache.INSTANCE.drop(p.cacheHold);
            p.cacheHold = null;
            if (p.phoneStream != null) com.music.spotui.di.SongPlayer.INSTANCE.adoptPhoneLanStandby(p.query);
            if (p.directAsset != null) {
                ProtectedCodec.remember((androidx.media3.exoplayer.ExoPlayer) p.player);
                PlaybackStart.adoptDirectStandby(
                        (androidx.media3.exoplayer.ExoPlayer) p.player, p.query,
                        DownloadReuse.text(p.song, "getSpotifyTrackId"), p.directAsset.assetId, p.bearer,
                        PlaybackReflect.call(p.bundle, "getFilter"), PlaybackReflect.call(p.bundle, "getVisualizer"),
                        ((com.music.spotui.di.SongPlayer.NativePlaybackIdentity) p.identity).getToken());
            }
            int songId = (int) number(p.song, "getId");
            PlaybackReflect.call(p.state, "updateSongState", DownloadReuse.text(p.song, "getCoverUri"), DownloadReuse.text(p.song, "getTitle"),
                    DownloadReuse.text(p.song, "getSinger"), true, songId, p.index, DownloadReuse.text(p.song, "getAlbum"));
            Context appContext = (Context) field("appCtx");
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(p.state, "getQueue"));
            if (appContext != null && queue != null) {
                // The crossfade has committed: the incoming song plays.
                PlaybackStart.next(appContext, queue, songId, true);
            }
            Log.i("SpotishitCrossfade", "committed source=" + p.source + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
        } catch (Exception error) { Log.w("SpotishitCrossfade", "metadata handoff " + error.getClass().getSimpleName()); }
    }

    /**
     * Closes the Direct attempt that observed the outgoing player, after its player was detached
     * (see PlaybackStart.detachOutgoingDirectForCrossfade), so it no longer reports on the
     * player that replaced it. Main thread.
     */
    public static void closeOutgoingAttempt() {
        try {
            Object attempt = PlaybackReflect.field(ProtectedSpotify.class, "active");
            if (attempt != null) {
                PlaybackReflect.call(attempt, "close", false);
                Field active = ProtectedSpotify.class.getDeclaredField("active"); active.setAccessible(true); active.set(null, null);
            }
        } catch (Exception error) { Log.i("SpotishitCrossfade", "outgoing observer " + error.getClass().getSimpleName()); }
    }

    /** Tick interval while paused, and the longest wait while far from the end of a song. */
    /** Remaining time from which the next song is prepared ahead (see ahead()). */
    private static final long AHEAD_WINDOW_MS = 45000L;

    private static void tick() {
        MAIN.removeCallbacks(TICK);
        long delay = -1L;
        try {
            Object owner = owner();
            Context context = (Context) field("appCtx");
            Object outgoing = field("player"), state = field("boundState");
            if (context == null || outgoing == null || state == null) { cancel(); return; }
            com.music.spotui.automix.Automix.observe(outgoing);
            com.music.spotui.automix.Automix.observe(field("secondaryPlayer"));
            if (Boolean.TRUE.equals(field("isCrossfading"))) { delay = 500L; return; }
            // Preserve the prepared standby while SongPlayer is starting a handoff to it.
            Pending waiting = pending;
            if (waiting != null && waiting.outgoing == outgoing && waiting.query != null
                    && waiting.query.equals(field("currentRequest"))
                    && com.music.spotui.di.SongPlayer.INSTANCE.getAwaitingStart()) {
                delay = 100L;
                return;
            }
            // Nothing to prepare while paused; playback start/resume calls watch() via listener.
            if (!Boolean.TRUE.equals(PlaybackReflect.call(outgoing, "getPlayWhenReady"))) { cancel(); return; }
            // On the TV build the standby follows the same order as a normal start: the paired
            // phone is asked first (see resolve), so crossfade and gapless starts work while the
            // phone serves the songs, and a song the phone hands back is prepared through Direct.
            ahead(context, outgoing, state);
            int fade = ((Number) PlaybackReflect.stat("com.music.spotui.data.preferences.SettingsPrefKt", "getCrossfadeMs", context)).intValue();
            // Automix blends songs even with Crossfade off; the Crossfade length is then its longest blend.
            boolean automix = com.music.spotui.automix.Automix.metering;
            if (automix && fade <= 0) fade = com.music.spotui.automix.AutomixPlanner.DEFAULT_FADE_MS;
            fade = SoundFx.fade(context, fade, state);
            automix = automix && fade > 0;
            // Automix may start a blend up to a minute before the end, so the standby is prepared earlier.
            int window = automix ? com.music.spotui.automix.Automix.window(fade) : fade;
            if (Boolean.TRUE.equals(PlaybackReflect.value(PlaybackReflect.call(state, "getRepeat")))
                    || Boolean.TRUE.equals(PlaybackReflect.call(owner, "webPlaybackActive"))) {
                delay = CrossfadeTiming.MAX_PLAYING_WAIT_MS;
                cancel();
                return;
            }
            if (!Boolean.TRUE.equals(PlaybackReflect.call(outgoing, "getPlayWhenReady"))) { cancel(); return; }
            long duration = number(outgoing, "getDuration"), position = number(outgoing, "getCurrentPosition");
            if (duration <= 0 || position < 0) { delay = 500L; return; }
            long remaining = duration - position;
            // While the screen is on, prepare the next track eagerly after 1.5 s for instant skips.
            // While the screen is off, wait for the normal prepare window so a second ExoPlayer,
            // decoder, and audio sink are not held alive throughout pocket playback.
            boolean eagerStandby = !com.music.spotui.BuildConfig.IS_TV
                    && !com.music.spotui.cache.BackgroundBudget.lowEndDevice(context)
                    && com.music.spotui.lyrics.SpicyPerformance.screenInteractive();
            if (!CrossfadeTiming.shouldPrepareStandby(window, position, remaining, true, eagerStandby)) {
                delay = CrossfadeTiming.nextPlayingDelayMs(
                        window, position, remaining, AHEAD_WINDOW_MS, eagerStandby, false, false);
                cancel();
                return;
            }
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(state, "getQueue"));
            int id = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongId"))).intValue();
            int index = -1;
            try { index = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongIndex"))).intValue(); }
            catch (Exception ignored) { }
            if (index < 0 || index >= queue.size() || number(queue.get(index), "getId") != id) {
                index = -1;
                for (int i = 0; i < queue.size(); i++) if (number(queue.get(i), "getId") == id) { index = i; break; }
            }
            // After the last row the list ends, unless Repeat list starts it again from the top.
            int nextRow = index < 0 ? -1 : followingRow(queue.size(), index, state);
            if (nextRow < 0) {
                delay = CrossfadeTiming.MAX_PLAYING_WAIT_MS;
                cancel();
                return;
            }
            Object song = queue.get(nextRow);
            String query = DownloadReuse.text(song, "getUrl");
            Pending p = pending;
            if (p != null && !matchesRow(p, outgoing, state, nextRow, id, query)) { cancel(); p = null; }
            if (!matchesRow(failed, outgoing, state, nextRow, id, query)) failed = null;
            Pending fallback = directFallback;
            if (matchesRow(fallback, outgoing, state, nextRow, id, query)
                    && !DirectDeviceVerdict.unavailable(context)) {
                if (p == null && song instanceof com.music.spotui.data.entity.SongsModel model) {
                    DirectPreload.INSTANCE.offer(context, model, remaining, fallback.directOffer, () -> isStillNext(fallback));
                    Object asset = fallback.directOffer.preparedAsset();
                    if (asset instanceof ProtectedPreparation.Result prepared && !fallback.directStandbyAttempted
                            && !PlaybackStart.isInBackoff() && isStillNext(fallback)) {
                        if (ProtectedWebAuth.current(fallback.bearer) != null) {
                            fallback.directStandbyAttempted = true;
                            prepareDirect(context, fallback, prepared);
                            p = pending;
                        } else if (!fallback.directAuthRequested) {
                            fallback.directAuthRequested = true;
                            ProtectedAuthBootstrap.ensure(
                                    context, fallback.bearer, () -> isStillNext(fallback),
                                    ready -> { if (Boolean.TRUE.equals(ready)) watch(); },
                                    msg -> { }, true);
                        }
                    }
                }
            } else {
                directFallback = null;
            }
            if (p == null && CrossfadeTiming.shouldPrepareStandby(window, position, remaining, true, eagerStandby)
                    && !(matchesRow(failed, outgoing, state, nextRow, id, query)
                        && SystemClock.elapsedRealtime() - failedAt < retryGapMs())) {
                p = new Pending(); p.outgoing = outgoing; p.state = state; p.song = song; p.query = query; p.index = nextRow;
                p.outgoingId = id;
                p.epoch = epoch; p.begun = SystemClock.elapsedRealtime(); p.bearer = NbStream.bearer(); p.account = NativePrefetch.account();
                pending = p;
                Pending preparing = p;
                Thread thread = new Thread(() -> resolve(context, preparing), "Spotishit-crossfade-prepare");
                thread.setDaemon(true); thread.start();
            }
            if (p != null && p.player != null && PlaybackReflect.call(p.player, "getPlayerError") instanceof Throwable error) {
                failure(p, error);
                delay = CrossfadeTiming.MAX_PLAYING_WAIT_MS;
                return;
            }
            boolean standbyReady = p != null && p.ready && p.player != null && number(p.player, "getPlaybackState") == 3;
            if (p != null && SystemClock.elapsedRealtime() - p.begun > 28000L && !standbyReady) {
                failure(p, new IllegalStateException("incoming preparation timed out"));
                delay = CrossfadeTiming.MAX_PLAYING_WAIT_MS;
                return;
            }
            if (automix) {
                boolean playingNow = Boolean.TRUE.equals(PlaybackReflect.call(outgoing, "isPlaying"));
                com.music.spotui.automix.Automix.Decision mix = com.music.spotui.automix.Automix.decide(
                        outgoing, queue.get(index), song, fade, duration, position, standbyReady);
                // Move the standby to where the next song will start, so the blend begins from buffered audio.
                if (p != null && p.ready && p.player != null && p.directAsset == null && !mix.startNow
                        && mix.incomingStartMs != p.automixStart) {
                    p.automixStart = mix.incomingStartMs;
                    p.begun = SystemClock.elapsedRealtime();
                    PlaybackReflect.call(p.player, "seekTo", mix.incomingStartMs);
                    standbyReady = false;
                }
                // A blend that is due waits for the standby in short steps.
                delay = mix.startNow ? 100L : mix.delayMs;
                if (p != null && standbyReady && playingNow && mix.startNow) {
                    com.music.spotui.automix.TransitionTiming timing = mix.timing;
                    // A Direct standby cannot be moved, so it starts at its own beginning.
                    if (timing != null && p.directAsset != null) timing = timing.copy(timing.getStyle(), timing.getMixOutAtMs(),
                            timing.getFadeMs(), 0L, timing.getIncomingEntry(), timing.getBeatMs(), timing.getIncomingSpeed());
                    start(context, p, Math.max(1, mix.fadeMs), p.directAsset == null ? mix.incomingStartMs : 0L, mix.bassSwap, timing);
                    delay = 500L;
                }
                return;
            }
            // The chosen style decides when the blend starts: a cut or a tape stop comes later
            // than a fade of the same length.
            com.music.spotui.automix.TransitionTiming timing = com.music.spotui.automix.Transitions.timing(
                    null, null, null, duration, fade, fade, 0L);
            int lead = (int) Math.max(1L, duration - timing.getMixOutAtMs());
            if (fade > 0) com.music.spotui.automix.Transitions.announce(timing, duration);
            delay = CrossfadeTiming.nextPlayingDelayMs(
                    fade > 0 ? lead : fade, position, remaining, AHEAD_WINDOW_MS, eagerStandby, p != null, standbyReady);
            boolean playing = Boolean.TRUE.equals(PlaybackReflect.call(outgoing, "isPlaying"));
            if (p != null && fade > 0 && CrossfadeTiming.shouldStart(lead, remaining, standbyReady, playing)) {
                int length = (int) Math.max(1, Math.min(timing.getFadeMs(), remaining));
                start(context, p, length, 0L, false, timing.copy(timing.getStyle(), position, length, 0L,
                        timing.getIncomingEntry(), timing.getBeatMs(), 1f));
                delay = 500L;
            }
        } catch (Throwable error) { Log.w("SpotishitCrossfade", "watch " + error.getClass().getSimpleName()); cancel(); }
        finally { if (delay > 0L) MAIN.postDelayed(TICK, delay); }
    }

    /**
     * Moves the current song to a few seconds before its next blend, so the listener can hear the
     * transition right away (Settings › Sound › Transitions). Returns false when nothing is playing,
     * no song follows, blends are off or a blend already runs. Main thread.
     */
    public static boolean hearNext(Context context) {
        try {
            if (Boolean.TRUE.equals(field("isCrossfading"))) return false;
            if (!(field("player") instanceof androidx.media3.exoplayer.ExoPlayer player) || !player.getPlayWhenReady()) return false;
            Object state = field("boundState");
            if (state == null || Boolean.TRUE.equals(PlaybackReflect.value(PlaybackReflect.call(state, "getRepeat")))) return false;
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(state, "getQueue"));
            int id = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongId"))).intValue();
            int index = -1;
            try { index = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongIndex"))).intValue(); }
            catch (Exception ignored) { }
            if (queue == null || nextIndex(queue, id, index, state) < 0) return false;
            long duration = player.getDuration(), position = player.getCurrentPosition();
            if (duration <= 0 || duration == androidx.media3.common.C.TIME_UNSET) return false;
            int fade = ((Number) PlaybackReflect.stat("com.music.spotui.data.preferences.SettingsPrefKt", "getCrossfadeMs", context)).intValue();
            if (com.music.spotui.automix.Automix.metering && fade <= 0) fade = com.music.spotui.automix.AutomixPlanner.DEFAULT_FADE_MS;
            fade = SoundFx.fade(context, fade, state);
            if (fade <= 0) return false;
            com.music.spotui.automix.Transitions.Upcoming next = com.music.spotui.automix.Transitions.getUpcoming();
            long mixOut = next != null && next.getDurationMs() == duration ? next.getMixOutAtMs()
                    : com.music.spotui.automix.Transitions.timing(null, null, null, duration, fade, fade, 0L).getMixOutAtMs();
            long target = Math.max(0L, mixOut - 6_000L);
            if (target > position) com.music.spotui.di.SongPlayer.INSTANCE.seekTo(target);
            watch();
            return true;
        } catch (Exception error) {
            Log.i("SpotishitCrossfade", "hear next " + error.getClass().getSimpleName());
            return false;
        }
    }

    static int nextIndex(List<?> queue, int id, int index, Object state) throws Exception {
        if (index < 0 || index >= queue.size() || number(queue.get(index), "getId") != id) {
            index = -1;
            for (int i = 0; i < queue.size(); i++) if (number(queue.get(i), "getId") == id) { index = i; break; }
        }
        return index < 0 ? -1 : followingRow(queue.size(), index, state);
    }

    /**
     * The row that plays after [index] in a list of [size] rows: the next row, or after the last
     * row the first one while Repeat list is on, otherwise -1 because the list ends there.
     */
    static int followingRow(int size, int index, Object state) {
        if (index + 1 < size) return index + 1;
        boolean repeatList = state instanceof com.music.spotui.di.CurrentSongState
                && ((com.music.spotui.di.CurrentSongState) state).getRepeatList();
        return repeatList && size > 1 ? 0 : -1;
    }

    private static void ahead(Context context, Object player, Object state) {
        try {
            if (!Boolean.TRUE.equals(PlaybackReflect.call(player, "getPlayWhenReady"))) return;
            long duration = number(player, "getDuration"), position = number(player, "getCurrentPosition");
            if (duration <= 0 || position < 0 || duration - position > 45000L) return;
            if (Boolean.TRUE.equals(PlaybackReflect.value(PlaybackReflect.call(state, "getRepeat")))) return;
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(state, "getQueue"));
            int id = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongId"))).intValue();
            int index = -1;
            try { index = ((Number) PlaybackReflect.value(PlaybackReflect.call(state, "getSongIndex"))).intValue(); }
            catch (Exception ignored) { }
            int next = nextIndex(queue, id, index, state);
            if (next < 0) return;
            Object song = queue.get(next);
            String key = field("currentRequest") + "|" + DownloadReuse.text(song, "getUrl") + "|" + System.identityHashCode(queue);
            if (key.equals(ahead)) return;
            ahead = key;
            NativePrefetch.offer(java.util.Collections.singletonList(song), context, true);
        } catch (Throwable ignored) { }
    }

    private static void resolve(Context context, Pending p) {
        try {
            com.music.spotui.data.entity.SongsModel model = (com.music.spotui.data.entity.SongsModel) p.song;
            String path = com.music.spotui.data.preferences.DownloadCacheKt.savedPlaybackPath(context, model, p.query);
            p.source = "Downloaded";
            String id = DownloadReuse.text(p.song, "getSpotifyTrackId");
            if (path == null || path.isEmpty()) {
                String cachedPath = com.music.spotui.di.SongPlayer.INSTANCE.savedDirectCachePathForStart(context, model);
                if (cachedPath != null && !cachedPath.isEmpty()) {
                    // A Direct playback-cache copy is labelled as the normal start path labels
                    // it ("Direct", "Cached"), never as a download the user saved.
                    path = cachedPath;
                    p.source = "Direct";
                    p.providerId = com.music.spotui.plugin.host.registry.ProviderDefaults.DIRECT_ID;
                    p.cachedLocal = true;
                }
            }
            if ((path == null || path.isEmpty()) && com.music.spotui.BuildConfig.IS_TV
                    && com.music.spotui.tvsync.PhoneStreamClient.INSTANCE.available(context)) {
                // A normal start on the TV asks the paired phone, which streams the song with its
                // own sources. The standby does the same, so it never uses a source of the TV that
                // the phone's order would not reach. When the phone answers that the next source
                // in the order is Direct, which plays only on the device itself, the TV prepares
                // the song through its own Direct path below (see the directFallback branch in tick).
                com.music.spotui.tvsync.ConfirmedPhoneStream stream =
                        com.music.spotui.tvsync.PhoneStreamClient.INSTANCE.open(context, model);
                if (stream != null) {
                    MAIN.post(() -> preparePhone(context, p, stream));
                    return;
                }
                com.music.spotui.tvsync.PhoneStreamClient.Declined declined =
                        com.music.spotui.tvsync.PhoneStreamClient.INSTANCE.declinedFor(id);
                boolean directNext = declined != null && com.music.spotui.plugin.host.registry.ProviderDefaults.DIRECT_ID
                        .equals(declined.getNext());
                MAIN.post(() -> {
                    if (pending == p) {
                        markFailed(p);
                        if (directNext) rememberDirectFallback(p);
                        cancel();
                    }
                });
                return;
            }
            if (path == null || path.isEmpty()) {
                if (PluginRoutes.INSTANCE.streamRouted()) {
                    com.music.spotui.di.SongPlayer.StandbyResolution resolution =
                            com.music.spotui.di.SongPlayer.INSTANCE.resolvePluginStandby(context, model, p.query);
                    com.music.spotui.di.SongPlayer.PluginStandby standby = resolution.getStandby();
                    if (standby != null) {
                        MAIN.post(() -> preparePlugin(context, p, standby));
                        return;
                    }
                    MAIN.post(() -> {
                        if (pending == p) {
                            markFailed(p);
                            if (resolution.getNoteBurnerFailed()) rememberDirectFallback(p);
                            cancel();
                        }
                    });
                    return;
                }
                if (id.matches("[A-Za-z0-9]{22}")) { path = NativePrefetch.path(context, p.song); p.source = "Spotify"; }
                if (path == null && id.matches("[A-Za-z0-9]{22}") && context.getSharedPreferences("spotify_protected", 0).getBoolean("enabled", true)) {
                    MAIN.post(() -> {
                        if (pending == p) {
                            markFailed(p);
                            cancel();
                        }
                    });
                    return;
                }
                if (path == null) { path = (String) suspend(owner(), "resolveStreamUrl", p.query, context, false); p.source = ""; }
            }
            if (path == null || path.isEmpty()) throw new IllegalStateException("no incoming source");
            String resolved = path;
            MAIN.post(() -> prepare(context, p, resolved));
        } catch (Throwable error) { MAIN.post(() -> failure(p, error)); }
    }

    private static void preparePlugin(Context context, Pending p, com.music.spotui.di.SongPlayer.PluginStandby standby) {
        if (pending != p || p.epoch != epoch || !p.bearer.equals(NbStream.bearer()) || !p.account.equals(NativePrefetch.account())) {
            standby.close();
            return;
        }
        try {
            p.providerId = standby.getProviderId();
            p.source = standby.getProviderDisplayName();
            p.quality = standby.getQualityLabel();
            p.cacheKey = standby.getCacheKey();
            p.cacheHold = standby;
            p.streamSource = standby.getStreamSource();
            p.bundle = PlaybackReflect.call(owner(), "createPlayerWithFilter", context, false);
            p.player = PlaybackReflect.call(p.bundle, "getPlayer");
            p.identity = PlaybackReflect.call(owner(), "newNativePlaybackIdentity", p.query, (int) number(p.song, "getId"));
            ((Map<Object, Object>) field("nativeIdentityByPlayer")).put(p.player, p.identity);
            boolean cachedStandby = p.cacheKey != null
                    && com.music.spotui.cache.PlaybackCache.INSTANCE.isFullyCached(context, p.cacheKey);
            com.music.spotui.di.SongPlayer.markPlayerLocality((androidx.media3.exoplayer.ExoPlayer) p.player, cachedStandby);
            SoundFx.prepareTrack(context, (androidx.media3.exoplayer.ExoPlayer) p.player, p.song);
            PlaybackReflect.call(p.player, "setVolume", 0f);
            PlaybackReflect.call(p.player, "setPlayWhenReady", false);
            ((androidx.media3.exoplayer.ExoPlayer) p.player).setMediaSource(standby.getMediaSource());
            PlaybackReflect.call(p.player, "prepare");
            p.ready = true;
            Log.i("SpotishitCrossfade", "prepared extension standby source=" + p.source
                    + " provider=" + p.providerId + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
        } catch (Throwable error) {
            standby.close();
            p.streamSource = null;
            failure(p, error);
        }
    }

    /** Prepares the standby from the paired phone's stream (TV build only). */
    private static void preparePhone(Context context, Pending p, com.music.spotui.tvsync.ConfirmedPhoneStream stream) {
        if (pending != p || p.epoch != epoch || !p.bearer.equals(NbStream.bearer()) || !p.account.equals(NativePrefetch.account())) return;
        try {
            p.phoneStream = stream;
            p.source = "Phone · " + stream.getPhoneName();
            p.quality = stream.getQualityLabel();
            p.bundle = PlaybackReflect.call(owner(), "createPlayerWithFilter", context, false);
            p.player = PlaybackReflect.call(p.bundle, "getPlayer");
            p.identity = PlaybackReflect.call(owner(), "newNativePlaybackIdentity", p.query, (int) number(p.song, "getId"));
            ((Map<Object, Object>) field("nativeIdentityByPlayer")).put(p.player, p.identity);
            androidx.media3.exoplayer.ExoPlayer player = (androidx.media3.exoplayer.ExoPlayer) p.player;
            com.music.spotui.di.SongPlayer.markPlayerLocality(player, false);
            SoundFx.prepareTrack(context, player, p.song);
            player.setVolume(0f);
            player.setPlayWhenReady(false);
            player.setMediaSource(com.music.spotui.di.SongPlayer.INSTANCE.phoneLanStandbySource(
                    stream, (com.music.spotui.di.SongPlayer.NativePlaybackIdentity) p.identity));
            player.prepare();
            p.ready = true;
            Log.i("SpotishitCrossfade", "prepared phone standby source=" + p.source
                    + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
        } catch (Throwable error) {
            p.phoneStream = null;
            failure(p, error);
        }
    }

    private static void prepare(Context context, Pending p, String path) {
        if (pending != p || p.epoch != epoch || !p.bearer.equals(NbStream.bearer()) || !p.account.equals(NativePrefetch.account())) return;
        try {
            p.quality = p.source.equals("Spotify") ? "AAC" : p.cachedLocal ? "Cached" : "";
            if (p.source.equals("Downloaded")) {
                String extension = path.substring(path.lastIndexOf('.') + 1).toUpperCase(java.util.Locale.ROOT);
                if (extension.matches("MP3|M4A|FLAC|OGG|OPUS|WAV|AAC")) p.quality = extension;
            }
            p.bundle = PlaybackReflect.call(owner(), "createPlayerWithFilter", context, false);
            p.player = PlaybackReflect.call(p.bundle, "getPlayer");
            p.identity = PlaybackReflect.call(owner(), "newNativePlaybackIdentity", p.query, (int) number(p.song, "getId"));
            ((Map<Object, Object>) field("nativeIdentityByPlayer")).put(p.player, p.identity);
            boolean localStandby = path.startsWith("/") || path.startsWith("file://") || path.startsWith("content://");
            com.music.spotui.di.SongPlayer.markPlayerLocality((androidx.media3.exoplayer.ExoPlayer) p.player, localStandby);
            SoundFx.prepareTrack(context, (androidx.media3.exoplayer.ExoPlayer) p.player, p.song);
            Object item = PlaybackReflect.call(owner(), "buildMediaItem", path, null, p.identity);
            item = StandbyDirect.metadata(item, p.song);
            PlaybackReflect.call(p.player, "setVolume", 0f);
            PlaybackReflect.call(p.player, "setPlayWhenReady", false);
            PlaybackReflect.call(p.player, "setMediaItem", item);
            PlaybackReflect.call(p.player, "prepare");
            p.ready = true;
            Log.i("SpotishitCrossfade", "prepared source=" + p.source + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
        } catch (Throwable error) { failure(p, error); }
    }

    private static void prepareDirect(Context context, Pending failedExtension, ProtectedPreparation.Result asset) {
        Pending p = new Pending();
        p.outgoing = failedExtension.outgoing;
        p.outgoingId = failedExtension.outgoingId;
        p.state = failedExtension.state;
        p.song = failedExtension.song;
        p.query = failedExtension.query;
        p.index = failedExtension.index;
        p.bearer = failedExtension.bearer;
        p.account = failedExtension.account;
        p.epoch = epoch;
        p.begun = SystemClock.elapsedRealtime();
        p.providerId = com.music.spotui.plugin.host.registry.ProviderDefaults.DIRECT_ID;
        p.source = "Direct";
        p.quality = "AAC";
        p.directAsset = asset;
        pending = p;
        try {
            ProtectedCodec.creating(true);
            try {
                p.bundle = PlaybackReflect.call(owner(), "createPlayerWithFilter", context, false);
            } finally {
                ProtectedCodec.creating(false);
            }
            androidx.media3.exoplayer.ExoPlayer player = (androidx.media3.exoplayer.ExoPlayer)
                    PlaybackReflect.call(p.bundle, "getPlayer");
            p.player = player;
            p.identity = PlaybackReflect.call(owner(), "newNativePlaybackIdentity", p.query, (int) number(p.song, "getId"));
            ((Map<Object, Object>) field("nativeIdentityByPlayer")).put(player, p.identity);
            com.music.spotui.di.SongPlayer.markPlayerLocality(player, false);
            SoundFx.prepareTrack(context, player, p.song);
            player.setVolume(0f);
            player.setPlayWhenReady(false);
            Object item = PlaybackReflect.call(owner(), "buildMediaItem", asset.cdn, "audio/mp4", p.identity);
            StandbyDirect.prepare(context, player, StandbyDirect.metadata(item, p.song), asset, p.bearer, p.song, p.query);
            PlaybackStart.DirectPcmTap.beginStandbyCapture(player, context, p.query, p.song);
            player.prepare();
            p.ready = true;
            Log.i("SpotishitCrossfade", "preparing Direct standby track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
        } catch (Throwable error) { failure(p, error); }
    }

    private static void start(Context context, Pending p, int fade) throws Exception {
        start(context, p, fade, 0L, false, null);
    }

    /**
     * Starts the standby player at [from] and blends it in over [fade] milliseconds in the style
     * of [timing] (a plain fade when it is null). With [bassSwap] the two songs exchange their low
     * ends in the middle of the blend (Automix).
     */
    private static void start(Context context, Pending p, int fade, long from, boolean bassSwap,
                              com.music.spotui.automix.TransitionTiming timing) throws Exception {
        try { PlaybackReflect.call(PlaybackReflect.owner("com.music.spotui.di.SpotifyWebPlayer"), "beginNativeHandoff"); }
        catch (Exception error) { Log.i("SpotishitCrossfade", "browser handoff " + error.getClass().getSimpleName()); }
        set("isCrossfading", true);
        set("secondaryPlayer", p.player);
        set("secondaryPlayerFilter", PlaybackReflect.call(p.bundle, "getFilter"));
        set("secondaryPlayerVisualizer", PlaybackReflect.call(p.bundle, "getVisualizer"));
        SoundFx.prepareTrack(context, (androidx.media3.exoplayer.ExoPlayer) p.player, p.song);
        // At a track boundary the standby may use hardware offload like a player started directly;
        // the choice is made now, while it is still paused. An overlap keeps decoded audio.
        if (fade <= 0 && !bassSwap) {
            stopSkippedOutgoing(p);
            com.music.spotui.di.SongPlayer.prepareBoundaryOffload(context, (androidx.media3.exoplayer.ExoPlayer) p.player);
        }
        if (p.directAsset == null) {
            com.music.spotui.automix.Automix.expect(p.player, from);
            PlaybackReflect.call(p.player, "seekTo", from);
        }
        com.music.spotui.automix.TransitionStyle style = blendStyle(fade, bassSwap, timing);
        if (style.getShapesSound() && !effectsReady()) {
            // The outgoing song's audio does not pass the transition processor (for example a
            // high-resolution file, or a player started before the style was chosen), so an
            // effect would leave it at full level over the incoming song. A fade is used instead.
            Log.i("SpotishitCrossfade", "style " + style.getId() + " needs decoded 16-bit audio; using a fade");
            style = com.music.spotui.automix.TransitionStyle.FADE;
        }
        float entry = timing == null || style != timing.getStyle() ? 0f : timing.getIncomingEntry();
        boolean playsNow = timing == null || style != timing.getStyle() || timing.getPlaysFromStart();
        // Tempo match: the incoming song plays at the outgoing song's tempo during the blend.
        float speed = timing == null || fade <= 0 ? 1f : timing.getIncomingSpeed();
        if (Math.abs(speed - 1f) > 0.001f && p.player instanceof androidx.media3.exoplayer.ExoPlayer incoming) {
            SoundFx.tempo(incoming, speed);
        }
        if (playsNow) PlaybackReflect.call(p.player, "setPlayWhenReady", true);
        pending = null; adopted = p;
        if (fade > 0) com.music.spotui.automix.Transitions.used(style);
        com.music.spotui.automix.Transitions.clearUpcoming();
        double beatMs = timing == null ? 0d : timing.getBeatMs();
        fading = new Fade(p, fade, style, entry, playsNow, beatMs, speed);
        fading.run();
        Log.i("SpotishitCrossfade", "overlap started ms=" + fade + (from > 0 ? " from=" + from : "") + " style=" + style.getId()
                + (entry > 0 ? " entry=" + entry : "") + (Math.abs(speed - 1f) > 0.001f ? " speed=" + speed : "")
                + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
    }

    /** True when the outgoing player's transition processor is in its audio chain. */
    private static boolean effectsReady() {
        try {
            return field("currentPlayerFilter") instanceof com.music.spotui.audio.CrossfadeFilterAudioProcessor fx && fx.isActive();
        } catch (Exception ignored) { return false; }
    }

    /**
     * The style a blend of [fade] milliseconds uses. A handoff without overlap has none; Automix's
     * bass swap and the chosen style apply otherwise, and a style whose effect needs more room
     * than the blend has falls back to a fade.
     */
    private static com.music.spotui.automix.TransitionStyle blendStyle(int fade, boolean bassSwap,
                                                                       com.music.spotui.automix.TransitionTiming timing) {
        com.music.spotui.automix.TransitionStyle fadeStyle = com.music.spotui.automix.TransitionStyle.FADE;
        if (fade <= 0) return fadeStyle;
        com.music.spotui.automix.TransitionStyle style = timing == null ? (bassSwap
                ? com.music.spotui.automix.TransitionStyle.SWAP : fadeStyle) : timing.getStyle();
        switch (style) {
            case SWAP: case RISE: case FILTER: return fade >= 1_500 ? style : fadeStyle;
            case ECHO: return fade >= 1_200 ? style : fadeStyle;
            case BRAKE: return fade >= 1_000 ? style : fadeStyle;
            case SMART: return fadeStyle;
            default: return style;
        }
    }

    /**
     * A manual skip adopts the standby while the outgoing player is only paused, so its audio
     * track is still open. When that player may use hardware offload, its track can be an
     * offloaded one, and the platform keeps one offloaded stream per output: an incoming player
     * given offload while it is open can invalidate it or be invalidated by it. The outgoing
     * player is therefore stopped here, before the incoming one is configured and started;
     * finalizeCrossfade releases it afterwards as before. A player that played to the end of its
     * track, a parked Direct session (no longer the main player) and a Direct-owned player
     * (never offloaded, and possibly still capturing) are left as they are.
     */
    static void stopSkippedOutgoing(Pending p) {
        try {
            if (!(p.outgoing instanceof androidx.media3.exoplayer.ExoPlayer player) || p.outgoing != field("player")) return;
            if (player.getPlaybackState() == androidx.media3.common.Player.STATE_ENDED) return;
            if (player.getTrackSelectionParameters().audioOffloadPreferences.audioOffloadMode
                    == androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED) return;
            if (PlaybackStart.isDirectOwnedBy(player) || PlaybackStart.isDirectCodecScoped()) return;
            player.stop();
            Log.i("SpotishitCrossfade", "skipped outgoing player stopped before the standby starts");
        } catch (Throwable error) { Log.i("SpotishitCrossfade", "outgoing stop " + error.getClass().getSimpleName()); }
    }

    static float gain(float progress, boolean incoming) {
        return SoundFx.curve(progress, incoming);
    }

    /**
     * Runs one blend: every 20 ms it reads what the style sets at this point
     * (com.music.spotui.automix.Transitions.frame) and applies it to the two players, their
     * visualizers and their transition processors. Main thread.
     */
    private static final class Fade implements Runnable {
        final Pending track;
        final int duration;
        final com.music.spotui.automix.TransitionStyle style;
        final float entry;
        final double beatMs;
        final float speed;
        final int curve = SoundFx.curveMode();
        final long start = SystemClock.elapsedRealtime();
        final com.music.spotui.audio.CrossfadeFilterAudioProcessor outgoingFx, incomingFx;
        boolean incomingStarted, echoStarted;
        Fade(Pending track, int duration, com.music.spotui.automix.TransitionStyle style, float entry,
             boolean incomingStarted, double beatMs, float speed) {
            this.track = track; this.duration = duration; this.style = style; this.entry = entry;
            this.incomingStarted = incomingStarted; this.beatMs = beatMs; this.speed = speed;
            this.outgoingFx = processor("currentPlayerFilter");
            this.incomingFx = processor("secondaryPlayerFilter");
        }
        private static com.music.spotui.audio.CrossfadeFilterAudioProcessor processor(String name) {
            try {
                return field(name) instanceof com.music.spotui.audio.CrossfadeFilterAudioProcessor fx ? fx : null;
            } catch (Exception ignored) { return null; }
        }
        public void run() {
            try {
                if (fading != this) return;
                if (!Boolean.TRUE.equals(field("isCrossfading")) || field("secondaryPlayer") != track.player) {
                    // The blend ended elsewhere (cancelled or replaced): this fade no longer runs.
                    fading = null;
                    return;
                }
                boolean outgoingReady = Boolean.TRUE.equals(PlaybackReflect.call(track.outgoing, "getPlayWhenReady"));
                int outgoingState = (int) number(track.outgoing, "getPlaybackState");
                if (CrossfadeTiming.shouldAbortFadeForPausedOutgoing(duration, outgoingReady, outgoingState)) {
                    // The outgoing song stays: give back its full sound before the blend is dropped.
                    restoreOutgoing();
                    PlaybackReflect.call(owner(), "cancelCrossfade"); return;
                }
                float progress = duration <= 0 ? 1f : Math.min(1f, (SystemClock.elapsedRealtime() - start) / (float) duration);
                com.music.spotui.automix.TransitionFrame frame =
                        com.music.spotui.automix.Transitions.frame(style, progress, curve, entry);
                if (!incomingStarted && frame.getIncomingPlays()) {
                    incomingStarted = true;
                    PlaybackReflect.call(track.player, "setPlayWhenReady", true);
                }
                PlaybackReflect.call(track.outgoing, "setVolume", frame.getOutgoingVolume());
                PlaybackReflect.call(track.player, "setVolume", frame.getIncomingVolume());
                Object oldVisualizer = field("currentPlayerVisualizer");
                Object newVisualizer = field("secondaryPlayerVisualizer");
                if (oldVisualizer != null) PlaybackReflect.call(oldVisualizer, "setGain", frame.getOutgoingVolume() * frame.getOutgoingDry());
                if (newVisualizer != null) PlaybackReflect.call(newVisualizer, "setGain", frame.getIncomingVolume());
                filter(outgoingFx, frame.getOutgoingFilter());
                filter(incomingFx, frame.getIncomingFilter());
                if (outgoingFx != null) {
                    if (frame.getOutgoingEchoSend() > 0f || frame.getOutgoingDry() < 1f) {
                        if (!echoStarted) {
                            echoStarted = true;
                            outgoingFx.setEcho(com.music.spotui.automix.Transitions.echoDelayMs(beatMs), 0.55f);
                        }
                        outgoingFx.setEchoSend(frame.getOutgoingEchoSend());
                        outgoingFx.setEchoDry(frame.getOutgoingDry());
                    }
                    if (style == com.music.spotui.automix.TransitionStyle.BRAKE) outgoingFx.setRate(frame.getOutgoingRate());
                }
                if (progress < 1f) MAIN.postDelayed(this, 20L);
                else {
                    fading = null;
                    if (!incomingStarted) PlaybackReflect.call(track.player, "setPlayWhenReady", true);
                    // The incoming song keeps its full sound from here on; a filter left on would
                    // also keep it from hardware offload.
                    if (incomingFx != null) {
                        incomingFx.setEnabled(false);
                        incomingFx.clearEffects();
                    }
                    PlaybackReflect.call(owner(), "finalizeCrossfade");
                    if (Math.abs(speed - 1f) > 0.001f && track.player instanceof androidx.media3.exoplayer.ExoPlayer incoming) {
                        TempoReturn.begin(incoming, speed);
                    }
                }
            } catch (Throwable error) {
                Log.w("SpotishitCrossfade", "overlap " + error);
                try { restoreOutgoing(); } catch (Throwable ignored) { }
                try { PlaybackReflect.call(owner(), "cancelCrossfade"); } catch (Exception ignored) { cancel(); }
            }
        }
        /** Puts back the outgoing song's volume and sound when it keeps playing after all. */
        private void restoreOutgoing() throws Exception {
            if (outgoingFx != null) {
                outgoingFx.setEnabled(false);
                outgoingFx.clearEffects();
            }
            PlaybackReflect.call(track.outgoing, "setVolume", 1f);
        }
        private static void filter(com.music.spotui.audio.CrossfadeFilterAudioProcessor fx,
                                   com.music.spotui.automix.TransitionFilter filter) {
            if (fx == null) return;
            if (filter == null) {
                if (fx.getEnabled()) fx.setEnabled(false);
                return;
            }
            fx.setFilterType(filter.getHighPass() ? com.music.spotui.audio.BiquadFilter.FilterType.HIGH_PASS
                    : com.music.spotui.audio.BiquadFilter.FilterType.LOW_PASS);
            fx.setCutoffFrequencyHz(filter.getCutoffHz());
            fx.setEnabled(true);
        }
    }

    /**
     * Brings a song that played faster or slower for tempo match back to its own speed after the
     * blend, in small steps over about 16 seconds so the change is not heard. Main thread.
     */
    private static final class TempoReturn implements Runnable {
        private static final int STEPS = 8;
        private static final long STEP_MS = 2_000L;
        private static TempoReturn running;
        private final java.lang.ref.WeakReference<androidx.media3.exoplayer.ExoPlayer> player;
        private final float from;
        private int step;
        private TempoReturn(androidx.media3.exoplayer.ExoPlayer player, float from) {
            this.player = new java.lang.ref.WeakReference<>(player); this.from = from;
        }
        static void begin(androidx.media3.exoplayer.ExoPlayer player, float from) {
            if (running != null) MAIN.removeCallbacks(running);
            running = new TempoReturn(player, from);
            MAIN.postDelayed(running, STEP_MS);
        }
        public void run() {
            if (running != this) return;
            androidx.media3.exoplayer.ExoPlayer target = player.get();
            try {
                if (target == null || target != field("player")) { running = null; return; }
            } catch (Exception ignored) { running = null; return; }
            step++;
            float factor = step >= STEPS ? 1f : from + (1f - from) * step / (float) STEPS;
            SoundFx.tempo(target, factor);
            if (step < STEPS) MAIN.postDelayed(this, STEP_MS); else running = null;
        }
    }

    private static void failure(Pending p, Throwable error) {
        if (pending != p) return;
        markFailed(p);
        if (com.music.spotui.plugin.host.registry.ProviderDefaults.NOTEBURNER_ID.equals(p.providerId)) {
            rememberDirectFallback(p);
        }
        if (p.directAsset != null) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException http) {
                    PlaybackStart.noteRateLimitOrLicenseFailure(null, p.query, "Direct standby HTTP " + http.responseCode);
                    break;
                }
            }
        }
        Log.w("SpotishitCrossfade", "preparation " + error);
        cancel();
        // cancel() released the standby player; the failure record keeps only what a retry needs.
        p.player = null;
        p.bundle = null;
    }

    private static void rememberDirectFallback(Pending p) {
        if (!matchesRow(directFallback, p.outgoing, p.state, p.index, p.outgoingId, p.query)) directFallback = p;
    }

    /**
     * Records a failed preparation of the next row. Repeated failures of the same row are
     * counted, so that {@link #retryGapMs()} spaces the retries further apart.
     */
    private static void markFailed(Pending p) {
        boolean sameRow = matchesRow(failed, p.outgoing, p.state, p.index, p.outgoingId, p.query);
        failedStreak = sameRow ? Math.min(failedStreak + 1, 6) : 1;
        failed = p;
        failedAt = SystemClock.elapsedRealtime();
    }

    /**
     * Returns how long the standby waits before it prepares a failed row again: one minute after
     * the first failure, doubling with each further failure of the same row up to 32 minutes.
     * Each retry asks the extensions again and starts their processes when they were closed for
     * being idle, so a song that no extension carries is not asked about every minute while the
     * current song plays.
     */
    static long retryGapMs() {
        return 60000L << Math.max(0, failedStreak - 1);
    }

    private static Object continuation(CompletableFuture<Object> result) throws Exception {
        Class<?> type = Class.forName("kotlin.coroutines.Continuation");
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            if (method.getName().equals("getContext")) return PlaybackReflect.owner("kotlin.coroutines.EmptyCoroutineContext");
            if (method.getName().equals("resumeWith")) {
                try { PlaybackReflect.stat("kotlin.ResultKt", "throwOnFailure", args[0]); result.complete(args[0]); }
                catch (Throwable error) { result.completeExceptionally(error); }
            }
            return null;
        });
    }
    private static Object suspend(Object target, String method, Object... args) throws Exception {
        CompletableFuture<Object> result = new CompletableFuture<>();
        Object[] parameters = java.util.Arrays.copyOf(args, args.length + 1); parameters[args.length] = continuation(result);
        Object value = PlaybackReflect.call(target, method, parameters);
        Object suspended = PlaybackReflect.stat("kotlin.coroutines.intrinsics.IntrinsicsKt", "getCOROUTINE_SUSPENDED");
        return value == suspended ? result.get(12, TimeUnit.SECONDS) : value;
    }
}
