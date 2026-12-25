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
package com.music.spotui.stream

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import java.io.File

/** Writes what a saved download carries (the song's details, its cover and its lyrics) into a copy of it. */
internal object TaggedCopy {
    /** The copy, and the cover as a JPEG picture when it is known. */
    class Result(val file: File, val cover: ByteArray?)

    /**
     * Makes the copy of [source], whose name has to end with its kind of file. The result is [source]
     * itself when nothing could be written. Both files belong to the caller. Blocking.
     */
    fun of(context: Context, song: SongsModel, source: File): Result {
        PlaybackArtwork.install(context)
        // Covers are kept for the songs saved on the phone; one that was fetched for this copy goes again.
        val keepsCover = PlaybackArtwork.existingArtwork(song.coverUri) != null
        val copy = LyricsEmbed.prepare(context, song, source, null, true).file
        val cover = PlaybackArtwork.existingArtwork(song.coverUri)
        val picture = cover?.let { runCatching { it.readBytes() }.getOrNull() }
        if (!keepsCover) cover?.delete()
        return Result(copy, picture)
    }
}
