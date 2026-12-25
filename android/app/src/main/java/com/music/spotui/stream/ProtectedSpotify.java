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
import android.media.MediaDrm;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.json.JSONObject;

public final class ProtectedSpotify {
    private static final String LICENSE = "https://spclient.wg.spotify.com/widevine-license/v1/audio/license";
    private static final String OWNER = "com.music.spotui.di.SongPlayer";
    private static final String TAG = "SpotifyProtected";
    private static final String WEB = "com.music.spotui.di.SpotifyWebPlayer";
    private static volatile Attempt active;
    private static String skipOnce;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ProtectedRequestClock CLOCK = new ProtectedRequestClock();
    private static final long TRACK_KEY_TTL_MS = 21600000L;
    private static final long PRUNE_INTERVAL_MS = 3600000L;
    private static volatile long lastTrackKeyPruneAt;
    /**
     * Fields and methods of the playback owner that this class reads by name. Attempts read the
     * owner's current request on every position and state query, so each lookup is made once and
     * kept for the life of the process; the classes involved are compiled into the app and do not
     * change at run time.
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Field> FIELDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Method> METHODS = new java.util.concurrent.ConcurrentHashMap<>();

    private ProtectedSpotify() {
    }

    static SharedPreferences preferences(Context context) {
        SharedPreferences sharedPreferences = context.getSharedPreferences("spotify_protected", 0);
        if (!sharedPreferences.getBoolean("enabled_default_418", false)) {
            sharedPreferences.edit().putBoolean("enabled", true).putBoolean("enabled_default_418", true).apply();
        }
        return sharedPreferences;
    }

    public static void selected(Context context, String str) {
        PlaybackSync.start(context);
        PlaybackAccounts.selected();
        ProtectedRequestClock protectedRequestClock = CLOCK;
        long jSelect = protectedRequestClock.select(str, SystemClock.elapsedRealtime());
        ProtectedWarmup.selected(context);
        ProtectedDiagnostics.routing(context);
        ProtectedDiagnostics.record(context, "playback routing request=" + jSelect + " sinceFirstTapMs=" + protectedRequestClock.elapsed(str, SystemClock.elapsedRealtime()));
    }

    public static void providerResult(Context context, String str, boolean z) {
        ProtectedDiagnostics.record(context, "earlier provider accepted=" + z + " sinceFirstTapMs=" + CLOCK.elapsed(str, SystemClock.elapsedRealtime()));
    }

    public static boolean skipFailedProvider(Context context, String str, Object obj) {
        if (obj != null && context != null) {
            try {
                String strValueOf = String.valueOf(obj.getClass().getMethod("getSpotifyTrackId", null).invoke(obj, null));
                long jLongValue = ((Number) obj.getClass().getMethod("getDurationMs", null).invoke(obj, null)).longValue();
                if (YouTubeFallback.unavailable(strValueOf)) {
                    return false;
                }
                SharedPreferences sharedPreferencesPreferences = preferences(context);
                long now = System.currentTimeMillis();
                long failedAt = sharedPreferencesPreferences.getLong("primary_failed_at_" + strValueOf, 0L);
                long failedUntil = sharedPreferencesPreferences.getLong("primary_failed_until_" + strValueOf, 0L);
                long failedDuration = sharedPreferencesPreferences.getLong("primary_failed_duration_" + strValueOf, 0L);
                boolean zCachedFailure = ProtectedSeekState.cachedFailure(now, failedAt, failedUntil, failedDuration, jLongValue);
                if (zCachedFailure) {
                    ProtectedDiagnostics.record(context, "Earlier provider cooldown retained for track=" + strValueOf);
                } else if (failedAt != 0L && (now < failedAt || failedUntil <= now || failedUntil - failedAt > TRACK_KEY_TTL_MS)) {
                    sharedPreferencesPreferences.edit()
                        .remove("primary_failed_at_" + strValueOf)
                        .remove("primary_failed_until_" + strValueOf)
                        .remove("primary_failed_duration_" + strValueOf)
                        .apply();
                }
                return zCachedFailure;
            } catch (Throwable th) {
                ProtectedDiagnostics.failure(context, "stage=provider-cooldown", th);
            }
        }
        return false;
    }

    private static void rememberProviderFailure(Context context, String str, String str2, long j) {
        long jMax;
        try {
            synchronized (field("com.music.spotui.stream.NbStream", "LOCK")) {
                Map map = (Map) field("com.music.spotui.stream.NbStream", "FAILED_UNTIL");
                Object[] objArr = {str, str2};
                jMax = 0;
                for (int i = 0; i < 2; i++) {
                    Object obj = map.get(objArr[i]);
                    if (obj instanceof Number) {
                        jMax = Math.max(jMax, ((Number) obj).longValue());
                    }
                }
            }
            long jMin = Math.min(21600000L, jMax - SystemClock.elapsedRealtime());
            if (jMin > 0) {
                long jCurrentTimeMillis = System.currentTimeMillis();
                SharedPreferences prefs = preferences(context);
                prefs.edit().putLong("primary_failed_at_" + str2, jCurrentTimeMillis).putLong("primary_failed_until_" + str2, jCurrentTimeMillis + jMin).putLong("primary_failed_duration_" + str2, j).apply();
                maybePruneExpiredTrackKeys(prefs, jCurrentTimeMillis);
                ProtectedDiagnostics.record(context, "Earlier provider failure remembered; track=" + str2 + " remainingMs=" + jMin);
            }
        } catch (Throwable th) {
            ProtectedDiagnostics.failure(context, "stage=provider-cooldown-record", th);
        }
    }

    /**
     * Removes per-track fallback and primary-failure preference keys that have expired and can no
     * longer influence routing or warmup. Returns the number of keys removed.
     */
    static int pruneExpiredTrackKeys(SharedPreferences prefs, long now) {
        if (prefs == null) {
            return 0;
        }
        Map<String, ?> all = prefs.getAll();
        if (all == null || all.isEmpty()) {
            return 0;
        }
        SharedPreferences.Editor editor = null;
        int removed = 0;
        java.util.HashSet<String> fallbackIds = new java.util.HashSet<>();
        java.util.HashSet<String> failedIds = new java.util.HashSet<>();
        for (String key : all.keySet()) {
            if (key.startsWith("fallback_at_")) {
                fallbackIds.add(key.substring(12));
            } else if (key.startsWith("fallback_duration_")) {
                fallbackIds.add(key.substring(18));
            } else if (key.startsWith("primary_failed_at_")) {
                failedIds.add(key.substring(18));
            } else if (key.startsWith("primary_failed_until_")) {
                failedIds.add(key.substring(21));
            } else if (key.startsWith("primary_failed_duration_")) {
                failedIds.add(key.substring(24));
            }
        }
        for (String id : fallbackIds) {
            long at = prefLong(all.get("fallback_at_" + id));
            long duration = prefLong(all.get("fallback_duration_" + id));
            if (at <= 0L || now < at || now - at >= TRACK_KEY_TTL_MS || duration <= 0L) {
                if (editor == null) editor = prefs.edit();
                if (all.containsKey("fallback_at_" + id)) { editor.remove("fallback_at_" + id); removed++; }
                if (all.containsKey("fallback_duration_" + id)) { editor.remove("fallback_duration_" + id); removed++; }
            }
        }
        for (String id : failedIds) {
            long at = prefLong(all.get("primary_failed_at_" + id));
            long until = prefLong(all.get("primary_failed_until_" + id));
            long duration = prefLong(all.get("primary_failed_duration_" + id));
            if (at <= 0L || now < at || until <= now || until - at > TRACK_KEY_TTL_MS || duration <= 0L) {
                if (editor == null) editor = prefs.edit();
                if (all.containsKey("primary_failed_at_" + id)) { editor.remove("primary_failed_at_" + id); removed++; }
                if (all.containsKey("primary_failed_until_" + id)) { editor.remove("primary_failed_until_" + id); removed++; }
                if (all.containsKey("primary_failed_duration_" + id)) { editor.remove("primary_failed_duration_" + id); removed++; }
            }
        }
        if (editor != null) {
            editor.apply();
        }
        return removed;
    }

    static void maybePruneExpiredTrackKeys(SharedPreferences prefs, long now) {
        long mono = SystemClock.elapsedRealtime();
        if (lastTrackKeyPruneAt != 0L && mono - lastTrackKeyPruneAt < PRUNE_INTERVAL_MS) {
            return;
        }
        lastTrackKeyPruneAt = mono;
        pruneExpiredTrackKeys(prefs, now);
    }

    private static long prefLong(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : 0L;
    }

