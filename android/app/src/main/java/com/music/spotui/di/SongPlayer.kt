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

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.audio.AudioOffloadPolicy
import com.music.spotui.audio.OffloadCheck
import com.music.spotui.audio.OutputDelay
import com.music.spotui.audio.PlayAlongside
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

import com.metrolist.spotify.Spotify
import com.music.spotui.audio.BeatVisualizerAudioProcessor
import com.music.spotui.audio.CrossfadeFilterAudioProcessor
import com.music.spotui.cache.PredictiveCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.data.preferences.savedFilesLoaded
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.audio.PlayerVolume
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dispatch.ResolvedPlayback
import com.music.spotui.plugin.host.media.Media3StreamSource
import com.music.spotui.plugins.CopyPlays
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.TrackIdentityCheck
import com.music.spotui.webengine.FirefoxEngineRuntime
import com.music.spotui.lyrics.ResourceMedia
import com.music.spotui.data.preferences.isAutoDownloadAfterPlayEnabled
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.net.DataMode
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.play.ListEnd
import com.music.spotui.stream.CrossfadeStart
import com.music.spotui.stream.DirectFailureCause
import com.music.spotui.stream.DirectProvider
import com.music.spotui.stream.NowArtwork
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.stream.ProtectedBuffering
import com.music.spotui.stream.ProtectedCodec
import com.music.spotui.stream.ProtectedOwnership
import com.music.spotui.stream.ProtectedSpotify
import com.music.spotui.stream.ProtectedStartup
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.Tune
import com.music.spotui.threads.BlockingCalls
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkTimingDataSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Central native playback controller.
 *
 * Routes playback by priority (Monochrome/Spotify-cache local capture, downloaded local files,
 * Spotify web transport, and native providers) and coordinates the web/native engines, the offline
 * download flow, crossfades and the Spotify browser capture used for offline caching.
 */
object SongPlayer {
    private const val TAG = "SongPlayer"
    private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")
    private const val MIN_CACHE_BYTES = 64L * 1024L

    private const val EPISODE_COPY_RETRY_MS = 3L * 60_000L

    /** How long a renewed address has to have served the song before it may be renewed again. */
    private const val RENEWED_ADDRESS_MS = 5L * 60_000L

    // Queries whose serving and failed providers are remembered.
    private const val PROVIDER_MEMORY_QUERIES = 64

