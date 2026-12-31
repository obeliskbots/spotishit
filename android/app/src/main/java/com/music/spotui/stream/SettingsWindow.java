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

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import androidx.core.view.WindowCompat;
import com.bumptech.glide.Glide;
import com.music.spotui.lyrics.CoveredTrim;
import com.music.spotui.update.AppNotice;

/**
 * The window of Settings: opaque and as large as the screen, over the window of the activity.
 *
 * <p>Once it has opened, what lies underneath is hidden ({@link #underneath}), so that nothing
 * there draws while it cannot be seen. The decoded images and drawing caches that only the app
 * window used are released too ({@link #trimCovered}).
 */
final class SettingsWindow {
    /**
     * How long after Settings opens what lies underneath is hidden, so the opening animation has
     * finished.
     */
    private static final long COVER_DELAY_MS = 600L;

    /** How long after that its images and drawing caches are released. */
    private static final long TRIM_DELAY_MS = 1500L;

    /** The longest wait for the first frame of the activity window before Settings closes. */
    private static final long CLOSE_LIMIT_MS = 300L;

    private final Context context;

    /** The page that the window shows. */
    private final View root;

    /** The title in the toolbar, over which messages are drawn. */
    private final View title;

    private final Runnable back;

    /** Runs when Settings closes for another screen of the app, to which Back returns. */
    private final Runnable keepPlace;

    private final Runnable coverHost = this::coverHost;
    private final Runnable trimCovered = this::trimCovered;

    private Dialog dialog;

    private boolean closing;

    /**
     * What Settings hides of the activity ({@link #underneath}); null while it is shown. Main
     * thread only.
     */
    private View coveredHost;

    /** Whether the memory of the hidden screen was released during this cover. Main thread only. */
    private boolean trimmed;

    /** True while Settings waits for the activity window's first frame before it closes. */
    private boolean closePending;

    /** The close that runs once the activity window has drawn, while [closePending] is true. */
    private Runnable pendingClose;

    SettingsWindow(
            Context context, View root, View title, Runnable back, Runnable keepPlace) {
        this.context = context;
        this.root = root;
        this.title = title;
        this.back = back;
        this.keepPlace = keepPlace;
    }

    void show() {
        if (dialog != null && dialog.isShowing()) return;
        trimmed = false;
        dialog = new Dialog(context, android.R.style.Theme_Material_NoActionBar) {
            public void onBackPressed() {
                back.run();
            }
        };
        dialog.setOnDismissListener(d -> {
            if (!closing) keepPlace.run();
            uncoverNow();
        });
        dialog.setContentView(root);
        dialog.setCanceledOnTouchOutside(false);
        Window window = dialog.getWindow();
        // The keyboard opens only when the search field is tapped, and resizes the page instead of
        // covering it.
        window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                        | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        WindowCompat.setDecorFitsSystemWindows(window, false);
        window.setStatusBarColor(SettingsKit.BACKGROUND);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        window.setBackgroundDrawable(new ColorDrawable(SettingsKit.BACKGROUND));
        SettingsKit.motion(window);
        dialog.show();
        window.setLayout(-1, -1);
        root.requestApplyInsets();
        AppNotice.useHeader(title);
        scheduleCover();
    }

    /**
     * What Settings hides of the activity. From Android 14 that is its whole window, which then
     * also releases its display buffers. Up to Android 13 the system shows a new window only once
     * every window of the activity has drawn, which a hidden one never does, so a dialog or a
     * message above Settings would stay unseen. There the window stays and only its content is
     * hidden, which stops the drawing just the same.
     */
    private static View underneath(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                ? decor
                : decor.findViewById(android.R.id.content);
    }

    void scheduleCover() {
        root.removeCallbacks(coverHost);
        root.postDelayed(coverHost, COVER_DELAY_MS);
    }

