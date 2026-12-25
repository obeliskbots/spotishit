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
package com.music.spotui.orpheon

import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.match.RecordingIdentity
import com.music.spotui.plugin.host.match.RecordingIdentity.Recording
import org.json.JSONObject

/**
 * What a script noted about the recording it answered with.
 *
 * An `audio-source` answer holds an address and no title, so it does not say which recording the
 * address belongs to. Scripts that show a "track info" block keep that in their own storage: under
 * [STORAGE_KEY], by track address, an entry with `matchedTrack` ("artist - title [album]"), the
 * `provider` it came from, `isrcMatched` and the time `at` which it was written.
 */
internal object OrpheonMatchNote {

    const val STORAGE_KEY = "cache.trackinfo"

    /** A script may repeat an answer of the last minute without writing its note again. */
    private const val MAX_AGE_BEFORE_CALL_MS = 60_000L

    /**
     * A catalogue without ISRCs, in which listeners' own versions stand next to the releases and
     * their uploaders type the artist names. Its entries are compared in full, and `isrcMatched`
     * only states that the lengths agree.
     */
    private const val OPEN_CATALOGUE = "NetEase"

    private val MATCHED_TRACK = Regex("(.+?) - (.+?)(?: \\[(.*)])?")

    /**
     * Why the recording in [note] is not [track], or null when nothing says so. [calledAtMs] is
     * when the script was asked; a note from an earlier answer says nothing about this one.
     */
    fun mismatch(track: TrackDescriptor, note: JSONObject?, calledAtMs: Long): String? {
        if (note == null || note.optLong("at") < calledAtMs - MAX_AGE_BEFORE_CALL_MS) return null
        val (artist, title, album) = MATCHED_TRACK.matchEntire(note.optString("matchedTrack"))?.destructured ?: return null
        val openCatalogue = note.optString("provider").startsWith(OPEN_CATALOGUE, ignoreCase = true)
        if (!openCatalogue && note.optBoolean("isrcMatched")) return null
        return RecordingIdentity.mismatch(
            wanted = Recording(track.title, track.artists),
            found = Recording(title, listOf(artist), album = album),
            complete = openCatalogue,
        )
    }
}