    @Volatile
    private var player: ExoPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * The media item the player held when the current request started, or null. While the player
     * still holds this same item, its length and position are the earlier song's (see
     * [showsPreviousSong]). Main thread.
     */
    private var previousSongItem: MediaItem? = null

    /**
     * Providers that failed for a query within the plugin chain, used by the retry path. Only the
     * most recently used queries are kept; a query that was dropped simply asks
     * every provider again. Main thread.
     */
    private val pluginFailedProviders: MutableMap<String, MutableSet<String>> =
        com.music.spotui.cache.RecentMap(PROVIDER_MEMORY_QUERIES)

    /**
     * The episode request whose service copy was last handed to the Direct route, and when. A
     * new start of the same request within [EPISODE_COPY_RETRY_MS] uses the publisher's file.
     * Cleared when the copy starts playing (see the player's onIsPlayingChanged). Main thread.
     */
    private var episodeCopyAttempt: Pair<String, Long>? = null

    /**
     * The provider that served the latest plugin request for each query. Its readers ask about the
     * song that is playing, so only the most recently used queries are kept; without a limit the
     * map gained one entry for every song played. Written and read on the main thread.
     */
    private val pluginServingProvider: MutableMap<String, String> =
        com.music.spotui.cache.RecentMap(PROVIDER_MEMORY_QUERIES)

    /** The query and token of the plugin stream playing on the player, for player errors. */
    private var pluginStreamQuery: String? = null
    private var pluginStreamToken: Long = 0L

    /** Request token whose extension stream already had its length compared with the catalog. */
    private var pluginLengthCheckedToken: Long = -1L
    private var phoneLanStreamQuery: String? = null
    private var phoneLanStreamToken: Long = 0L
    private var activePluginStreamSource: Media3StreamSource? = null
    private var activeDeferredFactory: com.music.spotui.cache.DeferredStreamDataSource.Factory? = null
    private var pluginResolvingToken = -1L
    private var pluginResolveJob: Job? = null
    private var pluginHandoffReadyAtMs = 0L
    private val extensionStreams = ExtensionStreams(scope, ::songForQuery, ::isCurrentPlaybackRequest)
    private val extensionStandby = ExtensionStandby(extensionStreams, ::newNativePlaybackIdentity)
    private var activePluginCacheKey: String? = null

    /** The cache key of the stream that plays now, or null when a file or another player plays. */
    internal val playingCacheKey: String? get() = activePluginCacheKey

    /** The owner of the cache hold on [activePluginCacheKey] (see PlaybackCache.hold). */
    private val activeCacheHold = Any()

    /**
     * Makes [key] the cache key of the active route and moves the route's cache hold to it.
     * Returns false when a duplicate copy under [key] is being removed (see PlaybackCache.hold).
     */
    private fun setActiveCacheKey(key: String?): Boolean {
        activePluginCacheKey = key
        return com.music.spotui.cache.PlaybackCache.hold(activeCacheHold, key)
    }

    /** Finds the addresses that need no extension. */
    private val addresses = StreamAddresses(::songForQuery, ::spotifyCachedPlaybackPath, ::cacheDataSourceFactory)

    /**
     * Query and position of the restored playback point. [play] resumes this query when no media
     * item is loaded, for example after a cold start that restored the last song paused. The
     * shipped build keeps the same pair in the in-memory `restoreQuery` and `restorePositionMs`
     * fields, which [setRestorePoint] also updates here. Both are held by [restorePoint].
     */
    private val restorePoint = RestorePoint()
    var restoreQuery: String?
        get() = restorePoint.query
        set(value) { restorePoint.query = value }
    var restorePositionMs: Long
        get() = restorePoint.positionMs
        set(value) { restorePoint.positionMs = value }

    @Volatile
    var currentSource: String = ""
    @Volatile
    var currentQuality: String = ""

    /** The provider that serves the stream for [query], or null. Main thread. */
    fun servingProviderId(query: String): String? = pluginServingProvider[query]

    // Song lookups by playback query or Spotify id. The queue and the last few screen lists are
    // indexed whole; other entries are limited to the most recent ones (see SongLookups).
    private val songLookups = SongLookups()
    private val trackIdRegistry = SongRegistry<String>(songLookups) { l, key ->
        l.byUrl(key)?.spotifyTrackId?.takeIf { it.isNotBlank() }
    }
    private val songByQuery = SongRegistry<SongsModel>(songLookups) { l, key -> l.byUrl(key) }
    private val songBySpotifyId = SongRegistry<SongsModel>(songLookups) { l, key -> l.bySpotifyId(key) }
    private val durationRegistry = SongRegistry<Int>(songLookups) { l, key ->
        (l.bySpotifyId(key) ?: l.byUrl(key))?.durationMs?.takeIf { it > 0 }
    }

    /**
     * The User-Agent of the player's HTTP streams. [com.music.spotui.podcast.InsertedAds] sends
     * the same one so a podcast host returns it the file the player plays.
     */
    const val STREAM_USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    @Volatile
    var currentRequest: String = ""

    /**
     * The address of the song selected, paused, after the list ended (see [cueAfterListEnd]), or
     * null. While it is set, the player still holds the song that ended; the reported position
     * and length are those of the selected song, and Play starts it.
     */
    @Volatile
    private var listEndCue: String? = null

    /**
     * Query whose current playback uses the Spotify-captured playback cache. While it is the
     * current request, the "Downloaded" source is displayed as "Cached" (see [displaySourceLabel]).
     */
    @Volatile
    var cachedQuery: String? = null

    /**
     * Returns the display label for [source] when the playback-cache copy of the current request
     * is playing, or null for every other source.
     */
    fun displaySourceLabel(source: String): String? {
        val cached = cachedQuery ?: return null
        return if (source == "Downloaded" && cached == currentRequest) "Cached" else null
    }

    /** Failure skips allowed in a row before playback stops on the current row (see consecutiveFailureSkips). */
    private const val MAX_CONSECUTIVE_FAILURE_SKIPS = 2

    /** How long a song has to play before the failures ahead of it no longer count as a run. */
    private const val PLAYED_ON_MS = 30_000L

    private val playbackRequestSequence = AtomicLong(0L)
    @Volatile
    private var currentRequestToken: Long = 0L
    private var currentRequestStartedAtMs = 0L
    @Volatile
    private var skipSpotifyOnceForRequest: String = ""
    private var resolvedNativeRequest: Pair<Long, String>? = null
    private var refreshedStreamToken = -1L

    /** When that address was renewed, on the clock of [SystemClock.elapsedRealtime]. */
    private var streamRefreshedAtMs = 0L

    /** The request token whose audio is a music video's sound track (see MusicVideoMode), or -1. */
    private var videoAudioToken = -1L

    /**
     * The player that keeps the outgoing sound playing while a version switch starts the other
     * version of the current song in a new player (see blendRestart), with what it still owns.
     * Main thread.
     */
    private var blendHolder: ExoPlayer? = null
    private var blendHolderQuery: String = ""
    private var blendHolderDirect: Any? = null
    private var blendHolderPluginSource: Media3StreamSource? = null
    private var blendHolderDeferred: com.music.spotui.cache.DeferredStreamDataSource.Factory? = null
    private var blendHolderCarriesVideo = false

    /** True while the start that blendRestart asked for is being made, so playSong keeps the holder. */
    private var blendStartPending = false

    /** True once a switch to the video was given up, and the song starts again under its own sound that still plays. */
    private var blendTurnedBack = false

    /** True until the media session and Connect know the player that a version switch put in place. */
    private var blendSessionPending = false

    /** True until that player handles audio focus and unplugged headphones itself. */
    private var blendFocusPending = false

    /**
     * Queue ids that failed to start during the current run of automatic skips. Cleared by any
     * playback request that comes from outside the skip path, so a queue where nothing plays
     * stops after one pass instead of looping.
     */
    private val failedQueueIds = HashSet<Int>()
    private var advancingPastFailure = false

    /**
     * Rows passed over in a row because their song failed, at its start or in the middle, counted
     * since the last track that played on for [PLAYED_ON_MS] or was chosen by the listener. A single
     * unplayable song is skipped; when the following songs fail as well, the cause is not the song
     * (for example a source that refuses every request), so playback stops on the current row
     * instead of running through the whole queue.
     */
    private var consecutiveFailureSkips = 0

    /** When the last song that started was first heard, on the clock of [SystemClock.elapsedRealtime], or 0. */
    private var heardSinceMs = 0L

    /** Ends the run of [consecutiveFailureSkips], and an outage, when the song heard last played on for a while. */
    private fun settleFailureRun() {
        if (heardSinceMs > 0L && SystemClock.elapsedRealtime() - heardSinceMs >= PLAYED_ON_MS) {
            consecutiveFailureSkips = 0
            notices.outageOver()
        }
        heardSinceMs = 0L
    }
    @Volatile
    var holdingFailedTrack = false
        private set

    /** True from the request of a song until a route plays it, the start fails or it is paused. */
    @Volatile
    var awaitingStart = false
        private set(value) {
            if (field == value) return
            field = value
            onStartChanged?.invoke()
        }
    private var startWatchdog: Job? = null
    private var rateLimitRetryJob: Job? = null
    private var waitForRateLimitToken = -1L
    private var networkRecoveryJob: Job? = null
    @Volatile
    private var networkRecoveryActive: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            onStartChanged?.invoke()
        }
    private var networkRecoveryAttempt: Int = 0
    enum class ConnectionWait { NONE, OFFLINE, RETRYING, RETRY_AVAILABLE }
    private val connectionWaitState = MutableStateFlow(ConnectionWait.NONE)
    val connectionWait = connectionWaitState.asStateFlow()
    @Volatile
    private var nativeBuffering: Boolean = false
    @Volatile
    private var lastFailureWasNetwork: Boolean = false

    /**
     * The request a source of which failed because of its server or the connection. The song may
     * play from that source later, so it is held and asked for again when no other source has it.
     * It is kept as long as [pluginFailedProviders] leaves that source out. Main thread.
     */
    private var serverFailedFor: String? = null

    /** The request of [serverFailedFor] when Spotify's own servers were among those that failed. Main thread. */
    private var spotifyFailedFor: String? = null
    private var reassertJob: Job? = null

    /** The player that was paused because Android gave it no audio focus; it does not start by itself. */
    @Volatile
    private var refusedSound: java.lang.ref.WeakReference<ExoPlayer>? = null

    /**
     * True from the moment SongPlayer pauses the player for its own reasons (a failed stream, a
     * track change) until the player reports that pause. ExoPlayer reports every programmatic
     * pause with the user-request reason, so without this flag [NativeEndListener] would record
     * the pause as the user's own and cancel the network recovery that follows it.
     */
    @Volatile
    private var selfPausePending: Boolean = false

    /** Pauses [p] for an internal reason, so the pause is not recorded as a user pause. */
    private fun pauseInternally(p: ExoPlayer?) {
        if (p == null) return
        if (p.playWhenReady) selfPausePending = true
        p.pause()
    }

    private fun cancelNetworkRecovery() {
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        networkRecoveryActive = false
        networkRecoveryAttempt = 0
        connectionWaitState.value = ConnectionWait.NONE
        nativeBuffering = false
        boundState?.updatePreparingState(false)
    }
    @Volatile
    private var userPausedRequestToken: Long = -1L

    /**
     * The request token of a start that was paused before its route started and whose route
     * cannot load paused (the web player), so it was not started; see [deferPausedStart]. Play
     * starts that request then. Any other request makes it stale. Main thread.
     */
    private var deferredStartToken: Long = -1L
    @Volatile
    private var nextPlayOrigin: String? = null

    /**
     * The request the listener chose (see [isListenerChoice]), kept while later starts of the same
     * request (retries, a start once the connection is back) run. Any other request clears it.
     */
    @Volatile
    private var listenerChosenRequest: String? = null

    /** The request last started from the app's own screens or a media button, also when its caller did not mark it. */
    private var userStartedRequest: String? = null

    /** Tells the listener that a song could not be played. */
    private val notices = FailureNotices(::songForQuery, ::activePin) { query ->
        pluginFailedProviders.remove(query)
        play()
    }

    /**
     * The request and provider of a source chosen under This song that could not play it in this
     * playback, so the automatic order took over (see [activePin]). The next source that plays the
     * song is named in a notice once.
     */
    private var pinGaveWay: Pair<String, String>? = null

    /**
     * The request and provider of an extension stream that was interrupted on a working connection
     * and opened again once (see `onPlayerError`). A second interruption moves to the next source.
     */
    private var pluginStreamReopened: Pair<String, String>? = null

    /**
     * The song and provider whose stream is being opened again for a seek back that the stream
     * itself could not serve; null once it is ready at the new position.
     */
    private var pluginStreamRewound: Pair<String, String>? = null

    /**
     * Tags the origin of the next [playSong] request (`user`, `queue-end`, `remote`,
     * `media-button`, or `auto-skip`) for diagnostic logging.
     */
    @JvmStatic
    fun markNextPlayOrigin(origin: String) {
        nextPlayOrigin = origin
    }

    /** [playSong] for a song the listener chose: a row of a list, or a page's Play button. */
    @JvmStatic
    fun playChosen(query: String, context: Context) {
        markNextPlayOrigin("user")
        playSong(query, context)
    }

    /**
     * The request whose next [playSong] keeps its start position, or null. Set by a caller that
     * starts the current request again to continue it (a retry through another engine, a replay
     * after an account change, a start once the connection is back; see
     * [continueCurrentRequest]) or that hands a song over with its position (see
     * [handOverStart]). The next [playSong] clears it, whichever request it starts. Main thread.
     */
    private var keepStartTargetFor: String? = null

    /** The request token and start target that [ensureCreated] last sent to a Direct attempt. */
    private var resentStartSeek: Pair<Long, Long>? = null

    /** Marks the next [playSong] of the current request as a continuation (see [keepStartTargetFor]). */
    @JvmStatic
    fun continueCurrentRequest() {
        keepStartTargetFor = currentRequest
    }

    /**
     * Hands [query] over with the position it continues from, for a start that carries a
     * position from another output or device: [positionMs] becomes its restore point, and 0 or
     * less starts it at the beginning. The next [playSong] of [query] then takes this position
     * even when it is a choice of the listener (see [playSong]). Main thread.
     */
    @JvmStatic
    fun handOverStart(query: String, positionMs: Long) {
        if (query.isBlank()) return
        if (positionMs > 0L) setRestorePoint(query, positionMs) else discardRestorePoint(query)
        keepStartTargetFor = query
    }

    /**
     * True when a [playSong] request is a choice of the listener: its origin was marked by the
     * caller ([marked]) and is one of the listener origins. A failure skip reports `auto-skip`
     * as [consumed] even when the caller marked it, and is not counted.
     */
    internal fun isListenerChoice(marked: String?, consumed: String): Boolean =
        !marked.isNullOrBlank() && marked == consumed && consumed in LISTENER_ORIGINS

    private val LISTENER_ORIGINS = setOf("user", "media-button", "remote")

    private fun consumePlayOrigin(): String {
        val explicit = nextPlayOrigin
        nextPlayOrigin = null
        if (advancingPastFailure) return "auto-skip"
        if (!explicit.isNullOrBlank()) return explicit
        val trace = Throwable().stackTrace
        for (frame in trace) {
            val cls = frame.className
            val method = frame.methodName
            when {
                cls.contains("ConnectPlayerBridge") || cls.contains("ConnectHost") -> return "remote"
                cls.contains("PlaybackService") &&
                    (method.contains("MediaButton") || method.contains("onCustomCommand") || method.contains("onPlayerCommandRequest")) ->
                    return "media-button"
                cls.contains("PlaybackService") &&
                    (method.contains("advance") || method.contains("Ended") || method.contains("complete")) ->
                    return "queue-end"
                cls.contains("Controls") && method.contains("mediaButton") -> return "media-button"
                cls.contains("Tune") && method.contains("skip") -> return "auto-skip"
                cls.contains("ProtectedSpotify") || cls.contains("StandbyDirect") -> return "auto-skip"
            }
        }
        return "user"
    }

    /**
     * Starts the start watchdog for the request [token]. The clock starts when the request is
     * dispatched to its route; each fallback is a new request with its own clock. Real first audio
     * requires rendered audio output buffers (not just `STATE_READY`) or audible web progression.
     * Direct can use the full start window to finish cold setup before the request times out.
     */
    private fun watchStart(
        context: Context,
        query: String,
        token: Long,
        requestStartMs: Long = android.os.SystemClock.elapsedRealtime(),
        fallbackAttempt: Boolean = false,
    ) {
        holdingFailedTrack = false
        awaitingStart = true
        boundState?.updatePreparingState(true)
        val watchSong = songForQuery(query)
        val isLocalStart = query.startsWith("content://") ||
            query.startsWith("file://") ||
            query.startsWith(".file") ||
            (watchSong != null && SavedCopy.exists(context, watchSong))
        NetworkNotice.playbackStartRequested(token, watchSong?.title.orEmpty(), isLocalStart)
        startWatchdog?.cancel()
        startWatchdog = scope.launch(Dispatchers.Main) {
            var startPlayer = player
            var startMediaItem = startPlayer?.currentMediaItem
            var startCounters = startPlayer?.audioDecoderCounters
            var nativePosition = startPlayer?.currentPosition ?: 0L
            var startRendered = startCounters?.renderedOutputBufferCount ?: 0
            var webProgress = SpotifyWebPlayer.startProgressSerial
            var engineProgress = FirefoxEngineRuntime.startProgressSerial()
            val dispatcher = PluginRoutes.host()?.dispatcher
            var searchProgress = dispatcher?.tapProgress
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            var routePreparedAfterMs = 0L
            var adHeld = false
            var webMoved = false
            var directStarted = false
            val clock = RunningClock()
            val growth = BufferGrowth(clock.now())
            while (isCurrentPlaybackRequest(query, token)) {
                val elapsedBeforeDelay = (android.os.SystemClock.elapsedRealtime() - requestStartMs).coerceAtLeast(0L)
                delay(if (elapsedBeforeDelay < 1_000L) 50L else 250L)
                if (!isCurrentPlaybackRequest(query, token)) return@launch
                val now = clock.now()
                val currentPlayer = player
                val mediaItemNow = currentPlayer?.currentMediaItem
                val countersNow = currentPlayer?.audioDecoderCounters
                val playerSwapped = currentPlayer !== startPlayer
                val mediaSwapped = mediaItemNow != null && mediaItemNow !== startMediaItem
                val countersSwapped = countersNow != null && countersNow !== startCounters
                if ((playerSwapped || mediaSwapped) && currentPlayer != null && mediaItemNow != null &&
                    nativeIdentityByPlayer[currentPlayer]?.query == query
                ) {
                    // A source returned by a slow lookup still needs time to open and render.
                    routePreparedAfterMs = (now - requestStartMs).coerceAtLeast(0L)
                    lastProgress = now
                }
                if (playerSwapped) {
                    startPlayer = currentPlayer
                    startMediaItem = mediaItemNow
                    startCounters = countersNow
                    startRendered = countersNow?.renderedOutputBufferCount ?: 0
                    nativePosition = currentPlayer?.currentPosition ?: 0L
                } else if (countersSwapped) {
                    if (mediaItemNow != null) startMediaItem = mediaItemNow
                    startCounters = countersNow
                    startRendered = 0
                    nativePosition = 0L
                } else if (mediaSwapped) {
                    startMediaItem = mediaItemNow
                    startRendered = countersNow?.renderedOutputBufferCount ?: 0
                    nativePosition = 0L
                }
                val position = currentPlayer?.currentPosition ?: 0L
                val renderedNow = countersNow?.renderedOutputBufferCount ?: 0
                // A player needs about a second of audio to start, so a stream whose audio arrives is about to.
                val arriving = currentPlayer != null && nativeIdentityByPlayer[currentPlayer]?.query == query &&
                    growth.sinceGrowth(now, currentPlayer.bufferedPosition) < BufferGrowth.ARRIVING_MS
                val hasRenderedAudio = countersNow == null ||
                    renderedNow > startRendered ||
                    position > nativePosition + 150L
                val serial = SpotifyWebPlayer.startProgressSerial
                val engineSerial = FirefoxEngineRuntime.startProgressSerial()
                val web = webPlaybackActive()
                val directStarting = !web && ProtectedSpotify.owns()
                if (directStarting && !directStarted) {
                    directStarted = true
                    lastProgress = now
                }
                val nativeStarted = !web && currentPlayer?.isPlaying == true && position > nativePosition && hasRenderedAudio
                // A held advertisement whose clock still moves counts as progress, so the window does not expire
                // during a real advertisement. A frozen one stops counting after START_STALL_MS.
                val advertisementHold = web && SpotifyWebPlayer.advertisementClockAdvancing
                if (advertisementHold != adHeld) {
                    adHeld = advertisementHold
                    Log.i(
                        TAG,
                        if (advertisementHold) {
                            "advertisement clock advancing; start watchdog holds the request"
                        } else {
                            "advertisement clock not advancing; start watchdog counts the stall"
                        },
                    )
                }
                val progressed = advertisementHold || (if (web) serial != webProgress || engineSerial != engineProgress else nativeStarted)
                if (web && progressed) webMoved = true
                val started = if (web) SpotifyWebPlayer.isAudible && webMoved else nativeStarted
                val silenceElapsedMs = (now - requestStartMs).coerceAtLeast(0L)
                if (!started && !web && !directStarting && currentPlayer != null && silenceElapsedMs >= 1_500L &&
                    currentPlayer.playbackState == Player.STATE_READY && !currentPlayer.playWhenReady &&
                    refusedSound?.get() === currentPlayer && nativeIdentityByPlayer[currentPlayer]?.query == query
                ) {
                    Log.w(TAG, "start ended as a pause: no audio focus for $query")
                    endStartAsPause()
                    return@launch
                }
                if (!started && silenceElapsedMs >= 1_500L &&
                    NetworkNoticeStore.state.value.offline &&
                    (web || directStarting || pluginResolvingToken == token)
                ) {
                    failTerminally(context, query, allowQueueAdvance = false, networkFailure = true)
                    return@launch
                }
                // A source that was asked or could not play the song shows that the search moves on.
                val searchMoved = pluginResolvingToken == token && dispatcher?.tapProgress != searchProgress
                searchProgress = dispatcher?.tapProgress
                lastProgress = PlaybackTransitionGuard.advanceStartClock(now, lastProgress, progressed || searchMoved)
                when (PlaybackTransitionGuard.startVerdict(now, lastProgress, started)) {
                    PlaybackTransitionGuard.StartVerdict.STARTED -> {
                        noteStartHeard(context, query, token, watchSong, web, (now - requestStartMs).coerceAtLeast(0L))
                        return@launch
                    }
                    PlaybackTransitionGuard.StartVerdict.FAILED -> {
                        NetworkNotice.playbackStartEnded(token, false, true)
                        if (isCurrentPlaybackRequest(query, token)) {
                            lastFailureWasNetwork = true
                            failTerminally(context, query, allowQueueAdvance = !directStarting, networkFailure = true)
                        }
                        return@launch
                    }
                    PlaybackTransitionGuard.StartVerdict.WAITING -> {
                        if (pluginResolvingToken != token &&
                            PlaybackTransitionGuard.shouldFallBackEarly(
                                silenceElapsedMs, directStarting, advertisementHold, routePreparedAfterMs, arriving,
                            )
                        ) {
                            NetworkNotice.recordTimeout("silent-start")
                            val silentMsg = "start watchdog: no real audio after ${silenceElapsedMs}ms for $query; " +
                                "closing current route and trying fallback"
                            Log.w(TAG, silentMsg)
                            PlaybackStart.recordDiagnostic(context, silentMsg)
                            ProtectedSpotify.selection()
                            if (!fallbackAttempt &&
                                !NetworkNotice.isPoorOrOffline(context) &&
                                !PlaybackStart.isRateLimitOrLicenseFailure(context, query) &&
                                PluginRoutes.streamRouted(query)
                            ) {
                                NetworkNotice.playbackStartEnded(token, false, true)
                                serverFailedFor = query
                                retryWithConfiguredFallback(query, context, token)
                            } else {
                                NetworkNotice.playbackStartEnded(token, false, true)
                                lastFailureWasNetwork = true
                                failTerminally(context, query, allowQueueAdvance = false, networkFailure = true)
                            }
                            return@launch
                        }
                    }
                }
                nativePosition = position
                webProgress = serial
                engineProgress = engineSerial
            }
        }
    }

    /** Ends the wait for the request [token], whose sound came [tapToAudioMs] after it was made. */
    private fun noteStartHeard(
        context: Context,
        query: String,
        token: Long,
        song: SongsModel?,
        web: Boolean,
        tapToAudioMs: Long,
    ) {
        awaitingStart = false
        restorePoint.clearStart(query)
        heardSinceMs = SystemClock.elapsedRealtime()
        networkRecoveryActive = false
        networkRecoveryAttempt = 0
        connectionWaitState.value = ConnectionWait.NONE
        lastFailureWasNetwork = false
        nativeBuffering = false
        PluginRoutes.host()?.dispatcher?.forgetGivenUpStarts()
        boundState?.updatePreparingState(false)
        NetworkNotice.playbackStartEnded(token, true, false)
        val providerLabel = when {
            ProtectedSpotify.owns() -> "Direct"
            currentSource.isNotBlank() -> currentSource
            web -> "Spotify web"
            else -> "Native"
        }
        if ((ProtectedSpotify.owns() || providerLabel == "Direct") && !PlaybackStart.isInBackoff()) {
            PlaybackStart.resetBackoffOnSuccess(context, query)
        }
        if (ProtectedSpotify.owns() || providerLabel == "Direct") {
            com.music.spotui.stream.DirectDeviceVerdict.noteSuccess(context)
        }
        PlaybackStart.logTapToAudio(context, query, providerLabel, tapToAudioMs)
        // Re-offer upcoming tracks to extension prefetch once steady playback starts,
        // covering cases where Direct preparation suppressed prefetch during tap selection.
        val settledQueue = boundState?.queue?.value
        val settledId = song?.id ?: boundState?.songId?.value ?: -1
        if (!settledQueue.isNullOrEmpty() && settledId >= 0) {
            PlaybackStart.next(context, settledQueue, settledId, true)
        }
    }

    /**
     * Leaves the current song loaded and paused when it may not be heard: during a phone call, or
     * hidden without the foreground service on Android 17. Another source would stay silent too.
     */
    private fun endStartAsPause() {
        userPausedRequestToken = currentRequestToken
        reassertJob?.cancel()
        awaitingStart = false
        nativeBuffering = false
        NetworkNotice.playbackStartEnded(currentRequestToken, false, false)
        boundState?.updatePreparingState(false)
        boundState?.updatePlayingState(false)
        nativePlayingChanged?.invoke(false)
        ResumePoint.saveNow()
    }

    private fun isCurrentPlaybackRequest(songsModel: String?, j: Long): Boolean =
        currentRequest == songsModel && currentRequestToken == j

    /** Whether [query] with [token] is still the current playback request. */
    fun isCurrentPluginRequest(query: String, token: Long): Boolean = isCurrentPlaybackRequest(query, token)

    private val nativePlaybackSequence = AtomicLong(0L)
    private val nativeIdentityByPlayer = ConcurrentHashMap<ExoPlayer, NativePlaybackIdentity>()

    @Volatile
    var metaTitle: String = ""
    @Volatile
    var metaArtist: String = ""
    @Volatile
    var metaCover: String = ""
    @Volatile
    var metaAlbum: String = ""

    @Volatile
    var nativePlayingChanged: ((Boolean) -> Unit)? = null

    fun setOnNativePlayingChanged(callback: ((Boolean) -> Unit)?) {
        nativePlayingChanged = callback
    }

    @Volatile
    var nativePlaybackEnded: ((NativePlaybackIdentity) -> Unit)? = null

    fun setOnNativePlaybackEnded(callback: ((NativePlaybackIdentity) -> Unit)?) {
        nativePlaybackEnded = callback
    }

    @Volatile
    var playerCreated: ((ExoPlayer) -> Unit)? = null

    @Volatile
    var onPlayerSwapped: ((ExoPlayer) -> Unit)? = null

    /** Called when [awaitsSong] or [awaitingStart] changes, so the media session reports it at once. */
    @Volatile
    var onStartChanged: (() -> Unit)? = null

    /** True while the current song is being started, or waits for the connection to be started again. */
    val awaitsSong: Boolean
        get() = awaitingStart || networkRecoveryActive

    @JvmOverloads
    fun setNowPlayingMeta(
        title: String,
        artist: String,
        coverUri: String,
        album: String = "",
    ) {
        metaTitle = title
        metaArtist = artist
        metaCover = coverUri
        metaAlbum = album
    }

    fun buildSpotifyPlayQuery(spotifyTrackId: String, title: String, artist: String): String = SPOTIFY_TRACK_PREFIX + spotifyTrackId

    private fun spotifyTrackIdForPlayback(songsModel: SongsModel): String {
        val id = songsModel.spotifyTrackId
        if (id.isNotBlank()) return id
        val match = Regex("^spotify:track:(.+)$").find(songsModel.url)
        return match?.groupValues?.get(1) ?: (trackIdRegistry[songsModel.url] ?: "")
    }

    /**
     * Returns a usable persistent Direct playback-cache file for [song], or null when no captured
     * copy of at least [MIN_CACHE_BYTES] exists.
     */
    private fun spotifyCachedPlaybackPath(context: Context, song: SongsModel): String? {
        if (!isSpotifyPlaybackCacheEnabled(context)) return null
        return findSpotifyCachedPath(context, song, MIN_CACHE_BYTES)
    }

    /**
     * Plays a saved Direct playback-cache copy for [song] on the main thread when available and
     * permitted. Called from [DirectProvider.claimPlayback] and the start path so replaying a
     * cached Direct track after an app restart never issues a new license request.
     */
    internal fun tryPlayDirectSavedCache(
        context: Context,
        query: String,
        song: SongsModel,
        requestToken: Long,
        cachePath: String? = null,
    ): Boolean {
        if (!isCurrentPlaybackRequest(query, requestToken)) return false
        val pinnedToDirect = (PluginRoutes.pinFor(context, song) as? PluginRoutes.Pin.Host)?.providerId == ProviderDefaults.DIRECT_ID
        if (!pinnedToDirect && !Tune.cacheAllowed(context, song)) return false
        val path = cachePath ?: spotifyCachedPlaybackPath(context, song) ?: return false
        PlaybackStart.noteCacheHit(context, query, "playback-cache")
        runCatching { File(path).setLastModified(System.currentTimeMillis()) }
        cachedQuery = query
        val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
        scope.launch(Dispatchers.Main.immediate) {
            if (!isCurrentPlaybackRequest(query, requestToken)) return@launch
            playFromLocalPath(
                path = path,
                requestToken = requestToken,
                handoffPlan = handoffPlan,
                shouldRestorePosition = true,
                sourceLabel = "Direct",
                qualityLabel = "Cached",
            )
        }
        return true
    }

    /**
     * Returns a persistent Direct playback-cache path suitable for standby preloading when
     * permitted for [song], or null when remote extension resolution should run instead.
     */
    fun savedDirectCachePathForStart(context: Context, song: SongsModel): String? {
        if (song.spotifyPlayable == false) return null
        val appContext = context.applicationContext
        val pin = PluginRoutes.pinFor(appContext, song)
        val pinnedToDirect = (pin as? PluginRoutes.Pin.Host)?.providerId == ProviderDefaults.DIRECT_ID
        if (!pinnedToDirect && !Tune.cacheAllowed(appContext, song)) return null
        val excluded = PluginRoutes.switchedOffFor(appContext, song)
        val path = spotifyCachedPlaybackPath(appContext, song) ?: return null
        return path.takeIf { preferReadyDirectPlayback(appContext, song, pin, excluded) }
    }

    private fun preferReadyDirectPlayback(
        appContext: Context, song: SongsModel, pin: PluginRoutes.Pin, excluded: Set<String>,
    ): Boolean {
        val tier = PluginRoutes.playbackTier(appContext)
        val preferredCacheReady = pin is PluginRoutes.Pin.None && PluginRoutes.streamRouted() &&
            PluginRoutes.beforeDirect(PluginRoutes.sourceRows(appContext, tier), excluded).any { row ->
                extensionStreams.firstSourceIntroCached(appContext, song, row.providerId, tier)
            }
        return shouldUseDirectCacheAheadOfExtensions(pin, ProviderDefaults.DIRECT_ID in excluded, preferredCacheReady)
    }

    /** Pre-resolved extension playback package prepared for gapless or crossfade handoff. */
    class PluginStandby(
        val providerId: String,
        val providerDisplayName: String,
        val qualityLabel: String,
        val cacheKey: String?,
        val mediaSource: MediaSource,
        val streamSource: Media3StreamSource,
    ) {
        fun close() {
            runCatching { streamSource.close() }
            com.music.spotui.cache.PlaybackCache.drop(this)
        }
    }

    /** Holds the prepared standby and whether NoteBurner failed ahead of Direct. */
    class StandbyResolution(val standby: PluginStandby?, val noteBurnerFailed: Boolean = false)

    /** Resolves extension playback for the next queue row and reports a NoteBurner miss to the caller. */
    fun resolvePluginStandby(context: Context, song: SongsModel, query: String): StandbyResolution =
        extensionStandby.resolve(context, song, query)

    /**
     * Transfers ownership of a preloaded standby source to [SongPlayer] when [CrossfadeStart]
     * commits the incoming player as the active player.
     */
    fun adoptCrossfadePluginSource(
        query: String,
        providerId: String?,
        displayName: String,
        quality: String,
        cacheKey: String?,
        streamSource: Media3StreamSource?,
        cachedLocal: Boolean,
    ) {
        // A download in the chosen folder has an address, like a song of the phone's own library.
        val download = displayName == "Local" && !query.startsWith("content://") && !com.music.spotui.local.PlaylistFiles.needsOwnCopy(query)
        if (displayName.isNotEmpty()) currentSource = if (download) "Downloaded" else displayName
        currentQuality = quality
        if (download) showQualityOfDownload(query)
        cachedQuery = if (cachedLocal) query else null
        setActiveCacheKey(cacheKey)
        if (providerId != null && providerId.isNotEmpty()) {
            pluginServingProvider[query] = providerId
            pluginStreamQuery = query
            pluginStreamToken = currentRequestToken
            pluginLengthCheckedToken = -1L
        } else {
            pluginStreamQuery = null
        }
        val previous = activePluginStreamSource
        activeDeferredFactory?.cancel()
        activeDeferredFactory = null
        activePluginStreamSource = streamSource
        if (previous != null && previous !== streamSource) {
            runCatching { previous.close() }
        }

    }

    /**
     * Makes [songs] the indexed queue: every queued song can be looked up by its query or
     * Spotify id, with its explicit flag, duration, metadata and alternative stream key, until
     * the queue after the next one replaces it or [releaseClosedLists] lets go of it.
     */
    fun registerQueue(songs: List<SongsModel>) {
        songLookups.setQueue(songs)
        // The next row may have changed (an insertion, a move, a new list). While a local song
        // plays, the web route of the new next row is prepared (see nextRouteCheck).
        positionHandler.removeCallbacks(nextRouteCheck)
        positionHandler.post(nextRouteCheck)
    }

    /** These [songs], with those that the active queue holds as the same objects. */
    fun asQueued(songs: List<SongsModel>): List<SongsModel> = songLookups.asQueued(songs)

    /** Re-indexes the active queue after a cover or length was filled into its songs. */
    fun patchQueue(songs: List<SongsModel>) {
        songLookups.replaceQueue(songs)
    }

    /**
     * Registers a list shown by a screen. A large list is indexed by reference (only the last
     * few are kept); a small one is registered song by song.
     */
    private fun registerScreenList(songs: List<SongsModel>) {
        if (songs.size > SMALL_REGISTRATION) songLookups.addList(songs) else registerSongs(songs)
    }

    /**
     * Frees large lists whose pages are closed, and the queue before the current one unless its
     * song still plays. The current queue and its songs stay registered.
     */
    fun releaseClosedLists() = songLookups.releaseClosedLists(currentRequest)

    private const val SMALL_REGISTRATION = 64

    fun registerSongs(songs: List<SongsModel>) {
        songs.forEach { song ->
            songByQuery[song.url] = song
            if (song.spotifyTrackId.isNotBlank()) {
                songBySpotifyId[song.spotifyTrackId] = song
                trackIdRegistry[song.url] = song.spotifyTrackId
            }
            val spotifyKey = song.spotifyTrackId.takeIf { it.isNotBlank() } ?: song.url
            if (song.durationMs > 0) durationRegistry[spotifyKey] = song.durationMs
        }
    }

    data class NativePlaybackIdentity(
        val token: Long,
        val query: String,
        val songId: Int?,
    )

    private fun songForQuery(query: String): SongsModel? = songByQuery[query]

    private fun spotifyTrackSongFromKindId(kind: String, id: String, fallbackQuery: String = ""): SongsModel? {
        val prefix = "$kind:"
        val candidates = listOf(
            fallbackQuery,
            "${if (kind == "track") "spotify:track:" else prefix}$id",
            id,
        ).filter { it.isNotBlank() }
        candidates.forEach { candidate ->
            songByQuery[candidate]?.let { return it }
            songBySpotifyId[id]?.let { return it }
        }
        return songBySpotifyId.values.firstOrNull { it.spotifyTrackId == id || it.url == fallbackQuery }
    }

    private fun newNativePlaybackIdentity(query: String, knownSongId: Int? = null): NativePlaybackIdentity {
        val token = nativePlaybackSequence.incrementAndGet()
        val id = knownSongId ?: songForQuery(query)?.id
        return NativePlaybackIdentity(token, query, id)
    }

    /**
     * Streams a downloaded track directly from the paired Spotishit Mobile device over local Wi-Fi
     * using [com.music.spotui.tvsync.PhoneLanDataSource] with HTTP byte-range seeking and optional
     * disk caching on the TV.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun playFromPhoneLan(
        appContext: Context,
        player: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
        confirmed: com.music.spotui.tvsync.ConfirmedPhoneStream,
        handoffPlan: SpotifyWebPlayer.NativeHandoffPlan?,
    ) {
        if (handoffPlan != null && handoffPlan.waitForSpotifyTeardown) delay(750)
        stopVisualizerCaptureIfIdle(appContext)
        if (!isCurrentPlaybackRequest(query, token)) return
        val identity = newNativePlaybackIdentity(query, song?.id)
        nativeIdentityByPlayer[player] = identity
        phoneLanStreamQuery = query
        phoneLanStreamToken = token
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(
            song?.title ?: confirmed.entry.title,
            song?.singer ?: confirmed.entry.singer,
            song?.coverUri ?: confirmed.entry.coverUri,
            song?.album ?: confirmed.entry.album,
        )
        currentSource = "Phone · ${confirmed.phoneName}"
        currentQuality = confirmed.qualityLabel
        Log.i(TAG, "streaming '${song?.title ?: query}' directly from paired phone ${confirmed.phoneName}")

        // The phone keeps its own copy of what it streams and serves it over the local network, so
        // the TV reads it directly and keeps no second copy (a copy assembled from several requests
        // could join parts of two different files of the same track).
        val factory: DataSource.Factory = com.music.spotui.tvsync.PhoneLanDataSource.Factory(confirmed)
        val itemBuilder = MediaItem.Builder()
            .setUri(Uri.parse("http://${confirmed.host}:${confirmed.port}${confirmed.pathAndQuery}"))
            .setMediaId(identity.token.toString())
            .setMimeType(confirmed.mimeType)
        val media = ProgressiveMediaSource.Factory(factory).createMediaSource(itemBuilder.build())
        val restorePos = takeRestorePosition(query)
        markPlayerLocality(player, isLocal = false)
        SoundFx.prepareTrack(appContext, player, song)
        player.setMediaSource(media, restorePos)
        player.playWhenReady = userPausedRequestToken != token
        player.prepare()
    }

    /**
     * The media source for a paired phone's stream, for a standby player on the TV build. It reads
     * the stream the same way [playFromPhoneLan] does.
     */
    fun phoneLanStandbySource(
        confirmed: com.music.spotui.tvsync.ConfirmedPhoneStream,
        identity: NativePlaybackIdentity,
    ): MediaSource {
        val factory: DataSource.Factory = com.music.spotui.tvsync.PhoneLanDataSource.Factory(confirmed)
        val item = MediaItem.Builder()
            .setUri(Uri.parse("http://${confirmed.host}:${confirmed.port}${confirmed.pathAndQuery}"))
            .setMediaId(identity.token.toString())
            .setMimeType(confirmed.mimeType)
            .build()
        return ProgressiveMediaSource.Factory(factory).createMediaSource(item)
    }

    /**
     * Records that the standby adopted for [query] streams from the paired phone, so a failure of
     * that stream is handled as in [playFromPhoneLan] (the TV's own sources continue the song).
     */
    fun adoptPhoneLanStandby(query: String) {
        phoneLanStreamQuery = query
        phoneLanStreamToken = currentRequestToken
    }

    /** Reads what the download [query] was saved as, which takes files, and names it once it is known. */
    private fun showQualityOfDownload(query: String) {
        val app = appCtx ?: return
        scope.launch {
            val saved = withContext(Dispatchers.IO) { DownloadSources.formatOf(app, query) } ?: return@launch
            if (currentRequest == query && currentSource == "Downloaded") currentQuality = saved
        }
    }

    /**
     * Plays a local file (downloaded or captured audio) through the native player, waiting for
     * Spotify teardown when required and optionally restoring the saved position.
     */
    private suspend fun playFromLocalPath(
        path: String,
        requestToken: Long,
        handoffPlan: SpotifyWebPlayer.NativeHandoffPlan?,
        shouldRestorePosition: Boolean,
        sourceLabel: String? = null,
        qualityLabel: String? = null,
    ) {
        val p = player ?: return
        if (handoffPlan != null && handoffPlan.waitForSpotifyTeardown) delay(750)
        appCtx?.let { stopVisualizerCaptureIfIdle(it) }
        if (!isCurrentPlaybackRequest(currentRequest, requestToken)) return
        val identity = newNativePlaybackIdentity(currentRequest)
        if (!isCurrentPlaybackRequest(identity.query, requestToken)) return
        val song = songForQuery(currentRequest)
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(song?.title.orEmpty(), song?.singer.orEmpty(), song?.coverUri.orEmpty(), song?.album.orEmpty())
        currentSource = sourceLabel ?: if (path.startsWith("content://") && !com.music.spotui.stream.DownloadFolder.isDocument(path)) "Local" else "Downloaded"
        currentQuality = qualityLabel ?: "Offline"
        if (currentSource == "Downloaded" && qualityLabel == null) showQualityOfDownload(currentRequest)
        nativeIdentityByPlayer[p] = identity
        markPlayerLocality(p, isLocal = true)
        appCtx?.let { SoundFx.prepareTrack(it, p, song) }
        p.setMediaItem(buildMediaItem(path, null, identity))
        p.prepare()
        val episodeId = com.music.spotui.podcast.npv.EpisodeNow.episodeId(identity.query)
        if (shouldRestorePosition) {
            var restored = takeRestorePosition(identity.query)
            val app = appCtx
            // A downloaded episode goes on where the listener stopped, as a streamed one does.
            if (episodeId != null && app != null) {
                restored = com.music.spotui.podcast.PodcastProgress.startPosition(
                    app, episodeId, restored, song?.durationMs?.toLong() ?: 0L, inFile = true,
                )
            }
            if (restored > 0L && isCurrentPlaybackRequest(identity.query, requestToken)) {
                p.seekTo(restored)
            }
        }
        if (episodeId != null) appCtx?.let { app ->
            com.music.spotui.podcast.PodcastProgress.track(app)
            com.music.spotui.podcast.InsertedAds.startSaved(app, episodeId, File(path), song?.durationMs?.toLong() ?: 0L)
            com.music.spotui.podcast.SponsorSkip.track(app)
        }
        if (userPausedRequestToken == requestToken) return
        p.play()
        if (isCurrentPlaybackRequest(identity.query, requestToken)) {
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
            if (NativeHandoffGuard.shouldReassertLocalPlayback(
                    reassertLocalPlayback = handoffPlan?.reassertLocalPlayback == true,
                    userPaused = userPausedRequestToken == requestToken,
                )
            ) {
                reassertLocalPlaybackAfterGuardedSpotifyHandoff(identity.query, requestToken, identity)
            }
        }
    }

    /**
     * Reports whether a Spotify-backed route is still preparing. While the protected route owns
     * playback, only its own preparing flag counts; after it has started, playback is no longer
     * reported as preparing, so the play state and the position display can update.
     */
    fun isPreparingSpotifyPlayback(): Boolean {
        if (com.music.spotui.tvsync.TvCast.active || com.music.spotui.cast.SpeakerCast.active) return false
        if (com.music.spotui.connect.RemoteFollow.live) return false
        if (rateLimitRetryJob?.isActive == true) return true
        if (ProtectedSpotify.owns()) return ProtectedSpotify.preparing()
        return SpotifyWebPlayer.isPreparing
    }

    /**
     * Reports whether playback is actively buffering, resolving a stream, or waiting to resume
     * after a poor/dropped connection. Used by Now Playing and MiniPlayer to display the loading
     * indicator instead of a paused state.
     */
    fun isBufferingOrLoading(): Boolean {
        if (com.music.spotui.tvsync.TvCast.active || com.music.spotui.connect.RemoteFollow.live) return false
        // While a Cast speaker is the output, its own loading state is shown (see SpeakerCast).
        if (com.music.spotui.cast.SpeakerCast.active) return com.music.spotui.cast.SpeakerCast.isBuffering()
        if (networkRecoveryActive || networkRecoveryJob?.isActive == true) return awaitingStart
        if (rateLimitRetryJob?.isActive == true) return true
        if (userPausedRequestToken == currentRequestToken) return false
        if (isPreparingSpotifyPlayback()) return true
        if (awaitingStart && !holdingFailedTrack) return true
        val p = player
        if (p != null && !webPlaybackActive() && p.playWhenReady && p.playbackState == Player.STATE_BUFFERING) {
            return true
        }
        if (nativeBuffering && !webPlaybackActive()) return true
        return false
    }

    fun isRebuffering(): Boolean = nativeBuffering && !awaitingStart

    private fun reassertLocalPlaybackAfterGuardedSpotifyHandoff(query: String, token: Long, identity: NativePlaybackIdentity) {
        reassertJob?.cancel()
        reassertJob = scope.launch(Dispatchers.Main) {
            for (ms in NativeHandoffGuard.REASSERT_DELAYS_MS) {
                delay(ms)
                if (!isCurrentPlaybackRequest(query, token)) return@launch
                if (userPausedRequestToken == token) return@launch
                val p = player ?: return@launch
                if (nativeIdentityByPlayer[p] !== identity) return@launch
                if (!p.isPlaying) p.play()
            }
        }
    }

    @Volatile
    var appCtx: Context? = null

    @Volatile
    private var boundState: CurrentSongState? = null

    private var currentPlayerFilter: CrossfadeFilterAudioProcessor? = null
    private var currentPlayerVisualizer: BeatVisualizerAudioProcessor? = null
    private var secondaryPlayer: ExoPlayer? = null
    private var secondaryPlayerFilter: CrossfadeFilterAudioProcessor? = null
    private var secondaryPlayerVisualizer: BeatVisualizerAudioProcessor? = null

    @Volatile
    private var isCrossfading: Boolean = false
    private var crossfadeJob: Job? = null
    private var positionWatchJob: Job? = null

    /** Counts bindings of the session state; see [stateBinding]. */
    @Volatile
    private var stateBindingCount = 0L

    fun bindState(state: CurrentSongState) {
        boundState = state
        stateBindingCount++
    }

    /**
     * Ends the binding of [state] when the playback service that made it is destroyed, so work
     * that arrives afterwards (a pick from another device, for example) finds no session and is
     * refused instead of being accepted without a player. A later service binds again.
     */
    fun unbindState(state: CurrentSongState) {
        if (boundState !== state) return
        boundState = null
        stateBindingCount++
    }

    /**
     * Identifies the current binding of the session state. It changes on every bind and unbind,
     * so a result that was requested under one binding can be dropped when it arrives under
     * another, even when a new service bound the same state object again.
     */
    fun stateBinding(): Long = stateBindingCount

    fun currentState(): CurrentSongState? = boundState

    /**
     * True while a song plays or is being started (a tap, a skip or a resume that is still
     * preparing). Work that prepares later songs ahead waits for this. Safe on any thread.
     */
    fun playingOrStarting(): Boolean {
        if (awaitingStart) return true
        val state = boundState ?: return false
        return state.playingState.value || state.preparingState.value
    }

    fun isCrossfadeActive(): Boolean = isCrossfading

    fun videoIdFromYouTubeLink(text: String): String? {
        val match = Regex("(?:v=|be/|shorts/|embed/)([\\w-]{11})").find(text)
        return match?.groupValues?.get(1)
    }

    /**
     * Restores the saved position for [query] when it belongs to the current request, and
     * clears the restore point afterwards.
     */
    private fun takeRestorePosition(query: String): Long =
        restorePoint.take(restorePreferences(), query, isCurrentPlaybackRequest(query, currentRequestToken)) {
            Log.i(TAG, it)
        }

    /**
     * The default preferences that hold the restore point. A cold start restores the session
     * before the player exists (PlaybackService.onCreate and the UI both do it before
     * ensurePlayer sets appCtx), so the application context is used then; without it the
     * position was never stored and playback started at 0:00.
     */
    private fun restorePreferences(): android.content.SharedPreferences? = runCatching {
        android.preference.PreferenceManager.getDefaultSharedPreferences(
            appCtx ?: com.music.spotui.MyApplication.instance,
        )
    }.getOrNull()

    /**
     * Returns the restored position for [query] once, for playback routes that prepare their own
     * player (Direct, and a parked Direct session). Returns 0 when the restore point names another
     * request, the request is no longer current, or the position was already used.
     */
    @JvmStatic
    fun takeRestorePositionFor(query: String?): Long {
        if (query.isNullOrBlank()) return 0L
        return takeRestorePosition(query)
    }

    /**
     * Keeps the loaded song and its position as the restore point before the player is released,
     * so a later play without a loaded item resumes this song rather than an older restore point.
     * Main thread.
     */
    @JvmStatic
    fun keepRestorePointBeforeRelease() {
        val (query, position) = resumePoint() ?: return
        val duration = runCatching { getDuration() }.getOrDefault(0L)
        setRestorePoint(query, ResumePoint.storedPosition(position, duration))
    }

    /**
     * Ends the held start target of [query]: a route started playing it, so a later start of the
     * same request begins at 0 unless a new restore point is set. Used by routes that do not pass
     * through the start watch (a resumed parked Direct session).
     */
    @JvmStatic
    fun restoreTargetUsed(query: String?) {
        if (!query.isNullOrBlank()) restorePoint.clearStart(query)
    }

    /**
     * Discards the restore point and the held start target of [query], for a start of the same
     * song from its beginning (repeat).
     */
    @JvmStatic
    fun discardRestorePoint(query: String?) {
        if (!query.isNullOrBlank()) restorePoint.discard(restorePreferences(), query)
    }

    /**
     * Seeks the current request through a Direct attempt that owns it. Returns false when no
     * Direct attempt takes the seek. While the request has not started, the requested position
     * is also held as its start target, unchanged: a fallback route then starts there, and a
     * Direct attempt that did not know the track length yet (it limits a seek to the length)
     * receives it again once the length is known (see [ensureCreated]). Main thread.
     */
    @JvmStatic
    fun seekDirect(positionMs: Long): Boolean {
        val target = positionMs.coerceAtLeast(0L)
        if (!ProtectedSpotify.seekTo(target)) return false
        // A start target that is still held after the attempt reached its first frame paused is
        // replaced as well: a fallback route, a retry after a failure or a rebuilt player then
        // starts at this seek, not at the older target.
        if (startPending() || restorePoint.hasStartTarget(currentRequest)) {
            restorePoint.holdStart(currentRequest, target)
        } else {
            restorePoint.noteSeek()
        }
        return true
    }

    /**
     * Whether the current request still waits for a route to play it: a route is starting it, it
     * waits for the connection or after a failure, or a Direct attempt owns it without having
     * played (it prepares, or it is paused before its first audio, or it waits for Play after a
     * failure), or the player still holds the song before it because the start was paused
     * during the lookup. A seek made meanwhile becomes its start target. Main thread.
     */
    internal fun startPending(): Boolean = currentRequest.isNotBlank() &&
        (awaitingStart || networkRecoveryActive || holdingFailedTrack || ProtectedSpotify.unfinished() ||
            deferredStartToken == currentRequestToken || holdsOutgoingItem())

    /**
     * A request paused before its route started (see [pause]) stays paused when the route takes
     * it. Routes that load a player paused do so; a route that starts audio on its own (the web
     * player, an adopted standby) is not taken for such a request. For the web player, which is
     * the last route, the request is held instead: it starts on [play], and its start position,
     * including a seek made meanwhile, is kept for that start. Returns true when the request was
     * held. Main thread.
     */
    private fun deferPausedStart(query: String, token: Long): Boolean {
        if (userPausedRequestToken != token || !isCurrentPlaybackRequest(query, token)) return false
        deferredStartToken = token
        boundState?.updatePreparingState(false)
        Log.i(TAG, "paused start of '$query' waits for Play before the web player starts it")
        return true
    }

    /**
     * Whether the player still holds, without an identity, the media item it held when the
     * current request started (see [previousSongItem]). Play and seeks then belong to the
     * current request, not to that earlier song. Main thread.
     */
    private fun holdsOutgoingItem(): Boolean {
        val p = player ?: return false
        val item = previousSongItem ?: return false
        // Once the web player has the current request, the native player's earlier item is no
        // longer part of the start.
        if (webPlaysCurrentRequest()) return false
        return nativeIdentityByPlayer[p] == null && runCatching { p.currentMediaItem }.getOrNull() === item
    }

    /**
     * True while the web player owns playback and its latest request is the current request's
     * track. Main thread.
     */
    private fun webPlaysCurrentRequest(): Boolean {
        if (!SpotifyWebPlayer.ownsPlayback || ProtectedOwnership.nativeOwns()) return false
        val song = songForQuery(currentRequest) ?: return false
        val trackId = spotifyTrackIdForPlayback(song)
        return trackId.isNotBlank() && SpotifyWebPlayer.requestedTrackId == trackId
    }

    /**
     * Hands the start position of [query] to the route that takes over after a Direct attempt
     * for it failed, before that attempt's player is detached. When [reached] is true,
     * [positionMs] is the position the attempt reached while it played, which replaces any held
     * target. Otherwise [positionMs] is the attempt's own target, which is used only when no
     * start target is held for [query]: a held target is the listener's latest intent, and the
     * attempt may have limited its own to a length it did not know yet. Returns the start
     * target that the next route receives. Main thread.
     */
    @JvmStatic
    fun handOverDirectStart(query: String?, positionMs: Long, reached: Boolean): Long {
        if (query.isNullOrBlank() || query != currentRequest) return 0L
        val target = positionMs.coerceAtLeast(0L)
        if (reached || (!restorePoint.hasStartTarget(query) && target > 0L)) {
            restorePoint.holdStart(query, target)
            Log.i(TAG, "Direct handed over the start position of $target ms (reached=$reached)")
        }
        return restorePoint.startTarget(query)
    }

    /**
     * Whether request [token] for [query] may be served by the prepared standby player. The
     * standby starts from the beginning and starts playing as it is adopted, so it serves only a
     * start from the beginning that was not paused meanwhile (see [deferPausedStart]).
     */
    private fun mayAdoptStandby(query: String, token: Long): Boolean =
        !startsMidway(query) && userPausedRequestToken != token

    /**
     * Whether [query] has a start position past the beginning waiting for it (a held start target,
     * or a stored restore point that no route has taken). A prepared standby starts at the
     * beginning and cannot apply it, so the request then takes a route that takes the position.
     */
    private fun startsMidway(query: String): Boolean =
        if (restorePoint.hasStartTarget(query)) {
            restorePoint.startTarget(query) > 0L
        } else {
            restorePoint.storedTarget(restorePreferences(), query) > 0L
        }

    /** The number of position intents recorded so far (see [RestorePoint.revision]). */
    @JvmStatic
    fun startIntentRevision(): Long = restorePoint.revision

    /**
     * Whether the web player may still apply a position that a failed Direct attempt for [query]
     * handed over at intent [revision]: the request is current, the web player plays it, and no
     * newer seek or restore point has arrived since. Main thread.
     */
    @JvmStatic
    fun webMayApplyHandOver(query: String?, revision: Long): Boolean =
        query != null && query == currentRequest && SpotifyWebPlayer.ownsPlayback && restorePoint.revision == revision

    /**
     * Seeks the current song for the web session player: the active remote output first, then a
     * Direct attempt that owns the song, then the web player. The seek is recorded as the newest
     * position intent. Main thread.
     */
    @JvmStatic
    fun seekWebSession(positionMs: Long) {
        val target = positionMs.coerceAtLeast(0L)
        if (forwardSeekToRemote(target)) return
        if (seekDirect(target)) return
        restorePoint.noteSeek()
        SpotifyWebPlayer.seekTo(target)
    }

    /**
     * Sends a seek of the current song to the active remote output (a paired TV, a Cast
     * speaker or a followed Spotify device). Returns true when one took it.
     */
    @JvmStatic
    fun forwardSeekToRemote(positionMs: Long): Boolean =
        com.music.spotui.tvsync.TvCast.forwardSeek(positionMs) ||
            com.music.spotui.cast.SpeakerCast.forwardSeek(positionMs) ||
            com.music.spotui.connect.RemoteFollow.forwardSeek(positionMs)

    private fun remoteOutputActive(): Boolean =
        com.music.spotui.tvsync.TvCast.active || com.music.spotui.cast.SpeakerCast.active ||
            com.music.spotui.connect.RemoteFollow.active

    /**
     * Whether the local player holds the current request, so that its position and length are
     * the current song's. While a new song is prepared the player can still hold the previous
     * one. Main thread.
     */
    @JvmStatic
    fun holdsCurrentRequest(): Boolean {
        val p = player ?: return false
        val query = currentRequest.takeIf { it.isNotBlank() } ?: return false
        return nativeIdentityByPlayer[p]?.query == query
    }

    /**
     * The position a relative seek (forward or back) of the current song starts from, given the
     * session's reported position [reportedMs]. Web playback and a remote output report their own
     * position. Otherwise a Direct seek that has not been applied comes first, so repeated
     * presses add up (with the unchanged start target while the request starts); then the
     * reported position when the player holds the current song; otherwise the song's intended
     * start, because the reported position may belong to the previous song. Main thread.
     */
    @JvmStatic
    fun relativeSeekBase(reportedMs: Long): Long {
        if (remoteOutputActive()) return getCurrentPosition()
        if (SpotifyWebPlayer.ownsPlayback) return reportedMs
        val query = currentRequest
        if (startPending() && restorePoint.hasStartTarget(query)) return restorePoint.startTarget(query)
        if (ProtectedSpotify.hasPendingSeek()) return ProtectedSpotify.pendingSeekPosition()
        if (holdsCurrentRequest()) return reportedMs
        // Nothing holds the song yet: its stored restore point, when no route has taken it, is
        // where it would start.
        val resume = (query.takeIf { it.isNotBlank() } ?: requestToResume()) ?: return 0L
        return restorePoint.storedTarget(restorePreferences(), resume)
    }

    /**
     * The upper bound of a relative seek of the current song: the reported length [reportedMs]
     * when it is the current song's, otherwise the catalog length [catalogMs], or no bound
     * ([C.TIME_UNSET]) when that is unknown. Main thread.
     */
    @JvmStatic
    fun relativeSeekBound(reportedMs: Long, catalogMs: Long): Long = when {
        remoteOutputActive() -> getDuration().takeIf { it > 0L } ?: C.TIME_UNSET
        SpotifyWebPlayer.ownsPlayback || holdsCurrentRequest() -> reportedMs
        else -> catalogMs.takeIf { it > 0L } ?: C.TIME_UNSET
    }

    private fun discardRestorePointForDifferentRequest(newRequest: String) =
        restorePoint.discardFor(restorePreferences(), newRequest)

    private fun discardRestorePointForWebPlayback() = restorePoint.discardStoredPosition(restorePreferences())

    fun setRestorePoint(query: String, positionMs: Long) = restorePoint.set(restorePreferences(), query, positionMs)

    private fun playablePosition(): Long {
        val p = player ?: return 0L
        if (ProtectedSpotify.hasPendingSeek()) return ProtectedSpotify.pendingSeekPosition()
        return p.currentPosition.coerceAtLeast(0L)
    }

    fun isPlaying(): Boolean {
        // While a paired TV is the output, the TV's state is reported (see TvCast).
        com.music.spotui.tvsync.TvCast.isPlaying()?.let { return it }
        com.music.spotui.cast.SpeakerCast.isPlaying()?.let { return it }
        com.music.spotui.connect.RemoteFollow.isPlaying()?.let { return it }
        val p = player ?: return false
        return try {
            p.isPlaying
        } catch (ignored: Exception) {
            false
        }
    }

    /**
     * Whether music plays or starts by itself: a song that is being started, or one that waits for a
     * server or for the connection. What takes over the sound pauses the player in all these cases.
     */
    fun playsOrWaits(): Boolean = isPlaying() || awaitsSong || isBufferingOrLoading()

    /** Pauses a song that waits after a failure and would start by itself. Main thread. */
    fun endWait() {
        if (networkRecoveryActive) pause()
    }

    /**
     * Starts or resumes playback. With no media item loaded (for example after a cold start that
     * restored the last song paused), the restored query is played again through [playSong], as
     * the shipped build does. A pending account replay takes precedence.
     */
    fun play() {
        if (com.music.spotui.tvsync.TvCast.forwardPlay()) return
        if (com.music.spotui.cast.SpeakerCast.forwardPlay()) return
        if (com.music.spotui.connect.RemoteFollow.forwardPlay()) return
        if (rateLimitRetryJob?.isActive == true) return
        userPausedRequestToken = -1L
        appCtx?.let { ctx ->
            // After the list ended, Play starts the song that was selected at its beginning.
            listEndCue?.let { cued ->
                listEndCue = null
                markNextPlayOrigin("resume")
                playSong(requestToResume() ?: cued, ctx)
                return
            }
            // A paused start that was held back (see deferPausedStart) starts now, from the
            // position it holds.
            if (deferredStartToken == currentRequestToken && currentRequest.isNotBlank()) {
                deferredStartToken = -1L
                continueCurrentRequest()
                markNextPlayOrigin("resume")
                playSong(currentRequest, ctx)
                return
            }
            if ((networkRecoveryActive || holdingFailedTrack) && currentRequest.isNotBlank()) {
                if (awaitingStart) return
                SpotifyTokenProvider.retryNow()
                OrpheonRuntime.retryNow()
                markNextPlayOrigin("manual-retry")
                playSong(currentRequest, ctx)
                return
            }
            if (PlaybackAccounts.replayOnPlay()) return
            if (ProtectedSpotify.playPending()) return
            if (!webPlaybackActive()) {
                val transitionPending = (awaitingStart || pluginResolvingToken == currentRequestToken ||
                    holdsOutgoingItem()) && nativeIdentityByPlayer[player] == null
                if (transitionPending) {
                    if (!awaitingStart) watchStart(ctx, currentRequest, currentRequestToken)
                    return
                }
                if (!hasMediaItems() && resumeRestoredQuery(ctx)) return
                player?.play()
                boundState?.updatePlayingState(true)
                nativePlayingChanged?.invoke(true)
            } else if (SpotifyWebPlayer.hasVerifiedCurrentItem()) {
                SpotifyWebPlayer.resume()
            }
        }
    }

    private fun hasMediaItems(): Boolean {
        val p = player ?: return false
        return try {
            p.mediaItemCount > 0
        } catch (ignored: Exception) {
            false
        }
    }

    /**
     * Resumes the restored playback point. Returns true when a resume was started. The restored
     * query is played through [playSong]. Without one, the web player resumes when it is enabled
     * and no silent prefetch is running.
     */
    private fun resumeRestoredQuery(ctx: Context): Boolean {
        val query = requestToResume()
        if (query != null) {
            // Resuming keeps the start target of a song that was paused while it started.
            markNextPlayOrigin("resume")
            playSong(query, ctx)
            return true
        }
        if (!SpotifyWebPlayer.isSilentPrefetching) {
            SpotifyWebPlayer.resume()
            return true
        }
        return false
    }

    /**
     * The request [resumeRestoredQuery] plays: the restore point when it names the selected song,
     * then the current request when it does, then the selected song's address. Without a
     * selection, the restore point and then the current request. A restore point left from an
     * earlier song never replaces the selected one.
     */
    private fun requestToResume(): String? {
        val restore = restoreQuery?.takeIf { it.isNotBlank() }
        val current = currentRequest.takeIf { it.isNotBlank() }
        val selected = boundState?.let { state ->
            val queue = state.queue.value
            val id = state.songId.value
            (queue.getOrNull(state.songIndex.value)?.takeIf { it.id == id } ?: queue.firstOrNull { it.id == id })?.url
        }?.takeIf { it.isNotBlank() } ?: return restore ?: current
        return when (selected) {
            restore -> restore
            current -> current
            else -> selected
        }
    }

    fun pause() {
        if (com.music.spotui.tvsync.TvCast.forwardPause()) return
        if (com.music.spotui.cast.SpeakerCast.forwardPause()) return
        if (com.music.spotui.connect.RemoteFollow.forwardPause()) return
        // A pause during a version switch also stops the outgoing sound that still plays.
        if (blendHolder != null) releaseBlendHolder(appCtx)
        rateLimitRetryJob?.cancel()
        rateLimitRetryJob = null
        cancelNetworkRecovery()
        userPausedRequestToken = currentRequestToken
        reassertJob?.cancel()
        awaitingStart = false
        NetworkNotice.playbackStartEnded(currentRequestToken, false, false)
        startWatchdog?.cancel()
        appCtx?.let {
            if (ProtectedSpotify.pausePending()) return
            if (!webPlaybackActive()) {
                player?.pause()
                boundState?.updatePlayingState(false)
                nativePlayingChanged?.invoke(false)
                ResumePoint.saveNow()
            }
        }
    }

    /**
     * Ends playback after the last song of a list (see [com.music.spotui.play.ListEnd]). The
     * player keeps the song that ended, paused, so the media notification stays with a Play
     * button. [query], the first song of the list, becomes the song that a Play starts, from its
     * beginning; no stream is resolved and no provider is asked until then. Main thread.
     */
    @JvmStatic
    fun cueAfterListEnd(query: String) {
        rateLimitRetryJob?.cancel()
        rateLimitRetryJob = null
        cancelNetworkRecovery()
        reassertJob?.cancel()
        awaitingStart = false
        startWatchdog?.cancel()
        cancelCrossfade()
        runCatching { player?.playWhenReady = false }
        restorePoint.discard(restorePreferences(), query)
        listEndCue = query
        // The source and quality shown belonged to the song that ended.
        currentSource = ""
        currentQuality = ""
        nativePlayingChanged?.invoke(false)
    }

    fun stop() {
        rateLimitRetryJob?.cancel()
        rateLimitRetryJob = null
        cancelNetworkRecovery()
        userPausedRequestToken = -1L
        reassertJob?.cancel()
        awaitingStart = false
        NetworkNotice.playbackStartEnded(currentRequestToken, false, false)
        startWatchdog?.cancel()
        pluginResolveJob?.cancel()
        currentRequestToken = playbackRequestSequence.incrementAndGet()
        cancelCrossfade()
        clearRadioTitleWatcher()
        if (blendHolder != null) releaseBlendHolder(appCtx)
        player?.stop()
    }

    /**
     * Moves the current song to [position], on whichever player or device has it, and tells the
     * seek bars ([positionMs]): while the song is paused they do not look for a new position
     * themselves. Returns false when there is no song to move. Main thread.
     */
    fun seekTo(position: Long): Boolean {
        if (!moveTo(position)) return false
        positionState.tryEmit(position.coerceAtLeast(0L))
        return true
    }

    private fun moveTo(position: Long): Boolean {
        if (forwardSeekToRemote(position)) return true
        // A seek after the list ended belongs to the selected song, which has not started: the
        // position is held as its start target and the player that holds the ended song is left alone.
        listEndCue?.let { cued ->
            restorePoint.holdStart(cued, position.coerceAtLeast(0L))
            ResumePoint.noteSeek()
            return true
        }
        PlaybackStart.DirectPcmTap.notifySeek()
        val target = position.coerceAtLeast(0L)
        if (seekDirect(target)) {
            ResumePoint.noteSeek()
            return true
        }
        // A seek belongs to the current request. While the web player has that request, the
        // seek goes to it, also before its audio starts; it replaces the start position the web
        // player still holds for it (see SpotifyWebPlayer.seekTo).
        if (webPlaysCurrentRequest()) {
            restorePoint.noteSeek()
            SpotifyWebPlayer.seekTo(target)
            ResumePoint.noteSeek()
            return true
        }
        val pending = startPending()
        if (pending) {
            // The song is still being started, or waits to be retried: the route that starts it
            // begins at this position (the beginning included), which replaces any earlier start
            // target. A seek to the beginning also drops a restore point no route has taken yet.
            if (target == 0L) restorePoint.discard(restorePreferences(), currentRequest)
            restorePoint.holdStart(currentRequest, target)
            if (!holdsCurrentRequest()) {
                ResumePoint.noteSeek()
                return true
            }
        } else {
            restorePoint.noteSeek()
            // While the web player plays the song, the seek goes to it; the native player then
            // holds no current song (the seek bar, a remote, podcast skips all arrive here).
            if (SpotifyWebPlayer.ownsPlayback && webPlaybackActive()) {
                SpotifyWebPlayer.seekTo(target)
                ResumePoint.noteSeek()
                return true
            }
        }
        val p = player
        if (p == null || p.mediaItemCount == 0) {
            if (pending) return true
            // Nothing is loaded (a restored song before its first play): the seek moves the
            // position the song resumes from.
            val resume = requestToResume() ?: return false
            setRestorePoint(resume, target)
            // No player position can be read for it later, so the target is stored now.
            ResumePoint.saveUnloadedSeek(resume, target)
            return true
        }
        holdOffloadForSeek()
        p.seekTo(target)
        CrossfadeStart.watch()
        ResumePoint.noteSeek()
        return true
    }

    /**
     * True when the native player holds the current request, has no Direct seek pending and is
     * ready to play, so its position is the listener's real position. Main thread.
     */
    @JvmStatic
    fun isLoadedAndReady(): Boolean {
        val p = player ?: return false
        if (ProtectedSpotify.hasPendingSeek()) return false
        val query = currentRequest.takeIf { it.isNotBlank() } ?: return false
        return p.playbackState == Player.STATE_READY && nativeIdentityByPlayer[p]?.query == query
    }

    /**
     * Fills the duration of a song whose Spotify length is unknown, from the length the native
     * player reports for the request it is playing. The player must be ready, and the request
     * and media item must both belong to the same identity. A known duration is never replaced.
     */
    private fun updateKnownDuration(owner: ExoPlayer) {
        if (player !== owner || owner.playbackState != Player.STATE_READY) return
        val identity = nativeIdentityByPlayer[owner] ?: return
        val duration = playbackDurationForRequest(currentRequest, identity.query, identity.token.toString(),
            owner.currentMediaItem?.mediaId, owner.duration)
        if (duration <= 0) return
        val song = songByQuery[identity.query] ?: return
        if (song.durationMs > 0) return
        val updated = song.copy(durationMs = duration)
        registerSongs(listOf(updated))
        boundState?.updateMissingDuration(identity.query, duration)
    }

    /**
     * Whether the local player still holds the song that played before the current request,
     * or nothing: the current song is being looked up or prepared, or its start failed or was
     * paused before a route loaded it. The player's length and position then belong to the
     * earlier song, so the catalog length and the song's start position are reported instead.
     * This also holds before the first play after a restore: no request has started and the
     * player holds nothing, so the selected song's length and stored position are reported.
     * Main thread.
     */
    @JvmStatic
    fun showsPreviousSong(): Boolean {
        val p = player ?: return false
        if (listEndCue != null) return true
        val query = currentRequest.takeIf { it.isNotBlank() }
            ?: return !hasMediaItems() && requestToResume() != null
        val identity = nativeIdentityByPlayer[p]
        if (identity?.query == query) return false
        if (awaitingStart && identity == null) return true
        if (identity != null) return false
        // A Direct attempt loads the current song into this player without an identity, so the
        // player still shows the earlier song only while it holds the same item as before.
        val item = runCatching { p.currentMediaItem }.getOrNull()
        return item == null || item === previousSongItem
    }

    fun getDuration(): Long {
        com.music.spotui.tvsync.TvCast.durationMs()?.let { return it }
        com.music.spotui.cast.SpeakerCast.durationMs()?.let { return it }
        com.music.spotui.connect.RemoteFollow.durationMs()?.let { return it }
        val p = player
        if (p == null || showsPreviousSong()) {
            val query = reportedQuery() ?: return 0L
            return songByQuery[query]?.durationMs?.toLong()?.takeIf { it > 0L } ?: 0L
        }
        return try {
            if (p.duration == C.TIME_UNSET) 0L else p.duration
        } catch (ignored: Exception) {
            0L
        }
    }

    /**
     * The request whose length and start position are reported while no player holds it: the
     * current request, or before the first play after a restore the request a play would resume.
     */
    private fun reportedQuery(): String? = listEndCue ?: currentRequest.takeIf { it.isNotBlank() } ?: requestToResume()

    /**
     * Returns the playback position in milliseconds. A pending seek takes precedence, then the
     * web player position while it is the active route, then the native player position.
     */
    fun getCurrentPosition(): Long {
        com.music.spotui.tvsync.TvCast.positionMs()?.let { return it }
        com.music.spotui.cast.SpeakerCast.positionMs()?.let { return it }
        com.music.spotui.connect.RemoteFollow.positionMs()?.let { return it }
        if (ProtectedSpotify.hasPendingSeek()) return ProtectedSpotify.pendingSeekPosition()
        if (webPlaybackActive()) return SpotifyWebPlayer.positionMs
        val p = player
        if (p == null || showsPreviousSong()) {
            val query = reportedQuery() ?: return 0L
            return if (restorePoint.hasStartTarget(query)) {
                restorePoint.startTarget(query)
            } else {
                restorePoint.storedTarget(restorePreferences(), query).coerceAtLeast(0L)
            }
        }
        return p.currentPosition
    }

    /** The playback speed of the active native player, or 1 when none is active. */
    fun getPlaybackSpeed(): Float = runCatching { player?.playbackParameters?.speed }.getOrNull() ?: 1f

    fun togglePlayback() {
        if (connectionWaitState.value == ConnectionWait.RETRY_AVAILABLE) {
            play()
        } else if (networkRecoveryActive || rateLimitRetryJob?.isActive == true || isPlaying()) {
            pause()
        } else {
            play()
        }
    }

    fun release() {
        rateLimitRetryJob?.cancel()
        rateLimitRetryJob = null
        cancelNetworkRecovery()
        userPausedRequestToken = -1L
        reassertJob?.cancel()
        awaitingStart = false
        NetworkNotice.playbackStartEnded(currentRequestToken, false, false)
        startWatchdog?.cancel()
        // A source resolution still running belongs to the session being released, as in stop().
        pluginResolveJob?.cancel()
        currentRequestToken = playbackRequestSequence.incrementAndGet()
        cancelCrossfade()
        // A version switch that is still blending keeps the outgoing player; it ends with the rest.
        if (blendHolder != null) releaseBlendHolder(appCtx)
        positionWatchJob?.cancel()
        stopPositionWatch()
        // A seek still waiting to be saved belongs to the player being released.
        ResumePoint.forgetSeek()
        val releasingPlayer = player
        clearRadioTitleWatcher()
        if (releasingPlayer != null) {
            PlaybackStart.DirectPcmTap.onTrackStopping(releasingPlayer, appCtx, currentRequest)
            nativeIdentityByPlayer.remove(releasingPlayer)
            PlaybackStart.forgetPlayer(releasingPlayer)
            releaseDecodedHold(releasingPlayer)
            releasingPlayer.release()
        }
        player = null
        activeDeferredFactory?.cancel()
        activeDeferredFactory = null
        activePluginStreamSource?.close()
        activePluginStreamSource = null
        // The released player no longer reads its cache entry, so the entry may be trimmed again.
        setActiveCacheKey(null)
        secondaryPlayer?.release()
        secondaryPlayer = null
    }

    /**
     * Entry point for all playback requests. Native sources are offered the request first, in the
     * shipped order: the configured stream engine, then Direct. The browser plays the request only
     * when neither accepts it, and the native player resolves a stream or a captured/local file
     * when the browser is unavailable.
     */
    fun playSong(query: String, context: Context) {
        val appContext = context.applicationContext
        // Any start other than the one a version switch asked for ends that switch's outgoing sound.
        if (blendHolder != null) {
            if (blendStartPending) blendStartPending = false else releaseBlendHolder(appContext)
        }
        listEndCue = null
        val markedOrigin = nextPlayOrigin
        val playOrigin = consumePlayOrigin()
        val continuesRequest = keepStartTargetFor == query
        keepStartTargetFor = null
        // A start the listener asked for (a list row, a queue row, a widget jump, Next or
        // Previous, the Now Playing pager, Replay, a media button or another device) counts as a
        // choice, so a start chosen earlier that is still loading its list, such as a media
        // browser pick, does not replace it (see CurrentSongState.noteUserSelection). Only an
        // origin the caller marked counts, because an unmarked start can be automatic. It is
        // counted before the request may be forwarded to a TV or speaker, which is still a choice.
        val listenerChoice = isListenerChoice(markedOrigin, playOrigin)
        if (listenerChoice) boundState?.noteUserSelection()
        settleFailureRun()
        if (listenerChoice) {
            consecutiveFailureSkips = 0
            listenerChosenRequest = query
        } else if (listenerChosenRequest != query) {
            listenerChosenRequest = null
        }
        // A start position the caller handed over with the request (see handOverStart) goes
        // with it to a TV or speaker that is the output and is used up there, so it is not left
        // for a later start on the phone. Any other start begins at 0 on that output.
        val handedStartMs = if (continuesRequest) restorePoint.storedTarget(restorePreferences(), query) else 0L
        // While a paired TV is the output, the chosen track plays there instead (see TvCast).
        // While a Cast speaker is the output, the chosen track plays there (see SpeakerCast).
        if (com.music.spotui.tvsync.TvCast.forwardPlaySong(query, handedStartMs) ||
            com.music.spotui.cast.SpeakerCast.forwardPlaySong(query, handedStartMs) ||
            com.music.spotui.connect.RemoteFollow.forwardPlaySong(query)
        ) {
            if (continuesRequest) discardRestorePoint(query)
            return
        }
        val userSelection = playOrigin == "user" || playOrigin == "media-button"
        if (userSelection) userStartedRequest = query else if (userStartedRequest != query) userStartedRequest = null
        // A listener's choice of the same song during a connection wait is a new start, not the
        // retry of the waiting one.
        val isNetworkRecovery = playOrigin == "network-recovery" || playOrigin == "manual-retry" ||
            (networkRecoveryActive && query == currentRequest && !isListenerChoice(markedOrigin, playOrigin))
        if (userSelection && query == currentRequest && awaitingStart &&
            (ProtectedSpotify.owns() || rateLimitRetryJob?.isActive == true ||
                (SystemClock.elapsedRealtime() - currentRequestStartedAtMs < 3_000L &&
                    (pluginResolvingToken == currentRequestToken || pluginStreamToken == currentRequestToken)))
        ) {
            Log.i(TAG, "Ignoring repeated tap while $query is preparing")
            return
        }
        rateLimitRetryJob?.cancel()
        rateLimitRetryJob = null
        if (!isNetworkRecovery) {
            cancelNetworkRecovery()
            lastFailureWasNetwork = false
        } else {
            networkRecoveryJob?.cancel()
            networkRecoveryJob = null
            networkRecoveryActive = true
            if (userSelection || playOrigin == "manual-retry") networkRecoveryAttempt = 0
            lastFailureWasNetwork = false
            connectionWaitState.value = ConnectionWait.NONE
            boundState?.updatePreparingState(true)
        }
        val offline = NetworkNotice.isOffline(appContext)
        val weakNetwork = NetworkNotice.isPoorOrOffline(appContext)
        // A whole copy on the phone, of whatever quality, is played first while the network is
        // weak and while Data saver is on.
        val preferCompleteCache = weakNetwork || DataMode.saverNow(appContext)
        val skip = PlaybackTransitionGuard.refresh(appContext)
        if (!isNetworkRecovery && !weakNetwork &&
            redirectUnavailableRequest(appContext, query, skip, userSelection)
        ) return
        val requestStartMs = android.os.SystemClock.elapsedRealtime()
        currentRequestStartedAtMs = requestStartMs
        startWatchdog?.cancel()
        pluginResolveJob?.cancel()
        reassertJob?.cancel()
        appCtx = appContext
        val requestToken = playbackRequestSequence.incrementAndGet()
        if (!advancingPastFailure && skipSpotifyOnceForRequest != query) failedQueueIds.clear()
        val song = songForQuery(query)
        val trackId = song?.let { spotifyTrackIdForPlayback(it) }.orEmpty().ifBlank { query }
        val originMsg = "play request origin=$playOrigin track=$trackId query=$query"
        Log.i(TAG, originMsg)
        PlaybackStart.recordDiagnostic(appContext, originMsg)

        PlaybackStart.restoreBackoff(appContext)
        val directFailureRestart = PlaybackStart.isDirectFailureRestart(query)
        val directHandoff = PlaybackStart.consumeDirectFallbackHandoff(appContext, query, song, requestToken)
        val skipWeb = skipSpotifyOnceForRequest == query
        val retryAfterFailure = directHandoff || skipWeb
        val outgoingQuery = currentRequest
        if (outgoingQuery.isNotBlank() && outgoingQuery != query) {
            noteOutgoingSong(appContext, outgoingQuery)
        }
        PredictiveCache.onPlayStarted(song)
        CopyPlays.songBegan(appContext)
        if (!offline) ProtectedSpotify.selected(appContext, query)
        PlaybackStart.selected(appContext, query, retryAfterFailure)
        ProtectedSpotify.selection()
        ProviderBridge.current().localPlayback(false)
        currentRequest = query
        cachedQuery = null
        currentRequestToken = requestToken
        if (song != null) {
            setNowPlayingMeta(song.title, song.singer, song.coverUri, song.album)
        }
        discardRestorePointForDifferentRequest(query)
        // A new start of the same song (a tap on any screen, a media browser or remote pick, a
        // skip onto another occurrence of it) begins anew: a start target held for an earlier
        // start of it, for example one paused before it played, is not carried over. Only
        // continuations keep it: fallbacks, retries, resuming and the restarts marked by
        // continueCurrentRequest. A position for the new start arrives as a new restore point.
        val freshStart = !retryAfterFailure && !directFailureRestart && !isNetworkRecovery &&
            !advancingPastFailure && !continuesRequest && markedOrigin != "resume" && markedOrigin != "cooldown-retry"
        if (freshStart && query == outgoingQuery) restorePoint.clearStart(query)
        // A new start the listener chose also begins anew when a stored restore point names the
        // song, for example the song of a restored session picked again from a list: only a
        // resume, a continuation or a handover (handOverStart) takes that position.
        if (freshStart && isListenerChoice(markedOrigin, playOrigin)) restorePoint.discard(restorePreferences(), query)
        waitForRateLimitToken = if (userSelection && !retryAfterFailure && PlaybackStart.isHttpRateLimited()) {
            requestToken
        } else {
            -1L
        }
        pluginStreamQuery = null
        phoneLanStreamQuery = null
        videoAudioToken = -1L
        offload.videoPlayer = null
        if (!retryAfterFailure) {
            pluginFailedProviders.remove(query)
            pinGaveWay = null
            pluginStreamReopened = null
            serverFailedFor = null
            spotifyFailedFor = null
        }
        if (directHandoff && DirectFailureCause.note(appContext, query, song?.spotifyTrackId.orEmpty())) {
            serverFailedFor = query
            spotifyFailedFor = query
        }
        if (skipSpotifyOnceForRequest == query || directHandoff) {
            skipSpotifyOnceForRequest = ""
        }

        val stateQueue = boundState?.queue?.value.orEmpty()
        val curIdx = if (song != null) occurrence(stateQueue, song.id) else -1
        val nextCover = if (curIdx >= 0) stateQueue.getOrNull(curIdx + 1)?.coverUri else null
        NowArtwork.preload(appContext, song?.coverUri, nextCover)

        cancelCrossfade()
        clearRadioTitleWatcher()
        val p = player ?: return
        com.music.spotui.lyrics.SpicyNotification.begin()
        pauseInternally(p)
        SoundFx.prepareTrack(appContext, p, song)
        nativeIdentityByPlayer.remove(p)
        // Whatever the player holds now (the song before, or nothing) is not the new request.
        previousSongItem = runCatching { p.currentMediaItem }.getOrNull()
        activeDeferredFactory?.cancel()
        activeDeferredFactory = null
        activePluginStreamSource?.close()
        activePluginStreamSource = null
        setActiveCacheKey(null)
        currentSource = ""
        currentQuality = ""
        // The lossless check's result for the song before must not be shown for this one.
        com.music.spotui.lossless.LosslessCheck.songRequested()
        // Pausing the outgoing player also reports a pause to the native listener.
        userPausedRequestToken = -1L
        watchStart(appContext, query, requestToken, requestStartMs, fallbackAttempt = retryAfterFailure)

        val localQuery = when {
            query.startsWith("content://") -> query
            query.startsWith("file://") -> query.removePrefix("file://").takeIf { File(it).exists() }
            query.startsWith(".file") -> query.removePrefix(".file").takeIf { File(it).exists() }
            else -> null
        }
        if (localQuery != null) {
            PlaybackStart.noteCacheHit(appContext, query, "local-uri")
            scope.launch(Dispatchers.Main) {
                if (!isCurrentPlaybackRequest(query, requestToken)) return@launch
                if (mayAdoptStandby(query, requestToken) && CrossfadeStart.adoptSavedStandby(appContext, query)) return@launch
                val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
                playFromLocalPath(localQuery, requestToken, handoffPlan, true)
            }
            return
        }

        scope.launch(Dispatchers.Main.immediate) route@{
            // Looked for while the tap is handled, so that the sources of a new song need not wait for it.
            val directCopy = if (!retryAfterFailure && song != null) {
                async(Dispatchers.IO) { savedDirectCachePathForStart(appContext, song) }
            } else {
                null
            }
            if (playWithoutSource(appContext, p, query, song, requestToken, offline)) return@route

            if (!retryAfterFailure && playPhoneDownload(appContext, p, query, song, requestToken)) return@route

            val extensionPlayback = PluginRoutes.streamRouted(query)
            val pin = if (song != null) PluginRoutes.pinFor(appContext, song) else PluginRoutes.Pin.None
            val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
            // A complete Direct copy starts instantly. A pin to another source always wins. When
            // extensions stand ahead of Direct in the source order, the Direct copy is used only
            // while none of them holds a ready copy of the song in the playback cache, the same
            // rule the next-track standby follows (savedDirectCachePathForStart). Otherwise a tap
            // would wait for every source ahead to be asked, and for each of them to fail, before
            // the copy already on the phone could play.
            val extensionBeforeDirect = extensionPlayback && song != null && pinnedId == null &&
                PluginRoutes.beforeDirect(
                    PluginRoutes.sourceRows(appContext),
                    PluginRoutes.switchedOffFor(appContext, song),
                ).any { !it.builtIn }
            val directCacheAllowed = when {
                pinnedId != null -> pinnedId == ProviderDefaults.DIRECT_ID
                !extensionBeforeDirect -> true
                com.music.spotui.cache.PlaybackCache.isKnownOnMain ->
                    preferReadyDirectPlayback(appContext, song, pin, PluginRoutes.switchedOffFor(appContext, song))
                else -> withContext(Dispatchers.IO) {
                    preferReadyDirectPlayback(appContext, song, pin, PluginRoutes.switchedOffFor(appContext, song))
                }
            }
            if (!isCurrentPlaybackRequest(query, requestToken)) return@route
            if (preferCompleteCache && song != null && pin !is PluginRoutes.Pin.Unrouted) {
                if (playCompleteCopy(appContext, query, song, requestToken, pin, extensionPlayback, directCacheAllowed)) return@route
            }
            // A standby that was resolved and prepared before the outgoing track ended serves this
            // request directly, whether it came from Direct, a persistent cache copy, a stream
            // extension or, on the TV build, the paired phone. On the TV the standby asks the phone
            // first, like the start below, so it follows the same order. Pinned songs adopt a
            // standby only when it was prepared by the pinned provider.
            if (!offline && pin !is PluginRoutes.Pin.Unrouted && mayAdoptStandby(query, requestToken) &&
                CrossfadeStart.adoptStandby(appContext, query, pinnedId)
            ) {
                if (CrossfadeStart.directPlayer() != null) PlaybackStart.noteWarmHit(query)
                else PlaybackStart.noteCacheHit(appContext, query, "standby")
                Log.i(TAG, "gapless standby served '$query'")
                return@route
            }
            val preparedDirectFallback = song != null && !offline && !retryAfterFailure && !PlaybackStart.isInBackoff() &&
                pin is PluginRoutes.Pin.None && directCacheAllowed && !startsMidway(query) &&
                CrossfadeStart.consumePreparedDirect(query, song.id)
            CrossfadeStart.cancel()

            if (directCopy != null && song != null && directCacheAllowed) {
                val path = directCopy.await()
                if (!isCurrentPlaybackRequest(query, requestToken)) return@route
                if (path != null && tryPlayDirectSavedCache(appContext, query, song, requestToken, path)) return@route
            }

            // On Spotishit TV the paired phone resolves the track with its own sources and streams
            // it over Wi-Fi, so the TV does not query its extensions. A stream of this song that the
            // TV already holds in its playback cache is used first; when the phone has no source
            // for it or cannot be reached, the TV's own chain below runs as before.
            if ((!retryAfterFailure || phoneStreamFailedQuery != query) && song != null && pin is PluginRoutes.Pin.None &&
                com.music.spotui.tvsync.PhoneStreamClient.available(appContext) &&
                !tvHoldsCachedStream(appContext, song)
            ) {
                if (playPhoneStream(appContext, p, query, song, requestToken)) return@route
            }

            if (!offline && song != null && !query.startsWith("episode:") && extensionPlayback) {
                if (pin !is PluginRoutes.Pin.Unrouted) {
                    if (retryAfterFailure) {
                        pluginServingProvider[query]?.let { pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(it) }
                    }
                    if (directHandoff) {
                        pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(ProviderDefaults.DIRECT_ID)
                    }
                    val handoff = SpotifyWebPlayer.beginNativeHandoff()
                    pluginHandoffReadyAtMs = if (handoff.waitForSpotifyTeardown) SystemClock.elapsedRealtime() + 750L else 0L
                    playThroughPluginChain(
                        appContext, query, song, requestToken, pin,
                        allowParkedDirect = !retryAfterFailure && !handoff.waitForSpotifyTeardown,
                        skipFailedNoteBurner = preparedDirectFallback,
                        atOnce = true,
                    )
                    return@route
                }
            }

            if (offline || song?.spotifyPlayable == false) {
                failTerminally(appContext, query, networkFailure = offline)
                return@route
            }

            // The browser is asked only after the native sources declined the request. This keeps
            // Direct on the built-in encrypted route whenever the user has not enabled the web
            // route first.
            if (!PlaybackStart.webFirst(appContext, query)) {
                if (!directHandoff && Tune.preferred(appContext, query, song, requestToken)) return@route
                val providerStarted = if (ProtectedSpotify.skipFailedProvider(appContext, query, song)) {
                    false
                } else {
                    Tune.noteburner(appContext, query, song, requestToken)
                }
                ProtectedSpotify.providerResult(appContext, query, providerStarted)
                if (providerStarted) return@route
            }
            if (!directHandoff && Tune.direct(appContext, query, song, requestToken)) return@route

            if (!skipWeb && SpotifyWebPlayer.canAcceptPlaybackRequest && song != null && song.spotifyTrackId.isNotBlank()) {
                if (deferPausedStart(query, requestToken)) return@route
                playInBrowser(appContext, query, song, requestToken)
                return@route
            }

            playResolvedAddress(appContext, p, query, song, requestToken, retryAfterFailure)
        }
    }

    /** Tells the caches how far [outgoingQuery], the song before a new request, was played. */
    private fun noteOutgoingSong(appContext: Context, outgoingQuery: String) {
        val activePlayer = player
        val outgoingPosition = runCatching { activePlayer?.currentPosition ?: 0L }.getOrDefault(0L)
        val outgoingDuration = runCatching { activePlayer?.duration ?: 0L }.getOrDefault(0L)
        // When PlaybackStart.selected, which playSong calls next, will park the outgoing Direct
        // session, keep its in-progress PCM capture alive so background fast-capture can finish
        // writing the persistent copy from the current position without discarding the prefix.
        if (activePlayer != null && !PlaybackStart.willParkActiveDirectSession()) {
            PlaybackStart.DirectPcmTap.onTrackStopping(activePlayer, appContext, outgoingQuery)
        }
        noteHeard(outgoingQuery, outgoingPosition, outgoingDuration)
    }

    /** Reports that the song of [query], which its player gave [playerDurationMs], was left at [positionMs]. */
    private fun noteHeard(query: String, positionMs: Long, playerDurationMs: Long) {
        val song = songForQuery(query)
        val durationMs = if (playerDurationMs > 0L) playerDurationMs else (song?.durationMs?.toLong() ?: 0L)
        PredictiveCache.onPlayEnded(song, servingProviderId(query), positionMs, durationMs)
    }

    /**
     * Plays what needs none of the sources of songs: the sound of a music video, a copy on the
     * phone, a podcast episode, an audiobook chapter, a radio station or a song of the listener's
     * own server. Ends a request that has no copy and cannot get one. Returns whether the request
     * is taken care of, which it also is when another one has replaced it.
     */
    private suspend fun playWithoutSource(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        requestToken: Long,
        offline: Boolean,
    ): Boolean {
        // The listener switched this song to its music video: the video's sound plays instead
        // of the song's audio (see MusicVideoMode). Any other request ends video mode here.
        com.music.spotui.video.MusicVideoMode.takeOver(query)?.let { streams ->
            playMusicVideoAudio(appContext, p, query, song, requestToken, streams)
            return true
        }
        val savedPath = if (savedFilesLoaded(appContext, query)) {
            com.music.spotui.threads.afterThisMessage()
            savedPlaybackPath(appContext, song, query)
        } else {
            withContext(Dispatchers.IO) { savedPlaybackPath(appContext, song, query) }
        }
        if (!isCurrentPlaybackRequest(query, requestToken)) return true
        if (savedPath != null) {
            PlaybackStart.noteCacheHit(appContext, query, "saved")
            if (mayAdoptStandby(query, requestToken) && CrossfadeStart.adoptSavedStandby(appContext, query)) return true
            val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
            playFromLocalPath(savedPath, requestToken, handoffPlan, true)
            return true
        }

        // In Offline mode a song with no copy on the phone cannot start, and no connection
        // will come: the request ends at once (see failTerminallyOnMain) instead of asking
        // every source first.
        if (song != null && com.music.spotui.net.DataMode.offlineNow()) {
            val missing = withContext(Dispatchers.IO) {
                PlaybackTransitionGuard.refresh(appContext)
                PlaybackTransitionGuard.offlineMissing(song)
            }
            if (!isCurrentPlaybackRequest(query, requestToken)) return true
            if (missing) {
                Log.i(TAG, "Offline mode: $query has no copy on the phone")
                failTerminally(appContext, query)
                return true
            }
        }

        // A local file of a playlist that names no artist plays from its own copy only.
        if (com.music.spotui.local.PlaylistFiles.needsOwnCopy(query)) {
            Log.i(TAG, "no copy of the local file $query on this phone")
            failTerminally(appContext, query)
            return true
        }

        // Podcast episodes play from the publisher's own audio file when the catalog names
        // one, starting where the listener stopped. Without such a file the web player plays
        // the episode when web playback is on; otherwise the request fails with a notice.
        if (query.startsWith("episode:")) {
            playEpisode(appContext, p, query, song, requestToken, offline)
            return true
        }

        // Free audiobook chapters play the public-domain recording's MP3 file, starting where
        // the listener stopped.
        if (com.music.spotui.audiobook.FreeAudiobooks.isChapter(query)) {
            playAudiobookChapter(appContext, p, query, song, requestToken)
            return true
        }

        // Live radio stations come from radio extensions and play their stream directly.
        if (com.music.spotui.radio.RadioDirectory.isRadio(query)) {
            playRadio(appContext, p, query, song, requestToken, offline)
            return true
        }

        // Songs on the listener's own server come from a library extension, which names the
        // file's address and the request headers the server needs.
        if (com.music.spotui.library.ServerLibrary.isServer(query)) {
            playServerSong(appContext, p, query, song, requestToken)
            return true
        }
        return false
    }

    /**
     * Plays the copy that the paired phone has downloaded. Only the TV build does so. Returns
     * whether the request is taken care of.
     */
    private suspend fun playPhoneDownload(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        requestToken: Long,
    ): Boolean {
        // On Spotishit TV, if the track is downloaded on the paired Spotishit Mobile phone
        // on the local Wi-Fi network, stream it straight from the phone before hitting remote
        // providers. Falls through seamlessly if the phone is unreachable.
        if (com.music.spotui.tvsync.TvMode.isTv(appContext)) {
            val phoneMatch = com.music.spotui.tvsync.PhoneDownloadCatalog.resolveForPlayback(appContext, song, query)
            if (phoneMatch != null) {
                val confirmed = withContext(Dispatchers.IO) {
                    com.music.spotui.tvsync.PhoneDownloadCatalog.probeTrackAvailability(
                        appContext,
                        phoneMatch.first,
                        phoneMatch.second,
                    )
                }
                if (!isCurrentPlaybackRequest(query, requestToken)) return true
                if (confirmed != null) {
                    val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
                    playFromPhoneLan(appContext, p, query, song, requestToken, confirmed, handoffPlan)
                    return true
                }
            }
        }
        return false
    }

    /**
     * Plays a whole copy of [song] from the playback cache, of whatever quality: one that an
     * extension left there, or one from Direct. Returns whether the request is taken care of.
     */
    private suspend fun playCompleteCopy(
        appContext: Context,
        query: String,
        song: SongsModel,
        requestToken: Long,
        pin: PluginRoutes.Pin,
        extensionPlayback: Boolean,
        directCacheAllowed: Boolean,
    ): Boolean {
        val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
        val excluded = PluginRoutes.switchedOffFor(appContext, song) + PluginRoutes.unplayableExclusions(song) +
            pluginFailedProviders[query].orEmpty()
        val tier = PluginRoutes.playbackTier(appContext)
        val cached = if (extensionPlayback) withContext(Dispatchers.IO) {
            extensionStreams.findCompleteCachedStream(appContext, query, song, tier, pinnedId, excluded)
        } else null
        if (!isCurrentPlaybackRequest(query, requestToken)) return true
        if (cached != null) {
            PlaybackStart.noteCacheHit(appContext, query, "offline-extension")
            val handoff = SpotifyWebPlayer.beginNativeHandoff()
            if (handoff.waitForSpotifyTeardown) delay(750)
            if (isCurrentPlaybackRequest(query, requestToken)) {
                player?.let { applyPluginResult(appContext, it, query, song, requestToken, pin, cached) }
            }
            return true
        }
        return song.spotifyPlayable != false && ProviderDefaults.DIRECT_ID !in excluded &&
            directCacheAllowed &&
            tryPlayDirectSavedCache(appContext, query, song, requestToken)
    }

    /**
     * Plays [song] as the paired phone streams it. When the phone has no source for it, the
     * sources it asked are left out of the TV's own chain. Returns whether the request is taken
     * care of.
     */
    private suspend fun playPhoneStream(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel,
        requestToken: Long,
    ): Boolean {
        val relayed = withContext(Dispatchers.IO) {
            com.music.spotui.tvsync.PhoneStreamClient.open(appContext, song)
        }
        if (!isCurrentPlaybackRequest(query, requestToken)) return true
        if (relayed != null) {
            val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
            playFromPhoneLan(appContext, p, query, song, requestToken, relayed, handoffPlan)
            return true
        }
        // The phone's sources ahead of Direct did not have the track: the TV continues the
        // same order without asking them again, which usually means its own Direct next.
        com.music.spotui.tvsync.PhoneStreamClient.declinedFor(song.spotifyTrackId)?.let { declined ->
            if (declined.tried.isNotEmpty()) {
                pluginFailedProviders.getOrPut(query) { mutableSetOf() }.addAll(declined.tried)
                val next = declined.next.ifBlank { "the TV's sources" }
                Log.i(TAG, "phone tried ${declined.tried} for '${song.title}'; continuing with '$next'")
            }
        }
        return false
    }

    /** Hands the request to the web player, which starts where the request starts. */
    private fun playInBrowser(appContext: Context, query: String, song: SongsModel, requestToken: Long) {
        ProtectedSpotify.providerResult(appContext, query, false)
        stopVisualizerCaptureIfIdle(appContext)
        currentSource = "Spotify web"
        currentQuality = "Auto"
        SpotifyWebPlayer.onPlaybackUnavailable = {
            if (isCurrentPlaybackRequest(query, requestToken)) {
                retryWithConfiguredFallback(query, appContext, requestToken)
            }
        }
        // The web player starts where the request starts: a restored or handed-over
        // position, or a seek made while the request started.
        val webStart = takeRestorePosition(query)
        discardRestorePointForWebPlayback()
        SpotifyWebPlayer.playFrom(
            song.spotifyTrackId, song.title, song.singer,
            song.durationMs.coerceAtLeast(0).toLong(), webStart,
        )
        boundState?.updatePlayingState(true)
        nativePlayingChanged?.invoke(true)
    }

    /** Plays the address that needs no extension, or tries the next source when there is none. */
    private fun playResolvedAddress(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        requestToken: Long,
        retryAfterFailure: Boolean,
    ) {
        scope.launch(Dispatchers.Main) {
            try {
                if (!isCurrentPlaybackRequest(query, requestToken)) return@launch
                startResolvedStream(p, query, song, requestToken, addresses.resolve(query, appContext, true))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "playSong failed for $query", e)
                if (isCurrentPlaybackRequest(query, requestToken)) {
                    if (PlaybackRecoveryPolicy.isNetworkThrowable(e) || PlaybackRecoveryPolicy.isServerFailure(e)) {
                        serverFailedFor = query
                        spotifyFailedFor = query
                    }
                    if (retryAfterFailure) {
                        failTerminally(appContext, query)
                    } else {
                        retryWithConfiguredFallback(query, appContext, requestToken)
                    }
                }
            }
        }
    }

    /**
     * Resolves [query] through the plugin host's ordered chain and starts the result on [player].
     * The chain excludes providers that already failed for this query and providers the user has
     * switched off for this song on the current network. A pinned song is never moved to another
     * provider; its failure is reported instead. With [atOnce] the search does not wait behind other
     * work of the main thread; it is for a start, not for calls out of the player's own callbacks.
     */
    private fun playThroughPluginChain(
        appContext: Context,
        query: String,
        song: SongsModel,
        token: Long,
        requestedPin: PluginRoutes.Pin,
        allowParkedDirect: Boolean = false,
        skipFailedNoteBurner: Boolean = false,
        renewFrom: String? = null,
        atOnce: Boolean = false,
    ) {
        if (NetworkNotice.isOffline(appContext)) {
            failTerminally(appContext, query, networkFailure = true)
            return
        }
        val host = PluginRoutes.host() ?: return
        val pin = gaveWay(query, requestedPin)
        val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
        // When the catalog cannot play the track, search sources can still find the recording.
        val unplayable = PluginRoutes.unplayableExclusions(song)
        if (unplayable.isNotEmpty() && pluginFailedProviders[query].isNullOrEmpty()) {
            Log.i(TAG, "'${song.title}' is not playable in the catalog; leaving out catalog sources ${unplayable.joinToString(",")}")
        }
        val tier = PluginRoutes.playbackTier(appContext)
        val failedBefore = pluginFailedProviders[query].orEmpty()
        val excluded = failedBefore + PluginRoutes.switchedOffFor(appContext, song) + unplayable
        val skipNoteBurner = skipFailedNoteBurner &&
            PluginRoutes.noteBurnerBeforeDirect(PluginRoutes.sourceRows(appContext, tier), excluded)
        val track = PluginRoutes.descriptor(song, tier, pinned = pinnedId != null)
        SpotifyWebPlayer.onPlaybackUnavailable = {
            if (isCurrentPlaybackRequest(query, token)) failTerminally(appContext, query)
        }
        if (pluginResolvingToken == token) return
        if (!awaitingStart && userPausedRequestToken != token) watchStart(appContext, query, token)
        if (allowParkedDirect && resumeReadyDirectPlayback(appContext, query, song, token, pin, excluded)
        ) {
            return
        }
        // Resolve any sources still needed in the configured order.
        pluginResolvingToken = token
        // A source pinned to the song the listener chose counts as in use, so its warnings show.
        pinnedId?.let { com.music.spotui.extensions.ExtensionAttention.used(it) }
        val main = if (atOnce) Dispatchers.Main.immediate else Dispatchers.Main
        // It is started once [pluginResolveJob] holds it, because it can come to its end at once.
        val search = scope.launch(main, CoroutineStart.LAZY) {
            val askedAt = SystemClock.elapsedRealtime()
            val result = try {
                // [renewFrom] is asked for a new address first, and left out when it has none.
                val renewed = renewFrom?.let { host.dispatcher.refreshPlayback(track, it) as? PluginHostResult.Success }
                val unusable = excluded + setOfNotNull(renewFrom, ProviderDefaults.NOTEBURNER_ID.takeIf { skipNoteBurner })
                // A song that lies in Google Drive need not wait for the source chosen for it.
                suspend fun inDrive() = extensionStreams.driveCopyInstead(appContext, track)
                val chain = renewed
                    ?: extensionStreams.driveStream(appContext, host, song, track, pinnedId, unusable, failedBefore.isNotEmpty())
                    ?: host.dispatcher.resolvePlayback(
                        track = track,
                        interactiveTap = true,
                        pinnedProviderId = pinnedId,
                        excludedProviderIds = unusable,
                        enrichIdentity = false,
                        isCurrent = { isCurrentPlaybackRequest(query, token) && !ProtectedSpotify.owns() },
                        cachedStream = { providerId, descriptor ->
                            extensionStreams.recentPluginStream(appContext, query, providerId, descriptor.preferredQuality)
                        },
                        claimBuiltIn = { provider, descriptor ->
                            if (provider is DirectProvider) {
                                if (allowParkedDirect && PlaybackStart.hasParkedDirectSession(query) &&
                                    (tryPlayDirectSavedCache(appContext, query, song, token) ||
                                        PlaybackStart.tryResumeParkedDirectSession(appContext, query, song, token))
                                ) {
                                    PluginHostResult.Success(com.music.spotui.plugin.host.registry.PlaybackClaim(ProviderDefaults.DIRECT_ID))
                                } else {
                                    provider.claimPlayback(appContext, query, song, token)
                                }
                            } else {
                                provider.claimPlayback(descriptor)
                            }
                        },
                        waitsForPin = pinnedId == null || inDrive() == null,
                    )
                val resolved = if (chain is PluginHostResult.Failure) inDrive() ?: chain else chain
                if (resolved is PluginHostResult.Success && !resolved.value.claimed &&
                    isCurrentPlaybackRequest(query, token)
                ) {
                    val remaining = pluginHandoffReadyAtMs - SystemClock.elapsedRealtime()
                    if (remaining > 0L) delay(remaining)
                }
                resolved
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                Log.w(TAG, "plugin chain threw unexpectedly for $query", error)
                PluginHostResult.Failure(
                    PluginHostError.BindingFailed("chain", error.message ?: error.javaClass.simpleName, error),
                )
            } finally {
                if (pluginResolvingToken == token) pluginResolvingToken = -1L
            }
            val target = player
            val resolved = (result as? PluginHostResult.Success)?.value
            if (!isCurrentPlaybackRequest(query, token) || target == null ||
                (ProtectedSpotify.owns() && resolved?.claimed != true)
            ) {
                runCatching { resolved?.streamResult?.streamFd?.close() }
                runCatching { resolved?.streamResult?.introPrefixFd?.close() }
                return@launch
            }
            when (result) {
                is PluginHostResult.Success -> {
                    applyPluginResult(appContext, target, query, song, token, pin, result.value)
                    if (!result.value.claimed && !result.value.fromPlaybackCache) {
                        com.music.spotui.drive.DriveSongs.waited(
                            appContext, song.spotifyTrackId, result.value.providerId, SystemClock.elapsedRealtime() - askedAt,
                        )
                    }
                }
                is PluginHostResult.Failure -> failPluginPlayback(appContext, query, token, result.error)
            }
        }
        pluginResolveJob = search
        search.start()
    }

    /**
     * Starts a resolved plugin result. A claimed result is already playing through the built-in
     * provider. A stream result is bridged to Media3; a transport the player cannot read yet moves
     * the chain on to the next provider.
     */
    private fun applyPluginResult(
        appContext: Context,
        player: ExoPlayer,
        query: String,
        song: SongsModel,
        token: Long,
        pin: PluginRoutes.Pin,
        value: ResolvedPlayback,
    ) {
        pluginServingProvider[query] = value.providerId
        com.music.spotui.extensions.ExtensionAttention.playing(value.providerId)
        if (pinGaveWay?.let { (song, chosen) -> song == query && chosen != value.providerId } == true) {
            pinGaveWay = null
            // A copy from the phone or from Google Drive starts at once, and the player names it.
            if (notices.isAppForeground() && !value.fromPlaybackCache) {
                com.music.spotui.update.AppNotice.show(
                    appContext,
                    com.music.spotui.stream.Lang.format(
                        "Playing from {} instead",
                        value.providerDisplayName.ifBlank { com.music.spotui.downloads.DownloadSources.nameOf(value.providerId) },
                    ),
                    com.music.spotui.update.AppNoticeKind.INFO,
                    com.music.spotui.update.AppNotice.LONG_MS,
                )
            }
        }
        val skipped = value.attempts.joinToString(",") { it.providerId }
        Log.i(
            TAG,
            "plugin route for '${song.title}' tier=${PluginRoutes.playbackTier(appContext)} " +
                "served by ${value.providerId} claimed=${value.claimed} after failed=[$skipped]",
        )
        for (attempt in value.attempts) Log.i(TAG, "plugin attempt ${attempt.providerId} failed: ${attempt.error.message}")
        if (value.attempts.any { it.error is PluginHostError.RemoteDead }) {
            com.music.spotui.diag.ExtensionExitLog.report(appContext)
        }
        val directSkippedForRateLimit = value.providerId != ProviderDefaults.DIRECT_ID &&
            value.attempts.any { attempt ->
                attempt.providerId == ProviderDefaults.DIRECT_ID &&
                    (attempt.error as? PluginHostError.PluginReported)?.pluginError?.code ==
                    PluginContract.ErrorCode.ERROR_RATE_LIMITED
            }
        if (directSkippedForRateLimit && notices.isAppForeground()) {
            PlaybackStart.notifyDirectRateLimited(false, true, false)
        }
        if (value.claimed) {
            if (value.attempts.isNotEmpty()) {
                pluginFailedProviders.getOrPut(query) { mutableSetOf() }.addAll(value.attempts.map { it.providerId })
                if (value.attempts.any { PlaybackRecoveryPolicy.isPassingPluginError(it.error) }) serverFailedFor = query
            }
            pluginStreamQuery = null
            setNowPlayingMeta(song.title, song.singer, song.coverUri, song.album)
            SpotifyWebPlayer.onPlaybackUnavailable = {
                if (isCurrentPlaybackRequest(query, token)) failTerminally(appContext, query)
            }
            if (userPausedRequestToken == token) pause()
            return
        }
        SpotifyWebPlayer.onPlaybackUnavailable = null
        val host = PluginRoutes.host() ?: return
        val stream: StreamResult? = value.streamResult
        val supportedTransport = stream != null && (
            stream.transportType == PluginContract.TransportType.URL ||
                stream.transportType == PluginContract.TransportType.PIPE_FD ||
                stream.transportType == PluginContract.TransportType.SEEKABLE_FD
            )
        if (!supportedTransport) {
            Log.w(TAG, "plugin ${value.providerId} returned a transport this build cannot play yet; trying the next provider")
            if (stream != null) runCatching { stream.streamFd?.close() }
            runCatching { stream?.introPrefixFd?.close() }
            pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(value.providerId)
            playThroughPluginChain(appContext, query, song, token, pin)
            return
        }
        when (
            val bridged = host.streamBridge.bridge(
                pluginId = value.providerId,
                streamResult = stream,
                title = song.title,
                artist = song.singer,
                coverUri = song.coverUri,
                album = song.album,
            )
        ) {
            is PluginHostResult.Success -> startPluginStream(
                appContext, player, query, song, token, value, stream, bridged.value,
            )
            is PluginHostResult.Failure -> failPluginPlayback(appContext, query, token, bridged.error)
        }
    }

    /**
     * Compares the length of a prepared extension stream with the catalog length of the track.
     * When they clearly differ (see [TrackIdentityCheck]) the provider served another recording:
     * the cached copy is removed, the provider is skipped for this track from now on, and the chain
     * continues with the next provider from the same position. A pinned song is never moved.
     */
    private fun verifyPluginStreamLength(owner: ExoPlayer) {
        val token = pluginStreamToken
        val query = pluginStreamQuery?.takeIf { token == currentRequestToken } ?: return
        if (pluginLengthCheckedToken == token || !isCurrentPlaybackRequest(query, token)) return
        val actual = owner.duration
        if (actual == androidx.media3.common.C.TIME_UNSET || actual <= 0L) return
        pluginLengthCheckedToken = token
        val appContext = appCtx ?: return
        val song = songForQuery(query) ?: return
        val providerId = pluginServingProvider[query] ?: return
        if (providerId == ProviderDefaults.DIRECT_ID) return
        val expected = song.durationMs.toLong()
        val catalogSource = PluginRoutes.isCatalogSource(providerId)
        if (!TrackIdentityCheck.lengthMismatch(expected, actual, catalogSource)) return
        val pin = activePin(appContext, query, song)
        Log.w(
            TAG,
            "plugin stream for '${song.title}' from $providerId lasts ${actual / 1000} s but the track lasts " +
                "${expected / 1000} s (catalogSource=$catalogSource); " +
                if (pin is PluginRoutes.Pin.Host) "kept because the song is pinned" else "trying the next provider",
        )
        if (pin is PluginRoutes.Pin.Host) return
        val host = PluginRoutes.host()
        host?.dispatcher?.reportWrongTrack(providerId, PluginRoutes.descriptor(song, PluginRoutes.playbackTier(appContext), pinned = false))
        val playedKey = activePluginCacheKey
        playedKey?.let { key ->
            extensionStreams.forgetAddresses(key)
            setActiveCacheKey(null)
            extensionStreams.removeWrongCopy(appContext, key)
        }
        val reached = runCatching { owner.currentPosition }.getOrDefault(0L)
        if (reached > 1_500L) setRestorePoint(query, reached)
        pluginStreamQuery = null
        leaveStream(appContext, query, providerId, playedKey)
        runCatching { owner.stop() }
        playThroughPluginChain(appContext, query, song, token, pin)
    }

    /** Prepares a bridged plugin stream on [player] and starts it at the restore point. */
    private fun startPluginStream(
        appContext: Context,
        player: ExoPlayer,
        query: String,
        song: SongsModel,
        token: Long,
        route: ResolvedPlayback,
        stream: StreamResult,
        source: Media3StreamSource,
    ) {
        if (!isCurrentPlaybackRequest(query, token)) {
            source.close()
            return
        }
        activePluginStreamSource?.let { prev ->
            if (prev !== source) prev.close()
        }
        activePluginStreamSource = source
        val identity = newNativePlaybackIdentity(query)
        nativeIdentityByPlayer[player] = identity
        pluginStreamQuery = query
        pluginStreamToken = token
        pluginLengthCheckedToken = -1L
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(song.title, song.singer, song.coverUri, song.album)
        // The Cached list names songs from the extension cache with these details.
        com.music.spotui.cache.CachedSongIndex.record(appContext, song)
        currentSource = route.providerDisplayName
        currentQuality = stream.audio?.qualityLabel?.takeIf { it.isNotBlank() } ?: ""
        val item = source.mediaItem.buildUpon().setMediaId(identity.token.toString())
        val tier = route.streamTier ?: PluginRoutes.playbackTier(appContext)
        activeDeferredFactory?.cancel()
        activeDeferredFactory = null
        // The key is checked against the stream before this player holds it, so a different
        // copy under it can still be removed (see preparePluginCacheKey).
        val key = extensionStreams.pluginMediaKey(query, route.providerId, tier, stream, song)
            ?.takeIf { isSpotifyPlaybackCacheEnabled(appContext) }
            ?.takeIf { extensionStreams.preparePluginCacheKey(appContext, it, stream) }
        // The hold never waits on this thread. When the key's cached copy is being removed, the
        // copy is not played from alone: the upstream asks the provider for bytes that are gone.
        // A route that came from the cache is checked again once the hold is taken, because the
        // copy may have been removed after the route found it.
        val cacheReliable = setActiveCacheKey(key)
        val cacheOnly = route.fromPlaybackCache && ExtensionStreams.playsFromCacheAlone(appContext, key, cacheReliable)
        val upstream = if (cacheOnly) PlaceholderDataSource.FACTORY
            else extensionStreams.pluginUpstream(
                appContext = appContext,
                query = query,
                song = song,
                providerId = route.providerId,
                tier = tier,
                stream = stream,
                source = source,
                token = token,
                onDeferredCreated = { activeDeferredFactory = it },
                cacheReliable = cacheReliable,
                midway = startsMidway(query),
            )
        val factory = if (key == null) {
            extensionStreams.losslessTap(appContext, upstream, stream, source, route.providerId, tier, query, song)
        } else {
            item.setCustomCacheKey(key)
            val cache = mediaCache(appContext)
            val cachedPrefix = com.music.spotui.cache.PlaybackCache.cachedPrefixBytes(appContext, key)
            if (cachedPrefix >= 128L * 1024L) {
                PlaybackStart.noteCacheHit(appContext, query, "extension-cache")
            } else if (source.hasIntroPrefix) {
                PlaybackStart.noteWarmHit(query)
            }
            val length = com.music.spotui.cache.PlaybackCache.contentLength(appContext, key)
            val onDemand = com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)
            Log.i(
                TAG,
                "plugin stream '${song.title}' via ${route.providerId}: cached=${cachedPrefix / 1024} KB " +
                    "of ${if (length > 0) "${length / 1024} KB" else "unknown"}" +
                    if (onDemand) " (address resolved on demand)" else "",
            )
            extensionStreams.keepForReplay(appContext, key, query, song, route.providerId, tier, stream, source)
            extensionStreams.pluginCacheFactory(appContext, upstream)
        }
        val mediaItem = item.build()
        val media = extensionStreams.pluginMediaSource(stream, mediaItem, factory)
        val restorePos = takeRestorePosition(query)
        val localSource = cacheOnly || ExtensionStreams.playsFromCacheAlone(appContext, key, cacheReliable)
        markPlayerLocality(player, isLocal = localSource)
        SoundFx.prepareTrack(appContext, player, song)
        player.setMediaSource(media, restorePos)
        player.playWhenReady = userPausedRequestToken != token
        player.prepare()
    }

    /** Resumes a ready Direct session without repeating lookups when no preferred copy is cached. */
    private fun resumeReadyDirectPlayback(
        appContext: Context,
        query: String,
        song: SongsModel,
        token: Long,
        pin: PluginRoutes.Pin,
        excluded: Set<String>,
    ): Boolean {
        if (!PlaybackStart.hasParkedDirectSession(query) || !preferReadyDirectPlayback(appContext, song, pin, excluded)) return false
        if (!tryPlayDirectSavedCache(appContext, query, song, token) &&
            !PlaybackStart.tryResumeParkedDirectSession(appContext, query, song, token)
        ) return false
        Log.i(TAG, "reused ready Direct playback for '${song.title}'")
        pluginServingProvider[query] = ProviderDefaults.DIRECT_ID
        pluginStreamQuery = null
        setNowPlayingMeta(song.title, song.singer, song.coverUri, song.album)
        SpotifyWebPlayer.onPlaybackUnavailable = {
            if (isCurrentPlaybackRequest(query, token)) failTerminally(appContext, query)
        }
        if (userPausedRequestToken == token) pause()
        return true
    }

    /** Checks the same eligible complete streams used when starting playback offline. */
    internal suspend fun hasCompleteOfflineStream(context: Context, song: SongsModel): Boolean =
        completeOfflineSource(context, song) != null

    /** The source of a complete cached copy of a song: the extension's name and the copy's quality tier. */
    internal data class OfflineSource(val name: String, val tier: String?)

    /**
     * The source whose complete cached copy would play [song] without a connection, checked the
     * same way as when playback starts offline, or null when no copy would play.
     */
    internal suspend fun completeOfflineSource(context: Context, song: SongsModel): OfflineSource? {
        val pin = PluginRoutes.pinFor(context, song)
        if (pin is PluginRoutes.Pin.Unrouted) return null
        val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
        val excluded = PluginRoutes.switchedOffFor(context, song) + PluginRoutes.unplayableExclusions(song)
        if (song.spotifyPlayable != false && ProviderDefaults.DIRECT_ID !in excluded &&
            (pinnedId == null || pinnedId == ProviderDefaults.DIRECT_ID) &&
            (pinnedId != null || Tune.cacheAllowed(context, song)) &&
            spotifyCachedPlaybackPath(context, song) != null
        ) return OfflineSource("Direct (built in)", null)
        if (!PluginRoutes.streamRouted(song.url)) return null
        val resolved = extensionStreams.findCompleteCachedStream(
            context, song.url, song, PluginRoutes.playbackTier(context), pinnedId, excluded,
        ) ?: return null
        return OfflineSource(resolved.providerDisplayName.ifBlank { resolved.providerId }, resolved.streamTier)
    }

    /**
     * Returns [pin], or no pin when it names a provider that already failed for [query] in this
     * playback: that source gave way to the automatic order, so the song still plays. The stored
     * choice is kept and applies again the next time the song starts.
     */
    private fun gaveWay(query: String, pin: PluginRoutes.Pin): PluginRoutes.Pin {
        val id = (pin as? PluginRoutes.Pin.Host)?.providerId ?: return pin
        return if (id in pluginFailedProviders[query].orEmpty()) PluginRoutes.Pin.None else pin
    }

    /** The source choice that applies to the current playback of [song] (see [gaveWay]). */
    private fun activePin(appContext: Context, query: String, song: SongsModel): PluginRoutes.Pin =
        gaveWay(query, PluginRoutes.pinFor(appContext, song))

    /**
     * Leaves out [providerId] for [query] in this playback, because its stream, whose bytes are stored
     * under [key], did not play. When that was a copy in Google Drive, the copy is left out as well.
     */
    private fun leaveStream(appContext: Context, query: String, providerId: String, key: String?) {
        pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(providerId)
        key?.let { com.music.spotui.drive.DriveStreams.gaveUp(appContext, it) }
    }

    /**
     * Continues [song] from the automatic order after the source chosen for it, [providerId],
     * could not play it on a working connection. The song keeps its position, and the source that
     * takes over is named in a notice when it starts.
     */
    private fun giveWayFromPin(appContext: Context, query: String, song: SongsModel, token: Long, providerId: String) {
        Log.i(TAG, "source chosen for '${song.title}' ($providerId) could not play it; continuing with the automatic order")
        pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(providerId)
        pinGaveWay = query to providerId
        notices.pinnedFailure = null
        playThroughPluginChain(appContext, query, song, token, PluginRoutes.Pin.None)
    }

    /**
     * Reports that the plugin chain could not play [query]. An unpinned song falls back to the
     * in-app web player, which is the last route of the shipped playback chain. A song pinned to a
     * plugin is never moved to another route, so its failure message is shown instead. When the
     * listener started that pinned song, it also stays selected instead of moving to the next row,
     * because the listener chose that source for it.
     */
    private fun failPluginPlayback(appContext: Context, query: String, token: Long, error: PluginHostError) {
        if (!isCurrentPlaybackRequest(query, token)) return
        Log.w(TAG, "plugin playback failed for $query: ${error.javaClass.simpleName}")
        val timedOut = error is PluginHostError.Timeout ||
            (error is PluginHostError.AllProvidersFailed && error.attempts.any { it.error is PluginHostError.Timeout })
        if (timedOut) {
            NetworkNotice.recordTimeout("plugin-stream")
        }
        val networkErr = timedOut || PlaybackRecoveryPolicy.isNetworkPluginError(error)
        if (networkErr) {
            lastFailureWasNetwork = true
        }
        if (PlaybackRecoveryPolicy.missingWithLongQuota(error) && !NetworkNotice.isPoorOrOffline(appContext)) {
            // Do not carry an earlier transient failure into a definitive final response.
            if (serverFailedFor == query) serverFailedFor = null
            lastFailureWasNetwork = false
            if (networkRecoveryActive) cancelNetworkRecovery()
        }
        if (networkErr || PlaybackRecoveryPolicy.isPassingPluginError(error)) serverFailedFor = query
        if (error is PluginHostError.RemoteDead ||
            (error is PluginHostError.AllProvidersFailed && error.attempts.any { it.error is PluginHostError.RemoteDead })
        ) {
            com.music.spotui.diag.ExtensionExitLog.report(appContext)
        }
        val song = songForQuery(query)
        val pinnedTo = song?.let { activePin(appContext, query, it) as? PluginRoutes.Pin.Host }?.providerId
        val pinned = pinnedTo != null
        // A source that receives too many requests may serve the song a moment later, and the
        // next row would most likely meet the same refusal, so the queue stays on this song.
        val rateLimited = PlaybackRecoveryPolicy.isRateLimitPluginError(error)
        // The source chosen for the song could not play it although the connection works (a
        // refusal, a limit or a slow answer of that source): the other sources get their turn, so
        // the song plays instead of stopping.
        if (pinnedTo != null && song != null && !NetworkNotice.isPoorOrOffline(appContext)) {
            giveWayFromPin(appContext, query, song, token, pinnedTo)
            return
        }
        if (!pinned && song != null && !NetworkNotice.isPoorOrOffline(appContext) && playWebFallback(appContext, query, song, token)) return
        val signInOnly = PlaybackRecoveryPolicy.isSignInOnlyError(error)
        notices.signInFailure = if (signInOnly) {
            query to (PlaybackRecoveryPolicy.signInMessage(error) ?: com.music.spotui.stream.Lang.t("Sign in needed"))
        } else {
            null
        }
        notices.pinnedFailure = (error as? PluginHostError.PinnedUnavailable)
            ?.userMessage?.takeIf { pinned && it.isNotBlank() }
            ?.let { query to it }
        if (rateLimited) Log.i(TAG, "plugin playback refused for too many requests; staying on $query")
        failTerminally(
            appContext,
            query,
            allowQueueAdvance = !(pinned && listenerChosenRequest == query) && !rateLimited && !signInOnly,
            networkFailure = networkErr || lastFailureWasNetwork,
        )
    }

    /**
     * Starts [song] in the in-app web player, the last route of the playback chain. Returns false
     * when the web player cannot take the request or the song has no Spotify track id. If the web
     * player then reports that it cannot play, the user sees the no-source message; the chain is not
     * restarted, so the request cannot loop.
     */
    private fun playWebFallback(appContext: Context, query: String, song: SongsModel, token: Long): Boolean {
        if (song.spotifyPlayable == false || NetworkNotice.isOffline(appContext) ||
            !SpotifyWebPlayer.canAcceptPlaybackRequest || song.spotifyTrackId.isBlank()
        ) return false
        val p = player ?: return false
        if (deferPausedStart(query, token)) return true
        Log.i(TAG, "plugin chain has no source for '${song.title}'; starting the web player")
        pauseInternally(p)
        PlaybackStart.clearActiveResumedSession()
        stopVisualizerCaptureIfIdle(appContext)
        currentSource = "Spotify web"
        currentQuality = "Auto"
        SpotifyWebPlayer.onPlaybackUnavailable = {
            if (isCurrentPlaybackRequest(query, token)) failTerminally(appContext, query)
        }
        val webStart = takeRestorePosition(query)
        discardRestorePointForWebPlayback()
        SpotifyWebPlayer.playFrom(
            song.spotifyTrackId, song.title, song.singer, song.durationMs.coerceAtLeast(0).toLong(), webStart,
        )
        boundState?.updatePlayingState(true)
        nativePlayingChanged?.invoke(true)
        return true
    }

    fun continueSpotifyContext(
        completedTrackId: String,
        nextSong: SongsModel,
        nextIndex: Int,
        playbackContext: SpotifyPlaybackContext,
        context: Context,
        preferSpotifyTransport: Boolean = false,
    ): Boolean {
        val appContext = context.applicationContext
        if (NetworkNotice.isOffline(appContext)) return false
        val playbackContextState = playbackContext
        val supported = playbackContextState.isSupported()
        if (!supported) return false
        rateLimitRetryJob?.cancel()
        rateLimitRetryJob = null
        // Only accept continuation while the native player is idle for the completed track.
        if (webPlaybackActive()) {
            SpotifyWebPlayer.abandonPlayback()
        }
        startWatchdog?.cancel()
        val requestToken = playbackRequestSequence.incrementAndGet()
        currentRequest = nextSong.url
        currentRequestToken = requestToken
        setNowPlayingMeta(nextSong.title, nextSong.singer, nextSong.coverUri, nextSong.album)
        watchStart(appContext, nextSong.url, requestToken)
        if (isCurrentPlaybackRequest(nextSong.url, requestToken)) {
            stopVisualizerCaptureIfIdle(appContext)
        }
        if (preferSpotifyTransport && isCurrentPlaybackRequest(nextSong.url, requestToken)) {
            val kind = playbackContext.kind
            val id = playbackContext.id
            val fallback = nextSong.spotifyTrackId
            val trackId = if (fallback.isNotBlank()) fallback else id
            if (trackId.isNotBlank() && !isCurrentPlaybackRequest(nextSong.url, requestToken)) {
                return false
            }
            if (spotifyTrackSongFromKindId(kind, trackId) != null) {
                val firstRegistered = songByQuery[nextSong.url]
                if (firstRegistered !== nextSong) {
                    songByQuery[nextSong.url] = nextSong
                }
                SpotifyWebPlayer.onPlaybackUnavailable = {
                    if (isCurrentPlaybackRequest(nextSong.url, requestToken)) {
                        retryWithConfiguredFallback(nextSong.url, appContext, requestToken)
                    }
                }
                SpotifyWebPlayer.play(
                    trackId = trackId,
                    title = nextSong.title,
                    artist = nextSong.singer,
                    expectedDurationMs = nextSong.durationMs.coerceAtLeast(0).toLong(),
                    contextKind = kind,
                    contextId = id,
                    contextIndex = nextIndex,
                )
                currentSource = "Spotify web"
                currentQuality = "Auto"
                return true
            }
            if (!isCurrentPlaybackRequest(nextSong.url, requestToken)) return false
        }
        // Native fallback path.
        scope.launch(Dispatchers.Main) {
            try {
                if (!isCurrentPlaybackRequest(nextSong.url, requestToken)) return@launch
                val resolvedUrl = addresses.resolve(nextSong.url, appContext, true)
                val p = player ?: return@launch
                startResolvedStream(p, nextSong.url, nextSong, requestToken, resolvedUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "continueSpotifyContext failed", e)
                if (isCurrentPlaybackRequest(nextSong.url, requestToken)) {
                    retryWithConfiguredFallback(nextSong.url, appContext, requestToken)
                }
            }
        }
        Log.d(
            TAG,
            "continuing in Spotify context ${playbackContext.kind}:${playbackContext.id} " +
                "completed=$completedTrackId next=${nextSong.spotifyTrackId} index=$nextIndex",
        )
        return true
    }

    /**
     * Plays the live radio station named by [query] ("radio:<extension>/<station>"). The extension
     * names the station's current HTTPS stream address; the stream is read without the playback
     * cache, because a live stream has no end to store.
     */
    private suspend fun playRadio(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
        offline: Boolean,
    ) {
        if (offline) {
            failTerminally(appContext, query, networkFailure = true)
            return
        }
        val station = withContext(Dispatchers.IO) { com.music.spotui.radio.RadioDirectory.resolve(appContext, query) }
        if (!isCurrentPlaybackRequest(query, token)) return
        if (station == null) {
            failTerminally(appContext, query)
            return
        }
        SpotifyWebPlayer.beginNativeHandoff()
        val identity = newNativePlaybackIdentity(query)
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(
            song?.title?.ifBlank { null } ?: station.name,
            song?.singer?.ifBlank { null } ?: com.music.spotui.radio.RadioDirectory.subtitle(station),
            song?.coverUri?.ifBlank { null } ?: station.artworkUrl,
            "Live radio",
        )
        val item = buildMediaItem(station.streamUrl, null, identity)
        val pluginId = com.music.spotui.radio.RadioDirectory.parse(query)?.first.orEmpty()
        currentSource = com.music.spotui.radio.RadioDirectory.sources().firstOrNull { it.pluginId == pluginId }?.name ?: "Radio"
        currentQuality = com.music.spotui.radio.RadioDirectory.qualityLabel(station)
        nativeIdentityByPlayer[p] = identity
        resolvedNativeRequest = token to item.mediaId
        markPlayerLocality(p, isLocal = false)
        SoundFx.prepareTrack(appContext, p, song)
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Spotishit")
            .setAllowCrossProtocolRedirects(false)
        p.setMediaSource(DefaultMediaSourceFactory(DefaultDataSource.Factory(appContext, http)).createMediaSource(item))
        watchRadioTitles(p, query, token, station)
        p.prepare()
        if (!isCurrentPlaybackRequest(query, token) || userPausedRequestToken == token) return
        p.play()
        if (isCurrentPlaybackRequest(query, token)) {
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
        }
    }

    /**
     * Plays the song named by [query] ("server:<extension>/<item>") from the listener's own server.
     * The library extension names the file's HTTPS address and the headers the server needs (for
     * example its sign-in). What is read is kept in the playback cache under a key without the
     * headers, so a song heard before can start from the cache.
     *
     * The data source follows redirects through the platform's own handling, which does not move
     * to a plain HTTP address and leaves the Authorization header out when a redirect leads to
     * another server.
     */
    private suspend fun playServerSong(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
    ) {
        val resolved = withContext(Dispatchers.IO) {
            com.music.spotui.library.ServerLibrary.resolve(query, com.music.spotui.stream.PluginRoutes.playbackTier(appContext))
        }
        if (!isCurrentPlaybackRequest(query, token)) return
        val stream = resolved.getOrElse { error ->
            Log.w(TAG, "server song not playable: ${error.message}")
            notices.serverFailure = query to (error.message ?: "")
            failTerminally(appContext, query, networkFailure = NetworkNotice.isOffline(appContext) || error is IOException)
            return
        }
        SpotifyWebPlayer.beginNativeHandoff()
        val identity = newNativePlaybackIdentity(query)
        PlaybackStart.clearActiveResumedSession()
        val item = com.music.spotui.library.ServerLibrary.knownItem(query)
        setNowPlayingMeta(
            song?.title?.ifBlank { null } ?: item?.title.orEmpty(),
            song?.singer?.ifBlank { null } ?: item?.artist.orEmpty(),
            song?.coverUri.orEmpty(),
            song?.album?.ifBlank { null } ?: item?.album.orEmpty(),
        )
        val mediaItem = buildMediaItem(stream.streamUrl.orEmpty(), stream.audio?.mimeType?.takeIf { it.startsWith("audio/") }, identity)
            .buildUpon()
            .setCustomCacheKey(com.music.spotui.library.ServerLibrary.cacheKey(query, stream))
            .build()
        currentSource = com.music.spotui.library.ServerLibrary.sourceName(appContext, query)
        currentQuality = com.music.spotui.library.ServerLibrary.qualityLabel(stream)
        nativeIdentityByPlayer[p] = identity
        resolvedNativeRequest = token to mediaItem.mediaId
        markPlayerLocality(p, isLocal = false)
        SoundFx.prepareTrack(appContext, p, song)
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(STREAM_USER_AGENT)
            .setAllowCrossProtocolRedirects(false)
            .setDefaultRequestProperties(stream.headers.associate { it.name to it.value })
        val upstream = DefaultDataSource.Factory(appContext, http)
        p.setMediaSource(ProgressiveMediaSource.Factory(extensionStreams.pluginCacheFactory(appContext, upstream)).createMediaSource(mediaItem))
        p.prepare()
        val restorePos = takeRestorePosition(query)
        if (restorePos > 0L) p.seekTo(restorePos)
        if (!isCurrentPlaybackRequest(query, token) || userPausedRequestToken == token) return
        p.play()
        if (isCurrentPlaybackRequest(query, token)) {
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
        }
    }

    /** The currently registered ICY title listener and the player it was added to. Main thread only. */
    private var radioTitleWatcher: Pair<ExoPlayer, Player.Listener>? = null

    /** Removes any active radio title listener from its player so silent stations cannot leak listeners. */
    private fun clearRadioTitleWatcher() {
        val current = radioTitleWatcher ?: return
        radioTitleWatcher = null
        runCatching { current.first.removeListener(current.second) }
    }

    /**
     * Shows the programme title that the station sends with its stream (ICY "StreamTitle") as the
     * artist line while [query] plays on [p]. Any previous radio listener is removed first, and
     * the listener is also removed on stop, release, or track change even if the station sends no
     * titles.
     */
    internal fun watchRadioTitles(p: ExoPlayer, query: String, token: Long, station: com.music.spotui.plugin.api.v1.RadioStation) {
        clearRadioTitleWatcher()
        val songId = boundState?.songId?.value ?: return
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (!isCurrentPlaybackRequest(query, token)) {
                    clearRadioTitleWatcher()
                }
            }

            override fun onMetadata(metadata: androidx.media3.common.Metadata) {
                if (!isCurrentPlaybackRequest(query, token)) {
                    clearRadioTitleWatcher()
                    return
                }
                for (i in 0 until metadata.length()) {
                    val icy = metadata.get(i) as? androidx.media3.extractor.metadata.icy.IcyInfo ?: continue
                    if (icy.title == null) continue
                    val line = com.music.spotui.radio.RadioDirectory.onAir(icy.title, station.name)
                        ?: com.music.spotui.radio.RadioDirectory.subtitle(station)
                    boundState?.updateNowOnAir(songId, line)
                    metaArtist = line
                }
            }
        }
        radioTitleWatcher = p to listener
        p.addListener(listener)
    }

    /**
     * Starts the podcast episode named by [query] ("episode:<id>"). See the episode branch in
     * [playSong] for the order of routes.
     */
    private suspend fun playEpisode(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
        offline: Boolean,
    ) {
        if (offline) {
            failTerminally(appContext, query, networkFailure = true)
            return
        }
        val episodeId = query.removePrefix("episode:").substringBefore('?')
        // The service's own copy of the episode is tried first. It has the catalog length, so it
        // carries no advertisements that the publisher's host adds to its file on request, and
        // the transcript and chapters line up with it. It plays through the Direct route; when
        // that route fails it replays this request once without it, and the publisher's file is
        // used below.
        // A request whose copy attempt did not start in the last few minutes (for example a
        // retry after the start watchdog ended it) goes to the publisher's file instead.
        val copyTriedRecently = episodeCopyAttempt?.let { (tried, at) ->
            tried == query && SystemClock.elapsedRealtime() - at < EPISODE_COPY_RETRY_MS
        } == true
        if (song != null && !copyTriedRecently && com.music.spotui.podcast.Podcasts.serviceCopyEnabled(appContext)) {
            val copy = com.music.spotui.podcast.Podcasts.serviceCopy(appContext, episodeId)
            if (!isCurrentPlaybackRequest(query, token)) return
            val length = song.durationMs.toLong().takeIf { it > 0L } ?: copy?.durationMs ?: 0L
            if (copy != null && length > 0L) {
                episodeCopyAttempt = query to SystemClock.elapsedRealtime()
                aimEpisodeCopy(appContext, query, episodeId, song.durationMs.toLong())
                val started = com.music.spotui.stream.ProtectedSpotify.beginEpisode(
                    appContext, query, song, token, episodeId, copy.url, copy.fileId, length,
                )
                if (started) {
                    Log.i(TAG, "episode $episodeId plays the service's copy")
                    // The attempt prepares at the position the episode goes on from. It stays the
                    // start target of the request, so the publisher's file starts there as well
                    // when the attempt fails.
                    val start = takeRestorePosition(query)
                    if (start > 0L && !seekDirect(start)) Log.i(TAG, "start of the episode at $start ms not accepted")
                    com.music.spotui.podcast.PodcastProgress.track(appContext)
                    com.music.spotui.podcast.SponsorSkip.track(appContext)
                    return
                }
            }
        }
        val audio = com.music.spotui.podcast.Podcasts.audioUrl(appContext, episodeId)
        if (!isCurrentPlaybackRequest(query, token)) return
        if (audio != null) {
            SpotifyWebPlayer.beginNativeHandoff()
            startEpisodeStream(p, query, song, token, audio.first, audio.second)
            return
        }
        if (SpotifyWebPlayer.canAcceptPlaybackRequest) {
            currentSource = "Spotify web"
            currentQuality = "Auto"
            SpotifyWebPlayer.onPlaybackUnavailable = {
                if (isCurrentPlaybackRequest(query, token)) failTerminally(appContext, query)
            }
            discardRestorePointForWebPlayback()
            SpotifyWebPlayer.playEpisode(
                episodeId = episodeId,
                title = song?.title.orEmpty(),
                artist = song?.singer.orEmpty(),
                expectedDurationMs = song?.durationMs?.coerceAtLeast(0)?.toLong() ?: 0L,
            )
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
            return
        }
        if (com.music.spotui.podcast.Podcasts.lookupFailed(episodeId)) {
            Log.w(TAG, "no answer about the audio of episode $episodeId")
            failTerminally(appContext, query, networkFailure = true)
            return
        }
        Log.w(TAG, "no playable audio for episode $episodeId")
        com.music.spotui.update.AppNotice.show(
            com.music.spotui.stream.Lang.t("This episode can't be played"),
            com.music.spotui.update.AppNoticeKind.WARNING,
            com.music.spotui.update.AppNotice.LONG_MS,
        )
        failTerminally(appContext, query)
    }

    /**
     * Sets where the service's copy of the episode [query] starts: at the position kept for this
     * start, which may be a seek made while the copy was looked up, or where the listener stopped.
     */
    internal fun aimEpisodeCopy(context: Context, query: String, episodeId: String, lengthMs: Long) {
        val kept = restorePoint.startTarget(query).takeIf { it > 0L } ?: restorePoint.storedTarget(restorePreferences(), query)
        val start = com.music.spotui.podcast.PodcastProgress.startPosition(context, episodeId, kept, lengthMs, inFile = false)
        if (start > 0L && start != kept) setRestorePoint(query, start)
    }

    /**
     * Plays the free audiobook chapter named by [query] ("audiobook:<recording>/<chapter>") from
     * the recording's MP3 file and resumes it at the position stored by
     * [com.music.spotui.podcast.PodcastProgress], which then keeps saving the position. A chapter
     * that was heard before can play from the playback cache without a connection.
     */
    private suspend fun playAudiobookChapter(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
    ) {
        val found = runCatching { com.music.spotui.audiobook.FreeAudiobooks.chapterUrl(appContext, query) }
        val url = found.getOrNull()
        if (!isCurrentPlaybackRequest(query, token)) return
        if (url == null) {
            Log.w(TAG, "no recording address for $query")
            val unanswered = PlaybackRecoveryPolicy.isNetworkThrowable(found.exceptionOrNull())
            failTerminally(appContext, query, networkFailure = NetworkNotice.isOffline(appContext) || unanswered)
            return
        }
        SpotifyWebPlayer.beginNativeHandoff()
        val identity = newNativePlaybackIdentity(query)
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(song?.title.orEmpty(), song?.singer.orEmpty(), song?.coverUri.orEmpty(), song?.album.orEmpty())
        val item = buildMediaItem(url, null, identity)
        currentSource = "LibriVox"
        currentQuality = "MP3"
        nativeIdentityByPlayer[p] = identity
        resolvedNativeRequest = token to item.mediaId
        markPlayerLocality(p, isLocal = false)
        SoundFx.prepareTrack(appContext, p, song)
        p.setMediaItem(item)
        p.prepare()
        val key = query.substringBefore('?')
        val restorePos = takeRestorePosition(query).takeIf { it > 0L }
            ?: com.music.spotui.podcast.PodcastProgress.resumePosition(appContext, key, song?.durationMs?.toLong() ?: 0L, inFile = true)
        if (restorePos > 0L) p.seekTo(restorePos)
        com.music.spotui.podcast.PodcastProgress.track(appContext)
        com.music.spotui.audiobook.FreeAudiobooks.notePlayed(appContext, query)
        if (!isCurrentPlaybackRequest(query, token) || userPausedRequestToken == token) return
        p.play()
        if (isCurrentPlaybackRequest(query, token)) {
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
        }
    }

    /**
     * Plays the sound track of the music video that [com.music.spotui.video.MusicVideoMode] found
     * for [query], from the position handed over with the switch. Now Playing shows the picture,
     * held to this player's position.
     */
    private fun playMusicVideoAudio(
        appContext: Context,
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
        streams: com.metrolist.music.utils.YTPlayerUtils.VideoPlaybackData,
    ) {
        if (!isCurrentPlaybackRequest(query, token)) return
        SpotifyWebPlayer.beginNativeHandoff()
        val identity = newNativePlaybackIdentity(query)
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(song?.title.orEmpty(), song?.singer.orEmpty(), song?.coverUri.orEmpty(), song?.album.orEmpty())
        val item = buildMediaItem(streams.audioUrl, null, identity)
        currentSource = "YouTube video"
        currentQuality = streams.videoFormat.qualityLabel ?: streams.videoFormat.height?.let { "${it}p" }.orEmpty()
        nativeIdentityByPlayer[p] = identity
        resolvedNativeRequest = token to item.mediaId
        videoAudioToken = token
        offload.videoPlayer = p
        markPlayerLocality(p, isLocal = false)
        // The picture is held to this player's position, which hardware offload reports in steps.
        offload.applyTo(appContext, p, promoting = false)
        SoundFx.prepareTrack(appContext, p, song)
        // The sound is read with the headers of the client that issued the address and in
        // bounded ranges, as YouTube's media servers expect; the player's default source sends
        // its own user agent and one open-ended request, which those servers refuse.
        val source = com.music.spotui.plugin.host.media.RangedReadDataSource.youTubeFactory(
            streams.audioHeaders, streams.rangeBytes, com.metrolist.music.utils.YTPlayerUtils.mediaCalls,
        )
        p.setMediaSource(ProgressiveMediaSource.Factory(source).createMediaSource(item))
        p.prepare()
        val restorePos = takeRestorePosition(query)
        if (restorePos > 0L) p.seekTo(restorePos)
        if (!isCurrentPlaybackRequest(query, token) || userPausedRequestToken == token) return
        p.play()
        if (isCurrentPlaybackRequest(query, token)) {
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
        }
    }

    /**
     * Handles a playback error of a music video's sound track. A network failure waits for the
     * connection like any stream and keeps video mode, and so does an address the server no longer
     * accepts, which is asked for again; any other failure ends video mode and the song plays from
     * its usual source at the same moment. So does every failure while the song still sounds because
     * the video has not started. Returns whether the error was handled.
     */
    private fun handleMusicVideoError(owner: ExoPlayer, error: PlaybackException): Boolean {
        val token = videoAudioToken
        if (token < 0L || token != currentRequestToken) return false
        val query = currentRequest
        val context = appCtx ?: return false
        videoAudioToken = -1L
        resolvedNativeRequest = null
        val reached = runCatching { owner.currentPosition }.getOrDefault(0L)
        if (songSoundsInSwitch() == null &&
            (NetworkNotice.isOffline(context) || PlaybackRecoveryPolicy.isNetworkPlaybackException(error))
        ) {
            if (reached > 1_500L) setRestorePoint(query, reached)
            lastFailureWasNetwork = true
            failTerminally(context, query, allowQueueAdvance = false, networkFailure = true)
            return true
        }
        fun playSongInstead() {
            Log.w(TAG, "music video sound failed (${error.errorCodeName}) at $reached ms")
            playSongInsteadOfVideo(context, query, reached)
        }
        if (!PlaybackRecoveryPolicy.isRefusedAddress(error)) {
            playSongInstead()
            return true
        }
        // The address ended: the video goes on with a new one from the same moment.
        scope.launch(Dispatchers.Main) {
            val renewed = com.music.spotui.video.MusicVideoMode.renew(context, query)
            if (!isCurrentPlaybackRequest(query, token)) return@launch
            if (!renewed) return@launch playSongInstead()
            Log.i(TAG, "music video goes on with new addresses at $reached ms")
            startVersion(context, query, reached)
        }
        return true
    }

    // ---- Version switch blend ----

    /** The player in which the song still plays while its video is being started, or null. */
    private fun songSoundsInSwitch(): ExoPlayer? = blendHolder?.takeIf { !blendHolderCarriesVideo && it.isPlaying }

    /** Whether the song [songId] still sounds while its video is being started in another player. */
    fun soundsBesideVideo(songId: Int): Boolean = songSoundsInSwitch() != null && songForQuery(blendHolderQuery)?.id == songId

    /** Whether the player stopped during a version switch in which the song before still sounded. */
    private var stoppedInSwitch = false

    /**
     * Shows that the current song does not play. While the song still sounds beside a version that failed,
     * it plays as far as the listener can tell; what is shown then follows when that sound ends.
     */
    private fun showStopped() {
        stoppedInSwitch = songSoundsInSwitch() != null
        if (stoppedInSwitch) return
        boundState?.updatePlayingState(false)
        nativePlayingChanged?.invoke(false)
    }

    /** Starts the version of [query] that is chosen now at [positionMs]; the outgoing sound of a switch goes on. */
    private fun startVersion(context: Context, query: String, positionMs: Long) {
        handOverStart(query, positionMs)
        markNextPlayOrigin("video")
        blendStartPending = blendHolder != null
        playSong(query, context)
        blendStartPending = false
    }

    /**
     * Ends video mode, whose sound stopped at [reachedMs] of the video, and plays the song at the same
     * moment. When the song still sounds, [blendRestart] goes on with it and blends the new start in.
     */
    private fun playSongInsteadOfVideo(context: Context, query: String, reachedMs: Long) {
        val sounding = songSoundsInSwitch()
        val moment = com.music.spotui.video.MusicVideoMode.failed(query, reachedMs)
        blendTurnedBack = sounding != null
        startVersion(context, query, if (sounding != null) sounding.currentPosition + BLEND_LEAD_MS else moment)
    }

    /** Longest wait for the other version to start playing in the new player. */
    private const val BLEND_START_TIMEOUT_MS = 15_000L

    /** How far ahead of the outgoing sound the other version is started, for the time its start takes. */
    private const val BLEND_LEAD_MS = 400L

    /** Length of the crossfade between the two versions, after BitChord's version swap. */
    private const val BLEND_MS = 550L

    /** A new player this far from the outgoing sound's matching moment is moved before the blend. */
    private const val BLEND_ALIGN_SLACK_MS = 90L

    /** The player whose position a music video's picture follows: the video's sound, wherever it plays. */
    fun musicVideoClock(): ExoPlayer? = if (blendHolderCarriesVideo) blendHolder ?: player else player

    /** The player that sounds while a song is being switched to its video: the song's, until the blend. */
    fun versionSwitchSong(): ExoPlayer? = blendHolder ?: player

    /** Whether a version switch is blending the two versions or waiting for the new one to start. */
    val blending: Boolean
        get() = blendHolder != null

    /**
     * Starts the current request [query] again in a new player while the outgoing sound keeps
     * playing, then crossfades from the old player to the new one. Used to switch a song to its
     * music video and back (see [com.music.spotui.video.MusicVideoMode]); [toVideo] says which
     * way. [map] turns a position of the outgoing version into the same moment of the other
     * version.
     *
     * The start itself goes through [playSong] like any start, so every source, label and
     * listener is set up as usual; the new player is held silent until it plays, then moved to
     * the outgoing sound's moment and blended in over [BLEND_MS] with equal-power gains. A video
     * that does not start leaves the song playing, which is then started again the same way. Returns
     * true once the new version plays at full volume, false when the switch was abandoned (the
     * request changed, playback was paused, or the new version did not start). Main thread.
     */
    suspend fun blendRestart(context: Context, query: String, toVideo: Boolean, map: (Long) -> Long): Boolean {
        val app = context.applicationContext
        val old = player
        val playing = old != null && old.playWhenReady && userPausedRequestToken != currentRequestToken &&
            (old.isPlaying || old.playbackState == Player.STATE_BUFFERING)
        if (old == null || query != currentRequest || isCrossfading || secondaryPlayer != null || blendHolder != null || !playing) {
            // Nothing audible to keep: a plain restart at the matching moment.
            val from = runCatching { old?.currentPosition ?: 0L }.getOrDefault(0L)
            handOverStart(query, map(from))
            markNextPlayOrigin("video")
            playSong(query, app)
            return query == currentRequest
        }
        CrossfadeStart.cancel()
        // A Direct session is detached from its attempt first, so the restart can neither park
        // nor close the player that still plays; it is parked or released after the blend.
        val detached = PlaybackStart.detachOutgoingDirectForCrossfade(old, query, currentPlayerFilter, currentPlayerVisualizer)
        CrossfadeStart.retire(old)
        blendHolder = old
        blendHolderQuery = query
        blendHolderDirect = detached
        blendHolderCarriesVideo = !toVideo
        blendTurnedBack = false
        // The restart closes the request's stream source; the outgoing player still reads from it.
        blendHolderPluginSource = activePluginStreamSource
        activePluginStreamSource = null
        blendHolderDeferred = activeDeferredFactory
        activeDeferredFactory = null
        // The new player asks for audio focus when it starts, which would pause the holder.
        runCatching {
            old.setAudioAttributes(buildAudioAttributes(), false)
            old.setHandleAudioBecomingNoisy(false)
        }
        val bundle = createPlayerWithFilter(app, handleAudioFocus = false)
        val fresh = bundle.player
        player = fresh
        blendSessionPending = true
        blendFocusPending = true
        com.music.spotui.lossless.LosslessCheck.activePlayerChanged(fresh)
        currentPlayerFilter = bundle.filter
        currentPlayerVisualizer = bundle.visualizer
        PlayerVolume.holdAllBut(old)
        PlayerVolume.exo(fresh, 1f)
        startVersion(app, query, map(old.currentPosition + BLEND_LEAD_MS))
        Log.i(TAG, "version switch: waiting for the ${if (toVideo) "video" else "song"} to start")

        var started = startsBeside(old, query)
        if (!started && !blendTurnedBack && blendHolder === old && currentRequest == query && songSoundsInSwitch() != null) {
            Log.w(TAG, "version switch: the video did not start; the song goes on")
            playSongInsteadOfVideo(app, query, player?.currentPosition ?: 0L)
            started = startsBeside(old, query)
        }
        val incoming = player
        if (!started || blendHolder !== old || incoming == null || incoming === old || currentRequest != query) {
            Log.w(TAG, "version switch abandoned (started=$started)")
            if (blendHolder === old) {
                // The song waits for the connection at the moment that was heard last.
                if (blendTurnedBack && currentRequest == query) restorePoint.holdStart(query, old.currentPosition)
                releaseBlendHolder(app)
            }
            return false
        }

        // Move the new version to the outgoing sound's moment once, as BitChord does after its
        // standby starts.
        val target = if (blendTurnedBack) old.currentPosition else map(old.currentPosition)
        val drift = incoming.currentPosition - target
        if (kotlin.math.abs(drift) > BLEND_ALIGN_SLACK_MS && old.playbackState != Player.STATE_ENDED) {
            seekTo(target)
            withTimeoutOrNull(1_500L) {
                delay(30L)
                while (!(incoming.isPlaying && incoming.playbackState == Player.STATE_READY)) delay(16L)
            }
        }
        if (blendHolder !== old || player !== incoming) {
            if (blendHolder === old) releaseBlendHolder(app)
            return false
        }
        Log.i(TAG, "version switch: blending (moved ${drift} ms)")

        // Equal-power crossfade; the sum of two matching versions is trimmed so it stays below
        // about 1.5 dB over either one, as in BitChord's blends.
        PlayerVolume.releaseHold()
        showSwitchedPlayer(incoming)
        val begun = SystemClock.elapsedRealtime()
        while (true) {
            if (blendHolder !== old || player !== incoming) {
                if (player === incoming) PlayerVolume.exo(incoming, 1f)
                return false
            }
            val progress = ((SystemClock.elapsedRealtime() - begun).toFloat() / BLEND_MS).coerceIn(0f, 1f)
            val angle = progress * PI.toFloat() / 2f
            val rise = sin(angle)
            val fall = cos(angle)
            val trim = minOf(1f, 1.19f / (rise + fall))
            PlayerVolume.exo(incoming, rise * trim)
            PlayerVolume.exo(old, fall * trim)
            if (progress >= 1f) break
            delay(16L)
        }
        PlayerVolume.exo(incoming, 1f)
        PlayerVolume.exo(old, 0f)
        releaseBlendHolder(app)
        com.music.spotui.connect.ConnectManager.notifyPlaybackChanged()
        Log.i(TAG, "version switch: now playing the ${if (toVideo && !blendTurnedBack) "video" else "song"}")
        return !blendTurnedBack
    }

    /**
     * Waits until the player beside [old] plays [query], and keeps it silent meanwhile. False when it
     * does not start in time. The song after a video that did not start has all the time that [old],
     * the same song, still sounds.
     */
    private suspend fun startsBeside(old: ExoPlayer, query: String): Boolean {
        var lastPosition = -1L
        var until = SystemClock.elapsedRealtime() + BLEND_START_TIMEOUT_MS
        while (blendHolder === old && currentRequest == query) {
            if (old.playbackState == Player.STATE_ENDED) return true
            val now = player
            if (now != null && now !== old) {
                // A start path may set the volume directly; the hold applies again.
                if (now.volume > 0.001f) PlayerVolume.exo(now, 1f)
                val position = now.currentPosition
                if (now.isPlaying && lastPosition >= 0L && position > lastPosition) return true
                lastPosition = if (now.isPlaying) position else -1L
            }
            if (blendTurnedBack && old.isPlaying) until = SystemClock.elapsedRealtime() + BLEND_START_TIMEOUT_MS
            if (SystemClock.elapsedRealtime() >= until) return false
            delay(16L)
        }
        return false
    }

    /** Gives the media session and Connect the player of a version switch, once per switch. */
    private fun showSwitchedPlayer(incoming: ExoPlayer) {
        if (!blendSessionPending) return
        blendSessionPending = false
        onPlayerSwapped?.invoke(incoming)
        com.music.spotui.connect.ConnectManager.watchPlayer(incoming)
    }

    /**
     * Ends the outgoing sound of a version switch: a Direct session is parked or finished as
     * after a crossfade, any other player is stopped and released, and the stream source it read
     * from is closed. A switch that ends early, for example with a pause, leaves the new player in
     * place, which then takes over the session and audio focus here. Main thread.
     */
    private fun releaseBlendHolder(context: Context?) {
        val holder = blendHolder ?: return
        blendHolder = null
        blendHolderCarriesVideo = false
        blendStartPending = false
        if (PlayerVolume.held(player)) {
            PlayerVolume.releaseHold()
            player?.let { PlayerVolume.exo(it, 1f) }
        } else {
            PlayerVolume.releaseHold()
        }
        player?.takeIf { it !== holder }?.let { incoming ->
            showSwitchedPlayer(incoming)
            if (blendFocusPending) runCatching {
                incoming.setAudioAttributes(buildAudioAttributes(), PlayAlongside.focus(true))
                incoming.setHandleAudioBecomingNoisy(true)
            }
        }
        blendSessionPending = false
        blendFocusPending = false
        val query = blendHolderQuery
        val detached = blendHolderDirect
        blendHolderDirect = null
        if (offload.videoPlayer === holder) offload.videoPlayer = null
        val parked = context != null && runCatching {
            PlaybackStart.finishOrParkCrossfadedDirect(context, detached, query)
        }.getOrDefault(false)
        if (!parked) {
            if (context != null) runCatching { PlaybackStart.DirectPcmTap.onTrackStopping(holder, context, query) }
            PlaybackStart.forgetPlayer(holder)
            releaseDecodedHold(holder)
            runCatching {
                holder.stop()
                holder.release()
            }
        }
        nativeIdentityByPlayer.remove(holder)
        blendHolderPluginSource?.let { runCatching { it.close() } }
        blendHolderPluginSource = null
        blendHolderDeferred?.cancel()
        blendHolderDeferred = null
        if (stoppedInSwitch && player?.isPlaying != true) showStopped()
        stoppedInSwitch = false
    }

    /**
     * Plays a podcast episode's audio file from [url] and resumes it at the position stored by
     * [com.music.spotui.podcast.PodcastProgress], which then keeps saving the position.
     */
    private fun startEpisodeStream(
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
        url: String,
        format: String,
    ) {
        if (!isCurrentPlaybackRequest(query, token)) return
        val context = appCtx ?: return
        val episodeId = query.removePrefix("episode:").substringBefore('?')
        val identity = newNativePlaybackIdentity(query)
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(song?.title.orEmpty(), song?.singer.orEmpty(), song?.coverUri.orEmpty(), song?.album.orEmpty())
        val item = buildMediaItem(url, null, identity)
        currentSource = "Podcast"
        currentQuality = com.music.spotui.podcast.Podcasts.formatLabel(format)
        nativeIdentityByPlayer[p] = identity
        resolvedNativeRequest = token to item.mediaId
        markPlayerLocality(p, isLocal = false)
        SoundFx.prepareTrack(context, p, song)
        p.setMediaItem(item)
        p.prepare()
        val restorePos = com.music.spotui.podcast.PodcastProgress.startPosition(
            context, episodeId, takeRestorePosition(query), song?.durationMs?.toLong() ?: 0L, inFile = true,
        )
        if (restorePos > 0L) p.seekTo(restorePos)
        com.music.spotui.podcast.PodcastProgress.track(context)
        val listedMs = song?.durationMs?.toLong()?.takeIf { it > 0L }
            ?: com.music.spotui.podcast.Podcasts.knownLengthMs(episodeId)
        com.music.spotui.podcast.InsertedAds.start(context, episodeId, url, listedMs)
        com.music.spotui.podcast.SponsorSkip.track(context)
        if (!isCurrentPlaybackRequest(query, token) || userPausedRequestToken == token) return
        p.play()
        if (isCurrentPlaybackRequest(query, token)) {
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
        }
    }

    private fun startResolvedStream(
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
        url: String,
    ) {
        if (!isCurrentPlaybackRequest(query, token)) return
        if (query.startsWith("episode:")) {
            startEpisodeStream(p, query, song, token, url, "")
            return
        }
        val identity = newNativePlaybackIdentity(query)
        PlaybackStart.clearActiveResumedSession()
        setNowPlayingMeta(song?.title.orEmpty(), song?.singer.orEmpty(), song?.coverUri.orEmpty(), song?.album.orEmpty())
        val item = buildMediaItem(url, null, identity)
        currentSource = "YouTube"
        currentQuality = "High (128 kbps)"
        nativeIdentityByPlayer[p] = identity
        resolvedNativeRequest = token to item.mediaId
        markPlayerLocality(p, isLocal = isLocalUriString(url))
        appCtx?.let { SoundFx.prepareTrack(it, p, song) }
        p.setMediaItem(item)
        p.prepare()
        val restorePos = takeRestorePosition(query)
        if (restorePos > 0L) p.seekTo(restorePos)
        if (!isCurrentPlaybackRequest(query, token) || userPausedRequestToken == token) return
        p.play()
        if (isCurrentPlaybackRequest(query, token)) {
            boundState?.updatePlayingState(true)
            nativePlayingChanged?.invoke(true)
        }
    }

    private fun handleResolvedStreamError(owner: ExoPlayer, error: PlaybackException) {
        val item = owner.currentMediaItem ?: return
        val token = currentRequestToken
        if (resolvedNativeRequest != (token to item.mediaId)) return
        val query = currentRequest
        val context = appCtx ?: return
        val position = runCatching { owner.currentPosition }.getOrDefault(0L)
        if (position > 1_500L) setRestorePoint(query, position)
        if (userPausedRequestToken == token) {
            // A stream that breaks off while the song is paused is opened again by Play, from the same
            // position; the player itself loads nothing more after an error.
            holdingFailedTrack = true
            return
        }
        val networkErr = PlaybackRecoveryPolicy.isNetworkPlaybackException(error) || PlaybackRecoveryPolicy.isServerFailure(error)
        if (NetworkNotice.isOffline(context) || networkErr) {
            if (networkErr) lastFailureWasNetwork = true
            failTerminally(context, query, networkFailure = true)
            return
        }
        val url = item.localConfiguration?.uri?.toString() ?: return
        val expired = PlaybackRecoveryPolicy.isRefusedAddress(error)
        if (expired) addresses.forget(query, url)
        // An address that is refused right after it was renewed is not asked for again. One that
        // served the song for a while can expire once more, for example during a second long pause.
        val now = SystemClock.elapsedRealtime()
        val justRenewed = refreshedStreamToken == token && now - streamRefreshedAtMs < RENEWED_ADDRESS_MS
        if (!expired || justRenewed) {
            failTerminally(context, query, networkFailure = NetworkNotice.isPoorOrOffline(context))
            return
        }
        refreshedStreamToken = token
        streamRefreshedAtMs = now
        resolvedNativeRequest = null
        if (position > 0L) setRestorePoint(query, position)
        Log.w(TAG, "Refreshing rejected playback URL for $query")
        watchStart(context, query, token, fallbackAttempt = true)
        scope.launch(Dispatchers.Main) {
            try {
                // The addresses of some libraries expire; only their extension can name a new one.
                if (com.music.spotui.library.ServerLibrary.isServer(query)) {
                    if (owner === player) playServerSong(context, owner, query, songForQuery(query), token)
                    return@launch
                }
                val refreshed = addresses.resolve(query, context, true)
                if (owner === player) startResolvedStream(owner, query, songForQuery(query), token, refreshed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Refreshing playback URL failed for $query", e)
                val netErr = PlaybackRecoveryPolicy.isNetworkThrowable(e) || PlaybackRecoveryPolicy.isServerFailure(e) ||
                    NetworkNotice.isPoorOrOffline(context)
                if (isCurrentPlaybackRequest(query, token) && userPausedRequestToken != token) {
                    failTerminally(context, query, networkFailure = netErr)
                }
            }
        }
    }

    /** Whether the song that failed last was silent then because another app used the sound. */
    private var failedWithoutSound = false

    /** Whether [player] is silent because another app, such as a call, uses the sound for a while. */
    private fun lostSound(player: Player?): Boolean =
        player?.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS

    /**
     * Keeps a stream that failed while the song was silent from starting the music again by
     * itself. After another app took the sound for good, whatever is opened next stays paused.
     * During a phone call the song is held at its position and goes on after the call; true is
     * returned then.
     */
    private fun heldForOtherSound(owner: ExoPlayer): Boolean {
        val token = currentRequestToken
        if (refusedSound?.get() === owner && !owner.playWhenReady) userPausedRequestToken = token
        if (userPausedRequestToken == token) return false
        val context = appCtx ?: return false
        if (!PhoneCall.holdsNow(context, lostSound(owner))) return false
        val query = currentRequest
        Log.i(TAG, "stream of $query failed during a phone call; the song goes on afterwards")
        val position = runCatching { owner.currentPosition }.getOrDefault(0L)
        if (position > 1_500L) setRestorePoint(query, position)
        failTerminally(context, query, allowQueueAdvance = false, networkFailure = true)
        return true
    }

    /**
     * Ends the request when a file of the listener's own library is gone or cannot be read. No
     * other source has it, so the queue moves on at once.
     */
    private fun handleOwnFileError(owner: ExoPlayer, error: PlaybackException): Boolean {
        val query = currentRequest
        if (!PlaybackTransitionGuard.isLocalFile(query) || nativeIdentityByPlayer[owner]?.query != query) return false
        val context = appCtx ?: return false
        Log.w(TAG, "own file $query did not play (${error.errorCodeName})")
        notices.missingFile = query.takeIf { error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND }
        failTerminally(context, query)
        return true
    }

    private fun retryWithConfiguredFallback(song: String, appContext: Context, requestToken: Long) {
        if (!isCurrentPlaybackRequest(song, requestToken)) return
        if (NetworkNotice.isOffline(appContext)) {
            failTerminally(appContext, song)
            return
        }
        if (FirefoxEngineRuntime.shouldRetry(appContext, song)) {
            SpotifyWebPlayer.abandonPlayback()
            continueCurrentRequest()
            playSong(song, appContext)
            return
        }
        if (!PluginRoutes.streamRouted(song)) {
            failTerminally(appContext, song)
            return
        }
        Log.w(TAG, "Spotify playback timed out; trying configured fallback for: $song")
        SpotifyWebPlayer.abandonPlayback()
        stopVisualizerCaptureIfIdle(appContext)
        skipSpotifyOnceForRequest = song
        playSong(song, appContext)
    }

    /**
     * Ends a request that failed after its fallback attempt. The queue moves on to the next playable
     * row. When no row is left, playback stops and the user sees one message.
     */
    private fun failTerminally(
        appContext: Context,
        query: String,
        allowQueueAdvance: Boolean = true,
        networkFailure: Boolean = false,
    ) {
        val token = currentRequestToken
        if (Looper.myLooper() == Looper.getMainLooper()) {
            failTerminallyOnMain(appContext, query, token, allowQueueAdvance, networkFailure)
        } else {
            Handler(Looper.getMainLooper()).post {
                failTerminallyOnMain(appContext, query, token, allowQueueAdvance, networkFailure)
            }
        }
    }

    /**
     * Handles a terminal failure on the main thread. A report for a request that is no longer current
     * is dropped, so one failure is handled once even when two routes report it.
     */
    private fun failTerminallyOnMain(
        appContext: Context,
        query: String,
        token: Long,
        allowQueueAdvance: Boolean,
        networkFailure: Boolean = false,
    ) {
        if (token != currentRequestToken || query != currentRequest) return
        connectionWaitState.value = ConnectionWait.NONE
        val reachedPosition = retryPositionFor(query)
        val userPaused = userPausedRequestToken == token
        failedWithoutSound = lostSound(player)
        startWatchdog?.cancel()
        pluginResolveJob?.cancel()
        PluginRoutes.host()?.dispatcher?.startGivenUp()
        holdingFailedTrack = true
        awaitingStart = false
        nativeBuffering = false
        NetworkNotice.playbackStartEnded(token, false, false)
        currentRequestToken = playbackRequestSequence.incrementAndGet()
        SpotifyWebPlayer.onPlaybackUnavailable = null
        SpotifyWebPlayer.abandonPlayback()
        PlaybackStart.clearActiveResumedSession()
        ProtectedSpotify.selection()
        pauseInternally(player)
        stopVisualizerCaptureIfIdle(appContext)
        // The connection plays no part in whether one of the listener's own files plays.
        val isLocalFile = PlaybackTransitionGuard.isLocalFile(query)
        val offline = !isLocalFile && NetworkNotice.isOffline(appContext)
        val poorOrOffline = offline || (!isLocalFile && NetworkNotice.isPoorOrOffline(appContext))
        val blockedByProvider = !isLocalFile && !offline && PlaybackStart.isRateLimitOrLicenseFailure(appContext, query)
        // A limit on the requests ends by itself, and servers that failed work again later: neither
        // says anything about the song, unlike a refused license.
        val providerReturns = blockedByProvider && (PlaybackStart.isHttpRateLimited() || DirectFailureCause.mayPlayLater(query))
        // A source that wants a sign-in answers the same however often it is asked.
        val needsSignIn = notices.signInFailure?.first == query
        val connectionFailed = offline || networkFailure || lastFailureWasNetwork || serverFailedFor == query
        val isNetworkCause = !isLocalFile && (offline || (!needsSignIn && (connectionFailed || providerReturns)))
        if (blockedByProvider) {
            val msg = "Stopping on current track after rate-limit or license refusal for $query (skip cascade prevented)"
            Log.w(TAG, msg)
            PlaybackStart.recordDiagnostic(appContext, msg)
        }
        // In Offline mode no connection will come, so the song is not held waiting for one. An
        // automatic start moves on to the next song with a copy on the phone; a song the listener
        // chose stays selected and paused, and the notice says it is not saved.
        val manualOffline = com.music.spotui.net.DataMode.offlineNow()
        if (manualOffline && !isLocalFile && !userPaused && listenerChosenRequest != query &&
            moveToSavedSong(appContext, query)
        ) {
            return
        }
        if (!manualOffline && PlaybackRecoveryPolicy.shouldHoldAndRecover(
                userPaused = userPaused,
                isLocalFile = isLocalFile,
                // A tap during such a limit has its own wait below, which names the limit.
                blockedByProvider = blockedByProvider && waitForRateLimitToken == token,
                offlineOrPoorNetwork = offline,
                networkOrTimeoutFailure = isNetworkCause,
            )
        ) {
            beginNetworkRecovery(appContext, query, currentRequestToken, reachedPosition)
            return
        }
        // A radio station that cannot play stays selected: the listener chose that station, so the
        // next station in its row is not started in its place.
        // A free audiobook chapter that cannot play stays selected as well, so the book does not
        // skip ahead.
        val radio = com.music.spotui.radio.RadioDirectory.isRadio(query) ||
            com.music.spotui.audiobook.FreeAudiobooks.isChapter(query)
        // A song the listener started with a source chosen for it under This song stays selected
        // when that source cannot play it. Moving to the next row would leave the listener no way
        // to play the song, because every new attempt would use the same source and move on again.
        val pinnedChoice = listenerChosenRequest == query &&
            songForQuery(query)?.let { PluginRoutes.pinFor(appContext, it) !is PluginRoutes.Pin.None } == true
        if (pinnedChoice) Log.i(TAG, "staying on $query: the source chosen for it could not play it")
        // A song of a library extension and a file of the phone have no other source. When the listener
        // started one and the queue moves on, the reason is shown, for example that its extension is
        // turned off or that the file is gone.
        val startedOwnSong = userStartedRequest == query && (isLocalFile || com.music.spotui.library.ServerLibrary.isServer(query))
        if (PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = allowQueueAdvance && !userPaused && !radio && !pinnedChoice,
                offlineOrPoorNetwork = poorOrOffline,
                blockedByProvider = blockedByProvider,
                networkOrTimeoutFailure = isNetworkCause,
                recoveringSelectedTrack = networkRecoveryActive,
            ) && skipPastFailure(appContext, query)
        ) {
            if (startedOwnSong && notices.isAppForeground()) notices.showCouldNotPlay(appContext, query, "")
            return
        }
        cancelNetworkRecovery()
        showStopped()
        if (blockedByProvider && waitForRateLimitToken == token) {
            waitForRateLimitToken = -1L
            val waitingToken = currentRequestToken
            val delayMs = PlaybackStart.backoffRemainingMs().coerceAtLeast(1L)
            awaitingStart = true
            Log.i(TAG, "Waiting ${delayMs}ms for Direct cooldown on the selected track")
            if (PlaybackStart.isHttpRateLimited()) {
                val title = songForQuery(query)?.title.orEmpty()
                if (notices.isAppForeground()) {
                    PlaybackStart.notifyDirectRateLimited(true, false, true)
                } else {
                    notices.postRateLimit(appContext, title, PlaybackStart.backoffRemainingSeconds(), waitingToRetry = true)
                }
            }
            rateLimitRetryJob = scope.launch(Dispatchers.Main) {
                delay(delayMs)
                while (isCurrentPlaybackRequest(query, waitingToken) && !NetworkNotice.isOffline(appContext)) {
                    val remainingMs = PlaybackStart.backoffRemainingMs()
                    if (remainingMs <= 0L) break
                    delay(remainingMs)
                }
                rateLimitRetryJob = null
                if (!isCurrentPlaybackRequest(query, waitingToken)) return@launch
                if (NetworkNotice.isOffline(appContext) || PlaybackStart.isInBackoff()) {
                    failTerminally(appContext, query, allowQueueAdvance = false, networkFailure = NetworkNotice.isOffline(appContext))
                    return@launch
                }
                markNextPlayOrigin("cooldown-retry")
                playSong(query, appContext)
            }
            return
        }
        notices.showCouldNotPlay(appContext, query, songForQuery(query)?.title.orEmpty(), offline)
    }

    /**
     * The position a retry of [query] after a failure starts from: the position its own player
     * or its own Direct attempt reached, otherwise its held start target (the beginning
     * included), otherwise its stored restore point, otherwise 0. A player that still holds the
     * previous song while [query] is looked up is never sampled. Main thread.
     */
    internal fun retryPositionFor(query: String): Long {
        val p = player
        if (p != null && nativeIdentityByPlayer[p]?.query == query && !ProtectedSpotify.hasPendingSeek()) {
            return runCatching { p.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
        }
        val direct = ProtectedSpotify.reachedPosition(query)
        if (direct >= 0L) return direct
        if (restorePoint.hasStartTarget(query)) return restorePoint.startTarget(query)
        return restorePoint.storedTarget(restorePreferences(), query)
    }

    /**
     * Keeps the selected track and its position while the connection is lost or servers fail. With
     * a connection, the song is asked for again after growing waits, at once when the listener
     * presses Play or Android validates a new connection, and only by those two after some hours.
     * [resumePositionMs] (see [retryPositionFor]) becomes the request's restore point and held
     * start target; a seek during the wait replaces the target, and the retry starts from
     * whatever target is held then. The retry waits for the end of a phone call that took the
     * sound from the song ([failedWithoutSound]) or began since.
     */
    private fun beginNetworkRecovery(
        appContext: Context,
        query: String,
        waitingToken: Long,
        resumePositionMs: Long,
    ) {
        val callTookSound = failedWithoutSound || !PhoneCall.holdsNow(appContext, lostSound = true)
        val effectivePos = if (resumePositionMs > 1_500L) resumePositionMs else 0L
        setRestorePoint(query, effectivePos)
        restorePoint.holdStart(query, effectivePos)
        networkRecoveryActive = true
        holdingFailedTrack = true
        awaitingStart = false
        boundState?.updatePreparingState(false)
        showStopped()
        networkRecoveryJob?.cancel()
        networkRecoveryJob = scope.launch(Dispatchers.Main) {
            val network = NetworkNoticeStore.state
            NetworkNotice.refreshConnectivity()
            var leaves = false
            while (true) {
                val snapshot = network.value
                if (snapshot.offline) {
                    connectionWaitState.value = ConnectionWait.OFFLINE
                    network.first { !it.offline }
                    delay(500L)
                    if (network.value.offline) continue
                    networkRecoveryAttempt = 0
                    break
                }
                if (networkRecoveryAttempt == PlaybackRecoveryPolicy.RETRIES_BEFORE_LEAVING && mayLeaveSong(appContext, query)) {
                    leaves = true
                    networkRecoveryAttempt++
                    break
                }
                val delayMs = PlaybackRecoveryPolicy.recoveryDelayMs(networkRecoveryAttempt)?.let { wait ->
                    // Direct is asked again as soon as its own rest ends.
                    PlaybackStart.backoffRemainingMs().takeIf { it in 1L until wait }?.plus(250L) ?: wait
                }
                val change = if (delayMs == null) {
                    connectionWaitState.value = ConnectionWait.RETRY_AVAILABLE
                    network.first { it.offline || it.connectivityGeneration != snapshot.connectivityGeneration }
                } else {
                    // During a long wait the play button retries; during a short one it cancels.
                    val long = PlaybackRecoveryPolicy.offersPlay(delayMs)
                    connectionWaitState.value = if (long) ConnectionWait.RETRY_AVAILABLE else ConnectionWait.RETRYING
                    if (long && !NetworkNotice.isPoorOrOffline(appContext)) notices.showOutage()
                    withTimeoutOrNull(delayMs) {
                        network.first { it.offline || it.connectivityGeneration != snapshot.connectivityGeneration }
                    }
                }
                if (change?.offline == true) continue
                networkRecoveryAttempt = if (change == null) networkRecoveryAttempt + 1 else 0
                break
            }
            PhoneCall.awaitEnd(appContext, callTookSound)
            networkRecoveryJob = null
            if (!isCurrentPlaybackRequest(query, waitingToken) || userPausedRequestToken == waitingToken) {
                return@launch
            }
            if (leaves && skipPastFailure(appContext, query, marks = false)) return@launch
            Log.i(TAG, "Retrying '$query' after a connection interruption at ${restorePoint.startTarget(query)} ms")
            pluginFailedProviders.remove(query)
            // On another connection every source is asked in its place again.
            if (networkRecoveryAttempt == 0) PluginRoutes.host()?.dispatcher?.forgetGivenUpStarts()
            pinGaveWay = null
            pluginStreamReopened = null
            serverFailedFor = null
            spotifyFailedFor = null
            OrpheonRuntime.retryNow()
            markNextPlayOrigin("network-recovery")
            // The outgoing sound of a version switch goes on until this start plays.
            blendStartPending = blendHolder != null
            playSong(query, appContext)
            blendStartPending = false
        }
    }

    /**
     * Whether the queue may go on without [query], which waits for a failing server. The server of an
     * extension can fail for one song alone, so a song that never started and that only extensions
     * were asked for is left after some retries. The next song is held when it fails as well, so an
     * outage moves the queue by one song at most. A song the listener chose always waits.
     */
    private fun mayLeaveSong(appContext: Context, query: String): Boolean =
        serverFailedFor == query && spotifyFailedFor != query && !PlaybackStart.isInBackoff() &&
            listenerChosenRequest != query && consecutiveFailureSkips == 0 &&
            restorePoint.startTarget(query) <= 0L && !NetworkNotice.isPoorOrOffline(appContext)

    /**
     * Applies the "Skip unavailable tracks" rule to a request for [query] that names an unavailable row of
     * the current queue. Explicit selections with an address can reach the provider chain. For
     * automatic requests with [skip] enabled, an unavailable track advances to the next playable row.
     */
    private fun redirectUnavailableRequest(
        appContext: Context,
        query: String,
        skip: Boolean,
        userSelection: Boolean = false,
    ): Boolean {
        if (!skip) return false
        val state = boundState ?: return false
        val queue = state.queue.value
        val index = state.rowOf(query)
        if (index < 0) return false
        // A track the user chose plays unless it cannot start at all. An earlier failed start, which
        // can come from a temporary condition, is forgotten instead of moving the tap to another song.
        val unavailable = if (userSelection) {
            PlaybackTransitionGuard.unavailableForTap(queue[index]).also { blocked ->
                if (!blocked) PlaybackTransitionGuard.clearFailed(queue[index].id)
            }
        } else {
            PlaybackTransitionGuard.unavailable(queue[index])
        }
        if (!unavailable) return false
        val target = PlaybackTransitionGuard.nextPlayableIndex(queue, index)
        if (target == null) {
            Handler(Looper.getMainLooper()).post {
                pause()
                boundState?.updatePlayingState(false)
                nativePlayingChanged?.invoke(false)
                notices.showCouldNotPlay(appContext, query, queue[index].title)
            }
            return true
        }
        val next = queue[target]
        Log.i(TAG, "Skipping an unavailable row; playing the next playable row")
        state.updateSongState(next.coverUri, next.title, next.singer, true, next.id, target, next.album)
        playSong(next.url, appContext)
        return true
    }

    /**
     * In Offline mode, starts the next row of the queue that has a copy on the phone after the row
     * of [failedQuery], without marking that row as failed: it can play again once the listener is
     * online. The list ends after its last row unless Repeat list is on. A row with no copy is
     * usually reached only by a tap on it (Next and the end of a song pass over such rows), so the
     * app says why another song plays. Returns false when no such row follows.
     */
    private fun moveToSavedSong(appContext: Context, failedQuery: String): Boolean {
        val state = boundState ?: return false
        val queue = state.queue.value
        val from = state.rowOf(failedQuery)
        if (from < 0) return false
        PlaybackTransitionGuard.refresh(appContext)
        val next = PlaybackTransitionGuard.adjacent(
            queue, queue[from].id, from, true, true, setOf(queue[from].id), wrap = state.repeatList,
        ) ?: return false
        // A copy that is listed but does not play would otherwise send playback round the list.
        settleFailureRun()
        if (consecutiveFailureSkips >= MAX_CONSECUTIVE_FAILURE_SKIPS) {
            consecutiveFailureSkips = 0
            return false
        }
        consecutiveFailureSkips += 1
        Log.i(TAG, "Offline mode: ${queue[from].title} has no copy on the phone; playing ${next.song.title}")
        if (notices.isAppForeground()) {
            com.music.spotui.update.AppNotice.show(com.music.spotui.stream.Lang.t("Not saved for offline"))
        }
        state.updateSongState(
            next.song.coverUri,
            next.song.title,
            next.song.singer,
            true,
            next.song.id,
            next.index,
            next.song.album,
        )
        advancingPastFailure = true
        try {
            playSong(next.song.url, appContext)
        } finally {
            advancingPastFailure = false
        }
        return true
    }

    /**
     * Moves the queue to the next playable row after a request that could not start, and plays
     * it. A row is passed over when it is blank, unavailable or has already failed during this run,
     * when the "Skip unavailable tracks" switch is on. Returns false when there is no queue entry
     * for [failedQuery] or when no such row is left, so the caller stops. The song counts as one that
     * cannot be played unless [marks] is false.
     *
     * After the last row the list ends as after a song that played to its end (see [ListEnd]), unless
     * Repeat list is on. A last song that the listener chose, or that only waits for a server, stays.
     */
    private fun skipPastFailure(appContext: Context, failedQuery: String, marks: Boolean = true): Boolean {
        val skip = PlaybackTransitionGuard.refresh(appContext)
        val state = boundState ?: return false
        val queue = state.queue.value
        val failed = queue.firstOrNull { it.url == failedQuery } ?: return false
        if (marks) {
            failedQueueIds.add(failed.id)
            PlaybackTransitionGuard.noteFailed(failed.id)
        }
        val selection = PlaybackTransitionGuard.afterFailure(queue, failed.id, state.songIndex.value, failedQueueIds, skip)
            ?: return false
        if (selection.song.id in failedQueueIds) return false
        settleFailureRun()
        if (consecutiveFailureSkips >= MAX_CONSECUTIVE_FAILURE_SKIPS) {
            val msg = "Stopping after ${consecutiveFailureSkips + 1} songs in a row could not start; " +
                "not skipping further (last: $failedQuery)"
            Log.w(TAG, msg)
            PlaybackStart.recordDiagnostic(appContext, msg)
            consecutiveFailureSkips = 0
            return false
        }
        val listEnds = !state.repeatList && selection.index <= state.rowOf(failedQuery)
        if (listEnds && (!marks || listenerChosenRequest == failedQuery)) return false
        consecutiveFailureSkips += 1
        if (listEnds) {
            Log.i(TAG, "The last song of the list could not start; the list ends")
            cancelNetworkRecovery()
            state.updatePreparingState(false)
            return ListEnd.reachedEnd(state, appContext, automatic = true)
        }
        Log.i(TAG, "Skipping a request that could not start; moving to the next playable row")
        state.updateSongState(
            selection.song.coverUri,
            selection.song.title,
            selection.song.singer,
            true,
            selection.song.id,
            selection.index,
            selection.song.album,
        )
        advancingPastFailure = true
        try {
            playSong(selection.song.url, appContext)
        } finally {
            advancingPastFailure = false
        }
        return true
    }

    fun buildMediaItem(streamUrl: String, mimeType: String?, identity: NativePlaybackIdentity? = null): MediaItem {
        val trimmedCover = metaCover.trim()
        val artworkUri = when {
            trimmedCover.isEmpty() -> null
            trimmedCover.startsWith("/") -> Uri.Builder().scheme("file").authority("").path(trimmedCover).build()
            else -> Uri.parse(trimmedCover)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(metaTitle)
            .setArtist(metaArtist)
            .apply {
                if (metaAlbum.isNotBlank()) setAlbumTitle(metaAlbum)
                if (artworkUri != null) setArtworkUri(artworkUri)
            }
            .build()
        return MediaItem.Builder()
            .setUri(streamUrl)
            .setMediaId(identity?.token?.toString() ?: "")
            .apply {
                if (mimeType != null) setMimeType(mimeType)
            }
            .setMediaMetadata(metadata)
            .build()
    }

    /** The player that plays the current song on this phone, for Stats for nerds; null when none is built. */
    fun activeExoPlayer(): ExoPlayer? = player

    /** The player that fades in during a transition between two songs; null outside of one. */
    fun standbyExoPlayer(): ExoPlayer? = secondaryPlayer

    /** The transition processor and the visualizer of the current song and of the one that fades in. */
    fun activeFilter(): CrossfadeFilterAudioProcessor? = currentPlayerFilter
    fun standbyFilter(): CrossfadeFilterAudioProcessor? = secondaryPlayerFilter
    fun activeVisualizer(): BeatVisualizerAudioProcessor? = currentPlayerVisualizer
    fun standbyVisualizer(): BeatVisualizerAudioProcessor? = secondaryPlayerVisualizer

    /** Marks [standby] as the player that fades in: from here on a blend between two songs runs. */
    fun beginBlend(standby: NativePlayerBundle) {
        isCrossfading = true
        secondaryPlayer = standby.player
        secondaryPlayerFilter = standby.filter
        secondaryPlayerVisualizer = standby.visualizer
    }

    /** Records that [target] plays the song [songId], requested as [query], and returns that identity. */
    fun identify(target: ExoPlayer, query: String, songId: Int): NativePlaybackIdentity =
        newNativePlaybackIdentity(query, songId).also { nativeIdentityByPlayer[target] = it }

    /**
     * Drops the song recorded for [target], before that player is released. A blend into it that failed
     * to start ends too; as long as one counts as running, the end of the current song starts nothing.
     */
    fun forgetIdentity(target: ExoPlayer) {
        nativeIdentityByPlayer.remove(target)
        if (target === secondaryPlayer) cancelCrossfade()
    }

    /** [StreamAddresses.resolve] for a preparation thread; throws when nothing resolves within 12 seconds. */
    fun resolveStreamUrlBlocking(query: String, context: Context): String =
        BlockingCalls.await(12_000L) { addresses.resolve(query, context) }

    /**
     * Whether the active output holds the song [songId]: the item of the Spotify page while it
     * owns playback, otherwise the item of this phone's own player. Null before a player exists.
     */
    fun outputHoldsSong(songId: Int): Boolean? {
        val song = songForQuery(currentRequest)
        if (webPlaybackActive()) {
            val observed = SpotifyWebPlayer.currentItemId
            if (!SPOTIFY_ID.matches(observed)) return false
            return if (song == null) observed.hashCode() == songId else observed == song.spotifyTrackId
        }
        val identity = nativeIdentityByPlayer[player ?: return null] ?: return song?.id == songId
        return identity.query == currentRequest && identity.songId == songId
    }

    fun webPlaybackActive(): Boolean {
        if (ProtectedOwnership.nativeOwns()) return false
        return SpotifyWebPlayer.ownsPlayback || SpotifyWebPlayer.isAudible
    }

    private fun buildAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    /** Chooses for each player between the audio chip and decoded sound. */
    private val offload = PlayerOffload(scope)

    private fun isLocalUriString(pathOrUrl: String?): Boolean {
        if (pathOrUrl.isNullOrBlank()) return false
        return pathOrUrl.startsWith("/") ||
            pathOrUrl.startsWith("file://") ||
            pathOrUrl.startsWith("content://")
    }

    /** Records whether [target] reads from local storage/cache and updates its wake lock mode. */
    @JvmStatic
    fun markPlayerLocality(target: ExoPlayer?, isLocal: Boolean) = offload.markLocality(target, isLocal)

    /** Whether a player has the saved file at [path] open, so that it must not be written over. Any thread. */
    @JvmStatic
    fun isReadingFile(path: String): Boolean = offload.isReadingFile(path)

    /** Decides about the audio chip again after sound settings, DJ mode or the visible screen changed. */
    @JvmStatic
    fun refreshAudioOffload() = offload.refresh()

    /** Decides whether [target] may play through the audio chip (see [PlayerOffload.applyTo]). */
    @JvmStatic
    fun applyAudioOffloadForPlayer(context: Context, target: ExoPlayer?) =
        offload.applyTo(context, target, promoting = false)

    /** Moves the active player to decoded sound before a seek (see [PlayerOffload.holdForSeek]). */
    @JvmStatic
    fun holdOffloadForSeek() = offload.holdForSeek()

    /** Continues the current song with decoded audio after [OffloadCheck] found it silent. Main thread. */
    internal fun replaceSilentOffload() = offload.replaceSilent()

    /** Lets the audio chip sleep while a song is paused (see [PlayerOffload.renewPaused]). */
    internal fun renewPausedOffload() = offload.renewPaused()

    /** Ends the decoded-audio hold of [target] when a new track starts on it or it is released. */
    @JvmStatic
    fun releaseDecodedHold(target: ExoPlayer?) = offload.releaseHold(target)

    /** Chooses for a standby that is about to take over at a track boundary (see [PlayerOffload.prepareBoundary]). */
    @JvmStatic
    fun prepareBoundaryOffload(context: Context, target: ExoPlayer?) =
        offload.prepareBoundary(context, target)

    @Volatile
    private var playAlongsideWatched = false

    /**
     * Registers once for changes to the "Play alongside other audio" setting and applies a change
     * to the active player on its own thread, so the setting takes effect without a restart.
     */
    private fun watchPlayAlongside() {
        if (playAlongsideWatched) return
        playAlongsideWatched = true
        PlayAlongside.addListener(Runnable { applyPlayAlongside() })
    }

    /** Re-applies audio focus handling to the active player after the setting changed. */
    @JvmStatic
    fun applyPlayAlongside() {
        val target = player ?: return
        val apply = Runnable {
            runCatching { target.setAudioAttributes(target.audioAttributes, PlayAlongside.focus(true)) }
        }
        val looper = target.applicationLooper
        if (looper == Looper.myLooper()) apply.run() else Handler(looper).post(apply)
    }

    fun createPlayerWithFilter(context: Context, handleAudioFocus: Boolean): NativePlayerBundle {
        val crossfadeFilter = CrossfadeFilterAudioProcessor { offload.isCrossfadeDjActiveOrConfigured() }
        val beatVisualizer = BeatVisualizerAudioProcessor(1f)
        val outputDelay = OutputDelay()
        val trackSelector = DefaultTrackSelector(context)
        val renderers = PlaybackRenderers(context, trackSelector, crossfadeFilter, beatVisualizer, outputDelay)
        ProtectedCodec.configure(renderers)
        val directScoped = PlaybackStart.isDirectCodecScoped()
        val builder = ExoPlayer.Builder(context).setTrackSelector(trackSelector)
        ResourceMedia.buffers(builder, outputDelay)
        ProtectedBuffering.configure(builder)
        val upstreamFactory = cacheDataSourceFactory(context)
        val wrapped = ProviderBridge.current().wrapMediaSource(upstreamFactory) ?: upstreamFactory
        val mediaSourceFactory = DefaultMediaSourceFactory(com.music.spotui.cache.SavedFileDataSource.Factory(context, wrapped))
        builder.setMediaSourceFactory(mediaSourceFactory)
        builder.setRenderersFactory(renderers)
        // Audio focus follows the "Play alongside other audio" setting; pausing when headphones
        // are unplugged stays on for the active player either way.
        builder.setAudioAttributes(buildAudioAttributes(), PlayAlongside.focus(handleAudioFocus))
        builder.setHandleAudioBecomingNoisy(handleAudioFocus)
        watchPlayAlongside()
        // Standby players hold no wake lock until promoted; active players default to local wake
        // mode and upgrade to network wake mode only while streaming uncached remote media.
        builder.setWakeMode(
            AudioOffloadPolicy.recommendedWakeMode(isActivePlayer = handleAudioFocus, isLocalSource = true, isLoading = false),
        )
        val built = builder.build()
        offload.created(built, directScoped)
        built.addAudioOffloadListener(object : ExoPlayer.AudioOffloadListener {
            override fun onOffloadedPlayback(isOffloadedPlayback: Boolean) {
                Log.i("SpotishitAudio", "audio offload active=$isOffloadedPlayback player=${System.identityHashCode(built)}")
            }

            override fun onSleepingForOffloadChanged(isSleepingForOffload: Boolean) {
                Log.d("SpotishitAudio", "audio offload sleeping=$isSleepingForOffload player=${System.identityHashCode(built)}")
            }
        })
        SoundFx.attach(built)
        if (handleAudioFocus) songForQuery(currentRequest)?.let { SoundFx.prepareTrack(context, built, it) }
        applyAudioOffloadForPlayer(context, built)
        com.music.spotui.nerd.NerdStats.attach(built)
        com.music.spotui.lossless.LosslessCheck.attach(context, built)
        built.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onDrmSessionManagerError(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                error: Exception,
            ) {
                if (player !== built || (!ProtectedSpotify.owns() && !PlaybackStart.isHttpRateLimited())) return
                val response = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull { it.responseCode == 429 } ?: return
                val retryAfterSec = response.headerFields.entries
                    .firstOrNull { it.key.equals("Retry-After", ignoreCase = true) }
                    ?.value?.firstOrNull()?.trim()?.toLongOrNull()
                val retryAfterMs = if (retryAfterSec != null && retryAfterSec in 1L..86_400L) {
                    retryAfterSec * 1_000L
                } else {
                    0L
                }
                PlaybackStart.noteHttp429Observed(context, currentRequest, retryAfterMs)
            }
        })
        built.addListener(NativeEndListener(built))
        return NativePlayerBundle(built, crossfadeFilter, beatVisualizer)
    }

    /**
     * Reports playing changes and the end of a track for one player built by
     * [createPlayerWithFilter]. The listener acts only while [owner] is the current player, so
     * a player that the Direct route builds for its own attempts reports its end the same way
     * as the primary player.
     */
    private class NativeEndListener(private val owner: ExoPlayer) : Player.Listener {
        private var stallWatch: Job? = null
        private var playsWhenReady = owner.playWhenReady

        private fun watchRebuffer() {
            if (stallWatch?.isActive == true || awaitingStart) return
            val context = appCtx ?: return
            val identity = nativeIdentityByPlayer[owner] ?: return
            val uri = owner.currentMediaItem?.localConfiguration?.uri ?: return
            if (uri.scheme !in listOf("http", "https") && pluginStreamQuery != identity.query) return
            if (phoneLanStreamQuery == identity.query) return
            val token = currentRequestToken
            stallWatch = scope.launch(Dispatchers.Main) {
                val started = SystemClock.elapsedRealtime()
                val growth = BufferGrowth(started)
                growth.sinceGrowth(started, owner.bufferedPosition)
                val key = activePluginCacheKey
                if (key != null && withContext(Dispatchers.IO) {
                        com.music.spotui.cache.PlaybackCache.isFullyCached(context, key)
                    }
                ) return@launch
                delay(1_500L)
                val network = NetworkNoticeStore.state
                val lostInternet = network.value.offline ||
                    withTimeoutOrNull(3_500L) { network.first { it.offline } } != null
                if (!lostInternet) {
                    if (!isStillBuffering(identity, token)) return@launch
                    noteSlowSource(context, identity.query, SystemClock.elapsedRealtime() - started)
                    NetworkNotice.recordSlowFirstBytes("playback-buffer", SystemClock.elapsedRealtime() - started)
                    // A slow stream that still brings audio is waited for; opening it again would lose that audio.
                    while (isStillBuffering(identity, token)) {
                        val now = SystemClock.elapsedRealtime()
                        if (BufferGrowth.rebufferFailed(now - started, growth.sinceGrowth(now, owner.bufferedPosition))) break
                        if (withTimeoutOrNull(500L) { network.first { it.offline } } != null) break
                    }
                }
                if (isStillBuffering(identity, token)) {
                    failTerminally(context, identity.query, allowQueueAdvance = false, networkFailure = true)
                }
            }
        }

        /** Notes that the source of [query] kept its song waiting for [ms] ([DriveSongs]). */
        private fun noteSlowSource(context: Context, query: String, ms: Long) {
            val song = songForQuery(query) ?: return
            val provider = servingProviderId(query) ?: return
            com.music.spotui.drive.DriveSongs.waited(context, song.spotifyTrackId, provider, ms)
        }

        private fun isStillBuffering(identity: NativePlaybackIdentity, token: Long): Boolean =
            player === owner && nativeIdentityByPlayer[owner] === identity &&
                isCurrentPlaybackRequest(identity.query, token) && owner.playWhenReady &&
                owner.playbackState == Player.STATE_BUFFERING

        /**
         * Chooses hardware offload for the item the player just received, before its audio starts.
         * The choice made for the item before would otherwise stay until a later event, and
         * changing it then resets the audio output in the middle of the song.
         */
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem != null) appCtx?.let { applyAudioOffloadForPlayer(it, owner) }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // The player also reports a new reason for a pause that lasts: one that lost the sound
            // to another app is paused once more for the next song, which is not the listener's pause.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                refusedSound = java.lang.ref.WeakReference(owner)
            } else if (refusedSound?.get() === owner) {
                refusedSound = null
            }
            if (playWhenReady == playsWhenReady) return
            playsWhenReady = playWhenReady
            if (!playWhenReady) stallWatch?.cancel()
            if (player === owner && playWhenReady) selfPausePending = false
            if (player === owner && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                if (selfPausePending) {
                    // SongPlayer paused the player itself; any recovery it scheduled stays in place.
                    selfPausePending = false
                    return
                }
                userPausedRequestToken = currentRequestToken
                cancelNetworkRecovery()
                reassertJob?.cancel()
                awaitingStart = false
                startWatchdog?.cancel()
            } else if (player === owner && playWhenReady && owner.playbackState == Player.STATE_BUFFERING) {
                nativeBuffering = true
                boundState?.updatePreparingState(true)
                watchRebuffer()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isCrossfadeActive() || player !== owner) return
            // The current song plays from its loaded position, so its start target is no longer
            // needed; a later start of the same song begins at 0.
            if (isPlaying && !ProtectedSpotify.hasPendingSeek() && holdsCurrentRequest()) {
                restorePoint.clearStart(currentRequest)
            }
            // An episode copy that plays counts as started; a later start uses it again.
            if (isPlaying && episodeCopyAttempt?.first == currentRequest) episodeCopyAttempt = null
            if (isPlaying) offerNextAgain()
            if (isPlaying) nativePlayingChanged?.invoke(true) else showStopped()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player !== owner) return
            if (NetworkTimingDataSourceFactory.isTimeoutFailure(error) ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            ) {
                NetworkNotice.recordTimeout("exoplayer")
            }
            if (handleMusicVideoError(owner, error)) return
            if (handleOwnFileError(owner, error)) return
            if (heldForOtherSound(owner)) return
            val lanToken = phoneLanStreamToken
            val lanQuery = phoneLanStreamQuery?.takeIf { lanToken == currentRequestToken }
            if (lanQuery != null) {
                phoneLanStreamQuery = null
                if (!isCurrentPlaybackRequest(lanQuery, lanToken)) return
                val appContext = appCtx ?: return
                // Only network failures mean the phone is gone; a stream the TV cannot decode does not.
                if (error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT) {
                    com.music.spotui.tvsync.PhoneDownloadCatalog.markPhoneUnreachable()
                }
                // The TV's own source continues from where the phone's stream stopped.
                phoneStreamFailedQuery = lanQuery
                val reached = runCatching { owner.currentPosition }.getOrDefault(0L)
                if (reached > 1_500L) setRestorePoint(lanQuery, reached)
                Log.w(TAG, "paired phone stream failed (${error.errorCodeName}) at $reached ms; falling back to TV providers")
                val song = songForQuery(lanQuery)
                if (song != null && PluginRoutes.streamRouted(lanQuery)) {
                    playThroughPluginChain(appContext, lanQuery, song, lanToken, PluginRoutes.pinFor(appContext, song))
                } else {
                    retryWithConfiguredFallback(lanQuery, appContext, lanToken)
                }
                return
            }
            val token = pluginStreamToken
            val query = pluginStreamQuery?.takeIf { token == currentRequestToken }
                ?: return handleResolvedStreamError(owner, error)
            pluginStreamQuery = null
            if (!isCurrentPlaybackRequest(query, token)) return
            val appContext = appCtx ?: return
            val song = songForQuery(query) ?: return
            val providerId = pluginServingProvider[query] ?: return
            // Always preserve playback position so recovery or fallback resumes seamlessly instead of restarting.
            val reached = runCatching { owner.currentPosition }.getOrDefault(0L)
            if (reached > 1_500L) setRestorePoint(query, reached)
            // A provider that has no stream for the rest of the song, or a stream that cannot
            // continue at the requested byte, is a failure of that source, not of the connection.
            val sourceFailure = PlaybackRecoveryPolicy.isSourceStreamFailure(error)
            val networkErr = !sourceFailure && PlaybackRecoveryPolicy.isNetworkPlaybackException(error)
            val poorOrOffline = NetworkNotice.isPoorOrOffline(appContext)
            // An extension's stream that is read once, front to back, keeps only its latest part. A
            // seek to before that part is served by a new stream from the same provider, which has
            // not failed. When the new stream cannot reach the position either, it has.
            val rewind = PlaybackRecoveryPolicy.isRewindPastStream(error.errorCode) &&
                pluginStreamRewound != (query to providerId) && !NetworkNotice.isOffline(appContext)
            if (!rewind && (networkErr || sourceFailure || NetworkNotice.isOffline(appContext)) && poorOrOffline) {
                // On a poor or missing connection every source would stall the same way, so the
                // song waits for the connection and resumes at the same moment.
                lastFailureWasNetwork = true
                Log.w(
                    TAG,
                    "plugin stream from $providerId stalled on poor network (${error.errorCodeName}) at $reached ms; holding to resume",
                )
                failTerminally(appContext, query, allowQueueAdvance = false, networkFailure = true)
                return
            }
            val playedKey = activePluginCacheKey
            playedKey?.let { key ->
                extensionStreams.forgetAddresses(key)
                setActiveCacheKey(null)
                if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) {
                    extensionStreams.removeWrongCopy(appContext, key)
                }
            }
            if (rewind) {
                pluginStreamRewound = query to providerId
                Log.i(TAG, "plugin stream from $providerId does not reach back to $reached ms; opening it again from there")
                playThroughPluginChain(appContext, query, song, token, PluginRoutes.pinFor(appContext, song))
                return
            }
            // A transfer cut on a working connection, or an address the server no longer accepts
            // (it ended, or it was kept from another network), is opened once more at the same
            // moment; a second cut, or any other failure, moves the song to the next source. For a
            // refused address the source is told to ask for a new one instead of the one it keeps.
            val refused = PlaybackRecoveryPolicy.isRefusedAddress(error)
            if ((networkErr || refused) && pluginStreamReopened != (query to providerId)) {
                pluginStreamReopened = query to providerId
                Log.w(TAG, "plugin stream from $providerId was interrupted (${error.errorCodeName}) at $reached ms; opening it again")
                playThroughPluginChain(
                    appContext, query, song, token, PluginRoutes.pinFor(appContext, song),
                    renewFrom = providerId.takeIf { refused },
                )
                return
            }
            if (networkErr || PlaybackRecoveryPolicy.isServerFailure(error)) serverFailedFor = query
            Log.w(TAG, "plugin stream from $providerId failed (${error.errorCodeName}) at $reached ms; trying the next provider")
            leaveStream(appContext, query, providerId, playedKey)
            val chosen = (PluginRoutes.pinFor(appContext, song) as? PluginRoutes.Pin.Host)?.providerId
            if (chosen == providerId) pinGaveWay = query to providerId
            playThroughPluginChain(appContext, query, song, token, PluginRoutes.pinFor(appContext, song))
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state != Player.STATE_BUFFERING) stallWatch?.cancel()
            if (player === owner) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        if (owner.playWhenReady && userPausedRequestToken != currentRequestToken) {
                            nativeBuffering = true
                            boundState?.updatePreparingState(true)
                            watchRebuffer()
                        }
                    }
                    Player.STATE_READY -> {
                        nativeBuffering = false
                        pluginStreamRewound = null
                        if (!awaitingStart && !networkRecoveryActive) boundState?.updatePreparingState(false)
                        updateKnownDuration(owner)
                        verifyPluginStreamLength(owner)
                        ResumePoint.playerReady()
                    }
                    Player.STATE_ENDED, Player.STATE_IDLE -> {
                        nativeBuffering = false
                        if (!awaitingStart && !networkRecoveryActive && rateLimitRetryJob?.isActive != true) {
                            boundState?.updatePreparingState(false)
                        }
                    }
                }
            }
            if (player === owner && state == Player.STATE_ENDED && !holdingFailedTrack && recoverTruncatedPluginStream(owner)) return
            if (isCrossfadeActive() || player !== owner || state != Player.STATE_ENDED || holdingFailedTrack) return
            if (owner.mediaItemCount == 0) return
            val identity = nativeIdentityByPlayer[owner] ?: return
            if (identity.query != currentRequest) return
            PlaybackStart.onDirectTrackEnded(appCtx, identity.query, owner)
            nativePlaybackEnded?.invoke(identity)
        }
    }

    class NativePlayerBundle(
        val player: ExoPlayer,
        val filter: CrossfadeFilterAudioProcessor,
        val visualizer: BeatVisualizerAudioProcessor,
    )

    fun ensurePlayer(context: Context) {
        appCtx = context.applicationContext
        if (player != null) return
        ProtectedStartup.install(context)
        val bundle = createPlayerWithFilter(context, true)
        player = bundle.player
        CrossfadeStart.watch()
        currentPlayerFilter = bundle.filter
        currentPlayerVisualizer = bundle.visualizer
        val p = bundle.player
        playerCreated?.invoke(p)
    }

    val exoPlayer: ExoPlayer?
        get() = player

    fun ensureCreated(context: Context) {
        val appContext = context.applicationContext
        ensurePlayer(appContext)
        if (ProtectedSpotify.hasPendingSeek()) {
            // A Direct attempt limits a seek to the track length, which is 0 until it is known, so
            // a target requested earlier (the restore point, or a seek while the song started) is
            // sent again unchanged now that the attempt knows the length. It is sent only when it
            // differs from the attempt's own target, and once per request and target: every seek
            // sent makes the attempt prepare again, which calls this method again.
            val query = currentRequest
            val target = if (restorePoint.hasStartTarget(query)) restorePoint.startTarget(query) else -1L
            val resend = currentRequestToken to target
            if (target >= 0L && target != ProtectedSpotify.pendingSeekPosition() && resentStartSeek != resend) {
                resentStartSeek = resend
                seekTo(target)
            }
        }
        val active = webPlaybackActive()
        if (!active) {
            player?.pause()
        }
    }

    /**
     * The shared playback cache. Its size limit and eviction order come from
     * [com.music.spotui.cache.PlaybackCache] (Settings > Data and storage > Playback cache).
     */
    private fun mediaCache(context: Context): androidx.media3.datasource.cache.Cache = com.music.spotui.cache.PlaybackCache.cache(context)

    // The last request whose stream from the paired phone failed; its retry uses the TV's sources.
    @Volatile
    private var phoneStreamFailedQuery: String? = null

    /**
     * True when the TV's playback cache already holds the start of a stream of [song] from the
     * first stream source in the user's order, so playing it locally is as fast as asking the
     * paired phone and gives the same source. Copies from sources further down the order (for
     * example YouTube when NoteBurner comes first) do not count; the phone is asked instead.
     */
    private fun tvHoldsCachedStream(context: Context, song: SongsModel): Boolean {
        val id = song.spotifyTrackId.trim()
        if (id.isEmpty()) return false
        val first = PluginRoutes.sourceRows(context).firstOrNull { it.providerId != ProviderDefaults.DIRECT_ID }?.providerId
            ?: return false
        return runCatching {
            val cache = mediaCache(context)
            cache.keys.any { key ->
                key.startsWith("extension|$first|") && key.contains(id) &&
                    cache.getCachedLength(key, 0L, Long.MAX_VALUE) >= 256L * 1024L
            }
        }.getOrDefault(false)
    }

    private fun cacheDataSourceFactory(context: Context): CacheDataSource.Factory {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(STREAM_USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
        val trackedFactory = NetworkTimingDataSourceFactory(httpFactory, "stream")
        val cache = mediaCache(context)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(context, trackedFactory))
            .setCacheWriteDataSinkFactory(com.music.spotui.cache.PlaybackCache.sinkFactory(cache))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    internal fun webSelection(): Triple<Long, Int, Int> {
        val state = boundState
        return Triple(currentRequestToken, state?.songIndex?.value ?: -1, state?.songId?.value ?: -1)
    }

    fun occurrence(queue: List<SongsModel>, id: Int): Int {
        val row = boundState?.songIndex?.value ?: -1
        if (queue.getOrNull(row)?.id == id) return row
        val first = queue.indexOfFirst { it.id == id }
        return if (first >= 0 && queue.indexOfLast { it.id == id } == first) first else -1
    }

    /**
     * Intentionally empty. Visualizer capture now stops with its observers; the function stays
     * because `ProtectedSpotify` still invokes it by name.
     */
    private fun stopVisualizerCaptureIfIdle(@Suppress("UNUSED_PARAMETER") appContext: Context) = Unit

    /** The downloads that screens and the playlist download start. */
    private val downloads = SongDownloads(scope, lengthOf = { query ->
        player?.let { updateKnownDuration(it) }
        songByQuery[query]?.durationMs ?: 0
    })

    var onDownloadsChanged: (() -> Unit)?
        get() = downloads.onChanged
        internal set(value) { downloads.onChanged = value }

    fun downloadProgress(query: String): Int = downloads.progress(query)

    internal fun updateDownloadProgress(query: String, bytesWritten: Long, totalBytes: Long) =
        downloads.updateProgress(query, bytesWritten, totalBytes)

    /** Takes in what the download of [query] does now (see [SongDownloads.step]). */
    internal fun downloadStep(query: String, step: com.music.spotui.plugin.host.dispatch.DownloadStep) = downloads.step(query, step)

    fun isDownloading(query: String): Boolean = downloads.isDownloading(query)

    /** Whether a download of [query] runs or waits, so a second request would be refused. Main thread only. */
    fun isDownloadPending(query: String): Boolean = downloads.isPending(query)

    /** Whether [query] was asked for by itself and not as one of a playlist or album. */
    internal fun downloadsAlone(query: String): Boolean = downloads.isAlone(query)

    /** The short reason a row failed, or null when its last request did not fail. */
    fun downloadFailure(query: String): String? = downloads.failure(query)

    fun downloadingSnapshot(): List<Pair<SongsModel, Int>> = downloads.snapshot()

    /** The progress [downloadingSnapshot] gives an episode whose download waits for a connection. */
    const val WAITING = -1

    /** Ends the row of [query], whose download the listener called off, without a result. */
    internal fun downloadCalledOff(query: String) = downloads.calledOff(query)

    /** Why the last download failed; the source that failed sets it. */
    var lastDownloadError: String?
        get() = downloads.lastError
        set(value) { downloads.lastError = value }

    private fun maybePrepareNextRouteForLocalPlayback() {
        val state = boundState ?: return
        val appContext = appCtx ?: return
        if (PluginRoutes.streamRouted() && !webPlaybackActive()) return
        if (!isAutoDownloadAfterPlayEnabled(appContext)) return
        if (!isSpotifyPlaybackCacheEnabled(appContext)) return
        val queue = state.queue.value
        if (queue.size < 2) return
        val index = state.songIndex.value
        if (index !in queue.indices) return
        val next = queue.getOrNull(index + 1) ?: return
        val trackId = next.spotifyTrackId
        if (!trackId.matches(Regex("[A-Za-z0-9]{22}"))) return
        val ready = SpotifyWebPlayer.prepareNext("track", trackId, false)
        if (ready) {
            Log.d(TAG, "route prefetch: queued next '${next.title}' without starting media")
        }
    }

    /** Offers the next song again after the app was left paused, which ended its preparation. */
    private fun offerNextAgain() {
        if (!com.music.spotui.stream.ProviderBridge.current().nextOfferEnded()) return
        val context = appCtx ?: return
        val state = boundState ?: return
        PlaybackStart.next(context, state.queue.value, state.songId.value, true)
    }

    fun autoCacheNextTrack(context: Context, queue: List<SongsModel>, currentSongId: Int) {
        // Shipped behaviour: warm the start of the next queued tracks (Direct and the other
        // native sources) so they begin playing immediately, before the optional download. The
        // caller runs this once the Spotify web player plays the current song.
        PlaybackStart.next(context, queue, currentSongId, true)
        if (!isAutoDownloadAfterPlayEnabled(context) || DataMode.saverNow(context)) return
        val index = occurrence(queue, currentSongId).takeIf { it >= 0 } ?: return
        val next = queue.getOrNull(index + 1) ?: return
        if (!isDownloaded(context, next) && !EpisodeDownloads.isEpisode(next.url)) {
            downloadSong(next, context, false) { }
        }
    }

    fun autoDownloadAfterPlayback(song: SongsModel, appContext: Context, onComplete: (Boolean) -> Unit = {}) {
        val ctx = appContext.applicationContext
        // The setting saves songs; an episode is downloaded only when the listener asks for it.
        val enabled = isAutoDownloadAfterPlayEnabled(ctx) && !EpisodeDownloads.isEpisode(song.url)
        val downloaded = isDownloaded(ctx, song)
        Log.d(TAG, "autoDownloadAfterPlayback id=${song.id} '${song.title}' enabled=$enabled downloaded=$downloaded")
        if (!enabled || downloaded || DataMode.saverNow(ctx)) {
            android.os.Handler(android.os.Looper.getMainLooper()).post { onComplete(downloaded) }
            return
        }
        downloadSong(song, ctx, false, onComplete)
    }

    /** Downloads one song and reports the result once, on the main thread (see [SongDownloads.start]). */
    fun downloadSong(song: SongsModel, context: Context, showFailureToast: Boolean = true, onComplete: (Boolean) -> Unit) {
        val app = context.applicationContext
        val notified = java.util.concurrent.atomic.AtomicBoolean()
        fun notifyOnce(ok: Boolean) {
            if (notified.compareAndSet(false, true)) onComplete(ok)
        }
        scope.launch(Dispatchers.Main.immediate) {
            downloads.start(song, app) { saved ->
                if (!saved && showFailureToast && downloads.failure(song.url) != null) {
                    android.widget.Toast.makeText(app, downloads.failure(song.url), android.widget.Toast.LENGTH_SHORT).show()
                }
                notifyOnce(saved)
            }
        }.invokeOnCompletion { cause ->
            if (cause != null) android.os.Handler(android.os.Looper.getMainLooper()).post { notifyOnce(false) }
        }
    }

    /** Waits for the [result] of the download of [query] (see [SongDownloads.await]). */
    internal suspend fun awaitDownload(query: String, result: Deferred<Boolean>): Boolean = downloads.await(query, result)

    /** Asks for a lossless copy of a song saved in a lossy format (see [SongDownloads.upgrade]). */
    fun upgradeSong(song: SongsModel, context: Context, onComplete: (Boolean, String?) -> Unit) =
        downloads.upgrade(song, context, onComplete)

    /** Queues a playlist or album and keeps a small number of downloads moving independently. */
    fun downloadBatch(songs: List<*>, context: Context) = downloads.startAll(songs, context)

    /** Stops the downloads of the songs with addresses [urls], waiting ones included. Main thread only. */
    fun cancelDownloads(urls: Collection<String>) = downloads.cancel(urls)

    fun prefetch(query: String, context: Context) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val resolved = addresses.resolve(query, context, false)
                addresses.cacheIntro(resolved, context)
            }
        }
    }

    /**
     * Registers [songs] in [songByQuery] and warms the opening seconds of the first [count]
     * tracks through [PlaybackStart.visible]. Passing [SongsModel] instances avoids null
     * lookups when a screen loads a list before any track in it has been queued.
     */
    fun prefetchSongs(songs: List<SongsModel>, context: Context, count: Int = 10, contextId: String? = null) {
        if (songs.isEmpty()) return
        registerScreenList(songs)
        if (contextId != null) {
            PredictiveCache.onContextOpened(context, contextId, songs)
        } else {
            PredictiveCache.onVisible(context, songs.take(count.coerceAtLeast(1)))
        }
        PlaybackStart.visible(songs, context, count)
    }

    // ---- Position watch + route prefetch ----

    private val positionState = MutableSharedFlow<Long>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        .apply { tryEmit(0L) }

    /**
     * Emits when a player takes over and after each seek, also when the position is the same as
     * the last time. Seek bars read the position again on each value.
     */
    val positionMs: SharedFlow<Long> = positionState.asSharedFlow()

    /**
     * The playback query and position to resume from after a restart, or null when no local
     * player holds the current request (web playback, a track that has not loaded yet). The
     * query is checked against the loaded item, so the outgoing track's position is never
     * reported for the track that replaces it. Main thread.
     */
    @JvmStatic
    fun resumePoint(): Pair<String, Long>? {
        val p = player ?: return null
        if (SpotifyWebPlayer.ownsPlayback) return null
        val query = currentRequest.takeIf { it.isNotBlank() } ?: return null
        if (nativeIdentityByPlayer[p]?.query != query) return null
        return query to playablePosition()
    }

    /** Why [resumePoint] has no position right now, for the diagnostic log. Main thread. */
    @JvmStatic
    fun resumePointMissReason(): String {
        val p = player ?: return "no player"
        if (SpotifyWebPlayer.ownsPlayback) return "web playback is active"
        if (currentRequest.isBlank()) return "no current track"
        val loaded = nativeIdentityByPlayer[p]?.query ?: return "the player has no track loaded"
        return if (loaded != currentRequest) "the player holds another track" else "none"
    }

    private fun routePrefetchTick() {
        preparedNextRoute = nextRouteKey()
        maybePrepareNextRouteForLocalPlayback()
    }

    private val positionHandler = Handler(Looper.getMainLooper())

    // The current request, its row and the next row's track when the web route of the next row
    // was last prepared for local playback. Main thread.
    private var preparedNextRoute: String? = null

    private fun nextRouteKey(): String? {
        val state = boundState ?: return null
        val index = state.songIndex.value
        return "$currentRequest:$index:${state.queue.value.getOrNull(index + 1)?.spotifyTrackId.orEmpty()}"
    }

    /**
     * Prepares the web route of the next row again after the queue changed while the local
     * player plays the current song, once per distinct next row. Main thread.
     */
    private val nextRouteCheck = Runnable {
        // Only while the current song plays; a queue edit while paused prepares nothing.
        if (!holdsCurrentRequest() || player?.playWhenReady != true) return@Runnable
        val key = nextRouteKey() ?: return@Runnable
        if (key == preparedNextRoute) return@Runnable
        preparedNextRoute = key
        maybePrepareNextRouteForLocalPlayback()
    }

    /**
     * Runs once when a route takes over the player (a Direct attempt and a resumed parked
     * session call [startPositionWatch] by name): it publishes the position and prepares the web
     * route of the next song. It does not repeat and does not write the restore point; resume
     * positions are stored by [ResumePoint], and the restore point holds only explicit resume
     * intents, so a song started again does not resume at a sampled position.
     */
    private val positionRunnable = Runnable {
        routePrefetchTick()
        positionState.tryEmit(playablePosition())
    }

    private fun startPositionWatch() {
        positionHandler.removeCallbacks(positionRunnable)
        positionHandler.post(positionRunnable)
    }

    private fun stopPositionWatch() {
        positionHandler.removeCallbacks(positionRunnable)
        positionHandler.removeCallbacks(nextRouteCheck)
    }

    // ---- Crossfade ----

    /** Ends a blend that ran to its end: the song that faded in becomes the current one. */
    fun finalizeCrossfade() {
        val sec = secondaryPlayer
        val old = player
        if (sec == null || old == null) {
            // Player calls belong on the main thread; this runs at the end of the fade job.
            scope.launch(Dispatchers.Main.immediate) { cancelCrossfade() }
            return
        }
        scope.launch(Dispatchers.Main.immediate) {
            val outgoingQuery = nativeIdentityByPlayer[old]?.query ?: currentRequest
            // Without a blend both songs were reported when the next one was requested.
            if (nativeIdentityByPlayer[old]?.query == currentRequest) {
                runCatching { noteHeard(outgoingQuery, old.currentPosition, old.duration) }
                nativeIdentityByPlayer[sec]?.query?.let(::songForQuery)?.let(PredictiveCache::onBlendedIn)
                appCtx?.let(CopyPlays::songBegan)
            }
            val outgoingDirect = PlaybackStart.detachOutgoingDirectForCrossfade(
                old, outgoingQuery, currentPlayerFilter, currentPlayerVisualizer,
            )
            try {
                currentPlayerFilter?.enabled = false
                player = sec
                secondaryPlayer = null
                sec.volume = 1f
                if (userPausedRequestToken != currentRequestToken) {
                    sec.playWhenReady = true
                }
                CrossfadeStart.swapped()
                // The lossless check shows the result of the song this player plays.
                com.music.spotui.lossless.LosslessCheck.activePlayerChanged(sec)
                // Spotify Connect (and the play count page) follow the player that now plays.
                com.music.spotui.connect.ConnectManager.watchPlayer(sec)
                com.music.spotui.connect.ConnectManager.notifyPlaybackChanged()
            } catch (ignored: Exception) {
            }
            try {
                val appContext = appCtx ?: return@launch
                currentPlayerFilter = secondaryPlayerFilter
                currentPlayerVisualizer = secondaryPlayerVisualizer
                secondaryPlayerFilter = null
                secondaryPlayerVisualizer = null
                sec.setAudioAttributes(buildAudioAttributes(), PlayAlongside.focus(true))
                sec.setHandleAudioBecomingNoisy(true)
                markPlayerLocality(sec, offload.isLocal(sec))
                // A boundary handoff already chose offload before the standby started; evaluating
                // it again as a crossfade here would switch the playing song back to decoded audio.
                val boundary = offload.takeBoundary(sec)
                offload.applyTo(appContext, sec, promoting = boundary)
                val outgoingIdentity = nativeIdentityByPlayer.remove(old)
                val finishedQuery = outgoingIdentity?.query ?: outgoingQuery
                if (!PlaybackStart.finishOrParkCrossfadedDirect(appContext, outgoingDirect, finishedQuery)) {
                    PlaybackStart.DirectPcmTap.onTrackStopping(old, appContext, finishedQuery)
                    PlaybackStart.forgetPlayer(old)
                    releaseDecodedHold(old)
                    old.stop()
                    old.release()
                }
                if (!boundary) {
                    // The check above ran while the blend was still marked active, so it kept the
                    // incoming song decoded in software. Now that the outgoing player has stopped
                    // (or was parked without offload), the song is checked again as the only
                    // active player, which lets it use hardware offload for the rest of its length.
                    isCrossfading = false
                    offload.applyTo(appContext, sec, promoting = false)
                }
                val identity = nativeIdentityByPlayer[sec]
                if (identity != null) currentRequest = identity.query
                onPlayerSwapped?.invoke(sec)
            } catch (ignored: Exception) {
            } finally {
                isCrossfading = false
            }
            reportStateOfPromoted(sec)
        }
    }

    /**
     * Acts on the end or the failure of a song that [promoted] met while it was still fading in.
     * The player's listener passes over both until its song is the current one, and the queue
     * would stop there.
     */
    private fun reportStateOfPromoted(promoted: ExoPlayer) {
        if (player !== promoted) return
        val error = promoted.playerError
        if (error != null) {
            NativeEndListener(promoted).onPlayerError(error)
        } else if (promoted.playbackState == Player.STATE_ENDED) {
            NativeEndListener(promoted).onPlaybackStateChanged(Player.STATE_ENDED)
        }
    }

    /** Ends a blend early: the song that was fading out keeps playing and the other one is released. */
    fun cancelCrossfade() {
        val wasCrossfading = isCrossfading || secondaryPlayer != null
        crossfadeJob?.cancel()
        crossfadeJob = null
        secondaryPlayer?.let {
            nativeIdentityByPlayer.remove(it)
            PlaybackStart.forgetPlayer(it)
            it.stop()
            it.release()
        }
        secondaryPlayer = null
        secondaryPlayerFilter = null
        secondaryPlayerVisualizer = null
        offload.clearBoundary()
        if (wasCrossfading) {
            // The fade had lowered the outgoing player and, in DJ mode, low-passed it. That player
            // stays in use after a cancel (the next song is loaded into it), so its full volume,
            // open filter and visualizer gain are put back here.
            player?.let { PlayerVolume.exo(it, 1f) }
            currentPlayerFilter?.let {
                it.enabled = false
                it.cutoffFrequencyHz = 20000f
                it.clearEffects()
            }
            currentPlayerVisualizer?.setGain(1f)
        }
        isCrossfading = false
    }

    /**
     * Opens the current song's extension stream again at the moment it stopped when the player
     * reached the end of a stream that the extension ended early, for example a pipe whose writer
     * lost its connection without reporting an error. The end counts as early when it lies more
     * than 8 s before the length the stream itself declares, or, when the stream declares none,
     * more than 15 s before and under 80 % of the song's catalogue length. The first early end
     * opens the same source again; a second one moves the song to the next source. Returns true
     * when playback continues that way.
     */
    private fun recoverTruncatedPluginStream(player: ExoPlayer): Boolean {
        val token = pluginStreamToken
        val query = pluginStreamQuery?.takeIf { token == currentRequestToken } ?: return false
        if (!isCurrentPlaybackRequest(query, token)) return false
        if (player.currentMediaItem?.localConfiguration?.uri?.scheme == "file") return false
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val declaredMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val catalogueMs = (durationRegistry[query] ?: 0).toLong()
        val early = when {
            declaredMs != null -> declaredMs - positionMs > 8_000L
            catalogueMs > 0L -> catalogueMs - positionMs > 15_000L && positionMs < catalogueMs * 4 / 5
            else -> false
        }
        if (!early) return false
        val appContext = appCtx ?: return false
        val song = songForQuery(query) ?: return false
        val providerId = pluginServingProvider[query] ?: return false
        pluginStreamQuery = null
        if (positionMs > 1_500L) setRestorePoint(query, positionMs)
        val playedKey = activePluginCacheKey
        playedKey?.let { key ->
            extensionStreams.forgetAddresses(key)
            setActiveCacheKey(null)
        }
        val length = declaredMs ?: catalogueMs
        if (pluginStreamReopened != (query to providerId)) {
            pluginStreamReopened = query to providerId
            Log.w(TAG, "plugin stream from $providerId ended early at $positionMs of $length ms; opening it again")
        } else {
            Log.w(TAG, "plugin stream from $providerId ended early again at $positionMs of $length ms; trying the next provider")
            leaveStream(appContext, query, providerId, playedKey)
            val chosen = (PluginRoutes.pinFor(appContext, song) as? PluginRoutes.Pin.Host)?.providerId
            if (chosen == providerId) pinGaveWay = query to providerId
        }
        playThroughPluginChain(appContext, query, song, token, PluginRoutes.pinFor(appContext, song))
        return true
    }
}

/**
 * Prefers a complete Direct copy to a remote lookup while honoring explicit pins and ready
 * audio from providers ordered ahead of Direct.
 */
internal fun shouldUseDirectCacheAheadOfExtensions(
    pin: PluginRoutes.Pin,
    directExcluded: Boolean,
    preferredCacheReady: Boolean,
): Boolean {
    if (directExcluded) return false
    return when (pin) {
        is PluginRoutes.Pin.Host -> pin.providerId == ProviderDefaults.DIRECT_ID
        PluginRoutes.Pin.Unrouted -> false
        PluginRoutes.Pin.None -> !preferredCacheReady
    }
}
