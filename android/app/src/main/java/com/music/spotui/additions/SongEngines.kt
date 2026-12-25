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
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.music.spotui.library.ServerLibrary
import com.music.spotui.net.YouTubeSession
import com.music.spotui.orpheon.OrpheonBlock
import com.music.spotui.orpheon.OrpheonCatalogIds
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonSurface
import com.music.spotui.orpheon.OrpheonSurfaces
import com.music.spotui.play.TrackSearch
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.plugin.api.v1.LibraryItem
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.CatalogReads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * A place that can be searched for songs to add to a playlist, named [name] on screen. One that
 * also has lists and songs to look through gives them by [browse].
 */
internal class SongEngine(
    val id: String,
    val name: String,
    private val browse: (suspend (listId: String) -> EngineShelf)? = null,
    private val ask: suspend (text: String) -> List<AddCandidate>,
) {
    /** The songs that match [text]; a failure when the engine cannot be asked or takes too long. */
    suspend fun search(text: String, timeoutMs: Long = SEARCH_MS): Result<List<AddCandidate>> =
        answer(timeoutMs) { ask(text).distinctBy { it.id } }

    /** What the list [listId] holds, or without one what the engine shows first. Empty for an engine that only searches. */
    suspend fun shelf(listId: String = ""): Result<EngineShelf> {
        val browse = browse ?: return Result.success(EngineShelf())
        return answer(SHELF_MS) { browse(listId) }
    }

    private suspend fun <T> answer(timeoutMs: Long, read: suspend () -> T): Result<T> = try {
        Result.success(withTimeout(timeoutMs) { withContext(Dispatchers.IO) { read() } })
    } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
        Result.failure(timeout)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private companion object {
        const val SEARCH_MS = 12_000L

        /** A server may have to read a large folder first. */
        const val SHELF_MS = 30_000L
    }
}

/** A playlist, album or folder of an engine. [cover] is its picture, or [artworkId] names the one its extension hands out. */
internal data class EngineList(
    val id: String,
    val name: String,
    val line: String = "",
    val cover: String = "",
    val artworkId: String = "",
)

/** What an engine shows without a search: [lists] to open and, under [songsTitle], [songs] to add. */
internal class EngineShelf(
    val lists: List<EngineList> = emptyList(),
    val songs: List<AddCandidate> = emptyList(),
    val songsTitle: String = "",
)

/** The engines whose songs can be added to a playlist. */
internal object SongEngines {
    /** The id of the Spotify catalog, the first engine. */
    const val SPOTIFY = "spotify"

    /** The id of YouTube, all of whose videos can be searched; YouTube Music has the id of the source that plays both. */
    const val YOUTUBE = "youtube"

    /** Set in the extras of a library item by an extension that plays the song as a source, in the usual way. */
    private const val SOURCE_SONG = "source_song"

    /** Set in the extras of a library item whose recording is the explicit one. */
    private const val EXPLICIT = "explicit"

    /** The most songs of one extension that are listed. */
    private const val MOST_SONGS = 40

    val spotify = SongEngine(SPOTIFY, "Spotify") { TrackSearch.full(it) }

    /**
     * The engines that can be searched now: Spotify, YouTube Music, YouTube, Apple Music, the
     * extensions that list music and those that add songs to the search. An extension that is
     * switched off is left out.
     */
    fun available(context: Context): List<SongEngine> = buildList {
        add(spotify)
        if (playsYouTube()) {
            add(SongEngine(ProviderDefaults.YOUTUBE_ID, "YouTube Music", ask = ::youTubeMusic))
            add(SongEngine(YOUTUBE, "YouTube", ask = ::youTube))
        }
        add(SongEngine(EngineSongs.APPLE_MUSIC, "Apple Music") { AppleMusicCatalog.search(it) })
        ServerLibrary.sources(context).filter { it.searchable }.forEach { source ->
            add(SongEngine(source.pluginId, source.name, { shelf(context, source.pluginId, it) }) { library(context, source.pluginId, it) })
        }
        OrpheonRuntime.mainEngines().map { it.pkg.manifest }.filter { it.hasAction(OrpheonSurface.SEARCH.action) }.forEach { extension ->
            add(SongEngine(OrpheonRuntime.PROVIDER_PREFIX + extension.id, extension.name) { orpheon(context, extension.id, it) })
        }
    }

