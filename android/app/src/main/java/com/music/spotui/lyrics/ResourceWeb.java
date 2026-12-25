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

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;
import android.webkit.WebView;
import android.webkit.WebViewRenderProcess;
import com.music.spotui.ui.components.Haptics;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.LongSupplier;

/**
 * Ends the system WebView's renderer process once the app has no WebView left. The system would
 * keep the empty process, and its memory, for as long as the app runs.
 *
 * Also gives back the WebView's code. A page that opens reads most of it once into the app's own
 * process, 40 to 60 MB, and uses little of it afterwards. A settled screen returns it with all other
 * code, but a listener who moves on from page to page never lets one settle.
 */
public final class ResourceWeb {
    private static final String LOG_TAG = "SpicyMemory";

    /** How long a renderer waits for the next WebView. */
    private static final long RELEASE_DELAY_MS = 8000;

    /** How long after a WebView opened or closed the code is given back; a page has loaded by then. */
    private static final long CODE_DELAY_MS = 10_000;

    /** How long that waits while a song starts or changes. */
    private static final long CODE_RETRY_MS = 2000;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();

    /**
     * The WebViews of the lyrics, and those of other parts of the app. Guarded by {@link #LOCK}.
     */
    private static final WeakHashMap<WebView, Boolean> OWNED = new WeakHashMap<>();

    private static final WeakHashMap<WebView, Boolean> FOREIGN = new WeakHashMap<>();

    /** The processes that drew them. Guarded by {@link #LOCK}. */
    private static final Set<WebViewRenderProcess> RENDERERS = new HashSet<>();

    private static final Runnable RELEASE = ResourceWeb::endUnusedRenderers;
    private static final Runnable RELEASE_CODE = ResourceWeb::releaseCode;

    /** Whether a hidden app left the code to the reclaim of its whole memory. Main thread. */
    private static boolean codeLeft;

    /** Gives back the code and returns its size in KiB; tests put in their own. */
    static LongSupplier codeRelease = () -> NativeMemory.dropClean(NativeMemory.WEB_ENGINE);

    /** Whether the app has no WebView. */
    public static boolean unused() {
        synchronized (LOCK) {
            return OWNED.isEmpty() && FOREIGN.isEmpty();
        }
    }

    /** Counts a WebView of the lyrics until {@link #released}. */
    public static void created(WebView view) {
        synchronized (LOCK) {
            OWNED.put(view, Boolean.TRUE);
        }
        Haptics.follow(view);
        MAIN.removeCallbacks(RELEASE);
        releaseCodeLater();
    }

    /** Counts a WebView of another part of the app until {@link #released}. */
    public static void foreign(WebView view) {
        synchronized (LOCK) {
            FOREIGN.put(view, Boolean.TRUE);
        }
        Haptics.follow(view);
        MAIN.removeCallbacks(RELEASE);
        releaseCodeLater();
    }

    /** Remembers the process that draws {@code view}; before the first page there may be none. */
    public static void ready(WebView view) {
        if (Build.VERSION.SDK_INT < 29) return;
        try {
            WebViewRenderProcess process = view.getWebViewRenderProcess();
            if (process != null) {
                synchronized (LOCK) {
                    RENDERERS.add(process);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** Called before {@code view} is destroyed. */
    public static void released(WebView view) {
        ready(view);
        synchronized (LOCK) {
            OWNED.remove(view);
            FOREIGN.remove(view);
        }
        scheduleRelease();
        releaseCodeLater();
    }

    /** Called when the app is shown or hidden. */
    public static void visibility(boolean visible) {
        if (!visible) {
            scheduleRelease();
        } else if (codeLeft) {
            releaseCodeLater();
        }
    }

    private static void scheduleRelease() {
        synchronized (LOCK) {
            if (!OWNED.isEmpty() || !FOREIGN.isEmpty() || RENDERERS.isEmpty()) return;
        }
        MAIN.removeCallbacks(RELEASE);
        MAIN.postDelayed(RELEASE, RELEASE_DELAY_MS);
    }

    /** Renderers are kept from Android 10 on only. */
    @SuppressLint("NewApi")
    private static void endUnusedRenderers() {
        Set<WebViewRenderProcess> processes;
        synchronized (LOCK) {
            if (!OWNED.isEmpty() || !FOREIGN.isEmpty() || RENDERERS.isEmpty()) return;
            processes = new HashSet<>(RENDERERS);
            RENDERERS.clear();
        }
        for (WebViewRenderProcess process : processes) {
            try {
                if (process.terminate()) {
                    Log.i(LOG_TAG, "Unused Chromium renderer released; no live WebView remains");
                }
            } catch (Throwable error) {
                Log.w(
                        LOG_TAG,
                        "Unused renderer release unavailable: " + error.getClass().getSimpleName());
            }
        }
        // Only schedule background memory reclaim while the app is actually hidden or the screen is
        // off.
        if (!processes.isEmpty() && !SpicyPerformance.analyze()) BackgroundMemory.schedule();
    }

    private static void releaseCodeLater() {
        MAIN.removeCallbacks(RELEASE_CODE);
        MAIN.postDelayed(RELEASE_CODE, CODE_DELAY_MS);
    }

    /**
     * Gives the code back on a thread of its own. The pages stay in the system's page cache, so what
     * an open page uses, or the next one, comes back without reading storage.
     */
    private static void releaseCode() {
        codeLeft = !SpicyPerformance.analyze();
        if (codeLeft) return;
        if (BackgroundMemory.playbackBusy() != null) {
            MAIN.postDelayed(RELEASE_CODE, CODE_RETRY_MS);
            return;
        }
        Thread worker = new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                Log.i(LOG_TAG, "WebView code released KiB=" + codeRelease.getAsLong());
            } catch (Throwable error) {
                Log.w(LOG_TAG, "WebView code release unavailable", error);
            }
        }, "Spotishit-web-memory");
        worker.setDaemon(true);
        worker.start();
    }
}
