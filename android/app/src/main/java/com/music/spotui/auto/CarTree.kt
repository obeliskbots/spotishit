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

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import com.music.spotui.R
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.hide.ChoiceStore
import com.music.spotui.hide.HiddenSongs
import com.music.spotui.library.LibraryFolder
import com.music.spotui.library.LibraryRecents
import com.music.spotui.library.Offered
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.modes.AppModes
import com.music.spotui.podcast.Podcasts
import com.music.spotui.smart.SmartPlaylists
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.folderCountText
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.smartRoute
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.DownloadedList
import com.music.spotui.ui.screens.LibraryUiItem
import com.music.spotui.ui.screens.canTogglePin
import com.music.spotui.ui.smart.withSmart
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The track list [listId] with its [songs] as a list that Now Playing can lead back to, when it is one that
 * [SpotifyPlaybackContext] cannot name: a smart playlist, an album, the songs of an
 * artist or the downloaded ones.
 */
internal fun carPage(context: Context, listId: String, songs: List<SongsModel>): PhoneList? {
    CarIds.parsePlaylist(listId)?.takeIf { SmartPlaylists.isSmart(it) }?.let { id ->
        return SmartPlaylists.find(context, id)?.let { PhoneList(it.name, smartRoute(id)) }
    }
    CarIds.parseAlbum(listId)?.let { album ->
        val id = AlbumPageCache.ofSong(songs.firstOrNull()?.spotifyTrackId)
        return PhoneList(album.name, albumRoute(album.name, album.artist, id = id))
    }
    CarIds.parseTopTracks(listId)?.let { return PhoneList(it.name, artistRoute(it.name, it.id)) }
    return DownloadedList.takeIf { listId == CarIds.DOWNLOADS }
}

/** The catalog context of the playlist [id], or null for a smart playlist, which the catalog does not know. */
internal fun contextOfPlaylist(id: String): SpotifyPlaybackContext? =
    if (SmartPlaylists.isSmart(id)) null else SpotifyPlaybackContext.playlist(id)

/**
 * The library tree that Android Auto shows, and the lookups behind car search and voice requests.
 *
 * The root has four tabs with icons: Home (recently played items and up to six Home shelves),
 * Library (Liked Songs, Playlists, Albums, Artists), Podcasts (new episodes and followed shows)
 * and Downloads. Artist pages hold a radio item, the artist's top songs and albums. Track lists
 * start with a Shuffle row. Media ids are described in [CarIds].
 *
 * In the car's own screens ([inCar], see [CarDevice]) the lists follow the library as the listener
 * arranged it, with its playlist folders and its order ([CarArrangement]). The player there has the
 * Shuffle and Radio buttons, so lists start with their first song. Downloads are left out while
 * there are none and podcasts without Spotify, and the library holds the local files when the
 * listener chose these.
 *
 * Covers are handed out as [CarArtwork] content addresses, and each folder tells the car whether
 * to show its children as a list or a grid. All loading runs on I/O threads; nothing here changes
 * the playback state.
 */
