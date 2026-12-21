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

/**
 * Answers whether the protected playback path owns, or is preparing, the current playback.
 *
 * <p>Earlier builds also asked the former native streamer's per-query session table, through
 * reflection, on every call. That table ({@code NbStream.BY_QUERY}) is never filled in this build,
 * because streaming sessions are tracked by {@link NativePrefetch}, so the lookup always reported
 * no session. The lookup ran on every playback position and state query on the main thread
 * (about 8 percent of the main thread's processor time on Home during playback, measured on a
 * Pixel 7a) and was removed.
 */
public final class ProtectedOwnership {
    private ProtectedOwnership() {
    }

    public static boolean nativeOwns() {
        return ProtectedSpotify.owns();
    }

    public static boolean preparing() {
        return ProtectedSpotify.preparing();
    }
}
