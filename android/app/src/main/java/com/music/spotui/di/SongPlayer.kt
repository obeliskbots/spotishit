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
import androidx.media3.common.SimpleBasePlayer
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
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioOffloadSupportProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.music.spotui.audio.AudioOffloadPolicy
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
import com.metrolist.spotify.models.SpotifyTrack
import com.music.spotui.audio.BeatVisualizerAudioProcessor
import com.music.spotui.audio.CrossfadeFilterAudioProcessor
import com.music.spotui.audio.SpotifyBeatTimeline
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.addDownload
import com.music.spotui.data.preferences.addSpotifyCachedTrack
import com.music.spotui.data.preferences.commitDownload
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.data.preferences.getSpotifyCachedPath
import com.music.spotui.data.preferences.hasSpotifyCachedTrack
import com.music.spotui.data.preferences.isDownloaded
import com.music.spotui.data.preferences.removeSpotifyCache
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.stream.PlaybackOfflineLibrary
import com.music.spotui.stream.PlaybackOfflineWait
import com.music.spotui.desk.DeskVolume
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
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
import com.music.spotui.lyrics.ResourceRegistry
import com.music.spotui.data.preferences.currentStreamingQuality
import com.music.spotui.data.preferences.getCrossfadeMs
import com.music.spotui.data.preferences.getDownloadQuality
import com.music.spotui.data.preferences.isAutoDownloadAfterPlayEnabled
import com.music.spotui.data.preferences.isCrossfadeDjMode
import com.music.spotui.data.preferences.isLosslessStreamingEnabled
import com.music.spotui.data.preferences.isPreloadEnabled
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.data.preferences.isWebPlaybackEnabled
import com.music.spotui.data.preferences.isYoutubeAudioEnabled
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
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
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
    private const val PRELOAD_BYTES = 1024L * 1024L

    private const val CF_LPF_START_HZ = 20000f
    private const val CF_LPF_END_HZ = 200f
    private const val CF_HPF_START_HZ = 2000f
    private const val CF_HPF_END_HZ = 20f
    private const val CF_SIGMOID_K = 6f

    @Volatile
    private var player: ExoPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Providers that failed for a query within the plugin chain, used by the retry path. */
    private val pluginFailedProviders = HashMap<String, MutableSet<String>>()

    /** The provider that served the latest plugin request for each query. */
    private val pluginServingProvider = HashMap<String, String>()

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
    private val activeFdMirrors = ConcurrentHashMap<String, Job>()
    private val recentPluginUrls = android.util.LruCache<Triple<String, String, String>, StreamResult>(256)

    private val streamCache = ConcurrentHashMap<String, String>()
    private val sourceCache = ConcurrentHashMap<String, String>()

    var losslessStreaming: Boolean = false
    var losslessHiRes: Boolean = false
    var webPlayerEnabled: Boolean = true
    var youtubeEnabled: Boolean = true

    /**
     * Query and position of the restored playback point. [play] resumes this query when no media
     * item is loaded, for example after a cold start that restored the last song paused. The
     * shipped build keeps the same pair in the in-memory `restoreQuery` and `restorePositionMs`
     * fields, which [setRestorePoint] also updates here.
     */
    @Volatile
    var restoreQuery: String? = null
    @Volatile
    var restorePositionMs: Long = 0L

    @Volatile
    var currentSource: String = ""
    @Volatile
    var currentQuality: String = ""
    private val qualityCache = ConcurrentHashMap<String, String>()

    private val trackIdRegistry = ConcurrentHashMap<String, String>()
    private val alternativeKeyRegistry = ConcurrentHashMap<String, String>()
    private val songByQuery = ConcurrentHashMap<String, SongsModel>()
    private val songBySpotifyId = ConcurrentHashMap<String, SongsModel>()
    private val explicitRegistry = ConcurrentHashMap<String, Boolean>()
    private val durationRegistry = ConcurrentHashMap<String, Int>()
    private val metadataRegistry = ConcurrentHashMap<String, TrackMatchMetadata>()

    @Volatile
    var currentRequest: String = ""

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
    @Volatile
    private var nextPlayOrigin: String? = null

    /**
     * Tags the origin of the next [playSong] request (`user`, `queue-end`, `remote`,
     * `media-button`, or `auto-skip`) for diagnostic logging.
     */
    @JvmStatic
    fun markNextPlayOrigin(origin: String) {
        nextPlayOrigin = origin
    }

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
                            PlaybackStart.next(context, settledQueue, settledId)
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
                                (PluginRoutes.streamRouted() || isLosslessStreamingEnabled(context) || isYoutubeAudioEnabled(context))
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

    fun setOnPlayerCreated(callback: ((ExoPlayer) -> Unit)?) {
        playerCreated = callback
    }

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

    private val featSearchPattern = Regex("(?i)(?:\\.\\s*)?\\(\\s*feat\\b|\\[\\s*feat\\b|&\\s*feat\\b|\\s+feat\\b|\\.\\s*feat\\b|(?i)\\bfeat\\.\\b|\\s*\\(\\s*feat\\.|\\s\\[")
    private val anyLatinTransliterator: android.icu.text.Transliterator by lazy {
        android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII")
    }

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
            com.music.spotui.cache.PlaybackCache.release(cacheKey)
        }
    }

    /** Holds the prepared standby and whether NoteBurner failed ahead of Direct. */
    class StandbyResolution(val standby: PluginStandby?, val noteBurnerFailed: Boolean = false)

    /** Resolves extension playback for the next queue row and reports a NoteBurner miss to the caller. */
    fun resolvePluginStandby(context: Context, song: SongsModel, query: String): StandbyResolution {
        val noStandby = StandbyResolution(null)
        val appContext = context.applicationContext
        if (NetworkNotice.isOffline(appContext) || query.startsWith("episode:")) return noStandby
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
        val excluded = unavailable + ProviderDefaults.DIRECT_ID + afterDirect
        val track = PluginRoutes.descriptor(song, tier, pinned = pinnedId != null)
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
                    allowColdExternalStart = com.music.spotui.cache.BackgroundBudget.mayStartExternalForPrefetch(appContext),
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
        val factory = if (key == null) upstream else {
            item.setCustomCacheKey(key)
            preparePluginCacheKey(appContext, key, stream)
            com.music.spotui.cache.PlaybackCache.protect(key)
            val canonicalTrack = canonicalPluginTrackKey(query, song)
            if (stream.transportType == PluginContract.TransportType.URL &&
                !com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)
            ) {
                recentPluginUrls.put(Triple(canonicalTrack, value.providerId, resolvedTier), stream.copy(introPrefixFd = null, introPrefixBytes = 0))
            } else if (stream.transportType == PluginContract.TransportType.SEEKABLE_FD && stream.seekable) {
                mirrorSeekableFdToPlaybackCache(appContext, key, stream, source.mediaItem.localConfiguration?.uri)
            }
            pluginCacheFactory(appContext, upstream)
        }
        val mediaItem = item.build()
        val media = if (mediaItem.localConfiguration?.drmConfiguration != null) {
            HlsMediaSource.Factory(factory).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(factory).createMediaSource(mediaItem)
        }
        val qualityLabel = stream.audio?.qualityLabel?.takeIf { it.isNotBlank() } ?: ""
        return PluginStandby(
            providerId = value.providerId,
            providerDisplayName = value.providerDisplayName,
            qualityLabel = qualityLabel,
            cacheKey = key,
            mediaSource = media,
            streamSource = source,
        )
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
        if (activePluginCacheKey != cacheKey) com.music.spotui.cache.PlaybackCache.release(activePluginCacheKey)
        activePluginCacheKey = cacheKey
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

    fun registerSongs(songs: List<SongsModel>) {
        songs.forEach { song ->
            songByQuery[song.url] = song
            if (song.spotifyTrackId.isNotBlank()) {
                songBySpotifyId[song.spotifyTrackId] = song
                trackIdRegistry[song.url] = song.spotifyTrackId
            }
            val spotifyKey = song.spotifyTrackId.takeIf { it.isNotBlank() } ?: song.url
            explicitRegistry[spotifyKey] = song.explicit
            if (song.durationMs > 0) durationRegistry[spotifyKey] = song.durationMs
        }
    }

    private val losslessPairs = ConcurrentHashMap<String, Pair<Boolean, String>>()


    fun registerLossless(pairs: List<Pair<String, String>>) {
        pairs.forEach { (key, value) -> losslessPairs[key] = true to value }
    }

    fun registerAlternativeKeys(pairs: List<Pair<String, String>>) {
        pairs.forEach { (key, value) -> alternativeKeyRegistry[key] = value }
    }

    fun registerExplicit(pairs: List<Pair<String, Boolean>>) {
        pairs.forEach { (key, value) -> explicitRegistry[key] = value }
    }

    fun registerDuration(pairs: List<Pair<String, Int>>) {
        pairs.forEach { (key, value) -> durationRegistry[key] = value }
    }

    fun registerMetadata(pairs: List<Pair<String, TrackMatchMetadata>>) {
        pairs.forEach { (key, value) -> metadataRegistry[key] = value }
    }

    data class TrackMatchMetadata(val title: String, val artist: String, val album: String)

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
        if (com.music.spotui.tvsync.TvCast.active) return false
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

    fun bindState(state: CurrentSongState) {
        boundState = state
    }

    fun currentState(): CurrentSongState? = boundState

    fun isCrossfadeActive(): Boolean = isCrossfading

    fun videoIdFromYouTubeLink(text: String): String? {
        val match = Regex("(?:v=|be/|shorts/|embed/)([\\w-]{11})").find(text)
        return match?.groupValues?.get(1)
    }

    fun invalidateResolvedStream(query: String) {
        streamCache.remove(query)
        sourceCache.remove(query)
        qualityCache.remove(query)
    }

    /**
     * Restores the saved position for [query] when it belongs to the current request, and
     * clears the restore point afterwards.
     */
    private fun takeRestorePosition(query: String): Long {
        val prefs = runCatching {
            android.preference.PreferenceManager.getDefaultSharedPreferences(appCtx)
        }.getOrNull() ?: return 0L
        val savedQuery = prefs.getString("spotishit_last_query", "") ?: ""
        val savedPos = prefs.getLong("spotishit_last_pos", 0L)
        if (savedQuery == query && savedPos > 0L && isCurrentPlaybackRequest(query, currentRequestToken)) {
            prefs.edit().putLong("spotishit_last_pos", 0L).apply()
            return savedPos
        }
        return 0L
    }

    private fun discardRestorePointForDifferentRequest(newRequest: String) {
        val prefs = runCatching {
            android.preference.PreferenceManager.getDefaultSharedPreferences(appCtx)
        }.getOrNull() ?: return
        val savedQuery = prefs.getString("spotishit_last_query", "") ?: ""
        if (savedQuery.isNotBlank() && savedQuery != newRequest) {
            prefs.edit().putLong("spotishit_last_pos", 0L).apply()
        }
    }

    private fun discardRestorePointForWebPlayback() {
        val prefs = runCatching {
            android.preference.PreferenceManager.getDefaultSharedPreferences(appCtx)
        }.getOrNull() ?: return
        prefs.edit().putLong("spotishit_last_pos", 0L).apply()
    }

    fun setRestorePoint(query: String, positionMs: Long) {
        if (query.isNotBlank()) {
            restoreQuery = query
            restorePositionMs = positionMs.coerceAtLeast(0L)
        }
        val prefs = runCatching {
            android.preference.PreferenceManager.getDefaultSharedPreferences(appCtx)
        }.getOrNull() ?: return
        prefs.edit().putString("spotishit_last_query", query).putLong("spotishit_last_pos", positionMs).apply()
    }

    private fun playablePosition(): Long {
        val p = player ?: return 0L
        if (ProtectedSpotify.hasPendingSeek()) return ProtectedSpotify.pendingSeekPosition()
        return p.currentPosition.coerceAtLeast(0L)
    }

    fun isPlaying(): Boolean {
        // While a paired TV is the output, the TV's state is reported (see TvCast).
        com.music.spotui.tvsync.TvCast.isPlaying()?.let { return it }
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
        if (rateLimitRetryJob?.isActive == true) return
        userPausedRequestToken = -1L
        appCtx?.let { ctx ->
            if ((networkRecoveryActive || holdingFailedTrack) && currentRequest.isNotBlank()) {
                if (awaitingStart) return
                markNextPlayOrigin("manual-retry")
                playSong(currentRequest, ctx)
                return
            }
            if (PlaybackAccounts.replayOnPlay()) return
            if (ProtectedSpotify.playPending()) return
            if (!webPlaybackActive()) {
                val transitionPending = (awaitingStart || pluginResolvingToken == currentRequestToken) &&
                    nativeIdentityByPlayer[player] == null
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
        val query = restoreQuery?.takeIf { it.isNotBlank() }
            ?: currentRequest.takeIf { it.isNotBlank() }
        if (query != null) {
            playSong(query, ctx)
            return true
        }
        if (webPlayerEnabled && isWebPlaybackEnabled(ctx) && !SpotifyWebPlayer.isSilentPrefetching) {
            SpotifyWebPlayer.resume()
            return true
        }
        return false
    }

    fun pause() {
        if (com.music.spotui.tvsync.TvCast.forwardPause()) return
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
            }
        }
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
        player?.stop()
    }

    fun seekTo(position: Long): Boolean {
        if (com.music.spotui.tvsync.TvCast.forwardSeek(position)) return true
        PlaybackStart.DirectPcmTap.notifySeek()
        if (ProtectedSpotify.seekTo(position)) return true
        val p = player ?: return false
        if (p.mediaItemCount == 0) return false
        if (awaitingStart && nativeIdentityByPlayer[p] == null) return false
        p.seekTo(position.coerceAtLeast(0L))
        CrossfadeStart.watch()
        return true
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

    fun getDuration(): Long {
        com.music.spotui.tvsync.TvCast.durationMs()?.let { return it }
        val p = player ?: return 0L
        if (awaitingStart && nativeIdentityByPlayer[p] == null) {
            return songByQuery[currentRequest]?.durationMs?.toLong()?.takeIf { it > 0L } ?: 0L
        }
        return try {
            if (p.duration == C.TIME_UNSET) 0L else p.duration
        } catch (ignored: Exception) {
            0L
        }
    }

    /**
     * Returns the playback position in milliseconds. A pending seek takes precedence, then the
     * web player position while it is the active route, then the native player position.
     */
    fun getCurrentPosition(): Long {
        com.music.spotui.tvsync.TvCast.positionMs()?.let { return it }
        if (ProtectedSpotify.hasPendingSeek()) return ProtectedSpotify.pendingSeekPosition()
        if (webPlaybackActive()) return SpotifyWebPlayer.positionMs
        val p = player ?: return 0L
        if (awaitingStart && nativeIdentityByPlayer[p] == null) {
            return if (restoreQuery == currentRequest) restorePositionMs.coerceAtLeast(0L) else 0L
        }
        return p.currentPosition
    }

    fun isPrepared(): Boolean {
        val p = player ?: return false
        return try {
            p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_BUFFERING
        } catch (ignored: Exception) {
            false
        }
    }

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
        currentRequestToken = playbackRequestSequence.incrementAndGet()
        cancelCrossfade()
        cancelSleepTimer()
        positionWatchJob?.cancel()
        val releasingPlayer = player
        if (releasingPlayer != null) {
            PlaybackStart.DirectPcmTap.onTrackStopping(releasingPlayer, appCtx, currentRequest)
            releasingPlayer.release()
        }
        player = null
        activeDeferredFactory?.cancel()
        activeDeferredFactory = null
        activePluginStreamSource?.close()
        activePluginStreamSource = null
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
        val playOrigin = consumePlayOrigin()
        // While a paired TV is the output, the chosen track plays there instead (see TvCast).
        if (com.music.spotui.tvsync.TvCast.forwardPlaySong(query)) return
        val userSelection = playOrigin == "user" || playOrigin == "media-button"
        val isNetworkRecovery = playOrigin == "network-recovery" || playOrigin == "manual-retry" ||
            (networkRecoveryActive && query == currentRequest)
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

        if (isLosslessStreamingEnabled(appContext)) losslessStreaming = true
        if (isYoutubeAudioEnabled(appContext)) youtubeEnabled = true
        if (isWebPlaybackEnabled(appContext)) webPlayerEnabled = true

        PlaybackStart.restoreBackoff(appContext)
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
        waitForRateLimitToken = if (userSelection && !retryAfterFailure && PlaybackStart.isHttpRateLimited()) {
            requestToken
        } else {
            -1L
        }
        pluginStreamQuery = null
        phoneLanStreamQuery = null
        if (!retryAfterFailure) pluginFailedProviders.remove(query)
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
        activeDeferredFactory?.cancel()
        activeDeferredFactory = null
        activePluginStreamSource?.close()
        activePluginStreamSource = null
        activePluginCacheKey = null
        currentSource = ""
        currentQuality = ""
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
            val savedPath = withContext(Dispatchers.IO) { savedPlaybackPath(appContext, song, query) }
            if (!isCurrentPlaybackRequest(query, requestToken)) return@route
            if (savedPath != null) {
                PlaybackStart.noteCacheHit(appContext, query, "saved")
                if (CrossfadeStart.adoptSavedStandby(appContext, query)) return@route
                val handoffPlan = SpotifyWebPlayer.beginNativeHandoff()
                playFromLocalPath(savedPath, requestToken, handoffPlan, true)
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
            // A cached Direct copy starts instantly, but it must not override the listener's
            // source order or a pin to another source. When an extension is pinned or stands
            // ahead of Direct, the extension chain is asked first and Direct stays the fallback.
            val extensionBeforeDirect = extensionPlayback && song != null && pinnedId == null &&
                PluginRoutes.beforeDirect(
                    PluginRoutes.sourceRows(appContext),
                    PluginRoutes.switchedOffFor(appContext, song),
                ).any { !it.builtIn }
            val directCacheAllowed = when {
                pinnedId != null -> pinnedId == ProviderDefaults.DIRECT_ID
                extensionBeforeDirect -> false
                else -> true
            }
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
            if (!offline && pin !is PluginRoutes.Pin.Unrouted && CrossfadeStart.adoptStandby(appContext, query, pinnedId)) {
                if (CrossfadeStart.directPlayer() != null) PlaybackStart.noteWarmHit(query)
                else PlaybackStart.noteCacheHit(appContext, query, "standby")
                Log.i(TAG, "gapless standby served '$query'")
                return@route
            }
            val preparedDirectFallback = song != null && !offline && !retryAfterFailure && !PlaybackStart.isInBackoff() &&
                pin is PluginRoutes.Pin.None && directCacheAllowed && CrossfadeStart.consumePreparedDirect(query, song.id)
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
            if (webPlayerEnabled && isWebPlaybackEnabled(appContext)) {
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
            }

            if (!skipWeb && SpotifyWebPlayer.canAcceptPlaybackRequest && song != null && song.spotifyTrackId.isNotBlank()) {
                ProtectedSpotify.providerResult(appContext, query, false)
                stopVisualizerCaptureIfIdle(appContext)
                currentSource = "Spotify web"
                currentQuality = "Auto"
                SpotifyWebPlayer.onPlaybackUnavailable = {
                    if (isCurrentPlaybackRequest(query, requestToken)) {
                        retryWithConfiguredFallback(query, appContext, requestToken)
                    }
                }
                discardRestorePointForWebPlayback()
                SpotifyWebPlayer.play(
                    trackId = song.spotifyTrackId,
                    title = song.title,
                    artist = song.singer,
                    expectedDurationMs = song.durationMs.coerceAtLeast(0).toLong(),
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
        pin: PluginRoutes.Pin,
        allowParkedDirect: Boolean = false,
        skipFailedNoteBurner: Boolean = false,
    ) {
        if (NetworkNotice.isOffline(appContext)) {
            failTerminally(appContext, query, networkFailure = true)
            return
        }
        val host = PluginRoutes.host() ?: return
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
        val pin = PluginRoutes.pinFor(appContext, song)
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
            com.music.spotui.cache.PlaybackCache.release(key)
            activePluginCacheKey = null
            scope.launch(Dispatchers.IO) { runCatching { mediaCache(appContext).removeResource(key) } }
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
        currentSource = route.providerDisplayName
        currentQuality = stream.audio?.qualityLabel?.takeIf { it.isNotBlank() } ?: ""
        val item = source.mediaItem.buildUpon().setMediaId(identity.token.toString())
        val tier = route.streamTier ?: PluginRoutes.playbackTier(appContext)
        activeDeferredFactory?.cancel()
        activeDeferredFactory = null
        val upstream = if (route.fromPlaybackCache) PlaceholderDataSource.FACTORY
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
            )
        val key = pluginMediaKey(query, route.providerId, tier, stream, song)
            ?.takeIf { isSpotifyPlaybackCacheEnabled(appContext) }
        com.music.spotui.cache.PlaybackCache.release(activePluginCacheKey)
        activePluginCacheKey = key
        val factory = if (key == null) upstream else {
            item.setCustomCacheKey(key)
            preparePluginCacheKey(appContext, key, stream)
            com.music.spotui.cache.PlaybackCache.protect(key)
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
                mirrorSeekableFdToPlaybackCache(appContext, key, stream, source.mediaItem.localConfiguration?.uri)
            }
            pluginCacheFactory(appContext, upstream)
        }
        val mediaItem = item.build()
        val media = if (mediaItem.localConfiguration?.drmConfiguration != null) {
            HlsMediaSource.Factory(factory).createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(factory).createMediaSource(mediaItem)
        }
        val restorePos = takeRestorePosition(query)
        val localSource = route.fromPlaybackCache ||
            (key != null && com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key))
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
    ): DataSource.Factory {
        if (!com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)) {
            return NetworkTimingDataSourceFactory(source.dataSourceFactory, "plugin-stream")
        }
        val expected = stream.audio?.contentLengthBytes ?: -1L
        val key = pluginMediaKey(query, providerId, tier, stream, song)
        if (key != null && com.music.spotui.cache.PlaybackCache.isFullyCached(appContext, key)) {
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
                if (key != null) {
                    scope.launch(Dispatchers.IO) {
                        runCatching { mediaCache(appContext).removeResource(key) }
                    }
                }
            },
            // Start resolving the rest of the track shortly after the cached intro begins playing
            // so playback transitions seamlessly past the intro with no mid-track stall.
            lookAhead = token >= 0L,
            startDelayMs = com.music.spotui.cache.DeferredStreamDataSource.DEFAULT_EARLY_DELAY_MS,
        )
        onDeferredCreated?.invoke(deferred)
        return NetworkTimingDataSourceFactory(deferred, "plugin-deferred")
    }

    /** True when the playback cache holds enough of [providerId]'s stream of [song] to start it. */
    private fun firstSourceIntroCached(appContext: Context, song: SongsModel, providerId: String, tier: String): Boolean {
        if (!isSpotifyPlaybackCacheEnabled(appContext)) return false
        if (providerId == ProviderDefaults.DIRECT_ID) return false
        val spotifyId = song.spotifyTrackId.takeIf { it.length == 22 } ?: return false
        val canonicalTrack = "$SPOTIFY_TRACK_PREFIX$spotifyId"
        val key = if (providerId.startsWith(com.music.spotui.orpheon.OrpheonRuntime.PROVIDER_PREFIX)) {
            val provider = com.music.spotui.orpheon.OrpheonRuntime.streamProvider(providerId) ?: return false
            val descriptor = PluginRoutes.descriptor(song, tier, pinned = false)
            com.music.spotui.cache.PlaybackCache.extensionKey(providerId, tier, canonicalTrack, provider.assetKey(descriptor))
        } else {
            val asset = com.music.spotui.cache.PlaybackCache.externalAssetKey(providerId, tier, spotifyId)
            com.music.spotui.cache.PlaybackCache.extensionKey(providerId, tier, canonicalTrack, asset)
        }
        return com.music.spotui.cache.PlaybackCache.cachedPrefixBytes(appContext, key) >=
            com.music.spotui.cache.PlaybackCache.INSTANT_START_BYTES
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

    /** Checks the cached bytes of [key] against [stream] and records its length and format metadata. */
    private fun preparePluginCacheKey(appContext: Context, key: String, stream: StreamResult) {
        if (com.music.spotui.cache.DeferredStreamDataSource.isPlaceholder(stream.streamUrl)) return
        val length = resolveStreamLength(stream)
        com.music.spotui.cache.PlaybackCache.dropIfDifferentFile(appContext, key, length)
        com.music.spotui.cache.PlaybackCache.recordStreamMetadata(
            context = appContext,
            key = key,
            length = length,
            mimeType = stream.audio?.mimeType,
            qualityLabel = stream.audio?.qualityLabel,
            container = stream.audio?.container,
        )
    }

    /**
     * Copies a seekable-FD extension stream into [com.music.spotui.cache.PlaybackCache] on a
     * background thread using a duplicated descriptor, so the full track is cached for future
     * zero-IPC replays even if playback is paused or skipped early.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun mirrorSeekableFdToPlaybackCache(
        appContext: Context,
        key: String,
        stream: StreamResult,
        uri: Uri?,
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
        val job = scope.launch(Dispatchers.IO) {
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
                activeFdMirrors.remove(key)
            }
        }
        activeFdMirrors[key] = job
    }

    /** A cache-backed data source factory that writes through the shared playback cache. */
    private fun pluginCacheFactory(appContext: Context, upstream: DataSource.Factory): CacheDataSource.Factory {
        val cache = mediaCache(appContext)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(com.music.spotui.cache.PlaybackCache.sinkFactory(cache))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private fun pluginMediaKey(
        query: String,
        provider: String,
        tier: String,
        stream: StreamResult,
        song: SongsModel? = songForQuery(query),
    ): String? {
        if (!stream.seekable) return null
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
                else com.music.spotui.cache.PlaybackCache.cachedPrefixBytes(context, candidateKey) >=
                    com.music.spotui.cache.PlaybackCache.INSTANT_START_BYTES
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
    internal suspend fun hasCompleteOfflineStream(context: Context, song: SongsModel): Boolean {
        val pin = PluginRoutes.pinFor(context, song)
        if (pin is PluginRoutes.Pin.Unrouted) return false
        val pinnedId = (pin as? PluginRoutes.Pin.Host)?.providerId
        val excluded = PluginRoutes.switchedOffFor(context, song) + PluginRoutes.unplayableExclusions(song)
        if (song.spotifyPlayable != false && ProviderDefaults.DIRECT_ID !in excluded &&
            (pinnedId == null || pinnedId == ProviderDefaults.DIRECT_ID) &&
            (pinnedId != null || Tune.cacheAllowed(context, song)) &&
            spotifyCachedPlaybackPath(context, song) != null
        ) return true
        return PluginRoutes.streamRouted() && findCompleteCachedStream(
            context, song.url, song, PluginRoutes.playbackTier(context), pinnedId, excluded,
        ) != null
    }

    /**
     * Reports that the plugin chain could not play [query]. An unpinned song falls back to the
     * in-app web player, which is the last route of the shipped playback chain. A song pinned to a
     * plugin is never moved to another route, so its failure message is shown instead.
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
        val pinned = song != null && PluginRoutes.pinFor(appContext, song) is PluginRoutes.Pin.Host
        if (!pinned && song != null && !NetworkNotice.isPoorOrOffline(appContext) && playWebFallback(appContext, query, song, token)) return
        failTerminally(appContext, query, networkFailure = networkErr || lastFailureWasNetwork)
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
        Log.i(TAG, "plugin chain has no source for '${song.title}'; starting the web player")
        pauseInternally(p)
        PlaybackStart.clearActiveResumedSession()
        stopVisualizerCaptureIfIdle(appContext)
        currentSource = "Spotify web"
        currentQuality = "Auto"
        SpotifyWebPlayer.onPlaybackUnavailable = {
            if (isCurrentPlaybackRequest(query, token)) failTerminally(appContext, query)
        }
        discardRestorePointForWebPlayback()
        SpotifyWebPlayer.play(
            trackId = song.spotifyTrackId,
            title = song.title,
            artist = song.singer,
            expectedDurationMs = song.durationMs.coerceAtLeast(0).toLong(),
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
        val currentCheck = player?.currentMediaItem?.mediaId?.toLongOrNull()
        val expectedLastToken = (currentRequest.hashCode() and Int.MAX_VALUE).toLong()
        // Only accept continuation while the native player is idle for the completed track.
        if (webPlaybackActive()) {
            SpotifyWebPlayer.abandonPlayback()
        }
        startWatchdog?.cancel()
        val requestToken = playbackRequestSequence.incrementAndGet()
        val requestMarker = currentRequest + "|" + nextSong.url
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

    private fun startResolvedStream(
        p: ExoPlayer,
        query: String,
        song: SongsModel?,
        token: Long,
        url: String,
    ) {
        if (!isCurrentPlaybackRequest(query, token)) return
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
            playSong(song, appContext)
            return
        }
        if (!PluginRoutes.streamRouted() && !isLosslessStreamingEnabled(appContext) && !isYoutubeAudioEnabled(appContext)) {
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
        val reachedPosition = player?.let { active ->
            // A pending lookup can leave the previous item on this player while it is paused.
            val identity = nativeIdentityByPlayer[active]
            if (identity?.query == query || ProtectedSpotify.owns()) active.currentPosition else 0L
        } ?: 0L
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
        if (PlaybackRecoveryPolicy.shouldHoldAndRecover(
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
        if (PlaybackRecoveryPolicy.shouldSkipTrackAfterFailure(
                allowQueueAdvance = allowQueueAdvance && !userPaused,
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
     * Keeps the selected track and its position through connection loss. On validated networks,
     * automatic retries are bounded until the user retries or Android validates a new connection.
     */
    private fun beginNetworkRecovery(
        appContext: Context,
        query: String,
        waitingToken: Long,
        resumePositionMs: Long,
    ) {
        val effectivePos = if (resumePositionMs > 1_500L) {
            resumePositionMs
        } else if (restoreQuery == query && restorePositionMs > 1_500L) {
            restorePositionMs
        } else {
            0L
        }
        if (effectivePos > 1_500L) {
            setRestorePoint(query, effectivePos)
        }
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
            Log.i(TAG, "Retrying '$query' after a connection interruption at $effectivePos ms")
            pluginFailedProviders.remove(query)
            if (effectivePos > 1_500L) {
                setRestorePoint(query, effectivePos)
            }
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
        // Optional providers decline independently. Offer sign-in only for the source pinned to this track.
        val pinnedProvider = songForQuery(query)?.let { PluginRoutes.pinFor(appContext, it) } as? PluginRoutes.Pin.Host
        val signIn = com.music.spotui.extensions.ExtensionEvents.lastSignInNeeded.value
            ?.takeIf { !offline && it.trackKey == query && it.extensionId == pinnedProvider?.providerId }
            ?.takeIf { !com.music.spotui.plugins.SpotishitPlugins.signInWouldNotHelp(appContext, it.extensionId) }
        val directRateLimited = !offline && PlaybackStart.isHttpRateLimited()
        if (isAppForeground()) {
            if (signIn != null) {
                com.music.spotui.extensions.ExtensionEvents.emit(
                    com.music.spotui.extensions.ExtensionEvent.PlaybackSignInPrompt(
                        extensionId = signIn.extensionId,
                        extensionName = signIn.extensionName,
                    ),
                )
            } else if (directRateLimited) {
                PlaybackStart.notifyDirectRateLimited(false, false, true)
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

    fun webPlaybackActive(): Boolean {
        if (ProtectedOwnership.nativeOwns()) return false
        return SpotifyWebPlayer.ownsPlayback || SpotifyWebPlayer.isAudible
    }

    private fun buildAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.CONTENT_TYPE_MUSIC)
        .build()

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
            return DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatAudio)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioOffloadSupportProvider(DefaultAudioOffloadSupportProvider(context))
                .setAudioProcessorChain(SoundFx.chain(filter, visualizer))
                .build()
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
        return getCrossfadeMs(ctx) > 0 && isCrossfadeDjMode(ctx)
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
        if (target == null) return
        // Only the active player may use hardware offload. The platform keeps one offloaded
        // stream per output, so a standby player that opened its own offloaded track would
        // invalidate the active one; each side then recreates its track and the other loses its
        // queued audio, which is heard as skips, stalls and position jumps. A standby is
        // re-evaluated when it is promoted (see finalizeCrossfade).
        val standby = player != null && target !== player
        val directOwned = synchronized(playerIsDirect) { playerIsDirect[target] == true } ||
            PlaybackStart.isDirectCodecScoped() ||
            PlaybackStart.isDirectOwnedBy(target)
        val soundFxActive = SoundFx.isProcessingActive(context, target)
        val params = runCatching { target.playbackParameters }.getOrNull()
        val speedOrPitchChanged = params != null &&
            (kotlin.math.abs(params.speed - 1f) > 0.001f || kotlin.math.abs(params.pitch - 1f) > 0.001f)
        val crossfadeActive = isCrossfading ||
            (target === player && currentPlayerFilter?.enabled == true) ||
            (target === secondaryPlayer && secondaryPlayerFilter?.enabled == true)
        val djEnabled = com.music.spotui.dj.DjAudio.isEnabled()
        val liveVisualizer = com.music.spotui.lyrics.SpicyPerformance.analyze() && (
            com.music.spotui.audio.PlaybackVisualizer.INSTANCE.isActiveObserver() ||
                com.music.spotui.play.PlayingBars.isActiveObserver()
            )
        val enableOffload = !standby && AudioOffloadPolicy.shouldEnableOffload(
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
        builder.setAudioAttributes(buildAudioAttributes(), handleAudioFocus)
        builder.setHandleAudioBecomingNoisy(handleAudioFocus)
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
            nativePlayingChanged?.invoke(isPlaying)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player !== owner) return
            if (NetworkTimingDataSourceFactory.isTimeoutFailure(error) ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            ) {
                NetworkNotice.recordTimeout("exoplayer")
            }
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
            val networkErr = PlaybackRecoveryPolicy.isNetworkPlaybackException(error)
            if (networkErr || NetworkNotice.isOffline(appContext)) {
                lastFailureWasNetwork = true
                if (NetworkNotice.isPoorOrOffline(appContext) || reached > 1_500L) {
                    Log.w(
                        TAG,
                        "plugin stream from $providerId stalled on poor network (${error.errorCodeName}) at $reached ms; holding to resume",
                    )
                    failTerminally(appContext, query, allowQueueAdvance = false, networkFailure = true)
                    return
                }
            }
            activePluginCacheKey?.let { key ->
                for ((route, stream) in recentPluginUrls.snapshot()) {
                    if (pluginMediaKey(route.first, route.second, route.third, stream) == key) recentPluginUrls.remove(route)
                }
                activePluginCacheKey = null
                if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) {
                    scope.launch(Dispatchers.IO) { mediaCache(appContext).removeResource(key) }
                }
            }
            Log.w(TAG, "plugin stream from $providerId failed (${error.errorCodeName}); trying the next provider")
            pluginFailedProviders.getOrPut(query) { mutableSetOf() }.add(providerId)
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
                    }
                    Player.STATE_ENDED, Player.STATE_IDLE -> {
                        nativeBuffering = false
                        if (!awaitingStart && !networkRecoveryActive && rateLimitRetryJob?.isActive != true) {
                            boundState?.updatePreparingState(false)
                        }
                    }
                }
            }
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
            seekTo(ProtectedSpotify.pendingSeekPosition())
        }
        val active = webPlaybackActive()
        if (!active) {
            player?.pause()
        }
    }

    /**
     * Resolves the play URL for a query string. Uses the in-memory stream cache, Local cache
     * when available (otherwise its media source), the FLAC provider, and finally the
     * YouTube player resolution. Suspends on IO; throws when nothing resolves.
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

        // FLAC provider resolution via the plugin bridge
        val spotifyId = song?.let { spotifyTrackIdForPlayback(it) }.orEmpty()
        if (song != null && spotifyId.isNotBlank() &&
            isLosslessStreamingEnabled(appContext ?: context) &&
            quality == StreamQuality.LOSSLESS
        ) {
            val lossless = withTimeoutOrNull(8000) {
                ProviderBridge.current().losslessTrack(spotifyId, explicitRegistry[spotifyId]?.toString() ?: "", "")
            }
            if (lossless == null) {
                NetworkNotice.recordTimeout("lossless-match")
            } else {
                streamCache[query] = lossless.url
                if (!forPlayback) cacheIntro(lossless.url, appContext ?: context)
                return lossless.url
            }
        }

        // YouTube resolution (explicit YouTube link or search fallback for Spotify tracks)
        val videoId = song?.url?.let { videoIdFromYouTubeLink(it) } ?: videoIdFromYouTubeLink(query)
        if (videoId != null || (song != null && isYoutubeAudioEnabled(appContext ?: context))) {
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
    private fun mediaCache(context: Context): SimpleCache = com.music.spotui.cache.PlaybackCache.cache(context)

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
            .setUserAgent("Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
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

    private fun ensureSpotifyMatchMetadata(spotifyId: String): TrackMatchMetadata? {
        metadataRegistry[spotifyId]?.let { return it }
        val song = songBySpotifyId[spotifyId] ?: return null
        songByQuery[song.url] = song
        return null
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

    private fun stopVisualizerCaptureIfIdle(appContext: Context) {
        if (appContext != null) return
    }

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
        downloadProgressMap.computeIfPresent(query) { _, _ -> percent }
    }

    fun isDownloading(query: String): Boolean {
        reapDownloads()
        return downloadRows.isDownloading(query)
    }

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
        val expired = downloadRows.expire(System.currentTimeMillis(), DownloadRules.ROW_LIMIT_MS)
        if (expired.isEmpty()) return
        expired.forEach { query ->
            downloadingSongs.remove(query)
            downloadProgressMap.remove(query)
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
        onDownloadsChanged?.invoke()
    }

    private fun maybePrepareNextRouteForLocalPlayback() {
        val state = boundState ?: return
        val appContext = appCtx ?: return
        if (PluginRoutes.streamRouted() && !webPlaybackActive()) return
        if (!isAutoDownloadAfterPlayEnabled(appContext)) return
        if (!isSpotifyPlaybackCacheEnabled(appContext)) return
        if (!isWebPlaybackEnabled(appContext)) return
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
        // native sources) so they begin playing immediately, before the optional download.
        PlaybackStart.next(context, queue, currentSongId)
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
        onDownloadsChanged?.invoke()
        val finish: (Boolean) -> Unit = { ok ->
            finishDownloadRow(query, token, ok)
            onComplete(ok)
        }
        scope.launch(Dispatchers.Main) {
            val saved = withContext(Dispatchers.IO) { isDownloaded(appContext, song) }
            if (saved) {
                finish(true)
                return@launch
            }
            player?.let { updateKnownDuration(it) }
            val knownDuration = songByQuery[query]?.durationMs ?: 0
            val resolved = if (song.durationMs <= 0 && knownDuration > 0) song.copy(durationMs = knownDuration) else song
            val reused = withContext(Dispatchers.IO) {
                com.music.spotui.stream.DownloadReuse.start(appContext, resolved, finish)
            }
            if (!reused && !DownloadRequest.start(appContext, resolved, finish)) finish(false)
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
                                    withTimeoutOrNull(DownloadRules.ROW_LIMIT_MS) { done.await() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun downloadAll(songs: List<SongsModel>, context: Context) {
        downloadBatch(songs, context)
    }

    fun allDownloaded(songs: List<SongsModel>, context: Context): Boolean =
        songs.isNotEmpty() && songs.all { isDownloaded(context, it) }

    fun prefetch(query: String, context: Context) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val resolved = resolveStreamUrl(query, context, false)
                cacheIntro(resolved, context)
            }
        }
    }

    fun prefetchList(queries: List<String>, context: Context, count: Int = 3) {
        // Shipped behaviour: visible rows go to PlaybackStart, which caches the opening
        // seconds of each track from the preferred source (Direct included) so a tap
        // starts playback from the in-app cache.
        PlaybackStart.visible(queries, context, count)
    }

    /**
     * Registers [songs] in [songByQuery] and warms the opening seconds of the first [count]
     * tracks through [PlaybackStart.visible]. Passing [SongsModel] instances avoids null
     * lookups when a screen loads a list before any track in it has been queued.
     */
    fun prefetchSongs(songs: List<SongsModel>, context: Context, count: Int = 10, contextId: String? = null) {
        if (songs.isEmpty()) return
        registerSongs(songs)
        if (contextId != null) {
            com.music.spotui.cache.PredictiveCache.onContextOpened(context, contextId, songs)
        } else {
            com.music.spotui.cache.PredictiveCache.onVisible(context, songs.take(count.coerceAtLeast(1)))
        }
        PlaybackStart.visible(songs, context, count)
    }

    private fun openDownloadConn(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
        connection.setRequestProperty("Accept", "*/*")
        connection.connectTimeout = 30000
        connection.readTimeout = 30000
        return connection
    }

    private fun httpDownloadRanged(url: String, tmpFile: File, query: String): Long {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val connection = openDownloadConn(url)
        val responseCode = try {
            connection.responseCode
        } catch (error: java.io.InterruptedIOException) {
            NetworkNotice.recordTimeout("download")
            connection.disconnect()
            throw error
        }
        if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_PARTIAL) {
            connection.disconnect()
            return -1L
        }
        var total = connection.contentLengthLong
        if (total <= 0) {
            val contentRange = connection.getHeaderField("Content-Range")
            if (contentRange != null) {
                total = contentRange.substringAfterLast("/").toLongOrNull() ?: total
            }
        }
        val output = FileOutputStream(tmpFile)
        var downloaded = 0L
        var firstByteRecorded = false
        try {
            val input = connection.inputStream
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (!firstByteRecorded && read > 0) {
                    firstByteRecorded = true
                    val firstByteMs = (android.os.SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                    if (firstByteMs >= 3000L) {
                        NetworkNotice.recordSlowFirstBytes("download", firstByteMs)
                    } else if (firstByteMs < 2000L) {
                        NetworkNotice.recordHealthyTransfer("download", firstByteMs)
                    }
                }
                output.write(buffer, 0, read)
                downloaded += read
                if (total > 0) {
                    val pct = (downloaded * 100 / total).coerceIn(0L, 100L).toInt()
                    downloadProgressMap[query] = pct
                }
            }
        } catch (error: java.io.InterruptedIOException) {
            NetworkNotice.recordTimeout("download")
            throw error
        } finally {
            output.close()
            connection.disconnect()
        }
        return downloaded
    }

    private suspend fun downloadToFile(song: SongsModel, context: Context, showFailureToast: Boolean): Boolean {
        val appContext = context.applicationContext
        val dlQuality = getDownloadQuality(appContext)
        val ytEnabled = isYoutubeAudioEnabled(appContext)
        val lossless = isLosslessStreamingEnabled(appContext) && dlQuality.lossless
        val webAttempt = isSpotifyPlaybackCacheEnabled(appContext) && isWebPlaybackEnabled(appContext)

        if (webAttempt && song.spotifyTrackId.isNotBlank()) {
            if (promoteSpotifyCacheToDownload(song, appContext)) {
                Log.d(TAG, "promoted Spotify browser capture to download for '${song.title}'")
                return true
            }
        }
        if (!ytEnabled && !lossless) {
            lastDownloadError = "No downloadable file was cached. Play this track through Spotify once to the end so its audio is captured, then tap Download again — or enable YouTube audio / lossless streaming in Settings."
            Log.w(TAG, "download blocked for '${song.title}': YouTube audio disabled and lossless off")
            return false
        }
        if (lossless) {
            if (song.spotifyTrackId.isNotBlank() && !isDownloaded(appContext, song)) {
                val serverUp = withTimeoutOrNull(6000) { ProviderBridge.current().losslessAvailable() } ?: false
                if (serverUp) {
                    Log.d(TAG, "attempting FLAC download for '${song.title}'")
                    val flacResult = withTimeoutOrNull(30000) { downloadFlacToFile(song, appContext) }
                    if (flacResult == null) NetworkNotice.recordTimeout("flac-download")
                    if (flacResult == true) return true
                    Log.w(TAG, "FLAC download failed for '${song.title}': ${lastDownloadError ?: "unknown reason"}")
                } else {
                    Log.d(TAG, "FLAC download skipped for '${song.title}': no lossless server up")
                }
            }
        }
        if (webAttempt) {
            if (promoteSpotifyCacheToDownload(song, appContext)) return true
        }
        if (webAttempt && hasSpotifyCachedTrack(appContext, song.id.toString())) {
            lastDownloadError = "Spotify cache is ready but could not be promoted — try again"
            return false
        }
        if (!ytEnabled) {
            lastDownloadError = if (song.spotifyTrackId.isNotBlank()) {
                "No Spotify cache yet — play this track through the Firefox player once to the end so its audio is captured, then download again."
            } else {
                "No download source available — enable the YouTube audio source in Settings to download this track."
            }
            Log.w(TAG, "download blocked for '${song.title}': $lastDownloadError")
            return false
        }
        val playback = resolveYtPlayback(song.url, dlQuality.audioQuality, appContext) ?: run {
            lastDownloadError = "Couldn't resolve a stream"
            return false
        }
        val dlDir = File(appContext.filesDir, "downloads")
        dlDir.mkdirs()
        val outFile = File(dlDir, "${song.id}.m4a")
        val tmpFile = File(dlDir, "${song.id}.part")
        val bytes = httpDownloadRanged(playback.streamUrl, tmpFile, song.url)
        if (bytes <= 0) {
            tmpFile.delete()
            return false
        }
        if (!tmpFile.renameTo(outFile)) {
            lastDownloadError = "Couldn't save file"
            tmpFile.delete()
            return false
        }
        commitDownload(appContext, song, tmpFile, outFile)
        downloadProgressMap[song.url] = 100
        onDownloadsChanged?.invoke()
        return true
    }

    private suspend fun downloadFlacToFile(song: SongsModel, context: Context): Boolean {
        val appContext = context.applicationContext
        val spotifyId = spotifyTrackIdForPlayback(song)
        val songIsrc = explicitRegistry[spotifyId]?.toString() ?: ""
        val lossless = ProviderBridge.current().losslessTrack(spotifyId, songIsrc, "") ?: run {
            lastDownloadError = "Lossless provider did not answer for ID $spotifyId (ID: $spotifyId, ISRC: )"
            return false
        }
        val dlDir = File(appContext.filesDir, "downloads")
        dlDir.mkdirs()
        val outFile = File(dlDir, "${song.id}.flac")
        val tmpFile = File(dlDir, "${song.id}.part")
        val ok = if (lossless.container == "dash") {
            ProviderBridge.current().losslessDashSave(lossless.url, tmpFile)
        } else {
            httpDownloadRanged(lossless.url, tmpFile, song.url) > 0
        }
        if (!ok) {
            tmpFile.delete()
            return false
        }
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.delete()
            lastDownloadError = "Couldn't save file"
            return false
        }
        commitDownload(appContext, song, tmpFile, outFile)
        downloadProgressMap[song.url] = 100
        onDownloadsChanged?.invoke()
        return true
    }

    private suspend fun promoteSpotifyCacheToDownload(song: SongsModel, appContext: Context): Boolean {
        val cachedPath = getSpotifyCachedPath(appContext, song.id.toString()) ?: return false
        val cachedFile = File(cachedPath)
        if (!cachedFile.exists() || cachedFile.length() < MIN_CACHE_BYTES) {
            removeSpotifyCache(appContext, song.id.toString())
            return false
        }
        val ext = cachedFile.extension.ifBlank { "wav" }
        val finalFile = File(appContext.filesDir, "downloads/${song.id}.$ext")
        finalFile.parentFile?.mkdirs()
        cachedFile.copyTo(finalFile, overwrite = true)
        if (!finalFile.exists()) return false
        addDownload(appContext, song, finalFile.absolutePath)
        addSpotifyCachedTrack(appContext, song, finalFile.absolutePath)
        downloadProgressMap[song.url] = 100
        onDownloadsChanged?.invoke()
        return true
    }

    // ---- Position watch + route prefetch ----

    private val positionState = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = positionState.asStateFlow()

    private var lastSavedRestoreQuery: String = ""
    private var lastSavedRestorePosMs: Long = -1L

    private fun posSaveTick() {
        val p = player ?: return
        val appContext = appCtx ?: return
        if (!SpotifyWebPlayer.ownsPlayback && nativeIdentityByPlayer[p]?.query == currentRequest) {
            val pos = playablePosition()
            if (currentRequest != lastSavedRestoreQuery || pos != lastSavedRestorePosMs) {
                lastSavedRestoreQuery = currentRequest
                lastSavedRestorePosMs = pos
                setRestorePoint(currentRequest, pos)
            }
        }
    }

    private fun routePrefetchTick() {
        maybePrepareNextRouteForLocalPlayback()
    }

    private val positionHandler = Handler(Looper.getMainLooper())

    private val positionRunnable = object : Runnable {
        override fun run() {
            posSaveTick()
            routePrefetchTick()
            positionState.value = playablePosition()
            positionHandler.postDelayed(this, 5000L)
        }
    }

    private fun startPositionWatch() {
        positionHandler.removeCallbacks(positionRunnable)
        positionHandler.post(positionRunnable)
    }

    private fun stopPositionWatch() {
        positionHandler.removeCallbacks(positionRunnable)
    }

    // ---- Crossfade ----

    private fun sigmoid(t: Float): Float {
        return 1f / (exp((t - 0.5f) * -CF_SIGMOID_K) + 1f)
    }

    private fun expInterpolate(start: Float, end: Float, t: Float): Float {
        if (start <= 0f || end <= 0f) return start + (end - start) * t
        return exp(ln(start) + (ln(end) - ln(start)) * t)
    }

    fun triggerCrossfade(ctx: Context, configuredMs: Int) {
        val now = System.currentTimeMillis()
        if (now < nextCrossfadeAllowedAt) {
            return
        }
        nextCrossfadeAllowedAt = now + 1000L
        val effectiveMs = if (configuredMs > 0) configuredMs else crossfadeMs(ctx)
        val djMode = crossfadeDjMode(ctx)
        scope.launch { performCrossfade(effectiveMs, djMode) }
    }

    @Volatile
    private var nextCrossfadeAllowedAt: Long = 0L

    private suspend fun performCrossfade(effectiveMs: Int, djMode: Boolean) {
        val steps = 50
        val delayPerStep = maxOf(effectiveMs / 50, 20)
        val appContext = appCtx ?: return
        val bundle = createPlayerWithFilter(appContext, handleAudioFocus = false)
        val sec = bundle.player
        secondaryPlayer = sec
        secondaryPlayerFilter = bundle.filter
        secondaryPlayerVisualizer = bundle.visualizer
        if (djMode) {
            currentPlayerFilter?.let {
                it.filterType = com.music.spotui.audio.BiquadFilter.FilterType.LOW_PASS
                it.cutoffFrequencyHz = CF_LPF_START_HZ
                it.enabled = true
            }
            bundle.filter.let {
                it.filterType = com.music.spotui.audio.BiquadFilter.FilterType.HIGH_PASS
                it.cutoffFrequencyHz = CF_HPF_START_HZ
                it.enabled = true
            }
        }
        val identity = newNativePlaybackIdentity(currentRequest)
        nativeIdentityByPlayer[sec] = identity
        withContext(Dispatchers.Main) {
            SoundFx.prepareTrack(appContext, sec, songForQuery(identity.query))
            sec.setMediaItem(buildMediaItem(currentRequest, null, identity))
            sec.prepare()
            DeskVolume.exo(sec, 0f)
            sec.play()
        }
        isCrossfading = true
        crossfadeJob = scope.launch {
            for (step in 0..steps) {
                if (crossfadeJob?.isCancelled == true) break
                val fraction = step.toFloat() / steps.toFloat()
                val angle = (fraction * PI / 2f).toFloat()
                withContext(Dispatchers.Main) {
                    applyCrossfadeStep(step, angle, fraction, djMode)
                }
                delay(delayPerStep.toLong())
            }
            finalizeCrossfade()
        }
    }

    private fun applyCrossfadeStep(step: Int, angle: Float, fraction: Float, djMode: Boolean) {
        val p = player
        val sec = secondaryPlayer
        if (p != null) DeskVolume.exo(p, cos(angle.toDouble()).toFloat())
        if (sec != null) DeskVolume.exo(sec, sin(angle.toDouble()).toFloat())
        currentPlayerVisualizer?.setGain(cos(angle.toDouble()).toFloat())
        secondaryPlayerVisualizer?.setGain(sin(angle.toDouble()).toFloat())
        if (djMode) {
            currentPlayerFilter?.let { it.cutoffFrequencyHz = expInterpolate(sigmoid(fraction), CF_LPF_END_HZ, fraction) }
            secondaryPlayerFilter?.let { it.cutoffFrequencyHz = expInterpolate(CF_HPF_START_HZ, CF_HPF_END_HZ, fraction) }
        }
    }

    private fun finalizeCrossfade() {
        val sec = secondaryPlayer
        val old = player
        if (sec == null || old == null) {
            cancelCrossfade()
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
                sec.setAudioAttributes(buildAudioAttributes(), true)
                sec.setHandleAudioBecomingNoisy(true)
                val promotedLocal = synchronized(playerIsLocalSource) { playerIsLocalSource[sec] ?: true }
                markPlayerLocality(sec, promotedLocal)
                applyAudioOffloadForPlayer(appContext, sec)
                val outgoingIdentity = nativeIdentityByPlayer.remove(old)
                val finishedQuery = outgoingIdentity?.query ?: outgoingQuery
                if (!PlaybackStart.finishOrParkCrossfadedDirect(appContext, outgoingDirect, finishedQuery)) {
                    PlaybackStart.DirectPcmTap.onTrackStopping(old, appContext, finishedQuery)
                    old.stop()
                    old.release()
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
        crossfadeJob?.cancel()
        crossfadeJob = null
        secondaryPlayer?.let {
            nativeIdentityByPlayer.remove(it)
            it.stop()
            it.release()
        }
        secondaryPlayer = null
        isCrossfading = false
    }

    private fun crossfadeMs(context: Context): Int {
        return getCrossfadeMs(context).let { if (it <= 0) 5000 else it }
    }

    private fun crossfadeDjMode(context: Context): Boolean {
        return isCrossfadeDjMode(context)
    }

    // ---- Sleep timer ----

    private var sleepJob: Job? = null
    @Volatile
    var sleepTimerEndAt: Long = 0L

    fun setSleepTimer(durationMillis: Long) {
        cancelSleepTimer()
        val endAt = System.currentTimeMillis() + durationMillis
        sleepTimerEndAt = endAt
        sleepJob = scope.launch {
            delay(durationMillis)
            withContext(Dispatchers.Main) {
                pause()
                sleepTimerEndAt = 0L
            }
        }
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        sleepTimerEndAt = 0L
    }

    // ---- Mini helpers for shipped API parity ----

    private val latestSeekTarget: Long = 0L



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

    private fun foldLatinDiacritics(text: String): String = normalizedForMatch(text)

    private fun bigramSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val la = a.windowed(2, 1, false).toSet()
        val lb = b.windowed(2, 1, false).toSet()
        val intersection = (la intersect lb).size
        val union = (la union lb).size
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    private val terms = listOf("liam", "feat", "live", "remastered")
    private val markerPattern = Regex("(?i)\\(.*?\\).*|\\[.*?\\].*")

    data class VersionMarker(val contains: Boolean, val firstStart: Int, val firstEnd: Int, val length: Int)

    private val versionMarkers: List<VersionMarker> = listOf()
    private val hardVersionMarkers: List<VersionMarker> = listOf()
    private val names = listOf<String>()

    private val alternateVersionMarkers: List<Pair<String, Int>> = listOf()

    private fun ytmusicTransferScore(candidate: com.metrolist.innertube.models.SongItem, expected: String, expectedDurationMs: Int): CandidateScore {
        val titleSimilarity = bigramSimilarity(normalizedForMatch(expected), normalizedForMatch(candidate.title))
        val durationMillis = (candidate.duration ?: 0) * 1000L
        val durationScore = if (expectedDurationMs > 0 && durationMillis > 0) {
            val diff = kotlin.math.abs(durationMillis - expectedDurationMs.toLong()).toDouble()
            1.0 - (diff / maxOf(expectedDurationMs.toDouble(), 1.0))
        } else 0.0
        val overall = (titleSimilarity * 0.8 + durationScore * 0.2).coerceIn(0.0, 1.0)
        val score = maxOf(overall * (if (candidate.isVideoSong) 1.0 else 2.0) - 0.0, 0.0)
        val titleScore = bigramSimilarity(normalizedForMatch(expected), normalizedForMatch(candidate.title))
        val bigram = bigramSimilarity(normalizedForMatch(expected), normalizedForMatch(candidate.title))
        return CandidateScore(candidate, score, titleScore, bigram, titleScore, titleScore, durationScore, 0)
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

    private fun isAcceptableMatch(score: CandidateScore): Boolean = score.score >= 0.5

    private suspend fun fetchSpotifyTrack(spotifyId: String): SpotifyTrack? {
        return try {
            Spotify.track(spotifyId).getOrNull()
        } catch (ignored: Exception) {
            null
        }
    }

    private suspend fun resolveVideoCandidates(searchText: String, filter: com.metrolist.innertube.YouTube.SearchFilter): List<com.metrolist.innertube.models.SongItem> {
        val result = com.metrolist.innertube.YouTube.search(searchText, filter)
        return result.getOrNull()?.items?.filterIsInstance<com.metrolist.innertube.models.SongItem>() ?: emptyList()
    }

    val mediaSourceChain: DefaultMediaSourceFactory? = null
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
