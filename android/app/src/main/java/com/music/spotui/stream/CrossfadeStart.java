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
    private CrossfadeStart() { }

    private static final class Pending {
        Object outgoing, state, song, bundle, player, identity;
        String query, source, bearer, account, quality, providerId, cacheKey;
        com.music.spotui.plugin.host.media.Media3StreamSource streamSource;
        int index, outgoingId;
        long epoch, begun;
        boolean ready, cachedLocal, directStandbyAttempted, directAuthRequested;
        ProtectedPreparation.Result directAsset;
        final DirectPreload.Offer directOffer = new DirectPreload.Offer();
        /** On the TV build: the paired phone's stream that this standby plays, or null. */
        com.music.spotui.tvsync.ConfirmedPhoneStream phoneStream;
    }

    public static void watch() { MAIN.removeCallbacks(TICK); MAIN.post(TICK); }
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
            if (!query.equals(p.query) || p.outgoing != field("player")) return false;
            if (!p.bearer.equals(NbStream.bearer()) || !p.account.equals(NativePrefetch.account())) return false;
            if (Boolean.TRUE.equals(PlaybackReflect.call(p.outgoing, "isPlaying"))) return false;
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
            if (fallback.outgoing != field("player") || number(fallback.song, "getId") != songId
                    || !fallback.bearer.equals(NbStream.bearer()) || !fallback.account.equals(NativePrefetch.account())) return false;
            List<?> queue = (List<?>) PlaybackReflect.value(PlaybackReflect.call(fallback.state, "getQueue"));
            if (fallback.index >= queue.size() || number(queue.get(fallback.index - 1), "getId") != fallback.outgoingId
                    || number(queue.get(fallback.index), "getId") != songId) return false;
            directFallback = null;
            return true;
        } catch (Exception ignored) { return false; }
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
            int next = nextIndex(queue, id, index);
            return next >= 0 && matchesRow(candidate, candidate.outgoing, candidate.state, next, id,
                    DownloadReuse.text(queue.get(next), "getUrl"));
        } catch (Exception ignored) { return false; }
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
            com.music.spotui.cache.PlaybackCache.INSTANCE.release(old.cacheKey);
        }
    }

    private static Object owner() throws Exception { return PlaybackReflect.owner(OWNER); }
    private static Object field(String name) throws Exception { return PlaybackReflect.field(Class.forName(OWNER), name); }
    private static void set(String name, Object value) throws Exception {
        Field field = Class.forName(OWNER).getDeclaredField(name); field.setAccessible(true); field.set(null, value);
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
        try {
            Object attempt = PlaybackReflect.field(ProtectedSpotify.class, "active");
            if (attempt != null) {
                PlaybackReflect.call(attempt, "close", false);
                Field active = ProtectedSpotify.class.getDeclaredField("active"); active.setAccessible(true); active.set(null, null);
            }
        } catch (Exception error) { Log.i("SpotishitCrossfade", "outgoing observer " + error.getClass().getSimpleName()); }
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
                PlaybackStart.next(appContext, queue, songId);
            }
            Log.i("SpotishitCrossfade", "committed source=" + p.source + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
        } catch (Exception error) { Log.w("SpotishitCrossfade", "metadata handoff " + error.getClass().getSimpleName()); }
    }

    /** Tick interval while paused, and the longest wait while far from the end of a song. */
    private static final long IDLE_DELAY_MS = 5000L;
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
            fade = SoundFx.fade(context, fade, state);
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
            if (!CrossfadeTiming.shouldPrepareStandby(fade, position, remaining, true, eagerStandby)) {
                delay = CrossfadeTiming.nextPlayingDelayMs(
                        fade, position, remaining, AHEAD_WINDOW_MS, eagerStandby, false, false);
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
            if (index < 0 || index + 1 >= queue.size()) {
                delay = CrossfadeTiming.MAX_PLAYING_WAIT_MS;
                cancel();
                return;
            }
            Object song = queue.get(index + 1);
            String query = DownloadReuse.text(song, "getUrl");
            Pending p = pending;
            if (p != null && !matchesRow(p, outgoing, state, index + 1, id, query)) { cancel(); p = null; }
            if (!matchesRow(failed, outgoing, state, index + 1, id, query)) failed = null;
            Pending fallback = directFallback;
            if (matchesRow(fallback, outgoing, state, index + 1, id, query)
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
            if (p == null && CrossfadeTiming.shouldPrepareStandby(fade, position, remaining, true, eagerStandby)
                    && !(matchesRow(failed, outgoing, state, index + 1, id, query)
                        && SystemClock.elapsedRealtime() - failedAt < 60000L)) {
                p = new Pending(); p.outgoing = outgoing; p.state = state; p.song = song; p.query = query; p.index = index + 1;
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
            delay = CrossfadeTiming.nextPlayingDelayMs(
                    fade, position, remaining, AHEAD_WINDOW_MS, eagerStandby, p != null, standbyReady);
            boolean playing = Boolean.TRUE.equals(PlaybackReflect.call(outgoing, "isPlaying"));
            if (p != null && CrossfadeTiming.shouldStart(fade, remaining, standbyReady, playing)) {
                start(context, p, (int) Math.max(1, Math.min(fade, remaining)));
                delay = 500L;
            }
        } catch (Throwable error) { Log.w("SpotishitCrossfade", "watch " + error.getClass().getSimpleName()); cancel(); }
        finally { if (delay > 0L) MAIN.postDelayed(TICK, delay); }
    }

    static int nextIndex(List<?> queue, int id, int index) throws Exception {
        if (index < 0 || index >= queue.size() || number(queue.get(index), "getId") != id) {
            index = -1;
            for (int i = 0; i < queue.size(); i++) if (number(queue.get(i), "getId") == id) { index = i; break; }
        }
        return index < 0 || index + 1 >= queue.size() ? -1 : index + 1;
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
            int next = nextIndex(queue, id, index);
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
                        failed = p;
                        failedAt = SystemClock.elapsedRealtime();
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
                            failed = p;
                            failedAt = SystemClock.elapsedRealtime();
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
                            failed = p;
                            failedAt = SystemClock.elapsedRealtime();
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
        try { PlaybackReflect.call(PlaybackReflect.owner("com.music.spotui.di.SpotifyWebPlayer"), "beginNativeHandoff"); }
        catch (Exception error) { Log.i("SpotishitCrossfade", "browser handoff " + error.getClass().getSimpleName()); }
        set("isCrossfading", true);
        set("secondaryPlayer", p.player);
        set("secondaryPlayerFilter", PlaybackReflect.call(p.bundle, "getFilter"));
        set("secondaryPlayerVisualizer", PlaybackReflect.call(p.bundle, "getVisualizer"));
        SoundFx.prepareTrack(context, (androidx.media3.exoplayer.ExoPlayer) p.player, p.song);
        if (p.directAsset == null) PlaybackReflect.call(p.player, "seekTo", 0L);
        PlaybackReflect.call(p.player, "setPlayWhenReady", true);
        pending = null; adopted = p;
        boolean dj = Boolean.TRUE.equals(PlaybackReflect.stat("com.music.spotui.data.preferences.SettingsPrefKt", "isCrossfadeDjMode", context));
        fading = new Fade(p, fade, dj);
        fading.run();
        Log.i("SpotishitCrossfade", "overlap started ms=" + fade + " track=" + DownloadReuse.text(p.song, "getSpotifyTrackId"));
    }

    static float gain(float progress, boolean incoming) {
        return SoundFx.curve(progress, incoming);
    }

    private static final class Fade implements Runnable {
        final Pending track;
        final int duration;
        final boolean dj;
        final long start = SystemClock.elapsedRealtime();
        Fade(Pending track, int duration, boolean dj) { this.track = track; this.duration = duration; this.dj = dj; }
        public void run() {
            try {
                if (fading != this || !Boolean.TRUE.equals(field("isCrossfading")) || field("secondaryPlayer") != track.player) return;
                boolean outgoingReady = Boolean.TRUE.equals(PlaybackReflect.call(track.outgoing, "getPlayWhenReady"));
                int outgoingState = (int) number(track.outgoing, "getPlaybackState");
                if (CrossfadeTiming.shouldAbortFadeForPausedOutgoing(duration, outgoingReady, outgoingState)) {
                    PlaybackReflect.call(owner(), "cancelCrossfade"); return;
                }
                float progress = duration <= 0 ? 1f : Math.min(1f, (SystemClock.elapsedRealtime() - start) / (float) duration);
                float outgoing = gain(progress, false), incoming = gain(progress, true);
                PlaybackReflect.call(track.outgoing, "setVolume", outgoing);
                PlaybackReflect.call(track.player, "setVolume", incoming);
                Object oldVisualizer = field("currentPlayerVisualizer");
                Object newVisualizer = field("secondaryPlayerVisualizer");
                if (oldVisualizer != null) PlaybackReflect.call(oldVisualizer, "setGain", outgoing);
                if (newVisualizer != null) PlaybackReflect.call(newVisualizer, "setGain", incoming);
                if (dj) {
                    float curve = ((Number) PlaybackReflect.call(owner(), "sigmoid", progress)).floatValue();
                    filter(field("currentPlayerFilter"), "LOW_PASS", 20000f, 200f, curve);
                    filter(field("secondaryPlayerFilter"), "HIGH_PASS", 2000f, 20f, curve);
                }
                if (progress < 1f) MAIN.postDelayed(this, 20L);
                else {
                    fading = null;
                    PlaybackReflect.call(owner(), "finalizeCrossfade");
                }
            } catch (Throwable error) {
                Log.w("SpotishitCrossfade", "overlap " + error);
                try { PlaybackReflect.call(owner(), "cancelCrossfade"); } catch (Exception ignored) { cancel(); }
            }
        }
        private void filter(Object filter, String type, float from, float to, float progress) throws Exception {
            if (filter == null) return;
            Class enumType = Class.forName("com.music.spotui.audio.BiquadFilter$FilterType");
            PlaybackReflect.call(filter, "setFilterType", Enum.valueOf(enumType, type));
            PlaybackReflect.call(filter, "setCutoffFrequencyHz", (float) Math.exp(Math.log(from) + (Math.log(to) - Math.log(from)) * progress));
            PlaybackReflect.call(filter, "setEnabled", true);
        }
    }

    private static void failure(Pending p, Throwable error) {
        if (pending != p) return;
        failed = p; failedAt = SystemClock.elapsedRealtime();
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
    }

    private static void rememberDirectFallback(Pending p) {
        if (!matchesRow(directFallback, p.outgoing, p.state, p.index, p.outgoingId, p.query)) directFallback = p;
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
