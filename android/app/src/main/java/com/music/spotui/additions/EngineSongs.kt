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

import com.music.spotui.library.ServerLibrary
import com.music.spotui.plugin.host.registry.ProviderDefaults

/**
 * Songs that belong to an engine other than the Spotify catalog: an upload on YouTube, a song of an
 * extension's catalog or library, or an entry of the Apple Music catalog. Such a song has no
 * Spotify id; its queue address names the engine and the item, so it stays the same song in the
 * queue, the history and the downloads.
 *
 * A song is always read from the engine it was found in. The exception is Apple Music, whose public
 * catalog only describes songs: those play from the listener's sources that can search for them.
 */
object EngineSongs {
    /** The id of the Apple Music catalog among the engines. */
    const val APPLE_MUSIC = "apple-music"

    private const val YOUTUBE_MUSIC = "https://music.youtube.com/watch?v="
    private const val YOUTUBE = "https://www.youtube.com/watch?v="
    private const val CATALOG = "catalog:"

    /** The queue address of the YouTube Music upload [videoId]. */
    fun youTubeAddress(videoId: String): String = YOUTUBE_MUSIC + videoId

    /** The queue address of the video [videoId], which was found on YouTube rather than YouTube Music. */
    fun videoAddress(videoId: String): String = YOUTUBE + videoId

    /** True for an address of [videoAddress]. */
    fun isVideo(address: String?): Boolean = address?.startsWith(YOUTUBE) == true

    /** The upload named by a queue address of [youTubeAddress] or [videoAddress], or null for any other address. */
    fun youTubeId(address: String?): String? =
        address?.takeIf { it.startsWith(YOUTUBE_MUSIC) || isVideo(it) }?.substringAfter("?v=")?.ifEmpty { null }

    /** The queue address of the song [id] in the catalog of [engine]: an extension's id or [APPLE_MUSIC]. */
    fun catalogAddress(engine: String, id: String): String = "$CATALOG$engine/$id"

    /** The engine of a queue address of [catalogAddress], or null for any other address. */
    fun catalogOf(address: String?): String? {
        if (address?.startsWith(CATALOG) != true) return null
        val engine = address.removePrefix(CATALOG).substringBefore('/', "")
        return engine.takeIf { it.isNotEmpty() && address.length > CATALOG.length + it.length + 1 }
    }

    /** True for a song that is only described by its catalog and that any source may play. */
    fun isDescribed(address: String?): Boolean = catalogOf(address) == APPLE_MUSIC

    /** The source that streams the song with this queue [address], when the address fixes it. */
    fun sourceOf(address: String?): String? =
        if (youTubeId(address) != null) ProviderDefaults.YOUTUBE_ID else catalogOf(address)?.takeIf { it != APPLE_MUSIC }

    /** The engine the song with this queue [address] belongs to, or null for a song of Spotify. */
    fun engineOf(address: String?): String? = sourceOf(address) ?: catalogOf(address) ?: ServerLibrary.parse(address)?.first

    /** What the source of [sourceOf] is told to play, in the form that also separate extensions know. */
    fun sourceAddress(address: String): String? = youTubeId(address)?.let(::youTubeAddress) ?: address.takeIf { sourceOf(it) != null }
}
