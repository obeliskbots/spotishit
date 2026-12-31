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

package com.music.spotui.lyrics;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyWebPlayer;
import com.music.spotui.stream.PlaybackDownloadAuth;
import com.music.spotui.stream.ProviderBridge;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.WebExtension;

/**
 * Closes the web player page while native playback does not need it and opens it again on demand.
 * Its check runs every 2 s while music plays or a page is open or asked for, and stops otherwise.
 */
public final class SpicyIdle {
    private static final String LOG_TAG = "SpicyMemory";
    private static final long CHECK_EVERY_MS = 2000;

    /**
     * The page closes after it was idle for this long, and not sooner than this after it was asked
     * for.
     */
    private static final long CLOSE_AFTER_MS = 6000;

    private static final long OPEN_FOR_MS = 12000;

    /**
     * The page opens this long before a downloaded song ends when the next one needs the network.
     */
    private static final long PREPARE_BEFORE_MS = 45000;

    /** How long the answer to "does the next song need the network" is used. */
    private static final long AVAILABILITY_MS = 5000;

    /**
     * Queued commands are tried this often, and dropped when the page does not answer for this
     * long.
     */
    private static final long QUEUE_EVERY_MS = 250;

    private static final long QUEUE_TIMEOUT_MS = 20000;
    private static final int MOST_QUEUED = 64;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable CHECK = SpicyIdle::check;
    private static final Runnable SEND_QUEUED = SpicyIdle::sendQueued;

    private static WeakReference<Activity> host = new WeakReference<>(null);
    private static boolean started;

    /** Whether {@link #CHECK} is scheduled or running. Main thread only. */
    private static boolean ticking;

    /** Whether this class has closed the page, or none was opened yet. */
    private static boolean closed = true;

    private static boolean waking;
    private static long idleSince;
    private static long wakeAt;

    /** The callers that need the page now. */
    private static final AtomicInteger requests = new AtomicInteger();

    /** Commands that wait for the page to open. */
    private static final ArrayDeque<JSONObject> queue = new ArrayDeque<>();

    private static long queueDeadline;

    /**
     * Whether the next song needs the network, for which pair of songs that was asked, and when.
     */
    private static boolean nextOnline;

    private static String availabilityKey = "";
    private static long availabilityAt;

    /**
     * Whether the listener asked for playback that has not reached the player yet: the play state
     * is set, or the song player is still resolving the stream. A start counts as playing, so the
     * check keeps running while the stream is resolved off the main thread. Replaced in tests.
     */
    static BooleanSupplier startRequested = SpicyIdle::startIsRequested;

    private static SpotifyWebPlayer player() {
        return SpotifyWebPlayer.INSTANCE;
    }

    private static boolean startIsRequested() {
        try {
            if (SongPlayer.INSTANCE.getAwaitingStart()) return true;
            CurrentSongState state = SongPlayer.INSTANCE.currentState();
            return state != null && Boolean.TRUE.equals(state.getPlayingState().getValue());
        } catch (Throwable error) {
            return false;
        }
    }

    // ---- When the check runs -----------------------------------------------------------------

    /** Starts the checks once per process. */
    public static void attach() {
        if (started) return;
        started = true;
        ticking = true;
        MAIN.postDelayed(CHECK, 2500);
    }

    /** Checks soon after the app was shown or hidden. */
    public static void foreground(boolean visible) {
        MAIN.removeCallbacks(CHECK);
        if (started) {
            ticking = true;
            MAIN.postDelayed(CHECK, visible ? 1000 : 500);
        }
    }

