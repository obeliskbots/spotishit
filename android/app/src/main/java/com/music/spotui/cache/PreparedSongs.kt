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
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * How many songs an extension can prepare ahead of a tap so that they are still there when they
 * are played.
 *
 * Most extensions prepare the opening of a song. Some download it whole, which for lossless audio
 * takes 30 to 60 MB. All extensions share a small part of the storage limit
 * ([StorageBudget.extensionCacheShareBytes]), and what goes beyond it is removed again, so an
 * extension that is offered every row of a long list would download the same songs over and over.
 */
internal object PreparedSongs {

    /** A file in an extension's cache folder: its length and how long ago it was written. */
    class CachedFile(val bytes: Long, val ageMs: Long)

    /** A file of this length holds a whole song at a high quality, not the opening of one. */
    private const val WHOLE_SONG_BYTES: Long = 12L * 1024L * 1024L

    /** A shorter file holds no sound, but what the extension noted about a song. */
    private const val SHORTEST_OPENING_BYTES: Long = 256L * 1024L

    /** A file written to in this time may be a whole song that is still arriving. */
    private const val ARRIVING_MS: Long = 30_000L

    /** The extensions that were seen to prepare openings, with the time their version was installed. */
    private val openers = ConcurrentHashMap<String, Long>()

    /** How many more songs the extension [pluginId] can keep now; no limit for one that prepares openings. */
    fun room(context: Context, pluginId: String): Int {
        val extension = File(context.filesDir, "extensions/$pluginId")
        // Another version may have prepared songs in another way, so only the files of this one count.
        val installedAt = File(extension, "current.json").lastModified()
        // Its openings are removed after a while, and only songs that were played remain.
        if (openers[pluginId] == installedAt) return Int.MAX_VALUE
        val now = System.currentTimeMillis()
        val files = File(extension, "data/cache").listFiles().orEmpty()
            .filter { it.isFile && it.lastModified() > installedAt }
            .map { CachedFile(it.length(), now - it.lastModified()) }
        if (files.any(::isOpening)) openers[pluginId] = installedAt
        return room(files, StorageBudget.extensionCacheShareBytes(CacheSettings.limitBytes(context)))
    }

    /**
     * How many more songs fit into [shareBytes] next to [files]. The extension counts as one that
     * downloads songs whole while it wrote no opening of one; songs that were played are whole with
     * every extension. Only files that are too recent to be removed take up room; older ones make
     * way for new ones.
     */
    fun room(files: List<CachedFile>, shareBytes: Long): Int {
        val whole = files.filter { it.bytes >= WHOLE_SONG_BYTES }
        if (whole.isEmpty() || files.any(::isOpening)) return Int.MAX_VALUE
        val usual = whole.sumOf { it.bytes } / whole.size
        val held = files.filter { it.ageMs < StorageBudget.WEB_IN_USE_MS }.sumOf { it.bytes }
        return ((shareBytes - held) / usual).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun isOpening(file: CachedFile): Boolean =
        file.bytes in SHORTEST_OPENING_BYTES until WHOLE_SONG_BYTES && file.ageMs > ARRIVING_MS
}
