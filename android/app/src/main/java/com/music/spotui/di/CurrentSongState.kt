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

package com.music.spotui.di

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import com.music.spotui.MyApplication
import com.music.spotui.additions.Additions
import com.music.spotui.additions.LikedAdditions
import com.music.spotui.data.api.LyricsApi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.HistoryEntry
import com.music.spotui.data.preferences.QueueDetails
import com.music.spotui.data.preferences.addListeningHistory
import com.music.spotui.data.preferences.saveLastPlayback
import com.music.spotui.dj.DjHook
import com.music.spotui.play.LocalShuffle
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlaybackTransport
import com.music.spotui.threads.Workers
import com.music.spotui.tvsync.TvMode
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The repeat mode. [OFF] plays the list once and stops after its last song. [LIST] starts the
 * list again from its first playable song after the last one. [ONCE] replays the current song
 * one more time and then switches repeat off. [ON] replays the current song until repeat is
 * changed. The names are stored with the playback session and sent to a paired TV, so they are
 * kept as they are; builds that do not know [LIST] ignore it.
 */
enum class TrackRepeat(val label: String) {
    OFF("Repeat off"),
    LIST("Repeat list"),
    ONCE("Repeat once"),
    ON("Repeat track");

    /** The next mode in the order the repeat button steps through. */
    fun next(): TrackRepeat = entries[(ordinal + 1) % entries.size]

    /** True when the current song plays again after it ends ([ONCE] or [ON]). */
    val repeatsTrack: Boolean get() = this == ONCE || this == ON
}

/**
 * The app-wide now-playing state: current track metadata, the queue it was started from,
 * shuffle, repeat and like flags, and the Spotify context the queue came from.
 *
 * Every field is observable through Compose [State]. Queue changes are forwarded to
 * [SongPlayer] so its resolvers know each track's query, Spotify id, explicit flag, duration
 * and metadata. Track changes are persisted by [saveLastPlayback] and recorded in the
 * listening history, and on a TV the lyrics are fetched in the background.
 */
@Singleton
class CurrentSongState @Inject constructor() {
    init {
        shared = this
    }

    companion object {
        /**
         * The app's instance, for drawing code outside dependency injection (the bars on the
         * current track row read [preparingState] from it). Null until the instance is created.
         */
        @Volatile
        var shared: CurrentSongState? = null
            private set
    }

    /** Whether the app shows its TV pages, asked once: it does not change while the app runs. */
    private val tvInterface by lazy { TvMode.isTv(MyApplication.instance) }

    private val _title: MutableState<String> = mutableStateOf("")
    val title: State<String> get() = _title

    private val _album: MutableState<String> = mutableStateOf("")
    /** What the song was started from: the name of its list, such as a playlist, or its album. */
    val album: State<String> get() = _album

    private val _songAlbum: MutableState<String> = mutableStateOf("")
    /** The album the song belongs to, for the media session, lyrics and the listening history. */
    val songAlbum: State<String> get() = _songAlbum

    private val _singer: MutableState<String> = mutableStateOf("")
    val singer: State<String> get() = _singer

    private val _coverUri: MutableState<String> = mutableStateOf("")
    val coverUri: State<String> get() = _coverUri

    private val _playingState: MutableState<Boolean> = mutableStateOf(false)
    val playingState: State<Boolean> get() = _playingState

    private val _preparingState: MutableState<Boolean> = mutableStateOf(false)
    val preparingState: State<Boolean> get() = _preparingState

    private val _songIndex: MutableState<Int> = mutableStateOf(0)
    val songIndex: State<Int> get() = _songIndex

    private val _songId: MutableState<Int> = mutableStateOf(0)
    val songId: State<Int> get() = _songId

    // The list the user is playing (album tracks, search results, liked songs, ...).
    // Next and previous operate on this list.
    private val _queue: MutableState<List<SongsModel>> = mutableStateOf(emptyList())
    val queue: State<List<SongsModel>> get() = _queue

    private val _spotifyPlaybackContext: MutableState<SpotifyPlaybackContext?> = mutableStateOf(null)
    val spotifyPlaybackContext: State<SpotifyPlaybackContext?> get() = _spotifyPlaybackContext

    private val _startedList: MutableState<SpotifyPlaybackContext?> = mutableStateOf(null)