    /**
     * Runs the check again after the play state or the track changed. The check stops itself while
     * nothing plays and no web player page is open or asked for (see {@link #keepChecking}), so the
     * playback service calls this from its play state and track collectors, and when the player
     * starts or is replaced.
     */
    public static void playbackChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(SpicyIdle::playbackChanged);
            return;
        }
        resume();
    }

    private static void resume() {
        if (!started || ticking) return;
        ticking = true;
        MAIN.post(CHECK);
    }

    /**
     * Whether the check runs again in 2 s: while music plays (natively or in the web player), while
     * a web player page is open (it is closed here once idle), and while the page is asked for or
     * has a command pending (it is opened here). Otherwise there is nothing to do until {@link
     * #playbackChanged}, {@link #wake} or a visibility change runs it again.
     */
    static boolean keepChecking(boolean playing, boolean pageOpen, boolean demand) {
        return playing || pageOpen || demand;
    }

    private static boolean needed() {
        if (!closed || waking || requests.get() > 0 || !queue.isEmpty()) return true;
        if (startRequested.getAsBoolean() || PlaybackDownloadAuth.nativeIntent()) return true;
        SpotifyWebPlayer web = player();
        boolean playing = web.getOwnsPlayback() || web.getBrowserReportedPlaying();
        boolean pageOpen = SpotifyWebPlayer.geckoSession != null;
        boolean demand = web.getPlaybackRequested() || web.getBrowserVisible()
                || SpotifyWebPlayer.browserShownForLogin || web.getResumeSeekPending()
                || web.getShuffleTransitionPending() || !pendingCommandNeedsNoPage();
        return keepChecking(playing, pageOpen, demand);
    }

    private static void check() {
        try {
            PlaybackDownloadAuth.active();
            BackgroundMemory.track(PlayingTrack.currentId());
            ResourceBrowser.tick();
            openOrClose();
        } catch (Throwable error) {
            idleSince = 0;
            warn("Firefox idle check unavailable", error);
        }
        boolean again;
        try {
            again = needed();
        } catch (Throwable error) {
            // An unavailable browser alone must not keep an idle timer alive.
            // Playback, visibility and request events restart the check.
            again = !closed || waking || requests.get() > 0 || !queue.isEmpty();
        }
        if (again) {
            MAIN.postDelayed(CHECK, CHECK_EVERY_MS);
        } else {
            ticking = false;
        }
    }

    // ---- Opening and closing the page --------------------------------------------------------

    private static void openOrClose() {
        if (!playsNatively()) {
            idleSince = 0;
            boolean asked = player().getPlaybackRequested()
                    || player().getBrowserVisible()
                    || SpotifyWebPlayer.browserShownForLogin;
            if (closed && asked) wake();
        } else if ("Downloaded".equals(PlayingTrack.currentSource()) && nextNeedsPageSoon()) {
            if (closed) {
                String next = nextId();
                wake();
                if (!next.isEmpty()) player().prepareNext("track", next, false);
            }
            idleSince = 0;
        } else if (!pageIsIdle()) {
            idleSince = 0;
        } else if (!closed) {
            long now = SystemClock.uptimeMillis();
            if (idleSince == 0) idleSince = now;
            if (now - idleSince >= CLOSE_AFTER_MS && now - wakeAt >= OPEN_FOR_MS) close();
        }
    }

    /** Whether the page was closed and can be opened again. */
    public static boolean canWake() {
        Activity activity = host.get();
        return closed && activity != null && !activity.isDestroyed();
    }

    /** Whether {@code activity} need not show the page now; it is remembered for when it opens. */
    public static boolean deferAttach(Activity activity) {
        if (!closed && !ResourceBrowser.deferSurface() || waking) return false;
        host = new WeakReference<>(activity);
        player().setHostActivity(activity);
        return true;
    }

    /** Opens the page when it is closed, and keeps it open for at least 12 s. */
    public static void wake() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(SpicyIdle::wake);
            return;
        }
        resume();
        idleSince = 0;
        wakeAt = SystemClock.uptimeMillis();
        if (!closed || waking) return;
        Activity activity = host.get();
        if (activity == null || activity.isDestroyed()) return;
        waking = true;
        closed = false;
        try {
            player().clearBrowserParked();
            player().attach(activity);
            Log.i(LOG_TAG, "Firefox content recreated before online playback or browser demand");
        } catch (Throwable error) {
            closed = true;
            Log.w(LOG_TAG, "Firefox content reopen failed", error);
        } finally {
            waking = false;
        }
    }

    private static void close() {
        GeckoSession session = SpotifyWebPlayer.geckoSession;
        Activity activity = player().getHostActivity();
        if (session == null || activity == null) return;
        host = new WeakReference<>(activity);
        player().parkDocument("Downloaded playback releases Firefox content");
        WebExtension.Port port = SpotifyWebPlayer.bridgePort;
        player().releaseBridgeStateForIdle(pendingCommandNeedsNoPage());
        player().setHostActivity(activity);
        SpotifyWebPlayer.geckoSession = null;
        closed = true;
        if (port != null) {
            try {
                port.disconnect();
            } catch (Throwable ignored) {
            }
        }
        session.close();
        Log.i(
                LOG_TAG,
                "Native playback closed unused browser page and surface; browser demand can reopen it");
    }

    /** Whether the current song comes from a file or from the app's own player. */
    private static boolean playsNatively() {
        String source = PlayingTrack.currentSource();
        return "Downloaded".equals(source) || "Direct".equals(source) || "Spotify".equals(source);
    }

    /** Whether nothing needs the page. */
    private static boolean pageIsIdle() {
        return requests.get() == 0
                && playsNatively()
                && !player().getBrowserVisible()
                && !SpotifyWebPlayer.browserShownForLogin
                && !player().getOwnsPlayback()
                && !player().getPlaybackRequested()
                && !player().getBrowserReportedPlaying()
                && !player().getResumeSeekPending()
                && !player().getShuffleTransitionPending()
                && pendingCommandNeedsNoPage();
    }

    // ---- Requests and commands ---------------------------------------------------------------

    /** Keeps the page open until {@link #endRequest}. */
    public static void beginRequest() {
        requests.incrementAndGet();
        wake();
    }

    public static void endRequest() {
        requests.updateAndGet(count -> Math.max(0, count - 1));
    }

    /**
     * Opens the page and sends {@code command} once it answers. Returns false when that is not
     * possible.
     */
    public static boolean queue(JSONObject command) {
        if (Looper.myLooper() != Looper.getMainLooper()
                || !canWake() && closed
                || queue.size() >= MOST_QUEUED) {
            return false;
        }
        queue.add(command);
        beginRequest();
        queueDeadline = SystemClock.uptimeMillis() + QUEUE_TIMEOUT_MS;
        MAIN.removeCallbacks(SEND_QUEUED);
        MAIN.post(SEND_QUEUED);
        return true;
    }

    /** Sends the queued commands once the page answers, and drops them after 20 s without one. */
    private static void sendQueued() {
        try {
            WebExtension.Port port = SpotifyWebPlayer.bridgePort;
            if (port != null && player().getPageReady()) {
                while (!queue.isEmpty()) {
                    JSONObject command = queue.remove();
                    try {
                        port.postMessage(command);
                    } finally {
                        endRequest();
                    }
                }
                return;
            }
        } catch (Throwable error) {
            warn("Queued browser action failed", error);
        }
        if (SystemClock.uptimeMillis() >= queueDeadline) {
            while (!queue.isEmpty()) {
                queue.remove();
                endRequest();
            }
            Log.w(LOG_TAG, "Queued browser action timed out");
            return;
        }
        MAIN.postDelayed(SEND_QUEUED, QUEUE_EVERY_MS);
    }

    /** Opens the page for a command that only the page can carry out. */
    public static void wakeForCommand(Object command) {
        if (!(command instanceof JSONObject)) return;
        String type = ((JSONObject) command).optString("type");
        if (!type.isEmpty() && !needsNoPage(type)) wake();
    }

    /**
     * Whether commands of this kind only quieten the page, so a closed page has nothing to do for
     * them.
     */
    static boolean needsNoPage(String type) {
        return type.equals("release")
                || type.equals("pause")
                || type.equals("mute")
                || type.equals("setCrossfadeDuration");
    }

    private static boolean pendingCommandNeedsNoPage() {
        Object command = player().getPendingRouteCommand();
        if (command == null) return true;
        return command instanceof JSONObject
                && needsNoPage(((JSONObject) command).optString("type"));
    }

    // ---- The next song -----------------------------------------------------------------------

    /** The catalog id of the song that plays next, or an empty string when it has none. */
    private static String nextId() {
        String prepared = player().getPreparedTransitionKey();
        String preparedId =
                prepared == null ? "" : PlayingTrack.id(prepared.replaceFirst("^track:", ""));
        if (!preparedId.isEmpty()) return preparedId;
        List<SongsModel> songs = PlayingTrack.queue();
        if (songs.isEmpty()) return "";
        int position = PlayingTrack.queueIndex() + 1;
        if (position >= songs.size()) position = 0;
        return position >= 0 ? PlayingTrack.songId(songs.get(position)) : "";
    }

    /**
     * Whether the playing file ends within 45 s and the song after it has to come from the network.
     */
    private static boolean nextNeedsPageSoon() {
        if (!PlayingTrack.playing()) return false;
        long duration = PlayingTrack.duration();
        if (duration <= 0 || duration - PlayingTrack.position() > PREPARE_BEFORE_MS) return false;
        Context context = host.get();
        if (context == null) context = player().getHostActivity();
        if (context != null
                && context.getSharedPreferences("spotify_protected", 0)
                        .getBoolean("enabled", true)) {
            return false;
        }
        String next = nextId();
        if (next.isEmpty()) return false;
        String key = PlayingTrack.currentId() + ":" + next;
        long now = SystemClock.uptimeMillis();
        if (key.equals(availabilityKey) && now - availabilityAt <= AVAILABILITY_MS) {
            return nextOnline;
        }
        availabilityKey = key;
        availabilityAt = now;
        nextOnline = needsNetwork(next);
        return nextOnline;
    }

    private static boolean needsNetwork(String id) {
        Context context = host.get();
        if (context == null) {
            Activity activity = player().getHostActivity();
            if (activity == null) return true;
            host = new WeakReference<>(activity);
            context = activity;
        }
        SongsModel song = queuedSong(id);
        boolean saved = song != null ? DownloadCacheKt.isDownloaded(context, song)
                : DownloadCacheKt.isDownloaded(context, id);
        boolean cached = song != null ? DownloadCacheKt.findSpotifyCachedPath(context, song, 1L) != null
                : DownloadCacheKt.hasSpotifyCachedTrack(context, id);
        return !saved && !cached && !ProviderBridge.current().streamHolds(id);
    }

    private static SongsModel queuedSong(String id) {
        for (SongsModel song : PlayingTrack.queue()) {
            if (id.equals(PlayingTrack.songId(song))) return song;
        }
        return null;
    }

    private static void warn(String message, Throwable error) {
        Log.w(LOG_TAG, message + ": " + error.getClass().getSimpleName());
    }
}
