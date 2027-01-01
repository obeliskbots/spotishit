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

package com.metrolist.spotify

import com.metrolist.spotify.Spotify.SavePlace
import com.metrolist.spotify.SpotifyRequests.graphqlPost
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.SpotifyRequests.totalOf
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyLibraryFolder
import com.metrolist.spotify.models.SpotifyLibraryItem
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyPlaylistOwner
import com.metrolist.spotify.models.SpotifySavedTrack
import com.metrolist.spotify.models.SpotifyShowDetails
import com.metrolist.spotify.models.SpotifySimpleArtist
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** The account's library: playlists and folders, artists, albums, shows and Liked Songs. */
internal object LibraryCatalog {
    private const val SAVE_PLACES_PAGE = 100
    private const val MAX_FOLDERS = 60
    private const val SHOWS_PAGE = 50

    suspend fun playlists(limit: Int, offset: Int, textFilter: String, order: String?): SpotifyPaging<SpotifyPlaylist> {
        val page = libraryPage(listOf("Playlists"), limit, offset, order = order, textFilter = textFilter, flatten = true)
        // Collaborative playlists historically surfaced under typenames that a strict comparison
        // dropped (issue #37). The distribution in the log shows a further change of the names.
        log("D", "myPlaylists: ${page.arr("items").orEmpty().size} raw items, typename counts = ${typeCounts(page)}")
        return entriesOf(page, limit, offset) { wrapper ->
            // Matches every Playlist*Wrapper variant (Collaborative, etc.), as node and artists do.
            wrapper.takeIf { isOfKind(it, "Playlist") }?.let(::parsePlaylistWrapper)
        }
    }

    suspend fun node(folderUri: String?, limit: Int, offset: Int): SpotifyPaging<SpotifyLibraryItem> {
        val page = libraryPage(listOf("Playlists"), limit, offset, folderUri = folderUri)
        log("D", "myLibraryNode(folder=$folderUri): ${page.arr("items").orEmpty().size} raw items")
        log("D", "myLibraryNode: typename counts = ${typeCounts(page)}")
        return entriesOf(page, limit, offset) { wrapper ->
            when {
                isOfKind(wrapper, "Playlist") -> parsePlaylistWrapper(wrapper)?.let { SpotifyLibraryItem.Playlist(it) }
                isOfKind(wrapper, "Folder") -> {
                    val folder = parseFolderWrapper(wrapper)
                    // The keys tell in which shape a folder came that could not be read.
                    if (folder == null) log("W", "myLibraryNode: failed to parse folder wrapper, keys=${wrapper.keys}, dataKeys=${wrapper.obj("data")?.keys}")
                    folder?.let { SpotifyLibraryItem.Folder(it) }
                }
                else -> {
                    log("D", "myLibraryNode: skipping unknown __typename='${wrapper.str("__typename") ?: ""}'")
                    null
                }
            }
        }
    }

    suspend fun artists(limit: Int, offset: Int, order: String?): SpotifyPaging<SpotifyArtist> =
        entriesOf(libraryPage(listOf("Artists"), limit, offset, order), limit, offset) { wrapper ->
            wrapper.takeIf { isOfKind(it, "Artist") }?.let(::parseArtistWrapper)
        }

    suspend fun albums(limit: Int, offset: Int, order: String?): SpotifyPaging<SpotifyAlbum> =
        entriesOf(libraryPage(listOf("Albums"), limit, offset, order), limit, offset) { wrapper ->
            wrapper.takeIf { isOfKind(it, "Album") }?.let(::parseAlbumWrapper)
        }

    suspend fun shows(maxItems: Int): List<SpotifyShowDetails> =
        shows(listOf("Podcasts"), maxItems).ifEmpty { shows(emptyList(), maxItems) }

    private suspend fun shows(filters: List<String>, maxItems: Int): List<SpotifyShowDetails> {
        val out = LinkedHashMap<String, SpotifyShowDetails>()
        var offset = 0
        while (offset < maxItems) {
            val page = libraryPage(filters, SHOWS_PAGE, offset)
            val rows = page.arr("items").orEmpty()
            for (row in rows.filterIsInstance<JsonObject>()) {
                val wrapper = row.obj("item") ?: continue
                val uri = wrapper.str("_uri") ?: wrapper.obj("data")?.str("uri") ?: continue
                if (!uri.startsWith("spotify:show:")) continue
                val data = wrapper.obj("data") ?: continue
                parseGqlShow(data, uri)?.let { out[it.id] = it.copy(saved = true) }
            }
            if (rows.isEmpty()) break
            val next = page.obj("pagingInfo")?.int("nextOffset")
            offset = if (next != null && next > offset) next else offset + rows.size
            if (offset >= (page.int("totalCount") ?: throw invalidAnswer("libraryV3"))) break
        }
        return out.values.toList()
    }

