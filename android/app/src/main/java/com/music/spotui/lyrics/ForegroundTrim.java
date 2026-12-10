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
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import java.lang.ref.WeakReference;

/** Framework component for foreground trim. */
public final class ForegroundTrim implements Application.ActivityLifecycleCallbacks {
    private static final long QUIET_MS = 5000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ForegroundTrim INSTANCE = new ForegroundTrim();
    private static boolean installed;
    private static boolean lowEnd;
    private static WeakReference<View> decor = new WeakReference<View>(null);
    private static long lastInteraction;
    private static boolean trimmed = true;
    private static final Runnable CHECK = new Runnable() {
        public void run() {
            View view = decor.get();
            if (view == null || !view.isAttachedToWindow()) return;
            long now = SystemClock.uptimeMillis();
            if (!trimmed && SpicyPerformance.analyze() && now - lastInteraction >= QUIET_MS) {
                trimmed = true;
                Log.i("SpicyMemory", "Idle screen renderer caches released " + RendererTrim.release());
            }
        }
    };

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
        // The synchronous render requests can block the main thread for several frames.
        if (lowEnd) return;
        lastInteraction = SystemClock.uptimeMillis();
        trimmed = false;
        MAIN.removeCallbacks(CHECK);
        MAIN.postDelayed(CHECK, QUIET_MS);
    }

    public void onActivityResumed(Activity activity) {
        View view = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (view == null) return;
        decor = new WeakReference<View>(view);
        interacted();
    }

    public void onActivityPaused(Activity activity) {
        MAIN.removeCallbacks(CHECK);
    }

    public void onActivityDestroyed(Activity activity) {
        View view = decor.get();
        if (view != null && activity.getWindow() != null && activity.getWindow().peekDecorView() == view) {
            decor.clear();
            MAIN.removeCallbacks(CHECK);
        }
    }

    public void onActivityCreated(Activity activity, Bundle state) {}

    public void onActivityStarted(Activity activity) {}

    public void onActivityStopped(Activity activity) {}

    public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
}
