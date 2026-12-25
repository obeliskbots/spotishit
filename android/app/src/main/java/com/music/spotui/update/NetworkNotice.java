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

package com.music.spotui.update;

import android.app.Activity;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyWebPlayer;
import com.music.spotui.stream.ProtectedOwnership;
import com.music.spotui.threads.Workers;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Monitors connectivity capabilities and app-observed playback/transfer latency to drive the
 * compact themed Offline and Limited network notice.
 */
public final class NetworkNotice {
    private static final String TAG = "SpotishitNetwork";
    static final int ONLINE = 0;
    static final int OFFLINE = 1;
    static final int LIMITED = 2;
    private static final long SAVED_CHECK_TTL_MS = 30_000L;

    private static final NetworkQualityEngine ENGINE = new NetworkQualityEngine();
    private static final Map<Network, Boolean> BLOCKED_NETWORKS = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> CONNECTIVITY_LISTENERS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger CONNECTIVITY_GENERATION = new AtomicInteger(0);
    private static final ConnectionLosses LOSSES = new ConnectionLosses();
    private static volatile boolean lastSnapshotValidatedOnline = true;
    private static volatile ConnectivitySnapshot lastSnapshot;
    private static final ExecutorService SAVED_CHECK_EXECUTOR = Workers.single("Spotishit-network-saved");

    private static Handler main;
    private static ConnectivityManager manager;
    private static Context appContext;
    private static boolean registered;
    private static WeakReference<Activity> host = new WeakReference<>(null);
    private static int forced = -1;
    private static boolean activeStarted;

    private static NetworkState lastLoggedState = NetworkState.ONLINE;
    private static String lastLoggedReason = "";
    private static String lastCapsSignature = "";
    private static volatile boolean savedSongsAvailable;
    private static volatile long savedSongsCheckedAtMs;
    private static volatile boolean savedSongsCheckInFlight;

    private static final Runnable evaluateRunnable = new Runnable() {
        public void run() {
            refreshConnectivitySnapshot();
            evaluateAndPublish();
        }
    };

    /** One object, so that registering it again on each start of the main screen adds nothing. */
    private static final Runnable DATA_MODE_LISTENER = NetworkNotice::dataModeChanged;

    static {
        // The process also starts without a screen, for example for a widget.
        ENGINE.onScreen(false, 0L);
    }

    private NetworkNotice() {
    }

    public static void initialize(Context context) {
        appContext = context.getApplicationContext();
        com.music.spotui.net.DataMode.init(appContext);
        com.music.spotui.net.DataMode.addListener(DATA_MODE_LISTENER);
        com.music.spotui.net.ActiveNetwork.addListener(evaluateRunnable);
        register(appContext);
        refreshConnectivity();
    }

    /**
     * Called after the listener switches Offline mode on or off. Listeners that wait for the
     * connection to return (playback retry, catch-up work) run as they would after a real loss
     * or return of the connection, and the published state is refreshed on the main thread.
     */
    private static void dataModeChanged() {
        ConnectivitySnapshot snap = lastSnapshot;
        if (snap == null && manager != null) snap = readConnectivitySnapshot(manager);
        if (snap != null) notifyConnectivityChange(snap);
        handler().post(NetworkNotice::refreshConnectivity);
    }

    public static void attach(Activity activity) {
        try {
            host = new WeakReference<>(activity);
            appContext = activity.getApplicationContext();
            String test = activity.getIntent() == null ? null : activity.getIntent().getStringExtra("spotishit_network_test");
            forced = forcedState(test);
            initialize(appContext);
            refreshSavedAvailabilityAsync(false);
        } catch (Throwable ignored) {
        }
    }

    public static void started(Activity activity) {
        try {
            host = new WeakReference<>(activity);
            appContext = activity.getApplicationContext();
            activeStarted = true;
            ENGINE.onScreen(true, SystemClock.elapsedRealtime());
            register(appContext);
            refreshConnectivitySnapshot();
            refreshSavedAvailabilityAsync(true);
            scheduleEvaluation(120L);
        } catch (Throwable ignored) {
        }
    }

