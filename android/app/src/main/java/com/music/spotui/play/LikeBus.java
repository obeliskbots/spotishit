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

package com.music.spotui.play;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Framework component for like bus. */
public final class LikeBus {
    private static final String TAG = "LikeBus";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Object[]> STATES = new ArrayList<Object[]>();
    private static final ThreadLocal<Object[]> PENDING = new ThreadLocal<Object[]>();
    private static volatile Object service;

    private LikeBus() {
    }

    public static void attach(Object value) {
        service = value;
    }

    static Object service() {
        return service;
    }

    public static boolean expect(Context context, String id) {
        boolean liked = context.getSharedPreferences("LikedSongs", 0).contains(id);
        PENDING.set(new Object[] {id, Long.valueOf(System.currentTimeMillis())});
        return liked;
    }

    public static void bind(Object state) {
        Object[] pending = PENDING.get();
        PENDING.remove();
        if (pending == null || state == null) {
            return;
        }
        if (System.currentTimeMillis() - ((Long) pending[1]).longValue() > 250) {
            return;
        }
        synchronized (STATES) {
            Iterator<Object[]> it = STATES.iterator();
            while (it.hasNext()) {
                if (((WeakReference<?>) it.next()[0]).get() == null) {
                    it.remove();
                }
            }
            STATES.add(new Object[] {new WeakReference<Object>(state), pending[0]});
        }
    }

    public static void changed(Context context, String id, boolean liked) {
        List<Object> targets = new ArrayList<Object>();
        synchronized (STATES) {
            for (Object[] entry : STATES) {
                Object state = ((WeakReference<?>) entry[0]).get();
                if (state != null && id.equals(entry[1])) {
                    targets.add(state);
                }
            }
        }
        for (Object state : targets) {
            Refl.setState(state, Boolean.valueOf(liked));
        }
        try {
            Object current = LocalShuffle.state();
            if (current != null && String.valueOf(LocalShuffle.songId(current)).equals(id)) {
                Refl.setState(Refl.call(current, "getLikeState"), Boolean.valueOf(liked));
            }
        } catch (Throwable error) {
            Log.w(TAG, "like state failed: " + error);
        }
        refreshNotification();
        SearchOverlay.likesChanged();
    }

    public static void refreshNotification() {
        final Object target = service;
        if (target == null) {
            return;
        }
        MAIN.post(new Runnable() {
            public void run() {
                try {
                    Refl.call(target, "refreshSystemMediaButtons");
                } catch (Throwable error) {
                    Log.w(TAG, "refresh failed: " + error);
                }
            }
        });
    }

    public static boolean usable(String trackId) {
        return trackId != null && trackId.length() == 22;
    }

    public static void failed(final String message) {
        final Context context = Refl.app();
        if (context == null) {
            return;
        }
        MAIN.post(new Runnable() {
            public void run() {
                com.music.spotui.stream.Lang.toast(context, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    public static void playlistToggle(String playlistId, String trackId, boolean removing) {
        Log.i(TAG, (removing ? "remove " : "add ") + trackId + " playlist=" + playlistId);
        if (!usable(trackId)) {
            failed("This track cannot be saved to a playlist");
        }
    }
}
