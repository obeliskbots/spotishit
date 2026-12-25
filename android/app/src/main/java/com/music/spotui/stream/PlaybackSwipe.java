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

import android.content.Context;

/**
 * The diagnostics entry of the swipe that adds a song row to the queue. The gesture itself is in
 * {@code com.music.spotui.ui.components.QueueSwipe}.
 */
public final class PlaybackSwipe {
    private PlaybackSwipe() { }

    /** Records that a swipe added a song to the queue. */
    public static void accepted() {
        report("accepted: physical right; icon on left");
    }

    private static void report(String value) {
        try {
            Context context = PlaybackAccounts.context();
            if (context != null) {
                ProtectedDiagnostics.recordQueueSwipe(context, value);
            }
        } catch (Throwable ignored) {
        }
    }
}