    public static void stopped() {
        activeStarted = false;
        ENGINE.onScreen(false, SystemClock.elapsedRealtime());
    }

    public static void refreshConnectivity() {
        evaluateRunnable.run();
    }

    public static boolean isOffline(Context context) {
        if (com.music.spotui.net.DataMode.offlineNow()) return true;
        ConnectivitySnapshot snapshot = lastSnapshot;
        if (snapshot != null) return snapshot.getOffline();
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        return readConnectivitySnapshot(connectivity).getOffline();
    }

    /**
     * Returns true when there is no active usable network or the active network has not passed
     * Android's internet validation check (common on cellular dead zones and stalled mobile data).
     */
    public static boolean isUnvalidatedOrOffline(Context context) {
        return context != null && isOffline(context);
    }

    /**
     * Returns true when the device is offline, on an unvalidated connection, or currently
     * classified as [NetworkState.LIMITED] because of the connection. A limited state caused only
     * by slow playback sources does not count: the connection itself is working, so caching,
     * artwork and other network work continue.
     */
    public static boolean isPoorOrOffline(Context context) {
        if (isUnvalidatedOrOffline(context)) {
            return true;
        }
        NetworkBannerState banner = NetworkNoticeStore.INSTANCE.getState().getValue();
        return banner != null && banner.getState() == NetworkState.LIMITED && !banner.getSlowSourceOnly();
    }

    /**
     * Labels of requests that go to the app's own services rather than to a playback source. A
     * timeout or slow response from one of these is evidence about the connection; any other label
     * (extension streams, addresses returned by a source, playback starts) is evidence about the
     * source that served it.
     */
    static boolean isSourceSide(String source) {
        return !("library".equals(source) || "web-player".equals(source));
    }

    /** Monotonically increasing counter incremented whenever validated connectivity returns. */
    public static int connectivityGeneration() {
        return CONNECTIVITY_GENERATION.get();
    }

    /** Registers a callback invoked when validated internet connectivity changes. */
    public static void addConnectivityListener(Runnable listener) {
        if (listener != null) {
            CONNECTIVITY_LISTENERS.addIfAbsent(listener);
        }
    }

    /** Removes a previously registered connectivity listener. */
    public static void removeConnectivityListener(Runnable listener) {
        if (listener != null) {
            CONNECTIVITY_LISTENERS.remove(listener);
        }
    }

