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

import android.app.Application;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import com.bumptech.glide.Glide;
import com.music.spotui.stream.LookUi;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import androidx.core.os.HandlerCompat;

/** Framework component for background memory. */
public final class BackgroundMemory {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final long FIRST_DELAY_MS = 3000L;
    private static final long SCREEN_OFF_DELAY_MS = 9000L;
    static final long[] SCREEN_OFF_FOLLOWUP_DELAYS_MS = BackgroundMemoryPolicy.SCREEN_OFF_FOLLOWUP_DELAYS_MS;
    static final long[] TRACK_FOLLOWUP_DELAYS_MS = BackgroundMemoryPolicy.TRACK_FOLLOWUP_DELAYS_MS;
    static final long SCREEN_OFF_PSS_LIMIT_KIB = BackgroundMemoryPolicy.SCREEN_OFF_PSS_LIMIT_KIB;
    /**
     * Shortest interval between reclaims while music plays. A reclaim costs a full garbage
     * collection; doing it every minute used more battery than the memory it returned was worth.
     */
    private static final long PERIOD_MS = 10L * 60000L;
    private static volatile long lastReclaimAt;
    private static volatile long lastCleanDropAt;
    /** True once clean code pages were dropped in this background period. */
    private static volatile boolean codeDropped;
    private static volatile boolean screenOffCodeDropped;
    private static volatile int generation;
    /**
     * Counts the returns of the app to the foreground. The pass after a released screen
     * ({@link #uiReleased}) checks it instead of {@link #generation}, which also changes when the
     * screen turns off while the app is hidden.
     */
    private static volatile int returns;
    /**
     * Time (elapsed realtime) at which playback was first seen paused while the app is hidden, or
     * 0 while it plays or the app is shown. Updated by {@link #track}, which the idle check calls
     * every two seconds.
     */
    private static volatile long pausedSince;
    /** Track for which the code release after a track change was last scheduled; main thread. */
    private static String releasedFor = "";
    /**
     * Identifies the current track-change code release. It changes when the release is replaced
     * by a newer one, when playback pauses, when the screen turns on or off and when the app
     * returns to the foreground; a release whose token is no longer current does nothing.
     */
    private static volatile int trackReleaseToken;

    /** Stands in for the player's play intent in host tests; null in the app. */
    static volatile java.util.function.BooleanSupplier playIntentForTest;
    /** Tag of the posted track-change code releases, so all of them can be removed at once. */
    private static final Object TRACK_RELEASE_TAG = new Object();
    /** Times a track-change code release is tried while playback stays busy before it is skipped. */
    private static final int TRACK_RELEASE_ATTEMPTS = 3;
    /** True once the allocator purge of the current foreground release has run. */
    private static volatile boolean idlePurged;

    /** The two native steps of the foreground idle work; host tests replace them. */
    interface IdleNative {
        int purge();
        long dropClean(int files);
    }

