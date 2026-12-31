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
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.music.spotui.update.NetworkNotice;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates in-app caching and session reuse for played Direct tracks, request counting, and
 * exponential rate-limit backoff.
 */
public final class PlaybackStart {
    private static final String TAG = "SpotishitDirect";
    private static final String OWNER = "com.music.spotui.di.SongPlayer";
    private static final String SETTINGS = "com.music.spotui.data.preferences.SettingsPrefKt";
    private static final String DOWNLOAD_CACHE = "com.music.spotui.data.preferences.DownloadCacheKt";

    private static final Handler MAIN = createMainHandler();

    private static Handler createMainHandler() {
        try {
            Looper main = Looper.getMainLooper();
            return main != null ? new Handler(main) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long elapsedMs() {
        try {
            long val = SystemClock.elapsedRealtime();
            if (val > 0L) return val;
        } catch (Throwable ignored) {
        }
        return System.nanoTime() / 1_000_000L;
    }

    private static void safeLogInfo(String msg) {
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    private static void safeLogWarn(String msg) {
        try {
            Log.w(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    private static final long PREPARATION_TTL_MS = 30L * 60L * 1000L;
    private static final long PARKED_SESSION_TTL_MS = 30L * 60L * 1000L;
    private static final int MAX_PARKED_SESSIONS = 10;
    private static final float BACKGROUND_CAPTURE_SPEED = 6.0f;
    private static final float LOW_END_BACKGROUND_CAPTURE_SPEED = 4.0f;
    private static final long MIN_WAV_CACHE_BYTES = 128L * 1024L;
    private static final long MIN_DIRECT_CACHE_BYTES = 32L * 1024L;
    private static final long TRACK_LICENSE_REFUSAL_TTL_MS = 5L * 60L * 1000L;
    private static final long LICENSE_CLUSTER_WINDOW_MS = 60L * 1000L;
    private static final int LICENSE_CLUSTER_THRESHOLD = 3;
    private static final long[] BACKOFF_STEPS_MS = {15_000L, 30_000L, 60_000L, 120_000L, 300_000L};
    private static final long[] HTTP_429_BACKOFF_STEPS_MS = {60_000L, 120_000L, 180_000L, 240_000L, 300_000L};
    private static final int MAX_CLAIMED_DIRECT_TOKENS = 32;

    private static final AtomicLong LICENSE_REQUESTS = new AtomicLong(0L);
    private static final AtomicLong SESSION_OPENS = new AtomicLong(0L);
    private static final AtomicLong SESSION_REUSES = new AtomicLong(0L);
    private static final AtomicLong ASSET_PREP_REUSES = new AtomicLong(0L);
    private static final AtomicLong CACHE_HITS = new AtomicLong(0L);

    // Notes about recent starts, by query. They are cleared when the same query is chosen again,
    // which songs started by the queue rarely are, so only the most recent queries are kept.
    private static final int RECENT_START_QUERIES = 64;
    private static final Map<String, String> CACHE_HIT_QUERIES = com.music.spotui.cache.RecentMap.threadSafe(RECENT_START_QUERIES);
    private static final Set<String> WARM_HIT_QUERIES = Collections.newSetFromMap(com.music.spotui.cache.RecentMap.threadSafe(RECENT_START_QUERIES));
    private static final Set<String> RATE_LIMIT_QUERIES = Collections.newSetFromMap(com.music.spotui.cache.RecentMap.threadSafe(RECENT_START_QUERIES));
    private static final Map<String, Long> TRACK_LICENSE_REFUSALS = new ConcurrentHashMap<>();
    private static final Map<String, Long> RECENT_LICENSE_REFUSAL_TRACKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, AtomicLong> AUDIT_COUNTS = new ConcurrentHashMap<>();
    private static final Object DIRECT_BEGIN_LOCK = new Object();
    private static final LinkedHashMap<String, Boolean> ATTEMPTED_DIRECT_TOKENS = new LinkedHashMap<>(16, 0.75f, true);
    private static volatile ParkedDirectSession activeResumedSession;

    /**
     * The main player that the last park replaced, paired with the player that replaced it.
     * A standby prepared for the next track names the outgoing player it follows. Parking at
     * the start of the next request swaps that player out, so the standby checks this pair to
     * recognise that it still follows the same transition (see CrossfadeStart.followsOutgoing).
     */
    private static volatile Object[] parkSwap = new Object[2];

    private static void noteParkSwap(Object outgoing, Object replacement) {
        parkSwap = new Object[] { outgoing, replacement };
    }

    /**
     * Reports whether [outgoing] was the main player until parking at the start of the current
     * request replaced it with [current].
     */
    public static boolean replacedByParking(Object outgoing, Object current) {
        Object[] swap = parkSwap;
        return outgoing != null && current != null && swap[0] == outgoing && swap[1] == current;
    }

    /**
     * Ends the park relation when either player in it is released, so a released player is no
     * longer reachable through it.
     */
    public static void forgetPlayer(Object player) {
        Object[] swap = parkSwap;
        if (player != null && (swap[0] == player || swap[1] == player)) parkSwap = new Object[2];
        if (player == null) return;
        ParkedDirectSession resumed = activeResumedSession;
        if (resumed != null && resumed.player == player) activeResumedSession = null;
        CrossfadeStart.retire(player);
    }

    /** Removes the playback identity of a parked player that is being released. */
    private static void forgetIdentity(Object player) {
        try {
            Object owner = PlaybackReflect.owner(OWNER);
            if (player == null || PlaybackReflect.field(owner.getClass(), "player") == player) return;
            @SuppressWarnings("unchecked")
            Map<Object, Object> identities = (Map<Object, Object>) PlaybackReflect.field(owner.getClass(), "nativeIdentityByPlayer");
            if (identities != null) identities.remove(player);
        } catch (Throwable ignored) {
        }
    }

    private static final Map<String, RetainedPrep> RETAINED_PREPS = new LinkedHashMap<String, RetainedPrep>(32, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, RetainedPrep> eldest) {
            return size() > 64;
        }
    };

    private static final Map<String, ParkedDirectSession> PARKED_SESSIONS = new LinkedHashMap<>();
    private static final Runnable TRIM_PARKED_SESSIONS = () -> {
        synchronized (PARKED_SESSIONS) {
            trimParkedSessionsLocked();
        }
    };
    /**
     * Tracks whose parked session was released after its background capture saved a complete
     * copy, with the time the session was parked. Playback treats them like a parked session until
     * the same time limit, so a replay still reaches the saved copy first. Guarded by
     * [PARKED_SESSIONS].
     */
    private static final Map<String, Long> RETIRED_SESSION_COPIES = new LinkedHashMap<>();
    private static final int MAX_RETIRED_SESSION_COPIES = 20;
    private static ParkedDirectSession activeBackgroundCapture;
    /**
     * Parked sessions waiting for their background capture while another one runs. Only one
     * parked player decodes at a time; the others keep their partial capture and continue in
     * order, so parking a second track no longer discards the first track's unfinished copy.
     * Accessed on the main thread only.
     */
    private static final java.util.ArrayDeque<QueuedCapture> QUEUED_BACKGROUND_CAPTURES = new java.util.ArrayDeque<>();

    private static final class QueuedCapture {
        final Context context;
        final ParkedDirectSession session;
        final String query;

        QueuedCapture(Context context, ParkedDirectSession session, String query) {
            this.context = context;
            this.session = session;
            this.query = query;
        }
    }

    private static volatile int backoffLevel;
    private static volatile long backoffUntilElapsedMs;
    private static boolean backoffLoaded;
    private static volatile boolean httpRateLimited;
    private static long observedLicenseRetryUntil;
    private static volatile String lastBackoffReason = "";
    private static volatile long lastRateLimitNoticeElapsedMs;
    private static final long RATE_LIMIT_NOTICE_DEBOUNCE_MS = 10_000L;

    private PlaybackStart() {
    }

    static int limit(int count) {
        return Math.max(0, Math.min(count, 12));
    }

    private static final class RetainedPrep {
        final String key;
        final String trackId;
        final Object entry;
        final String assetId;
        final String bearer;
        final long savedAtElapsedMs;

        RetainedPrep(String key, String trackId, Object entry, String assetId, String bearer, long savedAtElapsedMs) {
            this.key = key;
            this.trackId = trackId;
            this.entry = entry;
            this.assetId = assetId;
            this.bearer = bearer;
            this.savedAtElapsedMs = savedAtElapsedMs;
        }
    }

    private static final class ParkedDirectSession {
        final String query;
        final String trackId;
        final String assetId;
        final String bearer;
        final ExoPlayer player;
        final Object filter;
        final Object visualizer;
        final MediaSource source;
        final long parkedAtElapsedMs;
        Player.Listener backgroundCaptureListener;
        long backgroundCaptureStartedAtMs;

        ParkedDirectSession(
                String query,
                String trackId,
                String assetId,
                String bearer,
                ExoPlayer player,
                Object filter,
                Object visualizer,
                MediaSource source,
                long parkedAtElapsedMs) {
            this.query = query;
            this.trackId = trackId;
            this.assetId = assetId;
            this.bearer = bearer;
            this.player = player;
            this.filter = filter;
            this.visualizer = visualizer;
            this.source = source;
            this.parkedAtElapsedMs = parkedAtElapsedMs;
        }
    }

    public static long cacheHitCount() {
        return CACHE_HITS.get();
    }

    public static String countsSummary() {
        return "licenseRequests=" + LICENSE_REQUESTS.get()
                + " sessionOpens=" + SESSION_OPENS.get()
                + " sessionReuses=" + SESSION_REUSES.get()
                + " assetPrepReuses=" + ASSET_PREP_REUSES.get()
                + " cacheHits=" + CACHE_HITS.get()
                + " backoffRemainingMs=" + backoffRemainingMs();
    }

    public static String diagnosticsSummary() {
        return countsSummary();
    }

    public static void recordDiagnostic(Context context, String msg) {
        if (context == null || msg == null) return;
        try {
            ProtectedDiagnostics.record(context.getApplicationContext(), msg);
        } catch (Throwable ignored) {
        }
    }

    public static void resetBackoff() {
        resetBackoffOnSuccess(null, null);
    }

    /**
     * Returns a screen-independent session key for [query]. Spotify track queries that carry a
     * screen-specific suffix after `|` (such as Liked Songs rows) normalize to `spotify:track:<id>`
     * so parked sessions and cache hits match across screens.
     */
    static String canonicalSessionKey(String query) {
        if (query == null || query.isEmpty()) return "";
        if (query.startsWith("spotify:track:")) {
            int pipe = query.indexOf('|');
            String base = pipe > 0 ? query.substring(0, pipe) : query;
            String id = base.substring("spotify:track:".length());
            if (id.length() == 22) return "spotify:track:" + id;
            return base;
        }
        return query;
    }

    private static String extractTrackId(String query) {
        String key = canonicalSessionKey(query);
        if (key.startsWith("spotify:track:")) {
            return key.substring("spotify:track:".length());
        }
        return key;
    }

    public static void logTapToAudio(Context context, String query, String provider, long tapToAudioMs) {
        if ("Direct".equals(provider) && query != null && !query.isEmpty()) {
            captureActivePreparation(extractTrackId(query));
        }
        String track = query != null && query.startsWith("spotify:track:")
                ? query.substring("spotify:track:".length())
                : (query == null ? "" : query);
        String cacheKind = query == null ? null : CACHE_HIT_QUERIES.get(query);
        String warm = wasWarmHit(query) ? "hit" : "miss";
        String line = "start track=" + track
                + " provider=" + (provider == null || provider.isEmpty() ? "Native" : provider)
                + " cache=" + (cacheKind == null ? "miss" : "hit cacheKind=" + cacheKind)
                + " warm=" + warm
                + " tapToAudioMs=" + tapToAudioMs
                + " " + countsSummary();
        safeLogInfo(line);
        recordDiagnostic(context, line);
    }

    public static void logCounts(Context context, String event) {
        String msg = "direct-metrics event=" + event + " " + countsSummary();
        safeLogInfo(msg);
        if (context != null) {
            try {
                ProtectedDiagnostics.record(context.getApplicationContext(), msg);
            } catch (Throwable ignored) {
            }
        }
    }

    private static SharedPreferences backoffPreferences(Context context) {
        return context.getSharedPreferences("spotishit_playback_backoff", Context.MODE_PRIVATE);
    }

    public static synchronized void restoreBackoff(Context context) {
        if (context == null || backoffLoaded) return;
        backoffLoaded = true;
        SharedPreferences prefs = backoffPreferences(context);
        int level = prefs.getInt("level", 0);
        long maxDuration = prefs.getLong("duration", 0L);
        long remaining = remainingSavedBackoffMs(level, prefs.getLong("until", 0L), System.currentTimeMillis(), maxDuration);
        if (remaining == 0L) return;

        backoffLevel = level;
        backoffUntilElapsedMs = elapsedMs() + remaining;
        lastBackoffReason = "previous request rate-limit or license refusal";
        httpRateLimited = prefs.getBoolean("http_rate_limited", false);
    }

    static long remainingSavedBackoffMs(int level, long deadlineMs, long nowMs) {
        return remainingSavedBackoffMs(level, deadlineMs, nowMs, 0L);
    }

    static long remainingSavedBackoffMs(int level, long deadlineMs, long nowMs, long durationMs) {
        if (level <= 0 || level > BACKOFF_STEPS_MS.length) return 0L;
        long remaining = deadlineMs - nowMs;
        return remaining > 0L && remaining <= Math.max(durationMs, BACKOFF_STEPS_MS[level - 1]) ? remaining : 0L;
    }

    public static boolean isInBackoff() {
        return backoffRemainingMs() > 0L;
    }

    public static boolean isInBackoff(Context context, String query) {
        long remaining = backoffRemainingMs();
        if (remaining > 0L) {
            if (query != null && !query.isEmpty()) {
                RATE_LIMIT_QUERIES.add(query);
            }
            String msg = "Direct skipped during rate-limit backoff (" + remaining + "ms left, reason=" + lastBackoffReason + ") for " + query;
            safeLogWarn(msg);
            if (context != null) {
                try {
                    ProtectedDiagnostics.record(context.getApplicationContext(), msg);
                } catch (Throwable ignored) {
                }
            }
            return true;
        }
        String key = canonicalSessionKey(query);
        if (!key.isEmpty()) {
            Long trackUntil = TRACK_LICENSE_REFUSALS.get(key);
            if (trackUntil != null) {
                long trackRemaining = trackUntil - elapsedMs();
                if (trackRemaining > 0L) {
                    if (query != null && !query.isEmpty()) {
                        RATE_LIMIT_QUERIES.add(query);
                    }
                    String msg = "Direct skipped for recently refused track (" + trackRemaining + "ms left) for " + query;
                    safeLogWarn(msg);
                    return true;
                }
                TRACK_LICENSE_REFUSALS.remove(key, trackUntil);
            }
        }
        return false;
    }

    public static boolean isHttpRateLimited() {
        return httpRateLimited && isInBackoff();
    }

    public static long backoffRemainingMs() {
        long until = backoffUntilElapsedMs;
        if (until <= 0L) return 0L;
        long rem = until - elapsedMs();
        return Math.max(0L, rem);
    }

    /** Remaining Direct cooldown rounded up to whole seconds, or 0 when inactive. */
    public static int backoffRemainingSeconds() {
        long ms = backoffRemainingMs();
        return ms <= 0L ? 0 : (int) ((ms + 999L) / 1_000L);
    }

    public static synchronized void noteLicenseRetryAfter(Context context, long durationMs) {
        if (durationMs <= 0L) return;
        safeLogInfo("Direct license Retry-After requested " + durationMs + "ms");
        long deadline = elapsedMs() + durationMs;
        observedLicenseRetryUntil = Math.max(observedLicenseRetryUntil, deadline);
        if (httpRateLimited && isInBackoff() && deadline > backoffUntilElapsedMs) {
            backoffUntilElapsedMs = deadline;
            saveBackoff(context, durationMs);
        }
    }

    /**
     * Records an observed HTTP 429 response from the Direct DRM license request, even when the
     * server omits the Retry-After header, so backoff and user rate-limit notices activate promptly.
     */
    public static synchronized void noteHttp429Observed(Context context, String query, long retryAfterMs) {
        if (retryAfterMs > 0L) {
            noteLicenseRetryAfter(context, retryAfterMs);
        }
        if (!httpRateLimited || !isInBackoff()) {
            noteRateLimitOrLicenseFailure(context, query, "license rejected: HTTP 429");
        }
    }

    private static void saveBackoff(Context context, long durationMs) {
        if (context == null) return;
        backoffPreferences(context).edit()
                .putInt("level", backoffLevel)
                .putBoolean("http_rate_limited", httpRateLimited)
                .putLong("duration", durationMs)
                .putLong("until", System.currentTimeMillis() + durationMs)
                .apply();
    }

    /** Emits a user-facing notice when Direct playback is blocked by HTTP rate limiting. */
    public static void notifyDirectRateLimited(boolean waitingToRetry, boolean fellBackToAnotherSource, boolean force) {
        long now = elapsedMs();
        if (!force && now - lastRateLimitNoticeElapsedMs < RATE_LIMIT_NOTICE_DEBOUNCE_MS) {
            return;
        }
        lastRateLimitNoticeElapsedMs = now;
        try {
            com.music.spotui.extensions.ExtensionEvents.INSTANCE.emit(
                    new com.music.spotui.extensions.ExtensionEvent.DirectRateLimited(
                            backoffRemainingSeconds(),
                            waitingToRetry,
                            fellBackToAnotherSource));
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void noteRateLimitOrLicenseFailure(Context context, String query, String reason) {
        restoreBackoff(context);
        if (query != null && !query.isEmpty()) {
            RATE_LIMIT_QUERIES.add(query);
        }
        String normalizedReason = reason == null ? "" : reason.toLowerCase(java.util.Locale.ROOT);
        boolean is429 = normalizedReason.contains("429")
                || normalizedReason.contains("too many requests")
                || normalizedReason.contains("rate limit");
        long now = elapsedMs();
        String trackKey = canonicalSessionKey(query);
        if (!is429 && !trackKey.isEmpty()) {
            // Repeated refusals of different tracks on this device mean the license service does
            // not accept its DRM module; the verdict lets routing skip Direct here.
            DirectDeviceVerdict.noteRefusal(context, trackKey, reason);
            // Isolate single-track license refusals (such as HTTP 403) so they do not block Direct
            // for other tracks or pause extension prefetch. Escalate to global backoff only when
            // multiple distinct tracks fail consecutively in a short window.
            TRACK_LICENSE_REFUSALS.put(trackKey, now + TRACK_LICENSE_REFUSAL_TTL_MS);
            RECENT_LICENSE_REFUSAL_TRACKS.entrySet().removeIf(e -> now - e.getValue() > LICENSE_CLUSTER_WINDOW_MS);
            RECENT_LICENSE_REFUSAL_TRACKS.put(trackKey, now);
            if (RECENT_LICENSE_REFUSAL_TRACKS.size() < LICENSE_CLUSTER_THRESHOLD) {
                httpRateLimited = false;
                lastBackoffReason = reason == null ? "license-refused" : reason;
                auditEvent("direct_track_license_refused");
                String msg = "Direct track license refusal isolated for " + trackKey
                        + " (cluster=" + RECENT_LICENSE_REFUSAL_TRACKS.size() + "/" + LICENSE_CLUSTER_THRESHOLD + ")"
                        + " reason=" + lastBackoffReason;
                safeLogWarn(msg);
                if (context != null) {
                    try {
                        ProtectedDiagnostics.record(context.getApplicationContext(), msg);
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
        }
        int level = Math.min(backoffLevel + 1, BACKOFF_STEPS_MS.length);
        backoffLevel = level;
        lastBackoffReason = reason == null ? "license-or-429" : reason;
        httpRateLimited = is429;
        long durationMs = httpRateLimited ? HTTP_429_BACKOFF_STEPS_MS[level - 1] : BACKOFF_STEPS_MS[level - 1];
        if (httpRateLimited) {
            long serverDelayMs = observedLicenseRetryUntil - now;
            durationMs = Math.max(durationMs, serverDelayMs > 0L ? serverDelayMs : HTTP_429_BACKOFF_STEPS_MS[0]);
        }
        observedLicenseRetryUntil = 0L;
        backoffUntilElapsedMs = now + durationMs;
        saveBackoff(context, durationMs);
        auditEvent(httpRateLimited ? "direct_http_429" : "direct_license_backoff");
        String msg = "Direct rate-limit/license backoff level=" + level
                + " backoffMs=" + durationMs
                + " query=" + query
                + " reason=" + lastBackoffReason
                + " " + countsSummary();
        safeLogWarn(msg);
        if (context != null) {
            try {
                ProtectedDiagnostics.record(context.getApplicationContext(), msg);
            } catch (Throwable ignored) {
            }
        }
        if (httpRateLimited && context != null) {
            notifyDirectRateLimited(false, true, false);
            moveDirectToRestedAccount(context.getApplicationContext(), durationMs);
        }
    }

    /**
     * Asks the Spotify accounts list to move Direct to an account that is not rate limited. When
     * it moved, the wait recorded for the previous account no longer applies, so the next Direct
     * request is made at once with the new account.
     */
    private static void moveDirectToRestedAccount(Context app, long waitMs) {
        Thread worker = new Thread(() -> {
            try {
                if (com.music.spotui.accounts.SpotifyAccountPool.onDirectRateLimited(app, waitMs)) {
                    clearBackoffAfterAccountMove(app);
                }
            } catch (Throwable error) {
                safeLogWarn("Direct account move skipped: " + error.getClass().getSimpleName());
            }
        }, "spotishit-direct-account-move");
        worker.setDaemon(true);
        worker.start();
    }

    static synchronized void clearBackoffAfterAccountMove(Context context) {
        backoffLevel = 0;
        backoffUntilElapsedMs = 0L;
        httpRateLimited = false;
        lastBackoffReason = "";
        observedLicenseRetryUntil = 0L;
        // The active fallback still needs the failed request's marker to avoid skipping the track.
        if (context != null) {
            backoffPreferences(context).edit().remove("level").remove("until").remove("duration").remove("http_rate_limited").apply();
        }
        logCounts(context, "backoff-cleared-account-moved");
    }

    public static synchronized void resetBackoffOnSuccess(Context context, String query) {
        observedLicenseRetryUntil = 0L;
        RECENT_LICENSE_REFUSAL_TRACKS.clear();
        if (query != null) {
            RATE_LIMIT_QUERIES.remove(query);
            String key = canonicalSessionKey(query);
            if (!key.isEmpty()) TRACK_LICENSE_REFUSALS.remove(key);
        } else {
            TRACK_LICENSE_REFUSALS.clear();
        }
        if (backoffLevel > 0 || backoffUntilElapsedMs > 0L) {
            backoffLevel = 0;
            backoffUntilElapsedMs = 0L;
            lastBackoffReason = "";
            httpRateLimited = false;
            if (context != null) backoffPreferences(context).edit().remove("level").remove("until").remove("duration").remove("http_rate_limited").apply();
            logCounts(context, "backoff-cleared");
        }
    }

    public static boolean isRateLimitOrLicenseFailure(Context context, String query) {
        return isInBackoff() || (query != null && RATE_LIMIT_QUERIES.contains(query));
    }

    private static boolean isRateLimitOrLicenseText(String text) {
        if (text == null || text.isEmpty()) return false;
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("429")
                || lower.contains("license rejected")
                || lower.contains("too many requests")
                || lower.contains("rate limit")
                || lower.contains("keysexpired");
    }

    /**
     * Checks whether this `playSong` call is a reflective fallback handoff from
     * `ProtectedSpotify$Attempt.fail`. When it is, records rate-limit backoff if the failure was a
     * 429 or license refusal, and returns true so `SongPlayer` treats this call as the single
     * fallback attempt rather than starting a second retry loop.
     */
    public static boolean consumeDirectFallbackHandoff(Context context, String query, Object song, long token) {
        if (context == null || query == null || query.isEmpty() || song == null ||
                Looper.myLooper() != Looper.getMainLooper()) return false;
        try {
            if (!query.equals(PlaybackReflect.field(ProtectedSpotify.class, "skipOnce"))) return false;

            // The normal entry point consumes the matching handoff without opening a license request.
            // Do this before routing so a cooldown cannot leave the handoff pending for the next tap.
            ProtectedSpotify.begin(context, query, song, token);
            String status = ProtectedDiagnostics.lastStatus(context);
            if (isRateLimitOrLicenseText(status)) {
                noteRateLimitOrLicenseFailure(context, query, status);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Whether this `playSong` call for [query] is the request that a failed Direct attempt makes
     * for its own song (see `ProtectedSpotify$Attempt.fail`). The mark is read before
     * [consumeDirectFallbackHandoff] consumes it, and it does not depend on the queue entry.
     */
    public static boolean isDirectFailureRestart(String query) {
        if (query == null || query.isEmpty()) return false;
        try {
            return query.equals(PlaybackReflect.field(ProtectedSpotify.class, "skipOnce"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void beforeDirectBegin(Context context, String query, Object song) {
        boolean prepReused = prepareRetainedDirectAsset(song);
        noteDirectBeginStarted(context, query, song, prepReused);
    }

    /** Restores any retained Direct preparation for [song] before invoking [ProtectedSpotify.begin]. */
    public static boolean prepareRetainedDirectAsset(Object song) {
        String trackId = "";
        long duration = 0L;
        try {
            trackId = DownloadReuse.text(song, "getSpotifyTrackId");
            duration = number(song, "getDurationMs");
        } catch (Throwable ignored) {
        }
        return restoreRetainedPreparation(trackId, duration);
    }

    /** Records metrics and diagnostics once [ProtectedSpotify.begin] accepts a request. */
    private static void noteDirectBeginStarted(Context context, String query, Object song, boolean prepReused) {
        String trackId = "";
        try {
            trackId = DownloadReuse.text(song, "getSpotifyTrackId");
        } catch (Throwable ignored) {
        }
        activeResumedSession = null;
        if (prepReused) {
            ASSET_PREP_REUSES.incrementAndGet();
            if (query != null) WARM_HIT_QUERIES.add(query);
        }
        LICENSE_REQUESTS.incrementAndGet();
        SESSION_OPENS.incrementAndGet();
        auditEvent("direct_begin");
        logCounts(context, "direct-begin:" + trackId);
    }

    /**
     * Executes at most one serialized Direct attempt for `(token, query)`: resumes a parked session
     * first if healthy, skips cleanly if backed off or already attempted for this request token, and
     * increments license counters only if [ProtectedSpotify.begin] actually accepts the attempt.
     */
    public static boolean beginDirectSingleFlight(Context context, String query, Object song, long token) {
        if (context == null || query == null || query.isEmpty() || song == null) return false;
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        if (tryResumeParkedDirectSession(context, query, song, token)) {
            return true;
        }
        if (isInBackoff(context, query)) {
            auditEvent("direct_backoff_skip");
            return false;
        }
        String dedupeKey = token + "|" + query;
        synchronized (DIRECT_BEGIN_LOCK) {
            if (token > 0L) {
                if (Boolean.TRUE.equals(ATTEMPTED_DIRECT_TOKENS.get(dedupeKey))) {
                    auditEvent("direct_deduped");
                    safeLogInfo("Skipping duplicate Direct begin for token=" + token + " query=" + query);
                    return false;
                }
                ATTEMPTED_DIRECT_TOKENS.put(dedupeKey, Boolean.TRUE);
                while (ATTEMPTED_DIRECT_TOKENS.size() > MAX_CLAIMED_DIRECT_TOKENS) {
                    Iterator<String> it = ATTEMPTED_DIRECT_TOKENS.keySet().iterator();
                    if (!it.hasNext()) break;
                    it.next();
                    it.remove();
                }
            }
            boolean prepReused = prepareRetainedDirectAsset(song);
            boolean started = beginAtRestorePoint(context, query, song, token);
            if (started) {
                noteDirectBeginStarted(context, query, song, prepReused);
            } else {
                auditEvent("direct_declined");
            }
            return started;
        }
    }

    public static void clearActiveResumedSession() {
        activeResumedSession = null;
    }

    /**
     * Starts a Direct attempt and, when the restore point (or the start target held for this
     * request) names it, asks the attempt to prepare at that position. The position stays held
     * for the request until a route starts playing it: if the attempt fails before its first
     * audio, the fallback route that starts the same request receives it, and a seek made
     * meanwhile replaces it (see SongPlayer.seekDirect).
     */
    public static boolean beginAtRestorePoint(Context context, String query, Object song, long token) {
        if (!ProtectedSpotify.begin(context, query, song, token)) return false;
        long position = com.music.spotui.di.SongPlayer.takeRestorePositionFor(query);
        if (position > 0L && !com.music.spotui.di.SongPlayer.seekDirect(position)) {
            safeLogInfo("Direct start did not accept the restore point of " + position + " ms");
        }
        return true;
    }

    /**
     * Extension prewarming pauses while Direct is starting a track, during a Direct backoff and
     * while Spotify rate-limits requests. Steady Direct playback does not pause it: when Direct
     * plays because an extension was not ready, the extension still has to prepare the next
     * tracks so that they can start instantly.
     */
    public static boolean shouldSuppressExtensionPrefetch(Context context) {
        return isInBackoff() || isHttpRateLimited() || isDirectPreparing();
    }

    public static boolean shouldSuppressPluginPrefetch(Context context, String pluginId) {
        return shouldSuppressExtensionPrefetch(context);
    }

    /** Reports whether a Direct attempt owns playback and has not reached steady playback yet. */
    public static boolean isDirectPreparing() {
        try {
            return ProtectedSpotify.owns() && ProtectedOwnership.preparing();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static long auditEvent(String category) {
        if (category == null || category.isEmpty()) return 0L;
        AtomicLong counter = AUDIT_COUNTS.get(category);
        if (counter == null) {
            counter = new AtomicLong(0L);
            AtomicLong prev = AUDIT_COUNTS.putIfAbsent(category, counter);
            if (prev != null) counter = prev;
        }
        return counter.incrementAndGet();
    }

    public static void auditNetworkRequest(String category, String detail, int statusCode) {
        String key = (category == null || category.isEmpty()) ? "other" : category;
        long n = auditEvent("net_" + key);
        try {
            Log.d("SpotishitAudit", "net category=" + key + " count=" + n + " status=" + statusCode
                    + " detail=" + (detail == null ? "" : detail)
                    + " licenseRequests=" + LICENSE_REQUESTS.get()
                    + " sessionReuses=" + SESSION_REUSES.get());
        } catch (Throwable ignored) {
        }
    }

    public static void noteCacheHit(Context context, String query, String kind) {
        if (query != null && !query.isEmpty()) {
            CACHE_HIT_QUERIES.put(query, kind);
        }
        CACHE_HITS.incrementAndGet();
        logCounts(context, "cache-hit:" + kind);
    }

    public static boolean wasCacheHit(String query) {
        return query != null && CACHE_HIT_QUERIES.containsKey(query);
    }

    public static void noteWarmHit(String query) {
        if (query != null && !query.isEmpty()) {
            WARM_HIT_QUERIES.add(query);
        }
    }

    public static boolean wasWarmHit(String query) {
        return query != null && WARM_HIT_QUERIES.contains(query);
    }

    public static boolean webFirst(Context context, String query) {
        if (context != null && context.getSharedPreferences("spotify_protected", 0).getBoolean("enabled", true)) {
            return false;
        }
        return ProviderBridge.current().webFirst(context, query);
    }

    public static boolean preferred(Context context, String query, Object song, long token) {
        if (context == null || query == null || song == null) return false;
        try {
            if (query.equals(PlaybackReflect.field(ProtectedSpotify.class, "skipOnce"))) return false;
        } catch (Throwable ignored) {
        }
        if (Boolean.TRUE.equals(NativePrefetch.begin(context, query, song, token))) {
            return true;
        }
        if (tryResumeParkedDirectSession(context, query, song, token)) {
            return true;
        }
        if (isInBackoff(context, query)) {
            return false;
        }
        beforeDirectBegin(context, query, song);
        return beginAtRestorePoint(context, query, song, token);
    }

    public static void selected(Context context, String query) {
        selected(context, query, false);
    }

    public static void selected(Context context, String query, boolean handoff) {
        ProviderBridge.current().selected(context, query);
        if (!handoff && query != null && !query.isEmpty()) {
            CACHE_HIT_QUERIES.remove(query);
            WARM_HIT_QUERIES.remove(query);
            RATE_LIMIT_QUERIES.remove(query);
        }
        parkActiveDirectSession(context, query);
        if (handoff) return;
        try {
            Object owner = PlaybackReflect.owner(OWNER);
            Object song = PlaybackReflect.call(owner, "songForQuery", query);
            Object bound = PlaybackReflect.field(owner.getClass(), "boundState");
            if (song != null && bound != null) {
                next(context, (List<?>) PlaybackReflect.value(PlaybackReflect.call(bound, "getQueue")), ((Number) PlaybackReflect.call(song, "getId")).intValue());
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Reports whether [parkActiveDirectSession] will park the currently playing Direct session
     * on this switch. Used to preserve an in-progress PCM capture so background fast-capture can
     * finish writing the persistent copy without discarding the already-captured prefix.
     */
    public static boolean willParkActiveDirectSession() {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        try {
            Object owner = PlaybackReflect.owner(OWNER);
            Object mainPlayer = PlaybackReflect.field(owner.getClass(), "player");
            if (mainPlayer == null) return false;
            Object active = PlaybackReflect.field(ProtectedSpotify.class, "active");
            if (active == null) {
                ParkedDirectSession resumed = activeResumedSession;
                if (resumed == null || resumed.player == null || mainPlayer != resumed.player) return false;
                String currentQuery = String.valueOf(PlaybackReflect.field(owner.getClass(), "currentRequest"));
                String resumedKey = canonicalSessionKey(resumed.query);
                if (resumedKey.isEmpty() || !resumedKey.equals(canonicalSessionKey(currentQuery))) return false;
                return resumed.player.getPlaybackState() != Player.STATE_IDLE && resumed.player.getPlayerError() == null;
            }
            boolean closed = Boolean.TRUE.equals(PlaybackReflect.field(active, "closed"));
            boolean failurePending = Boolean.TRUE.equals(PlaybackReflect.field(active, "failurePending"));
            boolean keysLoaded = Boolean.TRUE.equals(PlaybackReflect.field(active, "keysLoaded"));
            if (closed || failurePending || !keysLoaded) return false;
            Object activePlayer = PlaybackReflect.field(active, "player");
            Object source = PlaybackReflect.field(active, "source");
            String activeQuery = String.valueOf(PlaybackReflect.field(active, "query"));
            return activePlayer == mainPlayer && source != null && activeQuery != null && !activeQuery.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Parks the active Direct session if its Widevine keys are loaded and its player is healthy,
     * so switching away and back (or replaying the same track) does not close the licensed session
     * or issue a new license request.
     */
    public static void parkActiveDirectSession(Context context, String incomingQuery) {
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        try {
            Object owner = PlaybackReflect.owner(OWNER);
            Object mainPlayer = PlaybackReflect.field(owner.getClass(), "player");
            Object active = PlaybackReflect.field(ProtectedSpotify.class, "active");
            if (active == null) {
                ParkedDirectSession resumed = activeResumedSession;
                activeResumedSession = null;
                if (resumed == null || resumed.player == null || mainPlayer != resumed.player) return;
                String currentQuery = String.valueOf(PlaybackReflect.field(owner.getClass(), "currentRequest"));
                String resumedKey = canonicalSessionKey(resumed.query);
                if (resumedKey.isEmpty() || !resumedKey.equals(canonicalSessionKey(currentQuery))) return;
                if (resumed.player.getPlaybackState() == Player.STATE_IDLE || resumed.player.getPlayerError() != null) return;

                Object oldFilter = PlaybackReflect.field(owner.getClass(), "currentPlayerFilter");
                Object oldVisualizer = PlaybackReflect.field(owner.getClass(), "currentPlayerVisualizer");
                Object appCtx = context != null ? context.getApplicationContext() : PlaybackReflect.field(owner.getClass(), "appCtx");
                if (!(appCtx instanceof Context)) return;
                Object bundle = PlaybackReflect.call(owner, "createPlayerWithFilter", appCtx, Boolean.TRUE);
                ExoPlayer replacement = (ExoPlayer) PlaybackReflect.call(bundle, "getPlayer");
                Object newFilter = PlaybackReflect.call(bundle, "getFilter");
                Object newVisualizer = PlaybackReflect.call(bundle, "getVisualizer");

                resumed.player.setPlayWhenReady(false);
                resumed.player.pause();
                setStaticField(OWNER, "player", replacement);
                noteParkSwap(resumed.player, replacement);
                setStaticField(OWNER, "currentPlayerFilter", newFilter);
                setStaticField(OWNER, "currentPlayerVisualizer", newVisualizer);
                ProtectedCodec.remember(replacement);
                notifyPlayerSwapped(owner, replacement);

                ParkedDirectSession parked = new ParkedDirectSession(
                        resumed.query,
                        resumed.trackId,
                        resumed.assetId,
                        resumed.bearer,
                        resumed.player,
                        oldFilter,
                        oldVisualizer,
                        resumed.source,
                        SystemClock.elapsedRealtime());
                synchronized (PARKED_SESSIONS) {
                    ParkedDirectSession existing = PARKED_SESSIONS.remove(resumedKey);
                    if (existing != null && existing.player != resumed.player) {
                        releaseParkedPlayer(existing);
                    }
                    PARKED_SESSIONS.put(resumedKey, parked);
                    trimParkedSessionsLocked();
                }
                Log.i(TAG, "re-parked resumed Direct session for track=" + resumed.trackId + " key=" + resumedKey);
                maybeStartBackgroundCapture((Context) appCtx, parked, resumed.query);
                return;
            }
            activeResumedSession = null;
            boolean closed = Boolean.TRUE.equals(PlaybackReflect.field(active, "closed"));
            boolean failurePending = Boolean.TRUE.equals(PlaybackReflect.field(active, "failurePending"));
            boolean keysLoaded = Boolean.TRUE.equals(PlaybackReflect.field(active, "keysLoaded"));
            if (closed || failurePending || !keysLoaded) return;

            String activeQuery = String.valueOf(PlaybackReflect.field(active, "query"));
            String trackId = String.valueOf(PlaybackReflect.field(active, "trackId"));
            String assetId = String.valueOf(PlaybackReflect.field(active, "assetId"));
            ExoPlayer activePlayer = (ExoPlayer) PlaybackReflect.field(active, "player");
            MediaSource source = (MediaSource) PlaybackReflect.field(active, "source");
            if (activePlayer == null || source == null || activeQuery == null || activeQuery.isEmpty()) return;

            captureActivePreparation(trackId);

            if (mainPlayer != activePlayer) {
                DirectPcmTap.onTrackStopping(activePlayer, context, activeQuery);
                return;
            }

            Object oldFilter = PlaybackReflect.field(owner.getClass(), "currentPlayerFilter");
            Object oldVisualizer = PlaybackReflect.field(owner.getClass(), "currentPlayerVisualizer");

            Object appCtx = context != null ? context.getApplicationContext() : PlaybackReflect.field(owner.getClass(), "appCtx");
            if (!(appCtx instanceof Context)) return;
            Object bundle = PlaybackReflect.call(owner, "createPlayerWithFilter", appCtx, Boolean.TRUE);
            ExoPlayer replacement = (ExoPlayer) PlaybackReflect.call(bundle, "getPlayer");
            Object newFilter = PlaybackReflect.call(bundle, "getFilter");
            Object newVisualizer = PlaybackReflect.call(bundle, "getVisualizer");

            activePlayer.setPlayWhenReady(false);
            activePlayer.pause();
            if (active instanceof Player.Listener) {
                activePlayer.removeListener((Player.Listener) active);
            }
            if (active instanceof androidx.media3.exoplayer.analytics.AnalyticsListener) {
                activePlayer.removeAnalyticsListener((androidx.media3.exoplayer.analytics.AnalyticsListener) active);
            }
            Object drmEvents = PlaybackReflect.field(active, "sourceDrmEvents");
            if (drmEvents instanceof androidx.media3.exoplayer.drm.DrmSessionEventListener) {
                source.removeDrmEventListener((androidx.media3.exoplayer.drm.DrmSessionEventListener) drmEvents);
            }

            Field attemptPlayerField = active.getClass().getDeclaredField("player");
            attemptPlayerField.setAccessible(true);
            attemptPlayerField.set(active, null);

            setStaticField(OWNER, "player", replacement);
            noteParkSwap(activePlayer, replacement);
            setStaticField(OWNER, "currentPlayerFilter", newFilter);
            setStaticField(OWNER, "currentPlayerVisualizer", newVisualizer);
            ProtectedCodec.remember(replacement);
            notifyPlayerSwapped(owner, replacement);

            String bearer = NbStream.bearer();
            String sessionKey = canonicalSessionKey(activeQuery);
            if (sessionKey.isEmpty() && trackId != null && trackId.length() == 22) {
                sessionKey = "spotify:track:" + trackId;
            }
            ParkedDirectSession parked = new ParkedDirectSession(
                    activeQuery,
                    trackId,
                    assetId,
                    bearer,
                    activePlayer,
                    oldFilter,
                    oldVisualizer,
                    source,
                    SystemClock.elapsedRealtime());
            synchronized (PARKED_SESSIONS) {
                ParkedDirectSession old = PARKED_SESSIONS.remove(sessionKey);
                if (old != null && old.player != activePlayer) {
                    releaseParkedPlayer(old);
                }
                PARKED_SESSIONS.put(sessionKey, parked);
                trimParkedSessionsLocked();
            }
            Log.i(TAG, "parked licensed Direct session for track=" + trackId + " key=" + sessionKey);
            maybeStartBackgroundCapture((Context) appCtx, parked, activeQuery);
        } catch (Throwable error) {
            Log.d(TAG, "parkActiveDirectSession skipped: " + error.getMessage());
        }
    }

    /**
     * Detaches a healthy outgoing Direct player before [CrossfadeStart.swapped] closes the
     * previous attempt, so an incomplete capture can continue silently after the crossfade ends.
     */
    public static Object detachOutgoingDirectForCrossfade(
            ExoPlayer outgoingPlayer, String outgoingQuery, Object oldFilter, Object oldVisualizer) {
        if (outgoingPlayer == null || Looper.myLooper() != Looper.getMainLooper()) return null;
        try {
            Object active = PlaybackReflect.field(ProtectedSpotify.class, "active");
            if (active != null) {
                boolean closed = Boolean.TRUE.equals(PlaybackReflect.field(active, "closed"));
                boolean failurePending = Boolean.TRUE.equals(PlaybackReflect.field(active, "failurePending"));
                boolean keysLoaded = Boolean.TRUE.equals(PlaybackReflect.field(active, "keysLoaded"));
                ExoPlayer activePlayer = (ExoPlayer) PlaybackReflect.field(active, "player");
                MediaSource source = (MediaSource) PlaybackReflect.field(active, "source");
                String activeQuery = String.valueOf(PlaybackReflect.field(active, "query"));
                if (!closed && !failurePending && keysLoaded && activePlayer == outgoingPlayer
                        && source != null && activeQuery != null && !activeQuery.isEmpty()
                        && outgoingPlayer.getPlaybackState() != Player.STATE_IDLE
                        && outgoingPlayer.getPlayerError() == null) {
                    String trackId = String.valueOf(PlaybackReflect.field(active, "trackId"));
                    String assetId = String.valueOf(PlaybackReflect.field(active, "assetId"));
                    captureActivePreparation(trackId);
                    if (active instanceof Player.Listener) {
                        activePlayer.removeListener((Player.Listener) active);
                    }
                    if (active instanceof androidx.media3.exoplayer.analytics.AnalyticsListener) {
                        activePlayer.removeAnalyticsListener((androidx.media3.exoplayer.analytics.AnalyticsListener) active);
                    }
                    Object drmEvents = PlaybackReflect.field(active, "sourceDrmEvents");
                    if (drmEvents instanceof androidx.media3.exoplayer.drm.DrmSessionEventListener) {
                        source.removeDrmEventListener((androidx.media3.exoplayer.drm.DrmSessionEventListener) drmEvents);
                    }
                    Field attemptPlayerField = active.getClass().getDeclaredField("player");
                    attemptPlayerField.setAccessible(true);
                    attemptPlayerField.set(active, null);
                    return new ParkedDirectSession(
                            activeQuery, trackId, assetId, NbStream.bearer(),
                            activePlayer, oldFilter, oldVisualizer, source, SystemClock.elapsedRealtime());
                }
            }
            ParkedDirectSession resumed = activeResumedSession;
            if (resumed != null && resumed.player == outgoingPlayer
                    && outgoingPlayer.getPlaybackState() != Player.STATE_IDLE
                    && outgoingPlayer.getPlayerError() == null) {
                String key = canonicalSessionKey(resumed.query);
                if (!key.isEmpty() && (outgoingQuery == null || outgoingQuery.isEmpty()
                        || key.equals(canonicalSessionKey(outgoingQuery)))) {
                    activeResumedSession = null;
                    return new ParkedDirectSession(
                            resumed.query, resumed.trackId, resumed.assetId, resumed.bearer,
                            resumed.player, oldFilter, oldVisualizer, resumed.source, SystemClock.elapsedRealtime());
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * Commits a complete capture for a crossfaded outgoing Direct player, or parks it to finish
     * caching silently when the crossfade ended before the full track was written. Returns true
     * when this method took ownership of the player so the caller must not release it.
     */
    public static boolean finishOrParkCrossfadedDirect(Context context, Object detached, String outgoingQuery) {
        if (!(detached instanceof ParkedDirectSession parked) || parked.player == null) return false;
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        String query = (outgoingQuery != null && !outgoingQuery.isEmpty()) ? outgoingQuery : parked.query;
        DirectPcmTap tap = DirectPcmTap.forPlayer(parked.player);
        if (tap != null && tap.finishForegroundCaptureIfComplete(context, query)) {
            return false;
        }
        try {
            Context appCtx = context != null ? context.getApplicationContext() : null;
            if (appCtx == null) return false;
            Object songObj = song(query);
            if (songObj != null) {
                Object existing = PlaybackReflect.stat(DOWNLOAD_CACHE, "findSpotifyCachedPath", appCtx, songObj, MIN_DIRECT_CACHE_BYTES);
                if (existing instanceof String && new File((String) existing).length() >= MIN_DIRECT_CACHE_BYTES) {
                    if (tap != null) tap.abortCapture();
                    return false;
                }
            }
            parked.player.setPlayWhenReady(false);
            parked.player.pause();
            String sessionKey = canonicalSessionKey(query);
            if (sessionKey.isEmpty() && parked.trackId != null && parked.trackId.length() == 22) {
                sessionKey = "spotify:track:" + parked.trackId;
            }
            if (sessionKey.isEmpty()) return false;
            synchronized (PARKED_SESSIONS) {
                ParkedDirectSession old = PARKED_SESSIONS.remove(sessionKey);
                if (old != null && old.player != parked.player) {
                    releaseParkedPlayer(old);
                }
                PARKED_SESSIONS.put(sessionKey, parked);
                trimParkedSessionsLocked();
            }
            Log.i(TAG, "parked crossfaded Direct session for track=" + parked.trackId + " key=" + sessionKey);
            maybeStartBackgroundCapture(appCtx, parked, query);
            return true;
        } catch (Throwable error) {
            Log.d(TAG, "finishOrParkCrossfadedDirect skipped: " + error.getMessage());
            return false;
        }
    }

    /**
     * Completes a persistent playback-cache copy for an already-played, already-licensed Direct
     * session by silently decoding the parked player at accelerated speed. Never opens a new
     * license request and never runs for unplayed tracks.
     */
    private static void maybeStartBackgroundCapture(Context appContext, ParkedDirectSession parked, String query) {
        if (appContext == null || parked == null || parked.player == null || query == null || query.isEmpty()) return;
        DirectPcmTap tap = DirectPcmTap.forPlayer(parked.player);
        if (tap == null) return;
        try {
            if (!flag(SETTINGS, "isSpotifyPlaybackCacheEnabled", appContext)) {
                tap.abortCapture();
                return;
            }
            Object songObj = song(query);
            if (songObj == null) {
                tap.abortCapture();
                return;
            }
            Object existing = PlaybackReflect.stat(DOWNLOAD_CACHE, "findSpotifyCachedPath", appContext, songObj, MIN_DIRECT_CACHE_BYTES);
            if (existing instanceof String && new File((String) existing).length() >= MIN_DIRECT_CACHE_BYTES) {
                tap.abortCapture();
                return;
            }
            parked.player.setAudioAttributes(parked.player.getAudioAttributes(), false);
            parked.player.setHandleAudioBecomingNoisy(false);
            parked.player.setVolume(0f);
            setVisualizerGain(parked.visualizer, 0f);

            boolean continued = tap.canContinueCapture(query);
            if (activeBackgroundCapture != null && activeBackgroundCapture != parked) {
                // Another parked track is already being captured. Stopping it would discard its
                // partial copy, so this track waits its turn. Its paused player keeps the capture
                // written so far, which continues from the same position when its turn comes.
                if (continued) {
                    tap.promoteToBackgroundCapture(appContext, query, songObj);
                }
                removeQueuedCapture(parked);
                QUEUED_BACKGROUND_CAPTURES.addLast(new QueuedCapture(appContext, parked, query));
                Log.i(TAG, "queued background fast-capture for track=" + parked.trackId
                        + " behind track=" + activeBackgroundCapture.trackId
                        + " continued=" + continued + " queued=" + QUEUED_BACKGROUND_CAPTURES.size());
                return;
            }
            removeQueuedCapture(parked);
            if (continued) {
                tap.promoteToBackgroundCapture(appContext, query, songObj);
            } else {
                tap.startBackgroundCapture(appContext, query, songObj);
                parked.player.seekTo(0L);
            }
            float captureSpeed = com.music.spotui.cache.BackgroundBudget.lowEndDevice(appContext)
                    ? LOW_END_BACKGROUND_CAPTURE_SPEED
                    : BACKGROUND_CAPTURE_SPEED;
            parked.player.setPlaybackSpeed(captureSpeed);
            final long startedAt = SystemClock.elapsedRealtime();
            parked.backgroundCaptureStartedAtMs = startedAt;
            Player.Listener listener = new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int playbackState) {
                    if (playbackState != Player.STATE_ENDED) return;
                    boolean committed = tap.finishBackgroundCapture(appContext);
                    long elapsed = SystemClock.elapsedRealtime() - startedAt;
                    finishBackgroundCapturePlayer(parked);
                    Log.i(TAG, "background fast-capture ended for track=" + parked.trackId
                            + " committed=" + committed + " elapsedMs=" + elapsed);
                    if (committed) retireCommittedSession(parked);
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    tap.abortBackgroundCapture();
                    finishBackgroundCapturePlayer(parked);
                    Log.w(TAG, "background fast-capture error for track=" + parked.trackId
                            + ": " + error.getErrorCodeName());
                }
            };
            parked.backgroundCaptureListener = listener;
            parked.player.addListener(listener);
            activeBackgroundCapture = parked;
            parked.player.setPlayWhenReady(true);
            parked.player.play();
            Log.i(TAG, "started background fast-capture for track=" + parked.trackId
                    + " speed=" + captureSpeed + "x continued=" + continued);
        } catch (Throwable error) {
            tap.abortBackgroundCapture();
            finishBackgroundCapturePlayer(parked);
            Log.w(TAG, "background fast-capture skipped for track=" + parked.trackId + ": " + error.getMessage());
        }
    }

    /**
     * Called when playback reaches [Player.STATE_ENDED]. Commits any complete live Direct capture,
     * and if a Direct track ended without a saved cache copy (for example because the listener
     * sought during playback), parks the already-licensed player to finish caching silently with
     * zero additional license requests.
     */
    public static void onDirectTrackEnded(Context context, String query, ExoPlayer player) {
        DirectPcmTap tap = DirectPcmTap.forPlayer(player);
        if (tap != null) tap.finishForegroundCapture(context, query);
        if (context == null || query == null || query.isEmpty()) return;
        if (Looper.myLooper() != Looper.getMainLooper()) return;
        try {
            if (!willParkActiveDirectSession()) return;
            Context appContext = context.getApplicationContext();
            if (!flag(SETTINGS, "isSpotifyPlaybackCacheEnabled", appContext)) return;
            Object songObj = song(query);
            if (songObj == null) return;
            Object existing = PlaybackReflect.stat(DOWNLOAD_CACHE, "findSpotifyCachedPath", appContext, songObj, MIN_DIRECT_CACHE_BYTES);
            if (existing instanceof String && new File((String) existing).length() >= MIN_DIRECT_CACHE_BYTES) {
                return;
            }
            parkActiveDirectSession(appContext, "");
        } catch (Throwable ignored) {
        }
    }

    private static void finishBackgroundCapturePlayer(ParkedDirectSession session) {
        if (session == null || session.player == null) return;
        boolean wasActive = false;
        try {
            if (session.backgroundCaptureListener != null) {
                session.player.removeListener(session.backgroundCaptureListener);
                session.backgroundCaptureListener = null;
            }
            if (activeBackgroundCapture == session) {
                activeBackgroundCapture = null;
                wasActive = true;
            }
            session.player.setPlayWhenReady(false);
            session.player.pause();
            session.player.setPlaybackSpeed(1.0f);
            com.music.spotui.audio.PlayerVolume.exo(session.player, 1.0f);
            session.player.seekTo(0L);
        } catch (Throwable ignored) {
        }
        if (wasActive) scheduleNextQueuedCapture();
    }

    /**
     * Releases a parked session whose background capture saved a complete copy of the track. Later
     * plays start from that copy without a licence request, so the paused player, its buffers and
     * its decoder are no longer needed. A session that playback has taken back is no longer in
     * [PARKED_SESSIONS] and is left alone. Main thread only.
     */
    private static void retireCommittedSession(ParkedDirectSession session) {
        if (session == null) return;
        boolean removed = false;
        synchronized (PARKED_SESSIONS) {
            Iterator<Map.Entry<String, ParkedDirectSession>> it = PARKED_SESSIONS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, ParkedDirectSession> entry = it.next();
                if (entry.getValue() == session) {
                    it.remove();
                    RETIRED_SESSION_COPIES.remove(entry.getKey());
                    RETIRED_SESSION_COPIES.put(entry.getKey(), session.parkedAtElapsedMs);
                    removed = true;
                }
            }
            while (RETIRED_SESSION_COPIES.size() > MAX_RETIRED_SESSION_COPIES) {
                Iterator<String> oldest = RETIRED_SESSION_COPIES.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
        }
        if (!removed) return;
        releaseParkedPlayer(session);
        Log.i(TAG, "released parked Direct session after its copy was saved for track=" + session.trackId);
    }

    /** Removes [session] from the waiting list; true when it was waiting. Main thread only. */
    private static boolean removeQueuedCapture(ParkedDirectSession session) {
        boolean removed = false;
        Iterator<QueuedCapture> it = QUEUED_BACKGROUND_CAPTURES.iterator();
        while (it.hasNext()) {
            if (it.next().session == session) {
                it.remove();
                removed = true;
            }
        }
        return removed;
    }

    /**
     * Starts the next waiting background capture once the running one has ended. Posted so the
     * player callback that ended the previous capture returns first.
     */
    private static void scheduleNextQueuedCapture() {
        if (MAIN == null || QUEUED_BACKGROUND_CAPTURES.isEmpty()) return;
        MAIN.post(() -> {
            while (activeBackgroundCapture == null && !QUEUED_BACKGROUND_CAPTURES.isEmpty()) {
                QueuedCapture next = QUEUED_BACKGROUND_CAPTURES.pollFirst();
                if (next == null || next.session.player == null) continue;
                boolean stillParked;
                synchronized (PARKED_SESSIONS) {
                    stillParked = PARKED_SESSIONS.containsValue(next.session);
                }
                if (!stillParked
                        || next.session.player.getPlaybackState() == Player.STATE_IDLE
                        || next.session.player.getPlayerError() != null) {
                    DirectPcmTap tap = DirectPcmTap.forPlayer(next.session.player);
                    if (tap != null && tap.isBackgroundCapturing()) tap.abortBackgroundCapture();
                    continue;
                }
                maybeStartBackgroundCapture(next.context, next.session, next.query);
            }
        });
    }

    private static void stopBackgroundCapture(ParkedDirectSession session, boolean restoreForForeground) {
        if (session == null || session.player == null) return;
        try {
            if (session.backgroundCaptureListener != null) {
                session.player.removeListener(session.backgroundCaptureListener);
                session.backgroundCaptureListener = null;
            }
            removeQueuedCapture(session);
            if (activeBackgroundCapture == session) {
                activeBackgroundCapture = null;
                scheduleNextQueuedCapture();
            }
            DirectPcmTap tap = DirectPcmTap.forPlayer(session.player);
            if (tap != null && tap.isBackgroundCapturing()) {
                tap.abortBackgroundCapture();
            }
            session.player.setPlayWhenReady(false);
            session.player.pause();
            session.player.setPlaybackSpeed(1.0f);
            com.music.spotui.audio.PlayerVolume.exo(session.player, 1.0f);
            if (restoreForForeground) {
                session.player.setAudioAttributes(session.player.getAudioAttributes(), com.music.spotui.audio.PlayAlongside.focus(true));
                session.player.setHandleAudioBecomingNoisy(true);
                setVisualizerGain(session.visualizer, 1.0f);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setVisualizerGain(Object visualizer, float gain) {
        if (visualizer instanceof com.music.spotui.audio.BeatVisualizerAudioProcessor) {
            try {
                ((com.music.spotui.audio.BeatVisualizerAudioProcessor) visualizer).setGain(gain);
            } catch (Throwable ignored) {
            }
        }
    }

    static void adoptDirectStandby(ExoPlayer player, String query, String trackId, String assetId,
                                   String bearer, Object filter, Object visualizer, long identityToken) {
        activeResumedSession = new ParkedDirectSession(
                query, trackId, assetId, bearer, player, filter, visualizer, null, SystemClock.elapsedRealtime());
        DirectPcmTap tap = DirectPcmTap.forPlayer(player);
        if (tap != null) tap.adoptStandbyCapture(query, identityToken);
    }

    /**
     * Resumes a parked licensed Direct session for [query] if one is valid in memory. Swaps its
     * pre-licensed ExoPlayer back into `SongPlayer.player`, seeks to 0, and starts playback
     * immediately with zero Widevine license requests.
     */
    public static boolean tryResumeParkedDirectSession(Context context, String query, Object song, long requestToken) {
        if (context == null || query == null || query.isEmpty()) return false;
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        if (song != null && !Tune.allow(context, song, Tune.DIRECT)) return false;

        String sessionKey = canonicalSessionKey(query);
        synchronized (PARKED_SESSIONS) {
            if (!PARKED_SESSIONS.containsKey(sessionKey)) return false;
        }
        ParkedDirectSession parked;
        String bearer = NbStream.bearer();
        long now = SystemClock.elapsedRealtime();
        synchronized (PARKED_SESSIONS) {
            parked = PARKED_SESSIONS.remove(sessionKey);
            if (parked == null) return false;
            boolean expired = (now - parked.parkedAtElapsedMs) > PARKED_SESSION_TTL_MS
                    || (bearer != null && !bearer.isEmpty() && !bearer.equals(parked.bearer))
                    || parked.player.getPlaybackState() == Player.STATE_IDLE
                    || parked.player.getPlayerError() != null;
            if (expired) {
                releaseParkedPlayer(parked);
                return false;
            }
        }

        try {
            Object owner = PlaybackReflect.owner(OWNER);
            ExoPlayer outgoing = (ExoPlayer) PlaybackReflect.field(owner.getClass(), "player");

            // Stop background fast-capture BEFORE attaching parked.player as SongPlayer.player so
            // its internal pause() cannot be mistaken for a user pause by NativeEndListener.
            stopBackgroundCapture(parked, false);

            Integer songId = song != null ? (int) number(song, "getId") : null;
            Object identity = PlaybackReflect.call(owner, "newNativePlaybackIdentity", query, songId);
            @SuppressWarnings("unchecked")
            Map<Object, Object> identities = (Map<Object, Object>) PlaybackReflect.field(owner.getClass(), "nativeIdentityByPlayer");
            if (outgoing != null && outgoing != parked.player) {
                identities.remove(outgoing);
                forgetPlayer(outgoing);
                try {
                    outgoing.setAudioAttributes(outgoing.getAudioAttributes(), false);
                    outgoing.setHandleAudioBecomingNoisy(false);
                    outgoing.stop();
                    outgoing.release();
                } catch (Throwable ignored) {
                }
            }
            identities.put(parked.player, identity);

            String title = DownloadReuse.text(song, "getTitle");
            String artist = DownloadReuse.text(song, "getSinger");
            String cover = DownloadReuse.text(song, "getCoverUri");
            PlaybackReflect.call(owner, "setNowPlayingMeta", title, artist, cover);
            setStaticField(OWNER, "currentSource", "Direct");
            setStaticField(OWNER, "currentQuality", "");
            setStaticField(OWNER, "player", parked.player);
            activeResumedSession = new ParkedDirectSession(
                    query,
                    parked.trackId,
                    parked.assetId,
                    parked.bearer,
                    parked.player,
                    parked.filter,
                    parked.visualizer,
                    parked.source,
                    parked.parkedAtElapsedMs);
            if (parked.filter != null) setStaticField(OWNER, "currentPlayerFilter", parked.filter);
            if (parked.visualizer != null) setStaticField(OWNER, "currentPlayerVisualizer", parked.visualizer);
            ProtectedCodec.remember(parked.player);

            parked.player.setAudioAttributes(parked.player.getAudioAttributes(), com.music.spotui.audio.PlayAlongside.focus(true));
            parked.player.setHandleAudioBecomingNoisy(true);
            setVisualizerGain(parked.visualizer, 1.0f);
            SoundFx.prepareTrack(context, parked.player, song);
            // A parked session restarts its track. The restore point applies only when it names
            // this request, for example a new service in the same process resuming its song.
            parked.player.seekTo(com.music.spotui.di.SongPlayer.takeRestorePositionFor(query));
            ProtectedAudioOutput.configure(parked.player);
            parked.player.setPlayWhenReady(true);
            parked.player.play();
            // The prepared session now plays this request, so its start target is no longer held.
            com.music.spotui.di.SongPlayer.restoreTargetUsed(query);

            Object swapped = PlaybackReflect.field(owner.getClass(), "onPlayerSwapped");
            if (swapped != null) {
                PlaybackReflect.call(swapped, "invoke", parked.player);
            }
            PlaybackReflect.call(owner, "startPositionWatch");
            Object state = PlaybackReflect.field(owner.getClass(), "boundState");
            if (state != null) {
                PlaybackReflect.call(state, "updatePlayingState", Boolean.TRUE);
            }
            Object playingChanged = PlaybackReflect.field(owner.getClass(), "nativePlayingChanged");
            if (playingChanged != null) {
                PlaybackReflect.call(playingChanged, "invoke", Boolean.TRUE);
            }

            SESSION_REUSES.incrementAndGet();
            CACHE_HITS.incrementAndGet();
            CACHE_HIT_QUERIES.put(query, "parked-session");
            auditEvent("direct_session_resumed");
            logCounts(context, "session-reuse:" + parked.trackId);
            return true;
        } catch (Throwable error) {
            activeResumedSession = null;
            Log.w(TAG, "tryResumeParkedDirectSession failed: " + error.getMessage());
            releaseParkedPlayer(parked);
            return false;
        }
    }

    private static void trimParkedSessionsLocked() {
        long now = SystemClock.elapsedRealtime();
        Iterator<Map.Entry<String, ParkedDirectSession>> it = PARKED_SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            ParkedDirectSession session = it.next().getValue();
            if (now - session.parkedAtElapsedMs > PARKED_SESSION_TTL_MS) {
                it.remove();
                releaseParkedPlayer(session);
            }
        }
        RETIRED_SESSION_COPIES.values().removeIf(parkedAt -> now - parkedAt > PARKED_SESSION_TTL_MS);
        while (PARKED_SESSIONS.size() > MAX_PARKED_SESSIONS) {
            Iterator<Map.Entry<String, ParkedDirectSession>> oldestIt = PARKED_SESSIONS.entrySet().iterator();
            if (!oldestIt.hasNext()) break;
            ParkedDirectSession oldest = oldestIt.next().getValue();
            oldestIt.remove();
            releaseParkedPlayer(oldest);
        }
        planParkedSessionTrim(now);
    }

    /**
     * Plans the release of the session that expires next. An expired session is never resumed, and
     * its player would otherwise hold a decoder and its buffers until another track is parked.
     */
    private static void planParkedSessionTrim(long now) {
        MAIN.removeCallbacks(TRIM_PARKED_SESSIONS);
        long oldestParkedAt = Long.MAX_VALUE;
        for (ParkedDirectSession session : PARKED_SESSIONS.values()) {
            oldestParkedAt = Math.min(oldestParkedAt, session.parkedAtElapsedMs);
        }
        if (oldestParkedAt == Long.MAX_VALUE) return;
        MAIN.postDelayed(TRIM_PARKED_SESSIONS, oldestParkedAt + PARKED_SESSION_TTL_MS + 1L - now);
    }

    private static void releaseParkedPlayer(ParkedDirectSession session) {
        if (session == null || session.player == null) return;
        MAIN.post(() -> {
            try {
                stopBackgroundCapture(session, false);
                forgetIdentity(session.player);
                forgetPlayer(session.player);
                session.player.stop();
                session.player.clearMediaItems();
                session.player.release();
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Tells the media session that SongPlayer.player now refers to the replacement player.
     * Parking a Direct session moves the licensed player aside and installs a new one; without
     * this call the session, and with it the system media controls, would keep presenting the
     * parked, paused player.
     */
    private static void notifyPlayerSwapped(Object owner, ExoPlayer replacement) {
        if (owner == null || replacement == null) return;
        try {
            Object swapped = PlaybackReflect.field(owner.getClass(), "onPlayerSwapped");
            if (swapped != null) {
                PlaybackReflect.call(swapped, "invoke", replacement);
            }
        } catch (Throwable error) {
            Log.d(TAG, "player swap notification skipped: " + error.getMessage());
        }
    }

    /**
     * Reports whether an unexpired parked licensed Direct session is held for the query. This is
     * a quick check with no side effects; tryResumeParkedDirectSession performs the full
     * validation before it resumes the session.
     */
    public static boolean hasParkedDirectSession(String query) {
        if (query == null || query.isEmpty()) return false;
        String sessionKey = canonicalSessionKey(query);
        synchronized (PARKED_SESSIONS) {
            ParkedDirectSession parked = PARKED_SESSIONS.get(sessionKey);
            if (parked == null || parked.player == null) {
                Long retiredParkedAt = RETIRED_SESSION_COPIES.get(sessionKey);
                return retiredParkedAt != null
                        && SystemClock.elapsedRealtime() - retiredParkedAt <= PARKED_SESSION_TTL_MS;
            }
            return SystemClock.elapsedRealtime() - parked.parkedAtElapsedMs <= PARKED_SESSION_TTL_MS;
        }
    }

    private static void setStaticField(String className, String fieldName, Object value) throws Exception {
        Field f = Class.forName(className).getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(null, value);
    }

    /**
     * Fallback from visible-row NativePrefetch is intentionally a no-op so visible rows never
     * trigger Direct asset preparation or license/session requests.
     */
    public static void fallback(Context context, Object song) {
        // No-op: visible rows must not fall back to Direct asset or license preparation.
    }

    /**
     * Offers the next track to external providers that support prefetch, for a song that plays or
     * is starting. A song that does neither, such as the song restored paused at start-up or one
     * shown in Now Playing while paused, prepares nothing ahead: its start offers the next track
     * again once it plays (see {@link #next(Context, List, int, boolean)}).
     */
    public static void next(Context context, List<?> queue, int id) {
        next(context, queue, id, false);
    }

    /**
     * Offers the next track to external providers that support prefetch. {@code started} is true
     * when the caller knows that the song with {@code id} has just started playing; otherwise the
     * offer is made only while a song plays or is starting.
     */
    public static void next(Context context, List<?> queue, int id, boolean started) {
        if (context == null || NetworkNotice.isOffline(context)) return;
        if (!started && !com.music.spotui.di.SongPlayer.INSTANCE.playingOrStarting()) return;
        if (queue != null) {
            // The predictive playback cache keeps the next songs whole and protected from eviction.
            List<com.music.spotui.data.entity.SongsModel> songs = new java.util.ArrayList<>();
            for (Object item : queue) {
                if (item instanceof com.music.spotui.data.entity.SongsModel) songs.add((com.music.spotui.data.entity.SongsModel) item);
            }
            try {
                com.music.spotui.cache.PredictiveCache.INSTANCE.onQueue(context, songs, id);
            } catch (Throwable ignored) {
            }
        }
        ProviderBridge.current().next(context, queue, id);
    }

    /**
     * Visible-row pre-warming is disabled for Direct license and protected-session requests so
     * opening or scrolling a list never triggers Widevine license calls. Plain byte prefetch for
     * connected external providers remains available through [ProviderBridge].
     */
    public static void visible(List<?> queries, Context context, int count) {
        int max = limit(count);
        if (queries == null || context == null || max == 0) return;
        List<?> slice = queries.size() > max ? queries.subList(0, max) : queries;
        ProviderBridge.current().prefetch(slice, context, false);
    }

    @SuppressWarnings("unchecked")
    private static void captureActivePreparation(String trackId) {
        if (trackId == null || trackId.isEmpty()) return;
        try {
            Map<String, Object> entries = (Map<String, Object>) PlaybackReflect.field(ProtectedPreparation.class, "ENTRIES");
            String bearer = NbStream.bearer();
            synchronized (entries) {
                for (Map.Entry<String, Object> e : entries.entrySet()) {
                    if (e.getKey().startsWith(trackId + "/")) {
                        Object entry = e.getValue();
                        FutureTask<?> task = (FutureTask<?>) PlaybackReflect.field(entry, "result");
                        if (task != null && task.isDone() && Boolean.TRUE.equals(PlaybackReflect.field(entry, "success"))) {
                            Object res = task.get();
                            String assetId = res != null ? String.valueOf(PlaybackReflect.field(res, "assetId")) : "";
                            synchronized (RETAINED_PREPS) {
                                RETAINED_PREPS.put(e.getKey(), new RetainedPrep(e.getKey(), trackId, entry, assetId, bearer, SystemClock.elapsedRealtime()));
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean restoreRetainedPreparation(String trackId, long duration) {
        if (trackId == null || trackId.isEmpty() || duration <= 0L) return false;
        String key = trackId + "/" + duration;
        String bearer = NbStream.bearer();
        long now = SystemClock.elapsedRealtime();
        RetainedPrep retained;
        synchronized (RETAINED_PREPS) {
            retained = RETAINED_PREPS.get(key);
            if (retained == null) return false;
            if (now - retained.savedAtElapsedMs > PREPARATION_TTL_MS || (bearer != null && !bearer.isEmpty() && !bearer.equals(retained.bearer))) {
                RETAINED_PREPS.remove(key);
                return false;
            }
        }
        try {
            Field completedField = retained.entry.getClass().getDeclaredField("completed");
            completedField.setAccessible(true);
            completedField.setLong(retained.entry, now);
            Map<String, Object> entries = (Map<String, Object>) PlaybackReflect.field(ProtectedPreparation.class, "ENTRIES");
            synchronized (entries) {
                entries.put(key, retained.entry);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Object song(String query) {
        if (query == null || query.isEmpty()) return null;
        try {
            Object owner = PlaybackReflect.owner(OWNER);
            return PlaybackReflect.call(owner, "songForQuery", query);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long number(Object target, String method) {
        if (target == null) return 0L;
        try {
            Object value = PlaybackReflect.call(target, method);
            return value instanceof Number ? ((Number) value).longValue() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static boolean flag(String type, String method, Object... args) {
        try {
            return Boolean.TRUE.equals(PlaybackReflect.stat(type, method, args));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true while Direct is constructing a protected player on this thread. */
    public static boolean isDirectCodecScoped() {
        try {
            return ProtectedCodec.scoped();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true when Direct currently owns playback or PCM capture on [player]. */
    public static boolean isDirectOwnedBy(ExoPlayer player) {
        if (player == null) return false;
        ParkedDirectSession resumed = activeResumedSession;
        if (resumed != null && resumed.player == player) return true;
        try {
            return ProtectedSpotify.owns() && ProtectedSpotify.reportingPlayer() == player;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Passthrough AudioProcessor placed at the head of the audio sink chain to capture raw decoded
     * PCM samples from Direct playback into the app's playback cache. Completed copies are
     * registered with the shared playback cache index.
     */
    public static final class DirectPcmTap extends BaseAudioProcessor {
        private static final int ENCODING_PCM_16BIT = 2;
        private static final int ENCODING_PCM_FLOAT = 4;
        private static final int ENCODING_PCM_24BIT = 21;
        private static final int ENCODING_PCM_32BIT = 22;

        private static volatile DirectPcmTap currentInstance;
        private static final WeakHashMap<ExoPlayer, DirectPcmTap> BY_PLAYER = new WeakHashMap<>();
        private static boolean partFilesSwept;

        private final boolean directScoped = PlaybackStart.isDirectCodecScoped();
        private java.lang.ref.WeakReference<ExoPlayer> owningPlayer;
        private int sampleRate;
        private int channelCount;
        private int encoding;

        private Context activeContext;
        private String activeQuery = "";
        private long activeRequestToken = Long.MIN_VALUE;
        private Object activeSong;
        private File tempFile;
        private File finalFile;
        private java.io.OutputStream outputStream;
        private byte[] writeScratch;
        private long pcmBytesWritten;
        private boolean invalidatedBySeek;
        private boolean backgroundCapture;
        private boolean backgroundCaptureNeedsStart;
        private boolean lastCommitted;
        private Context bgContext;
        private String bgQuery = "";
        private Object bgSong;

        /** Associates a [DirectPcmTap] instance with the [ExoPlayer] whose audio sink owns it. */
        public static void attach(ExoPlayer player, DirectPcmTap tap) {
            if (player == null || tap == null) return;
            tap.owningPlayer = new java.lang.ref.WeakReference<>(player);
            synchronized (BY_PLAYER) {
                BY_PLAYER.put(player, tap);
            }
        }

        static DirectPcmTap forPlayer(ExoPlayer player) {
            if (player == null) return null;
            synchronized (BY_PLAYER) {
                return BY_PLAYER.get(player);
            }
        }

        static void beginStandbyCapture(ExoPlayer player, Context context, String query, Object song) {
            DirectPcmTap tap = forPlayer(player);
            if (tap != null && flag(SETTINGS, "isSpotifyPlaybackCacheEnabled", context)) {
                tap.startBackgroundCapture(context, query, song);
            }
        }

        static void discardStandbyCapture(ExoPlayer player) {
            DirectPcmTap tap = forPlayer(player);
            if (tap != null) tap.abortBackgroundCapture();
        }

        synchronized void adoptStandbyCapture(String query, long identityToken) {
            if (!backgroundCapture || !bgQuery.equals(query)) return;
            backgroundCapture = false;
            backgroundCaptureNeedsStart = false;
            bgContext = null;
            bgQuery = "";
            bgSong = null;
            if (canContinueCapture(query)) {
                activeRequestToken = identityToken;
                currentInstance = this;
            }
        }

        public static void onTrackStopping(ExoPlayer player, Context context, String query) {
            DirectPcmTap tap = forPlayer(player);
            if (tap != null) tap.finishForegroundCapture(context, query);
        }

        /**
         * Drops the live or background capture of [query] on [player] after
         * {@link DirectEagerCache} stored a complete copy of the same track, so the track is not
         * written a second time.
         */
        static void dropCaptureOf(ExoPlayer player, String query) {
            DirectPcmTap tap = forPlayer(player);
            if (tap == null || query == null || query.isEmpty()) return;
            synchronized (tap) {
                if (tap.backgroundCapture ? query.equals(tap.bgQuery) : query.equals(tap.activeQuery)) {
                    tap.abortCaptureLocked();
                    safeLogInfo("Direct live capture dropped for " + query + ": the full copy is already cached");
                }
            }
        }

        public static void notifySeek() {
            DirectPcmTap tap = currentInstance;
            if (tap != null && !tap.isBackgroundCapturing()) {
                tap.abortCapture();
            }
        }

        synchronized boolean isBackgroundCapturing() {
            return backgroundCapture;
        }

        synchronized boolean canContinueCapture(String query) {
            return outputStream != null
                    && !invalidatedBySeek
                    && query != null
                    && !query.isEmpty()
                    && query.equals(activeQuery);
        }

        synchronized void promoteToBackgroundCapture(Context context, String query, Object song) {
            backgroundCapture = true;
            backgroundCaptureNeedsStart = false;
            lastCommitted = false;
            bgContext = context != null ? context.getApplicationContext() : activeContext;
            bgQuery = query != null ? query : activeQuery;
            bgSong = song != null ? song : activeSong;
            if (activeContext == null) activeContext = bgContext;
            if (activeSong == null) activeSong = bgSong;
            if (currentInstance == this) {
                currentInstance = null;
            }
        }

        synchronized void startBackgroundCapture(Context context, String query, Object song) {
            abortCaptureLocked();
            invalidatedBySeek = false;
            pcmBytesWritten = 0L;
            lastCommitted = false;
            backgroundCapture = true;
            bgContext = context != null ? context.getApplicationContext() : null;
            bgQuery = query != null ? query : "";
            bgSong = song;
            if (currentInstance == this) {
                currentInstance = null;
            }
            if (sampleRate > 0 && channelCount > 0) {
                backgroundCaptureNeedsStart = false;
                openCaptureFileLocked(bgContext, bgQuery, bgSong, false);
            } else {
                backgroundCaptureNeedsStart = true;
            }
        }

        synchronized boolean finishBackgroundCapture(Context context) {
            backgroundCapture = false;
            backgroundCaptureNeedsStart = false;
            bgContext = null;
            bgQuery = "";
            bgSong = null;
            boolean committed = finishOrDiscardLocked(context, true);
            return committed || lastCommitted;
        }

        synchronized void abortBackgroundCapture() {
            backgroundCapture = false;
            backgroundCaptureNeedsStart = false;
            bgContext = null;
            bgQuery = "";
            bgSong = null;
            abortCaptureLocked();
        }

        private static boolean isDirectOwnedForCapture(ExoPlayer player, String query) {
            ParkedDirectSession resumed = activeResumedSession;
            if (resumed != null && resumed.player == player && query != null
                    && canonicalSessionKey(query).equals(canonicalSessionKey(resumed.query))) return true;
            return ProtectedSpotify.owns() && ProtectedSpotify.reportingPlayer() == player;
        }

        private boolean shouldTapCurrentPlayer() {
            if (directScoped || backgroundCapture) return true;
            ExoPlayer player = owningPlayer == null ? null : owningPlayer.get();
            if (player == null) return true;
            if (PlaybackStart.isDirectOwnedBy(player)) return true;
            return PlaybackStart.isDirectCodecScoped();
        }

        @Override
        protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat inputAudioFormat) {
            this.sampleRate = inputAudioFormat.sampleRate;
            this.channelCount = inputAudioFormat.channelCount;
            this.encoding = inputAudioFormat.encoding;
            if (!shouldTapCurrentPlayer()) {
                return AudioProcessor.AudioFormat.NOT_SET;
            }
            return inputAudioFormat;
        }

        @Override
        public void queueInput(ByteBuffer inputBuffer) {
            int remaining = inputBuffer.remaining();
            if (remaining == 0) return;
            try {
                captureIfDirect(inputBuffer);
            } catch (Throwable ignored) {
            }
            ByteBuffer output = replaceOutputBuffer(remaining);
            output.put(inputBuffer);
            output.flip();
        }

        private synchronized void captureIfDirect(ByteBuffer input) {
            if (sampleRate <= 0 || channelCount <= 0) {
                return;
            }
            if (backgroundCapture) {
                if (backgroundCaptureNeedsStart) {
                    backgroundCaptureNeedsStart = false;
                    openCaptureFileLocked(bgContext, bgQuery, bgSong, false);
                }
                if (invalidatedBySeek || outputStream == null) {
                    return;
                }
                writePcm16LeLocked(input.duplicate().order(ByteOrder.LITTLE_ENDIAN));
                return;
            }
            String req;
            Context ctx;
            long requestToken;
            ExoPlayer player;
            try {
                player = owningPlayer == null ? null : owningPlayer.get();
                if (player == null || SoundFx.staticField("player") != player) return;
                req = (String) SoundFx.staticField("currentRequest");
                ctx = (Context) SoundFx.staticField("appCtx");
                Map<?, ?> identities = (Map<?, ?>) SoundFx.staticField("nativeIdentityByPlayer");
                Object identity = identities.get(player);
                if (!(identity instanceof com.music.spotui.di.SongPlayer.NativePlaybackIdentity selected)
                        || !selected.getQuery().equals(req)) return;
                requestToken = selected.getToken();
            } catch (Throwable ignored) { return; }
            if (!isDirectOwnedForCapture(player, req)) {
                if (outputStream != null) {
                    finishOrDiscardLocked(ctx != null ? ctx : activeContext, false);
                }
                return;
            }
            if (ctx == null || req == null || req.isEmpty() || !flag(SETTINGS, "isSpotifyPlaybackCacheEnabled", ctx)) {
                return;
            }
            if (!req.equals(activeQuery) || requestToken != activeRequestToken) {
                finishOrDiscardLocked(ctx, false);
                activeRequestToken = requestToken;
                startCaptureLocked(ctx, req);
            }
            if (invalidatedBySeek || outputStream == null) {
                return;
            }
            currentInstance = this;
            if (ProtectedSpotify.hasPendingSeek()) {
                abortCaptureLocked();
                return;
            }
            writePcm16LeLocked(input.duplicate().order(ByteOrder.LITTLE_ENDIAN));
        }

        private void startCaptureLocked(Context ctx, String query) {
            openCaptureFileLocked(ctx, query, song(query), true);
        }

        private void openCaptureFileLocked(Context ctx, String query, Object songObj, boolean checkResumeAt) {
            activeContext = ctx != null ? ctx.getApplicationContext() : null;
            activeQuery = query != null ? query : "";
            invalidatedBySeek = false;
            pcmBytesWritten = 0L;
            activeSong = songObj;
            if (activeContext == null || activeSong == null) {
                invalidatedBySeek = true;
                return;
            }
            long songId = number(activeSong, "getId");
            if (songId < 0L) {
                invalidatedBySeek = true;
                return;
            }
            try {
                Object existing = PlaybackReflect.stat(DOWNLOAD_CACHE, "findSpotifyCachedPath", activeContext, activeSong, MIN_DIRECT_CACHE_BYTES);
                if (existing instanceof String && new File((String) existing).length() >= MIN_DIRECT_CACHE_BYTES) {
                    invalidatedBySeek = true;
                    return;
                }
                if (checkResumeAt) {
                    Object activeAttempt = PlaybackReflect.field(ProtectedSpotify.class, "active");
                    long resumeAt = activeAttempt != null ? ((Number) PlaybackReflect.field(activeAttempt, "resumeAt")).longValue() : 0L;
                    if (resumeAt > 0L) {
                        invalidatedBySeek = true;
                        return;
                    }
                }
                File dir = new File(activeContext.getNoBackupFilesDir(), "spotify_playback_cache");
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    invalidatedBySeek = true;
                    return;
                }
                finalFile = new File(dir, songId + ".wav");
                // Stage in the persistent cache directory so final rename is atomic on the same volume
                // and cannot be evicted mid-playback by OS cache-dir cleanup.
                tempFile = createCachePart(dir, songId + "-playback-", ".part");
                // Buffered so the audio thread does not issue a disk write for every PCM buffer.
                int streamBuffer = com.music.spotui.cache.BackgroundBudget.lowEndDevice(activeContext)
                        ? 64 * 1024
                        : 256 * 1024;
                outputStream = new java.io.BufferedOutputStream(new FileOutputStream(tempFile), streamBuffer);
                byte[] header = scratchBuffer(44);
                java.util.Arrays.fill(header, 0, 44, (byte) 0);
                outputStream.write(header, 0, 44);
                safeLogInfo("Direct PCM capture opened for songId=" + songId
                        + " track=" + DownloadReuse.text(activeSong, "getSpotifyTrackId")
                        + " background=" + backgroundCapture);
            } catch (Throwable error) {
                abortCaptureLocked();
            }
        }

        private byte[] scratchBuffer(int needed) {
            if (writeScratch == null || writeScratch.length < needed) {
                writeScratch = new byte[needed];
            }
            return writeScratch;
        }

        static synchronized File createCachePart(File dir, String prefix, String suffix) throws IOException {
            // Every writer waits for the startup sweep before it creates its first temporary file.
            if (!partFilesSwept) {
                File[] parts = dir.listFiles((d, name) -> name.endsWith(".part") || name.endsWith(".part.log"));
                if (parts != null) {
                    for (File part : parts) part.delete();
                }
                partFilesSwept = true;
            }
            return File.createTempFile(prefix, suffix, dir);
        }

        private void writePcm16LeLocked(ByteBuffer view) {
            try {
                if (encoding == ENCODING_PCM_16BIT) {
                    int bytes = view.remaining();
                    byte[] buf = scratchBuffer(bytes);
                    view.get(buf, 0, bytes);
                    outputStream.write(buf, 0, bytes);
                    pcmBytesWritten += bytes;
                } else if (encoding == ENCODING_PCM_FLOAT) {
                    int samples = view.remaining() / 4;
                    int outLen = samples * 2;
                    byte[] out = scratchBuffer(outLen);
                    int idx = 0;
                    for (int i = 0; i < samples; i++) {
                        float f = view.getFloat();
                        if (Float.isNaN(f)) f = 0f;
                        int s = Math.round(Math.max(-1f, Math.min(1f, f)) * 32767f);
                        out[idx++] = (byte) (s & 0xff);
                        out[idx++] = (byte) ((s >> 8) & 0xff);
                    }
                    outputStream.write(out, 0, outLen);
                    pcmBytesWritten += outLen;
                } else if (encoding == ENCODING_PCM_24BIT) {
                    int samples = view.remaining() / 3;
                    int outLen = samples * 2;
                    byte[] out = scratchBuffer(outLen);
                    int idx = 0;
                    for (int i = 0; i < samples; i++) {
                        view.get();
                        out[idx++] = view.get();
                        out[idx++] = view.get();
                    }
                    outputStream.write(out, 0, outLen);
                    pcmBytesWritten += outLen;
                } else if (encoding == ENCODING_PCM_32BIT) {
                    int samples = view.remaining() / 4;
                    int outLen = samples * 2;
                    byte[] out = scratchBuffer(outLen);
                    int idx = 0;
                    for (int i = 0; i < samples; i++) {
                        int v = view.getInt() >> 16;
                        out[idx++] = (byte) (v & 0xff);
                        out[idx++] = (byte) ((v >> 8) & 0xff);
                    }
                    outputStream.write(out, 0, outLen);
                    pcmBytesWritten += outLen;
                }
            } catch (Throwable error) {
                abortCaptureLocked();
            }
        }

        synchronized void finishForegroundCapture(Context context, String query) {
            if (!backgroundCapture && query != null && query.equals(activeQuery)) {
                finishOrDiscardLocked(context, true);
            }
        }

        synchronized boolean finishForegroundCaptureIfComplete(Context context, String query) {
            if (!backgroundCapture && query != null && query.equals(activeQuery) && isCompleteEnoughLocked()) {
                return finishOrDiscardLocked(context, true);
            }
            return false;
        }

        private boolean isCompleteEnoughLocked() {
            if (activeSong == null || sampleRate <= 0 || channelCount <= 0) return false;
            long expectedMs = number(activeSong, "getDurationMs");
            long bytesPerSec = (long) sampleRate * channelCount * 2L;
            long capturedMs = bytesPerSec > 0L ? (pcmBytesWritten * 1000L) / bytesPerSec : 0L;
            return pcmBytesWritten >= MIN_WAV_CACHE_BYTES
                    && com.music.spotui.data.preferences.DownloadCacheKt.isCompleteDirectCacheDuration(expectedMs, capturedMs);
        }

        private synchronized boolean finishOrDiscardLocked(Context context, boolean sourceEnded) {
            if (outputStream == null || tempFile == null || finalFile == null || activeSong == null || invalidatedBySeek) {
                if (sourceEnded && invalidatedBySeek && pcmBytesWritten > 0L) {
                    safeLogInfo("Direct PCM capture for " + activeQuery
                            + " was interrupted earlier (seek or output reset); no copy saved");
                }
                abortCaptureLocked();
                return false;
            }
            boolean committed = false;
            try {
                outputStream.flush();
                outputStream.close();
                outputStream = null;

                if (sourceEnded && isCompleteEnoughLocked()) {
                    patchWavHeader(tempFile, sampleRate, channelCount, pcmBytesWritten);
                    if (commitCapturedWav(tempFile, finalFile)) {
                        Context ctx = context != null ? context.getApplicationContext() : (activeContext != null ? activeContext : SoundFx.context());
                        if (ctx != null) {
                            if (flag(DOWNLOAD_CACHE, "addSpotifyCachedTrack", ctx, activeSong, finalFile.getAbsolutePath(), finalFile.length())) {
                                committed = true;
                                lastCommitted = true;
                                String trackId = DownloadReuse.text(activeSong, "getSpotifyTrackId");
                                Log.i(TAG, "Committed Direct playback cache file " + finalFile.getName()
                                        + " track=" + trackId + " bytes=" + finalFile.length());
                                DirectCacheTranscoder.compressAsync(ctx, activeSong, finalFile);
                            }
                            com.music.spotui.cache.PlaybackCache.INSTANCE.scheduleSweep(5_000L);
                        }
                    } else {
                        tempFile.delete();
                    }
                } else {
                    if (pcmBytesWritten > 0L) {
                        long bytesPerSec = (long) sampleRate * channelCount * 2L;
                        long capturedMs = bytesPerSec > 0L ? (pcmBytesWritten * 1000L) / bytesPerSec : 0L;
                        safeLogInfo("Discarded incomplete Direct PCM capture for " + activeQuery
                                + " pcmBytes=" + pcmBytesWritten
                                + " capturedMs=" + capturedMs
                                + " trackMs=" + number(activeSong, "getDurationMs")
                                + " sourceEnded=" + sourceEnded
                                + " background=" + backgroundCapture);
                    }
                    tempFile.delete();
                }
            } catch (Throwable ignored) {
                if (tempFile != null) tempFile.delete();
            } finally {
                if (outputStream != null) {
                    try { outputStream.close(); } catch (Exception ignored) { }
                    outputStream = null;
                }
                if (tempFile != null) tempFile.delete();
                tempFile = null;
                finalFile = null;
                activeSong = null;
                activeContext = null;
                activeQuery = "";
                pcmBytesWritten = 0L;
            }
            return committed;
        }

        /**
         * Publishes a completed WAV capture atomically in the cache directory. Its bytes reach the
         * storage on the worker of {@link DirectCacheTranscoder#compressAsync}: a song ends on the
         * main thread, and waiting there for tens of megabytes would stall the next song's start.
         */
        static boolean commitCapturedWav(File source, File target) {
            if (source == null || target == null || !source.isFile()) return false;
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return false;
            try {
                java.nio.file.Files.move(source.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return true;
            } catch (java.io.IOException error) {
                return false;
            }
        }

        synchronized void abortCapture() {
            abortCaptureLocked();
        }

        private void abortCaptureLocked() {
            invalidatedBySeek = true;
            writeScratch = null;
            if (outputStream != null) {
                try {
                    outputStream.close();
                } catch (Throwable ignored) {
                }
                outputStream = null;
            }
            if (tempFile != null) {
                try {
                    tempFile.delete();
                } catch (Throwable ignored) {
                }
                tempFile = null;
            }
            finalFile = null;
        }

        @Override
        protected synchronized void onReset() {
            // Audio output reconfiguration can reset the processor mid-track. The owning player
            // reports the actual track end, and the parked-session lifecycle handles cancellation.
            if (!backgroundCapture) abortCaptureLocked();
            writeScratch = null;
        }

        private static void patchWavHeader(File file, int sampleRate, int channels, long dataBytes) throws Exception {
            long totalDataLen = dataBytes + 36L;
            long byteRate = (long) sampleRate * channels * 2L;
            int blockAlign = channels * 2;
            byte[] header = new byte[44];
            header[0] = 'R';
            header[1] = 'I';
            header[2] = 'F';
            header[3] = 'F';
            writeIntLe(header, 4, (int) totalDataLen);
            header[8] = 'W';
            header[9] = 'A';
            header[10] = 'V';
            header[11] = 'E';
            header[12] = 'f';
            header[13] = 'm';
            header[14] = 't';
            header[15] = ' ';
            writeIntLe(header, 16, 16);
            writeShortLe(header, 20, (short) 1);
            writeShortLe(header, 22, (short) channels);
            writeIntLe(header, 24, sampleRate);
            writeIntLe(header, 28, (int) byteRate);
            writeShortLe(header, 32, (short) blockAlign);
            writeShortLe(header, 34, (short) 16);
            header[36] = 'd';
            header[37] = 'a';
            header[38] = 't';
            header[39] = 'a';
            writeIntLe(header, 40, (int) dataBytes);
            try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                raf.seek(0L);
                raf.write(header);
            }
        }

        private static void writeIntLe(byte[] buf, int offset, int value) {
            buf[offset] = (byte) (value & 0xff);
            buf[offset + 1] = (byte) ((value >> 8) & 0xff);
            buf[offset + 2] = (byte) ((value >> 16) & 0xff);
            buf[offset + 3] = (byte) ((value >> 24) & 0xff);
        }

        private static void writeShortLe(byte[] buf, int offset, short value) {
            buf[offset] = (byte) (value & 0xff);
            buf[offset + 1] = (byte) ((value >> 8) & 0xff);
        }
    }
}
