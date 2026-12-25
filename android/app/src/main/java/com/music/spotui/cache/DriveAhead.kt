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
package com.music.spotui.cache

import android.content.Context
import com.music.spotui.drive.DriveCopy
import com.music.spotui.drive.DriveStreams

/** Keeps songs on the phone from their copies in Google Drive, so no source is asked for them. */
internal class DriveAhead(private val listener: ListenerTurn) {

    /** Keeps the first [bytes] of [copy], or [WHOLE_SONG]. False when Drive did not give them. */
    fun keep(context: Context, job: PrefetchJob, copy: DriveCopy, bytes: Long): Boolean {
        // Like other work ahead of time, it ends when the listener starts another song.
        val kept = DriveStreams.keepAhead(context, copy, bytes) { listener.startsAnother(job) }
        if (kept) job.log("from Drive")
        return kept
    }

    /** The same from the copy that Drive holds of the source of [route], when there is one. */
    fun keep(context: Context, job: PrefetchJob, route: PrefetchRoute, bytes: Long): Boolean {
        val copy = DriveStreams.find(context, job.trackId, route.providerId, route.tier) ?: return false
        return keep(context, job, copy, bytes)
    }
}