    /**
     * The playlist or Liked Songs the queue was started from, or null when there is none.
     * [spotifyPlaybackContext] stands for the order of the queue as well, so it is empty while the
     * queue is shuffled or was edited; the list the music was started from stays the same then.
     */
    val startedFrom: SpotifyPlaybackContext? get() = _startedList.value ?: _spotifyPlaybackContext.value

    /** The list the current song belongs to; null as well while a song plays that Autoplay added after it. */
    val playingFrom: SpotifyPlaybackContext? get() = startedFrom.takeUnless { isRecommended(_songId.value) }

    private val _recommended: MutableState<Set<Int>> = mutableStateOf(emptySet())

    /** True when Autoplay added the song [id] after the end of the list. */
    fun isRecommended(id: Int): Boolean = id in _recommended.value

    /** Records that Autoplay adds [songs] after the end of the list. */
    fun noteRecommended(songs: List<SongsModel>) {
        _recommended.value += songs.map { it.id }
    }

    private val _radio: MutableState<String?> = mutableStateOf(null)

    /**
     * Set while the queue goes on with song radio at its end, whatever the Autoplay switch says:
     * the title of the song whose radio it is, or "" for a list started from the car.
     */
    val radio: String? get() = _radio.value

    private val _phoneList: MutableState<PhoneList?> = mutableStateOf(null)

    /** The list kept on the phone that the queue was started from, or null when it is no such list. */
    val phoneList: PhoneList? get() = _phoneList.value

    /** Names the list that was just started, one that is kept on the phone. */
    fun nameStartedList(list: PhoneList) {
        _phoneList.value = list
    }

    /**
     * Records that the queue is now the list [context], or no such list when it is null, and
     * whether it goes on with song [radio] (see [CurrentSongState.radio]).
     */
    fun noteStartedList(context: SpotifyPlaybackContext?, radio: String? = null) {
        _startedList.value = context?.takeIf { it.isSupported() }
        _phoneList.value = null
        _recommended.value = emptySet()
        _radio.value = radio
        DjHook.listStarted()
    }

    /** Lets the list that was just started go on with song radio, as the radio of the song [title] when one is given. */
    fun continueWithRadio(title: String = "") {
        _radio.value = title
        persistCurrentPlaybackSession()
    }

    /** How many songs after the current one were added by hand; [PlaybackQueue] sets it with the queue. */
    @Volatile
    private var addedByHand = 0

    val shuffle: MutableState<Boolean> = mutableStateOf(false)
    private val _trackRepeat = mutableStateOf(TrackRepeat.OFF)
    val trackRepeat: State<TrackRepeat> get() = _trackRepeat
    /** True while the current song repeats ([TrackRepeat.ONCE] or [TrackRepeat.ON]); Repeat list does not count. */
    val repeat: State<Boolean> = derivedStateOf { _trackRepeat.value.repeatsTrack }

    /** True while Repeat list is on, so the end of the list starts it again. */
    val repeatList: Boolean get() = _trackRepeat.value == TrackRepeat.LIST
    val likeState: MutableState<Boolean> = mutableStateOf(false)

    // The queue in its original order, kept while shuffle is on, so that
    // [startOrdered] and [restoreQueue] can reset it.
    private var unshuffledQueue: List<SongsModel>? = null

    /** Sets whether the player is preparing a track. */
    fun updatePreparingState(preparing: Boolean) {
        // While a paired TV is the output the phone prepares nothing, so no spinner is shown.
        _preparingState.value = preparing && !com.music.spotui.tvsync.TvCast.active && !com.music.spotui.cast.SpeakerCast.active &&
            !com.music.spotui.connect.RemoteFollow.live
    }

    /**
     * Starts playback of [songs] in their given order and returns the first song, or null when
     * [songs] is empty. The local shuffle tracker is notified with shuffle off.
     */
    fun startOrdered(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null): SongsModel? {
        // An empty list starts nothing: it is not counted as a choice, and the queue and the
        // shuffle tracker stay as they are.
        if (songs.isEmpty()) return null
        countListChoice()
        noteStartedList(context)
        val first = startOrderedInternal(songs, context)
        LocalShuffle.noted(this, false, songs)
        return first
    }

    /**
     * Starts shuffled playback of [songs] and returns the first song of the shuffled queue, or null
     * when [songs] is empty. The local shuffle tracker is notified with shuffle on.
     */
    fun startShuffled(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null): SongsModel? {
        // An empty list starts nothing (see startOrdered).
        if (songs.isEmpty()) return null
        countListChoice()
        noteStartedList(context)
        val first = startShuffledInternal(songs, context)
        LocalShuffle.noted(this, true, songs)
        return first
    }

