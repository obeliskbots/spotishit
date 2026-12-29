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
package com.music.spotui.preview

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.BrowseTileImages
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjReelTaste
import com.music.spotui.dj.ReelSeed
import com.music.spotui.library.FollowedArtists
import com.music.spotui.net.DataMode
import com.music.spotui.play.PlayingBars
import com.music.spotui.vibes.Vibes
import com.music.spotui.video.wokenByPictures
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Random
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Previews feed: an endless vertical list of songs the listener has not saved, each playing
 * its preview clip. The songs come from lanes of catalogue recommendations seeded by the
 * listener's taste (the DJ's listening model, Liked Songs, the song that was playing and the
 * songs liked in the feed) and from genre playlists. [ReelEngine] picks each next song and learns
 * from every view; this class fetches the lanes, looks up clips ahead, drives [ReelAudio], and
 * plays a whole song through the app's player without leaving the feed.
 *
 * The song the listener was playing is paused while the feed is open and resumed when it closes,
 * unless a song was started from the feed.
 */
@HiltViewModel
class PreviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: Api,
    private val currentSongState: CurrentSongState,
) : ViewModel(), ReelAudio.Listener {

    /** Whether the feed has songs to show. */
    enum class Status { LOADING, READY, FAILED }

    /** The clip of one song: still being looked up, missing, or found. */
    sealed class ClipState {
        object Looking : ClipState()
        object Missing : ClipState()
        data class Found(val clip: PreviewClips.Clip) : ClipState()
    }

    /** The listener's current goal: [progress] of [target] likes, with the running totals. */
    data class Goal(val target: Int, val progress: Int, val total: Int, val streak: Int, val level: Int)

    /** The song playing in full through the app's player, started from the feed. */
    data class Full(val id: String, val playing: Boolean)

    /** One-off moments for the screen. */
    sealed class Event {
        /** A goal was reached: [found] likes; the next goal asks for [next]. */
        data class Celebrate(val found: Int, val next: Int, val total: Int, val streak: Int) : Event()

        /** The feed moved to [genre] because the listener kept scrolling. */
        data class Exploring(val genre: String) : Event()

        /** The screen should move to the song at [index]. */
        data class ScrollTo(val index: Int) : Event()

        /** The listener asked to share [text]. */
        data class Share(val text: String) : Event()
    }

    private val _status = MutableStateFlow(Status.LOADING)
    val status: StateFlow<Status> = _status

    private val _items = MutableStateFlow<List<ReelItem>>(emptyList())
    val items: StateFlow<List<ReelItem>> = _items

    private val _clips = MutableStateFlow<Map<String, ClipState>>(emptyMap())
    val clips: StateFlow<Map<String, ClipState>> = _clips

    private val _liked = MutableStateFlow<Set<String>>(emptySet())
    val liked: StateFlow<Set<String>> = _liked

    private val _playing = MutableStateFlow(true)
    /** True while the clip on screen should play; a tap pauses and resumes it. */
    val playing: StateFlow<Boolean> = _playing

    private val _waiting = MutableStateFlow(false)
    /** True while the clip on screen is still loading. */
    val waiting: StateFlow<Boolean> = _waiting

    private val _goal = MutableStateFlow(Goal(5, 0, 0, 0, 0))
    val goal: StateFlow<Goal> = _goal

    private val _full = MutableStateFlow<Full?>(null)
    val full: StateFlow<Full?> = _full

    private val _canvas = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Canvas video addresses by track id, for songs that have one. */
    val canvas: StateFlow<Map<String, String>> = _canvas

    private val _details = MutableStateFlow<Map<String, SpotifyWatchFeed.Item>>(emptyMap())
    /** What is known about the songs by track id: artists with pictures and followers, and tags. */
    val details: StateFlow<Map<String, SpotifyWatchFeed.Item>> = _details

    private val _muted = MutableStateFlow(mutedByListener)
    /** True while the clips play without sound. */
    val muted: StateFlow<Boolean> = _muted

    /** Whether the listener follows an artist, by artist id. */
    val followed: StateFlow<Map<String, Boolean>> = FollowedArtists.states

    private val _title = MutableStateFlow("")
    /** The name of the playlist, album or tag the feed shows, for its top bar. */
    val title: StateFlow<String> = _title

    private val _tags = MutableStateFlow<List<SpotifyWatchFeed.Tag>>(emptyList())
    /** In a tag's feed, that tag and its neighbours, one of which is shown ([tagIndex]). */
    val tags: StateFlow<List<SpotifyWatchFeed.Tag>> = _tags

    private val _tagIndex = MutableStateFlow(0)
    val tagIndex: StateFlow<Int> = _tagIndex

    private val _hint = MutableStateFlow(false)
    /** True while the screen should show how to move to the next song. */
    val hint: StateFlow<Boolean> = _hint

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8)
    val events: SharedFlow<Event> = _events

    private val random = Random(System.nanoTime())
    private val engine = ReelEngine(random)
    private val audio = ReelAudio(context, viewModelScope).also {
        it.listener = this
        it.focusLost = { _playing.value = false }
        it.muted = mutedByListener
    }
    private val store = ReelStore(context)
    private var dj: DjReelTaste? = null

    /** A song on screen and what the listener did with it so far. */
    private class OpenView(val item: ReelItem, val shownAt: Long) {
        /** Clip time already counted for this song when it came on screen (for example before it played in full). */
        var heardBase = 0L
        var loops = 0
        var liked = false
        var fullPlay = false
        var added = false
        var shared = false
        var rejected = false
    }

    private var view: OpenView? = null
    private var current = -1

    /** True once the feed was opened. */
    var started = false
        private set
    private var hidden = false
    private var resumeOnClose = false
    private var startedSong = false
    private var fullId: String? = null
    private var fullPausedByReel = false
    private var fullWatch: Job? = null
    private var canvasJob: Job? = null
    private val canvasMisses = HashSet<String>()
    private val inflight = HashSet<String>()
    private val lookups = HashSet<String>()
    private val quickLookups = HashSet<String>()

    /** Songs the preview service has no details of; their Canvas is asked for on its own. */
    private val plain = HashSet<String>()

    /** The preview service's feed of this list, with the token of its next answer. */
    private var source: PlaylistPreviews.Source? = null
    private var nextPage: ByteArray? = null
    private var pagesLeft = false
    private var pageJob: Job? = null

    /** The place of the last song the loaded answers reach in a list shown in the feed's order. */
    private var covered = -1

    /** What was loaded of the tags shown before, so moving back to one shows its songs at once. */
    private class TagFeed(val items: List<ReelItem>, val next: ByteArray?, val more: Boolean)

    private val tagFeeds = HashMap<String, TagFeed>()
    private var restJob: Job? = null
    private val usedSeeds = HashSet<String>()
    private val spareSeeds = ArrayDeque<Triple<ReelSeed, LaneKind, String>>()
    private val netPermits = Semaphore(3)
    private val clipPermits = Semaphore(3)
    private var pendingExplore: Pair<ReelGenre, ExploreReason>? = null
    private var preparedGenre: ReelGenre? = null
    private val announce = HashMap<String, String>()
    private var viewsSinceSave = 0
    private var lastSupplyAt = 0L
    private var settleJob: Job? = null
    private val _video = MutableStateFlow<ExoPlayer?>(null)
    /** The one player of the Canvas videos, or null while no video is known or the feed rests. */
    val video: StateFlow<ExoPlayer?> = _video
    private var exploreReason: ExploreReason? = null

    /**
     * True when the feed shows one playlist's songs in order ([startPlaylist]) instead of the
     * discovery feed. Such a feed adds no songs of its own, learns nothing from what is skipped or
     * heard, and leaves the saved discovery feed as it was.
     */
    var playlistFeed = false
        private set

    /** The song whose like the feed shows ([startLike]), or null in every other feed. */
    var like: ReelSeed? = null
        private set

    /** True when the songs are those of a tag, which arrive with the service's answers. */
    val tagFeed: Boolean get() = source?.kind == SpotifyWatchFeed.TAG

    private val hintStore = context.getSharedPreferences("spotishit_previews", Context.MODE_PRIVATE)

    /** Opens the feed once: resumes the saved queue at once and starts fetching lanes. */
    fun start() {
        if (started) return
        started = true
        resumeOnClose = SongPlayer.playsOrWaits()
        if (resumeOnClose) SongPlayer.pause()
        val playingSong = currentSongState.queue.value.firstOrNull { it.id == currentSongState.songId.value }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                PreviewClips.load(context)
                store.read()
            }
            val resume = ReelStore.restore(engine, saved, System.currentTimeMillis())
            _hint.value = !hintStore.getBoolean(HINT_SEEN, false)
            publishGoal()
            if (resume.size >= 2) {
                engine.restoreFeed(resume)
                val found = HashMap(_clips.value)
                resume.forEach { item -> PreviewClips.cached(context, item)?.let { found[item.id] = ClipState.Found(it) } }
                _clips.value = found
                publish()
                _status.value = Status.READY
                Log.i(TAG, "resumed ${resume.size} songs")
                lookUpAhead()
            }
            loadFollowed()
            playingSong?.let { song ->
                if (ReelItem.validId(song.spotifyTrackId)) {
                    addSeedLane(ReelSeed(song.spotifyTrackId, song.title, song.singer), LaneKind.PLAYING, reason("Because you're listening to “{}”", song.title))
                }
            }
            engine.likedSeeds.toList().asReversed().forEachIndexed { i, seed ->
                val entry = Triple(ReelSeed(seed.id, seed.title, seed.artist), LaneKind.FEED_LIKE, reason("Because you liked “{}”", seed.title))
                if (i < 2) addSeedLane(entry.first, entry.second, entry.third) else spareSeeds.addLast(entry)
            }
            launch { loadLiked() }
            launch { loadDj() }
            launch {
                delay(6_000)
                if (engine.items.isEmpty() && engine.pendingCount() == 0) addGenreLane(ReelGenre("Top hits", "Top hits"))
                delay(10_000)
                if (engine.items.isEmpty()) {
                    _status.value = Status.FAILED
                    Log.i(TAG, "no songs for the feed")
                }
            }
            launch {
                // A genre is ready before the listener needs it, so moving somewhere new is instant.
                delay(4_000)
                prepareGenre()
            }
        }
    }

    /**
     * Opens the feed once for a playlist: its songs in their order, starting at
     * [PlaylistPreviews.Request.startAt], each with its preview clip. Songs the listener already
     * likes show as liked. Nothing is fetched beyond the clips, Canvas videos and details of these
     * songs. The feed of a tag starts empty and is filled by the service's answers.
     */
    fun startPlaylist(request: PlaylistPreviews.Request) {
        if (started) return
        request.like?.let { return startLike(request, it) }
        started = true
        playlistFeed = true
        _title.value = request.title
        source = request.source
        pagesLeft = request.source?.ordered == true && request.startAt == 0
        PlaylistPreviews.taken(request)
        resumeOnClose = SongPlayer.playsOrWaits()
        if (resumeOnClose) SongPlayer.pause()
        viewModelScope.launch {
            val items = withContext(Dispatchers.Default) {
                val from = request.startAt.coerceIn(0, max(0, request.songs.size - 1))
                request.songs.asSequence().drop(from).mapNotNull { it.toItem() }
                    .distinctBy { it.id }.take(PlaylistPreviews.MAX_SONGS).toList()
            }
            val saved = withContext(Dispatchers.IO) {
                PreviewClips.load(context)
                store.read()
            }
            // The saved discovery state is read only for the like goals; its queue is not shown and
            // nothing is written back.
            ReelStore.restore(engine, saved, System.currentTimeMillis())
            _hint.value = !hintStore.getBoolean(HINT_SEEN, false)
            request.source?.takeIf { tagFeed }?.let { _tags.value = listOf(SpotifyWatchFeed.Tag(it.id, request.title)) }
            engine.restoreFeed(items)
            val found = HashMap(_clips.value)
            items.forEach { item -> PreviewClips.cached(context, item)?.let { found[item.id] = ClipState.Found(it) } }
            _clips.value = found
            val likedIds = HomeCache.likedSongs.orEmpty().mapTo(HashSet()) { it.spotifyTrackId }
            _liked.value = items.asSequence().map { it.id }.filter { it in likedIds }.toSet()
            publish()
            Log.i(TAG, "playlist feed with ${engine.items.size} songs")
            if (tagFeed) {
                loadPage()
            } else {
                _status.value = if (engine.items.isEmpty()) Status.FAILED else Status.READY
                lookUpAhead()
            }
            loadFollowed()
        }
    }

    /**
     * Opens the feed once for songs like [song], ordered by the listener's taste and by what they do with
     * the songs shown. It finds more as it is swiped, first like the songs that are liked in it. Songs from
     * Liked Songs are left out, songs of earlier feeds are not, and the saved discovery feed stays as it was.
     */
    private fun startLike(request: PlaylistPreviews.Request, song: ReelSeed) {
        started = true
        like = song
        _title.value = request.title
        PlaylistPreviews.taken(request)
        resumeOnClose = SongPlayer.playsOrWaits()
        if (resumeOnClose) SongPlayer.pause()
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                PreviewClips.load(context)
                store.read()
            }
            ReelStore.restore(engine, ReelStore.Saved(saved.state, saved.model, seen = emptyList(), queue = null), System.currentTimeMillis())
            engine.liked += HomeCache.likedSongs.orEmpty().map { it.spotifyTrackId }
            _hint.value = !hintStore.getBoolean(HINT_SEEN, false)
            addSeedLane(song, LaneKind.ALIKE, "")
            loadFollowed()
            if (loadTaste() != null) onSupplyChanged(replan = true)
        }
    }

    /** Reads which artists the listener follows, once the first song had time to start. */
    private fun CoroutineScope.loadFollowed() {
        launch(Dispatchers.IO) {
            delay(1_200)
            runCatching { api.getFollowedArtists().collect { artists -> FollowedArtists.listed(context, artists.map { it.id }) } }
        }
    }

    /** Follows [artist], or stops following it. */
    fun toggleFollow(artist: SpotifyWatchFeed.Artist) =
        FollowedArtists.set(context, artist.id, artist.name, !FollowedArtists.follows(artist.id))

    /** Turns the clips' sound off or on again; the choice holds until the app is closed. */
    fun toggleMuted() {
        mutedByListener = !_muted.value
        _muted.value = mutedByListener
        audio.muted = mutedByListener
    }

    /**
     * Writes the levels heard in the frame of [frameNanos] to [out] and returns the beat, or
     * returns -1 while the sound is not measured: those of the clip on screen, or of the app's
     * player while it plays the whole song.
     */
    fun beat(frameNanos: Long, out: FloatArray): Float {
        if (fullId == null || engine.items.getOrNull(current)?.id != fullId) return audio.beat(PlayingBars.heardAt(frameNanos), out)
        val frame = PlayingBars.frame(frameNanos) ?: return -1f
        out[0] = frame.bass
        out[1] = frame.lowMid
        out[2] = frame.mid
        out[3] = frame.highMid
        out[4] = frame.treble
        return frame.beat
    }

    // ── The preview service's feeds ────────────────────────────────────

    /** Loads the next answer of this list's feed: details of about 30 songs, or a tag's next songs. */
    private fun loadPage() {
        val from = source ?: return
        if (!pagesLeft || pageJob?.isActive == true) return
        pageJob = viewModelScope.launch {
            val page = ReelDetails.page(context, from.kind, from.id, nextPage)
            if (source !== from) return@launch
            if (page == null) {
                pagesLeft = false
                if (tagFeed && engine.items.isEmpty()) _status.value = Status.FAILED
                lookUpAhead()
                return@launch
            }
            nextPage = page.next
            pagesLeft = page.next != null && page.items.isNotEmpty()
            if (tagFeed) {
                engine.restoreFeed(page.items.map { ReelItem(it.trackId, it.title, it.artistLine, it.album, it.cover, 0, false) })
                publish()
                markLiked(page.items.map { it.trackId })
                if (_tags.value.size <= 1) {
                    _tags.value = _tags.value + page.tags.filter { it.id != from.id }
                } else {
                    val existing = _tags.value
                    val extra = page.tags.filter { tag -> tag.id != from.id && existing.none { it.id == tag.id } }
                    if (extra.isNotEmpty()) _tags.value = existing + extra
                }
                tagFeeds[from.id] = TagFeed(engine.items.toList(), nextPage, pagesLeft)
                _status.value = if (engine.items.isEmpty()) Status.FAILED else Status.READY
                covered = engine.items.lastIndex
            } else {
                val ids = page.items.mapTo(HashSet()) { it.trackId }
                val last = engine.items.indexOfLast { it.id in ids }
                // An answer about none of the list's songs means the two are not in the same order.
                if (last <= covered) pagesLeft = false else covered = last
            }
            useDetails(page.items)
            lookUpAhead()
        }
    }

    /** Shows the songs of the tag at [index] of [tags]. */
    fun showTag(index: Int) {
        val tag = _tags.value.getOrNull(index) ?: return
        if (index == _tagIndex.value || !tagFeed) return
        settleJob?.cancel()
        pageJob?.cancel()
        finishView()
        if (fullId != null) {
            if (SongPlayer.isPlaying()) SongPlayer.pause()
            endFull()
        }
        current = -1
        audio.arrange(null, emptyList(), emptyList(), emptyList(), false)
        engine.clearFeed()
        val kept = tagFeeds[tag.id]
        source = PlaylistPreviews.Source(SpotifyWatchFeed.TAG, tag.id)
        nextPage = kept?.next
        pagesLeft = kept?.more ?: true
        kept?.let { engine.restoreFeed(it.items) }
        covered = engine.items.lastIndex
        publish()
        _title.value = tag.title
        _tagIndex.value = index
        _status.value = if (engine.items.isEmpty()) Status.LOADING else Status.READY
        if (engine.items.isEmpty()) loadPage() else lookUpAhead()
    }

    /** Takes over what the service said about [found]: details, Canvas videos and clips. */
    private fun useDetails(found: List<SpotifyWatchFeed.Item>) {
        if (found.isEmpty()) return
        _details.value = _details.value + found.associateBy { it.trackId }
        val videos = if (DataMode.saverNow(context)) emptyList() else found.filter { it.canvas.isNotBlank() }
        if (videos.isNotEmpty()) {
            _canvas.value = _canvas.value + videos.associate { it.trackId to it.canvas }
            if (!hidden) canvasPlayer()
        }
        val clips = found.filter { it.clip.isNotBlank() && _clips.value[it.trackId] !is ClipState.Found }
        if (clips.isNotEmpty()) {
            _clips.value = _clips.value + clips.associate { it.trackId to ClipState.Found(PreviewClips.Clip(it.clip, PreviewClips.SPOTIFY)) }
            clips.forEach { PreviewClips.keep(context, it.trackId, it.clip) }
        }
        arrangeAudio()
    }

    /** Marks the songs among [ids] that are in Liked Songs. */
    private fun markLiked(ids: List<String>) {
        val saved = HomeCache.likedSongs.orEmpty().mapTo(HashSet()) { it.spotifyTrackId }
        _liked.value = _liked.value + ids.filter { it in saved }
    }

    /** Reads again whether [item] is liked, after a sheet that can change it was open. */
    fun refreshLiked(item: ReelItem) {
        val saved = isSongLiked(context, item.songId.toString())
        if (saved != item.id in _liked.value) _liked.value = if (saved) _liked.value + item.id else _liked.value - item.id
    }

    /** Starts again after the feed could not be filled. */
    fun retry() {
        if (_status.value != Status.FAILED) return
        if (tagFeed) {
            _status.value = Status.LOADING
            pagesLeft = true
            loadPage()
            return
        }
        if (playlistFeed) return
        _status.value = Status.LOADING
        like?.let { song ->
            usedSeeds.clear()
            addSeedLane(song, LaneKind.ALIKE, "")
            return
        }
        addGenreLane(engine.chooseGenre())
        addGenreLane(ReelGenre("Top hits", "Top hits"))
        viewModelScope.launch {
            loadLiked()
            delay(12_000)
            if (engine.items.isEmpty()) _status.value = Status.FAILED
        }
    }

    private suspend fun loadLiked() {
        val response = withTimeoutOrNull(8_000L) { api.getLikedSongs().first { it !is Response.Loading<*> } }
        val songs = (response as? Response.Success<List<SongsModel>>)?.data.orEmpty()
        if (songs.isEmpty()) return
        engine.liked += songs.mapNotNull { it.spotifyTrackId.takeIf(ReelItem::validId) }
        // Recent likes say most about the listener's taste now; an older one adds variety.
        val recent = songs.take(40).shuffled(random)
        val older = songs.drop(40).shuffled(random).take(2)
        (recent.take(2) + older.take(1)).forEach { s ->
            addSeedLane(ReelSeed(s.spotifyTrackId, s.title, s.singer), LaneKind.LIKED, reason("Because you liked “{}”", s.title))
        }
        (recent.drop(2).take(6) + older.drop(1)).forEach { s ->
            spareSeeds.addLast(Triple(ReelSeed(s.spotifyTrackId, s.title, s.singer), LaneKind.LIKED, reason("Because you liked “{}”", s.title)))
        }
        onSupplyChanged()
    }

    /** Gives the ranker what the listening model knows, or returns null without one. */
    private suspend fun loadTaste(): DjReelTaste? {
        val taste = withContext(Dispatchers.IO) { runCatching { DjReelTaste.load(context, 9_000L) }.getOrNull() } ?: return null
        val likedIds = withContext(Dispatchers.Default) { taste.likedIds() }
        dj = taste
        engine.taste = taste
        engine.liked += likedIds
        return taste
    }

    private suspend fun loadDj() {
        val taste = loadTaste() ?: return
        val discoveries = withContext(Dispatchers.Default) { taste.discoveries(60) }
        if (discoveries.isNotEmpty()) {
            engine.addLane(ReelLane("d:dj", "New for you"))
            engine.offer("d:dj", discoveries)
        }
        taste.repeatSeeds(3).forEachIndexed { i, s ->
            val entry = Triple(s, LaneKind.REPEAT, reason("Because you have “{}” on repeat", s.title))
            // Keep spare seeds in the order they arrived; addLast matches the other seed path.
            if (i == 0) addSeedLane(s, entry.second, entry.third) else spareSeeds.addLast(entry)
        }
        taste.favouriteSeeds(10).shuffled(random).take(4).forEachIndexed { i, s ->
            val entry = Triple(s, LaneKind.FAVOURITE, reason("Because you love “{}”", s.title))
            if (i == 0) addSeedLane(s, entry.second, entry.third) else spareSeeds.addLast(entry)
        }
        Log.i(TAG, "listening model ready: ${discoveries.size} new songs from the DJ pool")
        onSupplyChanged(replan = true)
    }

    /** Starts the lane of catalogue recommendations for [seed]. */
    private fun addSeedLane(seed: ReelSeed, kind: LaneKind, label: String) {
        if (playlistFeed) return
        if (!ReelItem.validId(seed.id) || !usedSeeds.add(seed.id)) return
        val key = "${kind.code}:${seed.id}"
        engine.addLane(ReelLane(key, label))
        inflight += key
        viewModelScope.launch {
            val stored = dj?.let { taste -> withContext(Dispatchers.IO) { runCatching { taste.storedRadio(seed.id) }.getOrDefault(emptyList()) } }.orEmpty()
            val songs = stored.ifEmpty {
                netPermits.withPermit {
                    withContext(Dispatchers.IO) {
                        runCatching { if (kind == LaneKind.ALIKE) api.getSongsLike(seed.id) else api.getRecommendations(listOf(seed.id)) }
                            .getOrDefault(emptyList())
                    }
                }.mapNotNull { it.toItem() }
            }
            val added = engine.offer(key, songs.filter { it.id != seed.id && it.id != like?.id })
            inflight -= key
            if (added == 0) engine.lane(key)?.exhausted = true
            if (added == 0 && like != null && inflight.isEmpty() && engine.items.isEmpty()) _status.value = Status.FAILED
            Log.d(TAG, "lane $key: $added songs (${if (stored.isNotEmpty()) "stored" else "fetched"})")
            // A new lane may suit the listener better than the songs chosen before it arrived.
            onSupplyChanged(replan = added > 0)
        }
    }

    /** Starts the lane of songs from one of [genre]'s playlists; [onReady] runs once it has songs. */
    private fun addGenreLane(genre: ReelGenre, onReady: (() -> Unit)? = null) {
        if (playlistFeed || like != null) return
        val key = "g:${genre.key}"
        val existing = engine.lane(key)
        if (existing != null && existing.pending.any(engine::eligible)) {
            onReady?.invoke()
            return
        }
        if (existing?.exhausted == true) {
            if (pendingExplore?.first == genre) pendingExplore = null
            return
        }
        if (!inflight.add(key)) return
        engine.addLane(ReelLane(key, reason("{} picks", genre.name), genre.key))
        viewModelScope.launch {
            val songs = netPermits.withPermit { withContext(Dispatchers.IO) { runCatching { genreSongs(genre) }.getOrDefault(emptyList()) } }
            val added = engine.offer(key, songs)
            inflight -= key
            Log.d(TAG, "genre ${genre.name}: $added songs")
            if (added > 0) {
                onReady?.invoke()
            } else {
                engine.lane(key)?.exhausted = true
                if (pendingExplore?.first == genre) pendingExplore = null
            }
            onSupplyChanged(replan = added > 0)
        }
    }

    private suspend fun genreSongs(genre: ReelGenre): List<ReelItem> {
        val playlists = BrowseTileImages.pageFor(context, genre.query).orEmpty().filter { it.isPlaylist && it.spotifyId.isNotBlank() }
        if (playlists.isEmpty()) return emptyList()
        val choices = playlists.take(6)
        val pick = choices[random.nextInt(choices.size)]
        val response = withTimeoutOrNull(12_000L) {
            api.getPlaylistSongs(pick.spotifyId).first { it is Response.Error<*> || (it is Response.Success<*> && (it.data as? List<*>).orEmpty().isNotEmpty()) }
        }
        val songs = (response as? Response.Success<List<SongsModel>>)?.data.orEmpty()
        return songs.shuffled(random).take(60).mapNotNull { it.toItem() }
    }

    /** Picks the genre to explore next and fetches it in the background. */
    private fun prepareGenre() {
        if (preparedGenre != null) return
        val genre = engine.chooseGenre(dj?.topTags(8).orEmpty())
        preparedGenre = genre
        addGenreLane(genre)
    }

    /** Lanes gained songs: [replan] chooses the songs after the next one again, then the feed is filled. */
    private fun onSupplyChanged(replan: Boolean = false) {
        if (replan && current >= 0) engine.takeBackFrom(current + COMMIT)
        startPendingExplore()
        fill()
        if (_status.value != Status.READY && engine.items.isNotEmpty()) _status.value = Status.READY
    }

    /** Adds songs until [AHEAD] songs follow the one on screen, then looks up their clips. */
    private fun fill() {
        val want = max(current, 0) + AHEAD
        val before = engine.items.size
        if (announce.isNotEmpty()) announce.keys.retainAll(engine.items.mapTo(HashSet()) { it.id })
        var changed = false
        while (!playlistFeed && engine.items.size < want) {
            val explore = engine.exploring
            val picked = engine.next() ?: break
            // The first song of an exploration announces the new genre when it comes on screen.
            if (explore != null && picked.id == explore.first) announce[picked.id] = explore.genre.name
            changed = true
        }
        if (changed || before != engine.items.size || _items.value.size != engine.items.size) publish()
        if (tagFeed && engine.items.size < want) loadPage()
        lookUpAhead()
        ensureSupply()
        arrangeAudio()
    }

    private fun publish() {
        _items.value = engine.items.toList()
    }

    /** Starts more lanes when few songs are left to choose from. */
    private fun ensureSupply() {
        if (playlistFeed || inflight.size >= 2) return
        val now = SystemClock.elapsedRealtime()
        // Lanes that come back empty (for example while offline) do not start new ones in a loop.
        if (now - lastSupplyAt < 2_500L || engine.pendingCount() >= LOW_WATER) return
        lastSupplyAt = now
        spareSeeds.removeFirstOrNull()?.let { (seed, kind, label) ->
            addSeedLane(seed, kind, label)
            return
        }
        if (like != null) {
            engine.items.firstOrNull { it.id !in usedSeeds && it.id !in engine.rejected }
                ?.let { addSeedLane(ReelSeed(it.id, it.title, it.artist), LaneKind.FURTHER, "") }
            return
        }
        addGenreLane(engine.chooseGenre(dj?.topTags(8).orEmpty()))
    }

    // ── Showing songs ──────────────────────────────────────────────────

    /** Makes [index] the song on screen: the last song's view is learned from and this song's clip plays. */
    fun show(index: Int) {
        val list = engine.items
        if (index !in list.indices || index == current) return
        finishView()
        current = index
        val item = list[index]
        engine.markSeen(item.id)
        view = OpenView(item, SystemClock.elapsedRealtime())
        _playing.value = true
        announce.remove(item.id)?.let { _events.tryEmit(Event.Exploring(it)) }
        if (index >= 1 && !hintStore.getBoolean(HINT_SEEN, false)) {
            _hint.value = false
            hintStore.edit().putBoolean(HINT_SEEN, true).apply()
        }
        syncFull()
        // The new clip starts at once; choosing more songs waits until the page has settled, so
        // the swipe animation keeps its frames. Near the end of the chosen songs it runs at once.
        lookUp(index)
        arrangeAudio()
        view?.heardBase = audio.heardMs(item.id)
        if (_clips.value[item.id] == ClipState.Missing) skipMissingSoon(item.id)
        settleJob?.cancel()
        if (index >= list.size - 3) afterSettle(item)
        else settleJob = viewModelScope.launch {
            delay(SETTLE_MS)
            afterSettle(item)
        }
    }

    /** The work of [show] that may wait: exploring, choosing the next songs and saving. */
    private fun afterSettle(item: ReelItem) {
        exploreReason?.let { reason ->
            exploreReason = null
            beginExplore(reason)
        }
        fill()
        lookCanvas(item)
        if (viewsSinceSave >= SAVE_EVERY) save()
    }

    /** Learns from the song that is leaving the screen. */
    private fun finishView() {
        val v = view ?: return
        view = null
        // A playlist's songs were chosen by the listener, so skipping them says nothing about taste.
        if (playlistFeed) return
        val id = v.item.id
        val heard = max(0L, audio.heardMs(id) - v.heardBase)
        val wall = SystemClock.elapsedRealtime() - v.shownAt
        val clip = _clips.value[id]
        // A song left before its clip started was judged by its cover and name: quickly passing
        // it counts as a fast skip, lingering without sound says nothing.
        val listened = when {
            heard > 0 -> heard
            wall < SkipPace.FAST_MS -> wall
            else -> -1L
        }
        val outcome = engine.record(
            ReelView(
                item = v.item,
                listenedMs = max(0L, listened),
                clipMs = audio.clipMs(id),
                loops = v.loops,
                liked = id in _liked.value,
                fullPlay = v.fullPlay,
                added = v.added,
                shared = v.shared,
                rejected = v.rejected,
                noClip = !v.fullPlay && (clip is ClipState.Missing || listened < 0),
            ),
        )
        Log.d(TAG, "view “${v.item.title}” heard=${heard}ms wall=${wall}ms reward=${"%.2f".format(outcome.reward)} fast=${outcome.fast} lane=${v.item.lane}")
        if (outcome.reward >= 0.7 && id !in _liked.value && !v.fullPlay) {
            spareSeeds.addFirst(Triple(ReelSeed(id, v.item.title, v.item.artist), LaneKind.LISTENED, reason("Because you listened to “{}”", v.item.title)))
        }
        // A feed of songs like one of them does not move to another genre.
        if (like == null) outcome.explore?.let { exploreReason = it }
        viewsSinceSave++
    }

    /** Moves the feed to a different genre. */
    private fun beginExplore(reason: ExploreReason) {
        if (engine.exploring != null || pendingExplore != null) return
        val prepared = preparedGenre?.takeIf { g -> engine.lane("g:${g.key}")?.pending?.any(engine::eligible) == true }
        val genre = prepared ?: engine.chooseGenre(dj?.topTags(8).orEmpty())
        preparedGenre = null
        pendingExplore = genre to reason
        Log.i(TAG, "exploring ${genre.name} after ${reason.name.lowercase()}")
        addGenreLane(genre) { startPendingExplore() }
        startPendingExplore()
    }

    private fun startPendingExplore() {
        val (genre, reason) = pendingExplore ?: return
        val key = "g:${genre.key}"
        if (engine.lane(key)?.pending?.any(engine::eligible) != true) return
        pendingExplore = null
        engine.explore(genre, key, reason)
        if (current >= 0) engine.takeBackFrom(current + COMMIT)
        fill()
        viewModelScope.launch {
            delay(4_000)
            prepareGenre()
        }
    }

    private fun lookUpAhead() {
        val list = engine.items
        if (list.isEmpty()) return
        val from = max(current, 0)
        for (i in from..min(from + LOOKAHEAD, list.lastIndex)) lookUp(i)
        // The next answer is asked for before its first song is near.
        if (!tagFeed && pagesLeft && covered < from + PAGE_AHEAD) loadPage()
    }

    /**
     * Finds the clip and the details of the song at [index]. The preview service's answer holds
     * both; a list shown in its own order gets them many songs at a time, any other song with one
     * request. A song the service does not know gets its clip from [PreviewClips].
     */
    private fun lookUp(index: Int) {
        val item = engine.items.getOrNull(index) ?: return
        val id = item.id
        if (id in _details.value) return
        ReelDetails.cached(id)?.let {
            useDetails(listOf(it))
            return
        }
        if (id !in _clips.value) setClip(id, PreviewClips.cached(context, item)?.let { ClipState.Found(it) } ?: ClipState.Looking)
        // The first song starts with whichever answer comes first.
        if (current <= 0 && index == 0) quickClip(item)
        if (!tagFeed && pagesLeft && index > covered) {
            loadPage()
            return
        }
        if (!lookups.add(id)) return
        viewModelScope.launch {
            val found = clipPermits.withPermit { ReelDetails.find(context, id) }
            if (found != null) {
                useDetails(listOf(found))
                return@launch
            }
            plain += id
            if (engine.items.getOrNull(current)?.id == id) lookCanvas(item)
            if (_clips.value[id] is ClipState.Found) return@launch
            val clip = clipPermits.withPermit { runCatching { PreviewClips.find(context, item) }.getOrNull() }
            if (_clips.value[id] is ClipState.Found) return@launch
            setClip(id, clip?.let { ClipState.Found(it) } ?: ClipState.Missing)
            if (clip == null) dropMissing(id) else arrangeAudio()
        }
    }

    private fun quickClip(item: ReelItem) {
        if (_clips.value[item.id] != ClipState.Looking || !quickLookups.add(item.id)) return
        viewModelScope.launch {
            val clip = runCatching { PreviewClips.find(context, item) }.getOrNull() ?: return@launch
            if (_clips.value[item.id] is ClipState.Found) return@launch
            setClip(item.id, ClipState.Found(clip))
            arrangeAudio()
        }
    }

    private fun setClip(id: String, state: ClipState) {
        _clips.value = _clips.value + (id to state)
    }

    /**
     * Leaves out a song without a clip that is still ahead, so the feed never stops on it. The
     * song on screen moves on by itself after a moment.
     */
    private fun dropMissing(id: String) {
        val index = engine.items.indexOfFirst { it.id == id }
        when {
            index > current + 1 -> {
                engine.remove(id)
                publish()
                fill()
            }
            index == current -> skipMissingSoon(id)
        }
    }

    private fun skipMissingSoon(id: String) {
        viewModelScope.launch {
            delay(1_600)
            val now = engine.items.getOrNull(current)
            if (now?.id == id && _clips.value[id] == ClipState.Missing && fullId != id) _events.tryEmit(Event.ScrollTo(current + 1))
        }
    }

    private fun target(index: Int): ReelAudio.Target? {
        val item = engine.items.getOrNull(index) ?: return null
        val clip = (_clips.value[item.id] as? ClipState.Found)?.clip ?: return null
        // Only the bars and the backdrop of a card without a video follow the sound.
        return ReelAudio.Target(item.id, clip.url, measured = item.id !in _canvas.value && !Vibes.reducedMotion(context))
    }

    private fun canvasOf(index: Int): String? = engine.items.getOrNull(index)?.let { _canvas.value[it.id] }

    /**
     * Prepares the clips around the song on screen and plays the one on screen. With Data saver
     * on, nothing is downloaded beyond the clip after it.
     */
    private fun arrangeAudio() {
        if (current < 0) return
        val saver = DataMode.saverNow(context)
        val onFull = engine.items.getOrNull(current)?.id == fullId
        audio.arrange(
            active = if (onFull) null else target(current),
            neighbours = listOfNotNull(target(current + 1), target(current - 1)),
            ahead = if (saver) emptyList() else listOfNotNull(target(current + 2), target(current + 3)),
            videos = if (saver) emptyList() else listOfNotNull(canvasOf(current + 1)),
            play = _playing.value && !hidden && !onFull,
        )
    }

    private fun lookCanvas(item: ReelItem) {
        canvasJob?.cancel()
        // The details name the video or say there is none; only songs without details are asked about.
        if (item.id !in plain || item.id in _canvas.value || item.id in canvasMisses || DataMode.saverNow(context)) return
        canvasJob = viewModelScope.launch {
            // The clip starts first; the video follows once the listener stays on the song.
            delay(300)
            val url = runCatching { api.getCanvasUrl(item.id) }.getOrNull()
            if (url.isNullOrBlank()) {
                canvasMisses += item.id
                return@launch
            }
            // The video player is made here rather than while the page is drawn.
            canvasPlayer()
            _canvas.value = _canvas.value + (item.id to url)
        }
    }

    // ── Actions ────────────────────────────────────────────────────────

    /** Puts the swipe hint away; returns false when it was not shown. */
    fun dismissHint(): Boolean {
        if (!_hint.value) return false
        _hint.value = false
        return true
    }

    /** Pauses or resumes the song on screen. */
    fun togglePlaying() {
        val item = engine.items.getOrNull(current) ?: return
        if (item.id == fullId) {
            if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play()
            return
        }
        _playing.value = !_playing.value
        audio.setPlaying(_playing.value && !hidden)
    }

    /**
     * Makes the one player of the Canvas videos when it is not there yet. Its buffers are
     * kept small: a looping video of a few seconds needs only a few seconds ahead, while the
     * default settings keep up to 50 seconds of video. Call it on the main thread.
     */
    private fun canvasPlayer() {
        if (_video.value != null) return
        _video.value = ExoPlayer.Builder(context)
            .setMediaSourceFactory(audio.mediaSources)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1_500, 6_000, 250, 500)
                    .setTargetBufferBytes(3 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build(),
            )
            .wokenByPictures(context)
            .build()
            .apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                setVideoFrameMetadataListener(com.music.spotui.ui.components.VideoPictures)
            }
    }

    /** Pauses the clip while the app is hidden and resumes it when the app is shown again. */
    fun setHidden(value: Boolean) {
        hidden = value
        _video.value?.let { if (value) it.pause() else if (it.mediaItemCount > 0) it.play() }
        restJob?.cancel()
        if (value) {
            audio.setPlaying(false)
            // Out of sight for a while, for example behind an artist's page: the players are let go.
            restJob = viewModelScope.launch {
                delay(REST_MS)
                audio.rest()
                releaseVideo()
            }
        } else {
            if (_canvas.value.isNotEmpty()) canvasPlayer()
            arrangeAudio()
        }
        if (value) {
            save()
            PreviewClips.flush(context)
        }
    }

    private fun releaseVideo() {
        val player = _video.value ?: return
        _video.value = null
        player.release()
    }

    /** Saves [item] to Liked Songs, or removes it again when it was liked in the feed. */
    fun toggleLike(item: ReelItem) {
        if (item.id in _liked.value) {
            _liked.value = _liked.value - item.id
            view?.takeIf { it.item.id == item.id }?.liked = false
            engine.unlike(item)
            publishGoal()
            save()
            SpotifySync.setLiked(context, item.songId, item.id, false) { ok -> if (!ok) _liked.value = _liked.value + item.id }
            return
        }
        _liked.value = _liked.value + item.id
        var handed = false
        val accepted = SpotifySync.setLiked(context, item.songId, item.id, true, item.toSong()) { ok ->
            if (!ok && handed) {
                _liked.value = _liked.value - item.id
                engine.unlike(item)
                publishGoal()
            }
        }
        handed = accepted
        if (!accepted) {
            _liked.value = _liked.value - item.id
            return
        }
        view?.takeIf { it.item.id == item.id }?.liked = true
        if (playlistFeed) return
        val completed = engine.like(item)
        publishGoal()
        // Goals and liked seeds are kept at once, so a like is not lost if the app is stopped.
        save()
        if (completed && like == null) {
            val g = engine.goals
            _events.tryEmit(Event.Celebrate(ReelGoals.targetOf(g.level - 1), g.target, g.total, g.streakDays))
        }
        // The liked song seeds a lane of its own, and the songs after the next are chosen again.
        addSeedLane(ReelSeed(item.id, item.title, item.artist), LaneKind.FEED_LIKE, reason("Because you liked “{}”", item.title))
        onSupplyChanged(replan = true)
    }

    /** Marks [item] as not for the listener and moves on to the next song. */
    fun notForMe(item: ReelItem) {
        view?.takeIf { it.item.id == item.id }?.rejected = true
        dj?.let { taste -> viewModelScope.launch(Dispatchers.IO) { runCatching { taste.turnDown(item.id, item.artist) } } }
        val index = engine.items.indexOfFirst { it.id == item.id }
        if (index == current) _events.tryEmit(Event.ScrollTo(current + 1))
    }

    /** Shares [item] as a link to the track. */
    fun share(item: ReelItem) {
        view?.takeIf { it.item.id == item.id }?.shared = true
        _events.tryEmit(Event.Share("${item.title} · ${item.artist}\nhttps://open.spotify.com/track/${item.id}"))
    }

    /** Notes that the listener opened the playlist sheet for [item]. */
    fun addingToPlaylist(item: ReelItem) {
        view?.takeIf { it.item.id == item.id }?.added = true
    }

    /** The playable form of [item]. */
    fun songOf(item: ReelItem): SongsModel = item.toSong()

    /**
     * Plays the whole of [item] through the app's player, followed by the feed's next songs, and
     * stays in the feed. Moving to another song pauses it; coming back resumes it. A second tap
     * pauses or resumes it.
     */
    fun playFull(item: ReelItem) {
        if (fullId == item.id) {
            if (SongPlayer.isPlaying()) SongPlayer.pause() else SongPlayer.play()
            return
        }
        val list = engine.items
        val start = list.indexOfFirst { it.id == item.id }.takeIf { it >= 0 } ?: return
        view?.takeIf { it.item.id == item.id }?.fullPlay = true
        val queue = list.drop(start).take(25).map { it.toSong() }
        val song = queue.first()
        startedSong = true
        if (_muted.value) toggleMuted()
        resumeOnClose = false
        fullId = item.id
        fullPausedByReel = false
        arrangeAudio()
        audio.releaseFocus()
        SongPlayer.registerSongs(queue)
        currentSongState.replaceQueueByUser(queue)
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.playChosen(song.url, context)
        _full.value = Full(item.id, true)
        watchFull()
    }

    /** Follows the app's player while a song from the feed plays in full. */
    private fun watchFull() {
        if (fullWatch?.isActive == true) return
        fullWatch = viewModelScope.launch {
            snapshotFlow { currentSongState.songId.value to currentSongState.playingState.value }.collect { (songId, playing) ->
                val id = fullId ?: return@collect
                val list = engine.items
                val index = list.indexOfFirst { it.id == id }
                if (index < 0) {
                    endFull()
                    return@collect
                }
                if (songId != 0 && songId != list[index].songId) {
                    // The player moved on: the feed follows it to that song when the listener is with it.
                    val followed = current == index
                    var next = list.indexOfFirst { it.songId == songId }
                    if (next < 0) {
                        val song = currentSongState.queue.value.firstOrNull { it.id == songId }?.toItem()
                        if (song == null || !followed) {
                            endFull()
                            return@collect
                        }
                        engine.insert(index + 1, song.copy(reason = "Playing in full"))
                        publish()
                        next = index + 1
                    }
                    fullId = engine.items[next].id
                    if (followed) _events.tryEmit(Event.ScrollTo(next))
                }
                _full.value = Full(fullId ?: return@collect, playing)
            }
        }
    }

    private fun endFull() {
        fullId = null
        fullPausedByReel = false
        _full.value = null
        fullWatch?.cancel()
        arrangeAudio()
    }

    /** Gives the sound to the song on screen: the full song when it is on screen, else its clip. */
    private fun syncFull() {
        val id = fullId ?: return
        val onFull = engine.items.getOrNull(current)?.id == id
        if (onFull) {
            if (fullPausedByReel) {
                fullPausedByReel = false
                audio.releaseFocus()
                SongPlayer.play()
            }
        } else if (SongPlayer.isPlaying()) {
            SongPlayer.pause()
            fullPausedByReel = true
        }
    }

    /** How far the song on screen has played, from 0 to 1. Call it on the main thread. */
    fun progress(id: String): Float {
        if (id == fullId) {
            val duration = SongPlayer.getDuration()
            return if (duration > 0) (SongPlayer.getCurrentPosition().toFloat() / duration).coerceIn(0f, 1f) else 0f
        }
        return if (engine.items.getOrNull(current)?.id == id) audio.progress() else 0f
    }

    private fun publishGoal() {
        val g = engine.goals
        _goal.value = Goal(g.target, g.progress, g.total, g.streakDays, g.level)
    }

    private fun save() {
        if (playlistFeed || like != null) return
        store.write(ReelStore.snapshot(engine, current, System.currentTimeMillis()))
        viewsSinceSave = 0
    }

    // ── Clip events ────────────────────────────────────────────────────

    override fun onStarted(id: String, latencyMs: Long) {
        latencies += latencyMs
        if (latencies.size % 10 == 0) {
            val sorted = latencies.sorted()
            Log.i(TAG, "clip start latency over ${sorted.size} swipes: median ${sorted[sorted.size / 2]} ms, worst ${sorted.last()} ms")
        }
    }

    private val latencies = ArrayList<Long>()

    override fun onLooped(id: String) {
        view?.takeIf { it.item.id == id }?.let { it.loops++ }
    }

    override fun onFailed(id: String) {
        setClip(id, ClipState.Missing)
        dropMissing(id)
    }

    override fun onWaiting(id: String, waiting: Boolean) {
        if (engine.items.getOrNull(current)?.id == id || !waiting) _waiting.value = waiting
    }

    override fun onCleared() {
        finishView()
        save()
        PreviewClips.flush(context)
        audio.release()
        releaseVideo()
        fullWatch?.cancel()
        when {
            fullId != null -> if (fullPausedByReel) SongPlayer.play()
            resumeOnClose && !startedSong -> SongPlayer.play()
        }
        super.onCleared()
    }

    private fun SongsModel.toItem(): ReelItem? {
        if (!ReelItem.validId(spotifyTrackId) || spotifyPlayable == false) return null
        return ReelItem(spotifyTrackId, title, singer, album, coverUri, durationMs, explicit)
    }

    private fun ReelItem.toSong(): SongsModel = SongsModel(
        id = songId,
        title = title.take(128),
        album = album,
        singer = artist,
        coverUri = cover,
        url = SongPlayer.buildSpotifyPlayQuery(id, title, artist),
        spotifyTrackId = id,
        explicit = explicit,
        durationMs = durationMs,
    )

    companion object {
        private const val TAG = "SpotishitReel"

        /** Separates a reason's template from the name it mentions, so the template can be translated. */
        const val REASON_SEP = '\u001F'

        /** A reason shown on a card: [template] with "{}" standing for [arg]. */
        fun reason(template: String, arg: String): String = template + REASON_SEP + arg

        /** Set once the listener has moved to a second song, after which the swipe hint stays away. */
        private const val HINT_SEEN = "swipe_hint_seen"

        /** The listener's choice of sound for the clips, kept while the app runs. */
        private var mutedByListener = false

        /** How long the feed may be out of sight before its players are let go. */
        private const val REST_MS = 6_000L

        /** A list's next answer is asked for when fewer songs than this ahead have details. */
        private const val PAGE_AHEAD = 10

        /** Songs kept chosen after the one on screen. */
        const val AHEAD = 7

        /** Songs after the one on screen whose clips are looked up ahead. */
        const val LOOKAHEAD = 4

        /** The song on screen and the next one stay when the rest is chosen again. */
        const val COMMIT = 2

        /** Below this many waiting songs, more lanes are started. */
        const val LOW_WATER = 24

        /** Views between saves of what was learned, so little is lost if the app is stopped. */
        const val SAVE_EVERY = 5

        /** Time after a swipe before the next songs are chosen, about the length of the page animation. */
        const val SETTLE_MS = 380L
    }
}
