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

package com.music.spotui.additions

import android.content.Context
import com.music.spotui.library.ServerLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The covers of songs from extensions with a music library. Such an extension hands out a picture
 * as a file, not as an address; the picture of a song in a playlist is kept with the app's own
 * files, because the cache the library pages use may be cleared.
 */
internal object EngineCovers {
    private const val FOLDER = "addition-covers"

    /** Reads a picture of an extension by the ids of both. Tests put their own in its place. */
    internal var artwork: suspend (Context, String, String) -> File? = ServerLibrary::artwork

    /** The picture of the song with the queue address [address], when the extension has one. */
    suspend fun read(context: Context, address: String): File? {
        val pluginId = ServerLibrary.parse(address)?.first ?: EngineSongs.catalogOf(address) ?: return null
        val item = ServerLibrary.knownItem(address) ?: return null
        return artwork(context, pluginId, item.artworkId)
    }

    /** Copies that picture to the app's own files and returns its path, or an empty text without one. */
    suspend fun keep(context: Context, address: String): String = withContext(Dispatchers.IO) {
        val picture = read(context, address) ?: return@withContext ""
        // copyTo makes the folder when it is not there yet.
        runCatching { picture.copyTo(File(folder(context), picture.name), overwrite = true) }.getOrNull()?.path.orEmpty()
    }

    /** Deletes those of [covers] that are kept pictures, once no song has them any more. */
    fun drop(context: Context, covers: Set<String>) {
        val folder = folder(context)
        for (cover in covers) if (cover.startsWith(folder.path)) File(cover).delete()
    }

    private fun folder(context: Context) = File(context.applicationContext.filesDir, FOLDER)
}