    /**
     * Records a shuffle change. The shuffle transition itself is handled by the local shuffle
     * tracker, so this method only forwards the request. [newShuffleState] is kept for callers.
     */
    @Suppress("UNUSED_PARAMETER")
    fun updateShuffleState(newShuffleState: Boolean) {
        LocalShuffle.legacy(this)
    }

    /**
     * Updates the now-playing metadata for the track [songId] at [songIndex] of the queue.
     * [playingState] is the requested state, which [PlaybackTransport] may correct.
     * Listeners in [LocalShuffle], [PlaybackQueue] and [DjHook] are notified after the update.
     */
    fun updateSongState(
        coverUri: String,
        title: String,
        singer: String,
        playingState: Boolean,
        songId: Int,
        songIndex: Int,
        album: String,
    ) {
        applySongState(coverUri, title, singer, playingState, songId, songIndex, album)
        LocalShuffle.onSong(this, songId)
        PlaybackQueue.started(this, songId)
        DjHook.song(this, songId)
    }

    /**
     * Replaces the artist line of the playing item [songId] without treating it as a new song.
     * Live radio uses it for the title a station sends with its stream. Does nothing when another
     * item is playing.
     */
    fun updateNowOnAir(songId: Int, singer: String) {
        if (_songId.value != songId || _singer.value == singer) return
        _singer.value = singer
    }

    /**
     * Replaces the queue with [songs] and forwards each track's metadata to [SongPlayer] and
     * [LyricsApi]. [context] is kept only when it is a supported Spotify context.
     */
    fun updateQueue(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null) {
        if (setQueue(songs, context)) persistCurrentPlaybackSession()
    }

    /**
     * Replaces the queue, the selected index (when [index] is 0 or more) and, when [shuffle] is
     * not null, the shuffle flag together, and saves the session once. The shuffle tracker uses
     * it, so a reordered queue and its flag are never stored in separate records. [songs] null
     * keeps the queue. The first [addedByHand] songs after the current one were added by hand.
     */
    fun applyQueueState(
        songs: List<SongsModel>?,
        context: SpotifyPlaybackContext?,
        index: Int,
        shuffle: Boolean?,
        addedByHand: Int = 0,
    ) {
        if (songs != null) setQueue(songs, context, addedByHand)
        if (index >= 0) _songIndex.value = index
        if (shuffle != null) this.shuffle.value = shuffle
        persistCurrentPlaybackSession()
    }

    /** The queue row of the song at [url], or -1. */
    fun rowOf(url: String): Int = row { it.url == url }

    /** The queue row of the current song, or -1. */
    fun currentRow(): Int = row { it.id == _songId.value }

    /** The selected row when [matches] is true for its song, because a list can hold a song more than once; else the first such row. */
    private inline fun row(matches: (SongsModel) -> Boolean): Int {
        val songs = _queue.value
        val selected = _songIndex.value
        return if (songs.getOrNull(selected)?.let(matches) == true) selected else songs.indexOfFirst(matches)
    }

    /** Selects the queue row [index] without saving the session, after the rows around it moved. */
    fun selectIndex(index: Int) {
        _songIndex.value = index
    }