    private static void notifyConnectivityChange(ConnectivitySnapshot snap) {
        boolean validatedOnline = !snap.getOffline() && !com.music.spotui.net.DataMode.offlineNow();
        boolean wasOnline = lastSnapshotValidatedOnline;
        lastSnapshotValidatedOnline = validatedOnline;
        if (validatedOnline && !wasOnline) {
            CONNECTIVITY_GENERATION.incrementAndGet();
        }
        if (validatedOnline != wasOnline) {
            for (Runnable listener : CONNECTIVITY_LISTENERS) {
                try {
                    listener.run();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void playbackStartRequested(long token, String songTitle, boolean isLocal) {
        long now = SystemClock.elapsedRealtime();
        ENGINE.onPlaybackStartRequested(token, songTitle == null ? "" : songTitle, isLocal, now);
        scheduleEvaluation(0L);
    }

    public static void playbackStartEnded(long token, boolean succeeded, boolean timedOut) {
        long now = SystemClock.elapsedRealtime();
        ENGINE.onPlaybackStartEnded(token, succeeded, timedOut, now);
        if (timedOut) {
            Log.w(TAG, "timeout source=playback-start");
        }
        scheduleEvaluation(0L);
    }

    public static void recordTimeout(String source) {
        long now = SystemClock.elapsedRealtime();
        Log.w(TAG, "timeout source=" + safeLabel(source));
        ENGINE.recordTimeout(now, isSourceSide(source));
        scheduleEvaluation(0L);
    }

    public static void recordSlowFirstBytes(String source, long elapsedMs) {
        long now = SystemClock.elapsedRealtime();
        if (elapsedMs >= NetworkQualityEngine.DEFAULT_SLOW_FIRST_BYTE_MS) {
            Log.i(TAG, "slow_first_byte source=" + safeLabel(source) + " ms=" + elapsedMs);
        }
        ENGINE.recordSlowFirstBytes(elapsedMs, now, isSourceSide(source));
        scheduleEvaluation(0L);
    }

    public static void recordHealthyTransfer(String source, long elapsedMs) {
        long now = SystemClock.elapsedRealtime();
        ENGINE.recordHealthyTransfer(elapsedMs, now);
        scheduleEvaluation(0L);
    }

    public static void refreshSavedAvailability() {
        refreshSavedAvailabilityAsync(true);
    }

    private static Handler handler() {
        if (main == null) {
            main = new Handler(Looper.getMainLooper());
        }
        return main;
    }

    private static void scheduleEvaluation(long delayMs) {
        Handler h = handler();
        h.removeCallbacks(evaluateRunnable);
        if (delayMs <= 0L) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                evaluateAndPublish();
            } else {
                h.post(evaluateRunnable);
            }
        } else {
            h.postDelayed(evaluateRunnable, delayMs);
        }
    }

    private static synchronized void register(Context app) {
        if (registered || app == null) {
            return;
        }
        manager = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) {
            return;
        }
        manager.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                refreshConnectivity();
            }

            @Override
            public void onLost(Network network) {
                BLOCKED_NETWORKS.remove(network);
                refreshConnectivity();
                // The default network snapshot can lag the loss callback during a handover.
                scheduleEvaluation(250L);
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                refreshConnectivity();
            }

            @Override
            public void onBlockedStatusChanged(Network network, boolean blocked) {
                if (blocked) {
                    BLOCKED_NETWORKS.put(network, Boolean.TRUE);
                } else {
                    BLOCKED_NETWORKS.remove(network);
                }
                refreshConnectivity();
            }
        }, handler());
        registered = true;
    }

    static int forcedState(String test) {
        return "offline".equals(test) ? OFFLINE : "limited".equals(test) ? LIMITED : "online".equals(test) ? ONLINE : -1;
    }

    private static void refreshConnectivitySnapshot() {
        if (manager == null) return;
        long now = SystemClock.elapsedRealtime();
        ConnectivitySnapshot snap = readConnectivitySnapshot(manager);
        lastSnapshot = snap;
        ENGINE.updateConnectivity(snap, now);
        notifyConnectivityChange(snap);
        String sig = snap.getHasActiveNetwork() + "|" + snap.getHasInternet() + "|" +
                snap.getValidated() + "|" + snap.getMetered() + "|" +
                snap.getDownstreamKbps() + "|" + snap.getBlocked() + "|" + snap.getCaptivePortal();
        if (!sig.equals(lastCapsSignature)) {
            lastCapsSignature = sig;
            Log.i(TAG, "caps active=" + snap.getHasActiveNetwork()
                    + " internet=" + snap.getHasInternet()
                    + " validated=" + snap.getValidated()
                    + " metered=" + snap.getMetered()
                    + " downKbps=" + snap.getDownstreamKbps()
                    + " blocked=" + snap.getBlocked());
        }
    }

    private static ConnectivitySnapshot readConnectivitySnapshot(ConnectivityManager manager) {
        try {
            if (manager == null) {
                return new ConnectivitySnapshot(true, true, true, false, 0, false);
            }
            Network active = manager.getActiveNetwork();
            if (active == null) {
                // Android also names no active network to an app whose requests it blocks.
                return new ConnectivitySnapshot(false, false, false, false, 0, !BLOCKED_NETWORKS.isEmpty());
            }
            NetworkCapabilities c = com.music.spotui.net.ActiveNetwork.capabilities(manager);
            if (c == null) {
                return new ConnectivitySnapshot(false, false, false, false, 0, false);
            }
            boolean internet = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            boolean validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            boolean metered = !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            int downKbps = c.getLinkDownstreamBandwidthKbps();
            boolean blocked = Boolean.TRUE.equals(BLOCKED_NETWORKS.get(active));
            boolean captive = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
            return new ConnectivitySnapshot(true, internet, validated, metered, downKbps, blocked, captive);
        } catch (Throwable ignored) {
            return new ConnectivitySnapshot(true, true, true, false, 0, false);
        }
    }

    private static void evaluateAndPublish() {
        long now = SystemClock.elapsedRealtime();
        boolean externalPreparing = isExternalPreparing();
        ENGINE.onExternalPreparing(externalPreparing, externalPreparing ? currentPreparingTitle() : "", now);
        NetworkEvaluation eval = ENGINE.evaluate(now);

        NetworkState state = eval.getState();
        String reason = eval.getReason();
        boolean stuck = eval.getStuckStartActive();
        boolean slowSourceOnly = eval.getSlowSourceOnly();

        if (forced >= 0) {
            state = forced == OFFLINE ? NetworkState.OFFLINE : forced == LIMITED ? NetworkState.LIMITED : NetworkState.ONLINE;
            reason = "forced_test";
            stuck = false;
            slowSourceOnly = false;
        }
        boolean manualOffline = com.music.spotui.net.DataMode.offlineNow();
        if (manualOffline) {
            state = NetworkState.OFFLINE;
            reason = "offline_mode";
            stuck = false;
            slowSourceOnly = false;
        }

        if (state != lastLoggedState || !reason.equals(lastLoggedReason)) {
            Log.i(TAG, "state=" + lastLoggedState + "->" + state + " reason=" + reason + " stuck=" + stuck
                    + " slowSourceOnly=" + slowSourceOnly);
            lastLoggedState = state;
            lastLoggedReason = reason;
        }

        boolean offline = state == NetworkState.OFFLINE;
        if (state != NetworkState.ONLINE) {
            refreshSavedAvailabilityAsync(false);
        }
        ConnectivitySnapshot snapshot = lastSnapshot;
        boolean noConnection = manualOffline || (snapshot != null && snapshot.getOffline());
        LOSSES.update(noConnection, snapshot != null && snapshot.getBlocked(), activeStarted, offline);
        NetworkNoticeStore.publish(new NetworkBannerState(
                state,
                reason,
                noConnection,
                connectivityGeneration(),
                savedSongsAvailable,
                slowSourceOnly,
                LOSSES.getLost(),
                LOSSES.getReturns()
        ));

        Long retryMs = manualOffline ? null : eval.getRetryAfterMs();
        if (!manualOffline && activeStarted && externalPreparing && !stuck) {
            retryMs = retryMs == null ? 500L : Math.min(retryMs, 500L);
        }
        if (retryMs != null && retryMs > 0L) {
            scheduleEvaluation(retryMs);
        }
    }

    private static boolean isExternalPreparing() {
        try {
            return SongPlayer.INSTANCE.isPreparingSpotifyPlayback()
                    || ProtectedOwnership.preparing()
                    || SpotifyWebPlayer.INSTANCE.isPreparing();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String currentPreparingTitle() {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        return state == null ? "" : state.getTitle().getValue();
    }

    private static void refreshSavedAvailabilityAsync(boolean force) {
        final Context ctx = appContext;
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (savedSongsCheckInFlight || (!force && savedSongsCheckedAtMs != 0L
                && now - savedSongsCheckedAtMs < SAVED_CHECK_TTL_MS)) {
            return;
        }
        savedSongsCheckInFlight = true;
        SAVED_CHECK_EXECUTOR.execute(() -> {
            boolean hasSaved = false;
            try {
                hasSaved = NetworkSavedSongs.hasSavedSongs(ctx);
            } catch (Throwable ignored) {
            } finally {
                savedSongsAvailable = hasSaved;
                savedSongsCheckedAtMs = SystemClock.elapsedRealtime();
                savedSongsCheckInFlight = false;
            }
            if (lastLoggedState != NetworkState.ONLINE) {
                handler().post(NetworkNotice::evaluateAndPublish);
            }
        });
    }

    private static String safeLabel(String source) {
        if (source == null || source.isEmpty()) {
            return "unknown";
        }
        return source.replaceAll("[^A-Za-z0-9_.-]", "_");
    }
}
