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
import com.music.spotui.update.NetworkNotice;

/** Framework component for playback offline network. */
public final class PlaybackOfflineNetwork {
    private static volatile Context app;
    private static boolean installed;
    private PlaybackOfflineNetwork() { }
    public static synchronized void install(Context context) {
        if (installed || context == null || PlaybackProfile.secondaryProcess()) { return; }
        app = context.getApplicationContext();
        NetworkNotice.addConnectivityListener(() -> {
            PlaybackOfflineSignal.changed();
            if (!offline()) PlaybackVideo.networkChanged();
        });
        installed = true;
    }
    public static boolean offline() {
        return com.music.spotui.net.DataMode.offlineNow() || (app != null && NetworkNotice.isOffline(app));
    }
}
