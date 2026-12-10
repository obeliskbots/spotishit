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

package com.music.spotui.recording.nb;

/**
 * Holds the download cancellation counter that the built-in Direct save reads by name. The
 * NoteBurner downloader is not part of this build, so this class contains only the counter. The
 * counter is incremented when queued downloads are cancelled; no cancellation source exists in this
 * build, so it remains zero.
 */
public final class NbDownload {
    /** The current download cancellation epoch. Read by reflection from the built-in Direct save. */
    public static volatile long cancelEpoch = 0L;

    private NbDownload() { }
}
