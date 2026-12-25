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
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import com.bumptech.glide.Glide;
import com.bumptech.glide.MemoryCategory;
import com.bumptech.glide.RequestManager;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.net.RadioUse;
import com.music.spotui.stream.CrossfadeStart;
import com.music.spotui.stream.LookUi;
import com.music.spotui.ui.StartedScreens;
import com.music.spotui.ui.screens.HomeFacets;
import java.lang.ref.WeakReference;

/**
 * Knows whether the listener can see the app, tells the parts that rest while it is hidden or the
 * display is off, and then releases artwork, lyrics and the drawing caches of the hidden screen.
 */
public final class SpicyPerformance implements ComponentCallbacks2 {
    private static final String LOG_TAG = "SpicyMemory";

    /** How long the app is hidden before its caches are released. */
    private static final long TRIM_MS = 3000;

    /**
     * Runs one renderer pass a while after the app is hidden. By then the hidden screen has
     * released its video, lyric and artwork surfaces, and the pass lets the graphics renderer
     * return the GPU memory they used. On a Pixel 7a playing in the background, such a pass about
     * 50 s after hiding released about 18 MB of GPU memory.
     */
    private static final long LATE_TRIM_MS = 15_000;

    /** When the artwork requests are started a second time after the app is shown. */
    private static final long ARTWORK_RETRY_MS = 400;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable TRIM = SpicyPerformance::trimHidden;
    private static final Runnable LATE_TRIM = SpicyPerformance::trimRenderer;
    private static final Runnable ARTWORK_RETRY = SpicyPerformance::retryArtwork;

    private static volatile boolean visible;
    private static volatile boolean interactive = true;
    private static boolean registered;
    private static PowerManager power;
    private static Context application;

    /** The activity shown last, whose artwork requests rest while it is hidden. */
    private static WeakReference<Activity> activity = new WeakReference<>(null);

    /** The request manager that {@link #pauseArtwork} paused. */
    private static WeakReference<RequestManager> pausedManager = new WeakReference<>(null);

    private SpicyPerformance() {}

    /** Notes the activity of {@code context}; the first call also starts following the display and memory pressure. */
    public static synchronized void attach(Context context) {
        Activity screen = activityOf(context);
        if (screen != null) activity = new WeakReference<>(screen);
        Context app = context.getApplicationContext();
        application = app;
        BackgroundMemory.attach(app);
        SpicyArt.attach(app);
        SpicyIdle.attach();
        if (registered) return;
        registered = true;
        // Other screens of the app in front keep it counted as in use (see StartedScreens).
        if (app instanceof Application) StartedScreens.register((Application) app);
        power = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        interactive = displayIsOn();
        followDisplay(app);
        useSmallerArtworkMemory(app);
        app.registerComponentCallbacks(new SpicyPerformance());
    }

    private static Activity activityOf(Context context) {
        Context current = context;
        while (current instanceof ContextWrapper && !(current instanceof Activity)) {
            current = ((ContextWrapper) current).getBaseContext();
        }
        return current instanceof Activity ? (Activity) current : null;
    }

    private static boolean displayIsOn() {
        return power == null || power.isInteractive();
    }

