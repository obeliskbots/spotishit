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
import com.music.spotui.ui.screens.QueueSheetState;
import com.music.spotui.update.AppNotice;
import com.music.spotui.update.AppNoticeKind;

/** Confirms additions to the queue. */
public final class PlaybackQueueUi {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private PlaybackQueueUi() { }
    /** Additions not yet announced; several made at once are announced together. */
    private static int unannounced;
    private static final Runnable ANNOUNCE = () -> {
        int count = unannounced; unannounced = 0;
        if (count <= 0) { return; }
        String text = count == 1 ? Lang.t("Added to queue") : Lang.format("Added {} songs to the queue", count);
        AppNotice.show(text, AppNoticeKind.SUCCESS, AppNotice.SHORT_MS, Lang.t("Open"), QueueSheetState.INSTANCE::open);
    };
    /**
     * Confirms an addition to the queue with the app's notice pill, which sits above the Now
     * Playing bar. Its Open button shows the queue. Additions made within a moment of each
     * other (a whole selection) are announced once, with their number.
     */
    public static void added() { added(1); }
    /** Confirms [songs] additions to the queue made in one step; see {@link #added()}. */
    public static void added(int songs) {
        if (Looper.myLooper() != Looper.getMainLooper()) { MAIN.post(() -> added(songs)); return; }
        unannounced += songs;
        MAIN.removeCallbacks(ANNOUNCE); MAIN.postDelayed(ANNOUNCE, 150);
    }
}
