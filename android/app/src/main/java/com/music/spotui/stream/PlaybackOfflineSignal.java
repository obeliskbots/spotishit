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

import android.os.Handler;
import android.os.Looper;

public final class PlaybackOfflineSignal {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Object state;
    private static int version;
    private static boolean posted;
    private PlaybackOfflineSignal() { }
    /** Reads the Compose snapshot state so composables recompose when connectivity or pinned artwork changes. */
    public static int currentVersion() {
        read();
        synchronized (PlaybackOfflineSignal.class) {
            return version;
        }
    }
    static void read() {
        try {
            if (state == null) { state = PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "mutableStateOf", version, PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "structuralEqualityPolicy")); }
            PlaybackReflect.value(state);
        } catch (Throwable ignored) { }
    }
    static synchronized void changed() {
        if (posted) { return; }
        posted = true;
        MAIN.post(() -> {
            synchronized (PlaybackOfflineSignal.class) { posted = false; version++; }
            try { if (state != null) { PlaybackReflect.call(state, "setValue", version); } } catch (Throwable ignored) { }
            PlaybackArtwork.refreshViews();
        });
    }
    /**
     * Updates Compose observers on the current frame when already on the main thread, so video
     * visibility and cover hiding change together without a one-frame overlap.
     */
    static void changedImmediate() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            changed();
            return;
        }
        int next;
        synchronized (PlaybackOfflineSignal.class) {
            version++;
            next = version;
        }
        try {
            if (state != null) {
                PlaybackReflect.call(state, "setValue", next);
            }
        } catch (Throwable ignored) { }
    }
}
