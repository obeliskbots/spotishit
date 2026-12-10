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

/** Provides optional playback synchronization entry points. */
public final class PlaybackSync {
    private PlaybackSync() { }

    public static boolean routeFirst(Context context) {
        return ProviderBridge.current().available("playback-sync", context);
    }

    public static void start(Context context) { ProviderBridge.current().syncStarted(context); }
}