    /** Sets the queue without saving the session. Returns false when nothing changed. */
    private fun setQueue(songs: List<SongsModel>, context: SpotifyPlaybackContext?, byHand: Int = 0): Boolean {
        addedByHand = byHand
        // Spotify is told of a playlist only while the queue holds nothing but its own songs.
        val nextContext = context?.takeIf { it.isSupported() && !Additions.touches(it.id, songs) && !LikedAdditions.touches(it, songs) }
        if (_queue.value === songs && _spotifyPlaybackContext.value == nextContext) return false
        // Remember known covers and fill any blank covers already known in memory. The list is
        // copied only when the first cover is filled.
        var enriched: MutableList<SongsModel>? = null
        songs.forEachIndexed { index, song ->
            val sid = ArtworkBackfill.extractSpotifyTrackId(song)
            if (song.coverUri.isNotBlank()) {
                if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, song.coverUri)
            } else if (sid.isNotEmpty()) {
                val known = ArtworkBackfill.peekMemory(sid)
                if (known.isNotEmpty()) {
                    val copy = enriched ?: songs.toMutableList().also { enriched = it }
                    copy[index] = song.copy(coverUri = known)
                }
            }
        }
        val finalSongs: List<SongsModel> = enriched ?: songs
        _queue.value = finalSongs
        _spotifyPlaybackContext.value = nextContext
        // The queue is indexed as a whole; its explicit flags, durations, metadata and
        // alternative keys are read from the indexed songs instead of separate copies.
        SongPlayer.registerQueue(finalSongs)
        LyricsApi.registerTracks(finalSongs)
        return true
    }

    /**
     * Patches a previously blank cover URL on the active song and matching queue entries once
     * [ArtworkBackfill] resolves it from local stores or Spotify track metadata.
     */
    internal fun updateMissingCover(songId: Int, spotifyTrackId: String, coverUrl: String) {
        val clean = coverUrl.trim()
        if (clean.isEmpty()) return
        val sid = spotifyTrackId.trim()
        if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, clean)
        patchQueue { item ->
            val matches = (songId != 0 && item.id == songId) ||
                (sid.isNotEmpty() && ArtworkBackfill.extractSpotifyTrackId(item) == sid)
            if (matches && item.coverUri.isBlank()) item.copy(coverUri = clean) else item
        }
        val currentMatches = (_songId.value == songId && songId != 0) ||
            (sid.isNotEmpty() && _queue.value.firstOrNull { it.id == _songId.value }?.let {
                ArtworkBackfill.extractSpotifyTrackId(it) == sid
            } == true)
        if (currentMatches) showMissingCover(clean)
    }

    /**
     * Gives queued songs that have no cover yet the one [covers] names for their address, and the
     * current song as well. Used when covers are read after the songs have started to play.
     */
    internal fun updateMissingCovers(covers: Map<String, String>) {
        patchQueue { item ->
            covers[item.url]?.takeIf { item.coverUri.isBlank() }?.let { item.copy(coverUri = it) } ?: item
        }
        _queue.value.firstOrNull { it.id == _songId.value }?.let { covers[it.url] }?.let(::showMissingCover)
    }

    /** Shows [cover] for the current song unless it has one. */
    private fun showMissingCover(cover: String) {
        if (_coverUri.value.isNotBlank()) return
        _coverUri.value = cover
        SongPlayer.setNowPlayingMeta(_title.value, _singer.value, cover, _songAlbum.value)
        persistCurrentPlaybackSession()
    }

    /** Replaces the details of queued songs with those [patch] returns; true when any of them changed. */
    private fun patchQueue(patch: (SongsModel) -> SongsModel): Boolean {
        val before = _queue.value
        val updated = before.map(patch)
        if (updated == before) return false
        _queue.value = updated
        // Lookups for queued songs are answered from the queue index, so it takes the
        // patched copies, and a shuffled order stays the one the shuffle tracker owns.
        SongPlayer.patchQueue(updated)
        LocalShuffle.replacedList(before, updated)
        PlaybackQueue.replacedList(this, before, updated)
        unshuffledQueue = unshuffledQueue?.map(patch)
        return true
    }

    /**
     * Fills the duration of every queued copy of [query] whose length is still unknown. Used when
     * the native player reports the length of the request it is playing. A known duration is kept.
     */
    internal fun updateMissingDuration(query: String, duration: Int) {
        if (duration <= 0) return
        val changed = patchQueue {
            if (it.url == query && it.durationMs <= 0) it.copy(durationMs = duration) else it
        }
        if (changed) persistCurrentPlaybackSession()
    }

    /**
     * Restores a saved queue together with its shuffle and repeat flags. The original order is
     * cleared because the saved list is already in its stored order. [fromSavedSession] is true
     * when the list is the stored playback session. A shuffled or edited queue is not in the
     * order of [context], which then only names the list it plays from.
     */
    fun restoreQueue(
        songs: List<SongsModel>,
        context: SpotifyPlaybackContext?,
        shuffle: Boolean,
        repeat: TrackRepeat,
        fromSavedSession: Boolean = false,
        details: QueueDetails = QueueDetails(),
    ) {
        noteStartedList(context, details.radio)
        _phoneList.value = details.phoneList
        _recommended.value = details.recommended
        if (setQueue(songs, context.takeUnless { shuffle || details.edited })) persistCurrentPlaybackSession()
        this.shuffle.value = shuffle
        _trackRepeat.value = repeat
        unshuffledQueue = null
        // A saved shuffled queue is stored in its shuffled order; the shuffle tracker takes it as
        // its own before the first song notification, which would otherwise shuffle it again.
        // A new list (for example local files) is not adopted, so shuffle mixes it as usual.
        if (shuffle && fromSavedSession) LocalShuffle.adoptRestored(_queue.value, details.before)
    }

    /** Replaces the queue on a request from the user interface (a list, an album, search results). */
    fun replaceQueueByUser(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null) {
        // An empty list replaces nothing and is not counted (see startOrdered).
        if (songs.isEmpty()) return
        countListChoice()
        noteStartedList(context)
        lastUserList = songs
        lastUserListChoice = userChoices.get()
        // While shuffle is on, the list that is being shuffled keeps its shuffled order when a
        // screen sends it again (play or pause on a playing list, a row of it, more rows loaded).
        if (LocalShuffle.keep(this, songs, context)) return
        updateQueue(songs, context)
    }

    /**
     * Makes [songs] the queue when the play button of that list pauses or resumes one of its songs.
     * A queue that was started from the same list stays as it is, with the rows the listener
     * moved, removed or added.
     */
    fun continueList(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null) {
        val started = lastUserList
        val same = if (started == null) {
            // After a restart only the Spotify list is known.
            context != null && playingFrom == context
        } else {
            lastUserListChoice == userChoices.get() && started.size == songs.size &&
                started.indices.all { started[it].id == songs[it].id }
        }
        if (!same) replaceQueueByUser(songs, context)
    }

    /** The list last sent by [replaceQueueByUser], for [followLoadedList] and [continueList]. */
    @Volatile
    private var lastUserList: List<SongsModel>? = null

    /** The value of [userChoices] right after [lastUserList] was sent. */
    @Volatile
    private var lastUserListChoice = -1L

    /**
     * Extends the queue when the list it was started from has loaded more rows. Long playlists
     * and Liked Songs load in pages, and a list started before its last page arrived held only
     * the rows loaded so far. [songs] is the screen's list as it is now; it is taken when it holds
     * every song of the list last sent by [replaceQueueByUser] and more, the current song is in
     * it, and no other list was started since. With shuffle on, the new songs are mixed into the
     * songs still to come; with shuffle off, the queue becomes the longer list in its order, as
     * long as it was not edited meanwhile. Returns true when the queue was extended.
     */
    fun followLoadedList(songs: List<SongsModel>, context: SpotifyPlaybackContext? = null): Boolean {
        val started = lastUserList ?: return false
        if (started === songs || songs.size <= started.size) return false
        if (lastUserListChoice != userChoices.get()) return false
        if (!holdsEverySong(songs, started)) return false
        // Songs added by hand are not part of the list; they stay after the current song.
        val queue = PlaybackQueue.list(this)
        val at = PlaybackQueue.row(this)
        val currentId = queue.getOrNull(at)?.id ?: return false
        if (songs.none { it.id == currentId }) return false
        if (LocalShuffle.enabled()) {
            if (!LocalShuffle.keep(this, songs, context)) return false
        } else {
            // The queue must still be the list as it was sent (no songs moved or removed), so only
            // rows that were never queued are added.
            if (queue.size != started.size || queue.indices.any { queue[it].id != started[it].id }) return false
            val index = if (songs.getOrNull(at)?.id == currentId) at else songs.indexOfFirst { it.id == currentId }
            PlaybackQueue.setList(this, songs, context ?: PlaybackQueue.context(this), index, null)
        }
        lastUserList = songs
        return true
    }

    /** True when [list] holds every song of [part], copy for copy. */
    private fun holdsEverySong(list: List<SongsModel>, part: List<SongsModel>): Boolean {
        val counts = HashMap<Int, Int>(list.size * 2)
        for (song in list) counts[song.id] = (counts[song.id] ?: 0) + 1
        for (song in part) {
            val left = counts[song.id] ?: return false
            if (left == 0) return false
            counts[song.id] = left - 1
        }
        return true
    }

    /**
     * Counts the lists the listener started: every list started through [replaceQueueByUser],
     * [startOrdered] or [startShuffled], and every [noteUserChoice]. Work that extends the
     * current list later (autoplay recommendations) compares it, so a list started meanwhile is
     * not extended, while Next or a row of the same list leaves it unchanged.
     */
    private val userChoices = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Counts every choice of the listener: the lists counted by [userChoices] plus every start
     * the listener asked for within a list ([noteUserSelection]: a queue row, Next, Previous,
     * the Now Playing pager, a widget queue jump, Replay, a media button or another device). A
     * choice that has to load its list first (a media browser pick, a widget list) compares it
     * before it starts, so it does not replace any choice made while it was loading.
     */
    private val anyChoices = java.util.concurrent.atomic.AtomicLong(0L)

    private fun countListChoice() {
        userChoices.incrementAndGet()
        anyChoices.incrementAndGet()
        selection++
    }

    /**
     * Records a choice that starts later, after its list has loaded, and returns its number for
     * [isLatestPendingChoice]. It also counts as a started list.
     */
    fun noteUserChoice(): Long {
        userChoices.incrementAndGet()
        selection++
        return anyChoices.incrementAndGet()
    }

    /** True while no other choice of any kind was made since [noteUserChoice] returned [choice]. */
    fun isLatestPendingChoice(choice: Long): Boolean = anyChoices.get() == choice

    /** Records a start the listener asked for within the current list; called by `SongPlayer.playSong`. */
    fun noteUserSelection() {
        selection++
        anyChoices.incrementAndGet()
    }

    /** True while no list was started since [latestUserChoice] returned [choice]. */
    fun isLatestUserChoice(choice: Long): Boolean = userChoices.get() == choice

    /**
     * The number of the latest choice, without recording a new one. Work that extends the
     * current list later (autoplay recommendations) compares it with [isLatestUserChoice] before
     * it changes the queue.
     */
    fun latestUserChoice(): Long = userChoices.get()

    /** Sets track repeat and persists the session. A paired TV that is the output gets it too. */
    fun setTrackRepeat(mode: TrackRepeat) {
        _trackRepeat.value = mode
        persistCurrentPlaybackSession()
        com.music.spotui.tvsync.TvCast.forwardRepeatMode(mode)
    }

    /** Takes the repeat mode reported by a paired TV that is the output, without sending it back. */
    fun adoptRemoteTrackRepeat(mode: TrackRepeat) {
        if (_trackRepeat.value == mode) return
        _trackRepeat.value = mode
        persistCurrentPlaybackSession()
    }

    fun cycleTrackRepeat() = setTrackRepeat(trackRepeat.value.next())

    /** Consumes the one-time replay only after natural completion. */
    fun consumeTrackReplay(): Boolean = when (trackRepeat.value) {
        TrackRepeat.OFF, TrackRepeat.LIST -> false
        TrackRepeat.ONCE -> {
            setTrackRepeat(TrackRepeat.OFF)
            true
        }
        TrackRepeat.ON -> true
    }

    /**
     * Sets the play/pause state. [PlaybackTransport] decides the value that is shown, which can
     * differ from [playing] when the player reports something else.
     */
    fun updatePlayingState(playing: Boolean) {
        // While a paired TV is the output, the shown state is the TV's; the phone's own player
        // stays paused and its updates would otherwise show "paused" while the TV plays.
        // The local check below also requires the phone's own player to be playing this track,
        // which it never is while a TV plays, so the TV's state is used as it is.
        val tv = com.music.spotui.tvsync.TvCast.isPlaying() ?: com.music.spotui.cast.SpeakerCast.isPlaying()
            ?: com.music.spotui.connect.RemoteFollow.isPlaying()
        _playingState.value = tv ?: PlaybackTransport.observed(this, playing)
    }

    /** Sets the like flag for the current track. */
    fun updateLikeState(newLikeState: Boolean) {
        likeState.value = newLikeState
    }

    private fun startOrderedInternal(songs: List<SongsModel>, context: SpotifyPlaybackContext?): SongsModel? {
        if (songs.isEmpty()) return null
        unshuffledQueue = null
        shuffle.value = false
        // No save here: the caller selects the first song next, and that save stores the new
        // list with its selected row and shuffle flag together.
        setQueue(songs, context)
        return _queue.value.firstOrNull()
    }

    private fun startShuffledInternal(songs: List<SongsModel>, context: SpotifyPlaybackContext?): SongsModel? {
        if (songs.isEmpty()) return null
        // No save here (see startOrderedInternal), so the new list is never stored with the
        // previous selection and shuffle flag.
        setQueue(songs.shuffled(), context)
        unshuffledQueue = songs
        shuffle.value = true
        return _queue.value.firstOrNull()
    }

    private fun applySongState(
        coverUri: String,
        title: String,
        singer: String,
        playingState: Boolean,
        songId: Int,
        songIndex: Int,
        album: String,
    ) {
        val queueTrack = _queue.value.getOrNull(songIndex)?.takeIf { it.id == songId }
            ?: _queue.value.firstOrNull { it.id == songId }
        val sid = ArtworkBackfill.extractSpotifyTrackId(queueTrack)
        val effectiveCover = when {
            coverUri.isNotBlank() -> {
                if (sid.isNotEmpty()) ArtworkBackfill.remember(sid, coverUri)
                coverUri
            }
            queueTrack != null && queueTrack.coverUri.isNotBlank() -> queueTrack.coverUri
            sid.isNotEmpty() -> ArtworkBackfill.peekMemory(sid)
            else -> ""
        }
        _coverUri.value = effectiveCover
        _title.value = title
        _album.value = album
        val songAlbum = queueTrack?.album ?: album
        _songAlbum.value = songAlbum
        _singer.value = singer
        _playingState.value = PlaybackTransport.playing(this, playingState, songId)
        if (songId != _songId.value || songIndex != _songIndex.value) selection++
        _songIndex.value = songIndex
        _songId.value = songId
        SongPlayer.setNowPlayingMeta(title, singer, effectiveCover, songAlbum)
        if (effectiveCover.isBlank() && (sid.isNotEmpty() || title.isNotBlank())) {
            ArtworkBackfill.resolveIfMissing(MyApplication.instance, this, songId, sid, title, singer)
        }
        persistCurrentPlaybackSession()
        if (!playingState || title.isBlank()) return
        // A live radio station is not a song: it has no lyrics and stays out of the listening history.
        // An audiobook chapter neither.
        if (com.music.spotui.radio.RadioDirectory.isRadio(queueTrack?.url)) return
        if (com.music.spotui.audiobook.FreeAudiobooks.isChapter(queueTrack?.url)) return
        // The TV player reads its lyrics from this cache, so they are ready when it is opened. The
        // phone's lyrics page loads its own.
        if (tvInterface) LyricsApi.prefetch(title, singer, songAlbum)
        addListeningHistory(
            MyApplication.instance,
            HistoryEntry(
                ts = System.currentTimeMillis(),
                songId = songId,
                title = title,
                singer = singer,
                album = songAlbum,
                image = effectiveCover,
                url = queueTrack?.url.orEmpty(),
                trackId = sid,
            ),
        )
    }

    /**
     * Saves the current track, its queue position, Spotify context and shuffle and repeat flags.
     * The index is the stored song index when it still points at the current track, and otherwise
     * the first queue position holding the current track id. Nothing is saved when the title is
     * blank or the track is not in the queue.
     */
    private fun persistCurrentPlaybackSession() {
        // Saves are requested from the main thread and, for some queue changes, from worker
        // threads. Reading the state, recording the request and publishing its write happen under
        // one lock, so the last request published always describes the state as it was after the
        // last change, and the gate's newest request is the one the writer receives.
        synchronized(saveLock) {
            if (!publishSessionSave()) return
        }
        sessionWriter.execute {
            val next = pendingSave.getAndSet(null) ?: return@execute
            runCatching { next.run() }
        }
    }

    /** Publishes the session save for the current state. Returns false when none is needed. */
    private fun publishSessionSave(): Boolean {
        if (_title.value.isBlank()) return false
        val queue = _queue.value
        val index = currentRow()
        val song = queue.getOrNull(index) ?: return false
        val shuffleNow = shuffle.value
        val ordered = _spotifyPlaybackContext.value
        val context = if (shuffleNow) startedFrom else ordered ?: startedFrom
        val details = QueueDetails(
            before = if (shuffleNow) LocalShuffle.orderBefore() else null,
            addedByHand = addedByHand,
            radio = radio,
            edited = !shuffleNow && ordered == null && context != null,
            recommended = _recommended.value,
            phoneList = phoneList,
        )
        val repeatNow = trackRepeat.value
        val selectionNow = selection
        val signature = listOf(System.identityHashCode(queue), queue.size, song.id, index, context?.kind, context?.id, shuffleNow, repeatNow,
            System.identityHashCode(details.before), details.addedByHand, details.radio, details.edited, details.recommended, details.phoneList)
        beforePublishForTest?.invoke()
        if (!saveGate.request(signature)) return false
        // The session (including the whole queue) is serialized off the main thread; a newer
        // request replaces one that has not been written yet. The writer compares the newest
        // request with what it last wrote (see SessionSaveGate). A write that throws counts as a
        // failed write, so the same state is queued again by its next request.
        pendingSave.set(Runnable {
            if (!saveGate.needsWrite(signature)) return@Runnable
            val saved = try {
                saveLastPlayback(
                    MyApplication.instance,
                    song,
                    queue,
                    index,
                    context?.kind,
                    context?.id,
                    shuffleNow,
                    repeatNow.repeatsTrack,
                    repeatNow,
                    details,
                )
            } catch (error: Exception) {
                android.util.Log.w("PlaybackSession", "Session save failed", error)
                false
            }
            saveGate.finished(signature, saved)
            if (saved) flushRejectedPosition(song.url, selectionNow)
        })
        return true
    }

    private val saveLock = Any()

    /**
     * Called by [publishSessionSave] after it has read the state and before it records the
     * request. Tests use it to pause one publication while another thread changes the state.
     */
    @Volatile
    internal var beforePublishForTest: (() -> Unit)? = null

    /**
     * Stores the resume position of the track whose playback query is [query]. It runs on the
     * session writer after every session save queued before it, so a position always meets the
     * record of the track it was read from, and the session lock is never taken on the caller's
     * thread. A position for a track that is no longer the stored one is dropped.
     */
    fun persistPosition(query: String, positionMs: Long) {
        if (query.isBlank() || positionMs <= 0L) return
        val at = selection
        sessionWriter.execute {
            runCatching {
                val stored = com.music.spotui.data.preferences.saveLastPosition(MyApplication.instance, query, positionMs)
                // The stored session can name another track because the selected track's own
                // session write has not committed yet (it failed and waits for the next save).
                // The position is then kept for that write; a position of a track that is no
                // longer selected is dropped.
                rejectedPosition = if (!stored && query == selectedUrl()) RejectedPosition(query, positionMs, at) else null
            }
        }
    }

    /**
     * Counts song selections: [applySongState] with another song or row, and every choice of the
     * listener ([noteUserChoice], [noteUserSelection], a list started by the listener), which
     * callers record before they publish the song, so an explicit restart of the same row is a
     * new selection too. A repeat or a metadata change is not. A kept position belongs to the
     * selection it was read in, so it never reaches a later selection of the same song. Written
     * on the main thread.
     */
    @Volatile
    private var selection = 0L

    /** A position [persistPosition] could not store, with the [selection] it was read in. */
    private class RejectedPosition(val query: String, val positionMs: Long, val selection: Long)

    /**
     * The latest position [persistPosition] could not store for the selected track, written once
     * that track's session is committed (see [flushRejectedPosition]). Session writer thread only.
     */
    private var rejectedPosition: RejectedPosition? = null

    /**
     * Called on the session writer after a session for the track at [url], published in
     * selection [publishedIn], was committed: stores the kept position when it was read for that
     * track in that same selection, and drops it in any case.
     */
    private fun flushRejectedPosition(url: String, publishedIn: Long) {
        val kept = rejectedPosition ?: return
        rejectedPosition = null
        if (kept.query != url || kept.selection != publishedIn) return
        runCatching {
            com.music.spotui.data.preferences.saveLastPosition(MyApplication.instance, kept.query, kept.positionMs)
        }
    }

    /** The playback query of the selected row, or null. Any thread. */
    private fun selectedUrl(): String? {
        val queue = _queue.value
        val id = _songId.value
        return (queue.getOrNull(_songIndex.value)?.takeIf { it.id == id } ?: queue.firstOrNull { it.id == id })?.url
    }

    /** Which session saves are queued and written (see [SessionSaveGate]). */
    private val saveGate = SessionSaveGate()

    /** Saves the session after a change made outside this class, such as the shuffle flag. */
    fun persistSessionState() = persistCurrentPlaybackSession()

    private val pendingSave = java.util.concurrent.atomic.AtomicReference<Runnable?>(null)

    private val sessionWriter = Workers.single("spotishit-session-save")
}