    /**
     * One page of the library. [filters] names the kinds of entries, [order] is null for the
     * "Recents" order; "Recently Added" and "Alphabetical" are the other orders the library
     * service accepts.
     *
     * With [flatten] every playlist is returned regardless of folder nesting. Without it the
     * answer holds one level: the entries of [folderUri] (null for the root), in which a folder
     * is an entry of its own whose contents are not part of the answer (issues #46, #78).
     */
    private suspend fun libraryPage(
        filters: List<String>,
        limit: Int,
        offset: Int,
        order: String? = null,
        textFilter: String = "",
        folderUri: String? = null,
        flatten: Boolean = false,
    ): JsonObject {
        val variables = buildJsonObject {
            putJsonArray("filters") { filters.forEach { add(it) } }
            put("order", order)
            put("textFilter", textFilter)
            putJsonArray("features") {
                add("LIKED_SONGS")
                add("YOUR_EPISODES_V2")
                add("PRERELEASES")
                add("EVENTS")
            }
            put("limit", limit)
            put("offset", offset)
            put("flatten", flatten)
            putJsonArray("expandedFolders") {}
            put("folderUri", folderUri)
            put("includeFoldersWhenFlattening", !flatten)
        }
        return queryData("libraryV3", variables)?.obj("me")?.obj("libraryV3") ?: throw invalidAnswer("libraryV3")
    }

    /** The entries of a library [page] that [read] knows. */
    private inline fun <T> entriesOf(page: JsonObject, limit: Int, offset: Int, read: (JsonObject) -> T?): SpotifyPaging<T> {
        val rows = page.arr("items").orEmpty()
        val paging = page.obj("pagingInfo")
        return SpotifyPaging(
            items = rows.mapNotNull { row -> (row as? JsonObject)?.obj("item")?.let(read) },
            total = totalOf(page, offset, "libraryV3"),
            limit = paging?.int("limit") ?: limit,
            offset = paging?.int("offset") ?: offset,
            consumedCount = rows.size,
        )
    }

    private fun typeCounts(page: JsonObject): Map<String, Int> =
        page.arr("items").orEmpty().groupingBy { (it as? JsonObject)?.obj("item")?.str("__typename") ?: "<missing>" }.eachCount()

    private fun isOfKind(wrapper: JsonObject, kind: String): Boolean =
        wrapper.str("__typename").orEmpty().contains(kind, ignoreCase = true)

    private fun parsePlaylistWrapper(wrapper: JsonObject): SpotifyPlaylist? {
        val data = wrapper.obj("data") ?: return null
        if (data.str("__typename") != "Playlist") return null
        val playlistUri = wrapper.str("_uri") ?: return null
        val playlistId = playlistUri.substringAfterLast(":")
        val ownerData = data.obj("ownerV2")?.obj("data")
        val ownerId = ownerData?.str("uri")?.substringAfterLast(":") ?: ownerData?.str("id") ?: ""
        return SpotifyPlaylist(
            id = playlistId,
            name = data.str("name") ?: "",
            description = data.str("description"),
            images = parseGqlPlaylistImages(data.obj("images")),
            owner = SpotifyPlaylistOwner(
                id = ownerId,
                displayName = ownerData?.str("name"),
                uri = ownerData?.str("uri"),
            ),
            uri = playlistUri,
        )
    }

    private fun parseFolderWrapper(wrapper: JsonObject): SpotifyLibraryFolder? {
        val uri = wrapper.str("_uri") ?: return null
        // Spotify has shipped this object under several shapes over time; the name
        // and child count have lived in `data` and at the root of the wrapper.
        // Try both so we don't break on a future field reshuffle.
        val name = wrapper.obj("data")?.str("name")
            ?: wrapper.str("name")
            ?: return null
        val total = wrapper.obj("data")?.int("totalLength")
            ?: wrapper.obj("data")?.int("numberOfItems")
            ?: wrapper.int("totalLength")
            ?: 0
        return SpotifyLibraryFolder(
            uri = uri,
            name = name,
            totalChildren = total,
        )
    }

    private fun parseArtistWrapper(wrapper: JsonObject): SpotifyArtist? {
        val data = wrapper.obj("data") ?: return null
        val uri = wrapper.str("_uri") ?: data.str("uri") ?: return null
        return SpotifyArtist(
            id = uri.substringAfterLast(":"),
            name = data.obj("profile")?.str("name") ?: data.str("name") ?: return null,
            images = artistImages(data),
            uri = uri,
        )
    }

    private fun parseAlbumWrapper(wrapper: JsonObject): SpotifyAlbum? {
        val data = wrapper.obj("data") ?: return null
        val uri = wrapper.str("_uri") ?: data.str("uri") ?: return null
        return SpotifyAlbum(
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: return null,
            artists = data.obj("artists")?.objects("items").orEmpty().mapNotNull { artist ->
                val name = artist.obj("profile")?.str("name") ?: return@mapNotNull null
                SpotifySimpleArtist(id = artist.str("uri")?.substringAfterLast(":") ?: "", name = name)
            },
            images = coverImages(data),
            releaseDate = data.obj("date")?.int("year")?.toString(),
            uri = uri,
        )
    }

