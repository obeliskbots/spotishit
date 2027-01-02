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

package com.music.spotui.ui.notification

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.music.spotui.auto.CarDevice
import com.music.spotui.auto.CarIds
import com.music.spotui.auto.CarSearches
import com.music.spotui.auto.CarSignIn
import com.music.spotui.auto.CarTree
import com.music.spotui.auto.CarVoice
import com.music.spotui.auto.carPage
import com.music.spotui.auto.contextOfPlaylist
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SessionStartup
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.play.Reason
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The library as a car or another media browser sees it: the tree with its track lists, the search, and
 * the lists, stations and voice requests that start playback. The session's requests come in on the main
 * thread. What they start is started here; the session is given no items for it (see the player wrapper
 * of [PlaybackService]). A browser is named by its uid and package.
 */
internal class CarLibrary(
    private val context: Context,
    repository: AppRepository,
    private val state: CurrentSongState,
    private val serviceScope: CoroutineScope,
    /** Called when the car's radio button changes its state. */
    private val buttonsChanged: () -> Unit,
) {
    private val app = context.applicationContext

    /**
     * Track lists most recently browsed by a media browser (for example Android Auto). A picked
     * song and its queue are looked up here; only the last few lists are kept, so browsing many
     * playlists does not keep every one of them in memory, and a pick from an evicted list loads
     * that list again. The scope is the account data generation, which changes with every
     * sign-in, sign-out and language change (see HomeCache.retireAccount), so lists of a
     * previous account or language are never shown or started. Reading it is a memory read, so
     * the scope checks on the main thread do no disk work.
     */
    private val browsedLists = BrowserLists(
        BROWSED_LISTS,
        scope = { HomeCache.generation().toString() },
        load = { parentId -> tree.tracks(parentId) },
    )

    /** Whether the car's own screens show the library. */
    private val inCar = CarDevice.isCar(app)

    /** The Android Auto library tree and the lookups behind car search and voice requests. */
    val tree by lazy { CarTree(app, repository) }

    /** The running load of what the car's first screens show (see [prewarm]). */
    private var prewarming: Job? = null
    private var lastPrewarmMs = 0L

    /** The latest search results of each car browser ("uid/package"). */
    private val searches = CarSearches()

    /** The list choice whose queue is a song radio started with the car's radio button. */
    private var radioChoice = -1L

    /** True while the queue is the station that the car's radio button started. */
    val radioOn: Boolean get() = radioChoice == state.latestUserChoice()

    /**
     * Records a choice of the car, which starts once its songs are loaded. A station that plays goes on
     * until then, also when nothing is found for the choice, so its button stays on.
     */
    private fun noteChoice(): Long {
        val station = radioOn
        val choice = state.noteUserChoice()
        if (station) radioChoice = state.latestUserChoice()
        return choice
    }

    /** Drops the browsed lists as soon as the account data is retired, so they are not kept in memory. */
    val dropLists = Runnable { browsedLists.clear() }

    /** Forgets what [browser] searched for. */
    fun forget(browser: String) = searches.remove(browser)

    /** Drops every list and search result. */
    fun clear() {
        browsedLists.clear()
        searches.clear()
    }

    /** The song a resume plays: the selected row of the queue, after the stored session is read. */
    private fun resumeSong(): SongsModel? {
        if (state.queue.value.isEmpty()) SessionStartup.restore(context, state)
        val queue = state.queue.value
        val index = state.songIndex.value
        val songId = state.songId.value
        return queue.getOrNull(index)?.takeIf { it.id == songId } ?: queue.firstOrNull { it.id == songId }
    }

    /**
     * Starts loading what the car's first screens show (library, Home feed, followed shows and
     * Liked Songs), at most once a minute, so browsing does not wait for the network when the
     * car connects.
     */
    fun prewarm() {
        val now = SystemClock.elapsedRealtime()
        if (prewarming?.isActive == true || now - lastPrewarmMs < PREWARM_INTERVAL_MS) return
        lastPrewarmMs = now
        prewarming = serviceScope.launch {
            runCatching { tree.prewarm() }
            runCatching { browsedLists.reload(CarIds.LIKED) }
        }
    }

    // ----------------------------------------------------------------------------------------
    // What a browser is shown

    /** The root of the tree, or of the one song a car offers to resume when it connects. */
    fun root(params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
        // A browser asking for the root is about to show the library; what its first screens
        // show starts loading now.
        prewarm()
        // The recent root holds the last song, which a car offers to resume when it connects.
        if (params?.isRecent == true) {
            if (resumeSong() == null) {
                return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(LibraryResult.ofItem(tree.recentRoot(), params))
        }
        val rootParams = LibraryParams.Builder()
            .setExtras(tree.rootExtras())
            .setOffline(params?.isOffline == true)
            .setSuggested(params?.isSuggested == true)
            .build()
        return Futures.immediateFuture(LibraryResult.ofItem(tree.root(), rootParams))
    }

    /** One page of the rows of the folder or track list [parentId], for the browser [owner]. */
    fun children(owner: String, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
        // The car's own screen shows this message with its button in place of the library.
        if (inCar && parentId == CarIds.ROOT && CarSignIn.needed(app)) return@future CarSignIn.ask(app)
        // Browsers that ask for pages get only the requested page; later pages of a track
        // list reuse the list loaded for the first page. Browsers that do not page (page
        // size Int.MAX_VALUE) get the whole list as before. Rows are turned into media
        // items only for the requested page.
        // The later pages of one browser come from the list it loaded for its first page.
        val paged = page >= 0 && pageSize in 1 until Int.MAX_VALUE
        // Read before any list is loaded; rows loaded or built across an account change are
        // not returned (see the check below).
        val scopeAtStart = browsedLists.scopeNow()
        val songs = if (CarIds.isTrackList(parentId)) {
            if (paged && page > 0) browsedLists.listOf(parentId, owner) else browsedLists.reload(parentId, owner)
        } else {
            null
        }
        // The song the recent root offers is read here, on the main thread, where the stored
        // session may be restored.
        val resumable = if (parentId == CarIds.RECENT) resumeSong() else null
        // Folder lists are loaded and media items are built off the main thread, and song
        // rows only for the rows that are returned. A track list starts with its Shuffle row.
        val shown = withContext(Dispatchers.Default) {
            if (songs != null) {
                val lead = tree.lead(parentId, songs)
                val range = BrowserLists.pageRange(lead.size + songs.size, page, pageSize)
                range.map { row ->
                    if (row < lead.size) lead[row] else tree.song(songs[row - lead.size], parentId, row - lead.size)
                }
            } else {
                val all = tree.nodes(
                    parentId,
                    trackList = { listId -> browsedLists.reload(listId, owner) },
                    resume = { resumable },
                )
                val range = BrowserLists.pageRange(all.size, page, pageSize)
                range.map { all[it] }
            }
        }
        // A sign-in, sign-out or language change while the rows were loaded or built: the
        // rows belong to the previous account, so the browser gets an empty page and asks
        // again when it next shows the folder.
        if (!browsedLists.inScope(scopeAtStart)) return@future LibraryResult.ofItemList(ImmutableList.of<MediaItem>(), params)
        LibraryResult.ofItemList(ImmutableList.copyOf(shown), params)
    }

    /** The row [mediaId]. */
    fun item(mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = future {
        val pick = browsedLists.resolve(mediaId)
        val parentId = BrowserLists.parse(mediaId)?.parentId
        if (pick != null) {
            val item = if (parentId != null) {
                tree.song(pick.song, parentId, pick.index)
            } else {
                tree.playable(pick.song, "song/${pick.song.id}")
            }
            LibraryResult.ofItem(item, null)
        } else {
            // A folder, a tab, or one of the rows that start something.
            val item = if (mediaId == CarIds.RESUME) resumeSong()?.let(tree::resumeItem) else tree.item(mediaId)
            if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }
    }

    /** Searches for [query]; [found] is told the number of results, which [searchResult] then hands out. */
    fun search(owner: String, query: String, found: (Int) -> Unit) {
        serviceScope.launch {
            val items = runCatching {
                withContext(Dispatchers.Default) {
                    tree.searchItems(query) { listId -> browsedLists.reload(listId, owner) }
                }
            }.getOrDefault(emptyList())
            searches.found(owner, query, items)
            found(items.size)
        }
    }

    /** One page of what was found for [query]. */
    fun searchResult(owner: String, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
        val items = searches.page(owner, query, page)
            ?: withContext(Dispatchers.Default) {
                tree.searchItems(query) { listId -> browsedLists.reload(listId, owner) }
            }.also { searches.shown(owner, query, it) }
        val range = BrowserLists.pageRange(items.size, page, pageSize)
        LibraryResult.ofItemList(ImmutableList.copyOf(range.map { items[it] }), params)
    }

    // ----------------------------------------------------------------------------------------
    // What a browser starts

    /**
     * Starts the row at [startIndex] of [mediaItems], which a browser asks the session to play.
     * [fromCar]: a music list goes on with song radio when it ends.
     */
    fun start(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long, fromCar: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val requested = mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull()
        val requestedId = requested?.mediaId.orEmpty()
        // The car's own items: a Shuffle row, a radio station, the resume item, and requests
        // without a media id, which are voice requests ("play ... on Spotishit").
        if (requestedId == CarIds.RESUME) return resumeFromCar()
        CarIds.parseShuffle(requestedId)?.let { listId -> return startShuffled(listId) }
        CarIds.parseRadio(requestedId)?.let { radio -> return startRadio(radio) }
        if (requested != null && requestedId.isEmpty() && requested.requestMetadata.searchQuery != null) {
            return startVoiceRequest(requested.requestMetadata.searchQuery, requested.requestMetadata.extras)
        }
        // The media id names the list the song was shown in; a list that is no longer
        // held is loaded again, so the pick starts the list the listener browsed. A request
        // without a media id this service issued starts nothing and is not counted as a
        // choice, so it cannot cancel a pick that is still loading. The choice is recorded
        // here, when the request arrives on the main thread, before the coroutine that
        // handles it is dispatched, so a choice made after the request wins over it.
        val valid = requested != null && BrowserLists.parse(requested.mediaId) != null
        val choice = if (valid) noteChoice() else -1L
        // The account the request was made under is read beside the choice, so an account
        // change before the coroutine runs cannot make another account's list the pick's.
        val scopeAtPick = if (valid) browsedLists.scopeNow() else ""
        return future { startPick(requested, valid, choice, scopeAtPick, startPositionMs, fromCar) }
    }

    /** What the system resumes after a restart: described for display, or started by the play request that follows. */
    fun resumption(isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val song = resumeSong()
        // For playback, the session's play request that follows resumes the stored song at
        // its stored position (SongPlayer.play). For display (the system's media controls
        // after a restart) the song is described without starting anything.
        if (isForPlayback || song == null) return Futures.immediateFuture(nothingToSet())
        return Futures.immediateFuture(
            MediaSession.MediaItemsWithStartPosition(listOf(tree.playable(song, CarIds.RESUME)), 0, C.TIME_UNSET),
        )
    }

    /**
     * The car's radio button: the current [song] keeps playing and a song radio station seeded with
     * it follows in the queue, continuing with more radio when it ends. Pressed again while the
     * station plays, it starts a new station from the song that is playing then.
     */
    fun startSongRadio(song: SongsModel, queueChanged: () -> Unit) {
        val seed = song.spotifyTrackId
        if (seed.isBlank()) {
            Log.i(TAG, "Song radio: the current song has no catalog id")
            return
        }
        val choice = noteChoice()
        serviceScope.launch {
            val station = tree.station(CarIds.Radio(CarIds.Seed.TRACK, seed, song.title)).orEmpty()
                .filter { it.id != song.id }
            if (station.isEmpty()) {
                Log.i(TAG, "Song radio: no station found")
                return@launch
            }
            // Another choice was made while the station loaded, or the song changed: nothing changes.
            if (!state.isLatestPendingChoice(choice) || state.songId.value != song.id) return@launch
            state.replaceQueueByUser(listOf(song) + station)
            state.updateSongState(
                song.coverUri,
                song.title,
                song.singer,
                state.playingState.value,
                song.id,
                0,
                song.album,
            )
            state.continueWithRadio(song.title)
            radioChoice = state.latestUserChoice()
            Log.i(TAG, "Song radio: ${station.size} songs follow the current song")
            buttonsChanged()
            queueChanged()
        }
    }

    /** No items for the session to set: the service starts playback itself (see the player wrapper). */
    private fun nothingToSet(): MediaSession.MediaItemsWithStartPosition =
        MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)

    /**
     * The resume item of the recent root: the stored session is read when nothing is queued,
     * and the session's play request that follows resumes it where it stopped.
     */
    private fun resumeFromCar(): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        resumeSong()
        return Futures.immediateFuture(nothingToSet())
    }

    /** A Shuffle row: the track list [listId] in random order, continuing with radio at its end. */
    private fun startShuffled(listId: String): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val choice = noteChoice()
        val scope = browsedLists.scopeNow()
        return future {
            val songs = browsedLists.listOf(listId) ?: browsedLists.reload(listId).orEmpty()
            val music = CarIds.parseShow(listId) == null && listId != CarIds.NEW_EPISODES
            val start = CarTree.Start(songs, 0, shuffle = true, context = contextOf(listId), radio = music, trackList = listId)
            startList(start, choice, scope)
            nothingToSet()
        }
    }

    /** A radio item: the station's songs, continuing with more radio when they end. */
    private fun startRadio(radio: CarIds.Radio): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val choice = noteChoice()
        val scope = browsedLists.scopeNow()
        return future {
            val songs = tree.station(radio).orEmpty()
            if (startList(CarTree.Start(songs, 0, radio = true), choice, scope)) {
                val kind = if (radio.seed == CarIds.Seed.TRACK) "track" else "artist"
                val from = listOf(Reason(Reason.RADIO, radio.title, "spotify:$kind:${radio.id}"))
                state.noteReasons(songs) { from }
                radioChoice = state.latestUserChoice()
                buttonsChanged()
            } else if (songs.isEmpty()) {
                Log.i(TAG, "Radio: no station found")
            }
            nothingToSet()
        }
    }

    /**
     * A voice request ("play my road trip playlist", "shuffle Liked Songs"). The words are
     * matched against the library first and the catalog second (see [CarTree.voice]); "play
     * music" resumes the last song, or starts Liked Songs when nothing is stored. The
     * request itself is not logged.
     */
    private fun startVoiceRequest(query: String?, extras: Bundle?): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val request = CarVoice.parse(
            query,
            focus = extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS),
            title = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
            artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST),
            album = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM),
            // The value of MediaStore.EXTRA_MEDIA_PLAYLIST, which the platform deprecated; assistants still send it.
            playlist = extras?.getString("android.intent.extra.playlist"),
        )
        Log.i(TAG, "Voice request: kind=${request.kind} shuffle=${request.shuffle}")
        val general = request.kind == CarVoice.Kind.ANY && request.text.isBlank()
        // "Play music" with something to resume: the session's play request that follows
        // resumes it, unless shuffle was asked for.
        if (general && !request.shuffle && resumeSong() != null) return Futures.immediateFuture(nothingToSet())
        val choice = noteChoice()
        val scope = browsedLists.scopeNow()
        return future {
            val start = if (general) {
                tree.voice(request.copy(kind = CarVoice.Kind.LIKED))
            } else {
                tree.voice(request)
            }
            if (start == null) {
                Log.i(TAG, "Voice request: nothing matched")
            } else {
                startList(start, choice, scope)
            }
            nothingToSet()
        }
    }

    /**
     * Starts the browser pick [requested] when it is [valid], [choice] is still the latest
     * and the account scope is still [scopeAtPick]. A positive [startPositionMs] is where
     * the song starts; otherwise it starts at the beginning.
     */
    private suspend fun startPick(
        requested: MediaItem?,
        valid: Boolean,
        choice: Long,
        scopeAtPick: String,
        startPositionMs: Long,
        fromCar: Boolean,
    ): MediaSession.MediaItemsWithStartPosition {
        val picked = if (valid && browsedLists.inScope(scopeAtPick)) {
            requested?.let { browsedLists.resolve(it.mediaId) }
        } else {
            null
        }
        // Loading an evicted list can take a while. The pick is dropped when the listener
        // chose something else meanwhile (another browser pick, a widget pick, a list
        // started on the phone, or a queue row, Next, Previous or another start the listener
        // asked for; see CurrentSongState.isLatestPendingChoice), or when the account
        // changed. The check and the queue change run on the main thread without a pause.
        if (picked != null && state.isLatestPendingChoice(choice) && browsedLists.inScope(scopeAtPick)) {
            val song = picked.song
            val queue = picked.list
            // A browser pick starts the browsed list. A music list started from the car
            // continues with song radio when it ends.
            val parentId = requested?.let { BrowserLists.parse(it.mediaId)?.parentId }.orEmpty()
            state.replaceQueueByUser(queue, contextOf(parentId))
            carPage(app, parentId, queue)?.let(state::nameStartedList)
            val index = picked.index
            state.updateSongState(
                song.coverUri,
                song.title,
                song.singer,
                true,
                song.id,
                index,
                song.album,
            )
            // The pick is a new start chosen by the listener, so a position stored earlier
            // for the same song is not taken; a position the request names is.
            if (startPositionMs > 0L) SongPlayer.handOverStart(song.url, startPositionMs)
            if (fromCar && CarIds.parseShow(parentId) == null && parentId != CarIds.NEW_EPISODES) {
                state.continueWithRadio()
            }
            SongPlayer.markNextPlayOrigin("user")
            SongPlayer.playSong(song.url, app)
        }
        return nothingToSet()
    }

    /** The catalog context of the track list [listId], for lists the web player can also name. */
    private fun contextOf(listId: String): SpotifyPlaybackContext? = when {
        listId == CarIds.LIKED -> SpotifyPlaybackContext.likedSongs()
        CarIds.parsePlaylist(listId) != null -> contextOfPlaylist(CarIds.parsePlaylist(listId)!!)
        else -> null
    }

    /**
     * Starts [start] when [choice] is still the latest choice and the account scope is still
     * [scope]: the list in order from its row, or shuffled, continuing with song radio at its end
     * when [CarTree.Start.radio] is set. Runs on the main thread. Returns false when nothing started.
     */
    private fun startList(start: CarTree.Start, choice: Long, scope: String): Boolean {
        if (!state.isLatestPendingChoice(choice) || !browsedLists.inScope(scope)) return false
        if (start.songs.isEmpty()) return false
        val song: SongsModel
        val index: Int
        if (start.shuffle) {
            song = state.startShuffled(start.songs, start.context) ?: return false
            index = state.queue.value.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        } else {
            state.replaceQueueByUser(start.songs, start.context)
            val queue = state.queue.value
            var row = start.index.coerceIn(queue.indices)
            if (row == 0) {
                val playable = PlaybackTransitionGuard.firstPlayableIndex(queue, PlaybackTransitionGuard.skipUnavailable(), state.leftOut)
                if (playable >= 0) row = playable
            }
            index = row
            song = queue[row]
        }
        start.trackList?.let { carPage(app, it, start.songs) }?.let(state::nameStartedList)
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
        if (start.radio) state.continueWithRadio()
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, app)
        return true
    }

    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        serviceScope.launch {
            try {
                result.set(block())
            } catch (error: Exception) {
                result.setException(error)
            }
        }
        return result
    }

    private companion object {
        const val TAG = "SpotishitCar"
        /** Number of browsed track lists kept for picks from a media browser. */
        const val BROWSED_LISTS = 4
        const val PREWARM_INTERVAL_MS = 60_000L
    }
}