    /** Uploads are played by the app itself, or by the YouTube extension when it is installed. */
    private fun playsYouTube(): Boolean {
        val host = SpotishitPlugins.host ?: return false
        val extension = host.catalog.findById(ProviderDefaults.YOUTUBE_ID) ?: return true
        return host.trustStore.isPluginEnabled(extension)
    }

    /** Songs of YouTube Music and, after them, videos: a song that was taken down often remains as one. */
    private suspend fun youTubeMusic(text: String): List<AddCandidate> = coroutineScope {
        YouTubeSession.prepare()
        val videos = async { YouTube.search(text, YouTube.SearchFilter.FILTER_VIDEO).getOrNull() }
        val songs = YouTube.search(text, YouTube.SearchFilter.FILTER_SONG).getOrThrow()
        (songs.items + videos.await()?.items.orEmpty()).filterIsInstance<SongItem>().filterNot { it.isEpisode }.map(::upload)
    }

    /** The videos of all of YouTube, named by their title and channel. */
    private suspend fun youTube(text: String): List<AddCandidate> {
        YouTubeSession.prepare()
        return YouTube.searchVideos(text).getOrThrow().map { upload(it, EngineSongs.videoAddress(it.id)) }
    }

    internal fun upload(item: SongItem, address: String = EngineSongs.youTubeAddress(item.id)): AddCandidate {
        return AddCandidate(
            id = address,
            title = item.title,
            artists = item.artists.joinToString(", ") { it.name },
            cover = item.thumbnail.replace(PICTURE_SIZE, "=w544-h544"),
            durationMs = (item.duration ?: 0) * 1_000,
            explicit = item.explicit,
            album = item.album?.name.orEmpty(),
            address = address,
        )
    }

    private suspend fun library(context: Context, pluginId: String, text: String): List<AddCandidate> =
        ServerLibrary.search(pluginId, text).getOrThrow().filter { it.isTrack }.take(MOST_SONGS).map { libraryTrack(context, pluginId, it) }

    /** The folder [listId] of an extension with a music library, or its first page. */
    private suspend fun shelf(context: Context, pluginId: String, listId: String): EngineShelf {
        val items = if (listId.isEmpty()) ServerLibrary.root(pluginId) else ServerLibrary.children(pluginId, listId)
        val (tracks, lists) = items.getOrThrow().distinctBy { it.id }.partition { it.isTrack }
        return EngineShelf(
            lists.map { EngineList(it.id, it.title, it.subtitle, artworkId = it.artworkId) },
            tracks.map { libraryTrack(context, pluginId, it) },
        )
    }

    private fun libraryTrack(context: Context, pluginId: String, item: LibraryItem): AddCandidate {
        val address = if (item.extras.getBoolean(SOURCE_SONG)) EngineSongs.catalogAddress(pluginId, item.id) else ServerLibrary.queryOf(pluginId, item.id)
        val song = ServerLibrary.songOf(context, pluginId, item, query = address)
        return AddCandidate(address, song.title, song.singer, song.coverUri, song.durationMs, item.extras.getBoolean(EXPLICIT), song.album, address)
    }

    /** The songs an Orpheon extension adds to the search for [text]. It names them by their catalog entry. */
    private suspend fun orpheon(context: Context, extensionId: String, text: String): List<AddCandidate> {
        val tracks = OrpheonSurfaces.ask(OrpheonSurface.SEARCH, text, mapOf("query" to text))
            .filter { it.extensionId == extensionId }
            .flatMap { it.blocks }
            .filterIsInstance<OrpheonBlock.Items>()
            .filter { it.kind == OrpheonBlock.ItemKind.TRACKS }
            .flatMap { it.items }
        val (listed, others) = tracks.partition { it.uri.startsWith(SPOTIFY_TRACK) }
        val songs = CatalogReads.songs(listed.map { it.uri.removePrefix(SPOTIFY_TRACK) }) +
            OrpheonCatalogIds.songs(context, others.map { OrpheonCatalogIds.Hint(it.uri, it.title, it.subtitle) }).map { it.song }
        return songs.filter { it.spotifyTrackId.isNotBlank() }.map { song ->
            AddCandidate(song.spotifyTrackId, song.title, song.singer, song.coverUri, song.durationMs, song.explicit, song.album)
        }
    }

    private const val SPOTIFY_TRACK = "spotify:track:"

    /** The size in the address of a YouTube Music picture, which ends with it. */
    private val PICTURE_SIZE = Regex("=w\\d+-h\\d+")
}
