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

import java.io.File;

/** Provides the host-side fallback status and temporary file cleanup. */
public final class YouTubeFallback {
    private YouTubeFallback() { }

    private static final java.util.Set<String> unavailableTracks =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    static void markUnavailable(String trackId) {
        if (trackId != null) unavailableTracks.add(trackId);
    }

    static boolean unavailable(String trackId) {
        return trackId != null && unavailableTracks.contains(trackId);
    }

    static void wipe(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) child.delete();
        file.delete();
    }
}