    private static void followDisplay(Context app) {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                displayChanged(Intent.ACTION_SCREEN_ON.equals(intent.getAction()));
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            app.registerReceiver(receiver, filter);
        }
    }

    private static void useSmallerArtworkMemory(Context app) {
        try {
            Glide.get(app).setMemoryCategory(MemoryCategory.LOW);
            Log.i(LOG_TAG, "Native artwork memory cache and bitmap pool use half their default budget");
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Artwork cache adjustment unavailable", error);
        }
    }

    private static void displayChanged(boolean on) {
        interactive = on;
        MiniPlayerDelay.changed();
        ResourceWeb.visibility(analyze());
        tellPlayerAndLyrics();
        if (!on) {
            trimLater();
            return;
        }
        BackgroundMemory.screenOn();
        CrossfadeStart.watch();
        if (analyze()) {
            BackgroundMemory.cancel();
            restoreArtwork();
        }
    }

    /** Called when the app comes to the front or leaves it. */
    public static void foreground(boolean shown) {
        if (!shown && StartedScreens.deferHide()) return;
        if (shown) {
            StartedScreens.shownAgain();
            interactive = displayIsOn();
        }
        visible = shown;
        MiniPlayerDelay.changed();
        SpicyIdle.foreground(shown);
        ResourceWeb.visibility(shown);
        BackgroundMemory.visible(shown);
        tellPlayerAndLyrics();
        if (!shown) {
            trimLater();
            return;
        }
        BackgroundMemory.cancel();
        restoreArtwork();
        ResourceMedia.resume();
        CrossfadeStart.watch();
    }

    /** Has the parts that depend on both the app and the display look again. A trim that waits is called off. */
    private static void tellPlayerAndLyrics() {
        SongPlayer.refreshAudioOffload();
        RadioUse.visibilityChanged();
        SpicyLyrics.onScreenStateChanged();
        SpicyBackdrop.onScreenStateChanged();
        MAIN.removeCallbacks(TRIM);
        MAIN.removeCallbacks(LATE_TRIM);
    }

    private static void trimLater() {
        MAIN.postDelayed(TRIM, TRIM_MS);
        MAIN.postDelayed(LATE_TRIM, LATE_TRIM_MS);
        BackgroundMemory.schedule();
    }

    /**
     * Releases artwork and lyrics of the hidden screen. The shared artwork memory cache is emptied
     * too, on every phone. Covers on the screen that was left open stay with that screen and are not
     * affected; covers of other screens are read back from the image disk cache when they are shown
     * again, and screens remember which covers they showed before (ArtworkSeen), so they appear
     * without a loading placeholder. Keeping the cache filled in the background held up to about
     * 15 MB of decoded images that the listener could not see.
     *
     * <p>The Home filter rows (HomeFacets) are left in memory here: they are a few kilobytes of text,
     * and keeping them lets a filter chip open at once on return. They are dropped on memory pressure
     * (see {@link #onTrimMemory}).
     */
    private static void trimHidden() {
        if (analyze()) return;
        artwork(true);
        SpicyArt.trim();
        SpicyData.trim();
        LookUi.trimMemory();
        try {
            Glide.get(application).clearMemory();
            Log.i(LOG_TAG, "Background artwork pools and unused lyric caches released");
        } catch (Throwable ignored) {
        }
    }

    private static void trimRenderer() {
        if (analyze()) return;
        RendererTrim.start("Hidden screen renderer caches released");
    }

    /** Pauses the artwork requests of the hidden activity, or starts them again. */
    public static void artwork(boolean paused) {
        if (paused) pauseArtwork();
        else resumeArtwork();
    }

    private static void pauseArtwork() {
        if (analyze()) return;
        Activity host = liveActivity();
        if (host == null) return;
        try {
            RequestManager manager = Glide.with(host);
            // Glide gives an activity that is not a FragmentActivity the application request
            // manager, which also loads the lock screen and notification cover and the widget
            // artwork. Pausing it would hold those loads until the app is opened again, so only a
            // manager owned by the activity is paused.
            if (manager == Glide.with(host.getApplicationContext())) {
                Log.i(LOG_TAG, "Artwork requests kept running: the activity uses the application request manager");
                return;
            }
            manager.pauseAllRequestsRecursive();
            pausedManager = new WeakReference<>(manager);
            Log.i(LOG_TAG, "Hidden activity artwork requests released: " + manager);
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Activity artwork lifecycle unavailable", error);
        }
    }

    private static void resumeArtwork() {
        RequestManager paused = pausedManager.get();
        pausedManager = new WeakReference<>(null);
        if (paused != null) resume(paused);
        Activity host = liveActivity();
        if (host == null) return;
        try {
            resume(Glide.with(host));
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Activity artwork lifecycle unavailable", error);
        }
    }

    private static void resume(RequestManager manager) {
        try {
            manager.resumeRequestsRecursive();
        } catch (Throwable error) {
            Log.w(LOG_TAG, "Activity artwork resume unavailable", error);
        }
    }

    private static Activity liveActivity() {
        Activity host = activity.get();
        return host == null || host.isDestroyed() || host.isFinishing() ? null : host;
    }

    private static void restoreArtwork() {
        MAIN.removeCallbacks(ARTWORK_RETRY);
        artwork(false);
        MAIN.postDelayed(ARTWORK_RETRY, ARTWORK_RETRY_MS);
    }

    private static void retryArtwork() {
        if (analyze()) artwork(false);
    }

    /** Whether the listener can see the app: it is in front and the display is on. */
    public static boolean analyze() {
        return visible && interactive;
    }

    /** Whether the app was last reported in front, whatever the screen state. */
    public static boolean inFront() {
        return visible;
    }

    public static boolean screenInteractive() {
        return interactive;
    }

    /**
     * Releases caches when the system reports memory pressure. Every level from RUNNING_LOW up
     * includes UI_HIDDEN (20), which arrives each time the app goes to the background, so the Home
     * filter rows are dropped only on real pressure: RUNNING_LOW and RUNNING_CRITICAL while in
     * front, and MODERATE or higher while in the background.
     */
    @Override
    public void onTrimMemory(int level) {
        if (level < TRIM_MEMORY_RUNNING_LOW) return;
        trimCaches(level < TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_MODERATE);
    }

    @Override
    public void onLowMemory() {
        trimCaches(true);
    }

    private static void trimCaches(boolean homeRowsToo) {
        SpicyArt.trim();
        SpicyData.trim();
        if (homeRowsToo) HomeFacets.trim();
        LookUi.trimMemory();
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {}
}