    /** The listener's playlists, each with whether it holds [trackId], which is the id of a track or the whole address of an episode. */
    suspend fun savePlaces(trackId: String): List<SavePlace> {
        val places = LinkedHashMap<String, SavePlace>()
        val waiting = ArrayDeque<String?>().apply { add(null) }
        val seen = HashSet<String>()
        while (waiting.isNotEmpty() && seen.size < MAX_FOLDERS) {
            val folder = waiting.removeFirst()
            var offset = 0
            while (true) {
                val page = editablePlaylists(trackId, folder, offset)
                val items = page.arr("items").orEmpty()
                for (entry in items.filterIsInstance<JsonObject>()) {
                    val data = entry.obj("item")?.obj("data") ?: continue
                    val uri = data.str("uri") ?: continue
                    when (data.str("__typename")) {
                        "Folder" -> if (seen.add(uri)) waiting.add(uri)
                        "Playlist" -> {
                            val id = uri.substringAfterLast(":")
                            val cover = parseGqlPlaylistImages(data.obj("images")).firstOrNull()?.url.orEmpty()
                            places.putIfAbsent(id, SavePlace(id, data.str("name").orEmpty(), cover, entry.bool("curates") == true))
                        }
                    }
                }
                offset += items.size
                if (items.isEmpty() || offset >= (page.int("totalCount") ?: throw invalidAnswer("editablePlaylists"))) break
            }
        }
        return places.values.toList()
    }

    /** One page of the playlists in [folder] (null for the root) that the listener can add songs to. */
    private suspend fun editablePlaylists(trackId: String, folder: String?, offset: Int): JsonObject {
        val variables = buildJsonObject {
            put("offset", offset)
            put("limit", SAVE_PLACES_PAGE)
            put("textFilter", "")
            if (folder != null) put("folderUri", folder)
            putJsonArray("uris") { add(if (trackId.startsWith("spotify:")) trackId else "spotify:track:$trackId") }
        }
        return queryData("editablePlaylists", variables)?.obj("me")?.obj("editablePlaylists")
            ?: throw invalidAnswer("editablePlaylists")
    }

    suspend fun likedSongs(limit: Int, offset: Int): SpotifyPaging<SpotifySavedTrack> {
        val variables = buildJsonObject {
            put("offset", offset)
            put("limit", limit)
        }
        val page = queryData("fetchLibraryTracks", variables)?.obj("me")?.obj("library")?.obj("tracks")
            ?: throw invalidAnswer("fetchLibraryTracks")
        val rows = page.arr("items").orEmpty()
        val tracks = rows.mapNotNull { row ->
            val wrapper = (row as? JsonObject)?.obj("track") ?: return@mapNotNull null
            val data = wrapper.obj("data") ?: return@mapNotNull null
            SpotifySavedTrack(
                track = parseGqlTrack(data, uriOverride = wrapper.str("_uri") ?: wrapper.str("uri")),
                addedAt = row.obj("addedAt")?.str("isoString"),
            )
        }
        return SpotifyPaging(
            items = tracks, total = totalOf(page, offset, "fetchLibraryTracks"), limit = limit, offset = offset, consumedCount = rows.size,
        )
    }

    suspend fun add(uris: List<String>) {
        graphqlPost("addToLibrary", addresses("libraryItemUris", uris))
        log("D", "addToLibrary: added ${uris.size} items")
    }

    suspend fun remove(uris: List<String>) {
        graphqlPost("removeFromLibrary", addresses("libraryItemUris", uris))
        log("D", "removeFromLibrary: removed ${uris.size} items")
    }

    suspend fun contains(uris: List<String>): List<Boolean> =
        parseInLibrary(graphqlPost("areEntitiesInLibrary", addresses("uris", uris)), uris.size)

    suspend fun added(uris: List<String>): List<Boolean> =
        parseAdded(graphqlPost("isCurated", addresses("uris", uris)), uris.size)

    private fun addresses(name: String, uris: List<String>): JsonObject =
        buildJsonObject { putJsonArray(name) { uris.forEach { add(it) } } }

    /** Reads the answer of [contains]. An entity Spotify gives no state for is not in the library. */
    internal fun parseInLibrary(answer: JsonObject, count: Int): List<Boolean> {
        val lookup = answer.obj("data")?.arr("lookup")
        if (lookup == null || lookup.size != count) throw invalidAnswer("areEntitiesInLibrary")
        return lookup.map { (it as? JsonObject)?.obj("data")?.bool("saved") == true }
    }

    /** Reads the answer of [added]. A track Spotify gives no state for was not added. */
    internal fun parseAdded(answer: JsonObject, count: Int): List<Boolean> {
        val lookup = answer.obj("data")?.arr("lookup")
        if (lookup == null || lookup.size != count) throw invalidAnswer("isCurated")
        return lookup.map { (it as? JsonObject)?.obj("data")?.bool("isCurated") == true }
    }
}
