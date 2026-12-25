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
import android.app.Application;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;

/**
 * Frees the drawing caches of the render thread when nobody has touched the app for a moment. Every
 * page leaves text sizes and drawing surfaces in them that the next page seldom uses, and Android
 * keeps those for as long as a window of the app is visible. What the next frame needs is made again
 * without a longer frame.
 */
public final class ForegroundTrim implements Application.ActivityLifecycleCallbacks {
    private static final long QUIET_MS = 3000L;

    /** The first pass waits this long after the app came to the front, which is busy itself. */
    private static final long START_MS = 10_000L;

    /** After this time without a touch the listener reads or listens, and is not between two touches. */
    private static final long SETTLED_MS = 12_000L;

    /**
     * A pass holds up the render thread for 10 to 20 ms on a slow phone. Between two touches it runs
     * there only when live native memory has grown by this much since the last one.
     */
    private static final long GROWN_BYTES = 4L << 20;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ForegroundTrim INSTANCE = new ForegroundTrim();
    private static boolean installed;
    private static boolean lowEnd;
    private static WeakReference<View> decor = new WeakReference<View>(null);
    private static volatile long lastInteraction;

    /** Whether {@link #CHECK} is scheduled. Main thread only. */
    private static boolean waiting;

    /** Live native memory after the last pass, in bytes. */
    private static volatile long keptBytes;

    private static final Runnable CHECK = ForegroundTrim::check;

    private ForegroundTrim() {}

    static synchronized void install(Application application) {
        if (installed || application == null) return;
        lowEnd = com.music.spotui.cache.BackgroundBudget.lowEndDevice(application);
        installed = true;
        application.registerActivityLifecycleCallbacks(INSTANCE);
    }

    public static void started(Activity activity) {
        if (activity == null) return;
        install(activity.getApplication());
        INSTANCE.onActivityResumed(activity);
    }

    public static void interacted() {
        lastInteraction = SystemClock.uptimeMillis();
        if (!waiting) checkIn(QUIET_MS);
    }

    private static void checkIn(long delayMs) {
        waiting = true;
        MAIN.postDelayed(CHECK, delayMs);
    }

    private static void stopWaiting() {
        waiting = false;
        MAIN.removeCallbacks(CHECK);
    }

    private static void check() {
        waiting = false;
        View view = decor.get();
        if (view == null || !view.isAttachedToWindow() || !SpicyPerformance.analyze()) return;
        long quiet = SystemClock.uptimeMillis() - lastInteraction;
        if (quiet < QUIET_MS) {
            checkIn(QUIET_MS - quiet);
        } else if (!lowEnd || quiet >= SETTLED_MS || Debug.getNativeHeapAllocatedSize() - keptBytes >= GROWN_BYTES) {
            RendererTrim.startShown(() -> keptBytes = Debug.getNativeHeapAllocatedSize());
        } else {
            checkIn(SETTLED_MS - quiet);
        }
    }

    /**
     * The {@link SystemClock#uptimeMillis()} time of the last touch on an app window or of the
     * last activity resume, or 0 before the first. The idle allocator purge
     * ({@link com.music.spotui.ui.IdleCollect}) waits for a quiet interval after it.
     */
    public static long lastInteractionAt() {
        return lastInteraction;
    }

    public void onActivityResumed(Activity activity) {
        View view = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (view == null) return;
        decor = new WeakReference<View>(view);
        lastInteraction = SystemClock.uptimeMillis();
        stopWaiting();
        checkIn(START_MS);
    }

    public void onActivityPaused(Activity activity) {
        stopWaiting();
    }

    public void onActivityDestroyed(Activity activity) {
        View view = decor.get();
        if (view != null && activity.getWindow() != null && activity.getWindow().peekDecorView() == view) {
            decor.clear();
            stopWaiting();
        }
    }

    public void onActivityCreated(Activity activity, Bundle state) {}

    public void onActivityStarted(Activity activity) {}

    public void onActivityStopped(Activity activity) {}

    public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
}
