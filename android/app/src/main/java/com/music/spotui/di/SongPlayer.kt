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

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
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
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.core.app.NotificationCompat
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioOffloadSupportProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.music.spotui.audio.AudioOffloadPolicy
import com.music.spotui.audio.PlayAlongside
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import java.util.ArrayList

import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.utils.YTPlayerUtils
import com.metrolist.spotify.Spotify
import com.music.spotui.audio.BeatVisualizerAudioProcessor
import com.music.spotui.audio.CrossfadeFilterAudioProcessor
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.audio.PlayerVolume
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.dispatch.ResolvedPlayback
import com.music.spotui.plugin.host.media.Media3StreamSource
import com.music.spotui.stream.DownloadRows
import com.music.spotui.stream.DownloadRules
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.TrackIdentityCheck
import com.music.spotui.webengine.FirefoxEngineRuntime
import com.music.spotui.lyrics.ResourceMedia
import com.music.spotui.data.preferences.currentStreamingQuality
import com.music.spotui.data.preferences.getCrossfadeMs
import com.music.spotui.data.preferences.isAutoDownloadAfterPlayEnabled
import com.music.spotui.data.preferences.isCrossfadeDjMode
import com.music.spotui.data.preferences.isPreloadEnabled
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.stream.CrossfadeStart
import com.music.spotui.stream.DownloadRequest
import com.music.spotui.stream.DirectProvider
import com.music.spotui.stream.NowArtwork
import com.music.spotui.stream.PlaybackFfmpeg
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.stream.ProtectedBuffering
import com.music.spotui.stream.ProtectedCodec
import com.music.spotui.stream.ProtectedOwnership
import com.music.spotui.stream.ProtectedSpotify
import com.music.spotui.stream.ProtectedStartup
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.stream.SoundFx
import com.music.spotui.stream.Tune
import com.music.spotui.update.NetworkNotice
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkTimingDataSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.URL
import java.text.Normalizer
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
    private const val SPOTIFY_TRACK_PREFIX = "spotify:track:"
    private const val MIN_CACHE_BYTES = 64L * 1024L
    /** How long the notice for a failed source the listener chose stays on screen. */
    private const val PINNED_FAILURE_NOTICE_MS = 6_500L
    private const val EPISODE_COPY_RETRY_MS = 3L * 60_000L
    private const val PRELOAD_BYTES = 1024L * 1024L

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
    private var activePluginCacheKey: String? = null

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
    private val activeFdMirrors = ConcurrentHashMap<String, Job>()
    private val recentPluginUrls = android.util.LruCache<Triple<String, String, String>, StreamResult>(256)

    private val streamCache = ConcurrentHashMap<String, String>()
    private val sourceCache = ConcurrentHashMap<String, String>()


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
    private val qualityCache = ConcurrentHashMap<String, String>()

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

    /** Notification channel for the "Couldn't play this track" notice shown while the app is in the background. */
    private const val PLAYBACK_ERROR_CHANNEL = "spotishit_playback_errors"
    /** Failure skips allowed in a row before playback stops on the current row (see consecutiveFailureSkips). */
    private const val MAX_CONSECUTIVE_FAILURE_SKIPS = 2
    private const val PLAYBACK_ERROR_NOTIFICATION_ID = 0x5350

    private val playbackRequestSequence = AtomicLong(0L)
    @Volatile
    private var currentRequestToken: Long = 0L
    private var currentRequestStartedAtMs = 0L
    @Volatile
    private var skipSpotifyOnceForRequest: String = ""
    private var resolvedNativeRequest: Pair<Long, String>? = null
    private var refreshedStreamToken = -1L

    /** The request token whose audio is a music video's sound track (see MusicVideoMode), or -1. */
    private var videoAudioToken = -1L

    /** The player that plays a music video's sound track, which keeps decoded audio; see applyAudioOffload. */
    @Volatile
    private var videoAudioPlayer: ExoPlayer? = null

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

    /**
     * Queue ids that failed to start during the current run of automatic skips. Cleared by any
     * playback request that comes from outside the skip path, so a queue where nothing plays
     * stops after one pass instead of looping.
     */
    private val failedQueueIds = HashSet<Int>()
    private var advancingPastFailure = false

    /**
     * Rows passed over in a row because their request could not start, counted since the last
     * track that actually started. A single unplayable song is skipped; when the following songs
     * fail as well, the cause is not the song (for example a source that refuses every request),
     * so playback stops on the current row instead of running through the whole queue.
     */
    private var consecutiveFailureSkips = 0
    @Volatile
    var holdingFailedTrack = false
        private set
    @Volatile
    var awaitingStart = false
        private set
    private var startWatchdog: Job? = null
    private var rateLimitRetryJob: Job? = null
    private var waitForRateLimitToken = -1L
    private var networkRecoveryJob: Job? = null
    @Volatile
    private var networkRecoveryActive: Boolean = false
    private var networkRecoveryAttempt: Int = 0
    enum class ConnectionWait { NONE, OFFLINE, RETRYING, RETRY_AVAILABLE }
    private val connectionWaitState = MutableStateFlow(ConnectionWait.NONE)
    val connectionWait = connectionWaitState.asStateFlow()
    @Volatile
    private var nativeBuffering: Boolean = false
    @Volatile
    private var lastFailureWasNetwork: Boolean = false
    private var reassertJob: Job? = null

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

    /** The last failure of a source the current song is pinned to: the request and its reason. */
    private var lastPinnedFailure: Pair<String, String>? = null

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
     * Tags the origin of the next [playSong] request (`user`, `queue-end`, `remote`,
     * `media-button`, or `auto-skip`) for diagnostic logging.
     */
    @JvmStatic
    fun markNextPlayOrigin(origin: String) {
        nextPlayOrigin = origin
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
                cls.contains("PlaybackService") && (method.contains("MediaButton") || method.contains("onCustomCommand") || method.contains("onPlayerCommandRequest")) -> return "media-button"
                cls.contains("PlaybackService") && (method.contains("advance") || method.contains("Ended") || method.contains("complete")) -> return "queue-end"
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
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            var routePreparedAfterMs = 0L
            var adHeld = false
            var webMoved = false
            var directStarted = false
            while (isCurrentPlaybackRequest(query, token)) {
                val elapsedBeforeDelay = (android.os.SystemClock.elapsedRealtime() - requestStartMs).coerceAtLeast(0L)
                delay(if (elapsedBeforeDelay < 1_000L) 50L else 250L)
                if (!isCurrentPlaybackRequest(query, token)) return@launch
                val now = android.os.SystemClock.elapsedRealtime()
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
                    Log.i(TAG, if (advertisementHold) "advertisement clock advancing; start watchdog holds the request" else "advertisement clock not advancing; start watchdog counts the stall")
                }
                val progressed = advertisementHold || (if (web) serial != webProgress || engineSerial != engineProgress else nativeStarted)
                if (web && progressed) webMoved = true
                val started = if (web) SpotifyWebPlayer.isAudible && webMoved else nativeStarted
                val silenceElapsedMs = (now - requestStartMs).coerceAtLeast(0L)
                if (!started && silenceElapsedMs >= 1_500L &&
                    NetworkNoticeStore.state.value.offline &&
                    (web || directStarting || pluginResolvingToken == token)
                ) {
                    failTerminally(context, query, allowQueueAdvance = false, networkFailure = true)
                    return@launch
                }
                lastProgress = PlaybackTransitionGuard.advanceStartClock(now, lastProgress, progressed)
                when (PlaybackTransitionGuard.startVerdict(now, lastProgress, started)) {
                    PlaybackTransitionGuard.StartVerdict.STARTED -> {
                        awaitingStart = false
                        restorePoint.clearStart(query)
                        consecutiveFailureSkips = 0
                        networkRecoveryActive = false
                        networkRecoveryAttempt = 0
                        connectionWaitState.value = ConnectionWait.NONE
                        lastFailureWasNetwork = false
                        nativeBuffering = false
                        boundState?.updatePreparingState(false)
                        NetworkNotice.playbackStartEnded(token, true, false)
                        val tapToAudioMs = (now - requestStartMs).coerceAtLeast(0L)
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
                        val settledId = watchSong?.id ?: boundState?.songId?.value ?: -1
                        if (!settledQueue.isNullOrEmpty() && settledId >= 0) {
                            PlaybackStart.next(context, settledQueue, settledId, true)
                        }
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
                                silenceElapsedMs, directStarting, advertisementHold, routePreparedAfterMs,
                            )
                        ) {
                            NetworkNotice.recordTimeout("silent-start")
                            val silentMsg = "start watchdog: no real audio after ${silenceElapsedMs}ms for $query; closing current route and trying fallback"
                            Log.w(TAG, silentMsg)
                            PlaybackStart.recordDiagnostic(context, silentMsg)
                            ProtectedSpotify.selection()
                            if (!fallbackAttempt &&
                                !NetworkNotice.isPoorOrOffline(context) &&
                                !PlaybackStart.isRateLimitOrLicenseFailure(context, query) &&
                                PluginRoutes.streamRouted()
                            ) {
                                NetworkNotice.playbackStartEnded(token, false, true)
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

    private fun cleanSpotifySearchTitle(title: String): String =
        title.substringBefore("(").substringBefore("[").trim()

    private fun searchTextForPlayback(song: SongsModel): String {
        val title = cleanSpotifySearchTitle(song.title)
        return if (song.singer.isNotBlank()) "$title - ${song.singer}" else title
    }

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
                firstSourceIntroCached(appContext, song, row.providerId, tier)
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
    fun resolvePluginStandby(context: Context, song: SongsModel, query: String): StandbyResolution {
        val noStandby = StandbyResolution(null)
        val appContext = context.applicationContext
        if (NetworkNotice.isOffline(appContext) || query.startsWith("episode:") ||
            com.music.spotui.radio.RadioDirectory.isRadio(query) ||
            com.music.spotui.audiobook.FreeAudiobooks.isChapter(query) ||
            com.music.spotui.library.ServerLibrary.isServer(query)
        ) return noStandby
        val host = PluginRoutes.host() ?: return noStandby
        val pin = PluginRoutes.pinFor(appContext, song)
        if (pin is PluginRoutes.Pin.Unrouted) return noStandby
        val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
        if (pinnedId == ProviderDefaults.DIRECT_ID) return noStandby
        val tier = PluginRoutes.playbackTier(appContext)
        val unavailable = PluginRoutes.switchedOffFor(appContext, song) + PluginRoutes.unplayableExclusions(song)
        val rows = PluginRoutes.sourceRows(appContext, tier)
        val afterDirect = if (pinnedId == null) {
            val before = PluginRoutes.beforeDirect(rows, unavailable).mapTo(hashSetOf()) { it.providerId }
            rows.map { it.providerId }.filterNot { it in before }
        } else {
            emptyList()
        }
        val track = PluginRoutes.descriptor(song, tier, pinned = pinnedId != null)
        val ruledOut = unavailable + ProviderDefaults.DIRECT_ID + afterDirect
        // A provider known not to have the track (a confirmed refusal, or a recent failure that
        // was not a network problem, timeout or rate limit) is left out, so the standby does not
        // start that extension's process again only to be refused. A pinned song keeps its pin.
        val knownMissing = if (pinnedId == null) {
            rows.map { it.providerId }.filter { it !in ruledOut && host.dispatcher.isKnownUnavailable(it, track) }
        } else {
            emptyList()
        }
        val excluded = ruledOut + knownMissing
        val noteBurner = ProviderDefaults.NOTEBURNER_ID
        val noteBurnerAheadOfDirect = pinnedId == null && PluginRoutes.noteBurnerBeforeDirect(rows, unavailable)
        var noteBurnerFailed = noteBurnerAheadOfDirect && host.dispatcher.isKnownUnavailable(noteBurner, track)
        fun recordFailure(result: PluginHostResult<ResolvedPlayback>?) {
            val failure = (result as? PluginHostResult.Failure)?.error as? PluginHostError.AllProvidersFailed ?: return
            if (noteBurnerAheadOfDirect && failure.attempts.any {
                    it.providerId == noteBurner && it.error !is PluginHostError.Cancelled
                }
            ) noteBurnerFailed = true
        }
        val resolved = runCatching {
            runBlocking(Dispatchers.IO) {
                host.dispatcher.resolvePlayback(
                    track = track,
                    interactiveTap = false,
                    pinnedProviderId = pinnedId,
                    excludedProviderIds = excluded,
                    enrichIdentity = false,
                    // A song pinned to one extension can only play from that extension, so the
                    // process it needs at the track boundary may as well start now for a gapless
                    // start; there is no source order the standby could jump ahead in. Other
                    // songs start an idle extension only where speculative work may do so.
                    allowColdExternalStart = pinnedId != null ||
                        com.music.spotui.cache.BackgroundBudget.mayStartExternalForPrefetch(appContext),
                    // The standby is the song that plays next, so it is not spaced like prefetch.
                    upNext = true,
                    cachedStream = { providerId, descriptor ->
                        recentPluginStream(appContext, query, providerId, descriptor.preferredQuality)
                    },
                )
            }
        }.getOrNull()
        recordFailure(resolved)
        val playback = (resolved as? PluginHostResult.Success)?.value
            ?: return StandbyResolution(null, noteBurnerFailed)
        val standby = preparePluginStandby(appContext, song, query, tier, playback)
        return StandbyResolution(standby, standby == null && (noteBurnerFailed ||
            (noteBurnerAheadOfDirect && playback.providerId == noteBurner)))
    }

    private fun preparePluginStandby(
        appContext: Context, song: SongsModel, query: String, tier: String, value: ResolvedPlayback,
        identity: NativePlaybackIdentity = newNativePlaybackIdentity(query, song.id),
    ): PluginStandby? {
        val host = PluginRoutes.host() ?: return null
        val stream = value.streamResult ?: return null
        if (value.claimed) return null
        val supportedTransport = stream.transportType == PluginContract.TransportType.URL ||
            stream.transportType == PluginContract.TransportType.PIPE_FD ||
            stream.transportType == PluginContract.TransportType.SEEKABLE_FD
        if (!supportedTransport) {
            runCatching { stream.streamFd?.close() }
            runCatching { stream.introPrefixFd?.close() }
            return null
        }
        val bridged = host.streamBridge.bridge(
            pluginId = value.providerId,
            streamResult = stream,
            title = song.title,
            artist = song.singer,
            coverUri = song.coverUri,
            album = song.album,
        ) as? PluginHostResult.Success ?: return null

        val source = bridged.value
        val item = source.mediaItem.buildUpon().setMediaId(identity.token.toString())
        val resolvedTier = value.streamTier ?: tier
        val upstream = pluginUpstream(appContext, query, song, value.providerId, resolvedTier, stream, source)
        val key = pluginMediaKey(query, value.providerId, resolvedTier, stream, song)
            ?.takeIf { isSpotifyPlaybackCacheEnabled(appContext) }
            ?.takeIf { preparePluginCacheKey(appContext, it, stream) }
        val factory = if (key == null) {
            losslessTap(appContext, upstream, stream, source, value.providerId, resolvedTier, query, song)
        } else {
            item.setCustomCacheKey(key)
            val canonicalTrack = canonicalPluginTrackKey(query, song)
            if (stream.transportType == PluginContract.TransportType.URL &&
                !com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)
            ) {
                recentPluginUrls.put(Triple(canonicalTrack, value.providerId, resolvedTier), stream.copy(introPrefixFd = null, introPrefixBytes = 0))
            } else if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && stream.seekable) {
                mirrorSeekableFdToPlaybackCache(appContext, key, stream, source.mediaItem.localConfiguration?.uri, value.providerId)
            }
            pluginCacheFactory(appContext, upstream)
        }
        val mediaItem = item.build()
        val media = pluginMediaSource(stream, mediaItem, factory)
        val qualityLabel = stream.audio?.qualityLabel?.takeIf { it.isNotBlank() } ?: ""
        return PluginStandby(
            providerId = value.providerId,
            providerDisplayName = value.providerDisplayName,
            qualityLabel = qualityLabel,
            cacheKey = key,
            mediaSource = media,
            streamSource = source,
        ).let { standby ->
            // The standby holds its cache key until it is closed or promoted (see CrossfadeStart).
            // When the cached copy under the key is being removed, no standby is prepared; the
            // song then starts through its own route when it is reached.
            // A standby that plays from the cached copy alone checks it again once the hold is
            // taken, because the copy may have been removed after it was found complete.
            if (com.music.spotui.cache.PlaybackCache.hold(standby, key) &&
                (upstream !== PlaceholderDataSource.FACTORY || playsFromCacheAlone(appContext, key, held = true))
            ) {
                standby
            } else {
                com.music.spotui.cache.PlaybackCache.drop(standby)
                source.close()
                null
            }
        }
    }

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
        if (displayName.isNotEmpty()) currentSource = displayName
        currentQuality = quality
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
     * the queue after the next one replaces it.
     */
    fun registerQueue(songs: List<SongsModel>) {
        songLookups.setQueue(songs)
        // The next row may have changed (an insertion, a move, a new list). While a local song
        // plays, the web route of the new next row is prepared (see nextRouteCheck).
        positionHandler.removeCallbacks(nextRouteCheck)
        positionHandler.post(nextRouteCheck)
    }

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
        currentSource = sourceLabel ?: if (path.startsWith("content://")) "Local" else "Downloaded"
        currentQuality = qualityLabel ?: "Offline"
        nativeIdentityByPlayer[p] = identity
        markPlayerLocality(p, isLocal = true)
        appCtx?.let { SoundFx.prepareTrack(it, p, song) }
        p.setMediaItem(buildMediaItem(path, null, identity))
        p.prepare()
        if (shouldRestorePosition) {
            val restored = takeRestorePosition(identity.query)
            if (restored > 0L && isCurrentPlaybackRequest(identity.query, requestToken)) {
                p.seekTo(restored)
            }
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
        if (com.music.spotui.tvsync.TvCast.active) return false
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
     * Whether [query] has a start position past the beginning waiting for it (a held start target,
     * or a stored restore point that no route has taken). A prepared standby starts at the
     * beginning and cannot apply it, so the request then takes a route that takes the position.
     */
    /**
     * Whether request [token] for [query] may be served by the prepared standby player. The
     * standby starts from the beginning and starts playing as it is adopted, so it serves only a
     * start from the beginning that was not paused meanwhile (see [deferPausedStart]).
     */
    private fun mayAdoptStandby(query: String, token: Long): Boolean =
        !startsMidway(query) && userPausedRequestToken != token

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
     * Sends a seek of the current song to the active remote output (a paired TV or a Cast
     * speaker). Returns true when one took it.
     */
    @JvmStatic
    fun forwardSeekToRemote(positionMs: Long): Boolean =
        com.music.spotui.tvsync.TvCast.forwardSeek(positionMs) ||
            com.music.spotui.cast.SpeakerCast.forwardSeek(positionMs)

    private fun remoteOutputActive(): Boolean =
        com.music.spotui.tvsync.TvCast.active || com.music.spotui.cast.SpeakerCast.active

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
        val p = player ?: return false
        return try {
            p.isPlaying
        } catch (ignored: Exception) {
            false
        }
    }

    /**
     * Starts or resumes playback. With no media item loaded (for example after a cold start that
     * restored the last song paused), the restored query is played again through [playSong], as
     * the shipped build does. A pending account replay takes precedence.
     */
    fun play() {
        if (com.music.spotui.tvsync.TvCast.forwardPlay()) return
        if (com.music.spotui.cast.SpeakerCast.forwardPlay()) return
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
        if (blendHolder != null) releaseBlendHolder(appCtx)
        player?.stop()
    }

    fun seekTo(position: Long): Boolean {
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
        if (releasingPlayer != null) {
            PlaybackStart.DirectPcmTap.onTrackStopping(releasingPlayer, appCtx, currentRequest)
            nativeIdentityByPlayer.remove(releasingPlayer)
            PlaybackStart.forgetPlayer(releasingPlayer)
            releaseSeekOffloadHold(releasingPlayer)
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
        if (listenerChoice) {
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
            com.music.spotui.cast.SpeakerCast.forwardPlaySong(query, handedStartMs)
        ) {
            if (continuesRequest) discardRestorePoint(query)
            return
        }
        val userSelection = playOrigin == "user" || playOrigin == "media-button"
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
        val preferCompleteCache = NetworkNotice.isPoorOrOffline(appContext)
        val skip = PlaybackTransitionGuard.refresh(appContext)
        if (!isNetworkRecovery && !preferCompleteCache &&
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
            val activePlayer = player
            val outgoingPosition = runCatching { activePlayer?.currentPosition ?: 0L }.getOrDefault(0L)
            val outgoingDuration = runCatching { activePlayer?.duration ?: 0L }.getOrDefault(0L)
            // When the outgoing Direct session will be parked by PlaybackStart.selected below, keep
            // its in-progress PCM capture alive so background fast-capture can finish writing the
            // persistent copy from the current position without discarding the prefix.
            if (activePlayer != null && !PlaybackStart.willParkActiveDirectSession()) {
                PlaybackStart.DirectPcmTap.onTrackStopping(activePlayer, appContext, outgoingQuery)
            }
            val outgoingSong = songForQuery(outgoingQuery)
            val knownDuration = if (outgoingDuration > 0L) outgoingDuration else (outgoingSong?.durationMs?.toLong() ?: 0L)
            com.music.spotui.cache.PredictiveCache.onPlayEnded(outgoingSong, outgoingPosition, knownDuration)
        }
        com.music.spotui.cache.PredictiveCache.onPlayStarted(song)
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
        videoAudioPlayer = null
        if (!retryAfterFailure) {
            pluginFailedProviders.remove(query)
            pinGaveWay = null
            pluginStreamReopened = null
        }
        if (skipSpotifyOnceForRequest == query || directHandoff) {
            skipSpotifyOnceForRequest = ""
        }

        val stateQueue = boundState?.queue?.value.orEmpty()
        val curIdx = if (song != null) stateQueue.indexOfFirst { it.id == song.id } else -1
        val nextCover = if (curIdx >= 0) stateQueue.getOrNull(curIdx + 1)?.coverUri else null
        NowArtwork.preload(appContext, song?.coverUri, nextCover)

        cancelCrossfade()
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
            val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
            scope.launch(Dispatchers.Main) {
                if (!isCurrentPlaybackRequest(query, requestToken)) return@launch
                playFromLocalPath(localQuery, requestToken, handoffPlan, true)
            }
            return
        }

        scope.launch(Dispatchers.Main.immediate) route@{
            // The listener switched this song to its music video: the video's sound plays instead
            // of the song's audio (see MusicVideoMode). Any other request ends video mode here.
            com.music.spotui.video.MusicVideoMode.takeOver(query)?.let { streams ->
                playMusicVideoAudio(appContext, p, query, song, requestToken, streams)
                return@route
            }
            val savedPath = withContext(Dispatchers.IO) { savedPlaybackPath(appContext, song, query) }
            if (!isCurrentPlaybackRequest(query, requestToken)) return@route
            if (savedPath != null) {
                PlaybackStart.noteCacheHit(appContext, query, "saved")
                if (mayAdoptStandby(query, requestToken) && CrossfadeStart.adoptSavedStandby(appContext, query)) return@route
                val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
                playFromLocalPath(savedPath, requestToken, handoffPlan, true)
                return@route
            }

            // In Offline mode a song with no copy on the phone cannot start, and no connection
            // will come: the request ends at once (see failTerminallyOnMain) instead of asking
            // every source first.
            if (song != null && com.music.spotui.net.DataMode.offlineNow()) {
                val missing = withContext(Dispatchers.IO) {
                    PlaybackTransitionGuard.refresh(appContext)
                    PlaybackTransitionGuard.offlineMissing(song)
                }
                if (!isCurrentPlaybackRequest(query, requestToken)) return@route
                if (missing) {
                    Log.i(TAG, "Offline mode: $query has no copy on the phone")
                    failTerminally(appContext, query)
                    return@route
                }
            }

            // Podcast episodes play from the publisher's own audio file when the catalog names
            // one, starting where the listener stopped. Without such a file the web player plays
            // the episode when web playback is on; otherwise the request fails with a notice.
            if (query.startsWith("episode:")) {
                playEpisode(appContext, p, query, song, requestToken, offline)
                return@route
            }

            // Free audiobook chapters play the public-domain recording's MP3 file, starting where
            // the listener stopped.
            if (com.music.spotui.audiobook.FreeAudiobooks.isChapter(query)) {
                playAudiobookChapter(appContext, p, query, song, requestToken)
                return@route
            }

            // Live radio stations come from radio extensions and play their stream directly.
            if (com.music.spotui.radio.RadioDirectory.isRadio(query)) {
                playRadio(appContext, p, query, song, requestToken, offline)
                return@route
            }

            // Songs on the listener's own server come from a library extension, which names the
            // file's address and the request headers the server needs.
            if (com.music.spotui.library.ServerLibrary.isServer(query)) {
                playServerSong(appContext, p, query, song, requestToken)
                return@route
            }

            // On Spotishit TV, if the track is downloaded on the paired Spotishit Mobile phone
            // on the local Wi-Fi network, stream it straight from the phone before hitting remote
            // providers. Falls through seamlessly if the phone is unreachable.
            if (!retryAfterFailure && com.music.spotui.tvsync.TvMode.isTv(appContext)) {
                val phoneMatch = com.music.spotui.tvsync.PhoneDownloadCatalog.resolveForPlayback(appContext, song, query)
                if (phoneMatch != null) {
                    val confirmed = withContext(Dispatchers.IO) {
                        com.music.spotui.tvsync.PhoneDownloadCatalog.probeTrackAvailability(
                            appContext,
                            phoneMatch.first,
                            phoneMatch.second,
                        )
                    }
                    if (!isCurrentPlaybackRequest(query, requestToken)) return@route
                    if (confirmed != null) {
                        val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
                        playFromPhoneLan(appContext, p, query, song, requestToken, confirmed, handoffPlan)
                        return@route
                    }
                }
            }

            val extensionPlayback = PluginRoutes.streamRouted()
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
                else -> withContext(Dispatchers.IO) {
                    preferReadyDirectPlayback(appContext, song, pin, PluginRoutes.switchedOffFor(appContext, song))
                }
            }
            if (!isCurrentPlaybackRequest(query, requestToken)) return@route
            if (preferCompleteCache && song != null && pin !is PluginRoutes.Pin.Unrouted) {
                val excluded = PluginRoutes.switchedOffFor(appContext, song) + PluginRoutes.unplayableExclusions(song) +
                    pluginFailedProviders[query].orEmpty()
                val tier = PluginRoutes.playbackTier(appContext)
                val cached = if (extensionPlayback) withContext(Dispatchers.IO) {
                    findCompleteCachedStream(appContext, query, song, tier, pinnedId, excluded)
                } else null
                if (!isCurrentPlaybackRequest(query, requestToken)) return@route
                if (cached != null) {
                    PlaybackStart.noteCacheHit(appContext, query, "offline-extension")
                    val handoff = SpotifyWebPlayer.beginNativeHandoff()
                    if (handoff.waitForSpotifyTeardown) delay(750)
                    if (isCurrentPlaybackRequest(query, requestToken)) {
                        player?.let { applyPluginResult(appContext, it, query, song, requestToken, pin, cached) }
                    }
                    return@route
                }
                if (song.spotifyPlayable != false && ProviderDefaults.DIRECT_ID !in excluded &&
                    directCacheAllowed &&
                    tryPlayDirectSavedCache(appContext, query, song, requestToken)
                ) return@route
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

            if (!retryAfterFailure && song != null && directCacheAllowed) {
                val path = withContext(Dispatchers.IO) { savedDirectCachePathForStart(appContext, song) }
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
                val relayed = withContext(Dispatchers.IO) {
                    com.music.spotui.tvsync.PhoneStreamClient.open(appContext, song)
                }
                if (!isCurrentPlaybackRequest(query, requestToken)) return@route
                if (relayed != null) {
                    val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
                    playFromPhoneLan(appContext, p, query, song, requestToken, relayed, handoffPlan)
                    return@route
                }
                // The phone's sources ahead of Direct did not have the track: the TV continues the
                // same order without asking them again, which usually means its own Direct next.
                com.music.spotui.tvsync.PhoneStreamClient.declinedFor(song.spotifyTrackId)?.let { declined ->
                    if (declined.tried.isNotEmpty()) {
                        pluginFailedProviders.getOrPut(query) { mutableSetOf() }.addAll(declined.tried)
                        Log.i(TAG, "phone tried ${declined.tried} for '${song.title}'; continuing with '${declined.next.ifBlank { "the TV's sources" }}'")
                    }
                }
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
                return@route
            }

            scope.launch(Dispatchers.Main) {
                try {
                    val token = requestToken
                    if (!isCurrentPlaybackRequest(query, token)) return@launch
                    startResolvedStream(p, query, song, token, resolveStreamUrl(query, appContext, true))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "playSong failed for $query", e)
                    if (isCurrentPlaybackRequest(query, requestToken)) {
                        if (retryAfterFailure) {
                            failTerminally(appContext, query)
                        } else {
                            retryWithConfiguredFallback(query, appContext, requestToken)
                        }
                    }
                }
            }
        }
    }

    /**
     * Resolves [query] through the plugin host's ordered chain and starts the result on [player].
     * The chain excludes providers that already failed for this query and providers the user has
     * switched off for this song on the current network. A pinned song is never moved to another
     * provider; its failure is reported instead.
     */
    private fun playThroughPluginChain(
        appContext: Context,
        query: String,
        song: SongsModel,
        token: Long,
        requestedPin: PluginRoutes.Pin,
        allowParkedDirect: Boolean = false,
        skipFailedNoteBurner: Boolean = false,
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
        val excluded = pluginFailedProviders[query].orEmpty() + PluginRoutes.switchedOffFor(appContext, song) + unplayable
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
        pluginResolveJob = scope.launch(Dispatchers.Main) {
            val result = try {
                val resolved = host.dispatcher.resolvePlayback(
                    track = track,
                    interactiveTap = true,
                    pinnedProviderId = pinnedId,
                    excludedProviderIds = if (skipNoteBurner) excluded + ProviderDefaults.NOTEBURNER_ID else excluded,
                    enrichIdentity = false,
                    isCurrent = { isCurrentPlaybackRequest(query, token) && !ProtectedSpotify.owns() },
                    cachedStream = { providerId, descriptor ->
                        recentPluginStream(appContext, query, providerId, descriptor.preferredQuality)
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
                )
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
                is PluginHostResult.Success -> applyPluginResult(appContext, target, query, song, token, pin, result.value)
                is PluginHostResult.Failure -> failPluginPlayback(appContext, query, token, result.error)
            }
        }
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
        pinGaveWay?.takeIf { it.first == query && it.second != value.providerId }?.let { (_, chosen) ->
            pinGaveWay = null
            if (isAppForeground()) {
                com.music.spotui.update.AppNotice.show(
                    appContext,
                    com.music.spotui.stream.Lang.t("{} couldn't play this song · playing from {}")
                        .replaceFirst("{}", com.music.spotui.downloads.DownloadSources.nameOf(chosen))
                        .replaceFirst("{}", value.providerDisplayName.ifBlank {
                            com.music.spotui.downloads.DownloadSources.nameOf(value.providerId)
                        }),
                    com.music.spotui.update.AppNoticeKind.INFO,
                    com.music.spotui.update.AppNotice.LONG_MS,
                )
            }
        }
        val skipped = value.attempts.joinToString(",") { it.providerId }
        Log.i(TAG, "plugin route for '${song.title}' tier=${PluginRoutes.playbackTier(appContext)} served by ${value.providerId} claimed=${value.claimed} after failed=[$skipped]")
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
        if (directSkippedForRateLimit && isAppForeground()) {
            PlaybackStart.notifyDirectRateLimited(false, true, false)
        }
        if (value.claimed) {
            if (value.attempts.isNotEmpty()) {
                pluginFailedProviders.getOrPut(query) { mutableSetOf() }.addAll(value.attempts.map { it.providerId })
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
        activePluginCacheKey?.let { key ->
            for ((route, stream) in recentPluginUrls.snapshot()) {
                if (pluginMediaKey(route.first, route.second, route.third, stream) == key) recentPluginUrls.remove(route)
            }
            setActiveCacheKey(null)
            removeWrongCopy(appContext, key)
        }
        val reached = runCatching { owner.currentPosition }.getOrDefault(0L)
        if (reached > 1_500L) setRestorePoint(query, reached)
        pluginStreamQuery = null
        pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(providerId)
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
        val key = pluginMediaKey(query, route.providerId, tier, stream, song)
            ?.takeIf { isSpotifyPlaybackCacheEnabled(appContext) }
            ?.takeIf { preparePluginCacheKey(appContext, it, stream) }
        // The hold never waits on this thread. When the key's cached copy is being removed, the
        // copy is not played from alone: the upstream asks the provider for bytes that are gone.
        // A route that came from the cache is checked again once the hold is taken, because the
        // copy may have been removed after the route found it.
        val cacheReliable = setActiveCacheKey(key)
        val cacheOnly = route.fromPlaybackCache && playsFromCacheAlone(appContext, key, cacheReliable)
        val upstream = if (cacheOnly) PlaceholderDataSource.FACTORY
            else pluginUpstream(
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
            )
        val factory = if (key == null) {
            losslessTap(appContext, upstream, stream, source, route.providerId, tier, query, song)
        } else {
            item.setCustomCacheKey(key)
            val cache = mediaCache(appContext)
            val cachedPrefix = com.music.spotui.cache.PlaybackCache.cachedPrefixBytes(appContext, key)
            if (cachedPrefix >= 128L * 1024L) {
                PlaybackStart.noteCacheHit(appContext, query, "extension-cache")
            } else if (source.hasIntroPrefix) {
                PlaybackStart.noteWarmHit(query)
            }
            Log.i(
                TAG,
                "plugin stream '${song.title}' via ${route.providerId}: cached=${cachedPrefix / 1024} KB " +
                    "of ${com.music.spotui.cache.PlaybackCache.contentLength(appContext, key).let { if (it > 0) "${it / 1024} KB" else "unknown" }}" +
                    if (com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)) " (address resolved on demand)" else "",
            )
            val canonicalTrack = canonicalPluginTrackKey(query, song)
            if (stream.transportType == PluginContract.TransportType.URL &&
                !com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)
            ) {
                recentPluginUrls.put(Triple(canonicalTrack, route.providerId, tier), stream.copy(introPrefixFd = null, introPrefixBytes = 0))
            } else if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && stream.seekable) {
                mirrorSeekableFdToPlaybackCache(appContext, key, stream, source.mediaItem.localConfiguration?.uri, route.providerId)
            }
            pluginCacheFactory(appContext, upstream)
        }
        val mediaItem = item.build()
        val media = pluginMediaSource(stream, mediaItem, factory)
        val restorePos = takeRestorePosition(query)
        val localSource = cacheOnly || playsFromCacheAlone(appContext, key, cacheReliable)
        markPlayerLocality(player, isLocal = localSource)
        SoundFx.prepareTrack(appContext, player, song)
        player.setMediaSource(media, restorePos)
        player.playWhenReady = userPausedRequestToken != token
        player.prepare()
    }

    /**
     * The upstream for a bridged plugin stream. A stream served from the playback cache before
     * its address is known (see [recentPluginStream]) gets an upstream that asks the provider for
     * a current address when playback reaches the first byte that is not cached.
     */
    /**
     * Whether a player can play the cached copy under [key] alone: its hold was taken without a
     * removal in progress ([held]) and the copy is complete. Called after the hold is taken, so a
     * copy removed between the route that found it and the player that adopts it is not used.
     */
    @JvmStatic
    internal fun playsFromCacheAlone(appContext: Context, key: String?, held: Boolean): Boolean =
        held && key != null && com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key)

    private fun pluginUpstream(
        appContext: Context,
        query: String,
        song: SongsModel,
        providerId: String,
        tier: String,
        stream: StreamResult,
        source: Media3StreamSource,
        token: Long = -1L,
        onDeferredCreated: ((com.music.spotui.cache.DeferredStreamDataSource.Factory) -> Unit)? = null,
        cacheReliable: Boolean = true,
    ): DataSource.Factory {
        if (!com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)) {
            return NetworkTimingDataSourceFactory(source.dataSourceFactory, "plugin-stream")
        }
        val expected = stream.audio?.contentLengthBytes ?: -1L
        val key = pluginMediaKey(query, providerId, tier, stream, song)
        if (cacheReliable && key != null && com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key)) {
            return PlaceholderDataSource.FACTORY
        }
        val resolver = resolver@{
            if (token >= 0L && !isCurrentPlaybackRequest(query, token)) return@resolver null
            val descriptor = PluginRoutes.descriptor(song, tier, pinned = true)
            val orpheon = com.music.spotui.orpheon.OrpheonRuntime.streamProvider(providerId)
            if (orpheon != null) {
                // The song is known to be available from this provider (its bytes are cached), so
                // the request skips the miss and circuit checks that protect unpinned taps.
                val result = runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(15_000L) { orpheon.resolveStream(descriptor, null) }
                }
                val fresh = (result as? PluginHostResult.Success)?.value ?: return@resolver null
                val url = fresh.streamUrl?.takeIf { it.isNotBlank() } ?: return@resolver null
                recentPluginUrls.put(
                    Triple(canonicalPluginTrackKey(query, song), providerId, tier),
                    fresh.copy(introPrefixFd = null, introPrefixBytes = 0),
                )
                return@resolver com.music.spotui.cache.DeferredStreamDataSource.Resolved(
                    url = url,
                    headers = fresh.headers,
                    contentLength = fresh.audio?.contentLengthBytes ?: -1L,
                )
            }
            val host = PluginRoutes.host() ?: return@resolver null
            val resolved = runBlocking(Dispatchers.IO) {
                withTimeoutOrNull(20_000L) {
                    host.dispatcher.resolvePlayback(
                        track = descriptor,
                        interactiveTap = true,
                        pinnedProviderId = providerId,
                        enrichIdentity = false,
                        isCurrent = { token < 0L || isCurrentPlaybackRequest(query, token) },
                        cachedStream = { _, _ -> null },
                    )
                }
            } as? PluginHostResult.Success ?: return@resolver null
            val fresh = resolved.value.streamResult ?: return@resolver null
            if (fresh.transportType == PluginContract.TransportType.URL) {
                val url = fresh.streamUrl?.takeIf { it.isNotBlank() } ?: return@resolver null
                runCatching { fresh.streamFd?.close() }
                runCatching { fresh.introPrefixFd?.close() }
                return@resolver com.music.spotui.cache.DeferredStreamDataSource.Resolved(
                    url = url,
                    headers = fresh.headers,
                    contentLength = fresh.audio?.contentLengthBytes ?: -1L,
                )
            }
            val bridged = host.streamBridge.bridge(
                pluginId = providerId,
                streamResult = fresh,
                title = song.title,
                artist = song.singer,
                coverUri = song.coverUri,
                album = song.album,
            ) as? PluginHostResult.Success ?: run {
                runCatching { fresh.streamFd?.close() }
                runCatching { fresh.introPrefixFd?.close() }
                return@resolver null
            }
            val length = resolveStreamLength(fresh)
            com.music.spotui.cache.DeferredStreamDataSource.Resolved(
                contentLength = length,
                customDataSource = bridged.value.dataSourceFactory.createDataSource(),
                onClose = { bridged.value.close() },
            )
        }
        val deferred = com.music.spotui.cache.DeferredStreamDataSource.Factory(
            label = song.title.ifBlank { query },
            resolver = resolver,
            expectedLength = expected,
            onLengthMismatch = {
                if (key != null) removeWrongCopy(appContext, key, expected)
            },
            // Start resolving the rest of the track shortly after the cached intro begins playing
            // so playback transitions seamlessly past the intro with no mid-track stall.
            lookAhead = token >= 0L,
            startDelayMs = com.music.spotui.cache.DeferredStreamDataSource.DEFAULT_EARLY_DELAY_MS,
        )
        onDeferredCreated?.invoke(deferred)
        return NetworkTimingDataSourceFactory(deferred, "plugin-deferred")
    }

    /**
     * True when the playback cache holds enough of [providerId]'s stream of [song] to start it.
     * An external extension's copy may be stored under the asset name the extension gave it
     * rather than the default one, so the same search the tap's cached start uses
     * ([recentPluginStream]) decides when the default key holds nothing. Blocking: call off the
     * main thread.
     */
    private fun firstSourceIntroCached(appContext: Context, song: SongsModel, providerId: String, tier: String): Boolean {
        if (!isSpotifyPlaybackCacheEnabled(appContext)) return false
        if (providerId == ProviderDefaults.DIRECT_ID) return false
        val spotifyId = song.spotifyTrackId.takeIf { it.length == 22 } ?: return false
        val canonicalTrack = "$SPOTIFY_TRACK_PREFIX$spotifyId"
        val orpheon = providerId.startsWith(com.music.spotui.orpheon.OrpheonRuntime.PROVIDER_PREFIX)
        val key = if (orpheon) {
            val provider = com.music.spotui.orpheon.OrpheonRuntime.streamProvider(providerId) ?: return false
            val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
            com.music.spotui.cache.PlaybackCache.extensionKey(providerId, tier, canonicalTrack, provider.assetKey(descriptor))
        } else {
            val asset = com.music.spotui.cache.PlaybackCache.externalAssetKey(providerId, tier, spotifyId)
            com.music.spotui.cache.PlaybackCache.extensionKey(providerId, tier, canonicalTrack, asset)
        }
        if (com.music.spotui.cache.PlaybackCache.hasInstantStart(appContext, key)) return true
        if (orpheon) return false
        return runCatching { recentPluginStream(appContext, canonicalTrack, providerId, tier) }.getOrNull() != null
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

    private fun resolveStreamLength(stream: StreamResult): Long {
        val declared = stream.audio?.contentLengthBytes ?: -1L
        if (declared > 0L) return declared
        val growing = stream.extras.getBoolean(
            com.music.spotui.plugin.host.media.PluginStreamBridge.EXTRA_PROGRESSIVE_FD,
            false,
        )
        if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && !growing) {
            return runCatching { stream.streamFd?.statSize ?: -1L }.getOrDefault(-1L)
        }
        return -1L
    }

    /**
     * Removes the cached copy under [key] that playback found wrong (a recording of another
     * length, a malformed file, a stream that no longer matches it). The removal runs in the
     * background through PlaybackCache.removeCopy: the copy stays while a player holds it, and a
     * copy written under [key] since this decision, one of another length than [knownLength],
     * stays as well. Main thread.
     */
    private fun removeWrongCopy(
        appContext: Context,
        key: String,
        knownLength: Long = com.music.spotui.cache.PlaybackCache.contentLength(appContext, key),
    ) {
        scope.launch(Dispatchers.IO) {
            com.music.spotui.cache.PlaybackCache.removeCopy(appContext, key, expectedLength = knownLength)
        }
    }

    /**
     * Checks the cached bytes of [key] against [stream] and records its length and format
     * metadata. Returns false when a different copy under [key] is in use elsewhere (see
     * PlaybackCache.admitStream); the stream then plays without being cached under [key].
     */
    private fun preparePluginCacheKey(appContext: Context, key: String, stream: StreamResult): Boolean {
        if (com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)) return true
        val length = resolveStreamLength(stream)
        if (!com.music.spotui.cache.PlaybackCache.admitStream(appContext, key, length)) return false
        com.music.spotui.cache.PlaybackCache.recordStreamMetadata(
            context = appContext,
            key = key,
            length = length,
            mimeType = stream.audio?.mimeType,
            qualityLabel = stream.audio?.qualityLabel,
            container = stream.audio?.container,
            pipeOnly = stream.transportType == PluginContract.TransportType.PIPE_FD && !stream.seekable,
        )
        return true
    }

    /**
     * Copies a seekable-FD extension stream into [com.music.spotui.cache.PlaybackCache] on a
     * background thread using a duplicated descriptor, so the full track is cached for future
     * zero-IPC replays even if playback is paused or skipped early.
     *
     * While the extension [providerId] is still writing the file, the copy holds its own bounded
     * lease on the extension's binding, so a skip that closes the player's stream source (and its
     * lease) does not let the binding manager unbind the extension in the middle of the copy. The
     * lease ends when the file reaches its declared length, when it stops growing, or when the
     * copy ends.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun mirrorSeekableFdToPlaybackCache(
        appContext: Context,
        key: String,
        stream: StreamResult,
        uri: Uri?,
        providerId: String,
    ) {
        if (uri == null || com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key)) return
        val existing = activeFdMirrors[key]
        if (existing?.isActive == true) return
        val dupFd = runCatching { stream.streamFd?.dup() }.getOrNull() ?: return
        val length = resolveStreamLength(stream)
        val growing = length > 0L && stream.extras.getBoolean(
            com.music.spotui.plugin.host.media.PluginStreamBridge.EXTRA_PROGRESSIVE_FD,
            false,
        )
        val lease = if (growing) mirrorLease(providerId) else null
        // Started only after it is registered and its completion handler is installed, so the
        // handler always finds its own entry, also for a copy cancelled before it starts.
        val job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                // Give ExoPlayer a brief uncontested head start on the initial chunks.
                delay(1_200L)
                if (com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key)) return@launch
                val cache = mediaCache(appContext)
                val upstream = com.music.spotui.plugin.host.media.ParcelFileDescriptorDataSource(
                    parcelFileDescriptor = dupFd,
                    seekable = true,
                    declaredLengthBytes = if (length > 0L) length else C.LENGTH_UNSET.toLong(),
                    closeFdOnClose = false,
                    growing = growing,
                    producerLease = lease,
                )
                val cacheSource = CacheDataSource(
                    cache,
                    upstream,
                    androidx.media3.datasource.FileDataSource(),
                    com.music.spotui.cache.PlaybackCache.sinkFactory(cache).createDataSink(),
                    CacheDataSource.FLAG_BLOCK_ON_CACHE or CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
                    null,
                )
                val spec = DataSpec.Builder()
                    .setUri(uri)
                    .setKey(key)
                    .setPosition(0L)
                    .setLength(if (length > 0L) length else C.LENGTH_UNSET.toLong())
                    .build()
                CacheWriter(cacheSource, spec, null, null).cache()
                var cached = com.music.spotui.cache.PlaybackCache.cachedPrefixBytes(appContext, key)
                // If ExoPlayer briefly held a cache-fragment write lock while actively streaming,
                // run follow-up passes so any remaining fragments are committed cleanly.
                var pass = 0
                while (length > 0L && cached < length && pass < 2) {
                    pass++
                    delay(1_500L)
                    if (com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key)) break
                    runCatching { CacheWriter(cacheSource, spec, null, null).cache() }
                    cached = com.music.spotui.cache.PlaybackCache.cachedPrefixBytes(appContext, key)
                }
                if (length <= 0L && cached > 0L) {
                    com.music.spotui.cache.PlaybackCache.recordContentLength(appContext, key, cached)
                }
                if (com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key)) {
                    com.music.spotui.cache.PlaybackCache.evictDuplicateProviders(
                        appContext,
                        com.music.spotui.cache.PlaybackCache.spotifyIdOf(key),
                        key,
                    )
                    com.music.spotui.cache.PlaybackCache.notifyCacheUpdated()
                }
                Log.i(TAG, "cached extension FD stream key=$key (${cached / 1024} KB)")
                com.music.spotui.cache.PlaybackCache.scheduleSweep()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                Log.d(TAG, "extension FD cache mirror skipped for $key: ${error.javaClass.simpleName}")
            } finally {
                runCatching { dupFd.close() }
            }
        }
        activeFdMirrors[key] = job
        // Runs also when the copy is cancelled before it starts, so the entry, the duplicate
        // descriptor and the binding hold are released either way (closing the descriptor again
        // does nothing). Only this copy's own entry is removed, never a newer copy of the key.
        job.invokeOnCompletion {
            activeFdMirrors.remove(key, job)
            runCatching { dupFd.close() }
            lease?.release()
        }
        job.start()
    }

    /**
     * A hold on the binding of the extension [providerId] for a copy of a file it is still
     * writing, limited to [com.music.spotui.plugin.host.media.PluginStreamBridge.GROWING_LEASE_MAX_MS].
     * Null when the extension is not bound (nothing to keep) or the host has not started.
     */
    private fun mirrorLease(providerId: String): com.music.spotui.plugin.host.media.ProducerLease? = runCatching {
        val manager = com.music.spotui.plugins.SpotishitPlugins.host?.bindingManager ?: return@runCatching null
        // One call checks the binding and takes the hold, so a session that ends in between is
        // never replaced by a later one that cannot supply this file.
        val hold = manager.holdLeaseIfBound(
            providerId,
            com.music.spotui.plugin.host.media.PluginStreamBridge.GROWING_LEASE_MAX_MS,
        ) ?: return@runCatching null
        com.music.spotui.plugin.host.media.ProducerLease(hold)
    }.getOrNull()

    /** A cache-backed data source factory that writes through the shared playback cache. */
    private fun pluginCacheFactory(appContext: Context, upstream: DataSource.Factory): CacheDataSource.Factory {
        val cache = mediaCache(appContext)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(com.music.spotui.cache.PlaybackCache.sinkFactory(cache))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** True when an extension answered with an HLS playlist address. */
    private fun isHlsPluginStream(stream: StreamResult): Boolean =
        stream.transportType == PluginContract.TransportType.URL &&
            com.music.spotui.plugin.host.media.PluginStreamBridge.isHlsStream(stream.streamUrl, stream.audio?.mimeType)

    /** True when an extension answered with a DASH manifest (see `OrpheonDash`). */
    private fun isDashPluginStream(stream: StreamResult): Boolean =
        stream.transportType == PluginContract.TransportType.URL &&
            com.music.spotui.plugin.host.media.PluginStreamBridge.isDashStream(stream.streamUrl, stream.audio?.mimeType)

    /**
     * Media source for an extension's URL stream: HLS and DASH are read from their segments,
     * anything else as one progressive file. A DASH manifest arrives inline as a `data:` address
     * and is parsed here, so only its segments are requested over the network.
     */
    private fun pluginMediaSource(stream: StreamResult, mediaItem: MediaItem, factory: DataSource.Factory): MediaSource {
        // An error status from the extension's server hands over to the next source after one
        // retry instead of the player's long series of retries (see ExtensionStreamRetryPolicy).
        val retries = ExtensionStreamRetryPolicy()
        if (mediaItem.localConfiguration?.drmConfiguration != null || isHlsPluginStream(stream)) {
            return HlsMediaSource.Factory(factory).setLoadErrorHandlingPolicy(retries).createMediaSource(mediaItem)
        }
        if (isDashPluginStream(stream)) {
            val bytes = com.music.spotui.orpheon.OrpheonDash.bytesOf(stream.streamUrl)
            if (bytes != null) {
                val manifest = androidx.media3.exoplayer.dash.manifest.DashManifestParser()
                    .parse(android.net.Uri.parse("https://dash.manifest.invalid/"), java.io.ByteArrayInputStream(bytes))
                return androidx.media3.exoplayer.dash.DashMediaSource.Factory(factory)
                    .setLoadErrorHandlingPolicy(retries)
                    .createMediaSource(manifest, mediaItem)
            }
        }
        return ProgressiveMediaSource.Factory(factory).setLoadErrorHandlingPolicy(retries).createMediaSource(mediaItem)
    }

    /**
     * Keeps the opening of a FLAC or ALAC pipe stream that the playback cache does not store, so
     * the lossless check can read it (see [com.music.spotui.lossless.LosslessTap]). The stream is
     * registered under a result key made of the source, quality, track and the stream's announced
     * sample rate and bit depth, which stays the same when the song plays again. Other streams
     * get [upstream] unchanged.
     */
    private fun losslessTap(
        appContext: Context,
        upstream: DataSource.Factory,
        stream: StreamResult,
        source: Media3StreamSource,
        providerId: String,
        tier: String,
        query: String,
        song: SongsModel?,
    ): DataSource.Factory {
        if (stream.transportType != PluginContract.TransportType.PIPE_FD) return upstream
        val audio = stream.audio ?: return upstream
        if (!com.music.spotui.lossless.LosslessTap.wanted(audio.mimeType, audio.codec, audio.container)) return upstream
        val key = com.music.spotui.cache.PlaybackCache.extensionKey(
            providerId,
            tier,
            canonicalPluginTrackKey(query, song),
            "pipe:${audio.sampleRateHz}:${audio.bitDepth}",
        )
        return com.music.spotui.lossless.LosslessTap.wrap(appContext, upstream, source.mediaItem.localConfiguration?.uri, key)
    }

    private fun pluginMediaKey(
        query: String,
        provider: String,
        tier: String,
        stream: StreamResult,
        song: SongsModel? = songForQuery(query),
    ): String? {
        // A pipe stream has no seekable file behind it; it is cached only when the extension
        // names a stable key for the file it sends. The playback cache then holds the bytes the
        // player reads, so the lossless check can read them, and a later seekable copy of the
        // same file uses the same key.
        if (!stream.seekable && stream.transportType != PluginContract.TransportType.PIPE_FD) return null
        // An HLS playlist or a DASH manifest is read as many files, so it has no single cache key.
        if (isHlsPluginStream(stream) || isDashPluginStream(stream)) return null
        val canonicalTrack = canonicalPluginTrackKey(query, song)
        val asset = when (stream.transportType) {
            PluginContract.TransportType.URL ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: stream.streamUrl?.takeIf { it.isNotBlank() }
                    ?: return null
            PluginContract.TransportType.SEEKABLE_FD ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: com.music.spotui.cache.PlaybackCache.externalAssetKey(
                        provider,
                        tier,
                        canonicalTrack.removePrefix(SPOTIFY_TRACK_PREFIX),
                    )
            PluginContract.TransportType.PIPE_FD ->
                stream.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)?.takeIf { it.isNotBlank() }
                    ?: return null
            else -> return null
        }
        return com.music.spotui.cache.PlaybackCache.extensionKey(provider, tier, canonicalTrack, asset)
    }

    private fun recentPluginStream(
        context: Context,
        query: String,
        provider: String,
        tier: String,
        completeOnly: Boolean = false,
    ): StreamResult? {
        if (!isSpotifyPlaybackCacheEnabled(context)) return null
        val cache = mediaCache(context)
        val song = songForQuery(query)
        val canonicalTrack = canonicalPluginTrackKey(query, song)
        val stream = recentPluginUrls.get(Triple(canonicalTrack, provider, tier))
            ?: recentPluginUrls.get(Triple(query, provider, tier))
        if (stream != null) {
            val key = pluginMediaKey(query, provider, tier, stream, song) ?: return null
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (length > 0L && cache.isCached(key, 0L, length)) return stream
            val fresh = stream.expiresAtEpochMs > System.currentTimeMillis() + 30_000L
            if (!completeOnly && fresh && cache.isCached(key, 0L, 128L * 1024L)) return stream
        }
        // Persistent playback-cache start for Orpheon extensions. After an app or device restart
        // the in-memory address list above is empty, but the media cache still holds the bytes.
        // A still-valid verified address from the provider is used directly; otherwise, when at
        // least the opening of the song is cached, playback starts from the cache at once and the
        // address is resolved when playback reaches the first byte that is not cached.
        if (provider.startsWith("orpheon.")) {
            val trackId = song?.spotifyTrackId?.takeIf { it.isNotBlank() }
                ?: canonicalTrack.removePrefix(SPOTIFY_TRACK_PREFIX)
            val extId = provider.removePrefix("orpheon.")
            val asset = "$extId|$trackId|${com.music.spotui.orpheon.OrpheonTracks.quality(tier)}"
            val key = com.music.spotui.cache.PlaybackCache.extensionKey(provider, tier, canonicalTrack, asset)
            val prefix = com.music.spotui.cache.PlaybackCache.cachedPrefixBytes(context, key)
            val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
            if (completeOnly) {
                if (length <= 0L || prefix < length) return null
            } else if (prefix < com.music.spotui.cache.PlaybackCache.INSTANT_START_BYTES) return null
            if (song != null && (length <= 0L || prefix < length)) {
                val verified = com.music.spotui.orpheon.OrpheonRuntime.streamProvider(provider)
                    ?.cachedStream(PluginRoutes.descriptor(song, tier, pinned = false))
                if (verified != null && verified.transportType == PluginContract.TransportType.URL) return verified
            }
            val extras = android.os.Bundle().apply {
                putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, asset)
            }
            return StreamResult(
                transportType = PluginContract.TransportType.URL,
                streamUrl = "https://${com.music.spotui.cache.DeferredStreamDataSource.PLACEHOLDER_HOST}/${Uri.encode(asset)}",
                seekable = true,
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
                audio = com.music.spotui.plugin.api.v1.AudioMetadata(
                    mimeType = "audio/flac",
                    container = "flac",
                    codec = "flac",
                    lossless = true,
                    contentLengthBytes = length,
                ),
                extras = extras,
            )
        }
        // Persistent playback-cache start for external extensions (such as NoteBurner or YouTube).
        // When the track bytes are already held in PlaybackCache, playback starts immediately
        // without spawning or binding the extension process; uncached tails resolve lazily on demand.
        val trackId = song?.spotifyTrackId?.takeIf { it.isNotBlank() }
            ?: canonicalTrack.removePrefix(SPOTIFY_TRACK_PREFIX)
        if (trackId.isNotBlank()) {
            val keyPrefix = com.music.spotui.cache.PlaybackCache.extensionKey(provider, tier, canonicalTrack, "")
            val preferredAsset = com.music.spotui.cache.PlaybackCache.externalAssetKey(provider, tier, trackId)
            val asset = com.music.spotui.cache.PlaybackCache.cachedExtensionAsset(
                keys = runCatching { cache.keys }.getOrDefault(emptySet()),
                keyPrefix = keyPrefix,
                preferredAsset = preferredAsset,
            ) { candidateKey ->
                if (completeOnly) com.music.spotui.cache.PlaybackCache.isFullyCached(context, candidateKey)
                else com.music.spotui.cache.PlaybackCache.hasInstantStart(context, candidateKey)
            }
            if (asset != null) {
                val key = keyPrefix + asset
                val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                val mime = com.music.spotui.cache.PlaybackCache.streamMimeType(context, key) ?: "audio/mp4"
                val container = com.music.spotui.cache.PlaybackCache.streamContainer(context, key) ?: "m4a"
                val quality = com.music.spotui.cache.PlaybackCache.streamQualityLabel(context, key) ?: "Cached"
                val extras = android.os.Bundle().apply {
                    putString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY, asset)
                }
                return StreamResult(
                    transportType = PluginContract.TransportType.URL,
                    streamUrl = "https://${com.music.spotui.cache.DeferredStreamDataSource.PLACEHOLDER_HOST}/${Uri.encode(asset)}",
                    seekable = true,
                    expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
                    audio = com.music.spotui.plugin.api.v1.AudioMetadata(
                        mimeType = mime,
                        container = container,
                        qualityLabel = quality,
                        contentLengthBytes = length,
                    ),
                    extras = extras,
                )
            }
        }
        return null
    }

    private suspend fun findCompleteCachedStream(
        context: Context,
        query: String,
        song: SongsModel,
        preferredTier: String,
        pinnedProviderId: String?,
        excluded: Set<String>,
    ): ResolvedPlayback? {
        if (!isSpotifyPlaybackCacheEnabled(context)) return null
        val host = PluginRoutes.host() ?: return null
        val tiers = listOf(preferredTier, PluginContract.Quality.LOSSLESS, PluginContract.Quality.HIGH,
            PluginContract.Quality.DATA_SAVER).distinct()
        for (tier in tiers) {
            host.dispatcher.resolveCachedPlayback(
                track = PluginRoutes.descriptor(song, tier, pinned = pinnedProviderId != null),
                pinnedProviderId = pinnedProviderId,
                excludedProviderIds = excluded,
                cachedStream = { provider, _ -> recentPluginStream(context, query, provider, tier, completeOnly = true) },
            )?.let { return it }
        }
        return null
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
        ) return OfflineSource(com.music.spotui.ui.plugins.ProviderOrderStateHolder.DIRECT_DISPLAY_NAME, null)
        if (!PluginRoutes.streamRouted()) return null
        val resolved = findCompleteCachedStream(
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
     * Continues [song] from the automatic order after the source chosen for it, [providerId],
     * could not play it on a working connection. The song keeps its position, and the source that
     * takes over is named in a notice when it starts.
     */
    private fun giveWayFromPin(appContext: Context, query: String, song: SongsModel, token: Long, providerId: String) {
        Log.i(TAG, "source chosen for '${song.title}' ($providerId) could not play it; continuing with the automatic order")
        pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(providerId)
        pinGaveWay = query to providerId
        lastPinnedFailure = null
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
        lastPinnedFailure = (error as? PluginHostError.PinnedUnavailable)
            ?.userMessage?.takeIf { pinned && it.isNotBlank() }
            ?.let { query to it }
        if (rateLimited) Log.i(TAG, "plugin playback refused for too many requests; staying on $query")
        failTerminally(
            appContext,
            query,
            allowQueueAdvance = !(pinned && listenerChosenRequest == query) && !rateLimited,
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

    private fun resolveYtQuality(query: String): String {
        val cached = qualityCache[query]
        if (cached != null) return cached
        val normalized = when (sourceCache[query]) {
            "flac" -> "FLAC"
            "lossless" -> "Lossless"
            else -> qualityCache[query] ?: "High (128 kbps)"
        }
        qualityCache[query] = normalized
        return normalized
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
                val resolvedUrl = resolveStreamUrl(nextSong.url, appContext, true)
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
        Log.d(TAG, "continuing in Spotify context ${playbackContext.kind}:${playbackContext.id} completed=$completedTrackId next=${nextSong.spotifyTrackId} index=$nextIndex")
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

    /** The last server song that could not be resolved and the extension's reason, for [showCouldNotPlay]. */
    @Volatile
    private var lastServerFailure: Pair<String, String>? = null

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
        val resolved = withContext(Dispatchers.IO) { com.music.spotui.library.ServerLibrary.resolve(query) }
        if (!isCurrentPlaybackRequest(query, token)) return
        val stream = resolved.getOrElse { error ->
            Log.w(TAG, "server song not playable: ${error.message}")
            lastServerFailure = query to (error.message ?: "")
            failTerminally(appContext, query, networkFailure = NetworkNotice.isOffline(appContext))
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
            .setCustomCacheKey(com.music.spotui.library.ServerLibrary.cacheKey(query))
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
        p.setMediaSource(ProgressiveMediaSource.Factory(pluginCacheFactory(appContext, upstream)).createMediaSource(mediaItem))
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
     * Shows the programme title that the station sends with its stream (ICY "StreamTitle") as the
     * artist line while [query] plays on [p]. The listener removes itself once another request is
     * playing.
     */
    private fun watchRadioTitles(p: ExoPlayer, query: String, token: Long, station: com.music.spotui.plugin.api.v1.RadioStation) {
        val songId = boundState?.songId?.value ?: return
        p.addListener(object : Player.Listener {
            override fun onMetadata(metadata: androidx.media3.common.Metadata) {
                if (!isCurrentPlaybackRequest(query, token)) {
                    p.removeListener(this)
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
        })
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
                if (restorePoint.storedTarget(restorePreferences(), query) <= 0L) {
                    val resume = com.music.spotui.podcast.PodcastProgress.resumePosition(appContext, episodeId, song.durationMs.toLong())
                    if (resume > 0L) setRestorePoint(query, resume)
                }
                val started = com.music.spotui.stream.ProtectedSpotify.beginEpisode(
                    appContext, query, song, token, episodeId, copy.url, copy.fileId, length,
                )
                if (started) {
                    Log.i(TAG, "episode $episodeId plays the service's copy")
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
        Log.w(TAG, "no playable audio for episode $episodeId")
        com.music.spotui.update.AppNotice.show(
            com.music.spotui.stream.Lang.t("This episode has no audio file that can be played here"),
            com.music.spotui.update.AppNoticeKind.WARNING,
            com.music.spotui.update.AppNotice.LONG_MS,
        )
        failTerminally(appContext, query)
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
        val url = runCatching { com.music.spotui.audiobook.FreeAudiobooks.chapterUrl(appContext, query) }.getOrNull()
        if (!isCurrentPlaybackRequest(query, token)) return
        if (url == null) {
            Log.w(TAG, "no recording address for $query")
            failTerminally(appContext, query, networkFailure = NetworkNotice.isOffline(appContext))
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
            ?: com.music.spotui.podcast.PodcastProgress.resumePosition(appContext, key, song?.durationMs?.toLong() ?: 0L)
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
        videoAudioPlayer = p
        markPlayerLocality(p, isLocal = false)
        // The picture is held to this player's position, which hardware offload reports in steps.
        applyAudioOffload(appContext, p, promoting = false)
        SoundFx.prepareTrack(appContext, p, song)
        // The sound is read with the headers of the client that issued the address and in
        // bounded ranges, as YouTube's media servers expect; the player's default source sends
        // its own user agent and one open-ended request, which those servers refuse.
        val source = com.music.spotui.video.RangedReadDataSource.youTubeFactory(streams.audioHeaders, streams.rangeBytes)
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
     * connection like any stream and keeps video mode; any other failure ends video mode and the
     * song plays from its usual source at the same moment. Returns whether the error was handled.
     */
    private fun handleMusicVideoError(owner: ExoPlayer, error: PlaybackException): Boolean {
        val token = videoAudioToken
        if (token < 0L || token != currentRequestToken) return false
        val query = currentRequest
        val context = appCtx ?: return false
        videoAudioToken = -1L
        resolvedNativeRequest = null
        val reached = runCatching { owner.currentPosition }.getOrDefault(0L)
        if (NetworkNotice.isOffline(context) || PlaybackRecoveryPolicy.isNetworkPlaybackException(error)) {
            if (reached > 1_500L) setRestorePoint(query, reached)
            lastFailureWasNetwork = true
            failTerminally(context, query, allowQueueAdvance = false, networkFailure = true)
            return true
        }
        val resume = com.music.spotui.video.MusicVideoMode.failed(query, reached)
        Log.w(TAG, "music video sound failed (${error.errorCodeName}) at $reached ms; playing the song from $resume ms")
        handOverStart(query, resume)
        markNextPlayOrigin("video")
        playSong(query, context)
        return true
    }

    // ---- Version switch blend ----

    /** Longest wait for the other version to start playing in the new player. */
    private const val BLEND_START_TIMEOUT_MS = 15_000L

    /** Length of the crossfade between the two versions, after BitChord's version swap. */
    private const val BLEND_MS = 550L

    /** A new player this far from the outgoing sound's matching moment is moved before the blend. */
    private const val BLEND_ALIGN_SLACK_MS = 90L

    /** The player whose position a music video's picture follows: the video's sound, wherever it plays. */
    fun musicVideoClock(): ExoPlayer? = if (blendHolderCarriesVideo) blendHolder ?: player else player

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
     * the outgoing sound's moment and blended in over [BLEND_MS] with equal-power gains. Returns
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
        com.music.spotui.lossless.LosslessCheck.activePlayerChanged(fresh)
        currentPlayerFilter = bundle.filter
        currentPlayerVisualizer = bundle.visualizer
        PlayerVolume.holdAllBut(old)
        PlayerVolume.exo(fresh, 1f)
        handOverStart(query, map(old.currentPosition + 400L))
        markNextPlayOrigin("video")
        blendStartPending = true
        playSong(query, app)
        blendStartPending = false
        Log.i(TAG, "version switch: waiting for the ${if (toVideo) "video" else "song"} to start")

        // Wait until the new version plays, keeping it silent meanwhile.
        var lastPosition = -1L
        val started = withTimeoutOrNull(BLEND_START_TIMEOUT_MS) {
            var result: Boolean? = null
            while (result == null) {
                val now = player
                if (blendHolder !== old || currentRequest != query) {
                    result = false
                } else if (old.playbackState == Player.STATE_ENDED) {
                    result = true
                } else if (now != null && now !== old) {
                    // A start path may set the volume directly; the hold applies again.
                    if (now.volume > 0.001f) PlayerVolume.exo(now, 1f)
                    val position = now.currentPosition
                    if (now.isPlaying && lastPosition >= 0L && position > lastPosition) result = true
                    lastPosition = if (now.isPlaying) position else -1L
                }
                if (result == null) delay(16L)
            }
            result
        } == true
        val incoming = player
        if (!started || blendHolder !== old || incoming == null || incoming === old || currentRequest != query) {
            Log.w(TAG, "version switch abandoned (started=$started)")
            if (blendHolder === old) releaseBlendHolder(app)
            return false
        }

        // Move the new version to the outgoing sound's moment once, as BitChord does after its
        // standby starts.
        val target = map(old.currentPosition)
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
        onPlayerSwapped?.invoke(incoming)
        com.music.spotui.connect.ConnectManager.watchPlayer(incoming)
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
        runCatching {
            incoming.setAudioAttributes(buildAudioAttributes(), PlayAlongside.focus(true))
            incoming.setHandleAudioBecomingNoisy(true)
        }
        releaseBlendHolder(app)
        com.music.spotui.connect.ConnectManager.notifyPlaybackChanged()
        Log.i(TAG, "version switch: now playing the ${if (toVideo) "video" else "song"}")
        return true
    }

    /**
     * Ends the outgoing sound of a version switch: a Direct session is parked or finished as
     * after a crossfade, any other player is stopped and released, and the stream source it read
     * from is closed. Main thread.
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
        val query = blendHolderQuery
        val detached = blendHolderDirect
        blendHolderDirect = null
        if (videoAudioPlayer === holder) videoAudioPlayer = null
        val parked = context != null && runCatching {
            PlaybackStart.finishOrParkCrossfadedDirect(context, detached, query)
        }.getOrDefault(false)
        if (!parked) {
            if (context != null) runCatching { PlaybackStart.DirectPcmTap.onTrackStopping(holder, context, query) }
            PlaybackStart.forgetPlayer(holder)
            releaseSeekOffloadHold(holder)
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
        val restorePos = takeRestorePosition(query).takeIf { it > 0L }
            ?: com.music.spotui.podcast.PodcastProgress.resumePosition(context, episodeId, song?.durationMs?.toLong() ?: 0L)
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
        currentQuality = resolveYtQuality(query)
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
        if (resolvedNativeRequest != (token to item.mediaId) || userPausedRequestToken == token) return
        val query = currentRequest
        val context = appCtx ?: return
        val position = runCatching { owner.currentPosition }.getOrDefault(0L)
        if (position > 1_500L) setRestorePoint(query, position)
        val networkErr = PlaybackRecoveryPolicy.isNetworkPlaybackException(error)
        if (NetworkNotice.isOffline(context) || networkErr) {
            if (networkErr) lastFailureWasNetwork = true
            failTerminally(context, query, networkFailure = true)
            return
        }
        val url = item.localConfiguration?.uri?.toString() ?: return
        val expired = generateSequence(error.cause) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode in setOf(401, 403, 404, 410)
        if (expired && streamCache.remove(query, url)) {
            sourceCache.remove(query)
            qualityCache.remove(query)
        }
        if (!expired || refreshedStreamToken == token) {
            failTerminally(context, query, networkFailure = NetworkNotice.isPoorOrOffline(context))
            return
        }
        refreshedStreamToken = token
        resolvedNativeRequest = null
        if (position > 0L) setRestorePoint(query, position)
        Log.w(TAG, "Refreshing rejected playback URL for $query")
        watchStart(context, query, token, fallbackAttempt = true)
        scope.launch(Dispatchers.Main) {
            try {
                val refreshed = resolveStreamUrl(query, context, true)
                if (owner === player) startResolvedStream(owner, query, songForQuery(query), token, refreshed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Refreshing playback URL failed for $query", e)
                val netErr = PlaybackRecoveryPolicy.isNetworkThrowable(e) || NetworkNotice.isPoorOrOffline(context)
                if (isCurrentPlaybackRequest(query, token) && userPausedRequestToken != token) {
                    failTerminally(context, query, networkFailure = netErr)
                }
            }
        }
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
        if (!PluginRoutes.streamRouted()) {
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
        startWatchdog?.cancel()
        pluginResolveJob?.cancel()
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
        val offline = NetworkNotice.isOffline(appContext)
        val poorOrOffline = offline || NetworkNotice.isPoorOrOffline(appContext)
        val isNetworkCause = offline || networkFailure || lastFailureWasNetwork
        val blockedByProvider = !offline && PlaybackStart.isRateLimitOrLicenseFailure(appContext, query)
        if (blockedByProvider) {
            val msg = "Stopping on current track after rate-limit or license refusal for $query (skip cascade prevented)"
            Log.w(TAG, msg)
            PlaybackStart.recordDiagnostic(appContext, msg)
        }
        val isLocalFile = query.startsWith("content://") ||
            query.startsWith("file://") ||
            query.startsWith(".file")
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
                blockedByProvider = blockedByProvider,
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
        if (PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = allowQueueAdvance && !userPaused && !radio && !pinnedChoice,
                offlineOrPoorNetwork = poorOrOffline,
                blockedByProvider = blockedByProvider,
                networkOrTimeoutFailure = isNetworkCause,
                recoveringSelectedTrack = networkRecoveryActive,
            ) && skipPastFailure(appContext, query)
        ) {
            return
        }
        cancelNetworkRecovery()
        boundState?.updatePlayingState(false)
        nativePlayingChanged?.invoke(false)
        if (blockedByProvider && waitForRateLimitToken == token) {
            waitForRateLimitToken = -1L
            val waitingToken = currentRequestToken
            val delayMs = PlaybackStart.backoffRemainingMs().coerceAtLeast(1L)
            awaitingStart = true
            Log.i(TAG, "Waiting ${delayMs}ms for Direct cooldown on the selected track")
            if (PlaybackStart.isHttpRateLimited()) {
                val title = songForQuery(query)?.title.orEmpty()
                if (isAppForeground()) {
                    PlaybackStart.notifyDirectRateLimited(true, false, true)
                } else {
                    postRateLimitNotification(appContext, title, PlaybackStart.backoffRemainingSeconds(), waitingToRetry = true)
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
        showCouldNotPlay(appContext, query, songForQuery(query)?.title.orEmpty(), offline)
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
     * Keeps the selected track and its position through connection loss. On validated networks,
     * automatic retries are bounded until the user retries or Android validates a new connection.
     * [resumePositionMs] (see [retryPositionFor]) becomes the request's restore point and held
     * start target; a seek during the wait replaces the target, and the retry starts from
     * whatever target is held then.
     */
    private fun beginNetworkRecovery(
        appContext: Context,
        query: String,
        waitingToken: Long,
        resumePositionMs: Long,
    ) {
        val effectivePos = if (resumePositionMs > 1_500L) resumePositionMs else 0L
        setRestorePoint(query, effectivePos)
        restorePoint.holdStart(query, effectivePos)
        networkRecoveryActive = true
        holdingFailedTrack = true
        awaitingStart = false
        boundState?.updatePreparingState(false)
        boundState?.updatePlayingState(false)
        nativePlayingChanged?.invoke(false)
        networkRecoveryJob?.cancel()
        networkRecoveryJob = scope.launch(Dispatchers.Main) {
            val network = NetworkNoticeStore.state
            NetworkNotice.refreshConnectivity()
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
                val delayMs = PlaybackRecoveryPolicy.recoveryDelayMs(networkRecoveryAttempt)
                val change = if (delayMs == null) {
                    connectionWaitState.value = ConnectionWait.RETRY_AVAILABLE
                    network.first { it.offline || it.connectivityGeneration != snapshot.connectivityGeneration }
                } else {
                    connectionWaitState.value = ConnectionWait.RETRYING
                    withTimeoutOrNull(delayMs) {
                        network.first { it.offline || it.connectivityGeneration != snapshot.connectivityGeneration }
                    }
                }
                if (change?.offline == true) continue
                networkRecoveryAttempt = if (change == null) networkRecoveryAttempt + 1 else 0
                break
            }
            networkRecoveryJob = null
            if (!isCurrentPlaybackRequest(query, waitingToken) || userPausedRequestToken == waitingToken) {
                return@launch
            }
            Log.i(TAG, "Retrying '$query' after a connection interruption at ${restorePoint.startTarget(query)} ms")
            pluginFailedProviders.remove(query)
            pinGaveWay = null
            pluginStreamReopened = null
            markNextPlayOrigin("network-recovery")
            playSong(query, appContext)
        }
    }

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
        val index = queue.indexOfFirst { it.url == query }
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
                showCouldNotPlay(appContext, query, queue[index].title)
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
     * Tells the user that [title] could not be played. The foreground app shows an in-app message.
     * In the background, the failure is posted as a silent notification. Must run on the main thread.
     */
    private fun showCouldNotPlay(appContext: Context, query: String, title: String, offline: Boolean = false) {
        if (com.music.spotui.net.DataMode.offlineNow() && !com.music.spotui.library.ServerLibrary.isServer(query)) {
            // Offline mode is the listener's choice: the song simply has no copy on the phone.
            if (isAppForeground()) {
                com.music.spotui.update.AppNotice.show(
                    if (title.isBlank()) {
                        com.music.spotui.stream.Lang.t("This song isn't saved for offline")
                    } else {
                        com.music.spotui.stream.Lang.t("{} isn't saved for offline").replace("{}", title)
                    },
                    com.music.spotui.update.AppNoticeKind.INFO,
                )
            }
            return
        }
        if (com.music.spotui.library.ServerLibrary.isServer(query)) {
            // A server song names the extension's reason, for example a refused sign-in.
            val reason = lastServerFailure?.takeIf { it.first == query }?.second?.ifBlank { null }
            lastServerFailure = null
            if (isAppForeground()) {
                com.music.spotui.update.AppNotice.show(
                    reason ?: com.music.spotui.stream.Lang.t(
                        if (offline) "Your server can't be reached without a connection" else "Your server did not play this song",
                    ),
                    com.music.spotui.update.AppNoticeKind.WARNING,
                    com.music.spotui.update.AppNotice.LONG_MS,
                )
            } else {
                postCouldNotPlayNotification(appContext, title)
            }
            return
        }
        if (com.music.spotui.radio.RadioDirectory.isRadio(query)) {
            // A station that did not start leaves the recently played list and names the cause.
            com.music.spotui.radio.RadioDirectory.forget(appContext, query)
            if (isAppForeground()) {
                com.music.spotui.update.AppNotice.show(
                    com.music.spotui.stream.Lang.t(
                        if (offline) "Live radio needs an internet connection" else "This station isn't available right now",
                    ),
                    com.music.spotui.update.AppNoticeKind.WARNING,
                    com.music.spotui.update.AppNotice.LONG_MS,
                )
            } else {
                postCouldNotPlayNotification(appContext, title)
            }
            return
        }
        // Optional providers decline independently. Offer sign-in only for the source pinned to this track.
        val pinnedSong = songForQuery(query)
        // A chosen source that already gave way to the automatic order is not offered again.
        val pin = pinnedSong?.let { activePin(appContext, query, it) } ?: PluginRoutes.Pin.None
        val pinnedProvider = pin as? PluginRoutes.Pin.Host
        val signIn = com.music.spotui.extensions.ExtensionEvents.lastSignInNeeded.value
            ?.takeIf { !offline && it.trackKey == query && it.extensionId == pinnedProvider?.providerId }
            ?.takeIf { !com.music.spotui.plugins.SpotishitPlugins.signInWouldNotHelp(appContext, it.extensionId) }
        val directRateLimited = !offline && PlaybackStart.isHttpRateLimited()
        // A pinned source's own reason, for example "Lossless FLAC has no stream for this song".
        val pinnedReason = lastPinnedFailure?.takeIf { it.first == query && pinnedProvider != null }?.second
        lastPinnedFailure = null
        if (isAppForeground()) {
            if (signIn == null && pin !is PluginRoutes.Pin.None && pinnedSong != null && !directRateLimited && !offline) {
                // The song has a source chosen under This song and that source did not play it.
                // The button removes the choice and starts the song with the automatic order.
                // The reason can be the source's own text, so it is shown in the app's language.
                com.music.spotui.update.NoticeTranslator.show(
                    appContext,
                    pinnedReason ?: com.music.spotui.stream.Lang.t("The source chosen for this song couldn't play it"),
                    com.music.spotui.update.AppNoticeKind.WARNING,
                    // Longer than other warnings, so there is time to reach the button.
                    PINNED_FAILURE_NOTICE_MS,
                    com.music.spotui.stream.Lang.t("Use automatic"),
                ) {
                    PluginRoutes.clearPin(appContext, pinnedSong)
                    pluginFailedProviders.remove(query)
                    play()
                }
                return
            }
            if (signIn != null) {
                com.music.spotui.extensions.ExtensionEvents.emit(
                    com.music.spotui.extensions.ExtensionEvent.PlaybackSignInPrompt(
                        extensionId = signIn.extensionId,
                        extensionName = signIn.extensionName,
                    ),
                )
            } else if (directRateLimited) {
                PlaybackStart.notifyDirectRateLimited(false, false, true)
            } else if (!offline && com.music.spotui.stream.DirectDeviceVerdict.unavailable(appContext) &&
                !PluginRoutes.streamRouted()
            ) {
                // Direct is declined on this device and nothing else can stream, so every song
                // would fail the same way. The message says so and points to the extensions.
                com.music.spotui.extensions.ExtensionEvents.emit(com.music.spotui.extensions.ExtensionEvent.NoSourceOnDevice)
            } else {
                com.music.spotui.extensions.ExtensionEvents.emit(com.music.spotui.extensions.ExtensionEvent.PlaybackUnavailable)
            }
        } else if (directRateLimited) {
            postRateLimitNotification(appContext, title, PlaybackStart.backoffRemainingSeconds(), waitingToRetry = false)
        } else {
            postCouldNotPlayNotification(appContext, title)
        }
    }

    /** Returns true when the app has a visible activity. A playing foreground service alone does not count. */
    private fun isAppForeground(): Boolean {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    /**
     * Posts a silent notification informing the user that Direct playback failed or is waiting
     * because the provider returned an HTTP 429 rate-limit response.
     */
    private fun postRateLimitNotification(
        appContext: Context,
        title: String,
        retryAfterSeconds: Int,
        waitingToRetry: Boolean,
    ) {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(PLAYBACK_ERROR_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    PLAYBACK_ERROR_CHANNEL,
                    Lang.view("Playback problems"),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val waitText = when {
            retryAfterSeconds <= 0 -> null
            retryAfterSeconds < 60 -> "${retryAfterSeconds}s"
            retryAfterSeconds % 60 == 0 -> "${retryAfterSeconds / 60}m"
            else -> "${retryAfterSeconds / 60}m ${retryAfterSeconds % 60}s"
        }
        val detail = when {
            waitingToRetry && waitText != null -> "Retrying in $waitText"
            waitingToRetry -> "Waiting to retry"
            waitText != null -> "Try again in $waitText or switch to another extension"
            else -> "Try again shortly or switch to another extension"
        }
        val content = if (title.isNotBlank()) "$title — $detail" else detail
        val notification = NotificationCompat.Builder(appContext, PLAYBACK_ERROR_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(Lang.view("Direct playback rate-limited"))
            .setContentText(content)
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        manager.notify(PLAYBACK_ERROR_NOTIFICATION_ID, notification)
    }

    /**
     * Posts the "Couldn't play this track" notice. The notification uses a fixed id, so a later failure
     * replaces an earlier one instead of stacking. Without the notification permission the system drops it.
     */
    private fun postCouldNotPlayNotification(appContext: Context, title: String) {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(PLAYBACK_ERROR_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    PLAYBACK_ERROR_CHANNEL,
                    Lang.view("Playback problems"),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val notification = NotificationCompat.Builder(appContext, PLAYBACK_ERROR_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(Lang.view("Couldn't play this track"))
            .setContentText(title.ifBlank { "Spotishit" })
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        manager.notify(PLAYBACK_ERROR_NOTIFICATION_ID, notification)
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
        val from = queue.indexOfFirst { it.url == failedQuery }
        if (from < 0) return false
        PlaybackTransitionGuard.refresh(appContext)
        val next = PlaybackTransitionGuard.adjacent(
            queue, queue[from].id, from, true, true, setOf(queue[from].id), wrap = state.repeatList,
        ) ?: return false
        // A copy that is listed but does not play would otherwise send playback round the list.
        if (consecutiveFailureSkips >= MAX_CONSECUTIVE_FAILURE_SKIPS) {
            consecutiveFailureSkips = 0
            return false
        }
        consecutiveFailureSkips += 1
        Log.i(TAG, "Offline mode: ${queue[from].title} has no copy on the phone; playing ${next.song.title}")
        if (isAppForeground()) {
            val skipped = queue[from].title
            com.music.spotui.update.AppNotice.show(
                if (skipped.isBlank()) {
                    com.music.spotui.stream.Lang.t("This song isn't saved for offline")
                } else {
                    com.music.spotui.stream.Lang.t("{} isn't saved for offline").replace("{}", skipped)
                },
                com.music.spotui.update.AppNoticeKind.INFO,
            )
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
     * for [failedQuery] or when no such row is left, so the caller stops.
     */
    private fun skipPastFailure(appContext: Context, failedQuery: String): Boolean {
        val skip = PlaybackTransitionGuard.refresh(appContext)
        val state = boundState ?: return false
        val queue = state.queue.value
        val failed = queue.firstOrNull { it.url == failedQuery } ?: return false
        failedQueueIds.add(failed.id)
        PlaybackTransitionGuard.noteFailed(failed.id)
        val selection = PlaybackTransitionGuard.afterFailure(queue, failed.id, state.songIndex.value, failedQueueIds, skip)
            ?: return false
        if (selection.song.id in failedQueueIds) return false
        if (consecutiveFailureSkips >= MAX_CONSECUTIVE_FAILURE_SKIPS) {
            val msg = "Stopping after ${consecutiveFailureSkips + 1} songs in a row could not start; " +
                "not skipping further (last: $failedQuery)"
            Log.w(TAG, msg)
            PlaybackStart.recordDiagnostic(appContext, msg)
            consecutiveFailureSkips = 0
            return false
        }
        consecutiveFailureSkips += 1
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

    private fun buildMediaItem(streamUrl: String, mimeType: String?, identity: NativePlaybackIdentity? = null): MediaItem {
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

    fun webPlaybackActive(): Boolean {
        if (ProtectedOwnership.nativeOwns()) return false
        return SpotifyWebPlayer.ownsPlayback || SpotifyWebPlayer.isAudible
    }

    private fun buildAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.CONTENT_TYPE_MUSIC)
        .build()

    /** Compressed audio queued in an offloaded audio track; see [RenderersFactoryShim.buildAudioSink]. */
    private const val OFFLOAD_BUFFER_DURATION_US = 15_000_000

    /** Offload buffer length, in playing time, when the stream reports its bitrate. */
    private const val OFFLOAD_BUFFER_PLAYING_US = 8_000_000L

    /**
     * Sizes offloaded audio tracks by the stream's own bitrate.
     *
     * Media3 sizes an offload buffer from the codec's highest possible bitrate, so a 15 s
     * setting holds 40 s or more of a typical 256 kbit/s AAC stream. The renderer lets the
     * playback thread sleep only while that buffer is full, and the player keeps 15 s of
     * streamed audio (10 s for local files) ahead of the playback position, so a buffer larger
     * than that could not stay full and the thread stayed awake for long stretches of every
     * song. With a known bitrate the buffer holds [OFFLOAD_BUFFER_PLAYING_US] of audio, which
     * the player can always keep full. Other output modes, and streams with no bitrate, use
     * the Media3 sizing.
     */
    private class OffloadBufferSizeProvider : androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider(
        androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider.Builder()
            .setOffloadBufferDurationUs(OFFLOAD_BUFFER_DURATION_US),
    ) {
        override fun get1xBufferSizeInBytes(
            minBufferSizeInBytes: Int,
            encoding: Int,
            outputMode: Int,
            pcmFrameSize: Int,
            sampleRate: Int,
            bitrate: Int,
        ): Int {
            val standard = super.get1xBufferSizeInBytes(
                minBufferSizeInBytes, encoding, outputMode, pcmFrameSize, sampleRate, bitrate,
            )
            if (outputMode != DefaultAudioSink.OUTPUT_MODE_OFFLOAD || bitrate <= 0) return standard
            val sized = OFFLOAD_BUFFER_PLAYING_US * bitrate / 8L / 1_000_000L
            if (sized <= 0L) return standard
            return minOf(standard.toLong(), sized).toInt()
        }
    }

    private class RenderersFactoryShim(
        context: Context,
        val filter: CrossfadeFilterAudioProcessor,
        val visualizer: BeatVisualizerAudioProcessor,
    ) : DefaultRenderersFactory(context) {
        override fun buildAudioRenderers(
            context: Context,
            outAudioChannelCount: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableAudioTrackPlaybackParams: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<androidx.media3.exoplayer.Renderer>,
        ) {
            super.buildAudioRenderers(
                context,
                outAudioChannelCount,
                mediaCodecSelector,
                enableAudioTrackPlaybackParams,
                audioSink,
                eventHandler,
                eventListener,
                out,
            )
            PlaybackFfmpeg.add(out, eventHandler, eventListener, audioSink)
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatAudio: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
            val sink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatAudio)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioOffloadSupportProvider(DefaultAudioOffloadSupportProvider(context))
                // Media3 queues up to 50 s of compressed audio in an offloaded track. Once a song
                // has been written to the end, the playback thread checks every 10 ms until the
                // track has played out, so that final stretch kept a core busy for up to 50 s per
                // song. A shorter buffer still lets the processor sleep for seconds between
                // refills; see OffloadBufferSizeProvider.
                .setAudioTrackBufferSizeProvider(OffloadBufferSizeProvider())
                .setAudioProcessorChain(SoundFx.chain(filter, visualizer))
                .build()
            // Bit-perfect USB output asks for a matching mixer before each output opens, while it
            // is on; otherwise the wrapper only passes every call on.
            return com.music.spotui.audio.BitPerfect.wrap(context, sink)
        }

        override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
            return ProtectedCodec.adapterFactory(super.getCodecAdapterFactory()) as MediaCodecAdapter.Factory
        }
    }

    private val playerIsLocalSource = java.util.WeakHashMap<ExoPlayer, Boolean>()
    private val playerIsDirect = java.util.WeakHashMap<ExoPlayer, Boolean>()

    private fun isLocalUriString(pathOrUrl: String?): Boolean {
        if (pathOrUrl.isNullOrBlank()) return false
        return pathOrUrl.startsWith("/") ||
            pathOrUrl.startsWith("file://") ||
            pathOrUrl.startsWith("content://")
    }

    /** Records whether [target] reads from local storage/cache and updates its wake lock mode. */
    @JvmStatic
    fun markPlayerLocality(target: ExoPlayer?, isLocal: Boolean) {
        if (target == null) return
        synchronized(playerIsLocalSource) {
            playerIsLocalSource[target] = isLocal
        }
        val active = target === player || target === secondaryPlayer
        val wakeMode = AudioOffloadPolicy.recommendedWakeMode(isActivePlayer = active, isLocalSource = isLocal)
        runCatching { target.setWakeMode(wakeMode) }
    }

    private fun isCrossfadeDjActiveOrConfigured(): Boolean {
        if (isCrossfading) return true
        val ctx = appCtx ?: return false
        return transitionsShapeSound(ctx)
    }

    /**
     * True when blends are on (Crossfade or Automix) and the chosen transition style changes the
     * sound of the songs (filters, echo, tape stop). Each player's transition processor then stays
     * in its audio chain, and hardware offload stays off, so the effect can be applied when the
     * blend starts.
     */
    private fun transitionsShapeSound(ctx: Context): Boolean {
        val blends = getCrossfadeMs(ctx) > 0 || com.music.spotui.automix.Automix.metering
        return blends && (isCrossfadeDjMode(ctx) || com.music.spotui.automix.Transitions.shapesSound())
    }

    /**
     * Re-evaluates hardware audio offload eligibility for the active player after sound settings,
     * DJ mode, or screen visibility changes.
     */
    @JvmStatic
    fun refreshAudioOffload() {
        val ctx = appCtx ?: return
        val active = player ?: return
        applyAudioOffloadForPlayer(ctx, active)
    }

    /**
     * Updates [target]'s ExoPlayer [TrackSelectionParameters.AudioOffloadPreferences] based on
     * whether any active audio processor, Direct capture, speed/pitch adjustment, or live
     * visualizer currently requires decoded PCM samples.
     */
    @JvmStatic
    fun applyAudioOffloadForPlayer(context: Context, target: ExoPlayer?) {
        applyAudioOffload(context, target, promoting = false)
    }

    /**
     * The standby player that takes over at a track boundary (no overlap) and whose offload
     * choice was made before it started; see [prepareBoundaryOffload]. Main thread.
     */
    private var boundaryOffloadPlayer: ExoPlayer? = null

    /**
     * The player that stays on decoded audio until its next track because it was asked to seek
     * while hardware offload was allowed; see [holdOffloadForSeek]. Main thread.
     */
    private var seekOffloadHold: ExoPlayer? = null

    /**
     * Moves the active player to decoded audio before a seek while hardware offload is allowed,
     * and keeps it there until its next track starts ([releaseSeekOffloadHold]).
     *
     * A seek releases the offloaded audio track and opens a new one on the same offload stream
     * straight away. On the Pixel 7a the platform does not always reset that stream's position
     * in between: the new track then reports the old track's position (AudioTrack logs "startup
     * glitch detected"), and the player stays in BUFFERING, with the audio already loaded, until
     * the next track. Decoded audio is mixed by the platform and does not reuse the offload
     * stream. The rest of the song is decoded in software; the next track is evaluated again.
     * Call it on the player's application thread, before the seek.
     */
    @JvmStatic
    fun holdOffloadForSeek() {
        val p = player ?: return
        val context = appCtx ?: return
        if (Looper.myLooper() != p.applicationLooper) return
        val mode = runCatching { p.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode }.getOrNull()
        if (mode == null || mode == androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED) return
        seekOffloadHold = p
        applyAudioOffload(context, p, promoting = false)
    }

    /** Ends the decoded-audio hold of [target] when a new track starts on it or it is released. */
    @JvmStatic
    fun releaseSeekOffloadHold(target: ExoPlayer?) {
        if (target != null && seekOffloadHold === target) seekOffloadHold = null
    }

    /**
     * Chooses hardware audio offload for a prepared standby player that is about to replace the
     * active player at a track boundary, while the standby is still paused. The track selection
     * change then resets its audio renderer before the first sample is heard; made after the start,
     * the same change would interrupt the song that has just begun. The outgoing player has
     * already played to the end of its track at this point. Without this, every song that starts
     * from a prepared standby was decoded in software for its whole length.
     */
    @JvmStatic
    fun prepareBoundaryOffload(context: Context, target: ExoPlayer?) {
        if (target == null) return
        boundaryOffloadPlayer = target
        applyAudioOffload(context, target, promoting = true)
    }

    /**
     * Applies the offload choice for [target]. [promoting] is true for a standby that is replacing
     * the active player at a track boundary: it is then treated as the active player, and the
     * handoff itself does not count as a crossfade.
     */
    private fun applyAudioOffload(context: Context, target: ExoPlayer?, promoting: Boolean) {
        if (target == null) return
        // Only the active player may use hardware offload. The platform keeps one offloaded
        // stream per output, so a standby player that opened its own offloaded track would
        // invalidate the active one; each side then recreates its track and the other loses its
        // queued audio, which is heard as skips, stalls and position jumps. A standby is
        // re-evaluated when it is promoted (see finalizeCrossfade).
        val standby = !promoting && player != null && target !== player
        val directOwned = synchronized(playerIsDirect) { playerIsDirect[target] == true } ||
            PlaybackStart.isDirectCodecScoped() ||
            PlaybackStart.isDirectOwnedBy(target)
        val soundFxActive = SoundFx.isProcessingActive(context, target)
        val params = runCatching { target.playbackParameters }.getOrNull()
        val speedOrPitchChanged = params != null &&
            (kotlin.math.abs(params.speed - 1f) > 0.001f || kotlin.math.abs(params.pitch - 1f) > 0.001f)
        val crossfadeActive = (isCrossfading && !promoting) ||
            (target === player && currentPlayerFilter?.enabled == true) ||
            (target === secondaryPlayer && secondaryPlayerFilter?.enabled == true) ||
            transitionsShapeSound(context)
        val djEnabled = com.music.spotui.dj.DjAudio.isEnabled()
        val liveVisualizer = com.music.spotui.lyrics.SpicyPerformance.analyze() && (
            com.music.spotui.audio.PlaybackVisualizer.INSTANCE.isActiveObserver() ||
                com.music.spotui.play.PlayingBars.isActiveObserver()
            )
        val seekHold = seekOffloadHold === target
        // A music video's sound stays decoded: its picture is held to this player's position, and
        // offloaded playback reports the position in steps of a quarter of a second.
        val videoSound = target === videoAudioPlayer
        val enableOffload = !standby && !seekHold && !videoSound && AudioOffloadPolicy.shouldEnableOffload(
            directOwned = directOwned,
            soundFxActive = soundFxActive,
            speedOrPitchChanged = speedOrPitchChanged,
            crossfadeActive = crossfadeActive,
            djAudioEnabled = djEnabled,
            liveVisualizerActive = liveVisualizer,
        )
        val desired = AudioOffloadPolicy.buildPreferences(enableOffload)
        val applyBlock = Runnable {
            runCatching {
                val current = target.trackSelectionParameters.audioOffloadPreferences
                if (current != desired) {
                    Log.i(
                        "SpotishitAudio",
                        "audio offload allowed=$enableOffload player=${System.identityHashCode(target)} " +
                            "standby=$standby promoting=$promoting seekHold=$seekHold video=$videoSound direct=$directOwned fx=$soundFxActive " +
                            "speed=$speedOrPitchChanged crossfade=$crossfadeActive dj=$djEnabled " +
                            "visualizer=$liveVisualizer",
                    )
                    target.trackSelectionParameters = target.trackSelectionParameters
                        .buildUpon()
                        .setAudioOffloadPreferences(desired)
                        .build()
                }
            }
        }
        val looper = target.applicationLooper
        if (looper == Looper.myLooper()) {
            applyBlock.run()
        } else {
            Handler(looper).post(applyBlock)
        }
    }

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
        val crossfadeFilter = CrossfadeFilterAudioProcessor { isCrossfadeDjActiveOrConfigured() }
        val beatVisualizer = BeatVisualizerAudioProcessor(1f)
        val renderers = RenderersFactoryShim(context, crossfadeFilter, beatVisualizer)
        ProtectedCodec.configure(renderers)
        val directScoped = PlaybackStart.isDirectCodecScoped()
        val builder = ExoPlayer.Builder(context)
        ResourceMedia.buffers(builder, false)
        ProtectedBuffering.configure(builder)
        val upstreamFactory = cacheDataSourceFactory(context)
        val wrapped = ProviderBridge.current().wrapMediaSource(upstreamFactory) ?: upstreamFactory
        val mediaSourceFactory = DefaultMediaSourceFactory(wrapped)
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
            AudioOffloadPolicy.recommendedWakeMode(isActivePlayer = handleAudioFocus, isLocalSource = true),
        )
        val built = builder.build()
        synchronized(playerIsDirect) { playerIsDirect[built] = directScoped }
        synchronized(playerIsLocalSource) { playerIsLocalSource[built] = true }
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
                    NetworkNotice.recordSlowFirstBytes("playback-buffer", SystemClock.elapsedRealtime() - started)
                    withTimeoutOrNull(7_000L) { network.first { it.offline } }
                }
                if (isStillBuffering(identity, token)) {
                    failTerminally(context, identity.query, allowQueueAdvance = false, networkFailure = true)
                }
            }
        }

        private fun isStillBuffering(identity: NativePlaybackIdentity, token: Long): Boolean =
            player === owner && nativeIdentityByPlayer[owner] === identity &&
                isCurrentPlaybackRequest(identity.query, token) && owner.playWhenReady &&
                owner.playbackState == Player.STATE_BUFFERING

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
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
            nativePlayingChanged?.invoke(isPlaying)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player !== owner) return
            if (NetworkTimingDataSourceFactory.isTimeoutFailure(error) ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            ) {
                NetworkNotice.recordTimeout("exoplayer")
            }
            if (handleMusicVideoError(owner, error)) return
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
                if (song != null && PluginRoutes.streamRouted()) {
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
            if ((networkErr || sourceFailure || NetworkNotice.isOffline(appContext)) && poorOrOffline) {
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
            activePluginCacheKey?.let { key ->
                for ((route, stream) in recentPluginUrls.snapshot()) {
                    if (pluginMediaKey(route.first, route.second, route.third, stream) == key) recentPluginUrls.remove(route)
                }
                setActiveCacheKey(null)
                if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) {
                    removeWrongCopy(appContext, key)
                }
            }
            // A transfer cut on a working connection is opened once more at the same moment; a
            // second cut, or any other failure, moves the song to the next source.
            if (networkErr && pluginStreamReopened != (query to providerId)) {
                pluginStreamReopened = query to providerId
                Log.w(TAG, "plugin stream from $providerId was interrupted (${error.errorCodeName}) at $reached ms; opening it again")
                playThroughPluginChain(appContext, query, song, token, PluginRoutes.pinFor(appContext, song))
                return
            }
            Log.w(TAG, "plugin stream from $providerId failed (${error.errorCodeName}) at $reached ms; trying the next provider")
            pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(providerId)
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
            if (recoverUnexpectedlyShortLocalPlayback(owner, identity)) return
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
        latestSeekTarget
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
     * Resolves the play URL for a query string. Uses a local file, the in-memory stream cache,
     * the captured playback cache, a downloaded file, and finally the YouTube player for an
     * explicit YouTube link. Suspends on IO; throws when nothing resolves.
     */
    private suspend fun resolveStreamUrl(query: String, context: Context, forPlayback: Boolean = false): String {
        val appContext = context.applicationContext
        val song = songForQuery(query)
        val quality = context.let { getQuality(it) }

        // Local / downloaded / cache fast path
        if (appContext != null) {
            val localPath = query.takeIf { it.startsWith("file://") }?.removePrefix("file://")
                ?: query.takeIf { it.startsWith(".file") }?.removePrefix(".file")
            if (localPath != null && File(localPath).exists()) {
                return localPath
            }
        }

        // A podcast episode's address comes from the catalog, asked again after a rejected file.
        if (query.startsWith("episode:")) {
            return com.music.spotui.podcast.Podcasts.audioUrl(
                appContext ?: context,
                query.removePrefix("episode:").substringBefore('?'),
                refresh = true,
            )?.first ?: throw IllegalStateException("No audio file for $query")
        }

        val cachedUrl = streamCache[query]
        if (cachedUrl != null) return cachedUrl

        // Spotify-captured cache file
        if (appContext != null && song != null) {
            spotifyCachedPlaybackPath(appContext, song)?.let { return it }
        }
        val downloadedPath = appContext?.let { downloadedPathForQuery(it, query) }
        if (downloadedPath != null && File(downloadedPath).exists()) {
            return downloadedPath
        }

        // An explicit YouTube link resolves through the YouTube player.
        val videoId = song?.url?.let { videoIdFromYouTubeLink(it) } ?: videoIdFromYouTubeLink(query)
        if (videoId != null) {
            val audioQuality = (quality as? StreamQuality)?.audioQuality ?: null
            val playback = resolveYtPlayback(query, audioQuality ?: AudioQuality.AUTO, context)
            if (playback != null) {
                streamCache[query] = playback.streamUrl
                if (!forPlayback) cacheIntro(playback.streamUrl, appContext ?: context)
                sourceCache[query] = "yt"
                return playback.streamUrl
            }
        }

        throw IllegalStateException("Could not resolve a stream for $query")
    }

    private fun getQuality(context: Context): StreamQuality = currentStreamingQuality(context)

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
            .setFlags(2)
    }

    private fun cacheIntro(url: String, appContext: Context) {
        if (url.startsWith("http", ignoreCase = true) && isPreloadEnabled(appContext)) {
            runCatching {
                val dataSource = cacheDataSourceFactory(appContext).createDataSource()
                val spec = DataSpec.Builder()
                    .setUri(Uri.parse(url))
                    .setLength(PRELOAD_BYTES)
                    .build()
                CacheWriter(dataSource, spec, null, null).cache()
            }.onFailure { error ->
                Log.d(TAG, "intro preload skipped: ${error.message}")
            }
        }
    }

    private suspend fun resolveYtPlayback(query: String, audioQuality: AudioQuality, context: Context): YTPlayerUtils.PlaybackData? {
        // Sets up the YouTube client on first use and starts its visitor data request alongside the search.
        com.music.spotui.net.YouTubeSession.prepare()
        val song = songForQuery(query)
        var videoId = song?.url?.let { videoIdFromYouTubeLink(it) } ?: videoIdFromYouTubeLink(query)
        if (videoId == null && song != null && song.title.isNotBlank()) {
            val searchText = searchTextForPlayback(song)
            val candidates = withTimeoutOrNull(6_000L) {
                resolveVideoCandidates(searchText, com.metrolist.innertube.YouTube.SearchFilter.FILTER_SONG)
            }.orEmpty()
            val best = candidates
                .map { ytmusicTransferScore(it, song.title, song.durationMs) }
                .maxByOrNull { it.score }
            videoId = best?.candidate?.id ?: candidates.firstOrNull()?.id
        }
        val targetVideoId = videoId ?: return null
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val result = YTPlayerUtils.playerResponseForPlayback(targetVideoId, null, audioQuality, connectivityManager)
        return result.getOrNull()
    }

    fun onSpotifyWebTrackEnded(kind: String, id: String) {
        if (kind != "track") return
        val state = boundState ?: return
        val queue = state.queue.value
        val index = queue.indexOfFirst { it.spotifyTrackId == id }.takeIf { it >= 0 } ?: return
        val next = queue.getOrNull(index + 1) ?: return
        if (next.spotifyTrackId != id) {
            val context = appCtx ?: return
            val playbackContext = state.spotifyPlaybackContext.value ?: return
            continueSpotifyContext(id, next, index + 1, playbackContext, context)
        }
    }

    /**
     * Intentionally empty. Visualizer capture now stops with its observers; the function stays
     * because `ProtectedSpotify` still invokes it by name.
     */
    private fun stopVisualizerCaptureIfIdle(@Suppress("UNUSED_PARAMETER") appContext: Context) = Unit

    // Downloading state shared with the download flow. Row states live in DownloadRows, which
    // tokens each request so a late completion cannot clear a newer one.
    private val downloadRows = DownloadRows()
    var onDownloadsChanged: (() -> Unit)? = null
        internal set

    private val downloadingSongs = ConcurrentHashMap<String, SongsModel>()
    private val downloadProgressMap = ConcurrentHashMap<String, Int>()

    fun downloadProgress(query: String): Int = downloadProgressMap[query] ?: -1

    internal fun updateDownloadProgress(query: String, bytesWritten: Long, totalBytes: Long) {
        if (totalBytes <= 0) return
        val percent = ((bytesWritten.toDouble() / totalBytes) * 100).toInt().coerceIn(0, 100)
        if (downloadProgressMap.computeIfPresent(query) { _, _ -> percent } != null) {
            com.music.spotui.downloads.DownloadActivity.progress(query, percent / 100f)
        }
    }

    fun isDownloading(query: String): Boolean {
        reapDownloads()
        return downloadRows.isDownloading(query)
    }

    /**
     * Whether a download of [query] is running or waiting in the playlist download queue, so a
     * second request for it would be refused. Main thread only.
     */
    fun isDownloadPending(query: String): Boolean =
        isDownloading(query) || batchDownloadQueue.any { it.url == query }

    /** The short reason a row failed, or null when its last request did not fail. */
    fun downloadFailure(query: String): String? = downloadRows.message(query)

    fun downloadingSnapshot(): List<Pair<SongsModel, Int>> {
        reapDownloads()
        return downloadingSongs.entries.map { (query, song) -> song to (downloadProgressMap[query] ?: 0) }
    }

    /**
     * Moves rows that have been downloading for longer than the row limit to failed and removes
     * them from the downloading list. A request that finishes later is ignored by the row.
     */
    private fun reapDownloads() {
        val expired = downloadRows.expire(System.currentTimeMillis(), DownloadRules.rowLimitMs())
        if (expired.isEmpty()) return
        expired.forEach { query ->
            downloadingSongs.remove(query)
            downloadProgressMap.remove(query)
            com.music.spotui.downloads.DownloadActivity.finished(query, false)
        }
        onDownloadsChanged?.invoke()
    }



    @Volatile
    var lastDownloadError: String? = null

    /**
     * Completes the request that holds [token]. The row is cleared only when the request is still the
     * current one; a late completion for an expired or replaced request changes nothing.
     */
    private fun finishDownloadRow(query: String, token: Long, saved: Boolean) {
        val message = if (saved) null else (lastDownloadError ?: "Download failed. Try again.")
        if (!downloadRows.finish(query, token, saved, message)) return
        downloadingSongs.remove(query)
        downloadProgressMap.remove(query)
        com.music.spotui.downloads.DownloadActivity.finished(query, saved)
        onDownloadsChanged?.invoke()
    }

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

    fun autoCacheNextTrack(context: Context, queue: List<SongsModel>, currentSongId: Int) {
        // Shipped behaviour: warm the start of the next queued tracks (Direct and the other
        // native sources) so they begin playing immediately, before the optional download. The
        // caller runs this once the Spotify web player plays the current song.
        PlaybackStart.next(context, queue, currentSongId, true)
        if (!isAutoDownloadAfterPlayEnabled(context)) return
        val index = queue.indexOfFirst { it.id == currentSongId }.takeIf { it >= 0 } ?: return
        val next = queue.getOrNull(index + 1) ?: return
        if (!isDownloaded(context, next)) {
            downloadSong(next, context) { }
        }
    }

    fun autoDownloadAfterPlayback(song: SongsModel, appContext: Context, onComplete: (Boolean) -> Unit = {}) {
        val ctx = appContext.applicationContext
        val enabled = isAutoDownloadAfterPlayEnabled(ctx)
        val downloaded = isDownloaded(ctx, song)
        Log.d(TAG, "autoDownloadAfterPlayback id=${song.id} '${song.title}' enabled=$enabled downloaded=$downloaded")
        if (!enabled) return
        if (downloaded) return
        downloadSong(song, ctx, true, onComplete)
    }

    /**
     * Downloads one song. The request goes through [DownloadRequest.start], which tries a completed
     * local copy, the built-in Direct save for the track being played, and then the download plugins
     * in the Downloads order. [onComplete] is called once with the result, on the main thread.
     * A song that is already saved reports success at once, and a song that is already downloading
     * reports failure without starting a second request.
     */
    fun downloadSong(song: SongsModel, context: Context, showFailureToast: Boolean = true, onComplete: (Boolean) -> Unit) {
        val appContext = context.applicationContext
        val query = song.url
        if (query.isBlank()) {
            lastDownloadError = "No playable source for this track"
            onComplete(false)
            return
        }
        reapDownloads()
        val token = downloadRows.begin(query, System.currentTimeMillis())
        if (token == 0L) {
            onComplete(false)
            return
        }
        lastDownloadError = null
        downloadingSongs[query] = song
        downloadProgressMap[query] = 0
        com.music.spotui.downloads.DownloadActivity.running(query)
        onDownloadsChanged?.invoke()
        val finish: (Boolean) -> Unit = { ok ->
            finishDownloadRow(query, token, ok)
            onComplete(ok)
        }
        scope.launch(Dispatchers.Main) {
            // A download again keeps the saved file until the new one replaces it, so a saved
            // song is not treated as done.
            val again = PluginRoutes.isRedownload(query) && PluginRoutes.downloadRouted()
            val saved = !again && withContext(Dispatchers.IO) { isDownloaded(appContext, song) }
            if (saved) {
                finish(true)
                return@launch
            }
            player?.let { updateKnownDuration(it) }
            val knownDuration = songByQuery[query]?.durationMs ?: 0
            val resolved = if (song.durationMs <= 0 && knownDuration > 0) song.copy(durationMs = knownDuration) else song
            // With download sources installed, a complete Direct playback copy is saved at Direct's
            // place in the Downloads order, after the sources ahead of it (such as a lossless one).
            val reused = !PluginRoutes.downloadRouted() && withContext(Dispatchers.IO) {
                com.music.spotui.stream.DownloadReuse.start(appContext, resolved, finish)
            }
            if (!reused && !DownloadRequest.start(appContext, resolved, finish)) finish(false)
        }
    }

    /**
     * Asks for a lossless copy of [song], which is saved in a lossy format (see
     * [com.music.spotui.stream.PluginProviderBridge.upgrade]). The row shows the download while it
     * runs and ends as saved either way, because the song keeps its file when no lossless copy is
     * found. [onComplete] is called once on the main thread with true when the song now has a
     * lossless file, and with a note for the row when a source needs its sign-in renewed.
     */
    fun upgradeSong(song: SongsModel, context: Context, onComplete: (Boolean, String?) -> Unit) {
        val appContext = context.applicationContext
        val query = song.url
        val bridge = com.music.spotui.stream.ProviderBridge.current() as? com.music.spotui.stream.PluginProviderBridge
        if (query.isBlank() || bridge == null) {
            onComplete(false, null)
            return
        }
        reapDownloads()
        val token = downloadRows.begin(query, System.currentTimeMillis())
        if (token == 0L) {
            onComplete(false, null)
            return
        }
        lastDownloadError = null
        downloadingSongs[query] = song
        downloadProgressMap[query] = 0
        com.music.spotui.downloads.DownloadActivity.running(query)
        onDownloadsChanged?.invoke()
        val started = bridge.upgrade(appContext, song) { upgraded, note ->
            finishDownloadRow(query, token, true)
            onComplete(upgraded, note)
        }
        if (!started) {
            finishDownloadRow(query, token, true)
            onComplete(false, null)
        }
    }

    private var batchDownloadJob: Job? = null
    private val batchDownloadQueue = ArrayDeque<SongsModel>()

    /** Queues a playlist or album and keeps a small number of downloads moving independently. */
    fun downloadBatch(songs: List<*>, context: Context) {
        val appContext = context.applicationContext
        scope.launch(Dispatchers.Main) {
            val queued = batchDownloadQueue.mapTo(HashSet()) { it.url }
            songs.filterIsInstance<SongsModel>().filterTo(batchDownloadQueue) {
                it.url.isNotBlank() && queued.add(it.url) && !isDownloading(it.url)
            }
            if (batchDownloadJob?.isActive == true || batchDownloadQueue.isEmpty()) return@launch
            batchDownloadJob = scope.launch(Dispatchers.Main) {
                withContext(Dispatchers.IO) {
                    com.music.spotui.stream.DownloadRecognition.snapshot(appContext, true)
                }
                while (batchDownloadQueue.isNotEmpty()) {
                    coroutineScope {
                        repeat(3) {
                            launch {
                                while (true) {
                                    val song = batchDownloadQueue.removeFirstOrNull() ?: break
                                    val done = CompletableDeferred<Boolean>()
                                    downloadSong(song, appContext) { done.complete(it) }
                                    withTimeoutOrNull(DownloadRules.rowLimitMs()) { done.await() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Stops the downloads of the songs with addresses [urls]: songs waiting in the playlist
     * download queue are taken out of it, and plugin downloads in progress are ended as not saved.
     * Main thread only.
     */
    fun cancelDownloads(urls: Collection<String>) {
        if (urls.isEmpty()) return
        val wanted = urls.toHashSet()
        batchDownloadQueue.removeAll { it.url in wanted }
        (ProviderBridge.current() as? com.music.spotui.stream.PluginProviderBridge)?.cancelDownloads(wanted)
    }

    fun prefetch(query: String, context: Context) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val resolved = resolveStreamUrl(query, context, false)
                cacheIntro(resolved, context)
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
            com.music.spotui.cache.PredictiveCache.onContextOpened(context, contextId, songs)
        } else {
            com.music.spotui.cache.PredictiveCache.onVisible(context, songs.take(count.coerceAtLeast(1)))
        }
        PlaybackStart.visible(songs, context, count)
    }

    // ---- Position watch + route prefetch ----

    private val positionState = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = positionState.asStateFlow()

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
        positionState.value = playablePosition()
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

    private fun finalizeCrossfade() {
        val sec = secondaryPlayer
        val old = player
        if (sec == null || old == null) {
            // Player calls belong on the main thread; this runs at the end of the fade job.
            scope.launch(Dispatchers.Main.immediate) { cancelCrossfade() }
            return
        }
        scope.launch(Dispatchers.Main.immediate) {
            val outgoingQuery = nativeIdentityByPlayer[old]?.query ?: currentRequest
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
                val promotedLocal = synchronized(playerIsLocalSource) { playerIsLocalSource[sec] ?: true }
                markPlayerLocality(sec, promotedLocal)
                // A boundary handoff already chose offload before the standby started; evaluating
                // it again as a crossfade here would switch the playing song back to decoded audio.
                val boundary = boundaryOffloadPlayer === sec
                boundaryOffloadPlayer = null
                applyAudioOffload(appContext, sec, promoting = boundary)
                val outgoingIdentity = nativeIdentityByPlayer.remove(old)
                val finishedQuery = outgoingIdentity?.query ?: outgoingQuery
                if (!PlaybackStart.finishOrParkCrossfadedDirect(appContext, outgoingDirect, finishedQuery)) {
                    PlaybackStart.DirectPcmTap.onTrackStopping(old, appContext, finishedQuery)
                    PlaybackStart.forgetPlayer(old)
                    releaseSeekOffloadHold(old)
                    old.stop()
                    old.release()
                }
                if (!boundary) {
                    // The check above ran while the blend was still marked active, so it kept the
                    // incoming song decoded in software. Now that the outgoing player has stopped
                    // (or was parked without offload), the song is checked again as the only
                    // active player, which lets it use hardware offload for the rest of its length.
                    isCrossfading = false
                    applyAudioOffload(appContext, sec, promoting = false)
                }
                val identity = nativeIdentityByPlayer[sec]
                if (identity != null) currentRequest = identity.query
                onPlayerSwapped?.invoke(sec)
            } catch (ignored: Exception) {
            } finally {
                isCrossfading = false
            }
        }
    }

    private fun cancelCrossfade() {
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
        boundaryOffloadPlayer = null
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

    // ---- Mini helpers for shipped API parity ----

    private val latestSeekTarget: Long = 0L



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
        activePluginCacheKey?.let { key ->
            for ((route, stream) in recentPluginUrls.snapshot()) {
                if (pluginMediaKey(route.first, route.second, route.third, stream) == key) recentPluginUrls.remove(route)
            }
            setActiveCacheKey(null)
        }
        val length = declaredMs ?: catalogueMs
        if (pluginStreamReopened != (query to providerId)) {
            pluginStreamReopened = query to providerId
            Log.w(TAG, "plugin stream from $providerId ended early at $positionMs of $length ms; opening it again")
        } else {
            Log.w(TAG, "plugin stream from $providerId ended early again at $positionMs of $length ms; trying the next provider")
            pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(providerId)
            val chosen = (PluginRoutes.pinFor(appContext, song) as? PluginRoutes.Pin.Host)?.providerId
            if (chosen == providerId) pinGaveWay = query to providerId
        }
        playThroughPluginChain(appContext, query, song, token, PluginRoutes.pinFor(appContext, song))
        return true
    }

    private fun recoverUnexpectedlyShortLocalPlayback(player: ExoPlayer, identity: NativePlaybackIdentity): Boolean {
        val expectedMs = (durationRegistry[identity.query] ?: return false).toLong()
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        val scheme = player.currentMediaItem?.localConfiguration?.uri?.scheme
        if (scheme != "file") return false
        val remainingMs = expectedMs - positionMs
        if (remainingMs < 10_000L || remainingMs > 30_000L) return false
        player.seekTo(0L)
        player.play()
        return true
    }

    // YT matching (ported from shipped YouTube search scoring)
    // ------------------------------------------------------------------

    private fun normalizedForMatch(text: String): String {
        val deStyled = text.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return try {
            Normalizer.normalize(deStyled, Normalizer.Form.NFKD)
        } catch (ignored: Exception) {
            deStyled
        }
    }

    private fun bigramSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val la = a.windowed(2, 1, false).toSet()
        val lb = b.windowed(2, 1, false).toSet()
        val intersection = (la intersect lb).size
        val union = (la union lb).size
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    private fun ytmusicTransferScore(candidate: com.metrolist.innertube.models.SongItem, expected: String, expectedDurationMs: Int): CandidateScore {
        val titleSimilarity = bigramSimilarity(normalizedForMatch(expected), normalizedForMatch(candidate.title))
        val durationMillis = (candidate.duration ?: 0) * 1000L
        val durationScore = if (expectedDurationMs > 0 && durationMillis > 0) {
            val diff = kotlin.math.abs(durationMillis - expectedDurationMs.toLong()).toDouble()
            1.0 - (diff / maxOf(expectedDurationMs.toDouble(), 1.0))
        } else 0.0
        val overall = (titleSimilarity * 0.8 + durationScore * 0.2).coerceIn(0.0, 1.0)
        val score = maxOf(overall * (if (candidate.isVideoSong) 1.0 else 2.0) - 0.0, 0.0)
        return CandidateScore(candidate, score, titleSimilarity, titleSimilarity, titleSimilarity, titleSimilarity, durationScore, 0)
    }

    data class CandidateScore(
        val candidate: com.metrolist.innertube.models.SongItem,
        val score: Double,
        val titleScore: Double,
        val bigram: Double,
        val soft: Double,
        val hard: Double,
        val dur: Double,
        val ordinal: Int,
    )

    private suspend fun resolveVideoCandidates(searchText: String, filter: com.metrolist.innertube.YouTube.SearchFilter): List<com.metrolist.innertube.models.SongItem> {
        val result = com.metrolist.innertube.YouTube.search(searchText, filter)
        return result.getOrNull()?.items?.filterIsInstance<com.metrolist.innertube.models.SongItem>() ?: emptyList()
    }

}

internal fun canonicalPluginTrackKey(query: String, song: SongsModel? = null): String {
    val songId = song?.spotifyTrackId?.trim().orEmpty()
    if (songId.length == 22) return "spotify:track:$songId"
    if (query.startsWith("spotify:track:")) {
        val base = query.substringBefore('|')
        val id = base.removePrefix("spotify:track:")
        if (id.length == 22) return "spotify:track:$id"
        return base
    }
    return query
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