    public static void selection() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(new Runnable() {
                @Override
                public final void run() {
                    ProtectedSpotify.selection();
                }
            });
            return;
        }
        Attempt attempt = active;
        active = null;
        if (attempt != null) {
            attempt.close(true);
        }
    }

    public static boolean begin(Context context, String str, Object obj, long j) {
        if (Looper.myLooper() == Looper.getMainLooper() && context != null && obj != null) {
            if (str != null && str.equals(skipOnce)) {
                skipOnce = null;
                ProtectedDiagnostics.record(context, "Native retry bypassed for the Firefox handoff");
                return false;
            }
            try {
                if (!preferences(context).getBoolean("enabled", true)) {
                    ProtectedDiagnostics.record(context, "Native route bypassed: disabled in Settings");
                    return false;
                }
                if (!MediaDrm.isCryptoSchemeSupported(C.WIDEVINE_UUID)) {
                    ProtectedDiagnostics.record(context, "Native route bypassed: platform Widevine unsupported");
                    return false;
                }
                Object objField = field("com.music.spotui.stream.DrmareBrowser", "PENDING");
                if ((objField instanceof Map) && !((Map) objField).isEmpty()) {
                    ProtectedDiagnostics.record(context, "Native route bypassed: Firefox download preparation is active");
                    return false;
                }
                String strValueOf = String.valueOf(obj.getClass().getMethod("getSpotifyTrackId", null).invoke(obj, null));
                long jLongValue = ((Number) obj.getClass().getMethod("getDurationMs", null).invoke(obj, null)).longValue();
                if (strValueOf.matches("[a-zA-Z0-9]{22}") && (!NbStream.bearer().isEmpty() || PlaybackAccounts.configured())) {
                    final Attempt attempt = new Attempt(context.getApplicationContext(), str, obj, strValueOf, jLongValue, j);
                    Foreground.note(context);
                    Foreground.watch(context);
                    active = attempt;
                    ProtectedDiagnostics.begin(context, strValueOf, j);
                    rememberProviderFailure(context, str, strValueOf, jLongValue);
                    attempt.trace("attempt started; build=1.8.410 expectedDurationMs=" + jLongValue + " WidevineSupported=true sinceFirstTapMs=" + CLOCK.elapsed(str, SystemClock.elapsedRealtime()));
                    attempt.status("resolving encrypted asset");
                    NbStream.setPreparing(true);
                    MAIN.postDelayed(attempt.timeout, 25000L);
                    Thread thread = new Thread(new Runnable() {
                        @Override
                        public final void run() {
                            attempt.resolve();
                        }
                    }, "SpotifyProtectedResolve");
                    thread.setDaemon(true);
                    thread.start();
                    return true;
                }
                ProtectedDiagnostics.record(context, "Native route bypassed: validTrackId=" + strValueOf.matches("[a-zA-Z0-9]{22}") + " expectedDurationMs=" + jLongValue + " hasSession=" + (!NbStream.bearer().isEmpty()));
                return false;
            } catch (Throwable th) {
                ProtectedDiagnostics.failure(context, "stage=native-eligibility", th);
                Log.w(TAG, "unavailable=" + th.getClass().getSimpleName());
            }
        }
        return false;
    }

    /**
     * Starts the service's own copy of a podcast episode through the Direct route: [cdn] is the
     * copy's signed address and [fileId] its file id, both from the episode lookup, so the track
     * preparation steps are not needed. [song] is the episode's queue entry and [durationMs] its
     * catalog length. Returns false when Direct cannot take the request, for example after it
     * failed for this request once ({@link #skipOnce}); the caller then plays the publisher's
     * file. Main thread.
     */
    public static boolean beginEpisode(Context context, String query, Object song, long token,
                                       String episodeId, String cdn, String fileId, long durationMs) {
        if (Looper.myLooper() != Looper.getMainLooper() || context == null || song == null || query == null) {
            return false;
        }
        if (query.equals(skipOnce)) {
            skipOnce = null;
            ProtectedDiagnostics.record(context, "Native episode route skipped after a failure; using the publisher file");
            return false;
        }
        try {
            if (!preferences(context).getBoolean("enabled", true)
                    || !MediaDrm.isCryptoSchemeSupported(C.WIDEVINE_UUID)
                    || DirectDeviceVerdict.unavailable(context)
                    || cdn == null || !cdn.startsWith("https://")
                    || fileId == null || !fileId.matches("[0-9a-f]{40}")
                    || episodeId == null || !episodeId.matches("[a-zA-Z0-9]{22}")
                    || (NbStream.bearer().isEmpty() && !PlaybackAccounts.configured())) {
                return false;
            }
            final Attempt attempt = new Attempt(context.getApplicationContext(), query, song, episodeId, durationMs, token);
            attempt.episodeCdn = cdn;
            attempt.episodeFile = fileId;
            Foreground.note(context);
            Foreground.watch(context);
            active = attempt;
            ProtectedDiagnostics.begin(context, episodeId, token);
            attempt.trace("episode attempt started; expectedDurationMs=" + durationMs);
            attempt.status("resolving encrypted episode");
            NbStream.setPreparing(true);
            MAIN.postDelayed(attempt.timeout, 25000L);
            Thread thread = new Thread(attempt::resolve, "SpotifyProtectedResolve");
            thread.setDaemon(true);
            thread.start();
            return true;
        } catch (Throwable th) {
            ProtectedDiagnostics.failure(context, "stage=native-episode-eligibility", th);
            Log.w(TAG, "episode unavailable=" + th.getClass().getSimpleName());
            return false;
        }
    }

    static String streamFileId() {
        String strDirectAsset = CrossfadeStart.directAsset();
        if (strDirectAsset != null) {
            return strDirectAsset;
        }
        Attempt attempt = active;
        if (attempt == null || !attempt.current()) {
            return null;
        }
        return attempt.assetId;
    }

    static ExoPlayer reportingPlayer() {
        Object objDirectPlayer = CrossfadeStart.directPlayer();
        if (objDirectPlayer != null) {
            return (ExoPlayer) objDirectPlayer;
        }
        Attempt attempt = active;
        if (attempt == null || !attempt.current()) {
            return null;
        }
        return attempt.player;
    }

    public static boolean owns() {
        return active != null && active.current();
    }

    public static boolean preparing() {
        return (!owns() || active.started || active.failurePending) ? false : true;
    }

    public static boolean seekTo(long j) {
        Attempt attempt = active;
        if (attempt == null || !attempt.current() || attempt.failurePending || Looper.myLooper() != Looper.getMainLooper()) {
            return false;
        }
        try {
            if (attempt.player != null && field(OWNER, "player") != attempt.player) {
                return false;
            }
            attempt.requestSeek(j);
            return true;
        } catch (Throwable th) {
            attempt.error(th);
            attempt.fail("protected seek unavailable");
            return true;
        }
    }

    public static boolean hasPendingSeek() {
        return owns() && active.seeking && !active.started;
    }

    public static long pendingSeekPosition() {
        if (hasPendingSeek()) {
            return active.resumeAt;
        }
        return 0L;
    }

    public static boolean unfinished() {
        Attempt attempt = active;
        return attempt != null && attempt.current() && (!attempt.played || attempt.failurePending);
    }

    public static long reachedPosition(String str) {
        Attempt attempt = active;
        if (attempt == null || str == null || !str.equals(attempt.query) || !attempt.current() || attempt.failurePending) {
            return -1L;
        }
        if (attempt.started && attempt.player != null) {
            return Math.max(0L, attempt.player.getCurrentPosition());
        }
        if (attempt.recovering || (attempt.played && attempt.seeking)) {
            return Math.max(0L, attempt.resumeAt);
        }
        return -1L;
    }

    public static boolean suppressBrowser(Object obj, boolean z) {
        final Attempt attempt = active;
        if (attempt == null || !attempt.current() || attempt.failurePending) {
            return false;
        }
        try {
            Object objField = field("com.music.spotui.stream.DrmareBrowser", "PENDING");
            if ((objField instanceof Map) && !((Map) objField).isEmpty()) {
                return false;
            }
            obj.getClass().getMethod("pause", null).invoke(obj, null);
            attempt.trace("Firefox media " + (z ? "play" : "activation") + " suppressed while native route owns the track");
            if (!z) {
                return true;
            }
            Handler handler = MAIN;
            Objects.requireNonNull(attempt);
            handler.postDelayed(new Runnable() {
                @Override
                public final void run() {
                    attempt.restoreBrowserInterruption();
                }
            }, 150L);
            Objects.requireNonNull(attempt);
            handler.postDelayed(new Runnable() {
                @Override
                public final void run() {
                    attempt.restoreBrowserInterruption();
                }
            }, 400L);
            return true;
        } catch (Throwable th) {
            attempt.error(th);
            return true;
        }
    }

    public static void disable() {
        if (active != null) {
            active.fail("native route disabled");
        }
    }

    public static boolean pausePending() {
        Attempt attempt = active;
        if (attempt == null || !attempt.current()) {
            return false;
        }
        attempt.wantPlay = false;
        attempt.trace("app Pause requested; started=" + attempt.started + " seeking=" + attempt.seeking + " caller=" + ProtectedDiagnostics.caller());
        if (attempt.started && !attempt.failurePending) {
            return false;
        }
        attempt.trace("user paused during native preparation or deferred fallback");
        return true;
    }

    public static boolean playPending() {
        Attempt attempt = active;
        if (attempt == null || !attempt.current()) {
            return false;
        }
        attempt.wantPlay = true;
        attempt.trace("app Play requested; started=" + attempt.started + " seeking=" + attempt.seeking + " caller=" + ProtectedDiagnostics.caller());
        if (attempt.started && !attempt.failurePending) {
            return false;
        }
        attempt.trace("user requested Play during native preparation or deferred fallback");
        if (attempt.failurePending) {
            attempt.fail(attempt.failureReason);
        }
        return true;
    }

    static final class Attempt implements Player.Listener, DrmSessionEventListener, AnalyticsListener {
        String assetId;
        volatile boolean closed;
        ProtectedCodec.Trace codecTrace;
        final Context context;
        ProtectedCryptoAudit cryptoAudit;
        volatile long expected;
        long expectedSeekUntil;
        volatile boolean failurePending;
        String failureReason;
        volatile boolean finishComparisonAfterFailure;
        long focusLossAt;
        long handOverRevision;
        boolean keysLoaded;
        ProtectedNativeComparison nativeComparison;
        boolean outputConfirmed;
        int outputProbeCount;
        int outputStartBuffers;
        long outputStartPosition;
        boolean played;
        ExoPlayer player;
        final String query;
        boolean reassertHandoff;
        int recoveries;
        boolean recovering;
        boolean remembered;
        long requestedAt;
        String resolvedCdn;
        long resumeAt;
        ProtectedSamples samples;
        long seekRequestedAt;
        boolean seeking;
        final Object song;
        MediaSource source;
        DrmSessionEventListener sourceDrmEvents;
        long sourceRevision;
        boolean started;
        final long token;
        final String trackId;
        /** For a podcast episode: the signed address and file id of the service's copy; null for a track. */
        String episodeCdn;
        String episodeFile;
        final long begun = SystemClock.elapsedRealtime();
        final Runnable timeout = new Runnable() {
            @Override
            public final void run() {
                m34lambda$new$0$commusicspotuistreamProtectedSpotify$Attempt();
            }
        };
        final Runnable stalled = new Runnable() {
            @Override
            public final void run() {
                m35lambda$new$1$commusicspotuistreamProtectedSpotify$Attempt();
            }
        };
        final Runnable outputProbe = new Runnable() {
            @Override
            public final void run() {
                probeOutput();
            }
        };
        final ProtectedContinuity continuity = new ProtectedContinuity();
        final ProtectedContinuity platformContinuity = new ProtectedContinuity();
        final ProtectedSeekState seek = new ProtectedSeekState();
        final ProtectedTimeline timeline = new ProtectedTimeline();
        final Runnable applySeek = new Runnable() {
            @Override
            public final void run() {
                applySeek();
            }
        };
        long expectedSeekPosition = -1;
        boolean wantPlay = true;
        volatile String checkpoint = "eligibility";

        static /* synthetic */ DrmSessionManager lambda$preparePlayer$10(DefaultDrmSessionManager defaultDrmSessionManager, MediaItem mediaItem) {
            return defaultDrmSessionManager;
        }

        static /* synthetic */ void lambda$resolve$2(Boolean bool) {
        }

        /* synthetic */ void m34lambda$new$0$commusicspotuistreamProtectedSpotify$Attempt() {
            fail("native preparation timeout");
        }

        /* synthetic */ void m35lambda$new$1$commusicspotuistreamProtectedSpotify$Attempt() {
            recover("native network stalled");
        }

        Attempt(Context context, String str, Object obj, String str2, long j, long j2) {
            this.context = context;
            this.query = str;
            this.song = obj;
            this.trackId = str2;
            this.expected = j;
            this.token = j2;
        }

        boolean current() {
            if (!this.closed && ProtectedSpotify.active == this) {
                try {
                    return ProtectedPolicy.current(this.query, this.token, String.valueOf(ProtectedSpotify.field(ProtectedSpotify.OWNER, "currentRequest")), ((Number) ProtectedSpotify.field(ProtectedSpotify.OWNER, "currentRequestToken")).longValue());
                } catch (Exception unused) {
                }
            }
            return false;
        }

        void resolve() {
            try {
                if (PlaybackAccounts.configured() && !PlaybackAccounts.await(this.context, new ProtectedSpotify$Attempt$$ExternalSyntheticLambda4(this))) {
                    throw new IllegalStateException("Secondary playback account needs sign-in");
                }
                final String strBearer = NbStream.bearer();
                if (strBearer.isEmpty()) {
                    throw new IllegalStateException("Playback authentication unavailable");
                }
                if (this.episodeCdn != null) {
                    // An episode's copy is already resolved by the episode lookup.
                    step("episode-copy");
                    this.assetId = this.episodeFile;
                    final String cdn = this.episodeCdn;
                    ProtectedSpotify.MAIN.post(() -> {
                        if (current()) prepare(cdn, strBearer);
                    });
                    return;
                }
                if (this.expected <= 0) {
                    step("duration-lookup");
                    String strGid = Drmare.gid(this.trackId);
                    JSONObject jSONObject = new JSONObject(Drmare.metadata(strGid, strBearer));
                    if (!ProtectedPolicy.gid(jSONObject.optString("gid"), strGid) || jSONObject.optLong("duration") <= 0) {
                        throw new IllegalStateException("exact track duration unavailable");
                    }
                    this.expected = jSONObject.optLong("duration");
                    trace("expected duration taken from exact Spotify metadata durationMs=" + this.expected);
                    if (!current()) {
                        return;
                    }
                }
                ProtectedAuthBootstrap.ensure(this.context, strBearer, new ProtectedSpotify$Attempt$$ExternalSyntheticLambda4(this), new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        ProtectedSpotify.Attempt.lambda$resolve$2((Boolean) obj);
                    }
                }, new ProtectedSpotify$Attempt$$ExternalSyntheticLambda6(this));
                step("asset-preparation");
                ProtectedPreparation.Entry entryRequest = ProtectedPreparation.request(this.context, this.trackId, this.expected, strBearer, new ProtectedSpotify$Attempt$$ExternalSyntheticLambda6(this), new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        step((String) obj);
                    }
                }, false);
                trace("encrypted asset preparation reused=" + entryRequest.reused + " ageMs=" + entryRequest.ageMs());
                final ProtectedPreparation.Result result = entryRequest.result.get();
                if (current() && strBearer.equals(NbStream.bearer())) {
                    this.assetId = result.assetId;
                    ProtectedSpotify.MAIN.post(new Runnable() {
                        @Override
                        public final void run() {
                            m44x3fb412c5(result, strBearer);
                        }
                    });
                }
            } catch (Throwable th) {
                error(th);
                ProtectedSpotify.MAIN.post(new Runnable() {
                    @Override
                    public final void run() {
                        m45x315db8e4(th);
                    }
                });
            }
        }

        /* synthetic */ void m44x3fb412c5(ProtectedPreparation.Result result, String str) {
            prepare(result.cdn, str);
        }

        /* synthetic */ void m45x315db8e4(Throwable th) {
            fail(ProtectedSpotify.safeError(th));
        }

        void prepare(final String str, final String str2) {
            if (!current() || this.failurePending) {
                return;
            }
            try {
                step("native-handoff");
                Object objInstance = ProtectedSpotify.instance(ProtectedSpotify.WEB);
                Object objInvoke = objInstance.getClass().getMethod("beginNativeHandoff", null).invoke(objInstance, null);
                boolean zEquals = Boolean.TRUE.equals(objInvoke.getClass().getMethod("getWaitForSpotifyTeardown", null).invoke(objInvoke, null));
                boolean zEquals2 = Boolean.TRUE.equals(objInvoke.getClass().getMethod("getReassertLocalPlayback", null).invoke(objInvoke, null));
                this.reassertHandoff = zEquals2;
                trace("browser handoff waitForTeardown=" + zEquals + " reassertLocal=" + zEquals2);
                ProtectedSpotify.invokeOwner("stopVisualizerCaptureIfIdle", new Class[]{Context.class}, this.context);
                if (zEquals) {
                    ProtectedSpotify.MAIN.postDelayed(new Runnable() {
                        @Override
                        public final void run() {
                            m36xb5f43c08(str, str2);
                        }
                    }, 750L);
                } else {
                    m36xb5f43c08(str, str2);
                }
            } catch (Throwable th) {
                error(th);
                fail(ProtectedSpotify.safeError(th));
            }
        }

        public void m36xb5f43c08(final String str, final String str2) {
            if (!current() || this.failurePending) {
                return;
            }
            if (ProtectedWebAuth.current(str2) == null) {
                step("client-authentication");
                ProtectedAuthBootstrap.ensure(this.context, str2, new ProtectedSpotify$Attempt$$ExternalSyntheticLambda4(this), new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        m37xc90ecd06(str, str2, (Boolean) obj);
                    }
                }, new ProtectedSpotify$Attempt$$ExternalSyntheticLambda6(this));
                return;
            }
            try {
                Object objInstance = ProtectedSpotify.instance(ProtectedSpotify.OWNER);
                objInstance.getClass().getMethod("ensureCreated", Context.class).invoke(objInstance, this.context);
                ExoPlayer exoPlayer = (ExoPlayer) ProtectedSpotify.field(ProtectedSpotify.OWNER, "player");
                this.player = exoPlayer;
                if (exoPlayer == null) {
                    throw new IllegalStateException("native player unavailable");
                }
                final long j = this.sourceRevision + 1;
                this.sourceRevision = j;
                ProtectedNativeComparison protectedNativeComparison = this.nativeComparison;
                if (protectedNativeComparison != null) {
                    trace("previous source comparison: " + protectedNativeComparison.describe());
                    this.nativeComparison.close();
                }
                this.nativeComparison = new ProtectedNativeComparison(new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        m38xbab87325(j, (String) obj);
                    }
                });
                ProtectedCryptoAudit protectedCryptoAudit = this.cryptoAudit;
                if (protectedCryptoAudit != null) {
                    protectedCryptoAudit.close();
                }
                this.cryptoAudit = new ProtectedCryptoAudit(new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        m39xac621944(j, (String) obj);
                    }
                });
                ProtectedCodec.Trace trace = new ProtectedCodec.Trace(new ProtectedSpotify$Attempt$$ExternalSyntheticLambda6(this), this.cryptoAudit, this.nativeComparison);
                this.codecTrace = trace;
                ProtectedCodec.tracing(trace);
                if (!ProtectedCodec.compatible(this.player)) {
                    configureProtectedPlayer();
                }
                this.player.setPlayWhenReady(false);
                if (this.seeking) {
                    ProtectedTransport.renewOutput(this.player);
                    trace("protected seek retains app player; Android audio session and focus renewed");
                }
                trace("native output before handoff: " + ProtectedAudioOutput.describe(this.context, this.player));
                ProtectedAudioOutput.configure(this.player);
                trace("native output configured with media focus and unity app gain");
                step("drm-setup");
                DataSource.Factory readTimeoutMs = new DefaultHttpDataSource.Factory().setUserAgent("Spotishit/1.8.410 AndroidXMedia3/1.10.1").setConnectTimeoutMs(8000).setReadTimeoutMs(8000);
                HttpMediaDrmCallback httpMediaDrmCallback = new HttpMediaDrmCallback(ProtectedSpotify.LICENSE, true, readTimeoutMs);
                ProtectedWebAuth.State stateCurrent = ProtectedWebAuth.current(str2);
                httpMediaDrmCallback.setKeyRequestProperty("Authorization", "Bearer " + (stateCurrent == null ? str2 : stateCurrent.bearer));
                if (stateCurrent != null) {
                    httpMediaDrmCallback.setKeyRequestProperty("client-token", stateCurrent.clientToken);
                }
                trace("license authentication; currentBrowserPair=" + (stateCurrent != null) + " sameBearer=" + (stateCurrent != null && str2.equals(stateCurrent.bearer)));
                httpMediaDrmCallback.setKeyRequestProperty("Content-Type", "application/octet-stream");
                final DefaultDrmSessionManager defaultDrmSessionManagerBuild = ProtectedDrmConfig.builder(new ProtectedSpotify$Attempt$$ExternalSyntheticLambda6(this), this.cryptoAudit).build(httpMediaDrmCallback);
                trace("native DRM builder accepted; unused session keepalive disabled with TIME_UNSET");
                Object objInvokeOwner = ProtectedSpotify.invokeOwner("newNativePlaybackIdentity", new Class[]{String.class, Integer.class}, this.query, Integer.valueOf(((Number) this.song.getClass().getMethod("getId", null).invoke(this.song, null)).intValue()));
                ((Map) ProtectedSpotify.field(ProtectedSpotify.OWNER, "nativeIdentityByPlayer")).put(this.player, objInvokeOwner);
                MediaItem mediaItemBuild = ((MediaItem) ProtectedSpotify.invokeOwner("buildMediaItem", new Class[]{String.class, String.class, objInvokeOwner.getClass()}, str, "audio/mp4", objInvokeOwner)).buildUpon().setCustomCacheKey("spotishit-protected:" + this.assetId).setDrmConfiguration(new MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).setLicenseUri(ProtectedSpotify.LICENSE).setForceDefaultLicenseUri(true).setPlayClearContentWithoutKey(false).build()).build();
                step("media-source");
                this.resolvedCdn = str;
                this.samples = new ProtectedSamples(new Consumer() {
                    @Override
                    public final void accept(Object obj) {
                        m40x9e0bbf63(j, (String) obj);
                    }
                }, this.cryptoAudit);
                boolean zEquals = Boolean.TRUE.equals(Class.forName("com.music.spotui.data.preferences.SettingsPrefKt").getMethod("isSpotifyPlaybackCacheEnabled", Context.class).invoke(null, this.context));
                if (zEquals) {
                    CacheDataSource.Factory factory = (CacheDataSource.Factory) ProtectedSpotify.invokeOwner("cacheDataSourceFactory", new Class[]{Context.class}, this.context);
                    factory.setUpstreamDataSourceFactory(readTimeoutMs).setEventListener(new CacheDataSource.EventListener() {
                        private long read;

                        public void onCachedBytesRead(long j2, long j3) {
                            long j4 = this.read + j3;
                            this.read = j4;
                            if (j4 == j3 && Attempt.this.current() && Attempt.this.sourceRevision == j) {
                                Attempt.this.trace("encrypted audio cache hit; firstReadBytes=" + j3);
                            }
                        }

                        public void onCacheIgnored(int i) {
                            if (Attempt.this.current() && Attempt.this.sourceRevision == j) {
                                Attempt.this.trace("encrypted audio cache bypassed; reason=" + i);
                            }
                        }
                    });
                    readTimeoutMs = factory;
                }
                trace("encrypted audio cache enabled=" + zEquals + "; startupBufferMs=250 streamingBufferMs=30000/60000 backBufferMs=15000");
                this.source = new DefaultMediaSourceFactory(readTimeoutMs, this.samples.factory()).setDrmSessionManagerProvider(new DrmSessionManagerProvider() {
                    public final DrmSessionManager get(MediaItem mediaItem) {
                        return ProtectedSpotify.Attempt.lambda$preparePlayer$10(defaultDrmSessionManagerBuild, mediaItem);
                    }
                }).setLoadErrorHandlingPolicy(new DefaultLoadErrorHandlingPolicy(2)).createMediaSource(mediaItemBuild);
                this.sourceDrmEvents = new DrmSessionEventListener() {
                    private boolean valid() {
                        return Attempt.this.current() && Attempt.this.sourceRevision == j;
                    }

                    public void onDrmSessionAcquired(int i, MediaSource.MediaPeriodId mediaPeriodId, int i2) {
                        if (valid()) {
                            Attempt.this.onDrmSessionAcquired(i, mediaPeriodId, i2);
                        }
                    }

                    public void onDrmKeysLoaded(int i, MediaSource.MediaPeriodId mediaPeriodId) {
                        if (valid()) {
                            Attempt.this.onDrmKeysLoaded(i, mediaPeriodId);
                        }
                    }

                    public void onDrmSessionManagerError(int i, MediaSource.MediaPeriodId mediaPeriodId, Exception exc) {
                        if (valid()) {
                            Attempt.this.onDrmSessionManagerError(i, mediaPeriodId, exc);
                        }
                    }
                };
                this.source.addDrmEventListener(ProtectedSpotify.MAIN, this.sourceDrmEvents);
                this.player.addListener(this);
                this.player.addAnalyticsListener(this);
                ProtectedSpotify.setField(ProtectedSpotify.OWNER, "currentSource", "Direct");
                ProtectedSpotify.setField(ProtectedSpotify.OWNER, "currentQuality", "");
                ProtectedSpotify.invokeOwner("startPositionWatch", new Class[0], new Object[0]);
                step("license-and-player-prepare");
                trace("encrypted source starts at positionMs=" + this.resumeAt + " sourceRevision=" + j);
                final ProtectedNativeComparison protectedNativeComparison2 = this.nativeComparison;
                final long j2 = this.resumeAt;
                ProtectedSpotify.MAIN.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (Attempt.this.current() && Attempt.this.sourceRevision == j && protectedNativeComparison2 == Attempt.this.nativeComparison) {
                            if (!Attempt.this.started || Attempt.this.player.getTotalBufferedDuration() < 15000) {
                                ProtectedSpotify.MAIN.postDelayed(this, 3000L);
                            } else {
                                protectedNativeComparison2.start(str, j2, Attempt.this.expected);
                            }
                        }
                    }
                }, 3000L);
                ProtectedTransport.prepare(this.player, this.source, this.resumeAt);
                status("requesting native Widevine license");
            } catch (Throwable th) {
                error(th);
                fail(ProtectedSpotify.safeError(th));
            }
        }

        /* synthetic */ void m37xc90ecd06(String str, String str2, Boolean bool) {
            if (current()) {
                if (bool.booleanValue()) {
                    m36xb5f43c08(str, str2);
                } else {
                    fail("Spotify client authentication unavailable");
                }
            }
        }

        /* synthetic */ void m38xbab87325(long j, String str) {
            if (this.closed || this.sourceRevision != j) {
                if (!this.finishComparisonAfterFailure) {
                    return;
                }
                if (!this.closed && !this.failurePending) {
                    return;
                }
            }
            ProtectedDiagnostics.comparison(this.context, this.trackId + "/" + this.token, "attempt=" + this.token + " track=" + this.trackId + " independent-reader sourceRevision=" + j + " elapsedMs=" + (SystemClock.elapsedRealtime() - this.begun) + " " + str, this.nativeComparison.describe());
        }

        /* synthetic */ void m39xac621944(long j, String str) {
            if (this.closed || this.sourceRevision != j) {
                return;
            }
            trace(str + " sourceRevision=" + j);
            ProtectedDiagnostics.setCryptoValidation(this.context, this.cryptoAudit.describe());
        }

        /* synthetic */ void m40x9e0bbf63(long j, String str) {
            if (this.closed || this.sourceRevision != j) {
                return;
            }
            trace(str + " sourceRevision=" + j);
        }

        void configureProtectedPlayer() throws Exception {
            final ExoPlayer exoPlayer = this.player;
            ProtectedCodec.creating(true);
            try {
                Object objInvokeOwner = ProtectedSpotify.invokeOwner("createPlayerWithFilter", new Class[]{Context.class, Boolean.TYPE}, this.context, true);
                ProtectedCodec.creating(false);
                final ExoPlayer exoPlayer2 = (ExoPlayer) ProtectedTransport.member(objInvokeOwner, "getPlayer");
                final Object objMember = ProtectedTransport.member(objInvokeOwner, "getFilter");
                final Object objMember2 = ProtectedTransport.member(objInvokeOwner, "getVisualizer");
                ProtectedTransport.replace(exoPlayer, new Runnable() {
                    @Override
                    public final void run() {
                        m32x23931cc5(exoPlayer2, objMember, objMember2, exoPlayer);
                    }
                }, new Runnable() {
                    @Override
                    public final void run() {
                        ProtectedSpotify.Attempt.lambda$configureProtectedPlayer$12(exoPlayer2);
                    }
                });
                trace("protected decoder configured with stock synchronous secure queueing; experimental async crypto disabled");
            } catch (Throwable th) {
                ProtectedCodec.creating(false);
                throw th;
            }
        }

        /* synthetic */ void m32x23931cc5(ExoPlayer exoPlayer, Object obj, Object obj2, ExoPlayer exoPlayer2) {
            try {
                ProtectedSpotify.setField(ProtectedSpotify.OWNER, "player", exoPlayer);
                ProtectedSpotify.setField(ProtectedSpotify.OWNER, "currentPlayerFilter", obj);
                ProtectedSpotify.setField(ProtectedSpotify.OWNER, "currentPlayerVisualizer", obj2);
                this.player = exoPlayer;
                ((Map) ProtectedSpotify.field(ProtectedSpotify.OWNER, "nativeIdentityByPlayer")).remove(exoPlayer2);
                ProtectedCodec.remember(exoPlayer);
            } catch (Exception e) {
                exoPlayer.release();
                throw new IllegalStateException("native player adoption unavailable", e);
            }
        }

        static /* synthetic */ void lambda$configureProtectedPlayer$12(ExoPlayer exoPlayer) {
            try {
                Object objField = ProtectedSpotify.field(ProtectedSpotify.OWNER, "onPlayerSwapped");
                if (objField == null) {
                    objField = ProtectedSpotify.field(ProtectedSpotify.OWNER, "onPlayerCreated");
                }
                if (objField != null) {
                    ProtectedTransport.memberInvoke(objField, "invoke", exoPlayer);
                }
            } catch (Exception e) {
                throw new IllegalStateException("native player binding unavailable", e);
            }
        }

        void requestSeek(long j) {
            ExoPlayer exoPlayer;
            if (this.started && (exoPlayer = this.player) != null) {
                this.wantPlay = exoPlayer.getPlayWhenReady();
            }
            long jRequest = this.seek.request(j, this.expected);
            this.seekRequestedAt = SystemClock.elapsedRealtime();
            long jPosition = this.seek.position();
            this.resumeAt = jPosition;
            this.seeking = true;
            trace("protected seek requested; ticket=" + jRequest + " targetMs=" + jPosition + " requestedPlay=" + this.wantPlay + " caller=" + ProtectedDiagnostics.caller());
            ProtectedDiagnostics.setSeek(this.context, "track=" + this.trackId + " ticket=" + jRequest + " targetMs=" + this.resumeAt + " requestedPlay=" + this.wantPlay, "pending");
            if (this.player == null || this.resolvedCdn == null) {
                return;
            }
            ProtectedSpotify.MAIN.removeCallbacks(this.applySeek);
            if (this.keysLoaded && this.source != null && !this.recovering && this.player.getPlaybackState() != 1) {
                this.started = false;
                ProtectedSpotify.MAIN.removeCallbacks(this.outputProbe);
                NbStream.setPreparing(true);
                status("seeking within licensed native stream at " + this.resumeAt + " ms");
                ProtectedSpotify.MAIN.postDelayed(this.applySeek, 150L);
                return;
            }
            detach(true);
            this.started = false;
            this.recovering = true;
            this.keysLoaded = false;
            NbStream.setPreparing(true);
            status("preparing encrypted seek at " + this.resumeAt + " ms");
            ProtectedSpotify.MAIN.postDelayed(this.applySeek, 150L);
        }

        void applySeek() {
            if (!current() || this.failurePending || !this.seeking || this.resolvedCdn == null) {
                return;
            }
            if (this.keysLoaded && this.source != null && !this.recovering && this.player.getPlaybackState() != 1) {
                this.expectedSeekPosition = this.resumeAt;
                this.expectedSeekUntil = SystemClock.elapsedRealtime() + 2000;
                ProtectedTransport.seekLicensed(this.player, this.resumeAt);
                trace("native seek retained licensed source, decoder and Android audio session; targetMs=" + this.resumeAt);
                maybeStart();
                if (this.started) {
                    return;
                }
                ProtectedSpotify.MAIN.removeCallbacks(this.timeout);
                ProtectedSpotify.MAIN.postDelayed(this.timeout, 12000L);
                return;
            }
            ProtectedSpotify.MAIN.postDelayed(this.timeout, 12000L);
            m36xb5f43c08(this.resolvedCdn, NbStream.bearer());
        }

        public void onDrmSessionAcquired(int i, MediaSource.MediaPeriodId mediaPeriodId, int i2) {
            if (current()) {
                trace("platform DRM session acquired; state=" + i2);
            }
        }

        public void onDrmKeysLoaded(int i, MediaSource.MediaPeriodId mediaPeriodId) {
            if (!current() || this.failurePending) {
                return;
            }
            this.keysLoaded = true;
            trace("license key validation: " + this.cryptoAudit.describe());
            status("native license accepted");
            maybeStart();
            startEagerCache();
        }

        /**
         * Writes the full playback-cache copy of this track now, with the keys this attempt just
         * received, instead of waiting for the live capture to reach the end of the track.
         */
        void startEagerCache() {
            try {
                ProtectedCryptoAudit audit = this.cryptoAudit;
                byte[] session = audit == null ? null : audit.licensedSession();
                // Episodes are not written to the song playback cache.
                if (session == null || this.closed || this.failurePending || this.episodeCdn != null) {
                    return;
                }
                DirectEagerCache.start(this.context, this.song, this.query, this.trackId, this.assetId,
                        this.resolvedCdn, session, this.player);
            } catch (Throwable error) {
                trace("eager cache unavailable: " + error.getClass().getSimpleName());
            }
        }

        public void onDrmSessionManagerError(int i, MediaSource.MediaPeriodId mediaPeriodId, Exception exc) {
            error(exc);
            fail("license rejected: " + ProtectedSpotify.safeError(exc));
        }

        public void onPlayerError(PlaybackException playbackException) {
            error(playbackException);
            if (this.started && ((playbackException.errorCode >= 2000 && playbackException.errorCode < 3000) || playbackException.errorCode == 5001 || playbackException.errorCode == 5002)) {
                recover("player " + playbackException.errorCode);
                return;
            }
            fail("player " + playbackException.errorCode + ": " + ProtectedSpotify.safeError(playbackException));
        }

        public void onAudioUnderrun(AnalyticsListener.EventTime eventTime, int i, long j, long j2) {
            if (current()) {
                trace("audio underrun bufferBytes=" + i + " bufferMs=" + j + " sinceFeedMs=" + j2);
            }
        }

        public void onAudioSinkError(AnalyticsListener.EventTime eventTime, Exception exc) {
            if (current()) {
                error(exc);
            }
        }

        public void onAudioCodecError(AnalyticsListener.EventTime eventTime, Exception exc) {
            if (current()) {
                error(exc);
            }
        }

        public void onAudioDecoderInitialized(AnalyticsListener.EventTime eventTime, String str, long j, long j2) {
            if (current()) {
                trace("audio decoder initialized=" + str + " initializationMs=" + j2);
            }
        }

        public void onAudioDecoderReleased(AnalyticsListener.EventTime eventTime, String str) {
            if (current()) {
                trace("audio decoder released=" + str);
            }
        }

        public void onAudioPositionAdvancing(AnalyticsListener.EventTime eventTime, long j) {
            if (current()) {
                trace("platform audio position advancing; targetMs=" + this.resumeAt + " sourceRevision=" + this.sourceRevision);
            }
        }

        public void onAudioSessionIdChanged(AnalyticsListener.EventTime eventTime, int i) {
            if (current()) {
                trace("Android audio session changed=" + i + " sourceRevision=" + this.sourceRevision);
            }
        }

        public void onAudioInputFormatChanged(AnalyticsListener.EventTime eventTime, Format format, DecoderReuseEvaluation decoderReuseEvaluation) {
            if (current()) {
                trace("renderer AAC input; sampleRate=" + format.sampleRate + " channels=" + format.channelCount + " codecs=" + ProtectedCodecDetails.safe(format.codecs) + " drmPresent=" + (format.drmInitData != null) + " initializationEntries=" + format.initializationData.size() + " reuseResult=" + (decoderReuseEvaluation == null ? -1 : decoderReuseEvaluation.result));
            }
        }

        public void onAudioAttributesChanged(AnalyticsListener.EventTime eventTime, AudioAttributes audioAttributes) {
            if (current()) {
                trace("audio attributes changed; usage=" + audioAttributes.usage + " contentType=" + audioAttributes.contentType + " flags=" + audioAttributes.flags);
            }
        }

        public void onAudioTrackInitialized(AnalyticsListener.EventTime eventTime, AudioSink.AudioTrackConfig audioTrackConfig) {
            if (current()) {
                trace("AudioTrack initialized; encoding=" + audioTrackConfig.encoding + " rate=" + audioTrackConfig.sampleRate + " channelConfig=" + audioTrackConfig.channelConfig + " bufferBytes=" + audioTrackConfig.bufferSize + " offload=" + audioTrackConfig.offload + " tunneling=" + audioTrackConfig.tunneling);
            }
        }

        public void onAudioTrackReleased(AnalyticsListener.EventTime eventTime, AudioSink.AudioTrackConfig audioTrackConfig) {
            if (current()) {
                trace("AudioTrack released; rate=" + audioTrackConfig.sampleRate + " encoding=" + audioTrackConfig.encoding);
            }
        }

        public void onLoadStarted(AnalyticsListener.EventTime eventTime, LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData) {
            if (current()) {
                trace("encrypted media loading started; type=" + mediaLoadData.dataType + " bufferedAheadMs=" + this.player.getTotalBufferedDuration());
            }
        }

        public void onLoadCompleted(AnalyticsListener.EventTime eventTime, LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData) {
            if (current()) {
                trace("encrypted media loading completed; elapsedMs=" + loadEventInfo.loadDurationMs + " bytes=" + loadEventInfo.bytesLoaded + " bufferedAheadMs=" + this.player.getTotalBufferedDuration());
            }
        }

        public void onLoadError(AnalyticsListener.EventTime eventTime, LoadEventInfo loadEventInfo, MediaLoadData mediaLoadData, IOException iOException, boolean z) {
            if (current()) {
                trace("media load error; type=" + mediaLoadData.dataType + " elapsedMs=" + loadEventInfo.loadDurationMs + " bytes=" + loadEventInfo.bytesLoaded + " cancelled=" + z + " httpCode=" + (iOException instanceof HttpDataSource.InvalidResponseCodeException ? ((HttpDataSource.InvalidResponseCodeException) iOException).responseCode : -1));
                error(iOException);
            }
        }

        public void onPlaybackStateChanged(int i) {
            if (current()) {
                trace("playerState=" + i + " durationMs=" + this.player.getDuration() + " keysLoaded=" + this.keysLoaded + " playWhenReady=" + this.player.getPlayWhenReady());
            }
            if (i == 3) {
                ProtectedSpotify.MAIN.removeCallbacks(this.stalled);
                maybeStart();
                return;
            }
            if (i == 2 && current() && this.started && this.player.getPlayWhenReady()) {
                ProtectedSpotify.MAIN.removeCallbacks(this.stalled);
                ProtectedSpotify.MAIN.postDelayed(this.stalled, 20000L);
            } else if (i == 4 && current() && this.started) {
                status("protected track completed");
                close(false);
                ProtectedSpotify.active = null;
            }
        }

        public void onPlayWhenReadyChanged(boolean z, int i) {
            if (current()) {
                if (i == 1 && this.started) {
                    this.wantPlay = z;
                } else if (i == 2 && !z) {
                    this.focusLossAt = SystemClock.elapsedRealtime();
                } else if (!z && this.started) {
                    this.wantPlay = false;
                }
                trace("playWhenReadyChanged=" + z + " reason=" + i);
                boolean z2 = this.started;
                if (z2 && !z) {
                    status("native player paused; reason=" + i);
                } else if (z2 && z) {
                    startOutputProbe();
                }
            }
            if (!z) {
                ProtectedSpotify.MAIN.removeCallbacks(this.stalled);
            } else if (current() && this.started && this.player.getPlaybackState() == 2) {
                ProtectedSpotify.MAIN.removeCallbacks(this.stalled);
                ProtectedSpotify.MAIN.postDelayed(this.stalled, 20000L);
            }
        }

        public void onIsPlayingChanged(boolean z) {
            if (current()) {
                trace("native isPlayingChanged=" + z + " " + ProtectedAudioOutput.describe(this.context, this.player));
            }
        }

        public void onPlaybackSuppressionReasonChanged(int i) {
            if (current()) {
                trace("native playback suppression changed=" + i);
            }
        }

        public void onVolumeChanged(float f) {
            if (current()) {
                trace("native app volume changed=" + f);
            }
        }

        public void onPositionDiscontinuity(Player.PositionInfo positionInfo, Player.PositionInfo positionInfo2, int i) {
            if (i == 1 && SystemClock.elapsedRealtime() <= this.expectedSeekUntil && Math.abs(positionInfo2.positionMs - this.expectedSeekPosition) < 1000) {
                this.expectedSeekUntil = 0L;
                return;
            }
            if (current() && this.started && !this.seeking && i == 1) {
                trace("direct player seek intercepted; targetMs=" + positionInfo2.positionMs);
                requestSeek(positionInfo2.positionMs);
            }
        }

        void maybeStart() {
            ExoPlayer exoPlayer;
            if (!current() || this.failurePending || this.started || (exoPlayer = this.player) == null || exoPlayer.getPlaybackState() != 3) {
                return;
            }
            if (!ProtectedPolicy.duration(this.player.getDuration(), this.expected)) {
                trace("player duration validation failed; actualMs=" + this.player.getDuration() + " expectedMs=" + this.expected);
                fail("protected asset duration mismatch");
                return;
            }
            if (!this.keysLoaded) {
                trace("player ready; still waiting for platform license success");
                return;
            }
            trace("licensed start decision; requestedPlay=" + this.wantPlay + " targetMs=" + this.resumeAt + " seeking=" + this.seeking + " playerPositionMs=" + this.player.getCurrentPosition());
            this.started = true;
            this.played = true;
            this.recovering = false;
            this.seeking = false;
            ProtectedSpotify.MAIN.removeCallbacks(this.timeout);
            NbStream.setPreparing(false);
            trace("native ready at positionMs=" + this.player.getCurrentPosition() + " sinceFirstTapMs=" + ProtectedSpotify.CLOCK.elapsed(this.query, SystemClock.elapsedRealtime()) + " seekPrepareMs=" + (this.seekRequestedAt == 0 ? -1L : SystemClock.elapsedRealtime() - this.seekRequestedAt));
            if (this.seekRequestedAt != 0) {
                ProtectedDiagnostics.setSeekResult(this.context, "licensed ready; track=" + this.trackId + " ticket=" + this.seek.revision() + " targetMs=" + this.resumeAt + " actualMs=" + this.player.getCurrentPosition() + " requestedPlay=" + this.wantPlay);
            }
            this.requestedAt = SystemClock.elapsedRealtime();
            this.outputStartPosition = this.player.getCurrentPosition();
            this.outputStartBuffers = ProtectedAudioOutput.rendered(this.player);
            this.player.setPlayWhenReady(this.wantPlay);
            status(this.wantPlay ? "native play requested; checking output" : "protected player ready, paused");
            startOutputProbe();
            if (this.reassertHandoff) {
                ProtectedSpotify.MAIN.postDelayed(new Runnable() {
                    @Override
                    public final void run() {
                        reassertHandoff();
                    }
                }, 250L);
                ProtectedSpotify.MAIN.postDelayed(new Runnable() {
                    @Override
                    public final void run() {
                        reassertHandoff();
                    }
                }, 750L);
            }
        }

        void reassertHandoff() {
            ExoPlayer exoPlayer;
            if (current() && (exoPlayer = this.player) != null && exoPlayer.getPlayWhenReady() && this.player.getPlaybackSuppressionReason() == 0 && this.player.getPlaybackState() == 3) {
                this.player.play();
                trace("guarded browser handoff reasserted existing native play intent");
            }
        }

        void restoreBrowserInterruption() {
            if (!current() || this.failurePending || this.player == null || this.recovering) {
                return;
            }
            try {
                if (ProtectedSpotify.field(ProtectedSpotify.OWNER, "player") == this.player && !Boolean.TRUE.equals(ProtectedSpotify.field(ProtectedSpotify.OWNER, "isCrossfading")) && this.player.getPlaybackState() == 3 && ProtectedContinuity.restoreBrowserInterruption(this.wantPlay, this.started, this.player.getPlayWhenReady(), SystemClock.elapsedRealtime(), this.focusLossAt)) {
                    this.player.play();
                    trace("native focus reasserted after suppressing this app's Firefox play event");
                }
            } catch (Throwable th) {
                error(th);
            }
        }

        void startOutputProbe() {
            ProtectedSpotify.MAIN.removeCallbacks(this.outputProbe);
            this.requestedAt = SystemClock.elapsedRealtime();
            this.outputStartPosition = this.player.getCurrentPosition();
            int iRendered = ProtectedAudioOutput.rendered(this.player);
            this.outputStartBuffers = iRendered;
            this.outputConfirmed = false;
            this.outputProbeCount = 0;
            this.continuity.reset(this.requestedAt, this.outputStartPosition, iRendered);
            this.timeline.reset(this.requestedAt, this.outputStartPosition);
            ProtectedPlatformProbe.Snapshot snapshot = ProtectedPlatformProbe.read(this.player);
            this.platformContinuity.reset(this.requestedAt, snapshot == null ? 0L : snapshot.headMs(), snapshot != null ? (int) snapshot.head : 0);
            ProtectedSpotify.MAIN.postDelayed(this.outputProbe, 1000L);
        }

        void probeOutput() {
            ProtectedSamples protectedSamples;
            String strDescribe;
            ProtectedCodec.Trace trace;
            String strDescribe2;
            String str;
            ProtectedCryptoAudit protectedCryptoAudit;
            ProtectedNativeComparison protectedNativeComparison;
            ProtectedCodec.Trace trace2;
            ProtectedSamples protectedSamples2;
            if (!current() || !this.started || this.player == null || this.failurePending) {
                return;
            }
            try {
                Object objField = ProtectedSpotify.field(ProtectedSpotify.OWNER, "player");
                ExoPlayer exoPlayer = this.player;
                if (objField != exoPlayer) {
                    trace("output monitor stopped: native player replaced by transition");
                    close(false);
                    ProtectedSpotify.active = null;
                    return;
                }
                int i = this.outputProbeCount;
                if (i < 12) {
                    String strDescribe3 = ProtectedAudioOutput.describe(this.context, this.player);
                    protectedSamples = this.samples;
                    if (protectedSamples == null) {
                        strDescribe = "sample routing unavailable";
                    } else {
                        strDescribe = protectedSamples.describe();
                    }
                    trace = this.codecTrace;
                    if (trace == null) {
                        strDescribe2 = "codec metadata unavailable";
                    } else {
                        strDescribe2 = trace.describe();
                    }
                    str = "native output stalled: ";
                    trace("native output probe: " + strDescribe3 + " " + strDescribe + " " + strDescribe2);
                    String strDescribe4 = ProtectedBarsProbe.describe();
                    StringBuilder sb = new StringBuilder("existing visualizer signal: ");
                    sb.append(strDescribe4);
                    trace(sb.toString());
                    protectedCryptoAudit = this.cryptoAudit;
                    if (protectedCryptoAudit != null) {
                        trace("protected metadata validation: " + protectedCryptoAudit.describe());
                        ProtectedDiagnostics.setCryptoValidation(this.context, this.cryptoAudit.describe());
                    }
                    protectedNativeComparison = this.nativeComparison;
                    if (protectedNativeComparison != null) {
                        trace("independent source validation: " + protectedNativeComparison.describe());
                        ProtectedDiagnostics.setNativeComparison(this.context, this.nativeComparison.describe());
                    }
                    trace2 = this.codecTrace;
                    if (trace2 != null) {
                        trace2.metricsRequested.set(true);
                    }
                } else {
                    if (i % (exoPlayer.getPlayWhenReady() ? 60 : 120) == 0) {
                        String strDescribe5 = ProtectedAudioOutput.describe(this.context, this.player);
                        protectedSamples = this.samples;
                        if (protectedSamples == null) {
                            strDescribe = "sample routing unavailable";
                        } else {
                            strDescribe = protectedSamples.describe();
                        }
                        trace = this.codecTrace;
                        if (trace == null) {
                            strDescribe2 = "codec metadata unavailable";
                        } else {
                            strDescribe2 = trace.describe();
                        }
                        str = "native output stalled: ";
                        trace("native output probe: " + strDescribe5 + " " + strDescribe + " " + strDescribe2);
                        String strDescribe6 = ProtectedBarsProbe.describe();
                        StringBuilder sb2 = new StringBuilder("existing visualizer signal: ");
                        sb2.append(strDescribe6);
                        trace(sb2.toString());
                        protectedCryptoAudit = this.cryptoAudit;
                        if (protectedCryptoAudit != null) {
                            trace("protected metadata validation: " + protectedCryptoAudit.describe());
                            ProtectedDiagnostics.setCryptoValidation(this.context, this.cryptoAudit.describe());
                        }
                        protectedNativeComparison = this.nativeComparison;
                        if (protectedNativeComparison != null) {
                            trace("independent source validation: " + protectedNativeComparison.describe());
                            ProtectedDiagnostics.setNativeComparison(this.context, this.nativeComparison.describe());
                        }
                        trace2 = this.codecTrace;
                        if (trace2 != null) {
                            trace2.metricsRequested.set(true);
                        }
                    } else {
                        str = "native output stalled: ";
                    }
                }
                boolean zEquals = Boolean.TRUE.equals(ProtectedSpotify.field(ProtectedSpotify.OWNER, "isCrossfading"));
                if (this.player.isPlaying() && !zEquals && !this.seeking && this.timeline.invalid(SystemClock.elapsedRealtime(), this.player.getCurrentPosition(), this.player.getPlaybackParameters().speed)) {
                    trace("protected timestamp jump; actualMs=" + this.player.getCurrentPosition() + " trustedMs=" + this.timeline.trusted());
                    this.resumeAt = this.timeline.trusted();
                    this.started = false;
                    ProtectedDiagnostics.setSeekResult(this.context, "timestamp rejected; resumeMs=" + this.resumeAt);
                    fail("protected audio timestamp jump");
                    return;
                }
                int iRendered = ProtectedAudioOutput.rendered(this.player);
                if (!this.outputConfirmed && ProtectedAudioOutput.outputConfirmed(this.player.isPlaying(), this.player.getCurrentPosition(), this.outputStartPosition, iRendered, this.outputStartBuffers)) {
                    this.outputConfirmed = true;
                    status("native renderer output confirmed");
                    if (this.seekRequestedAt != 0) {
                        ProtectedDiagnostics.setSeekResult(this.context, "clock and renderer advancing; track=" + this.trackId + " ticket=" + this.seek.revision() + " targetMs=" + this.resumeAt + " " + ProtectedAudioOutput.describe(this.context, this.player));
                    }
                    ProtectedSpotify.CLOCK.output(this.query);
                }
                if (this.outputConfirmed && (protectedSamples2 = this.samples) != null && protectedSamples2.encrypted > 0 && this.samples.firstEncryptedUs >= 0 && this.player.getCurrentPosition() > (this.samples.firstEncryptedUs / 1000) + 500 && !this.remembered) {
                    this.remembered = true;
                    long now = System.currentTimeMillis();
                    SharedPreferences prefs = ProtectedSpotify.preferences(this.context);
                    prefs.edit().putLong("fallback_at_" + this.trackId, now).putLong("fallback_duration_" + this.trackId, this.expected).apply();
                    ProtectedSpotify.maybePruneExpiredTrackKeys(prefs, now);
                }
                int playbackState = this.player.getPlaybackState();
                if (this.continuity.stalled(SystemClock.elapsedRealtime(), this.player.getPlayWhenReady(), this.player.getPlaybackSuppressionReason(), playbackState == 3 || playbackState == 2 || playbackState == 1, this.player.getCurrentPosition(), iRendered, this.expected, zEquals)) {
                    trace(str + ProtectedAudioOutput.describe(this.context, this.player));
                    recover("native renderer or network stalled");
                    return;
                }
                ProtectedPlatformProbe.Snapshot snapshot = ProtectedPlatformProbe.read(this.player);
                if (snapshot != null) {
                    if (this.platformContinuity.stalled(SystemClock.elapsedRealtime(), this.player.getPlayWhenReady(), this.player.getPlaybackSuppressionReason(), playbackState == 3 && this.player.getCurrentPosition() < this.expected - 2000, snapshot.headMs(), (int) snapshot.head, Long.MAX_VALUE, zEquals)) {
                        trace("Android audio track stopped advancing: " + String.valueOf(snapshot));
                        recover("Android audio track stopped advancing");
                        return;
                    }
                }
                this.outputProbeCount++;
                ProtectedSpotify.MAIN.postDelayed(this.outputProbe, 1000L);
            } catch (Throwable th) {
                error(th);
            }
        }

        void recover(String str) {
            ExoPlayer exoPlayer;
            if (!current() || this.failurePending || this.recovering || (exoPlayer = this.player) == null) {
                return;
            }
            if (!exoPlayer.getPlayWhenReady() || this.player.getPlaybackSuppressionReason() != 0) {
                trace("native recovery deferred: paused or audio focus suppressed");
                return;
            }
            int i = this.recoveries;
            if (i >= 1) {
                fail(str);
                return;
            }
            this.recoveries = i + 1;
            this.recovering = true;
            this.wantPlay = true;
            long jMax = Math.max(0L, this.player.getCurrentPosition());
            this.resumeAt = jMax;
            final long jRequest = this.seek.request(jMax, this.expected);
            this.seeking = true;
            status("recovering encrypted stream at " + this.resumeAt + " ms: " + str);
            detach(true);
            this.started = false;
            this.keysLoaded = false;
            NbStream.setPreparing(true);
            ProtectedSpotify.MAIN.postDelayed(this.timeout, 12000L);
            Thread thread = new Thread(new Runnable() {
                @Override
                public final void run() {
                    m43x367deda2(jRequest);
                }
            }, "SpotifyProtectedReconnect");
            thread.setDaemon(true);
            thread.start();
        }

        void m43x367deda2(final long j) {
            try {
                final String bearer = NbStream.bearer();
                final String cdn = (String) NbStream.legacy("resolveCdn",
                        new Class[]{String.class, String.class, String.class, String.class},
                        new Object[]{this.assetId, bearer, "", "1.2.59.502.gc8679f9c"});
                if (cdn == null || !cdn.startsWith("https://")) {
                    throw new IllegalStateException("encrypted CDN unavailable");
                }
                ProtectedSpotify.MAIN.post(new Runnable() {
                    @Override
                    public final void run() {
                        m41x532aa164(j, cdn, bearer);
                    }
                });
            } catch (Throwable failure) {
                error(failure);
                ProtectedSpotify.MAIN.post(new Runnable() {
                    @Override
                    public final void run() {
                        m42x44d44783(failure);
                    }
                });
            }
        }

        /* synthetic */ void m41x532aa164(long j, String str, String str2) {
            if (current() && this.seek.current(j)) {
                m36xb5f43c08(str, str2);
            }
        }

        /* synthetic */ void m42x44d44783(Throwable th) {
            fail(ProtectedSpotify.safeError(th));
        }

        void fail(String str) {
            ExoPlayer exoPlayer;
            final Attempt attempt;
            if (current()) {
                if (!this.failurePending || this.wantPlay) {
                    boolean reached = this.player != null && this.started && !this.failurePending;
                    if (reached) {
                        this.resumeAt = Math.max(0L, this.player.getCurrentPosition());
                    }
                    ProtectedSpotify.preferences(this.context).edit().remove("fallback_at_" + this.trackId).remove("fallback_duration_" + this.trackId).apply();
                    long handed = com.music.spotui.di.SongPlayer.handOverDirectStart(this.query, this.resumeAt, reached);
                    this.handOverRevision = com.music.spotui.di.SongPlayer.startIntentRevision();
                    if (!((this.failurePending || !this.started || (exoPlayer = this.player) == null) ? this.wantPlay : exoPlayer.getPlayWhenReady())) {
                        this.failurePending = true;
                        this.failureReason = str;
                        this.wantPlay = false;
                        status("native attempt failed while paused: " + str + "; Firefox waits for Play");
                        detach(true);
                        NbStream.setPreparing(false);
                        return;
                    }
                    status("Firefox fallback: " + str);
                    this.finishComparisonAfterFailure = true;
                    close(true);
                    ProtectedSpotify.active = null;
                    NbStream.setPreparing(false);
                    ProtectedSpotify.skipOnce = this.query;
                    try {
                        Object objInstance = ProtectedSpotify.instance(ProtectedSpotify.OWNER);
                        objInstance.getClass().getMethod("playSong", String.class, Context.class).invoke(objInstance, this.query, this.context);
                        trace("Firefox handoff requested; resumePositionMs=" + handed);
                        final long j = handed;
                        if (j <= 0) {
                            return;
                        }
                        final long jLongValue = ((Number) ProtectedSpotify.field(ProtectedSpotify.OWNER, "currentRequestToken")).longValue();
                        ProtectedSpotify.MAIN.postDelayed(new Runnable() {
                            @Override
                            public final void run() {
                                m33lambda$fail$16$commusicspotuistreamProtectedSpotify$Attempt(j, jLongValue);
                            }
                        }, 1500L);
                    } catch (Throwable failure) {
                        error(failure);
                        Log.w(ProtectedSpotify.TAG, "handoff unavailable=" + failure.getClass().getSimpleName());
                    }
                }
            }
        }

        public void m33lambda$fail$16$commusicspotuistreamProtectedSpotify$Attempt(long j, long j2) {
            try {
                if (ProtectedPolicy.current(this.query, j2, String.valueOf(ProtectedSpotify.field(ProtectedSpotify.OWNER, "currentRequest")), ((Number) ProtectedSpotify.field(ProtectedSpotify.OWNER, "currentRequestToken")).longValue())
                        && com.music.spotui.di.SongPlayer.webMayApplyHandOver(this.query, this.handOverRevision)) {
                    Object objInstance = ProtectedSpotify.instance(ProtectedSpotify.WEB);
                    objInstance.getClass().getMethod("seekTo", Long.TYPE).invoke(objInstance, Long.valueOf(j));
                }
            } catch (Throwable th) {
                error(th);
            }
        }

        void close(boolean z) {
            ProtectedCodec.Trace trace = this.codecTrace;
            if (trace != null) {
                trace("final codec evidence: " + trace.describe());
            }
            ProtectedCryptoAudit protectedCryptoAudit = this.cryptoAudit;
            if (protectedCryptoAudit != null) {
                trace("final protected validation: " + protectedCryptoAudit.describe());
            }
            ProtectedNativeComparison protectedNativeComparison = this.nativeComparison;
            if (protectedNativeComparison != null) {
                trace("final independent validation: " + protectedNativeComparison.describe());
                if (this.finishComparisonAfterFailure) {
                    this.nativeComparison.retire();
                } else {
                    this.nativeComparison.close();
                }
            }
            trace("native attempt closed; stopPlayer=" + z);
            this.closed = true;
            ProtectedCodec.clear(this.codecTrace);
            ProtectedCryptoAudit protectedCryptoAudit2 = this.cryptoAudit;
            if (protectedCryptoAudit2 != null) {
                protectedCryptoAudit2.close();
            }
            detach(z);
        }

        void detach(boolean z) {
            DrmSessionEventListener drmSessionEventListener;
            this.sourceRevision++;
            ProtectedSpotify.MAIN.removeCallbacks(this.timeout);
            ProtectedSpotify.MAIN.removeCallbacks(this.stalled);
            ProtectedSpotify.MAIN.removeCallbacks(this.outputProbe);
            ProtectedSpotify.MAIN.removeCallbacks(this.applySeek);
            MediaSource mediaSource = this.source;
            if (mediaSource != null && (drmSessionEventListener = this.sourceDrmEvents) != null) {
                mediaSource.removeDrmEventListener(drmSessionEventListener);
            }
            ExoPlayer exoPlayer = this.player;
            if (exoPlayer != null) {
                exoPlayer.removeListener(this);
                this.player.removeAnalyticsListener(this);
                if (z) {
                    this.player.setPlayWhenReady(false);
                    this.player.stop();
                    this.player.clearMediaItems();
                }
            }
        }

        void status(String str) {
            String str2 = "track=" + this.trackId + " phase=" + str + " stage=" + this.checkpoint + " elapsedMs=" + (SystemClock.elapsedRealtime() - this.begun);
            ProtectedDiagnostics.recordStatus(this.context, str2);
        }

        void step(String str) {
            this.checkpoint = str;
            trace("entered stage");
        }

        void trace(String str) {
            ProtectedDiagnostics.record(this.context, "attempt=" + this.token + " track=" + this.trackId + " stage=" + this.checkpoint + " elapsedMs=" + (SystemClock.elapsedRealtime() - this.begun) + " " + str);
        }

        void error(Throwable th) {
            ProtectedDiagnostics.failure(this.context, "attempt=" + this.token + " track=" + this.trackId + " stage=" + this.checkpoint + " elapsedMs=" + (SystemClock.elapsedRealtime() - this.begun), th);
        }
    }

    static String safeError(Throwable th) {
        for (Throwable cause = th; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                return "HTTP " + ((HttpDataSource.InvalidResponseCodeException) cause).responseCode;
            }
            String strMessage = ProtectedLogText.message(cause);
            if (!strMessage.isEmpty() && !strMessage.startsWith("message omitted")) {
                return cause.getClass().getSimpleName() + ": " + strMessage;
            }
        }
        return th.getClass().getSimpleName();
    }

    public static Object instance(String str) throws Exception {
        return staticField(str, "INSTANCE", false).get(null);
    }

    public static Object field(String str, String str2) throws Exception {
        return staticField(str, str2, true).get(null);
    }

    public static void setField(String str, String str2, Object obj) throws Exception {
        staticField(str, str2, true).set(null, obj);
    }

    public static Object invokeOwner(String str, Class<?>[] clsArr, Object... objArr) throws Exception {
        StringBuilder signature = new StringBuilder(str);
        for (Class<?> type : clsArr) signature.append(',').append(type.getName());
        String key = signature.toString();
        Method declaredMethod = METHODS.get(key);
        if (declaredMethod == null) {
            declaredMethod = Class.forName(OWNER).getDeclaredMethod(str, clsArr);
            declaredMethod.setAccessible(true);
            METHODS.put(key, declaredMethod);
        }
        return declaredMethod.invoke(instance(OWNER), objArr);
    }

    /** The static field [name] of [className]: declared on that class, or public when [declared] is false. */
    private static Field staticField(String className, String name, boolean declared) throws Exception {
        String key = (declared ? "d:" : "p:") + className + '#' + name;
        Field field = FIELDS.get(key);
        if (field == null) {
            Class<?> type = Class.forName(className);
            field = declared ? type.getDeclaredField(name) : type.getField(name);
            field.setAccessible(true);
            FIELDS.put(key, field);
        }
        return field;
    }
}
