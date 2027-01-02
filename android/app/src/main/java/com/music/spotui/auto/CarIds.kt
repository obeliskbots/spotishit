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

package com.music.spotui.auto

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * The media ids of the library tree that Android Auto and other media browsers show.
 *
 * Folders: the root, its four tabs ([HOME], [LIBRARY], [PODCASTS], [DOWNLOADS]), the library
 * folders ([LIKED], [PLAYLISTS], [ALBUMS], [ARTISTS]), the listener's playlist folders
 * (`folder/<id>`), artist pages (`artist/<id>/<name>`) and the recent root ([RECENT]).
 *
 * Track lists, whose rows are songs or episodes started through
 * [com.music.spotui.ui.notification.BrowserLists]: [LIKED], [DOWNLOADS], [LOCAL], `playlist/<id>`,
 * `album/<name>/<artist>`, `toptracks/<id>/<name>`, `show/<id>`, [NEW_EPISODES] and
 * `search/<query>`.
 *
 * Playable actions: `shuffle/<track list>` (the list in random order), `radio/<kind>/<id>/<title>`
 * (a song or artist radio station) and [RESUME] (the stored session).
 *
 * Names and queries are percent-encoded. Spaces become `%20`, so the album ids that earlier
 * versions built with `android.net.Uri.encode` are read the same way.
 */
object CarIds {
    const val ROOT = "root"
    const val HOME = "home"
    const val LIBRARY = "library"
    const val PODCASTS = "podcasts"
    const val DOWNLOADS = "downloads"
    const val LIKED = "liked"
    const val LOCAL = "local"
    const val PLAYLISTS = "playlists"
    const val ALBUMS = "albums"
    const val ARTISTS = "artists"
    const val NEW_EPISODES = "newep"
    const val RECENT = "recent"
    const val RESUME = "resume"

    /** The folders whose rows follow the sign-in and the order of the library, next to those of [folder]. */
    val ARRANGED = listOf(ROOT, HOME, LIBRARY, PLAYLISTS, ALBUMS, ARTISTS)

    private const val FOLDER = "folder/"
    private const val PLAYLIST = "playlist/"
    private const val ALBUM = "album/"
    private const val ARTIST = "artist/"
    private const val TOP_TRACKS = "toptracks/"
    private const val SHOW = "show/"
    private const val SEARCH = "search/"
    private const val SHUFFLE = "shuffle/"
    private const val RADIO = "radio/"

    /** The kind of seed a radio station starts from. */
    enum class Seed(val key: String) { TRACK("track"), ARTIST("artist") }

    /** An artist named by its catalog id (may be empty) and its name. */
    data class Artist(val id: String, val name: String)

    /** An album named by its title and artists, as the album list of the library keys it. */
    data class Album(val name: String, val artist: String)

    /** A radio station request: its seed kind and id, and the title shown for it. */
    data class Radio(val seed: Seed, val id: String, val title: String)

    fun folder(id: String) = FOLDER + id
    fun playlist(id: String) = PLAYLIST + id
    fun album(name: String, artist: String) = ALBUM + enc(name) + "/" + enc(artist)
    fun artist(id: String, name: String) = ARTIST + id + "/" + enc(name)
    fun topTracks(id: String, name: String) = TOP_TRACKS + id + "/" + enc(name)
    fun show(id: String) = SHOW + id
    fun search(query: String) = SEARCH + enc(query)
    fun shuffle(trackList: String) = SHUFFLE + enc(trackList)
    fun radio(seed: Seed, id: String, title: String) = RADIO + seed.key + "/" + id + "/" + enc(title)

    /** True when [id] names a list whose rows are songs or episodes. */
    fun isTrackList(id: String): Boolean =
        id == LIKED || id == DOWNLOADS || id == LOCAL || id == NEW_EPISODES ||
            id.startsWith(PLAYLIST) || id.startsWith(ALBUM) || id.startsWith(TOP_TRACKS) ||
            id.startsWith(SHOW) || id.startsWith(SEARCH)

    /**
     * True when the track list [id] starts with a Shuffle row: playlists, albums, Liked Songs,
     * Downloads, local files and an artist's top songs. Episode lists and search results do not.
     */
    fun hasShuffleRow(id: String): Boolean =
        id == LIKED || id == DOWNLOADS || id == LOCAL ||
            id.startsWith(PLAYLIST) || id.startsWith(ALBUM) || id.startsWith(TOP_TRACKS)

    /** The playlist folder id of `folder/<id>`, or null. */
    fun parseFolder(id: String): String? = id.takeIf { it.startsWith(FOLDER) }?.removePrefix(FOLDER)?.ifBlank { null }

    /** The playlist id of `playlist/<id>`, or null. */
    fun parsePlaylist(id: String): String? = id.takeIf { it.startsWith(PLAYLIST) }?.removePrefix(PLAYLIST)?.ifBlank { null }

    /** The album of `album/<name>/<artist>`, or null. */
    fun parseAlbum(id: String): Album? {
        if (!id.startsWith(ALBUM)) return null
        val parts = id.removePrefix(ALBUM).split('/')
        return Album(dec(parts.getOrElse(0) { "" }), dec(parts.getOrElse(1) { "" }))
    }

    /** The artist of `artist/<id>/<name>`, or null. */
    fun parseArtist(id: String): Artist? = parseIdAndName(id, ARTIST)

    /** The artist of `toptracks/<id>/<name>`, or null. */
    fun parseTopTracks(id: String): Artist? = parseIdAndName(id, TOP_TRACKS)

    /** The show id of `show/<id>`, or null. */
    fun parseShow(id: String): String? = id.takeIf { it.startsWith(SHOW) }?.removePrefix(SHOW)?.ifBlank { null }

    /** The query of `search/<query>`, or null. */
    fun parseSearch(id: String): String? = id.takeIf { it.startsWith(SEARCH) }?.let { dec(it.removePrefix(SEARCH)) }

    /** The track list a `shuffle/<list>` row plays, or null when [id] is not such a row. */
    fun parseShuffle(id: String): String? =
        id.takeIf { it.startsWith(SHUFFLE) }?.let { dec(it.removePrefix(SHUFFLE)) }?.takeIf { isTrackList(it) }

    /** The station of `radio/<kind>/<id>/<title>`, or null. */
    fun parseRadio(id: String): Radio? {
        if (!id.startsWith(RADIO)) return null
        val parts = id.removePrefix(RADIO).split('/')
        if (parts.size < 3) return null
        val seed = Seed.entries.firstOrNull { it.key == parts[0] } ?: return null
        if (parts[1].isBlank()) return null
        return Radio(seed, parts[1], dec(parts.subList(2, parts.size).joinToString("/")))
    }

    /** True when [id] is a playable action this tree issued (shuffle, radio or resume). */
    fun isAction(id: String): Boolean = id == RESUME || parseShuffle(id) != null || parseRadio(id) != null

    private fun parseIdAndName(id: String, prefix: String): Artist? {
        if (!id.startsWith(prefix)) return null
        val rest = id.removePrefix(prefix)
        val slash = rest.indexOf('/')
        if (slash < 0) return null
        val artist = Artist(rest.substring(0, slash), dec(rest.substring(slash + 1)))
        return artist.takeIf { it.id.isNotBlank() || it.name.isNotBlank() }
    }

    /** Percent-encodes [value]; a space becomes `%20`, as `android.net.Uri.encode` writes it. */
    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** Decodes [value] written by [enc] or by `android.net.Uri.encode`; a `+` stays a plus sign. */
    fun dec(value: String): String =
        runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)
}