    /** Stands in for the native idle steps in host tests; null in the app. */
    static volatile IdleNative idleNativeForTest;
    /** The player whose play requests end a counted pause at once; main thread. */
    private static java.lang.ref.WeakReference<androidx.media3.exoplayer.ExoPlayer> watchedPlayer =
            new java.lang.ref.WeakReference<>(null);
    /**
     * Ends a counted pause as soon as play is requested, instead of at the next two-second check,
     * so that a pause timer cannot act on a pause that has already ended.
     */
    private static final androidx.media3.common.Player.Listener PLAY_REQUESTS =
            new androidx.media3.common.Player.Listener() {
                @Override
                public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                    if (playWhenReady) pauseEnded();
                }
            };
    /**
     * Pause after which the clean code pages are released while the app stays hidden. A shorter
     * pause usually ends with playback resuming, which would fault the same pages back in.
     */
    static final long PAUSE_RELEASE_DELAY_MS = 60_000L;
    /**
     * Delay after a track change while the app is hidden before the code pages that the change
     * and the next track's standby preparation faulted in are released again. The standby is
     * prepared within the first seconds of the new track.
     */
    static final long TRACK_RELEASE_DELAY_MS = 30_000L;
    private static int checkSequence;
    private static long[] activeCheckDelays = new long[0];
    private static int activeCheckStage;
    private static Application application;
    private static String lastTrack = "";
    private static boolean rendererDirty = true;
    private static volatile int followUpRendererRuns;
    private static final Runnable RECLAIM = new Runnable() {
        public void run() {
            if (SpicyPerformance.analyze()) return;
            if (deferForPlayback(this)) return;
            final boolean playing = playing();
            final boolean screenOffReclaim = canTrimScreenOffCode();
            long since = SystemClock.elapsedRealtime() - lastReclaimAt;
            if (playing && !screenOffReclaim && lastReclaimAt != 0 && since < PERIOD_MS) {
                MAIN.removeCallbacks(RECLAIM);
                MAIN.postDelayed(RECLAIM, PERIOD_MS - since);
                return;
            }
            if (!RUNNING.compareAndSet(false, true)) {
                // Other memory work is running; this reclaim follows it instead of being dropped.
                MAIN.removeCallbacks(RECLAIM);
                MAIN.postDelayed(RECLAIM, FIRST_DELAY_MS);
                return;
            }
            lastReclaimAt = SystemClock.elapsedRealtime();
            final int ticket = generation;
            SpicyPerformance.artwork(true);
            final boolean unused = ResourceWeb.unused();
            int level = unused ? ComponentCallbacks2.TRIM_MEMORY_COMPLETE : ComponentCallbacks2.TRIM_MEMORY_BACKGROUND;
            if (application != null) {
                try {
                    application.onTrimMemory(level);
                } catch (Throwable error) {
                    Log.w("SpicyMemory", "Application cache trim unavailable", error);
                }
            }
            final String renderer = rendererDirty ? RendererTrim.release() : "skipped";
            if (!"skipped".equals(renderer)) rendererDirty = false;
            final boolean[] deferred = {false};
            Thread worker = new Thread(new Runnable() {
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                        if (ticket != generation || SpicyPerformance.analyze()) return;
                        long begun = SystemClock.elapsedRealtime();
                        long before = Debug.getNativeHeapAllocatedSize();
                        Runtime.getRuntime().gc();
                        SystemClock.sleep(400L);
                        if (ticket != generation || SpicyPerformance.analyze()) return;
                        String busy = busyOnMain();
                        if (busy != null && withinDeferral(RECLAIM)) {
                            // Playback began a transition while the collection ran; the purge and
                            // the page release wait for it to settle, within the same bound as the
                            // check before the collection.
                            Log.i("SpicyMemory", "Background reclaim deferred: " + busy);
                            lastReclaimAt = 0L;
                            deferred[0] = true;
                            return;
                        }
                        int result = NativeMemory.purge();
                        // Wait for the hidden video and lyrics surfaces to release their buffers.
                        boolean screenOff = screenOffReclaim && canTrimScreenOffCode();
                        boolean lowRamOff = lowRamScreenOff();
                        long clean = 0;
                        if ((!playing || screenOff || releaseCodeWhilePlaying()
                                || (lowRamOff && Debug.getPss() > SCREEN_OFF_PSS_LIMIT_KIB))
                                && ticket == generation && !SpicyPerformance.analyze()) {
                            clean = NativeMemory.dropClean(HiddenPages.instance.releasableFiles());
                            lastCleanDropAt = SystemClock.elapsedRealtime();
                            if (lowRamOff && !SpicyPerformance.screenInteractive()) screenOffCodeDropped = true;
                            if (current(ticket)) HiddenPages.instance.compressAgain();
                        }
                        if (!playing) codeDropped = true;
                        Log.i("SpicyMemory", "Background reclaim purge=" + result + " allocatedBeforeKiB=" + before / 1024
                                + " allocatedAfterKiB=" + Debug.getNativeHeapAllocatedSize() / 1024
                                + " cleanCodeReleasedKiB=" + clean
                                + " trimLevel=" + level
                                + " renderer=" + renderer
                                + " browserUnused=" + unused
                                + " playing=" + playing
                                + " elapsedMs=" + (SystemClock.elapsedRealtime() - begun));
                    } catch (Throwable error) {
                        Log.w("SpicyMemory", "Background reclaim unavailable", error);
                    } finally {
                        RUNNING.set(false);
                        MAIN.post(() -> {
                            if (deferred[0]) {
                                if (ticket == generation) {
                                    MAIN.removeCallbacks(RECLAIM);
                                    MAIN.postDelayed(RECLAIM, BackgroundMemory.BUSY_RETRY_MS);
                                }
                                return;
                            }
                            // A newer generation keeps its own deferral record and bound.
                            if (ticket == generation) deferralDone(RECLAIM);
                            periodic(ticket);
                            if (lowRamScreenOff() && playing() && ticket == generation) {
                                followUpRendererRuns = 2;
                                scheduleScreenOffChecks(SCREEN_OFF_FOLLOWUP_DELAYS_MS);
                            }
                        });
                    }
                }
            }, "Spotishit-memory");
            worker.setDaemon(true);
            worker.start();
        }
    };

    /**
     * Runs the full reclaim once playback has stayed paused for {@link #PAUSE_RELEASE_DELAY_MS}
     * while the app is hidden. The reclaim that is pending at that point usually waits for the
     * interval between reclaims during playback ({@link #PERIOD_MS}); it is replaced by this one,
     * which releases the clean code pages because nothing plays. Nothing runs when the pages were
     * already released in this background period.
     */
    private static final Runnable PAUSE_RECLAIM = () -> {
        if (pausedSince == 0L || codeDropped || SpicyPerformance.analyze()) return;
        if (wantsToPlay()) {
            pauseEnded();
            return;
        }
        MAIN.removeCallbacks(RECLAIM);
        MAIN.post(RECLAIM);
    };

    /**
     * Re-applies the extension idle windows once playback has stayed paused for
     * {@link com.music.spotui.plugins.SpotishitPlugins#PAUSED_IDLE_AFTER_MS} while the app is
     * hidden, so an extension that served the paused song is closed like the others.
     */
    private static final Runnable PAUSE_EXTENSIONS = () -> {
        if (pausedSince == 0L || SpicyPerformance.analyze()) return;
        // Play may have been requested since the last check; the pause has then ended.
        if (wantsToPlay()) {
            pauseEnded();
            return;
        }
        com.music.spotui.plugins.SpotishitPlugins.refreshIdleWindows();
    };

    /**
     * Ends the counted pause: the pause timers are removed and the extensions get their playback
     * idle windows back. Main thread.
     */
    private static void pauseEnded() {
        if (pausedSince == 0L) return;
        pausedSince = 0L;
        codeDropped = false;
        MAIN.removeCallbacks(PAUSE_RECLAIM);
        MAIN.removeCallbacks(PAUSE_EXTENSIONS);
        com.music.spotui.plugins.SpotishitPlugins.refreshIdleWindows();
    }

    /**
     * True while playback should play: playing, or asked to play and waiting for data. A player
     * that rebuffers is not paused. Main thread.
     */
    static boolean wantsToPlay() {
        java.util.function.BooleanSupplier test = playIntentForTest;
        if (test != null) return test.getAsBoolean();
        if (playing()) return true;
        try {
            com.music.spotui.di.SongPlayer songs = com.music.spotui.di.SongPlayer.INSTANCE;
            androidx.media3.exoplayer.ExoPlayer player = songs.getExoPlayer();
            return player != null && playIntent(player.getPlayWhenReady(), player.getPlaybackState(),
                    songs.getAwaitingStart() || songs.isCrossfadeActive());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Whether a player with play intent [playWhenReady] in [state] counts as playing for the
     * pause policy. A player that is ready or rebuffering with play intent plays. One that has
     * ended or stopped is silent even when its play intent is still set (a finished single track
     * keeps it), unless a start or a blend is pending ([startPending]).
     */
    static boolean playIntent(boolean playWhenReady, int state, boolean startPending) {
        if (!playWhenReady) return false;
        if (state == androidx.media3.common.Player.STATE_READY
                || state == androidx.media3.common.Player.STATE_BUFFERING) return true;
        return startPending;
    }

    /**
     * Listens for play requests on the current player, so that a pause ends at the request.
     * The player changes with tracks and blends; it is checked on every idle tick. Main thread.
     */
    private static void watchPlayer() {
        if (playIntentForTest != null) return;
        try {
            androidx.media3.exoplayer.ExoPlayer player = com.music.spotui.di.SongPlayer.INSTANCE.getExoPlayer();
            androidx.media3.exoplayer.ExoPlayer old = watchedPlayer.get();
            if (player == old) return;
            if (old != null) old.removeListener(PLAY_REQUESTS);
            if (player != null) player.addListener(PLAY_REQUESTS);
            watchedPlayer = new java.lang.ref.WeakReference<>(player);
        } catch (Throwable ignored) {
            watchedPlayer = new java.lang.ref.WeakReference<>(null);
        }
    }

    /**
     * Releases the clean code pages once more after a track change while the app is hidden with
     * the screen on. The change and the preparation of the next track's standby fault in about
     * 10 MB of playback code that steady playback does not use, and the full reclaim runs at most
     * every {@link #PERIOD_MS}. This pass makes no collection and no renderer pass: it gives free
     * allocator pages back and releases the clean file-backed pages, which stay in the page cache.
     * With the screen off, the staged screen-off reclaim does the same.
     */
    private static void postTrackRelease(int token, int attempt, long delayMs) {
        MAIN.postAtTime(() -> runTrackRelease(token, attempt), TRACK_RELEASE_TAG,
                SystemClock.uptimeMillis() + delayMs);
    }

    /** Removes the posted track-change code releases and invalidates one that is running. */
    private static void cancelTrackRelease() {
        trackReleaseToken++;
        MAIN.removeCallbacksAndMessages(TRACK_RELEASE_TAG);
    }

    /** True while the track-change code release with [token] may still act. */
    private static boolean trackReleaseCurrent(int token) {
        return token == trackReleaseToken && !SpicyPerformance.analyze();
    }

    /**
     * Runs one attempt of the track-change code release with [token]. While playback is busy the
     * release is tried again after {@link #BUSY_RETRY_MS}, at most {@link #TRACK_RELEASE_ATTEMPTS}
     * times in all; it is optional, so it is skipped rather than forced after that. Main thread.
     */
    private static void runTrackRelease(final int token, final int attempt) {
        if (!trackReleaseCurrent(token) || lowRamScreenOff() || !releaseCodeWhilePlaying()) return;
        if (SystemClock.elapsedRealtime() - lastCleanDropAt < TRACK_RELEASE_DELAY_MS / 2) return;
        String busyNow = playbackBusy();
        if (busyNow != null || !RUNNING.compareAndSet(false, true)) {
            if (attempt + 1 < TRACK_RELEASE_ATTEMPTS) {
                postTrackRelease(token, attempt + 1, busyNow != null ? BUSY_RETRY_MS : FIRST_DELAY_MS);
            } else {
                Log.i("SpicyMemory", "Track change code release skipped: "
                        + (busyNow != null ? busyNow : "other memory work was running"));
            }
            return;
        }
        final boolean[] busyLater = {false};
        Thread worker = new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                if (!trackReleaseCurrent(token)) return;
                String busy = busyOnMain();
                if (busy != null) {
                    busyLater[0] = true;
                    return;
                }
                // The app may have returned, the screen changed or playback paused while the
                // main thread was asked; the pages are released only for the current release.
                if (!trackReleaseCurrent(token)) return;
                int purged = NativeMemory.purge();
                if (!trackReleaseCurrent(token)) return;
                long released = NativeMemory.dropClean(HiddenPages.instance.releasableFiles());
                lastCleanDropAt = SystemClock.elapsedRealtime();
                Log.i("SpicyMemory", "Track change code release purge=" + purged + " releasedKiB=" + released);
                if (trackReleaseCurrent(token)) HiddenPages.instance.compressAgain();
            } catch (Throwable error) {
                Log.w("SpicyMemory", "Track change code release unavailable", error);
            } finally {
                RUNNING.set(false);
                if (busyLater[0]) {
                    MAIN.post(() -> {
                        if (!trackReleaseCurrent(token)) return;
                        if (attempt + 1 < TRACK_RELEASE_ATTEMPTS) {
                            postTrackRelease(token, attempt + 1, BUSY_RETRY_MS);
                        } else {
                            Log.i("SpicyMemory", "Track change code release skipped: playback stayed busy");
                        }
                    });
                }
            }
        }, "Spotishit-memory");
        worker.setDaemon(true);
        worker.start();
    }

    private static final Runnable SCREEN_OFF_CHECK = () -> {
        final boolean currentlyPlaying = playing();
        final boolean lowRamOff = lowRamScreenOff();
        if (!screenOffCodeDropped || !lowRamOff || !currentlyPlaying) {
            resetScreenOffChecks();
            return;
        }
        // The same stage runs once the transition or the rebuffering has settled.
        if (deferForPlayback(BackgroundMemory.SCREEN_OFF_CHECK)) return;
        if (!RUNNING.compareAndSet(false, true)) {
            MAIN.removeCallbacks(BackgroundMemory.SCREEN_OFF_CHECK);
            MAIN.postDelayed(BackgroundMemory.SCREEN_OFF_CHECK, FIRST_DELAY_MS);
            return;
        }
        final int ticket = generation;
        final int seq = checkSequence;
        final int nextStage = activeCheckStage + 1;
        final long[] schedule = activeCheckDelays;
        final int rendererPass = followUpRendererRuns > 0 && !SpicyPerformance.analyze() ? followUpRendererRuns : 0;
        if (rendererPass > 0) {
            followUpRendererRuns = rendererPass - 1;
        }
        final boolean runPostTeardownGc = rendererPass == 2;
        Thread worker = new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                if (rendererPass > 0 && ticket == generation && !SpicyPerformance.analyze()) {
                    releaseRenderer(ticket, runPostTeardownGc);
                }
                long nowMs = SystemClock.elapsedRealtime();
                long pssKiB = Debug.getPss();
                if (ticket == generation && busyOnMain() == null
                        && shouldRunScreenOffDropClean(
                                screenOffCodeDropped,
                                lowRamScreenOff(),
                                currentlyPlaying,
                                pssKiB,
                                nowMs,
                                lastCleanDropAt)) {
                    int purged = NativeMemory.purge();
                    long released = NativeMemory.dropClean(HiddenPages.instance.releasableFiles());
                    lastCleanDropAt = SystemClock.elapsedRealtime();
                    Log.i("SpicyMemory", "Screen-off file reclaim stage=" + nextStage
                            + " pssKiB=" + pssKiB + " purge=" + purged
                            + " rendererPass=" + rendererPass + " releasedKiB=" + released);
                    if (current(ticket)) HiddenPages.instance.compressAgain();
                }
            } catch (Throwable error) {
                Log.w("SpicyMemory", "Screen-off file reclaim unavailable", error);
            } finally {
                RUNNING.set(false);
                MAIN.post(() -> {
                    if (ticket == generation) deferralDone(BackgroundMemory.SCREEN_OFF_CHECK);
                    if (ticket == generation && seq == checkSequence && lowRamScreenOff() && playing()) {
                        long nextDelayMs = nextCheckDelayMs(schedule, nextStage);
                        if (nextDelayMs > 0L) {
                            activeCheckStage = nextStage;
                            MAIN.removeCallbacks(BackgroundMemory.SCREEN_OFF_CHECK);
                            MAIN.postDelayed(BackgroundMemory.SCREEN_OFF_CHECK, nextDelayMs);
                        }
                    }
                });
            }
        }, "Spotishit-memory-check");
        worker.setDaemon(true);
        worker.start();
    };

    /** Whether the memory work that began as {@code ticket} still applies and no lyrics are drawn. */
    private static boolean current(int ticket) {
        return ticket == generation && !SpicyPerformance.analyze();
    }

    /**
     * Releases what the renderer keeps. With {@code collectFirst}, the caches are emptied and a
     * collection with finalization runs before it, after the interface and the lyrics have unwound,
     * so that GPU textures held by cleaners and short-lived caches are gone before the flush.
     * Worker thread.
     */
    private static void releaseRenderer(int ticket, boolean collectFirst) {
        if (collectFirst) {
            onMain(300L, () -> {
                if (current(ticket)) trimCaches();
            });
            Runtime.getRuntime().gc();
            System.runFinalization();
            SystemClock.sleep(400L);
        }
        if (!current(ticket)) return;
        onMain(500L, () -> {
            if (current(ticket)) RendererTrim.release();
        });
    }

    private static void trimCaches() {
        SpicyArt.trim();
        SpicyData.trim();
        LookUi.trimMemory();
        if (application == null) return;
        try {
            Glide.get(application).clearMemory();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Runs {@code task} on the main thread and waits up to {@code limitMs} for it. Returns whether
     * it ended in that time; a task that is late still runs.
     */
    private static boolean onMain(long limitMs, Runnable task) {
        CountDownLatch done = new CountDownLatch(1);
        MAIN.post(() -> {
            try {
                task.run();
            } finally {
                done.countDown();
            }
        });
        try {
            return done.await(limitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void scheduleScreenOffChecks(long[] delaysMs) {
        MAIN.removeCallbacks(SCREEN_OFF_CHECK);
        checkSequence++;
        activeCheckStage = 0;
        activeCheckDelays = delaysMs == null ? new long[0] : delaysMs;
        long initialDelayMs = nextCheckDelayMs(activeCheckDelays, 0);
        if (initialDelayMs > 0L) {
            MAIN.postDelayed(SCREEN_OFF_CHECK, initialDelayMs);
        }
    }

    private static void resetScreenOffChecks() {
        checkSequence++;
        activeCheckStage = 0;
        activeCheckDelays = new long[0];
        MAIN.removeCallbacks(SCREEN_OFF_CHECK);
    }

    /** Returns the incremental delay before running {@code nextStage}, or {@code -1} when done. */
    static long nextCheckDelayMs(long[] schedule, int nextStage) {
        return BackgroundMemoryPolicy.nextCheckDelayMs(schedule, nextStage);
    }

    /**
     * Returns whether a rate-limited screen-off file reclaim should drop clean code pages for the
     * current {@code Debug.getPss()} reading.
     */
    static boolean shouldRunScreenOffDropClean(
            boolean screenOffCodeDropped,
            boolean lowRamScreenOff,
            boolean playing,
            long pssKiB,
            long nowMs,
            long lastDropAtMs) {
        return BackgroundMemoryPolicy.shouldRunScreenOffDropClean(
                screenOffCodeDropped, lowRamScreenOff, playing, pssKiB, nowMs, lastDropAtMs);
    }

    private static void periodic(int ticket) {
        if (ticket != generation || SpicyPerformance.analyze() || !playing()) return;
        MAIN.removeCallbacks(RECLAIM);
        MAIN.postDelayed(RECLAIM, PERIOD_MS);
    }

    static boolean playing() { return PlayingTrack.playing(); }

    /** Delay before a reclaim that playback held back is tried again. */
    private static final long BUSY_RETRY_MS = 5000L;
    /**
     * Longest time a reclaim may be held back by playback, counted from the first time it was
     * held back. After it, the reclaim runs, so a long rebuffering offline does not keep memory
     * held indefinitely.
     */
    private static final long BUSY_DEFER_LIMIT_MS = 2L * 60000L;
    /**
     * Time each task (the reclaim, the screen-off check, a released-screen return) was first held
     * back since it last ran. The check before the collection and the check before the allocator
     * purge share the entry, so a task that passes the first check and fails the second still
     * reaches the bound.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Object, Long> FIRST_DEFERRED =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Records that [task] is being held back and returns true while it is within
     * {@link #BUSY_DEFER_LIMIT_MS} of the first time; returns false once the bound has passed.
     */
    private static boolean withinDeferral(Object task) {
        long now = SystemClock.elapsedRealtime();
        Long first = FIRST_DEFERRED.putIfAbsent(task, now);
        return first == null || now - first < BUSY_DEFER_LIMIT_MS;
    }

    /** Tasks whose current deferral has been logged; used on the main thread only. */
    private static final java.util.Set<Object> LOGGED_DEFERRALS = new java.util.HashSet<>();

    /** Clears [task]'s deferral record after it ran, so its next run starts a new bound. */
    private static void deferralDone(Object task) {
        LOGGED_DEFERRALS.remove(task);
        FIRST_DEFERRED.remove(task);
    }

    /**
     * Names the playback activity that a reclaim would disturb, or returns null when there is
     * none: a blend between two players, a track that has not started yet, the active player
     * refilling its buffer, the next track's standby being prepared, or a Direct start. The
     * collection, the allocator purge and the release of code pages make the playback code
     * fault its pages back in, which is harmless during steady playback but can delay these
     * time-limited steps. Main thread.
     */
    static String playbackBusy() {
        try {
            com.music.spotui.di.SongPlayer songs = com.music.spotui.di.SongPlayer.INSTANCE;
            if (songs.isCrossfadeActive()) return "crossfade";
            if (songs.getAwaitingStart()) return "track starting";
            androidx.media3.exoplayer.ExoPlayer player = songs.getExoPlayer();
            if (player != null && player.getPlayWhenReady()
                    && player.getPlaybackState() == androidx.media3.common.Player.STATE_BUFFERING) return "buffering";
            if (com.music.spotui.stream.CrossfadeStart.busy()) return "next track preparing";
            if (com.music.spotui.stream.PlaybackStart.isDirectPreparing()) return "Direct preparing";
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * {@link #playbackBusy()} read on the main thread from a worker. A main thread that does not
     * answer within 300 ms is itself treated as busy: it is often in the middle of starting a
     * track, and the purge would compete with that work.
     */
    private static String busyOnMain() {
        final String[] busy = new String[1];
        boolean answered = onMain(300L, () -> busy[0] = playbackBusy());
        return answered ? busy[0] : "main thread did not answer";
    }

    /**
     * Posts [task] again after {@link #BUSY_RETRY_MS} while playback is busy and returns true;
     * returns false when it may run now. Once the task has been held back for
     * {@link #BUSY_DEFER_LIMIT_MS} it runs anyway.
     */
    private static boolean deferForPlayback(Runnable task) {
        String busy = playbackBusy();
        if (busy == null || !withinDeferral(task)) return false;
        // Only the first deferral of a task is logged, so a long wait shows its reason once.
        if (!LOGGED_DEFERRALS.contains(task)) {
            LOGGED_DEFERRALS.add(task);
            Log.i("SpicyMemory", "Memory work held back while playback is busy: " + busy);
        }
        MAIN.removeCallbacks(task);
        MAIN.postDelayed(task, BUSY_RETRY_MS);
        return true;
    }

    private static boolean canTrimScreenOffCode() {
        return !screenOffCodeDropped && lowRamScreenOff();
    }

    /**
     * True while the screen is off on a phone. The staged screen-off reclaim (allocator purge and
     * release of clean file-backed code pages, repeated after track changes) runs then. It
     * started on low-RAM phones only; it applies to every phone because the pages it releases
     * stay in the page cache and come back as minor faults when the playback code needs them.
     */
    private static boolean lowRamScreenOff() {
        return !SpicyPerformance.screenInteractive() && application != null
                && !com.music.spotui.BuildConfig.IS_TV;
    }

    /**
     * True when clean code pages may also be released while music plays or a screen is shown. They
     * stay in the system's page cache, so code that runs again gets them back without reading
     * storage. A phone that is short of memory soon drops cached pages, and reading them back
     * during playback could interrupt the audio, so they are kept then.
     */
    private static boolean releaseCodeWhilePlaying() {
        return application != null && !com.music.spotui.BuildConfig.IS_TV && !shortOfMemory();
    }

    /** Whether the system reports that it is short of memory. */
    private static boolean shortOfMemory() {
        try {
            android.app.ActivityManager.MemoryInfo info = new android.app.ActivityManager.MemoryInfo();
            application.getSystemService(android.app.ActivityManager.class).getMemoryInfo(info);
            return info.lowMemory;
        } catch (Throwable error) {
            Log.w("SpicyMemory", "Memory state unavailable", error);
            return true;
        }
    }

    static void screenOn() {
        screenOffCodeDropped = false;
        followUpRendererRuns = 0;
        cancelTrackRelease();
        resetScreenOffChecks();
        com.music.spotui.plugins.SpotishitPlugins.refreshIdleWindows();
    }

    public static void schedule() {
        if (SpicyPerformance.analyze()) return;
        // Extensions that are not serving playback get the shorter background idle window.
        com.music.spotui.plugins.SpotishitPlugins.refreshIdleWindows();
        // A paused song keeps the hidden "Count plays on Spotify" page only briefly.
        com.music.spotui.playcount.PlayCountMirror.appHidden();
        stopWork();
        // The reclaim below covers the song that plays now; later track changes get their own
        // code release.
        releasedFor = lastTrack;
        MAIN.postDelayed(RECLAIM, canTrimScreenOffCode() ? SCREEN_OFF_DELAY_MS : FIRST_DELAY_MS);
        // A pause that is already being counted (the screen turned off while the app was hidden
        // and paused) keeps its start; its reclaim is set again for the time that is left.
        long since = pausedSince;
        if (since != 0L) {
            long left = Math.max(0L, PAUSE_RELEASE_DELAY_MS - (SystemClock.elapsedRealtime() - since));
            MAIN.postDelayed(PAUSE_RECLAIM, left);
        }
    }

    /** Called when the app returns to the foreground: all background work stops. */
    public static void cancel() {
        stopWork();
        // A pause counted while hidden ends here; a later hide counts a new one.
        pausedSince = 0L;
        MAIN.removeCallbacks(PAUSE_EXTENSIONS);
    }

    /** Stops the pending and running background memory work. Main thread. */
    private static void stopWork() {
        generation++;
        FIRST_DEFERRED.clear();
        LOGGED_DEFERRALS.clear();
        codeDropped = false;
        followUpRendererRuns = 0;
        MAIN.removeCallbacks(RECLAIM);
        MAIN.removeCallbacks(PAUSE_RECLAIM);
        cancelTrackRelease();
        resetScreenOffChecks();
    }

    /**
     * Returns how long playback has been paused while the app is hidden, in milliseconds, or 0
     * while it plays or the app is shown. The extension idle windows use it.
     */
    public static long hiddenPauseMs() {
        long since = pausedSince;
        if (since == 0L || SpicyPerformance.analyze()) return 0L;
        return Math.max(1L, SystemClock.elapsedRealtime() - since);
    }

    /**
     * Returns the memory of the main screen after {@link com.music.spotui.ui.HiddenUiRelease}
     * released its activity. The graphics renderer drops its GPU context on its own about ten
     * seconds after the last window is gone; one collection then frees the screen's objects and
     * the native allocator gives the freed pages back. No renderer pass runs afterwards, because
     * an offscreen pass would create a new GPU context for a process without windows.
     *
     * The clean code pages are released as well, under the same rule as the background reclaim:
     * destroying the screen runs a large amount of interface code (about 8 MB of pages on a
     * Pixel 7a) that is not needed again until the listener returns. The pages stay in the page
     * cache, so code that does run again faults them back in without reading storage.
     */
    public static void uiReleased() {
        rendererDirty = false;
        settleHidden(true);
    }

    /**
     * Returns the memory of the hidden app when {@link com.music.spotui.ui.HiddenUiRelease} has to
     * keep the activity: the same pass, but the covers stay with the screen that shows them.
     */
    public static void uiKept() {
        settleHidden(false);
    }

    /**
     * Runs once in a hidden period, a while after the activity was released or had to stay. After
     * it nothing of the app's screens is in use, so the last step compresses what is left of them.
     */
    private static void settleHidden(final boolean released) {
        // Only a return to the foreground ends this pass. The screen turning off in the meantime
        // starts the background reclaim, which does not release the covers or park the image
        // index, so this pass must still run afterwards.
        final int ticket = returns;
        MAIN.postDelayed(new Runnable() { public void run() {
            final Runnable task = this;
            if (ticket != returns || SpicyPerformance.analyze()) return;
            if (deferForPlayback(task)) return;
            if (!RUNNING.compareAndSet(false, true)) {
                // A reclaim is running; this return follows it instead of being dropped.
                MAIN.removeCallbacks(task);
                MAIN.postDelayed(task, FIRST_DELAY_MS);
                return;
            }
            // The destroyed screen handed its covers back to the image loader's memory cache;
            // they are released with the rest of the screen before the collection.
            if (released) com.music.spotui.ui.HiddenUiRelease.releaseDecodedArtwork();
            final boolean dropCode = !playing() || releaseCodeWhilePlaying();
            // On slow television boxes a return would wait for what is taken away here.
            final boolean staysSmall = !com.music.spotui.BuildConfig.IS_TV;
            final boolean[] deferred = {false};
            Thread worker = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    long begun = SystemClock.elapsedRealtime();
                    Runtime.getRuntime().gc();
                    System.runFinalization();
                    SystemClock.sleep(400L);
                    if (ticket != returns || SpicyPerformance.analyze()) return;
                    // The same final check as the reclaim: a transition that began during the
                    // collection holds the purge back, within the shared bound.
                    String busy = busyOnMain();
                    if (busy != null && withinDeferral(task)) {
                        Log.i("SpicyMemory", "Released screen memory return deferred: " + busy);
                        deferred[0] = true;
                        return;
                    }
                    long before = Debug.getNativeHeapAllocatedSize();
                    int result = NativeMemory.purge();
                    long clean = 0;
                    if (dropCode && ticket == returns && !SpicyPerformance.analyze()) {
                        clean = NativeMemory.dropClean(staysSmall ? NativeMemory.ALL_FILES_AND_CLASSES : NativeMemory.ALL_FILES);
                        lastCleanDropAt = SystemClock.elapsedRealtime();
                        if (staysSmall) HiddenPages.instance.compress();
                    }
                    Log.i("SpicyMemory", "Hidden screen memory returned released=" + released + " purge=" + result
                            + " allocatedBeforeKiB=" + before / 1024
                            + " allocatedAfterKiB=" + Debug.getNativeHeapAllocatedSize() / 1024
                            + " cleanCodeReleasedKiB=" + clean
                            + " elapsedMs=" + (SystemClock.elapsedRealtime() - begun));
                } catch (Throwable error) {
                    Log.w("SpicyMemory", "Released screen memory return unavailable", error);
                } finally {
                    RUNNING.set(false);
                    MAIN.post(() -> {
                        if (!deferred[0]) {
                            deferralDone(task);
                        } else if (ticket == returns) {
                            MAIN.removeCallbacks(task);
                            MAIN.postDelayed(task, BUSY_RETRY_MS);
                        }
                    });
                }
            }, "Spotishit-memory");
            worker.setDaemon(true);
            worker.start();
        } }, 12000L);
    }

    public static void visible(boolean shown) {
        if (shown) {
            returns++;
            rendererDirty = true;
            com.music.spotui.plugins.SpotishitPlugins.refreshIdleWindows();
        }
    }

    /**
     * Gives memory that finished work left behind back to the system while a screen is shown.
     * {@link com.music.spotui.ui.IdleCollect} calls it on its own thread once a screen has settled.
     *
     * The first step returns the free pages of the native allocator, which keeps them until it is
     * asked (artwork and parsing buffers of the screens before). The second releases the clean
     * pages of compiled code and of the app's classes: opening a screen reads much that a settled
     * screen does not use (see {@link #releaseCodeWhilePlaying()} for when it is left out).
     *
     * [ready] is read on the main thread immediately before each step; the caller's conditions
     * (screen, foreground, input, playback) must hold then, or the step is skipped. Returns true
     * when nothing is left to do, and false when the caller should try again at the next quiet
     * interval, which then continues with the skipped step. Nothing runs on the main thread or
     * while background memory work runs.
     */
    public static boolean releaseWhileShown(java.util.function.BooleanSupplier ready) {
        if (Looper.myLooper() == Looper.getMainLooper()) return false;
        if (!RUNNING.compareAndSet(false, true)) return false;
        try {
            com.music.spotui.di.SongPlayer.INSTANCE.releaseClosedLists();
            IdleNative steps = idleNativeForTest;
            if (!idlePurged) {
                if (!readyOnMain(ready)) return false;
                if (steps != null) {
                    steps.purge();
                } else {
                    NativeMemory.purge();
                }
                idlePurged = true;
            }
            if (releaseCodeWhilePlaying()) {
                // The conditions are read again: the purge took time, and the release must not run
                // during a touch, a track start or while the app leaves the foreground.
                if (!readyOnMain(ready)) return false;
                int files = NativeMemory.ALL_FILES_AND_CLASSES;
                long clean = steps != null ? steps.dropClean(files) : NativeMemory.dropClean(files);
                lastCleanDropAt = SystemClock.elapsedRealtime();
                Log.i("SpicyMemory", "Settled screen cleanCodeReleasedKiB=" + clean);
            }
            idlePurged = false;
            return true;
        } catch (Throwable error) {
            Log.w("SpicyMemory", "Release on a settled screen unavailable", error);
            return true;
        } finally {
            RUNNING.set(false);
        }
    }

    /**
     * Reads [ready] on the main thread from a worker. A main thread that does not answer within
     * 300 ms counts as not ready: it is often in the middle of starting a track or drawing.
     */
    private static boolean readyOnMain(java.util.function.BooleanSupplier ready) {
        final boolean[] answer = new boolean[1];
        boolean answered = onMain(300L, () -> {
            try {
                answer[0] = playbackBusy() == null && ready.getAsBoolean();
            } catch (Throwable ignored) {
                answer[0] = false;
            }
        });
        return answered && answer[0];
    }

    public static void attach(Context context) {
        Context app = context.getApplicationContext();
        if (app instanceof Application) application = (Application) app;
        MemoryProbe.install(app);
        ForegroundTrim.install(application);
        HiddenPages.install(application);
    }

    /** Has a worker give back what the playing song no longer uses (see {@link HiddenPages#codeIsBack}); main thread. */
    private static void releaseLeftovers() {
        // Asked in this order, a look that comes while the next song is prepared is made 2 s later.
        if (playbackBusy() != null || !HiddenPages.instance.codeIsBack() || !releaseCodeWhilePlaying()) return;
        if (!RUNNING.compareAndSet(false, true)) return;
        final int ticket = generation;
        Thread worker = new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                if (current(ticket)) HiddenPages.instance.releaseCode();
                if (current(ticket)) HiddenPages.instance.compressAgain();
            } catch (Throwable error) {
                Log.w("SpicyMemory", "Release while a song plays unavailable", error);
            } finally {
                RUNNING.set(false);
            }
        }, "Spotishit-memory");
        worker.setDaemon(true);
        worker.start();
    }

    public static void track(String id) {
        if (id == null) id = "";
        // Without a track ID (between queue changes, for example) the pause state is still kept
        // up to date; only the track-change work needs an ID.
        boolean known = !id.isEmpty();
        boolean changed = known && !id.equals(lastTrack);
        if (known) lastTrack = id;
        watchPlayer();
        if (changed) com.music.spotui.ui.HiddenUiRelease.trackChanged();
        if (changed && screenOffCodeDropped && lowRamScreenOff()) {
            scheduleScreenOffChecks(TRACK_FOLLOWUP_DELAYS_MS);
        }
        if (SpicyPerformance.analyze()) {
            pausedSince = 0L;
            return;
        }
        // A player that rebuffers while it should play is not paused.
        if (!wantsToPlay()) {
            if (pausedSince == 0L) {
                pausedSince = SystemClock.elapsedRealtime();
                cancelTrackRelease();
                // One full reclaim (including code pages) runs once the pause has lasted, and the
                // extensions that served the paused song are closed after a longer pause. Both are
                // single delayed tasks for this pause, not a repeating wake-up.
                MAIN.removeCallbacks(PAUSE_RECLAIM);
                MAIN.removeCallbacks(PAUSE_EXTENSIONS);
                if (!codeDropped) MAIN.postDelayed(PAUSE_RECLAIM, PAUSE_RELEASE_DELAY_MS);
                MAIN.postDelayed(PAUSE_EXTENSIONS, com.music.spotui.plugins.SpotishitPlugins.PAUSED_IDLE_AFTER_MS);
            }
            return;
        }
        // Playback resumed: a later pause releases the code pages again, and the extensions get
        // their playback idle windows back.
        pauseEnded();
        releaseLeftovers();
        if (!known) return;
        if (!id.equals(releasedFor) && releaseCodeWhilePlaying() && !lowRamScreenOff()) {
            releasedFor = id;
            cancelTrackRelease();
            postTrackRelease(trackReleaseToken, 0, TRACK_RELEASE_DELAY_MS);
        }
        if (RUNNING.get() || HandlerCompat.hasCallbacks(MAIN, RECLAIM)) return;
        // While playing, RECLAIM itself keeps at least PERIOD_MS between runs.
        if (changed || lastReclaimAt == 0 || SystemClock.elapsedRealtime() - lastReclaimAt >= PERIOD_MS) {
            MAIN.postDelayed(RECLAIM, FIRST_DELAY_MS);
        }
    }
}
