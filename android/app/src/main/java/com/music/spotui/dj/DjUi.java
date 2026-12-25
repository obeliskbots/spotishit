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

package com.music.spotui.dj;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.util.Log;
import androidx.compose.runtime.MutableFloatState;
import androidx.compose.runtime.PrimitiveSnapshotStateKt;
import androidx.compose.ui.Modifier;
import androidx.navigation.NavController;
import com.music.spotui.AppContext;
import com.music.spotui.data.entity.LibraryEntry;

/** Framework component for dj ui. */
public final class DjUi {
    static final String LIBRARY_ID = "spotishit-dj";

    private DjUi() {
    }

    /** Returns the DJ entry for Library surfaces when the application is ready. */
    public static LibraryEntry libraryEntry() {
        try {
            Context context = AppContext.get();
            if (context == null) {
                return null;
            }
            DjEngine engine = DjEngine.peek();
            String subtitle = engine != null && engine.active ? "Live • " + engine.liveLabel() : "Pinned • Your AI DJ, built from your listening";
            return new LibraryEntry(LIBRARY_ID, "DJ", subtitle, DjArt.coverFile(context), true, "Spotishit");
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "library DJ entry failed " + error);
            return null;
        }
    }

    /** Opens the DJ when [entry] is its row in the Library. Returns whether it was. */
    @SuppressLint("RestrictedApi")
    public static boolean libraryOpen(LibraryEntry entry, NavController nav) {
        if (!LIBRARY_ID.equals(entry.getSpotifyId())) {
            return false;
        }
        open(nav.getContext());
        return true;
    }

    /** How far Now Playing has moved to the DJ's red, from 0 to 1. */
    private static final MutableFloatState tintState = PrimitiveSnapshotStateKt.mutableFloatStateOf(0f);
    private static android.animation.ValueAnimator tintAnimator;

    /** The packed [color] moved towards the DJ's red while the DJ speaks. */
    public static long tint(long color) {
        float p = tintState.getFloatValue();
        if (p <= 0.002f || (color & 0x3fL) != 0) {
            return color;
        }
        int argb = (int) (color >>> 32);
        int target = 0xffb3142a;
        float k = Math.min(1f, p) * 0.88f;
        int r = (int) (((argb >> 16) & 0xff) * (1 - k) + ((target >> 16) & 0xff) * k);
        int g = (int) (((argb >> 8) & 0xff) * (1 - k) + ((target >> 8) & 0xff) * k);
        int b = (int) ((argb & 0xff) * (1 - k) + (target & 0xff) * k);
        int mixed = 0xff000000 | (r << 16) | (g << 8) | b;
        return ((long) mixed) << 32;
    }

    static void tintTo(final boolean on) {
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        main.post(() -> {
            if (tintAnimator != null) {
                tintAnimator.cancel();
            }
            android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofFloat(tintState.getFloatValue(), on ? 1f : 0f);
            animator.setDuration(on ? 650 : 1400);
            animator.setInterpolator(new android.view.animation.DecelerateInterpolator(on ? 1.6f : 1.2f));
            animator.addUpdateListener(a -> tintState.setFloatValue((Float) a.getAnimatedValue()));
            tintAnimator = animator;
            animator.start();
        });
    }

    /** The packed [color] of the mini player, replaced by the vibe's or the DJ's own while the DJ plays. */
    public static long miniTint(long color) {
        if (!DjMini.readLive()) {
            return color;
        }
        int[] colors = DjMini.vibe;
        int tint = 0xff8e1020;
        if (colors != null && colors.length > 0) {
            // The vibe's first colour at about half brightness, like the plain DJ red.
            int c = colors[0];
            int r = ((c >> 16) & 0xff) * 55 / 100;
            int g = ((c >> 8) & 0xff) * 55 / 100;
            int b = (c & 0xff) * 55 / 100;
            tint = 0xff000000 | (r << 16) | (g << 8) | b;
        }
        return ((long) tint) << 32;
    }

    /**
     * Sets the colours of the current vibe for the AI DJ's mini player border, tint and badge, or
     * null for the DJ's own red. Called by the mini player whenever the vibe changes.
     */
    public static void setMiniVibe(int[] colors) {
        DjMini.vibe = colors;
    }

    /** [modifier] with the DJ's live border around the mini player. */
    public static Modifier miniOuter(Modifier modifier) {
        Context context = AppContext.get();
        return context == null ? modifier : DjMini.border(modifier, context);
    }

    /** [modifier] with the DJ's sign in the corner of the mini player's cover. */
    public static Modifier miniBadge(Modifier modifier) {
        Context context = AppContext.get();
        return context == null ? modifier : DjMini.wrap(modifier, DjMini::badge, context, true);
    }

    static Activity activity(Context context) {
        Context c = context;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) {
                return (Activity) c;
            }
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    public static void open(Context context) {
        Activity activity = activity(context);
        if (activity == null || activity.isFinishing()) {
            return;
        }
        try {
            DjHome.show(activity);
        } catch (Throwable error) {
            Log.w(DjSource.TAG, "DJ screen failed", error);
        }
    }
}
