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
import androidx.compose.runtime.MutableIntState;
import androidx.compose.runtime.SnapshotIntStateKt;

public final class PlaybackOfflineSignal {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Raised when connectivity or pinned artwork changes. */
    private static final MutableIntState VERSION = SnapshotIntStateKt.mutableIntStateOf(0);
    private static boolean posted;
    private PlaybackOfflineSignal() { }
    /** Reads the Compose snapshot state so composables recompose when connectivity or pinned artwork changes. */
    public static int currentVersion() { return VERSION.getIntValue(); }
    static void read() { VERSION.getIntValue(); }
    static synchronized void changed() {
        if (posted) { return; }
        posted = true;
        MAIN.post(() -> {
            synchronized (PlaybackOfflineSignal.class) { posted = false; }
            raise();
            PlaybackArtwork.refreshViews();
        });
    }
    private static void raise() { VERSION.setIntValue(VERSION.getIntValue() + 1); }
    /**
     * Updates Compose observers on the current frame when already on the main thread, so video
     * visibility and cover hiding change together without a one-frame overlap.
     */
    static void changedImmediate() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            changed();
            return;
        }
        raise();
    }
}