    /**
     * Settings fills the screen with an opaque window, so the activity window underneath cannot be
     * seen. Once Settings has opened, that window is set invisible, which is how Android itself
     * hides the window of a stopped activity: it releases its display buffers (about 40 MB on a
     * 1080x2400 screen) and stops drawing frames. Up to Android 13 only the drawing stops ({@link
     * #underneath}). {@link #dismiss} shows it again before Settings closes.
     */
    private void coverHost() {
        if (dialog == null || !dialog.isShowing() || closing || closePending) return;
        if (!root.isAttachedToWindow() || root.getWidth() == 0) {
            root.postDelayed(coverHost, COVER_DELAY_MS);
            return;
        }
        Activity activity = activity(context);
        if (activity == null || activity.isFinishing() || activity.getWindow() == null) return;
        View host = underneath(activity);
        if (host == null || host.getVisibility() != View.VISIBLE) return;
        host.setVisibility(View.INVISIBLE);
        coveredHost = host;
        if (!trimmed) root.postDelayed(trimCovered, TRIM_DELAY_MS);
    }

    /**
     * Releases memory that only the hidden app window used: the image loader's cache of decoded
     * covers that are not on any screen (covers shown when Settings closes are read back from the
     * disk cache), the drawing caches of the render thread, and then the garbage those leave. It
     * runs once per opening of Settings.
     */
    private void trimCovered() {
        if (coveredHost == null || closing || trimmed) return;
        if (dialog == null || !dialog.isShowing()) return;
        trimmed = true;
        try {
            Glide.get(context).clearMemory();
        } catch (Throwable ignored) {
        }
        try {
            CoveredTrim.release();
        } catch (Throwable ignored) {
        }
        Thread collect = new Thread(() -> Runtime.getRuntime().gc(), "settings-trim");
        collect.setDaemon(true);
        collect.start();
    }

    private static Activity activity(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    /** Shows the activity window again at once, if Settings hid it. */
    private void uncoverNow() {
        root.removeCallbacks(coverHost);
        root.removeCallbacks(trimCovered);
        View host = coveredHost;
        coveredHost = null;
        if (host != null && host.getVisibility() != View.VISIBLE) host.setVisibility(View.VISIBLE);
    }

    /** Closes Settings for good: its place is not kept. */
    void leave() {
        closing = true;
        dismiss();
    }

    /**
     * Closes Settings. When the activity window underneath was hidden, it is shown first and
     * Settings closes once that window has drawn a frame (at most 300 ms later), so no empty frame
     * appears between the two.
     */
    void dismiss() {
        Dialog shown = dialog;
        if (shown == null) return;
        boolean leaving = activityLeaves();
        if (closePending) {
            // Settings already waits for the activity window's next frame. An activity that is
            // going away draws no further frame, so Settings closes now rather than outliving it.
            Runnable pending = pendingClose;
            if (leaving && pending != null) pending.run();
            return;
        }
        View host = coveredHost;
        boolean hidden = host != null && host.getVisibility() != View.VISIBLE;
        uncoverNow();
        Runnable close = closeOnce(shown);
        if (!hidden || leaving || host.getWindowToken() == null || !shown.isShowing()) {
            close.run();
            return;
        }
        closePending = true;
        pendingClose = close;
        if (Build.VERSION.SDK_INT >= 29) {
            host.getViewTreeObserver().registerFrameCommitCallback(close);
        } else {
            // Without a call for the frame that was shown, two frames later it is on screen.
            host.postOnAnimation(() -> host.postOnAnimation(close));
        }
        new Handler(Looper.getMainLooper()).postDelayed(close, CLOSE_LIMIT_MS);
    }

    /** Whether the activity is gone or on its way out, or is about to be created again. */
    private boolean activityLeaves() {
        Activity activity = activity(context);
        return activity == null
                || activity.isFinishing()
                || activity.isDestroyed()
                || activity.isChangingConfigurations();
    }

    /** Closes [shown] the first time it runs; later calls do nothing. */
    private Runnable closeOnce(Dialog shown) {
        boolean[] done = {false};
        return () -> {
            if (done[0]) return;
            done[0] = true;
            closePending = false;
            pendingClose = null;
            try {
                if (shown.isShowing()) shown.dismiss();
            } catch (RuntimeException ignored) {
            }
        };
    }
}
