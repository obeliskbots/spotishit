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
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private static final int CLEAN_CODE_MASK = 7;
    private static volatile int generation;
    private static int checkSequence;
    private static long[] activeCheckDelays = new long[0];
    private static int activeCheckStage;
    private static boolean loaded;
    private static Application application;
    private static String lastTrack = "";
    private static boolean rendererDirty = true;
    private static volatile int followUpRendererRuns;
    private static native int nativePurge(boolean all);
    private static native long nativeDropUiCode();
    private static native long nativeDropDexCode(String[] paths);
    private static native long nativeDropClean(int mask);
    private static final Runnable RECLAIM = new Runnable() {
        public void run() {
            if (SpicyPerformance.analyze()) return;
            final boolean playing = playing();
            final boolean screenOffReclaim = canTrimScreenOffCode();
            long since = SystemClock.elapsedRealtime() - lastReclaimAt;
            if (playing && !screenOffReclaim && lastReclaimAt != 0 && since < PERIOD_MS) {
                MAIN.removeCallbacks(RECLAIM);
                MAIN.postDelayed(RECLAIM, PERIOD_MS - since);
                return;
            }
            if (!RUNNING.compareAndSet(false, true)) return;
            lastReclaimAt = SystemClock.elapsedRealtime();
            final int ticket = generation;
            SpicyPerformance.artwork(true);
            final boolean unused = ResourceWeb.unused();
            int level = unused ? ComponentCallbacks2.TRIM_MEMORY_COMPLETE : ComponentCallbacks2.TRIM_MEMORY_BACKGROUND;
            if (application != null) try { application.onTrimMemory(level); }
            catch (Throwable error) { Log.w("SpicyMemory", "Application cache trim unavailable", error); }
            final String renderer = rendererDirty ? RendererTrim.release() : "skipped";
            if (!"skipped".equals(renderer)) rendererDirty = false;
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
                        if (!loaded) { System.loadLibrary("spotmemory"); loaded = true; }
                        int result = nativePurge(Build.VERSION.SDK_INT >= 34);
                        // Wait for the hidden video and lyrics surfaces to release their buffers.
                        boolean screenOff = screenOffReclaim && canTrimScreenOffCode();
                        boolean lowRamOff = lowRamScreenOff();
                        long clean = 0;
                        if ((!playing || screenOff || (lowRamOff && Debug.getPss() > SCREEN_OFF_PSS_LIMIT_KIB))
                                && ticket == generation && !SpicyPerformance.analyze()) {
                            clean = nativeDropClean(CLEAN_CODE_MASK);
                            lastCleanDropAt = SystemClock.elapsedRealtime();
                            if (lowRamOff && !SpicyPerformance.screenInteractive()) screenOffCodeDropped = true;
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

    private static final Runnable SCREEN_OFF_CHECK = () -> {
        final boolean currentlyPlaying = playing();
        final boolean lowRamOff = lowRamScreenOff();
        if (!screenOffCodeDropped || !lowRamOff || !currentlyPlaying) {
            resetScreenOffChecks();
            return;
        }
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
                    if (runPostTeardownGc) {
                        // Run one post-teardown collection + finalization after UI/lyrics unwind
                        // so Cleaner-backed GPU textures and transient caches release before flush.
                        java.util.concurrent.CountDownLatch trimLatch = new java.util.concurrent.CountDownLatch(1);
                        MAIN.post(() -> {
                            try {
                                if (ticket == generation && !SpicyPerformance.analyze()) {
                                    SpicyArt.trim();
                                    SpicyData.trim();
                                    ResourceThumb.trim();
                                    if (application != null && SpicyPerformance.releaseArtworkMemory()) {
                                        try { com.bumptech.glide.Glide.get(application).clearMemory(); }
                                        catch (Throwable ignored) {}
                                    }
                                }
                            } finally {
                                trimLatch.countDown();
                            }
                        });
                        try {
                            trimLatch.await(300L, java.util.concurrent.TimeUnit.MILLISECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        Runtime.getRuntime().gc();
                        System.runFinalization();
                        SystemClock.sleep(400L);
                    }
                    if (ticket == generation && !SpicyPerformance.analyze()) {
                        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                        MAIN.post(() -> {
                            try {
                                if (ticket == generation && !SpicyPerformance.analyze()) {
                                    RendererTrim.release();
                                }
                            } finally {
                                latch.countDown();
                            }
                        });
                        try {
                            latch.await(500L, java.util.concurrent.TimeUnit.MILLISECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
                long nowMs = SystemClock.elapsedRealtime();
                long pssKiB = Debug.getPss();
                if (ticket == generation
                        && shouldRunScreenOffDropClean(
                                screenOffCodeDropped,
                                lowRamScreenOff(),
                                currentlyPlaying,
                                pssKiB,
                                nowMs,
                                lastCleanDropAt)) {
                    if (!loaded) { System.loadLibrary("spotmemory"); loaded = true; }
                    int purged = nativePurge(Build.VERSION.SDK_INT >= 34);
                    long released = nativeDropClean(CLEAN_CODE_MASK);
                    lastCleanDropAt = SystemClock.elapsedRealtime();
                    Log.i("SpicyMemory", "Screen-off file reclaim stage=" + nextStage
                            + " pssKiB=" + pssKiB + " purge=" + purged
                            + " rendererPass=" + rendererPass + " releasedKiB=" + released);
                }
            } catch (Throwable error) {
                Log.w("SpicyMemory", "Screen-off file reclaim unavailable", error);
            } finally {
                RUNNING.set(false);
                MAIN.post(() -> {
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

    static boolean playing() {
        try { return Boolean.TRUE.equals(SpicyData.call(SpicyData.player(), "isPlaying")); }
        catch (Throwable ignored) { return false; }
    }

    private static boolean canTrimScreenOffCode() {
        return !screenOffCodeDropped && lowRamScreenOff();
    }

    private static boolean lowRamScreenOff() {
        return !SpicyPerformance.screenInteractive() && application != null
                && !com.music.spotui.BuildConfig.IS_TV
                && com.music.spotui.cache.BackgroundBudget.lowEndDevice(application);
    }

    static void screenOn() {
        screenOffCodeDropped = false;
        followUpRendererRuns = 0;
        resetScreenOffChecks();
    }

    public static void schedule() {
        cancel();
        MAIN.postDelayed(RECLAIM, canTrimScreenOffCode() ? SCREEN_OFF_DELAY_MS : FIRST_DELAY_MS);
    }

    public static void cancel() {
        generation++;
        codeDropped = false;
        followUpRendererRuns = 0;
        MAIN.removeCallbacks(RECLAIM);
        resetScreenOffChecks();
    }

    public static void visible(boolean shown) {
        if (shown) rendererDirty = true;
    }

    public static void attach(Context context) {
        Context app = context.getApplicationContext();
        if (app instanceof Application) application = (Application) app;
        MemoryProbe.install(app);
        ForegroundTrim.install(application);
    }

    public static void track(String id) {
        if (id == null || id.isEmpty()) return;
        boolean changed = !id.equals(lastTrack);
        lastTrack = id;
        if (changed && screenOffCodeDropped && lowRamScreenOff()) {
            scheduleScreenOffChecks(TRACK_FOLLOWUP_DELAYS_MS);
        }
        if (SpicyPerformance.analyze() || RUNNING.get() || MAIN.hasCallbacks(RECLAIM)) return;
        boolean playing = playing();
        // While playing, RECLAIM itself keeps at least PERIOD_MS between runs. After playback
        // stops in the background, one full reclaim (including code pages) runs.
        if (playing ? changed || lastReclaimAt == 0 || SystemClock.elapsedRealtime() - lastReclaimAt >= PERIOD_MS : !codeDropped) {
            MAIN.postDelayed(RECLAIM, FIRST_DELAY_MS);
        }
    }
}