@UnstableApi
class CarTree(
    private val context: Context,
    private val repository: AppRepository,
    private val inCar: Boolean = CarDevice.isCar(context),
) {

    /**
     * Something to start from the car: [songs] in order, the row to start with, whether to
     * shuffle, the catalog context of the list, whether the list continues with song radio when
     * it ends, and the track list it was loaded as (null when it was put together for the start).
     */
    data class Start(
        val songs: List<SongsModel>,
        val index: Int = 0,
        val shuffle: Boolean = false,
        val context: SpotifyPlaybackContext? = null,
        val radio: Boolean = true,
        val trackList: String? = null,
    )

    private class Timed<T>(val value: T, val at: Long)

    private val overviews = LinkedHashMap<String, Timed<ArtistOverviewModel>>()
    private val searches = LinkedHashMap<String, Timed<SearchResults>>()

    // ---------------------------------------------------------------------------------------
    // Root

    /** The library root. */
    fun root(): MediaItem = folder(CarIds.ROOT, "Spotishit")

    /**
     * The extras returned with the root: by default folders show as a grid and songs as a list.
     * Search support is announced by the session itself.
     */
    fun rootExtras(): Bundle = Bundle().apply {
        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
        putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
    }

    /** The root offered for the car's "resume" suggestion: one folder holding the last song. */
    fun recentRoot(): MediaItem = folder(CarIds.RECENT, Lang.t("Recent"))

    // ---------------------------------------------------------------------------------------
    // Folders

    /**
     * The children of the folder [parentId] (any id that is not a track list). [trackList] loads
     * a track list through the service's list holder, so rows shown on an artist page can be
     * started from it; [resume] is the song a resume would play, for the recent root.
     */
    suspend fun nodes(
        parentId: String,
        trackList: suspend (String) -> List<SongsModel>?,
        resume: () -> SongsModel?,
    ): List<MediaItem> = when {
        parentId == CarIds.ROOT -> shownTabs()
        parentId == CarIds.HOME -> home()
        parentId == CarIds.LIBRARY -> library()
        inCar && parentId == CarIds.PLAYLISTS -> arranged { playlists(it) }
        inCar && parentId == CarIds.ALBUMS -> arranged { albums(it) }
        CarIds.parseFolder(parentId) != null -> arranged { playlists(it, CarIds.parseFolder(parentId)) }
        parentId == CarIds.PLAYLISTS -> libraryEntries()
            .filter { it.isPlaylist && it.spotifyId != HomeCache.LIKED_SONGS_ID && it.spotifyId != HomeCache.DOWNLOADS_ID && it.spotifyId != HomeCache.CACHED_ID }
            .map { entryFolder(it, null) }
        parentId == CarIds.ALBUMS -> libraryEntries().filter { !it.isPlaylist }.map { entryFolder(it, null) }
        parentId == CarIds.ARTISTS -> followedArtists()
        parentId == CarIds.PODCASTS -> podcasts()
        parentId == CarIds.RECENT -> listOfNotNull(resume()?.let { resumeItem(it) })
        CarIds.parseArtist(parentId) != null -> artistPage(CarIds.parseArtist(parentId)!!, trackList)
        else -> emptyList()
    }

    /**
     * The folder or action [mediaId] itself, or null when the tree has no such item. A folder
     * whose page is not held here is named by its own id, or by the library where it lies there.
     */
    suspend fun item(mediaId: String): MediaItem? {
        when (mediaId) {
            CarIds.ROOT -> return root()
            CarIds.RECENT -> return recentRoot()
            CarIds.NEW_EPISODES -> return newEpisodesFolder()
        }
        (tabs() + library()).firstOrNull { it.mediaId == mediaId }?.let { return it }
        CarIds.parseFolder(mediaId)?.let { id ->
            return withContext(Dispatchers.IO) { CarArrangement.load(context) }.folders.folder(id)?.let(::playlistFolder)
        }
        CarIds.parsePlaylist(mediaId)?.let { id ->
            val entry = libraryEntries().firstOrNull { it.isPlaylist && it.spotifyId == id }
            return entry?.let { entryFolder(it, null) } ?: listFolder(mediaId, Lang.t("Playlist"), MediaMetadata.MEDIA_TYPE_PLAYLIST)
        }
        CarIds.parseAlbum(mediaId)?.let { album ->
            if (album.name.isBlank()) return null
            val entry = libraryEntries().firstOrNull { !it.isPlaylist && CarIds.album(it.name, it.artists) == mediaId }
            return entry?.let { entryFolder(it, null) }
                ?: listFolder(mediaId, album.name, MediaMetadata.MEDIA_TYPE_ALBUM, subtitle = album.artist)
        }
        CarIds.parseArtist(mediaId)?.let { return artistFolder(it.id, it.name, "", null) }
        CarIds.parseTopTracks(mediaId)?.let { return listFolder(mediaId, it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST) }
        CarIds.parseShow(mediaId)?.let { id ->
            val show = followedShows().firstOrNull { it.id == id }
            return show?.let(::showFolder) ?: listFolder(mediaId, Lang.t("Podcast"), MediaMetadata.MEDIA_TYPE_PODCAST)
        }
        CarIds.parseShuffle(mediaId)?.let { return action(mediaId, Lang.t("Shuffle"), "", R.drawable.car_shuffle) }
        CarIds.parseRadio(mediaId)?.let { return action(mediaId, Lang.format("{} Radio", it.title), "", R.drawable.car_radio) }
        return null
    }

    /** The folder of a list of songs or episodes that is known only by its id [id] and [title]. */
    private fun listFolder(id: String, title: String, type: Int, subtitle: String = ""): MediaItem =
        folder(id, title, subtitle = subtitle, playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, type = type)

    /** The tabs that have something to show. */
    private suspend fun shownTabs(): List<MediaItem> {
        if (!inCar) return tabs()
        val hidden = buildSet {
            if (noDownloads()) add(CarIds.DOWNLOADS)
            if (!AppModes.spotifyEnabled(context)) add(CarIds.PODCASTS)
        }
        return tabs().filter { it.mediaId !in hidden }
    }

    private suspend fun noDownloads(): Boolean = withContext(Dispatchers.IO) { getDownloadedSongs(context).isEmpty() }

    private fun tabs(): List<MediaItem> = listOf(
        folder(
            CarIds.HOME, Lang.t("Home"),
            iconRes = R.drawable.car_tab_home,
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
        ),
        folder(
            CarIds.LIBRARY, Lang.t("Library"),
            iconRes = R.drawable.car_tab_library,
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        ),
        folder(
            CarIds.PODCASTS, Lang.t("Podcasts"),
            iconRes = R.drawable.car_tab_podcasts,
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        ),
        folder(
            CarIds.DOWNLOADS, Lang.t("Downloads"),
            iconRes = R.drawable.car_tab_downloads,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        ),
    )

    /** Recently played items from the library, then up to [HOME_SHELVES] shelves of the Home feed. */
    private suspend fun home(): List<MediaItem> = coroutineScope {
        val entries = async { libraryEntries() }
        val feed = async { lastSuccess(repository.provideHomeFeed(), LOAD_TIMEOUT_MS) }
        val out = ArrayList<MediaItem>()
        // The Cached shortcut has no folder in the car; it is a phone list of cached songs.
        // The entries that the app adds itself stay in front.
        val withoutDownloads = inCar && noDownloads()
        val played = LibraryRecents.times(context)
        val recents = entries.await().sortedByDescending { if (canTogglePin(LibraryUiItem.Entry(it))) Long.MAX_VALUE else played[it.spotifyId] ?: 0L }
        recents.filter { it.spotifyId != HomeCache.CACHED_ID && !(withoutDownloads && it.spotifyId == HomeCache.DOWNLOADS_ID) }
            .take(HOME_RECENTS).forEach { out += entryFolder(it, Lang.t("Recents")) }
        feed.await()?.sections.orEmpty()
            .filter { section -> section.title.isNotBlank() && section.items.any { homeFolder(it, null) != null } }
            .take(HOME_SHELVES)
            .forEach { section ->
                section.items.take(HOME_PER_SHELF).forEach { item -> homeFolder(item, section.title)?.let { out += it } }
            }
        out
    }

    /** Liked Songs with the heart as its picture. */
    private fun likedFolder(group: String? = null): MediaItem = folder(
        CarIds.LIKED, Lang.t("Liked Songs"),
        iconRes = R.drawable.car_liked,
        group = group,
        playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        type = MediaMetadata.MEDIA_TYPE_PLAYLIST,
    )

    private fun library(): List<MediaItem> = listOfNotNull(
        likedFolder(),
        if (inCar && AppModes.localEnabled(context)) localFolder() else null,
        folder(
            CarIds.PLAYLISTS, Lang.t("Playlists"),
            iconRes = R.drawable.car_playlists,
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            type = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
        ),
        folder(
            CarIds.ALBUMS, Lang.t("Albums"),
            iconRes = R.drawable.car_albums,
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            type = MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
        ),
        folder(
            CarIds.ARTISTS, Lang.t("Artists"),
            iconRes = R.drawable.car_artists,
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            type = MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS,
        ),
    )

    /** The music files on the device itself. */
    private fun localFolder(): MediaItem = folder(
        CarIds.LOCAL, Lang.t("Local Files"),
        iconRes = R.drawable.car_folder,
        playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        type = MediaMetadata.MEDIA_TYPE_PLAYLIST,
    )

    /** Rows of the library as the listener arranged it. */
    private suspend fun arranged(rows: CarArrangement.(List<LibraryEntry>) -> List<LibraryUiItem>): List<MediaItem> = withContext(Dispatchers.IO) {
        val entries = libraryEntries()
        CarArrangement.load(context, entries.map { it.spotifyId }).rows(entries).mapNotNull { row ->
            when (row) {
                is LibraryUiItem.Entry -> entryFolder(row.value, null)
                is LibraryUiItem.Folder -> playlistFolder(row.value)
                else -> null
            }
        }
    }

    private fun playlistFolder(folder: LibraryFolder): MediaItem = folder(
        CarIds.folder(folder.id), folder.name,
        subtitle = folderCountText(folder),
        iconRes = R.drawable.car_folder,
        browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
        type = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
    )

    private suspend fun followedArtists(): List<MediaItem> = withContext(Dispatchers.IO) {
        val answers = repository.provideFollowedArtists().map { Response.Success(it) }
        val followed = lastSuccess(answers, LOAD_TIMEOUT_MS).orEmpty()
        if (inCar) LibraryRecents.loadedArtists(context, followed)
        val artists = if (inCar) CarArrangement.load(context, followed.map { it.id }).artists(followed) else followed
        artists.filter { it.name.isNotBlank() }.map { artistFolder(it.id, it.name, it.coverUri, null) }
    }

    /** A radio item, the artist's top songs and their albums. */
    private suspend fun artistPage(
        artist: CarIds.Artist,
        trackList: suspend (String) -> List<SongsModel>?,
    ): List<MediaItem> {
        val listId = CarIds.topTracks(artist.id, artist.name)
        val top = trackList(listId).orEmpty()
        val overview = overview(artist.id, artist.name)
        val out = ArrayList<MediaItem>()
        if (top.isNotEmpty() && !inCar) {
            out += action(
                CarIds.radio(CarIds.Seed.ARTIST, artist.id.ifBlank { top.first().spotifyTrackId }, artist.name),
                Lang.format("{} Radio", artist.name),
                Lang.format("Songs like {}", artist.name),
                R.drawable.car_radio,
            )
            out += action(CarIds.shuffle(listId), Lang.t("Shuffle"), Lang.t("Top songs in random order"), R.drawable.car_shuffle)
        }
        top.take(ARTIST_TOP).forEachIndexed { index, song -> out += song(song, listId, index, Lang.t("Popular")) }
        val releases = (overview?.popularReleases.orEmpty() + overview?.discography.orEmpty())
            .filter { it.name.isNotBlank() }
            .distinctBy { it.name.lowercase() }
            .take(ARTIST_ALBUMS)
        releases.forEach { out += albumFolder(it, Lang.t("Albums")) }
        return out
    }

    /** The New episodes folder, then the shows the listener follows. */
    private suspend fun podcasts(): List<MediaItem> = withContext(Dispatchers.IO) {
        val shows = followedShows()
        listOf(newEpisodesFolder()) + shows.map(::showFolder)
    }

    private fun newEpisodesFolder(): MediaItem = folder(
        CarIds.NEW_EPISODES, Lang.t("New episodes"),
        iconRes = R.drawable.car_episodes,
        playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
    )

    private fun showFolder(show: com.music.spotui.podcast.ShowInfo): MediaItem = folder(
        CarIds.show(show.id), show.name,
        subtitle = show.publisher,
        cover = show.cover,
        group = Lang.t("Your shows"),
        playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        type = MediaMetadata.MEDIA_TYPE_PODCAST,
    )

    // ---------------------------------------------------------------------------------------
    // Track lists

    /**
     * Loads the songs or episodes of the track list [parentId] on an I/O thread, or returns null
     * when [parentId] is not a track list.
     */
    suspend fun tracks(parentId: String): List<SongsModel>? = withContext(Dispatchers.IO) {
        when {
            parentId == CarIds.LIKED -> lastSuccess(repository.provideJoinedLikedSongs()).orEmpty()
            parentId == CarIds.DOWNLOADS -> getDownloadedSongs(context)
            parentId == CarIds.LOCAL -> LocalLibraryStore.songsForOnce(context).map { it.toSongsModel() }
            parentId == CarIds.NEW_EPISODES -> newEpisodes()
            CarIds.parsePlaylist(parentId) != null ->
                shown(HiddenSongs.playlist(CarIds.parsePlaylist(parentId)!!), lastSuccess(repository.provideJoinedPlaylistSongs(CarIds.parsePlaylist(parentId)!!)).orEmpty())
            CarIds.parseAlbum(parentId) != null -> {
                val album = CarIds.parseAlbum(parentId)!!
                shown(HiddenSongs.ANY_ALBUM, lastSuccess(repository.provideAlbumSongs(album.name, album.artist)).orEmpty())
            }
            CarIds.parseTopTracks(parentId) != null -> {
                val artist = CarIds.parseTopTracks(parentId)!!
                overview(artist.id, artist.name)?.topTracks.orEmpty().map { it.song }
            }
            CarIds.parseShow(parentId) != null -> showEpisodes(CarIds.parseShow(parentId)!!)
            CarIds.parseSearch(parentId) != null -> search(CarIds.parseSearch(parentId)!!)?.songs.orEmpty()
            else -> null
        }
    }

    /** [songs] without those the listener hid in [list]; the car can start the app without its first page. */
    private fun shown(list: String, songs: List<SongsModel>): List<SongsModel> {
        ChoiceStore.open(context)
        return HiddenSongs.without(list, songs)
    }

    /** The rows shown above the songs of [parentId]: a Shuffle row for lists of two or more songs, except in the car's own screens. */
    fun lead(parentId: String, songs: List<SongsModel>): List<MediaItem> =
        if (!inCar && CarIds.hasShuffleRow(parentId) && songs.size > 1) {
            listOf(action(CarIds.shuffle(parentId), Lang.t("Shuffle"), Lang.format("{} songs in random order", songs.size), R.drawable.car_shuffle))
        } else {
            emptyList()
        }

    private suspend fun newEpisodes(): List<SongsModel> = coroutineScope {
        followedShows().take(NEW_EPISODE_SHOWS).map { show ->
            async {
                Podcasts.episodes(context, show, show.id, 0).getOrNull()?.first.orEmpty()
                    .filter { it.playable }
                    .take(2)
            }
        }.awaitAll().flatten().sortedByDescending { it.releaseDate }.take(NEW_EPISODES).map { it.song }
    }

    private suspend fun showEpisodes(showId: String): List<SongsModel> {
        val show = followedShows().firstOrNull { it.id == showId }
        return Podcasts.episodes(context, show, showId, 0).getOrNull()?.first.orEmpty()
            .filter { it.playable }
            .map { it.song }
    }

    private suspend fun followedShows(): List<com.music.spotui.podcast.ShowInfo> {
        if (Podcasts.followed.value == null) {
            withTimeoutOrNull(LOAD_TIMEOUT_MS) { runCatching { Podcasts.refreshFollowed(context) } }
        }
        return Podcasts.followed.value.orEmpty().filter { !it.audiobook }
    }

    // ---------------------------------------------------------------------------------------
    // Search

    /**
     * The car's search results for [query]: matching playlists from the library, then songs,
     * artists, albums and podcasts from the catalog, each under its own heading.
     */
    suspend fun searchItems(query: String, trackList: suspend (String) -> List<SongsModel>?): List<MediaItem> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<MediaItem>()
        libraryEntries()
            .filter { it.spotifyId != HomeCache.DOWNLOADS_ID && it.spotifyId != HomeCache.CACHED_ID && CarVoice.score(text, it.name) >= 70 }
            .sortedByDescending { CarVoice.score(text, it.name) }
            .take(SEARCH_GROUP)
            .forEach { out += entryFolder(it, Lang.t("In your library")) }
        val listId = CarIds.search(text)
        trackList(listId).orEmpty().take(SEARCH_SONGS).forEachIndexed { index, song -> out += song(song, listId, index, Lang.t("Songs")) }
        val results = search(text) ?: return out
        results.artists.filter { it.name.isNotBlank() }.take(SEARCH_GROUP)
            .forEach { out += artistFolder(it.id, it.name, it.coverUri, Lang.t("Artists")) }
        results.albums.filter { it.name.isNotBlank() }.take(SEARCH_GROUP).forEach { out += albumFolder(it, Lang.t("Albums")) }
        results.shows.filter { it.id.isNotBlank() }.take(SEARCH_GROUP).forEach { show ->
            out += folder(
                CarIds.show(show.id), show.name,
                subtitle = show.publisher,
                cover = show.coverUri,
                group = Lang.t("Podcasts"),
                playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                type = MediaMetadata.MEDIA_TYPE_PODCAST,
            )
        }
        return out
    }

    /** The catalog results for [query], kept for [CACHE_MS] so the songs list and the results agree. */
    private suspend fun search(query: String): SearchResults? {
        val key = query.trim().lowercase()
        synchronized(searches) {
            searches[key]?.takeIf { SystemClock.elapsedRealtime() - it.at < CACHE_MS }?.let { return it.value }
        }
        val results = lastSuccess(repository.searchEverything(query), LOAD_TIMEOUT_MS) ?: return null
        // Without a connection only the downloads answer; the catalog is asked once there is one again.
        if (NetworkNotice.isOffline(context)) return results
        synchronized(searches) {
            searches[key] = Timed(results, SystemClock.elapsedRealtime())
            while (searches.size > MAX_CACHED) searches.remove(searches.keys.first())
        }
        return results
    }

    // ---------------------------------------------------------------------------------------
    // Voice

    /**
     * What to play for the spoken [request], or null when nothing matched. An [ANY][CarVoice.Kind.ANY]
     * request without words is not handled here (the caller resumes or starts Liked Songs).
     */
    suspend fun voice(request: CarVoice.Request): Start? {
        val shuffle = request.shuffle
        val text = request.text
        return when (request.kind) {
            CarVoice.Kind.LIKED -> list(CarIds.LIKED, shuffle, SpotifyPlaybackContext.likedSongs())
            CarVoice.Kind.DOWNLOADS -> list(CarIds.DOWNLOADS, shuffle, null)
            CarVoice.Kind.PLAYLIST -> playlistNamed(text, shuffle, 70) ?: anything(request)
            CarVoice.Kind.ALBUM -> albumNamed(text, request.artist, shuffle) ?: anything(request)
            CarVoice.Kind.ARTIST -> artistNamed(text, shuffle) ?: anything(request)
            CarVoice.Kind.PODCAST -> podcastNamed(text) ?: anything(request)
            CarVoice.Kind.SONG -> songNamed(request) ?: anything(request)
            CarVoice.Kind.ANY -> if (text.isBlank()) null else anything(request)
        }
    }

    /** A library playlist, album or followed artist that the words name closely, else the catalog's best answer. */
    private suspend fun anything(request: CarVoice.Request): Start? {
        val text = request.spoken.ifBlank { request.text }
        if (text.isBlank()) return null
        val shuffle = request.shuffle
        playlistNamed(text, shuffle, 90)?.let { return it }
        val entries = libraryEntries()
        val album = entries.filter { !it.isPlaylist }
        CarVoice.best(text, album.map { it.name }, 90).takeIf { it >= 0 }?.let { index ->
            return list(CarIds.album(album[index].name, album[index].artists), shuffle, null)
        }
        val results = search(text) ?: return null
        val artist = results.artists.firstOrNull()
        if (artist != null && CarVoice.score(text, artist.name) == 100) {
            artistStart(artist.id, artist.name, shuffle)?.let { return it }
        }
        val topAlbum = results.albums.firstOrNull()
        val topSong = results.songs.firstOrNull()
        if (topAlbum != null && CarVoice.score(text, topAlbum.name) >= 90 &&
            (topSong == null || CarVoice.score(text, topSong.title) < CarVoice.score(text, topAlbum.name))
        ) {
            list(CarIds.album(topAlbum.name, topAlbum.artists), shuffle, null)?.let { return it }
        }
        songNamed(request.copy(kind = CarVoice.Kind.SONG, text = request.text.ifBlank { text }))?.let { return it }
        val show = results.shows.firstOrNull()
        if (show != null && CarVoice.score(text, show.name) >= 90) return showStart(show.id)
        return null
    }

    private suspend fun playlistNamed(name: String, shuffle: Boolean, minimum: Int): Start? {
        val playlists = libraryEntries().filter { it.isPlaylist && it.spotifyId != HomeCache.DOWNLOADS_ID && it.spotifyId != HomeCache.CACHED_ID }
        val index = CarVoice.best(name, playlists.map { it.name }, minimum)
        if (index < 0) return null
        val entry = playlists[index]
        return if (entry.spotifyId == HomeCache.LIKED_SONGS_ID) {
            list(CarIds.LIKED, shuffle, SpotifyPlaybackContext.likedSongs())
        } else {
            list(CarIds.playlist(entry.spotifyId), shuffle, contextOfPlaylist(entry.spotifyId))
        }
    }

    private suspend fun albumNamed(name: String, artist: String, shuffle: Boolean): Start? {
        val albums = libraryEntries().filter { !it.isPlaylist }
        val owned = CarVoice.best(name, albums.map { it.name }, 80)
        if (owned >= 0) return list(CarIds.album(albums[owned].name, albums[owned].artists), shuffle, null)
        val results = search(if (artist.isBlank()) name else "$name $artist") ?: return null
        val album = results.albums.maxByOrNull { CarVoice.score(name, it.name) } ?: return null
        return list(CarIds.album(album.name, album.artists), shuffle, null)
    }

    private suspend fun artistNamed(name: String, shuffle: Boolean): Start? {
        val results = search(name)
        val artist = results?.artists?.maxByOrNull { CarVoice.score(name, it.name) } ?: return null
        return artistStart(artist.id, artist.name, shuffle)
    }

    /** An artist's top songs, continuing with radio. */
    private suspend fun artistStart(id: String, name: String, shuffle: Boolean): Start? {
        val listId = CarIds.topTracks(id, name)
        val songs = tracks(listId).orEmpty()
        if (songs.isEmpty()) return null
        return Start(songs, 0, shuffle, null, radio = true, trackList = listId)
    }

    private suspend fun podcastNamed(name: String): Start? {
        val shows = followedShows()
        val followed = CarVoice.best(name, shows.map { it.name }, 80)
        if (followed >= 0) return showStart(shows[followed].id)
        val show = search(name)?.shows?.firstOrNull { it.id.isNotBlank() } ?: return null
        return showStart(show.id)
    }

    /** The newest playable episode of a show, with the older ones after it. */
    private suspend fun showStart(showId: String): Start? {
        val listId = CarIds.show(showId)
        val episodes = tracks(listId).orEmpty()
        if (episodes.isEmpty()) return null
        return Start(episodes, 0, false, null, radio = false, trackList = listId)
    }

    /** The catalog song that best matches the request, continuing with radio. */
    private suspend fun songNamed(request: CarVoice.Request): Start? {
        val spoken = request.spoken.ifBlank { request.text }
        val results = search(spoken)
        val songs = results?.songs.orEmpty()
        if (songs.isEmpty()) return null
        val best = songs.indices.maxByOrNull { index ->
            val song = songs[index]
            val titleScore = maxOf(CarVoice.score(request.text, song.title), CarVoice.score(spoken, song.title))
            val artistScore = if (request.artist.isBlank()) 0 else CarVoice.score(request.artist, song.singer) / 2
            // Earlier results are preferred when the words match equally.
            titleScore * 4 + artistScore * 4 - index
        } ?: 0
        return Start(listOf(songs[best]), 0, false, null, radio = true, trackList = null)
    }

    private suspend fun list(listId: String, shuffle: Boolean, context: SpotifyPlaybackContext?): Start? {
        val songs = tracks(listId).orEmpty()
        if (songs.isEmpty()) return null
        return Start(songs, 0, shuffle, context, radio = true, trackList = listId)
    }

    // ---------------------------------------------------------------------------------------
    // Radio

    /**
     * The songs of the radio station [radio]: the seed song (or the artist's first top song)
     * followed by recommendations, or null when none were found.
     */
    suspend fun station(radio: CarIds.Radio): List<SongsModel>? = withContext(Dispatchers.IO) {
        val seed: SongsModel? = when (radio.seed) {
            CarIds.Seed.TRACK -> null
            CarIds.Seed.ARTIST -> overview(radio.id, radio.title)?.topTracks?.firstOrNull()?.song
        }
        val seedId = seed?.spotifyTrackId?.ifBlank { null } ?: radio.id.takeIf { radio.seed == CarIds.Seed.TRACK }
            ?: return@withContext null
        val recommended = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            runCatching { Offered.songs(context, repository.provideRecommendations(listOf(seedId)), asItIs = true) }.getOrNull()
        }.orEmpty().filter { it.spotifyTrackId != seedId }
        if (recommended.isEmpty()) return@withContext null
        listOfNotNull(seed) + recommended
    }

    // ---------------------------------------------------------------------------------------
    // Items

    /** The media item of [song] shown at row [index] of the track list [parentId]. */
    fun song(song: SongsModel, parentId: String, index: Int, group: String? = null): MediaItem =
        playable(song, com.music.spotui.ui.notification.BrowserLists.mediaId(song, parentId, index), group)

    /** The media item of [song] under [mediaId]. */
    fun playable(song: SongsModel, mediaId: String, group: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.singer)
                    .setAlbumTitle(song.album)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(if (song.url.startsWith("episode:")) MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE else MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setArtworkUri(CarArtwork.uri(context, song.coverUri))
                    .setExtras(extras(group = group, explicit = song.explicit))
                    .build(),
            )
            .build()

    /** The queue entry of [song] for the car's queue (see [CarQueue]). */
    fun queueItem(song: SongsModel, row: Int): MediaItem =
        MediaItem.Builder()
            .setMediaId("queue/$row/${song.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.singer)
                    .setAlbumTitle(song.album)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setArtworkUri(CarArtwork.uri(context, song.coverUri))
                    .build(),
            )
            .build()

    /** The item of the recent root: the stored session's song, resumed when picked. */
    fun resumeItem(song: SongsModel): MediaItem =
        MediaItem.Builder()
            .setMediaId(CarIds.RESUME)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.singer)
                    .setAlbumTitle(song.album)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setArtworkUri(CarArtwork.uri(context, song.coverUri) ?: icon(R.drawable.car_resume))
                    .build(),
            )
            .build()

    private fun action(id: String, title: String, subtitle: String, @DrawableRes iconRes: Int, group: String? = null): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setArtworkUri(icon(iconRes))
                    .setExtras(extras(group = group))
                    .build(),
            )
            .build()

    private fun entryFolder(entry: LibraryEntry, group: String?): MediaItem = when {
        entry.spotifyId == HomeCache.LIKED_SONGS_ID -> folder(
            CarIds.LIKED, Lang.t(entry.name.ifBlank { "Liked Songs" }),
            cover = entry.coverUri.ifBlank { null },
            iconRes = R.drawable.car_liked,
            group = group,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            type = MediaMetadata.MEDIA_TYPE_PLAYLIST,
        )
        entry.spotifyId == HomeCache.DOWNLOADS_ID -> folder(
            CarIds.DOWNLOADS, Lang.t(entry.name.ifBlank { "Downloads" }),
            iconRes = R.drawable.car_tab_downloads,
            group = group,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            type = MediaMetadata.MEDIA_TYPE_PLAYLIST,
        )
        entry.isPlaylist -> folder(
            CarIds.playlist(entry.spotifyId), entry.name,
            subtitle = Lang.t(entry.subtitle),
            cover = entry.coverUri,
            group = group,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            type = MediaMetadata.MEDIA_TYPE_PLAYLIST,
        )
        else -> folder(
            CarIds.album(entry.name, entry.artists), entry.name,
            subtitle = entry.artists.ifBlank { Lang.t(entry.subtitle) },
            cover = entry.coverUri,
            group = group,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            type = MediaMetadata.MEDIA_TYPE_ALBUM,
        )
    }

    private fun homeFolder(item: HomeItem, group: String?): MediaItem? = when (item) {
        is HomeItem.Playlist -> item.id.takeIf { it.isNotBlank() }?.let { id ->
            folder(
                CarIds.playlist(id), item.name,
                subtitle = item.subtitle,
                cover = item.imageUrl,
                group = group,
                playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                type = MediaMetadata.MEDIA_TYPE_PLAYLIST,
            )
        }
        is HomeItem.Album -> item.name.takeIf { it.isNotBlank() }?.let {
            folder(
                CarIds.album(item.name, item.artists), item.name,
                subtitle = item.artists.ifBlank { item.subtitle },
                cover = item.imageUrl,
                group = group,
                playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
                type = MediaMetadata.MEDIA_TYPE_ALBUM,
            )
        }
        is HomeItem.Artist -> item.name.takeIf { it.isNotBlank() }?.let { artistFolder(item.id, item.name, item.imageUrl, group) }
        HomeItem.LikedSongs -> likedFolder(group)
    }

    private fun albumFolder(album: AlbumsModel, group: String?): MediaItem =
        folder(
            CarIds.album(album.name, album.artists), album.name,
            subtitle = listOf(album.artists, album.time).filter { it.isNotBlank() }.joinToString(" • "),
            cover = album.coverUri,
            group = group,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            type = MediaMetadata.MEDIA_TYPE_ALBUM,
        )

    private fun artistFolder(id: String, name: String, cover: String, group: String?): MediaItem =
        folder(
            CarIds.artist(id, name), name,
            cover = cover,
            iconRes = R.drawable.car_artists,
            group = group,
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            type = MediaMetadata.MEDIA_TYPE_ARTIST,
        )

    /**
     * A browsable folder. [cover] is a cover address and [iconRes] a drawable used when there is no
     * cover. [browsable] and [playable] are the content styles of its children, [group] the
     * heading it is listed under.
     */
    fun folder(
        id: String,
        title: String,
        subtitle: String = "",
        cover: String? = null,
        @DrawableRes iconRes: Int = 0,
        group: String? = null,
        browsable: Int = 0,
        playable: Int = 0,
        type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    ): MediaItem {
        val art = CarArtwork.uri(context, cover) ?: if (iconRes != 0) icon(iconRes) else null
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .apply { if (subtitle.isNotBlank()) setSubtitle(subtitle) }
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(type)
                    .setArtworkUri(art)
                    .setExtras(extras(group = group, browsable = browsable, playable = playable))
                    .build(),
            )
            .build()
    }

    private fun extras(group: String? = null, browsable: Int = 0, playable: Int = 0, explicit: Boolean = false): Bundle? {
        if (group == null && browsable == 0 && playable == 0 && !explicit) return null
        return Bundle().apply {
            group?.let { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) }
            if (browsable != 0) putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, browsable)
            if (playable != 0) putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, playable)
            if (explicit) putLong(MediaConstants.EXTRAS_KEY_IS_EXPLICIT, 1L)
        }
    }

    /** The `android.resource://` address of the drawable [id], which the car tints itself. */
    fun icon(@DrawableRes id: Int): Uri {
        val resources = context.resources
        return Uri.Builder()
            .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(resources.getResourcePackageName(id))
            .appendPath(resources.getResourceTypeName(id))
            .appendPath(resources.getResourceEntryName(id))
            .build()
    }

    // ---------------------------------------------------------------------------------------
    // Loading

    /**
     * Starts loading what the first screens show (the library, Liked Songs, the Home feed and the
     * followed shows) so the car's first browse does not wait for the network.
     */
    suspend fun prewarm() = coroutineScope {
        val started = SystemClock.elapsedRealtime()
        listOf(
            async { libraryEntries() },
            async { lastSuccess(repository.provideHomeFeed(), LOAD_TIMEOUT_MS) },
            async { followedShows() },
        ).awaitAll()
        Log.i(TAG, "Car library loaded ahead in ${SystemClock.elapsedRealtime() - started} ms")
    }

    private suspend fun libraryEntries(): List<LibraryEntry> = withContext(Dispatchers.IO) {
        val entries = lastSuccess(repository.provideLibrary(), LOAD_TIMEOUT_MS).orEmpty()
        // On a phone the Library page does this.
        if (inCar) LibraryRecents.loaded(context, entries)
        withSmart(context, entries)
    }

    private suspend fun overview(id: String, name: String): ArtistOverviewModel? = withContext(Dispatchers.IO) {
        val key = id.ifBlank { name.lowercase() }
        synchronized(overviews) {
            overviews[key]?.takeIf { SystemClock.elapsedRealtime() - it.at < CACHE_MS }?.let { return@withContext it.value }
        }
        val loaded = lastSuccess(repository.provideArtistOverview(name, id), LOAD_TIMEOUT_MS)
            ?: return@withContext null
        synchronized(overviews) {
            overviews[key] = Timed(loaded, SystemClock.elapsedRealtime())
            while (overviews.size > MAX_CACHED) overviews.remove(overviews.keys.first())
        }
        loaded
    }

    private companion object {
        const val TAG = "SpotishitCar"
        const val HOME_RECENTS = 8
        const val HOME_SHELVES = 6
        const val HOME_PER_SHELF = 10
        const val ARTIST_TOP = 10
        const val ARTIST_ALBUMS = 20
        const val NEW_EPISODE_SHOWS = 8
        const val NEW_EPISODES = 20
        const val SEARCH_GROUP = 5
        const val SEARCH_SONGS = 20
        const val CACHE_MS = 5 * 60_000L
        const val MAX_CACHED = 6
        const val LOAD_TIMEOUT_MS = 20_000L
    }
}

/**
 * Runs a (possibly paged) response flow and returns its final data. Only the latest success is held,
 * not every partial page list the flow emits on the way. After [withinMs] the flow is ended and what
 * it has emitted so far is returned: a stored list comes first, and a slow connection must not leave
 * the car without it.
 */
internal suspend fun <T> lastSuccess(flow: Flow<Response<T>>, withinMs: Long = Long.MAX_VALUE): T? {
    var last: T? = null
    withTimeoutOrNull(withinMs) {
        runCatching { flow.collect { response -> if (response is Response.Success<T>) last = response.data } }
    }
    return last
}
