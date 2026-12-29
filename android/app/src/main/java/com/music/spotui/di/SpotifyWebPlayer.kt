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

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.C
import com.music.spotui.data.preferences.CROSSFADE_MAX_MS
import com.music.spotui.data.preferences.getCrossfadeMs
import com.music.spotui.data.preferences.isSpotifyPlaybackCacheEnabled
import com.music.spotui.lyrics.ResourceBrowser
import com.music.spotui.lyrics.SpicyIdle
import com.music.spotui.lyrics.SpicyStreamClock
import com.music.spotui.play.LocalShuffle
import com.music.spotui.stream.DrmareBrowser
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackAccounts
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.stream.ProtectedBrowser
import com.music.spotui.stream.ProtectedSpotify
import com.music.spotui.webengine.FirefoxEngineRuntime
import java.io.File
import kotlin.math.abs
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * Hosts the Spotify web player and relays transport commands to it.
 *
 * The player runs inside a GeckoView session that loads the Spotify web application. A bundled
 * WebExtension bridges page state back to this class: it reports the item that is playing, the
 * transport state and the playback position, and it accepts commands for play, pause, seek and
 * navigation. This class owns that state, reconciles it with the native player, publishes it to
 * the rest of the framework through [onStateChangedCallback], and decides when native audio output may
 * run alongside the page.
 *
 * All mutable state is process-wide because the web player is a single shared session. Methods
 * that touch the session, the extension port or the handler run on the main thread unless noted.
 */
object SpotifyWebPlayer {
    private const val TAG = "SpotifyWebPlayer"

    /** How long a bridge clock report stays authoritative for native position reconciliation. */
    private const val AUTHORITATIVE_BRIDGE_CLOCK_FRESHNESS_MS = 2500L

    /** How long a blank document may persist before recovery reloads the page. */
    private const val BLANK_DOCUMENT_GRACE_MS = 7000L

    private const val BRIDGE_ID = "spotui-spotify-bridge@spotui.local"
    private const val BRIDGE_URI = "resource://android/assets/spotify_bridge/"
    private const val BUNDLED_UBLOCK_VERSION = "1.73.0"

    /** Ignore a terminal callback that arrives this soon after a requested play. */
    private const val INITIAL_NATIVE_TERMINAL_GRACE_MS = 5000L

    private const val MAX_BLANK_DOCUMENT_RECOVERIES = 3

    /** How long a page token without an expiry time is treated as valid: ten minutes. */
    private const val PAGE_TOKEN_FALLBACK_MS = 10L * 60L * 1000L
    private const val MAX_MISMATCHED_MEDIA_RECOVERIES = 2
    private const val MAX_TAB_UNMUTE_ATTEMPTS = 3
    private const val MISMATCHED_MEDIA_RETRY_DELAY_MS = 350L
    private const val MISMATCHED_METADATA_GRACE_MS = 1500L
    private const val NATIVE_APP = "spotui.spotify_bridge"
    private const val NATIVE_HANDOFF_URI = "about:blank"
    private const val PLAYBACK_START_RETRY_MS = 12000L
    private const val RESTORED_DOCUMENT_CORRECTION_WINDOW_MS = 5000L
    private const val RUNTIME_CONFIG_FILE = "spotify-geckoview.yaml"
    private const val SEEK_DECODER_TRANSITION_GRACE_MS = 5000L
    private const val SPOTIFY_AD_GUARD_VERSION = "1.0"
    private const val SPOTIFY_HOME = "https://open.spotify.com/"
    private const val SPOTIFY_LOGIN =
        "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
    private const val SPOTIFY_ORIGIN = "https://open.spotify.com"
    private const val TAB_UNMUTE_RETRY_MS = 150L
    private const val UBLOCK_ID = "uBlock0@raymondhill.net"
    private const val UBLOCK_URI = "resource://android/assets/ublock_origin-1.73.0.xpi"
    private const val UNEXPECTED_STOP_GRACE_MS = 1500L

    private val spotifyIdPattern = Regex("[A-Za-z0-9]{22}")
    private val spotifyRoutePattern =
        Regex("^https://open\\.spotify\\.com/(track|episode|playlist|collection)/([A-Za-z0-9]{5,22})(?:[/?#]|$)")

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Reported position source for the current item, kept while playback is owned. */
    private val verifiedProgressClock = VerifiedPlaybackClock()

    // ---------------------------------------------------------------------------------------
    // Browser and bridge state
    // ---------------------------------------------------------------------------------------

    @JvmField
    @Volatile
    var bridgePort: WebExtension.Port? = null

    @Volatile
    private var bridgeExtension: WebExtension? = null

    @Volatile
    private var bridgeConnected = false

    @Volatile
    private var geckoRuntime: GeckoRuntime? = null

    @JvmField
    @Volatile
    var geckoSession: GeckoSession? = null

    @JvmField
    @Volatile
    var geckoView: GeckoView? = null

    @Volatile
    private var hostActivityState: Activity? = null

    @JvmField
    @Volatile
    var browserVisible = false

    @Volatile
    private var browserParkedForNativePlayback = false

    @JvmField
    @Volatile
    var browserShownForLogin = false

    @Volatile
    private var pageReadyState = false

    @Volatile
    private var canPlayState = false

    @Volatile
    private var authenticated = false

    @Volatile
    private var loginRequired = true

    @Volatile
    private var loginStateKnown = false

    @Volatile
    private var documentErrored = false

    @Volatile
    private var statusState = "Not attached"

    @Volatile
    private var lastErrorState: String? = null

    @Volatile
    private var adBlockerStatusState = "uBlock Origin not started"

    @Volatile
    private var spotifyAdGuardStatusState = "SpotUI Ad Guard not started"

    @Volatile
    private var connectionCushionStatusState = "Persistent WebView cache enabled"

    @Volatile
    private var persistentCacheEnabled = true

    @Volatile
    private var currentDocumentUri = ""

    @Volatile
    private var restoredDocumentUri = ""

    @Volatile
    private var restoredDocumentCorrectionPending = false

    @Volatile
    private var restoredDocumentCorrectionDeadlineMs = 0L

    private var parkedDocumentCorrectionPending = false

    private var mobileLoginViewport = false

    @Volatile
    private var returnToAppControl: TextView? = null

    @Volatile
    private var authCookiesCaptured = false

    @Volatile
    private var authCookiesRequestedTick = 0

    /**
     * When the token the page minted last expires, in epoch milliseconds. The page is asked for
     * another token only after that (see [browserTokenValid]).
     */
    @Volatile
    private var pageTokenExpiresAtMs = 0L

    @Volatile
    private var lastToast: String? = null

    private var blankDocumentSince = 0L
    private var blankDocumentRecoveryAttempts = 0
    private var lastBlankDocumentRecoveryAt = 0L
    private var pageErrorRecoveryAttempts = 0
    private var lastPageErrorRecoveryAt = 0L

    // ---------------------------------------------------------------------------------------
    // Requested item and observed page state
    // ---------------------------------------------------------------------------------------

    @Volatile
    private var routeKindState = ""

    @Volatile
    private var routeIdState = ""

    @Volatile
    private var observedPageKind = ""

    @Volatile
    private var observedPageId = ""

    @Volatile
    private var currentItemKindState = ""

    @Volatile
    private var currentItemIdState = ""

    private var lastRequestedKind: String? = null
    private var lastRequestedTrack: String? = null
    private var lastRequestedContextKind: String? = null
    private var lastRequestedContextId: String? = null
    private var lastRequestedContextIndex = -1
    private var lastRequestedContextSize = 0
    private var lastRouteCommandDispatchKey = ""
    private var lastConfirmedPlaybackKey = ""
    private var lastPlaybackSourceKey = ""
    private var lastLoggedState = ""
    private var lastCaptureRequestedKey = ""
    private var lastSuppressedMismatchedItem: String? = null
    private var endedHandledForRequest: String? = null
    private var playbackErrorRecoveryAttemptedForRequest: String? = null
    private var adInterruptionForRequest = ""
    private var dispatchedPreparedTransition: String? = null
    private var preparedTransition: String? = null
    private var preparedTransitionAllowsSpotifyAutoNext = false
    private var preparedRetryAt = 0L

    @Volatile
    private var silentPrefetchTrack: String? = null

    private var silentRouteCommandPendingSince = 0L

    // ---------------------------------------------------------------------------------------
    // Playback state
    // ---------------------------------------------------------------------------------------

    @Volatile
    private var ownsPlaybackState = false

    @Volatile
    private var playbackRequestedState = false

    @Volatile
    private var rawBrowserPlaying = false

    @Volatile
    private var isPlayingState = false

    @Volatile
    private var isAudibleState = false

    @Volatile
    private var controlsAvailable = false

    @Volatile
    private var positionState = 0L

    @Volatile
    private var durationState = 0L

    @Volatile
    private var activeGeckoMediaSession: MediaSession? = null

    /** The page's media session that plays, or null; read by the lyric clock. */
    val activeMediaSession: MediaSession? get() = activeGeckoMediaSession

    @Volatile
    private var staleGeckoMediaSession: MediaSession? = null

    /** Shuffle value last reported by the page rather than requested by the framework. */
    @Volatile
    private var spotifyShuffleModeState = SpotifyShuffleMode.UNKNOWN

    @Volatile
    private var requestedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN

    private var lastDispatchedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN

    private var shuffleTransportTransitionPending = false
    private var shuffleTransitionPreviousId: String? = null
    private var shuffleTransitionStartedAt = 0L
    private var lastShuffleSuccessorRecoveryAt = 0L

    /** Duration in milliseconds the web player crossfades between items. */
    @Volatile
    private var crossfadeDurationMs = 0

    private var expectedMediaTitle = ""
    private var expectedMediaArtist = ""
    private var expectedMediaDurationMs = 0L
    private var nativeMediaTitle = ""
    private var nativeMediaArtist = ""
    private var nativeDurationMs = 0L
    private var nativePositionMs = 0L

    private var lastObservedBridgeClockPositionMs = Long.MIN_VALUE
    private var authoritativeBridgeClockItemKey = ""
    private var authoritativeBridgeClockObservedAtMs = 0L

    // ---------------------------------------------------------------------------------------
    // Output gate, recovery and callbacks
    // ---------------------------------------------------------------------------------------

    private var nativeOutputGatePhase = SpotifyPlaybackGuard.NativeOutputGatePhase.IDLE

    @Volatile
    private var bridgeOutputSilenced = true

    private var nativePlayGeneration = 0L
    private var consumedNativePlayGeneration = 0L
    private var nativeGateFirstPositionMs = -1L
    private var nativeGatePreviousPositionMs = -1L
    private var nativeGateMonotonicSamples = 0
    private var nativeGateStartedAtMs = 0L

    private var guardedNativeHandoff = false
    private var exactPlaybackEverConfirmed = false
    private var exactPlaybackStartedAt = 0L
    private var initialNativeTerminalSeen = false

    private var initialBridgeUnmute: Runnable? = null
    private var initialBridgeUnmuteDueAt = 0L
    private var initialBridgeUnmuteRequiresNativeMetadata = false
    private var initialBridgeUnmuteKey = ""
    private var initialBridgeUnmuteDeliveredKey = ""

    private var tabAudioMuted = false
    private var tabAudioGateKey = ""
    private var tabUnmuteAttempt = 0
    private var tabUnmuteInFlightKey = ""
    private var tabUnmuteInFlightSince = 0L
    private var tabUnmuteLifecycleGeneration = 0L
    private var tabUnmuteRetry: Runnable? = null
    private var lastHandledTabUnmuteFailure = ""

    private var mismatchedMediaPause: Runnable? = null
    private val foreignAutoplay = ForeignAutoplayClock()
    private var mismatchedMediaRecoveryAttempts = 0
    private var lastBridgeTransportPlaying = false
    private var contextContinuationAwaitingFreshClock = false

    private var unexpectedStopRecovery: Runnable? = null
    private var unexpectedStopRecoveryAttempts = 0
    private var lastUnexpectedStopRecoveryAt = 0L

    private var verifiedNativeEndGuard: Runnable? = null

    private var seekRequestKey = ""
    private var seekRequestedAtMs = 0L
    private var seekTargetMs = 0L
    private var seekRecoveryCheck: Runnable? = null

    private var pendingCommand: JSONObject? = null
    private var pendingResumePositionMs = 0L
    private var pendingResumeSeekArmed = false
    private var lastResumeSeekDispatchAt = 0L
    private var lastResumeSeekMediaSession: MediaSession? = null
    private var resumeOriginMediaSession: MediaSession? = null
    private var resumeStartedAt = 0L
    private var resumeSeekRunnable: Runnable? = null
    private var playbackEndWaitingForPause: PendingPlaybackEnd? = null

    private var polling = false
    private var navigationFallback: Runnable? = null
    private var playbackRetry: Runnable? = null
    private var playbackReload: Runnable? = null
    private var playbackTimeout: Runnable? = null

    @Volatile
    private var onStateChangedCallback: (() -> Unit)? = null

    @Volatile
    private var onPlaybackUnavailableCallback: (() -> Unit)? = null

    @Volatile
    private var onPlaybackEndedCallback: ((String, String) -> Unit)? = null

    @Volatile
    private var onContextSuccessorCallback: ((ContextSuccessor) -> Unit)? = null

    @Volatile
    private var onPlaybackSourceAvailableCallback: ((String, String, String) -> Unit)? = null

    /**
     * An item whose playback has reached its end and is waiting for the page to confirm the pause.
     */
    private var requestEpoch = 0L
    private var confirmedSelection: Triple<Long, Int, Int>? = null
    private var deliveredEpoch = -1L
    private var previousRoute: String? = null
    private var repeatedRoute = false
    private fun startCompletionEpoch() {
        ++requestEpoch
        confirmedSelection = null
        playbackEndWaitingForPause = null
        endedHandledForRequest = null
        val route = lastRequestedTrack?.let { "$lastRequestedKind:$it" }
        repeatedRoute = route != null && route == previousRoute
        if (route != null) previousRoute = route
    }
    private data class PendingPlaybackEnd(val kind: String, val id: String, val epoch: Long, val selection: Triple<Long, Int, Int>)
    private fun completion(kind: String, id: String): PendingPlaybackEnd? {
        val selection = confirmedSelection ?: return null
        if (!ownsPlaybackState || kind != lastRequestedKind || id != lastRequestedTrack ||
            requestEpoch == deliveredEpoch || endedHandledForRequest != null ||
            selection != SongPlayer.webSelection()) return null
        return PendingPlaybackEnd(kind, id, requestEpoch, selection)
    }

    /**
     * What a caller must do after handing playback back from the web player to the native player.
     *
     * @param waitForSpotifyTeardown true when the caller should wait for the page to stop its
     *   own audio before starting native playback.
     * @param reassertLocalPlayback true when the caller should re-assert native playback after
     *   the handoff, because the page may have paused the shared media session.
     */
    data class NativeHandoffPlan(
        val waitForSpotifyTeardown: Boolean,
        val reassertLocalPlayback: Boolean,
    )

    /**
     * An item the web player advanced to inside a playlist or collection.
     *
     * @param previousId id of the item that finished.
     * @param reason short tag describing why the successor was reported.
     */
    data class ContextSuccessor(
        val previousId: String,
        val id: String,
        val title: String,
        val artist: String,
        val album: String,
        val artwork: String,
        val durationState: Long,
        val shuffleMode: SpotifyShuffleMode,
        val reason: String,
    )

    private val verifiedProgressTicker = object : Runnable {
        override fun run() {
            if (ownsPlaybackState && isAudibleState && !browserParkedForNativePlayback) {
                publishVerifiedProgress(verifiedProgressClock.snapshot(SystemClock.elapsedRealtime()), false)
                val activity = hostActivityState
                mainHandler.postDelayed(this, if (activity == null || !activity.hasWindowFocus()) 5000L else 1000L)
            }
        }
    }
    // ---------------------------------------------------------------------------------------
    // Read-only view of the player state
    // ---------------------------------------------------------------------------------------

    /** True once the bridge reports that the Spotify page finished loading. */
    val pageReady: Boolean
        get() = pageReadyState

    /** True when the bridge reports a signed-in session and usable playback controls. */
    val canPlay: Boolean
        get() = canPlayState

    /** True when the page needs the user to sign in before it can play anything. */
    val requiresLogin: Boolean
        get() = if (canPlayState) loginStateKnown && loginRequired else true

    /** True when a playback request can be accepted without attaching the browser first. */
    val canAcceptPlaybackRequest: Boolean
        get() = FirefoxEngineRuntime.isInstalled() && (geckoSession != null || SpicyIdle.canWake())

    val ownsPlayback: Boolean
        get() = ownsPlaybackState

    /** Title the page's media session reports for the item it is playing, or empty. */
    val pageMediaTitle: String
        get() = nativeMediaTitle

    /** Playback position in milliseconds, taken from the engine when it owns the session. */
    val positionMs: Long
        get() = if (FirefoxEngineRuntime.active()) FirefoxEngineRuntime.position() else positionState

    val durationMs: Long
        get() = durationState

    /**
     * True when the requested item is the verified item, its output gate is open, and the page
     * audio is no longer silenced.
     */
    val isVerifiedOutputOpen: Boolean
        get() {
            val kind = lastRequestedKind ?: return false
            val id = lastRequestedTrack ?: return false
            if (!playbackRequestedState) return false
            return initialBridgeUnmuteDeliveredKey == "$kind:$id" &&
                nativeOutputGatePhase == SpotifyPlaybackGuard.NativeOutputGatePhase.OPEN &&
                !bridgeOutputSilenced
        }

    val playbackRequested: Boolean
        get() = playbackRequestedState

    /** True while the page reports playback and its output is allowed. */
    val isPlaying: Boolean
        get() = if (isPlayingState) FirefoxEngineRuntime.outputAllowed() else isPlayingState

    /** True while the page reports audible output and that output is allowed. */
    val isAudible: Boolean
        get() = if (isAudibleState) FirefoxEngineRuntime.outputAllowed() else isAudibleState

    /** True while a requested item is owned but not yet audible. */
    val isPreparing: Boolean
        get() = ownsPlaybackState && playbackRequestedState && !isAudibleState

    /** True once the page started playing the item this class asked for. */
    val hasStartedRequestedRoutePlayback: Boolean
        get() = SpotifyPlaybackGuard.hasStartedRequestedRoutePlayback(
            rawBrowserPlaying,
            ownsPlaybackState,
            playbackRequestedState,
            lastRequestedKind,
            lastRequestedTrack,
            routeKindState,
            routeIdState,
        )

    val status: String
        get() = statusState

    /** True while the browser surface is shown over the app. */
    fun getBrowserVisible(): Boolean = browserVisible

    val lastError: String?
        get() = lastErrorState

    val adBlockerStatus: String
        get() = adBlockerStatusState

    val spotifyAdGuardStatus: String
        get() = spotifyAdGuardStatusState

    val connectionCushionStatus: String
        get() = connectionCushionStatusState

    /** Called whenever the published state may have changed. */
    var onStateChanged: (() -> Unit)?
        get() = onStateChangedCallback
        set(value) {
            onStateChangedCallback = value
        }

    /** Called when the page cannot play the requested item and the framework should fall back. */
    var onPlaybackUnavailable: (() -> Unit)?
        get() = onPlaybackUnavailableCallback
        set(value) {
            onPlaybackUnavailableCallback = value
        }

    /** Called with the kind and id of an item whose playback reached its end. */
    var onPlaybackEnded: ((String, String) -> Unit)?
        get() = onPlaybackEndedCallback
        set(value) {
            onPlaybackEndedCallback = value
        }

    /** Called when the page advanced to another item inside the current playlist or collection. */
    var onContextSuccessor: ((ContextSuccessor) -> Unit)?
        get() = onContextSuccessorCallback
        set(value) {
            onContextSuccessorCallback = value
        }

    /**
     * Called with the kind, id and source of an item the page can provide, so the native player can
     * take over its audio.
     */
    var onPlaybackSourceAvailable: ((String, String, String) -> Unit)?
        get() = onPlaybackSourceAvailableCallback
        set(value) {
            onPlaybackSourceAvailableCallback = value
        }

    val isSilentPrefetching: Boolean
        get() = silentPrefetchTrack != null

    val silentPrefetchTarget: String?
        get() = silentPrefetchTrack

    var hostActivity: Activity?
        get() = hostActivityState
        set(value) {
            hostActivityState = value
        }

    /**
     * True when [trackId] is the item currently streaming through the page, either as the silently
     * prefetched item or as the audible, owned item.
     */
    fun isStreamingTrack(trackId: String): Boolean {
        if (!spotifyIdPattern.matches(trackId)) return false
        if (isSilentPrefetching && silentPrefetchTrack == trackId) return true
        return ownsPlaybackState && currentItemIdState == trackId && isAudibleState
    }

    /** True when the verified current item is [kind]:[id]. */
    fun isCurrentItem(kind: String, id: String): Boolean =
        bridgeConnected && SpotifyPlaybackGuard.isExactCurrentItem(kind, id, currentItemKindState, currentItemIdState)

    /** True when the page is showing [kind]:[id] as its current context. */
    fun isCurrentPlaybackContext(kind: String, id: String): Boolean =
        bridgeConnected && observedPageKind == kind && observedPageId == id

    /** True when the page reported an item and nothing is waiting to be confirmed. */
    fun hasVerifiedCurrentItem(): Boolean =
        bridgeConnected && currentItemKindState.isNotBlank() && currentItemIdState.isNotBlank()

    val currentItemId: String
        get() = currentItemIdState

    /** The track id of the latest track request, or null when the latest request was not for a track. */
    val requestedTrackId: String?
        get() = if (lastRequestedKind == "track") lastRequestedTrack else null

    val currentItemKind: String
        get() = currentItemKindState

    // ---------------------------------------------------------------------------------------
    // Raw page state shared with the web-engine components
    // The web engine plugin calls these accessors by symbol from its own dex, so they have no
    // caller in this repository and must not be removed as unused.
    // ---------------------------------------------------------------------------------------

    /**
     * True while the page reports playing output, before the native output gate is applied.
     *
     * The engine components reconcile the page with the native player and need the value the page
     * reported rather than the gated value published to the interface.
     */
    val reportedPlaying: Boolean
        get() = isPlayingState

    /** True while the page reports audible output, before the native output gate is applied. */
    val reportedAudible: Boolean
        get() = isAudibleState

    /** Playback position reported by the progress ticker, before any engine clock replacement. */
    val reportedPositionMs: Long
        get() = positionState

    /** Records the playing state the page reported. */
    fun setReportedPlaying(value: Boolean) {
        isPlayingState = value
    }

    /** Records the audible state the page reported. */
    fun setReportedAudible(value: Boolean) {
        isAudibleState = value
    }

    /** Records the playback position the page reported. */
    fun setReportedPositionMs(value: Long) {
        positionState = value
    }

    /** Records the item the page reported as current. */
    fun setCurrentItemId(value: String) {
        currentItemIdState = value
    }

    /** Records the kind of item the page reported as current. */
    fun setCurrentItemKind(value: String) {
        currentItemKindState = value
    }

    /** Records the duration of the item the page reported as current. */
    fun setDurationMs(value: Long) {
        durationState = value
    }

    /** Records whether this class currently owns the shared playback transport. */
    fun setOwnsPlayback(value: Boolean) {
        ownsPlaybackState = value
    }

    /** Records whether playback of the requested item has been asked for. */
    fun setPlaybackRequested(value: Boolean) {
        playbackRequestedState = value
    }

    /** Records whether the page finished loading its document. */
    fun setPageReady(value: Boolean) {
        pageReadyState = value
    }

    // ---------------------------------------------------------------------------------------
    // Browser idle state shared with the memory and lyric components
    // ---------------------------------------------------------------------------------------

    /**
     * Raw transport state the page reported, before this class decided whether to own it.
     *
     * The idle check in [com.music.spotui.lyrics.SpicyIdle] needs the page's own value: the
     * published [isPlaying] applies the native output gate and would hide a page that is still
     * running in the background.
     */
    @Volatile
    internal var startProgressSerial: Long = 0L
        private set
    private var startProgressPosition = -1L

    /**
     * Elapsed-realtime time of the last clock movement reported while a Spotify advertisement was held for
     * the requested track, or 0 when none was seen since the request started. The start watchdog and the
     * start timers treat an advertisement whose clock still moves as playing, so a real advertisement is not
     * cut off by them.
     */
    @Volatile
    internal var advertisementProgressAt: Long = 0L
        private set

    /** True while the clock of a held advertisement moved within the start stall limit. */
    val advertisementClockAdvancing: Boolean
        get() = advertisementProgressAt > 0L &&
            PlaybackTransitionGuard.advertisementHoldsRequest(android.os.SystemClock.elapsedRealtime() - advertisementProgressAt)

    /** Records clock movement that the engine reported while an advertisement was held. */
    fun noteAdvertisementClockProgress() {
        advertisementProgressAt = android.os.SystemClock.elapsedRealtime()
    }

    val browserReportedPlaying: Boolean
        get() = rawBrowserPlaying

    /** True while a resume seek is waiting for the page to settle. */
    val resumeSeekPending: Boolean
        get() = pendingResumeSeekArmed

    /** True while a shuffle transport transition is in flight. */
    val shuffleTransitionPending: Boolean
        get() = shuffleTransportTransitionPending

    /** Key of the item prepared for the next transition, when one is queued. */
    val preparedTransitionKey: String?
        get() = preparedTransition

    /** Command waiting for the bridge, when one is queued. */
    val pendingRouteCommand: JSONObject?
        get() = pendingCommand

    /** True while the control bridge is connected. */
    val controlBridgeConnected: Boolean
        get() = bridgeConnected

    /**
     * Marks the browser as active again before the idle check recreates its surface.
     *
     * A parked document is restored in place by [restoreParkedSession]; this entry point exists
     * for the idle check, which attaches a new surface from scratch.
     */
    fun clearBrowserParked() {
        browserParkedForNativePlayback = false
    }

    /**
     * Parks the document for the idle check.
     *
     * @param reason short tag recorded in the log line that describes why the page was parked.
     */
    fun parkDocument(reason: String) {
        parkSpotifyDocument(reason)
    }

    /**
     * Releases the bridge and page state after the idle check parks the document.
     *
     * @param clearPendingCommand true when the queued command only releases the page; a command
     *   that still needs an answer keeps its place in the queue.
     */
    fun releaseBridgeStateForIdle(clearPendingCommand: Boolean) {
        bridgePort = null
        bridgeConnected = false
        pageReadyState = false
        controlsAvailable = false
        activeGeckoMediaSession = null
        currentDocumentUri = ""
        dispatchedPreparedTransition = null
        preparedRetryAt = 0L
        if (clearPendingCommand) {
            pendingCommand = null
        }
    }

    /** Removes the engine surface after the idle check closed the session it belonged to. */
    fun detachSurfaceForIdle() {
        detachSurface()
    }

    // ---------------------------------------------------------------------------------------
    // Shuffle and crossfade
    // ---------------------------------------------------------------------------------------

    /** Shuffle mode shared with the rest of the framework. */
    val spotifyShuffleMode: SpotifyShuffleMode
        get() = SpotifyShuffleMode.fromWireValue(LocalShuffle.wire())

    /** Shuffle mode shown in the player UI. */
    val displayedSpotifyShuffleMode: SpotifyShuffleMode
        get() = SpotifyShuffleMode.fromWireValue(LocalShuffle.wire())

    /**
     * Stores [mode] as the framework-wide shuffle mode.
     *
     * @return true when the stored value changed, in which case the state listener has been called.
     */
    fun setSpotifyShuffleMode(mode: SpotifyShuffleMode): Boolean {
        val changed = LocalShuffle.set(mode.wireValue)
        if (changed) {
            onStateChangedCallback?.invoke()
        }
        return changed
    }

    /** The web player always offers shuffle; the framework decides whether it is used. */
    val canUseSpotifyShuffle: Boolean
        get() = true

    /** True while shuffling is active for the page. */
    fun isSpotifyShuffleActive(): Boolean = false

    /** The page advances shuffled queues itself, so there is no shuffled next step to request. */
    fun nextShuffled(): Boolean = false

    /** The page advances shuffled queues itself, so there is no shuffled previous step to request. */
    fun previousShuffled(): Boolean = false

    /** The page advances shuffled queues itself, so no successor can be awaited. */
    fun prepareShuffledNext(): Boolean = false

    /** The page advances shuffled queues itself, so there is no successor to await. */
    fun awaitShuffledSuccessor(completedTrackId: String): Boolean = false

    /**
     * Sends the current crossfade duration to the page.
     *
     * Values below zero are treated as zero. Values above [CROSSFADE_MAX_MS] are replaced by that
     * maximum rather than clamped, matching the settings screen's ceiling.
     */
    fun setCrossfadeDurationMs(ms: Int) {
        val value = when {
            ms < 0 -> 0
            ms > CROSSFADE_MAX_MS -> CROSSFADE_MAX_MS
            else -> ms
        }
        crossfadeDurationMs = value
        val port = bridgePort ?: return
        if (!bridgeConnected) return
        try {
            port.postMessage(JSONObject().put("type", "setCrossfadeDuration").put("durationMs", value))
        } catch (error: Throwable) {
            Log.w(TAG, "crossfade setting dispatch failed", error)
        }
    }

    /** Sends the requested shuffle mode once the page shows the context it applies to. */
    private fun dispatchRequestedSpotifyShuffleMode() {
        val mode = requestedSpotifyShuffleMode
        if (mode == SpotifyShuffleMode.UNKNOWN) return
        val context = activeSpotifyPlaybackContext() ?: return
        val port = bridgePort ?: return
        if (browserParkedForNativePlayback || browserVisible || !bridgeConnected || !pageReadyState ||
            !controlsAvailable || !authenticated || adInterruptionForRequest.isNotBlank()
        ) {
            return
        }
        if (observedPageKind != context.first || observedPageId != context.second) return
        if (lastDispatchedSpotifyShuffleMode == mode) return
        lastDispatchedSpotifyShuffleMode = mode
        port.postMessage(JSONObject().put("type", "setShuffleMode").put("mode", mode.wireValue))
    }

    /** True when a reported metadata update belongs to the item that just finished shuffling. */
    fun shouldIgnoreStaleShuffleMetadata(title: String?, artist: String?, mediaSession: MediaSession?): Boolean {
        if (hasPendingShuffleTransportTransition() && lastConfirmedPlaybackKey.isNotBlank()) {
            val authority = authoritativeBridgeClockItemKey
            if (authority.isNotBlank() && authority == expectedPlaybackItemKey()) {
                if (currentItemKindState + ":" + currentItemIdState == authority) {
                    val expectedTitle = expectedMediaTitle
                    if (expectedTitle.isNotBlank()) {
                        if (SpotifyPlaybackGuard.metadataMatchesExpected(expectedTitle, expectedMediaArtist, title, artist)) {
                            staleGeckoMediaSession = null
                            return false
                        }
                        staleGeckoMediaSession = mediaSession
                        Log.w(
                            TAG,
                            "ignoring stale shuffle WebView metadata title=" + title +
                                " expected=" + expectedMediaTitle + " authority=" + authority,
                        )
                        return true
                    }
                }
            }
        }
        staleGeckoMediaSession = null
        return false
    }

    /** True when a play callback comes from the media session whose metadata was just rejected. */
    fun shouldIgnoreStaleShufflePlay(mediaSession: MediaSession?): Boolean {
        if (staleGeckoMediaSession != mediaSession) return false
        Log.w(TAG, "ignoring stale shuffle WebView MediaSession onPlay")
        return true
    }

    /** Re-arms the successor the page reported after a shuffle transition. */
    fun recoverBrowserAuthoritativeShuffleSuccessor(): Boolean {
        if (!hasPendingShuffleTransportTransition()) return false
        val expected = expectedPlaybackItemKey()
        if (expected != authoritativeBridgeClockItemKey || lastConfirmedPlaybackKey.isBlank()) return false
        if (currentItemKindState + ":" + currentItemIdState == expected || lastRequestedKind != "track") return false
        val requestedTrack = lastRequestedTrack
        if (requestedTrack.isNullOrBlank()) return false
        val previous = shuffleTransitionPreviousId ?: currentItemIdState
        if (previous.isBlank()) return false
        val contextKind = lastRequestedContextKind ?: return false
        val contextId = lastRequestedContextId ?: return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastShuffleSuccessorRecoveryAt < 1200L) return true
        lastShuffleSuccessorRecoveryAt = now
        Log.w(TAG, "rearming browser-authoritative shuffle successor previous=" + previous + " next=" + requestedTrack)
        continueContext(
            previous,
            requestedTrack,
            expectedMediaTitle ?: "",
            expectedMediaArtist ?: "",
            expectedMediaDurationMs,
            contextKind,
            contextId,
            lastRequestedContextIndex,
            lastRequestedContextSize,
        )
        return true
    }

    /** Remembers the item that finished so a shuffle successor can be matched against it. */
    private fun markShuffleTransportTransition(previousId: String) {
        if (!spotifyIdPattern.matches(previousId)) return
        shuffleTransportTransitionPending = true
        shuffleTransitionPreviousId = previousId
        shuffleTransitionStartedAt = SystemClock.elapsedRealtime()
    }

    private fun clearShuffleTransportTransition() {
        shuffleTransportTransitionPending = false
        shuffleTransitionPreviousId = null
        shuffleTransitionStartedAt = 0L
    }

    /** True while a shuffle transition is still within its retry window. */
    private fun hasPendingShuffleTransportTransition(): Boolean {
        if (!shuffleTransportTransitionPending) return false
        if (SystemClock.elapsedRealtime() - shuffleTransitionStartedAt <= PLAYBACK_START_RETRY_MS) return true
        clearShuffleTransportTransition()
        return false
    }

    // ---------------------------------------------------------------------------------------
    // Status and verified progress
    // ---------------------------------------------------------------------------------------

    private fun setStatus(value: String, error: String? = null) {
        if (statusState == value && lastErrorState == error) return
        statusState = value
        lastErrorState = error
        Log.d(TAG, "status=" + value + (error?.let { " error=" + it } ?: ""))
    }

    private fun publishVerifiedProgress(snapshot: VerifiedPlaybackClock.Snapshot, notify: Boolean = true) {
        positionState = snapshot.positionMs
        durationState = snapshot.durationMs
        if (notify) onStateChangedCallback?.invoke()
    }

    private fun resetVerifiedProgress(expectedDuration: Long = 0L) {
        mainHandler.removeCallbacks(verifiedProgressTicker)
        authoritativeBridgeClockItemKey = ""
        authoritativeBridgeClockObservedAtMs = 0L
        publishVerifiedProgress(verifiedProgressClock.reset(expectedDuration.coerceAtLeast(0L)), false)
    }

    private fun ensureVerifiedProgressRunning() {
        if (expectedMediaDurationMs > 0 && durationState <= 0) {
            publishVerifiedProgress(
                verifiedProgressClock.updateDuration(expectedMediaDurationMs, SystemClock.elapsedRealtime()),
                false,
            )
        }
        publishVerifiedProgress(verifiedProgressClock.start(SystemClock.elapsedRealtime()), false)
        mainHandler.removeCallbacks(verifiedProgressTicker)
        mainHandler.postDelayed(verifiedProgressTicker, 250L)
    }

    private fun reconcileVerifiedProgress(reportedPositionMs: Long, reportedDurationMs: Long) {
        publishVerifiedProgress(
            verifiedProgressClock.reconcile(
                reportedPositionMs,
                PlaybackDurationGuard.authoritative(reportedDurationMs, expectedMediaDurationMs),
                SystemClock.elapsedRealtime(),
            ),
            false,
        )
    }

    private fun updateVerifiedDuration(reportedDurationMs: Long) {
        publishVerifiedProgress(
            verifiedProgressClock.updateDuration(
                PlaybackDurationGuard.authoritative(reportedDurationMs, expectedMediaDurationMs),
                SystemClock.elapsedRealtime(),
            ),
            false,
        )
    }

    private fun freezeVerifiedProgress() {
        mainHandler.removeCallbacks(verifiedProgressTicker)
        publishVerifiedProgress(verifiedProgressClock.pause(SystemClock.elapsedRealtime()), false)
    }

    private fun expectedPlaybackItemKey(): String {
        val kind = lastRequestedKind ?: return ""
        val track = lastRequestedTrack?.takeIf { it.isNotBlank() } ?: return ""
        return "$kind:$track"
    }

    /** True while the bridge clock is more trustworthy than the native position. */
    private fun hasFreshAuthoritativeBridgeClock(nowMs: Long): Boolean =
        !PlaybackClockAuthority.shouldAcceptNativePosition(
            expectedPlaybackItemKey(),
            authoritativeBridgeClockItemKey,
            authoritativeBridgeClockObservedAtMs,
            nowMs,
            AUTHORITATIVE_BRIDGE_CLOCK_FRESHNESS_MS,
        )

    private fun reconcileNativeVerifiedProgress(reportedPositionMs: Long, reportedDurationMs: Long) {
        if (hasFreshAuthoritativeBridgeClock(SystemClock.elapsedRealtime())) {
            updateVerifiedDuration(reportedDurationMs)
        } else {
            reconcileVerifiedProgress(reportedPositionMs, reportedDurationMs)
        }
    }

    /** The position of the clock that runs between the page's reports, in milliseconds. */
    fun verifiedPositionMs(): Long = verifiedProgressClock.snapshot(SystemClock.elapsedRealtime()).positionMs

    /** Whether the song the page reports is the one asked for. */
    fun nativeMetadataMatchesExpected(): Boolean {
        if (FirefoxEngineRuntime.mediaEvidenceMatches()) return true
        return SpotifyPlaybackGuard.metadataMatchesExpected(
            expectedMediaTitle,
            expectedMediaArtist,
            nativeMediaTitle,
            nativeMediaArtist,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Readiness, playback end and document recovery
    // ---------------------------------------------------------------------------------------

    private fun updateReadiness() {
        canPlayState = bridgeConnected && authenticated
        if (browserParkedForNativePlayback) {
            setStatus("WebView parked for local playback")
            return
        }
        if (canPlayState) {
            if (pageReadyState && controlsAvailable) {
                setStatus("Spotify web player ready")
                dispatchPendingCommand()
                hostActivityState?.let { showToastOnce(it, "Spotify web player ready") }
            } else if (!ownsPlaybackState) {
                setStatus("Spotify session ready — loading controls")
            }
            if (browserShownForLogin) return
            return
        }
        if (loginStateKnown && loginRequired && bridgeConnected) {
            setStatus("Spotify sign-in required in WebView engine")
            if (browserShownForLogin) return
            showSpotifyLogin()
        }
    }

    private fun postPlaybackEnded(completed: PendingPlaybackEnd) {
        val callback = onPlaybackEndedCallback
        mainHandler.post {
            if (!ownsPlaybackState || completed.selection != SongPlayer.webSelection()) return@post
            if (completed.epoch != requestEpoch || deliveredEpoch == completed.epoch) return@post
            if (callback != null) {
                if (callback !== onPlaybackEndedCallback) return@post
                deliveredEpoch = completed.epoch
                callback(completed.kind, completed.id)
            }
            onStateChangedCallback?.invoke()
        }
    }

    private fun recoverDocumentError(url: String) {
        if (isPlayingState || isAudibleState || rawBrowserPlaying) {
            setStatus(
                "Spotify page error - playback recovery deferred",
                "Something went wrong during active or background Spotify playback; reload deferred until transport stops",
            )
            Log.e(TAG, "P0 Spotify Something went wrong during live/background playback; reload deferred")
            return
        }
        if (!url.startsWith(SPOTIFY_HOME)) return
        val now = SystemClock.elapsedRealtime()
        val attempts = pageErrorRecoveryAttempts
        if (attempts >= 1) {
            setStatus("Spotify page error — waiting for connection", "Open WebView player to retry")
            com.music.spotui.update.NetworkNotice.recordTimeout("web-player")
            return
        }
        if (now - lastPageErrorRecoveryAt < 5000L) return
        pageErrorRecoveryAttempts = attempts + 1
        lastPageErrorRecoveryAt = now
        setStatus("Spotify page error — reloading")
        Log.w(TAG, "Spotify rendered its recovery dialog at " + url + "; reloading once")
        mainHandler.post { geckoSession?.reload() }
    }

    private fun observeBlankSpotifyDocument(url: String, documentBlank: Boolean) {
        val watch = SpotifyPlaybackGuard.shouldWatchBlankDocument(
            documentBlank,
            url.startsWith(SPOTIFY_HOME),
            browserParkedForNativePlayback,
            browserVisible,
            ownsPlaybackState,
            playbackRequestedState,
            isAudibleState,
        )
        if (!watch) {
            if (!documentBlank && (controlsAvailable || isAudibleState)) {
                blankDocumentSince = 0L
                blankDocumentRecoveryAttempts = 0
                lastBlankDocumentRecoveryAt = 0L
                return
            }
            blankDocumentSince = 0L
            return
        }
        val now = SystemClock.elapsedRealtime()
        val since = blankDocumentSince
        if (since == 0L) {
            blankDocumentSince = now
            return
        }
        if (now - since < BLANK_DOCUMENT_GRACE_MS || now - lastBlankDocumentRecoveryAt < 15000L) return
        if (blankDocumentRecoveryAttempts >= MAX_BLANK_DOCUMENT_RECOVERIES) {
            setStatus("Spotify page stayed blank", "Automatic refresh was unsuccessful; open WebView Spotify to retry")
            return
        }
        val session = geckoSession ?: return
        blankDocumentRecoveryAttempts++
        lastBlankDocumentRecoveryAt = now
        setStatus("Spotify page stayed blank — recovering")
        Log.w(
            TAG,
            "Spotify blank-document recovery attempt=" + blankDocumentRecoveryAttempts + " url=" + url,
        )
        mainHandler.post {
            try {
                if (blankDocumentRecoveryAttempts == 1) {
                    session.reload()
                } else {
                    session.loadUri(requestedPlaybackUriOrNull() ?: url)
                }
            } catch (error: Throwable) {
                Log.w(TAG, "blank-document recovery failed", error)
            }
        }
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        mainHandler.post(
            object : Runnable {
                override fun run() {
                    if (!polling) return
                    bridgePort?.postMessage(JSONObject().put("type", "poll"))
                    val delay = when {
                        isPreparing -> 1000L
                        isPlayingState -> 5000L
                        else -> 30000L
                    }
                    mainHandler.postDelayed(this, delay)
                }
            },
        )
    }

    // ---------------------------------------------------------------------------------------
    // Command dispatch
    // ---------------------------------------------------------------------------------------

    private fun queueCommand(type: String, positionMs: Long? = null) {
        val command = JSONObject().put("type", type)
        if (positionMs != null) {
            command.put("position", positionMs / 1000.0)
        }
        pendingCommand = command
        dispatchPendingCommand()
    }

    private fun dispatchPendingCommand() {
        SpicyIdle.wakeForCommand(pendingCommand)
        val port = bridgePort ?: return
        val command = pendingCommand ?: return
        SpicyIdle.wakeForCommand(command)
        if (browserParkedForNativePlayback || !bridgeConnected || !pageReadyState) return
        val type = command.optString("type")
        val routeCommand = SpotifyPlaybackGuard.isRouteCommand(type)
        if (routeCommand) {
            if ((browserVisible && !playbackRequestedState) || adInterruptionForRequest.isNotBlank()) return
            val id = command.optString("id")
            if (!FirefoxEngineRuntime.canDispatch(SpotifyPlaybackGuard, type, id, routeKindState, routeIdState, controlsAvailable)) {
                return
            }
            val key = "$type:$id"
            if (lastRouteCommandDispatchKey == key) return
            lastRouteCommandDispatchKey = key
        } else if (!controlsAvailable && !SpotifyPlaybackGuard.canDispatchWithoutControls(type)) {
            return
        }
        if (!routeCommand) {
            pendingCommand = null
        }
        Log.d(TAG, "dispatch command=" + type + " id=" + command.optString("id"))
        port.postMessage(command)
    }

    private fun dispatchPendingResumeSeek() {
        if (!pendingResumeSeekArmed) return
        val position = pendingResumePositionMs.takeIf { it > 1000L } ?: return
        // A start position applies only once the page shows the requested track.
        if (!showsRequestedItem()) return
        val mediaSession = activeGeckoMediaSession ?: return
        val now = SystemClock.elapsedRealtime()
        val startedAt = resumeStartedAt
        if (startedAt <= 0 || now - startedAt <= 2000 || resumeSeekRunnable != null) return
        if (isPlayingState && isAudibleState && hasFreshAuthoritativeBridgeClock(now) &&
            positionState >= (position - 1000L).coerceAtLeast(0L)
        ) {
            pendingResumePositionMs = 0L
            pendingResumeSeekArmed = false
            lastResumeSeekDispatchAt = 0L
            resumeStartedAt = 0L
            resumeOriginMediaSession = null
            lastResumeSeekMediaSession = null
            Log.d(TAG, "Spotify recovery already resumed at the public clock; seek skipped")
            return
        }
        val track = lastRequestedTrack
        val runnable = Runnable { performPendingResumeSeek(mediaSession, track) }
        mainHandler.postDelayed(runnable, 900L)
        resumeSeekRunnable = runnable
    }

    /**
     * True while the page shows the item that the current request asked for. Requests that are
     * not for a single track (a context or an episode) are not checked here.
     */
    private fun showsRequestedItem(): Boolean = lastRequestedKind != "track" || currentItemIdState == lastRequestedTrack

    /** Removes a scheduled resume seek; it belonged to a request that has been replaced. */
    private fun cancelScheduledResumeSeek() {
        resumeSeekRunnable?.let { mainHandler.removeCallbacks(it) }
        resumeSeekRunnable = null
    }

    /**
     * Applies the resume seek that was scheduled for [track]. The seek belongs to the request that
     * scheduled it: when a newer request replaced it, or the page no longer shows that track, it is
     * dropped. The position is read when the seek runs, so a newer target for the same track wins.
     */
    private fun performPendingResumeSeek(mediaSession: MediaSession, track: String?) {
        resumeSeekRunnable = null
        if (!pendingResumeSeekArmed || lastRequestedTrack != track || !showsRequestedItem() ||
            !playbackRequestedState || activeGeckoMediaSession !== mediaSession
        ) return
        val position = pendingResumePositionMs.takeIf { it > 1000L } ?: return
        val now = SystemClock.elapsedRealtime()
        if (isPlayingState && isAudibleState && hasFreshAuthoritativeBridgeClock(now) &&
            positionState >= (position - 1000L).coerceAtLeast(0L)
        ) {
            pendingResumePositionMs = 0L
            pendingResumeSeekArmed = false
            lastResumeSeekDispatchAt = 0L
            resumeStartedAt = 0L
            resumeOriginMediaSession = null
            lastResumeSeekMediaSession = null
            Log.d(TAG, "Spotify recovery stabilized before resume seek; seek skipped")
            return
        }
        lastResumeSeekDispatchAt = SystemClock.elapsedRealtime()
        lastResumeSeekMediaSession = mediaSession
        reconcileVerifiedProgress(position, durationState)
        Log.d(TAG, "restoring stabilized Spotify resume positionMs=" + position)
        val applied = try {
            mediaSession.seekTo(position / 1000.0, false)
            mediaSession.play()
            true
        } catch (error: Throwable) {
            Log.w(TAG, "native Spotify resume seek failed", error)
            false
        }
        if (!applied) return
        mainHandler.postDelayed(
            {
                if (playbackRequestedState && ownsPlaybackState) {
                    try {
                        activeGeckoMediaSession?.play()
                    } catch (error: Throwable) {
                        Log.w(TAG, "native Spotify resume play failed", error)
                    }
                }
            },
            250L,
        )
    }

    /**
     * Clears the pending resume seek when the page reports a position near its target. A report
     * counts only while the page shows the requested item, so a late clock update from the
     * previous item cannot confirm the target of a newer request.
     */
    private fun confirmResumeSeek(mediaSession: MediaSession, positionMs: Long) {
        val expected = pendingResumePositionMs
        val originSettled = mediaSession != resumeOriginMediaSession ||
            (resumeStartedAt > 0 && SystemClock.elapsedRealtime() - resumeStartedAt > 2000)
        if (!pendingResumeSeekArmed || !originSettled || expected <= 0 || !showsRequestedItem() ||
            abs(positionMs - expected) > 2000
        ) return
        Log.d(TAG, "Spotify native resume seek confirmed positionMs=$positionMs")
        pendingResumePositionMs = 0L
        pendingResumeSeekArmed = false
        lastResumeSeekDispatchAt = 0L
        resumeStartedAt = 0L
        resumeOriginMediaSession = null
        lastResumeSeekMediaSession = null
        cancelScheduledResumeSeek()
    }

    private fun restoreRequestedRouteCommand() {
        if (!ownsPlaybackState || browserVisible || adInterruptionForRequest.isNotBlank()) return
        val track = lastRequestedTrack?.takeIf { spotifyIdPattern.matches(it) } ?: return
        val kind = lastRequestedKind?.takeIf { it == "track" || it == "episode" } ?: return
        if (!SpotifyPlaybackGuard.needsExactRoute(kind, track, currentItemKindState, currentItemIdState, isPlayingState)) {
            return
        }
        val retry = pendingCommand?.optBoolean("retry", false) ?: false
        pendingCommand = buildRequestedRouteCommand(retry)
    }

    private fun buildRequestedRouteCommand(forceRetry: Boolean = false): JSONObject? {
        val track = lastRequestedTrack?.takeIf { spotifyIdPattern.matches(it) } ?: return null
        val kind = lastRequestedKind?.takeIf { it == "track" || it == "episode" } ?: return null
        val type = when {
            kind == "episode" -> "playEpisode"
            silentPrefetchTrack == track -> "playTrackSilent"
            else -> "playTrack"
        }
        val command = JSONObject()
            .put("type", type)
            .put("id", track)
            .put("title", expectedMediaTitle)
            .put("artist", expectedMediaArtist)
            .put("expectedDurationMs", expectedMediaDurationMs)
            .put("retry", forceRetry)
        val context = requestedPlaybackContext()
        if (context != null) {
            command.put("contextKind", context.first)
            command.put("contextId", context.second)
            if (lastRequestedContextIndex >= 0) {
                command.put("contextIndex", lastRequestedContextIndex)
                command.put("contextSize", lastRequestedContextSize)
            }
        }
        return command
    }

    private fun activeSpotifyPlaybackContext(): Pair<String, String>? {
        val kind = lastRequestedContextKind ?: return null
        val id = lastRequestedContextId ?: return null
        if (kind == "playlist" && spotifyIdPattern.matches(id)) return kind to id
        if (kind == "collection" && id == "tracks") return kind to id
        return null
    }

    private fun requestedPlaybackContext(): Pair<String, String>? =
        if (lastRequestedKind == "track") activeSpotifyPlaybackContext() else null

    private fun requestedPageMatches(kind: String?, id: String?): Boolean {
        if (kind == lastRequestedKind && id == lastRequestedTrack) return true
        val context = requestedPlaybackContext() ?: return false
        return kind == context.first && id == context.second
    }

    private fun normalizedRequestedPageRoute(kind: String, id: String): Pair<String, String>? =
        when {
            kind == "track" && spotifyIdPattern.matches(id) -> kind to id
            kind == "episode" && spotifyIdPattern.matches(id) -> kind to id
            kind == "playlist" && spotifyIdPattern.matches(id) -> kind to id
            kind == "collection" && id == "tracks" -> kind to id
            else -> null
        }

    private fun requestedPlaybackPrimaryUri(kind: String, id: String): String = "$SPOTIFY_ORIGIN/$kind/$id"

    private fun requestedPlaybackRecoveryUri(kind: String, id: String): String = "$SPOTIFY_ORIGIN/$kind/$id"

    private fun requestedPlaybackUriOrNull(): String? {
        val kind = lastRequestedKind ?: return null
        val id = lastRequestedTrack ?: return null
        return normalizedRequestedPageRoute(kind, id)?.let { requestedPlaybackPrimaryUri(it.first, it.second) }
    }

    /** True when [url] is the page route this class asked the browser to show. */
    fun isRequestedPlaybackRoute(url: String): Boolean {
        val match = spotifyRoutePattern.find(url) ?: return false
        val kind = match.groupValues[1]
        val id = match.groupValues[2]
        return requestedPageMatches(kind, id)
    }

    private fun explicitRouteStillPendingMismatch(): Boolean {
        if (pendingCommand == null) return false
        val confirmed = lastConfirmedPlaybackKey
        if (confirmed.isNotBlank() && confirmed == expectedPlaybackItemKey()) {
            Log.d(TAG, "verified prior request fulfilled; Spotify browser successor is authoritative")
            return false
        }
        if (!ownsPlaybackState || !playbackRequestedState) return false
        val kind = lastRequestedKind
        val track = lastRequestedTrack
        if (kind.isNullOrBlank() || track.isNullOrBlank() || hasPendingShuffleTransportTransition()) return false
        return !(kind == currentItemKindState && track == currentItemIdState)
    }

    /** True when the page's item may replace the requested one. */
    fun canAdoptObservedBrowserItem(): Boolean = !explicitRouteStillPendingMismatch()

    private fun adoptObservedBrowserItem() {
        if (pendingCommand != null || explicitRouteStillPendingMismatch() || recoverBrowserAuthoritativeShuffleSuccessor()) {
            return
        }
        val kind = currentItemKindState
        if (kind.isBlank()) return
        val id = currentItemIdState
        if (id.isBlank()) return
        lastRequestedKind = kind
        lastRequestedTrack = id
        startCompletionEpoch()
        if (expectedMediaTitle.isBlank()) {
            expectedMediaTitle = nativeMediaTitle
        }
        if (expectedMediaArtist.isBlank()) {
            expectedMediaArtist = nativeMediaArtist
        }
        if (nativeDurationMs > 0) {
            expectedMediaDurationMs = nativeDurationMs
        }
        Log.i(TAG, "adopting browser-authoritative Spotify item $kind:$id")
        ProviderBridge.current().autoDownloadCurrent(SongPlayer.appCtx)
    }

    private fun scheduleFallbackIfPlaybackDoesNotStart(trackId: String) {
        FirefoxEngineRuntime.scheduleRecovery(trackId)
    }

    private fun recoverRequestedPlayback(reason: String, reloadDocument: Boolean) {
        if (recoverBrowserAuthoritativeShuffleSuccessor()) return
        if (currentItemIdState.isNotBlank() && pendingCommand == null && !explicitRouteStillPendingMismatch()) {
            adoptObservedBrowserItem()
            try {
                activeGeckoMediaSession?.play()
            } catch (error: Throwable) {
                Log.w(TAG, "native Spotify play failed", error)
            }
            queueCommand("play")
            return
        }
        val track = lastRequestedTrack ?: return
        val kind = lastRequestedKind ?: return
        if (!ownsPlaybackState || !playbackRequestedState || isAudibleState || browserVisible) return
        val session = geckoSession ?: return
        val command = buildRequestedRouteCommand(true) ?: return
        pendingCommand = command
        lastRouteCommandDispatchKey = ""
        allowBackgroundMedia(session)
        try {
            ResourceBrowser.setActive(session, true)
            session.setFocused(false)
        } catch (error: Throwable) {
            Log.w(TAG, "background media allowance failed", error)
        }
        val reload = reloadDocument && requestedPlaybackContext() == null
        setStatus(if (reload) "Reloading Spotify track" else "Retrying Spotify playback")
        Log.w(
            TAG,
            "Spotify recovery reason=" + reason + " reload=" + reload + " item=" + kind + ":" + track +
                " positionMs=" + positionState + " attempt=" + unexpectedStopRecoveryAttempts,
        )
        if (reload) {
            navigationFallback?.let { mainHandler.removeCallbacks(it) }
            navigationFallback = null
            session.loadUri(requestedPlaybackRecoveryUri(kind, track))
        } else {
            if (!requestedPageMatches(observedPageKind, observedPageId)) {
                navigateForPlayback(session, kind, track)
            }
            dispatchPendingCommand()
            mainHandler.postDelayed(
                {
                    if (ownsPlaybackState && playbackRequestedState && !isAudibleState &&
                        lastRequestedKind == kind && lastRequestedTrack == track &&
                        SpotifyPlaybackGuard.shouldNudgeNativeRouteRecovery(
                            kind,
                            track,
                            currentItemKindState,
                            currentItemIdState,
                            nativeMetadataMatchesExpected(),
                        )
                    ) {
                        try {
                            activeGeckoMediaSession?.play()
                        } catch (error: Throwable) {
                            Log.w(TAG, "native Spotify nudge failed", error)
                        }
                    }
                },
                250L,
            )
        }
        onStateChangedCallback?.invoke()
    }

    private fun confirmMetadataBackedPlayback() {
        val track = lastRequestedTrack ?: return
        val kind = lastRequestedKind ?: return
        if (!ownsPlaybackState || !rawBrowserPlaying || nativePlayGeneration <= 0) return
        if (routeKindState != kind || routeIdState != track) return
        if (!nativeMetadataMatchesExpected()) return
        currentItemKindState = kind
        currentItemIdState = track
        if (nativeDurationMs > 0) {
            reconcileNativeVerifiedProgress(nativePositionMs, nativeDurationMs)
        }
        isPlayingState = true
        isAudibleState = true
        ensureVerifiedProgressRunning()
        mismatchedMediaPause?.let { mainHandler.removeCallbacks(it) }
        mismatchedMediaPause = null
        markPlaybackHealthy()
        val command = pendingCommand
        if (SpotifyPlaybackGuard.isRouteCommand(command?.optString("type") ?: "")) {
            if (command?.optString("id") == track) {
                pendingCommand = null
                lastRouteCommandDispatchKey = ""
            }
        }
        dispatchPendingResumeSeek()
        val key = "$kind:$track:$nativeMediaTitle:$nativeMediaArtist"
        if (lastConfirmedPlaybackKey != key) {
            lastConfirmedPlaybackKey = key
            Log.d(
                TAG,
                "verified WebView MediaSession item=" + kind + ":" + track + " title=" + nativeMediaTitle +
                    " positionMs=" + positionState + " durationMs=" + durationState,
            )
        }
        onStateChangedCallback?.invoke()
    }

    private fun scheduleMismatchedMediaSuppression(mediaSession: MediaSession) {
        mismatchedMediaPause?.let { mainHandler.removeCallbacks(it) }
        val kind = lastRequestedKind
        val track = lastRequestedTrack
        val runnable = Runnable { handleMismatchedMediaSuppression(kind, track, mediaSession) }
        mainHandler.postDelayed(runnable, MISMATCHED_METADATA_GRACE_MS)
        mismatchedMediaPause = runnable
    }

    private fun handleMismatchedMediaSuppression(kind: String?, track: String?, mediaSession: MediaSession) {
        mismatchedMediaPause = null
        if (holdNativeAdvertisementIfPresent()) return
        if ((rawBrowserPlaying || isPlayingState) && pendingCommand == null && !explicitRouteStillPendingMismatch()) {
            adoptObservedBrowserItem()
            return
        }
        val exact = isPlayingState &&
            SpotifyPlaybackGuard.isExactCurrentItem(kind, track, currentItemKindState, currentItemIdState)
        val bridgeReportedDifferent = currentItemIdState.isNotBlank() &&
            !SpotifyPlaybackGuard.isExactCurrentItem(kind, track, currentItemKindState, currentItemIdState)
        if (SpotifyPlaybackGuard.shouldSuppressMismatchedNativeMedia(
                rawBrowserPlaying,
                ownsPlaybackState,
                browserVisible,
                nativeMediaTitle.isNotBlank(),
                nativeMetadataMatchesExpected(),
                exact,
                bridgeReportedDifferent,
            ) && kind == lastRequestedKind && track == lastRequestedTrack && nativeMediaTitle.isNotBlank()
        ) {
            Log.w(
                TAG,
                "pausing mismatched WebView MediaSession title=" + nativeMediaTitle +
                    " expected=" + expectedMediaTitle + " after metadata grace",
            )
            try {
                mediaSession.pause()
            } catch (error: Throwable) {
                Log.w(TAG, "pausing a mismatched media session failed", error)
            }
            val attempt = mismatchedMediaRecoveryAttempts + 1
            mismatchedMediaRecoveryAttempts = attempt
            if (attempt <= MAX_MISMATCHED_MEDIA_RECOVERIES) {
                mainHandler.postDelayed(
                    {
                        if (!browserVisible && ownsPlaybackState && playbackRequestedState && !isAudibleState &&
                            kind == lastRequestedKind && track == lastRequestedTrack
                        ) {
                            recoverRequestedPlayback(
                                "spotify-substituted-item-$attempt",
                                attempt == MAX_MISMATCHED_MEDIA_RECOVERIES,
                            )
                        }
                    },
                    MISMATCHED_MEDIA_RETRY_DELAY_MS,
                )
            }
            return
        }
        confirmMetadataBackedPlayback()
        completeVerifiedNativeEndpoint(mediaSession)
    }

    private fun holdNativeAdvertisementIfPresent(): Boolean {
        val isAdvertisement = SpotifyPlaybackGuard.isAdvertisementMetadata(nativeMediaTitle, nativeMediaArtist)
        if (!SpotifyPlaybackGuard.shouldHoldAdInterruption(
                isAdvertisement,
                playbackRequestedState,
                ownsPlaybackState,
                browserVisible,
            )
        ) {
            return false
        }
        val key = "$lastRequestedKind:$lastRequestedTrack"
        if (adInterruptionForRequest != key) {
            adInterruptionForRequest = key
            cancelPlaybackStartRecovery()
            unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
            unexpectedStopRecovery = null
            mismatchedMediaPause?.let { mainHandler.removeCallbacks(it) }
            mismatchedMediaPause = null
            cancelInitialBridgeUnmute(true)
            armNativeOutputGate("spotify-advertisement:$key")
            setStatus("Spotify advertisement", "Waiting for Spotify to resume the requested song")
            Log.w(TAG, "holding Spotify advertisement transport for requested item=" + key)
        }
        return true
    }

    /**
     * Applies a [ForeignAutoplayVerdict] from the bridge observation. A pause stops only the page's foreign
     * item and leaves the request as it is, because the page may still switch to the requested item. A report
     * stops the page, cancels the recoveries that would dispatch the requested item again, and reports the
     * request as unavailable on the main thread.
     */
    private fun applyForeignAutoplayVerdict(verdict: ForeignAutoplayVerdict, source: String) {
        when (verdict) {
            ForeignAutoplayVerdict.NONE -> Unit
            ForeignAutoplayVerdict.PAUSE_PAGE -> {
                Log.w(
                    TAG,
                    "Spotify is playing $currentItemKindState:$currentItemIdState while requested " +
                        "$lastRequestedKind:$lastRequestedTrack has not started; pausing the page source=$source",
                )
                if (!FirefoxEngineRuntime.pause()) {
                    try {
                        activeGeckoMediaSession?.pause()
                    } catch (error: Throwable) {
                        Log.w(TAG, "pausing foreign Spotify autoplay failed", error)
                    }
                }
            }
            ForeignAutoplayVerdict.REPORT_UNAVAILABLE -> {
                Log.w(
                    TAG,
                    "requested $lastRequestedKind:$lastRequestedTrack did not start; Spotify is on " +
                        "$currentItemKindState:$currentItemIdState; reporting the track unavailable source=$source",
                )
                pause()
                val callback = onPlaybackUnavailableCallback
                mainHandler.post { callback?.invoke() }
            }
        }
    }

    private fun markPlaybackHealthy() {
        if (confirmedSelection == null && ownsPlaybackState && lastRequestedTrack != null) {
            confirmedSelection = SongPlayer.webSelection()
        }
        exactPlaybackEverConfirmed = true
        if (exactPlaybackStartedAt == 0L) {
            exactPlaybackStartedAt = SystemClock.elapsedRealtime()
        }
        mismatchedMediaRecoveryAttempts = 0
        cancelPlaybackStartRecovery()
        unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
        unexpectedStopRecovery = null
        val now = SystemClock.elapsedRealtime()
        val last = lastUnexpectedStopRecoveryAt
        if (last <= 0 || now - last < 20000L) return
        unexpectedStopRecoveryAttempts = 0
        lastUnexpectedStopRecoveryAt = 0L
    }

    private fun cancelPlaybackStartRecovery() {
        playbackRetry?.let { mainHandler.removeCallbacks(it) }
        playbackReload?.let { mainHandler.removeCallbacks(it) }
        playbackTimeout?.let { mainHandler.removeCallbacks(it) }
        playbackRetry = null
        playbackReload = null
        playbackTimeout = null
    }

    private fun cancelVerifiedNativeEndGuard() {
        verifiedNativeEndGuard?.let { mainHandler.removeCallbacks(it) }
        verifiedNativeEndGuard = null
    }

    private fun resetPlaybackRecoveryForNewRequest() {
        advertisementProgressAt = 0L
        foreignAutoplay.reset()
        cancelPlaybackStartRecovery()
        cancelInitialBridgeUnmute(true)
        unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
        unexpectedStopRecovery = null
        staleGeckoMediaSession = null
        clearSeekDecoderTransition()
        lastBridgeTransportPlaying = false
        mismatchedMediaPause?.let { mainHandler.removeCallbacks(it) }
        mismatchedMediaPause = null
        exactPlaybackEverConfirmed = false
        exactPlaybackStartedAt = 0L
        initialNativeTerminalSeen = false
        nativeOutputGatePhase = SpotifyPlaybackGuard.NativeOutputGatePhase.IDLE
        nativePlayGeneration = 0L
        consumedNativePlayGeneration = 0L
        contextContinuationAwaitingFreshClock = false
        nativeGateFirstPositionMs = -1L
        nativeGatePreviousPositionMs = -1L
        nativeGateMonotonicSamples = 0
        nativeGateStartedAtMs = 0L
        unexpectedStopRecoveryAttempts = 0
        lastUnexpectedStopRecoveryAt = 0L
        mismatchedMediaRecoveryAttempts = 0
        playbackErrorRecoveryAttemptedForRequest = null
        adInterruptionForRequest = ""
        tabAudioGateKey = ""
        blankDocumentSince = 0L
        blankDocumentRecoveryAttempts = 0
        lastBlankDocumentRecoveryAt = 0L
    }

    // ---------------------------------------------------------------------------------------
    // Seek transition and native output gate
    // ---------------------------------------------------------------------------------------

    /** True while a seek is expected to settle in the page decoder. */
    fun isSeekDecoderTransitionActive(): Boolean {
        val key = seekRequestKey
        return key == "$lastRequestedKind:$lastRequestedTrack" &&
            SpotifyPlaybackGuard.isSeekDecoderTransitionGraceActive(
                playbackRequestedState,
                ownsPlaybackState,
                browserVisible,
                seekRequestedAtMs,
                SystemClock.elapsedRealtime(),
                SEEK_DECODER_TRANSITION_GRACE_MS,
            )
    }

    private fun clearSeekDecoderTransition() {
        seekRecoveryCheck?.let { mainHandler.removeCallbacks(it) }
        seekRecoveryCheck = null
        seekRequestedAtMs = 0L
        seekTargetMs = 0L
        seekRequestKey = ""
    }

    /** Records a reported position that confirms a seek already completed. */
    fun confirmSeekDecoderPosition(position: Long, source: String) {
        if (!isSeekDecoderTransitionActive()) return
        if (abs(position - seekTargetMs) > C.DEFAULT_MAX_SEEK_TO_PREVIOUS_POSITION_MS) return
        Log.d(TAG, "Spotify seek stabilized source=" + source + " positionMs=" + position + " targetMs=" + seekTargetMs)
        clearSeekDecoderTransition()
        unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
        unexpectedStopRecovery = null
    }

    private fun armSeekDecoderTransition(targetMs: Long) {
        val kind = lastRequestedKind ?: return
        val track = lastRequestedTrack ?: return
        if (!ownsPlaybackState || !playbackRequestedState || !isAudibleState || browserVisible) return
        if (!SpotifyPlaybackGuard.isExactCurrentItem(kind, track, currentItemKindState, currentItemIdState)) return
        clearSeekDecoderTransition()
        unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
        unexpectedStopRecovery = null
        seekRequestedAtMs = SystemClock.elapsedRealtime()
        seekTargetMs = targetMs
        seekRequestKey = "$kind:$track"
        val runnable = Runnable {
            seekRecoveryCheck = null
            if (seekRequestKey != "$kind:$track" || lastRequestedKind != kind || lastRequestedTrack != track) {
                clearSeekDecoderTransition()
                return@Runnable
            }
            val transportAlive = rawBrowserPlaying || lastBridgeTransportPlaying
            clearSeekDecoderTransition()
            if (transportAlive || !ownsPlaybackState || !playbackRequestedState || browserVisible) return@Runnable
            isPlayingState = false
            isAudibleState = false
            Log.w(TAG, "Spotify seek did not recover transport at targetMs=" + targetMs)
            scheduleUnexpectedStopRecovery("post-seek-stall", true)
            onStateChangedCallback?.invoke()
        }
        mainHandler.postDelayed(runnable, SEEK_DECODER_TRANSITION_GRACE_MS)
        seekRecoveryCheck = runnable
    }

    private fun armNativeOutputGate(reason: String) {
        bridgeOutputSilenced = true
        nativeOutputGatePhase = SpotifyPlaybackGuard.armNativeOutputGate()
        nativePlayGeneration = 0L
        consumedNativePlayGeneration = 0L
        nativeGateFirstPositionMs = -1L
        nativeGatePreviousPositionMs = -1L
        nativeGateMonotonicSamples = 0
        nativeGateStartedAtMs = 0L
        Log.d(TAG, "WebView DOM output gate armed reason=" + reason + " domMute=" + postMute())
    }

    /** Records a native play that matches the requested item and may release the output gate. */
    fun observeExactNativePlay() {
        val kind = lastRequestedKind
        val track = lastRequestedTrack
        if (!ownsPlaybackState || !playbackRequestedState || browserVisible) return
        if (!nativeMetadataMatchesExpected()) return
        if (!SpotifyPlaybackGuard.isExactCurrentItem(kind, track, currentItemKindState, currentItemIdState)) return
        if (nativePlayGeneration <= consumedNativePlayGeneration) return
        if (kind != null && track != null) {
            postStartupMute(kind, track)
        }
        consumedNativePlayGeneration = nativePlayGeneration
        val decision = SpotifyPlaybackGuard.onExactNativePlay(nativeOutputGatePhase)
        nativeOutputGatePhase = decision.phase
        if (decision.releaseOutput) {
            scheduleInitialBridgeUnmute(0L, true)
            return
        }
        if (SpotifyPlaybackGuard.shouldMuteNativeOutput(nativeOutputGatePhase)) {
            if (nativeGateFirstPositionMs < 0) {
                val first = nativePositionMs.coerceAtLeast(0L)
                nativeGateFirstPositionMs = first
                nativeGatePreviousPositionMs = first
                nativeGateStartedAtMs = SystemClock.elapsedRealtime()
            }
            Log.d(
                TAG,
                "verified first WebView decoder remains tab-muted gate=" + nativeOutputGatePhase +
                    " positionMs=" + nativePositionMs + " generation=" + nativePlayGeneration,
            )
        }
    }

    private fun observeStableFirstDecoderProgress(observedPositionMs: Long = nativePositionMs, source: String = "native") {
        val kind = lastRequestedKind
        val track = lastRequestedTrack
        if (nativeOutputGatePhase != SpotifyPlaybackGuard.NativeOutputGatePhase.WAITING_FOR_FIRST_TERMINAL) return
        if (!ownsPlaybackState || !playbackRequestedState || browserVisible) return
        if (!nativeMetadataMatchesExpected()) return
        if (!SpotifyPlaybackGuard.isExactCurrentItem(kind, track, currentItemKindState, currentItemIdState)) return
        val observed = observedPositionMs.coerceAtLeast(0L)
        val previous = nativeGatePreviousPositionMs
        if (previous < 0) return
        if (observed > previous) {
            nativeGateMonotonicSamples++
        }
        if (SpotifyPlaybackGuard.hasStableFirstDecoderProgress(
                nativeGateFirstPositionMs,
                previous,
                observed,
                nativeGateMonotonicSamples,
                (SystemClock.elapsedRealtime() - nativeGateStartedAtMs).coerceAtLeast(0L),
                MISMATCHED_MEDIA_RETRY_DELAY_MS.takeIf { false } ?: 3500L,
                2500L,
            )
        ) {
            Log.d(
                TAG,
                "opening WebView output after verified stable first decoder positionMs=" + observed +
                    " samples=" + nativeGateMonotonicSamples + " source=" + source,
            )
            scheduleInitialBridgeUnmute(0L, true)
        }
        nativeGatePreviousPositionMs = observed.coerceAtLeast(previous)
    }

    /** True when a terminal native callback arrives before the guarded start settled. */
    fun shouldIgnoreInitialNativeTerminalCallback(exactItemWasAudible: Boolean): Boolean {
        if (nativeOutputGatePhase != SpotifyPlaybackGuard.NativeOutputGatePhase.WAITING_FOR_FIRST_TERMINAL) {
            return false
        }
        return SpotifyPlaybackGuard.shouldIgnoreInitialNativeTerminalCallback(
            playbackRequestedState,
            ownsPlaybackState,
            browserVisible,
            exactItemWasAudible,
            exactPlaybackStartedAt,
            SystemClock.elapsedRealtime(),
            INITIAL_NATIVE_TERMINAL_GRACE_MS,
        )
    }

    /** Keeps the startup mute in place while the page replaces its decoder. */
    fun holdFirefoxStartupMuteThroughDecoderReplacement(reason: String) {
        initialNativeTerminalSeen = true
        nativeOutputGatePhase = SpotifyPlaybackGuard.onNativeTerminal(nativeOutputGatePhase)
        cancelInitialBridgeUnmute(true)
        val kind = lastRequestedKind
        val track = lastRequestedTrack
        val rearmed = if (kind != null && track != null) postStartupMute(kind, track) else false
        Log.d(
            TAG,
            "holding WebView startup mute through decoder replacement reason=" + reason +
                " rearmed=" + rearmed + " muted=" + postMute() + " gate=" + nativeOutputGatePhase,
        )
    }

    private fun cancelInitialBridgeUnmute(clearDelivery: Boolean = false) {
        initialBridgeUnmute?.let { mainHandler.removeCallbacks(it) }
        tabUnmuteRetry?.let { mainHandler.removeCallbacks(it) }
        initialBridgeUnmute = null
        tabUnmuteRetry = null
        initialBridgeUnmuteKey = ""
        initialBridgeUnmuteDueAt = 0L
        initialBridgeUnmuteRequiresNativeMetadata = false
        if (clearDelivery) {
            initialBridgeUnmuteDeliveredKey = ""
            tabUnmuteAttempt = 0
            tabUnmuteLifecycleGeneration = 0L
            tabUnmuteInFlightKey = ""
            tabUnmuteInFlightSince = 0L
            lastHandledTabUnmuteFailure = ""
        }
    }

    private fun scheduleInitialBridgeUnmute(delayMs: Long, requireNativeMetadata: Boolean) {
        val track = lastRequestedTrack ?: return
        val kind = lastRequestedKind ?: return
        if (silentPrefetchTrack != null) return
        if (!ownsPlaybackState || !playbackRequestedState || !isAudibleState) return
        if (!SpotifyPlaybackGuard.isExactCurrentItem(kind, track, currentItemKindState, currentItemIdState)) return
        val key = "$kind:$track"
        if (initialBridgeUnmuteDeliveredKey == key) return
        val now = SystemClock.elapsedRealtime()
        val inFlight = "$key:$nativePlayGeneration"
        if (tabUnmuteInFlightKey == inFlight && now - tabUnmuteInFlightSince < 2000L) return
        val due = now + delayMs.coerceAtLeast(0L)
        val alreadyScheduled = initialBridgeUnmuteKey == key && initialBridgeUnmute != null &&
            initialBridgeUnmuteDueAt <= due &&
            !(requireNativeMetadata && !initialBridgeUnmuteRequiresNativeMetadata)
        if (alreadyScheduled) return
        cancelInitialBridgeUnmute(false)
        initialBridgeUnmuteKey = key
        initialBridgeUnmuteDueAt = due
        initialBridgeUnmuteRequiresNativeMetadata = requireNativeMetadata
        val runnable = Runnable {
            initialBridgeUnmute = null
            initialBridgeUnmuteDueAt = 0L
            if (!ownsPlaybackState || !playbackRequestedState || !isAudibleState) return@Runnable
            if (lastRequestedKind != kind || lastRequestedTrack != track) return@Runnable
            if (!SpotifyPlaybackGuard.isExactCurrentItem(kind, track, currentItemKindState, currentItemIdState)) {
                return@Runnable
            }
            if (requireNativeMetadata && !nativeMetadataMatchesExpected()) return@Runnable
            val generation = nativePlayGeneration
            if (tabUnmuteLifecycleGeneration != generation) {
                tabUnmuteLifecycleGeneration = generation
                tabUnmuteAttempt = 0
                lastHandledTabUnmuteFailure = ""
            }
            if (dispatchVerifiedTabUnmute(kind, track, generation)) {
                val lifecycle = if (initialNativeTerminalSeen) "verified-replacement" else "stable-first-decoder"
                Log.d(
                    TAG,
                    "requested stable WebView tab unmute item=" + key + " lifecycle=" + lifecycle +
                        " awaiting=tabs.update-ack",
                )
            }
        }
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
        initialBridgeUnmute = runnable
    }

    private fun dispatchVerifiedTabUnmute(kind: String, id: String, generation: Long): Boolean {
        val key = "$kind:$id"
        val transactionKey = "$key:$generation"
        if (initialBridgeUnmuteDeliveredKey == key) return false
        val inFlight = tabUnmuteInFlightKey == transactionKey &&
            SystemClock.elapsedRealtime() - tabUnmuteInFlightSince < 2000L
        if (inFlight || !ownsPlaybackState || !playbackRequestedState || browserVisible) return false
        if (lastRequestedKind != kind || lastRequestedTrack != id) return false
        if (nativePlayGeneration != generation || !nativeMetadataMatchesExpected()) return false
        if (!SpotifyPlaybackGuard.isExactCurrentItem(kind, id, currentItemKindState, currentItemIdState)) return false
        val port = bridgePort ?: return false
        if (!bridgeConnected) return false
        val attempt = tabUnmuteAttempt + 1
        tabUnmuteAttempt = attempt
        val transaction = "$kind:$id:$generation:$attempt"
        tabUnmuteInFlightKey = transactionKey
        tabUnmuteInFlightSince = SystemClock.elapsedRealtime()
        val sent = try {
            port.postMessage(
                JSONObject()
                    .put("type", "unmute")
                    .put("kind", kind)
                    .put("id", id)
                    .put("generation", generation)
                    .put("attempt", attempt)
                    .put("transaction", transaction),
            )
            Log.d(TAG, "requested WebView tab unmute transaction=" + transaction)
            true
        } catch (error: Throwable) {
            Log.w(TAG, "WebView tab unmute could not be sent", error)
            false
        }
        if (!sent) {
            if (tabUnmuteInFlightKey == transactionKey) {
                tabUnmuteInFlightKey = ""
                tabUnmuteInFlightSince = 0L
            }
            mainHandler.post { handleTabUnmuteFailure(kind, id, generation, attempt, transaction, "native-post") }
        }
        return sent
    }

    private fun handleTabUnmuteFailure(
        kind: String,
        id: String,
        generation: Long,
        attempt: Int,
        transaction: String,
        source: String,
    ) {
        if (transaction.isBlank() || transaction == lastHandledTabUnmuteFailure) return
        if (nativeOutputGatePhase == SpotifyPlaybackGuard.NativeOutputGatePhase.OPEN ||
            SpotifyPlaybackGuard.shouldIgnoreStaleTabUnmuteFailure(initialBridgeUnmuteDeliveredKey, kind, id)
        ) {
            tabUnmuteInFlightKey = ""
            tabUnmuteInFlightSince = 0L
            Log.d(TAG, "ignoring stale WebView unmute failure after verified output " + kind + ":" + id)
            return
        }
        lastHandledTabUnmuteFailure = transaction
        val currentGeneration = if (generation == nativePlayGeneration) generation else -1L
        val action = SpotifyPlaybackGuard.tabUnmuteFailureAction(
            playbackRequestedState,
            ownsPlaybackState,
            browserVisible,
            lastRequestedKind,
            lastRequestedTrack,
            kind,
            id,
            routeKindState,
            routeIdState,
            currentItemKindState,
            currentItemIdState,
            nativeMetadataMatchesExpected(),
            tabUnmuteLifecycleGeneration,
            currentGeneration,
            attempt,
            MAX_TAB_UNMUTE_ATTEMPTS,
        )
        Log.w(
            TAG,
            "WebView tab unmute failure transaction=" + transaction + " source=" + source + " action=" + action,
        )
        when (action) {
            SpotifyPlaybackGuard.TabUnmuteFailureAction.HOLD -> Unit
            SpotifyPlaybackGuard.TabUnmuteFailureAction.RETRY -> {
                tabUnmuteRetry?.let { mainHandler.removeCallbacks(it) }
                val runnable = Runnable {
                    tabUnmuteRetry = null
                    dispatchVerifiedTabUnmute(kind, id, generation)
                }
                mainHandler.postDelayed(runnable, TAB_UNMUTE_RETRY_MS)
                tabUnmuteRetry = runnable
            }
            SpotifyPlaybackGuard.TabUnmuteFailureAction.ABORT -> {
                playbackRequestedState = false
                cancelPlaybackStartRecovery()
                try {
                    activeGeckoMediaSession?.pause()
                } catch (error: Throwable) {
                    Log.w(TAG, "pausing after a tab unmute abort failed", error)
                }
                postMute()
                isPlayingState = false
                isAudibleState = false
                rawBrowserPlaying = false
                freezeVerifiedProgress()
                setStatus("Spotify playback unavailable", "WebView tab audio could not be opened safely")
                Log.w(TAG, "retaining warm Spotify document after tab-unmute abort")
                onStateChangedCallback?.invoke()
                mainHandler.post { onPlaybackUnavailableCallback?.invoke() }
            }
        }
    }
    // ---------------------------------------------------------------------------------------
    // Parked document
    // ---------------------------------------------------------------------------------------

    /** Replaces the page with a blank document so the browser stops using audio and memory. */
    private fun parkSpotifyDocument(reason: String) {
        val session = geckoSession ?: return
        clearRestoredDocumentCorrection()
        navigationFallback?.let { mainHandler.removeCallbacks(it) }
        navigationFallback = null
        try {
            session.setFocused(false)
        } catch (error: Throwable) {
            Log.w(TAG, "unfocusing the parked session failed", error)
        }
        val mediaSession = activeGeckoMediaSession
        try {
            mediaSession?.pause()
        } catch (error: Throwable) {
            Log.w(TAG, "pausing the parked session failed", error)
        }
        if (activeGeckoMediaSession === mediaSession) {
            activeGeckoMediaSession = null
        }
        if (!browserParkedForNativePlayback) {
            browserParkedForNativePlayback = true
            pageReadyState = false
            controlsAvailable = false
            documentErrored = false
            routeKindState = ""
            routeIdState = ""
            observedPageKind = ""
            observedPageId = ""
            currentItemKindState = ""
            currentItemIdState = ""
            parkedDocumentCorrectionPending = false
            try {
                session.loadUri(NATIVE_HANDOFF_URI)
            } catch (error: Throwable) {
                Log.w(TAG, "failed to park Spotify document", error)
            }
            Log.d(TAG, "Spotify document parked reason=" + reason + "; WebView profile/cache retained")
        }
        suspendInactiveMedia(session)
        try {
            ResourceBrowser.setActive(session, false)
        } catch (error: Throwable) {
            Log.w(TAG, "deactivating the parked session failed", error)
        }
        freezeVerifiedProgress()
    }

    /** Loads [uri] again in a parked session and marks the browser active. */
    private fun restoreParkedSession(session: GeckoSession, uri: String, focused: Boolean): Boolean {
        if (!browserParkedForNativePlayback) return false
        browserParkedForNativePlayback = false
        pageReadyState = false
        controlsAvailable = false
        documentErrored = false
        routeKindState = ""
        routeIdState = ""
        observedPageKind = ""
        observedPageId = ""
        currentItemKindState = ""
        currentItemIdState = ""
        lastRouteCommandDispatchKey = ""
        parkedDocumentCorrectionPending = false
        try {
            ResourceBrowser.setActive(session, true)
        } catch (error: Throwable) {
            Log.w(TAG, "reactivating the browser failed", error)
        }
        try {
            session.setFocused(focused)
        } catch (error: Throwable) {
            Log.w(TAG, "focusing the restored session failed", error)
        }
        restoredDocumentUri = uri
        restoredDocumentCorrectionDeadlineMs = SystemClock.elapsedRealtime() + RESTORED_DOCUMENT_CORRECTION_WINDOW_MS
        restoredDocumentCorrectionPending = false
        session.loadUri(uri)
        Log.d(TAG, "restoring parked Spotify document uri=" + uri)
        return true
    }

    /** Navigates a parked session back to the handoff document. */
    private fun enforceParkedDocument(session: GeckoSession, url: String) {
        if (!browserParkedForNativePlayback) return
        if (url == NATIVE_HANDOFF_URI) {
            parkedDocumentCorrectionPending = false
            return
        }
        if (parkedDocumentCorrectionPending) return
        parkedDocumentCorrectionPending = true
        Log.w(TAG, "stale Spotify navigation reached parked session; returning to native handoff")
        mainHandler.post {
            parkedDocumentCorrectionPending = false
            if (!browserParkedForNativePlayback) return@post
            try {
                session.loadUri(NATIVE_HANDOFF_URI)
            } catch (error: Throwable) {
                Log.w(TAG, "failed to correct parked Spotify document", error)
            }
        }
    }

    /** Replaces a restored blank document with the page that was open before the process died. */
    private fun correctStaleRestoredDocument(session: GeckoSession, url: String): Boolean {
        val expected = restoredDocumentUri
        val now = SystemClock.elapsedRealtime()
        if (now > restoredDocumentCorrectionDeadlineMs) {
            clearRestoredDocumentCorrection()
            return false
        }
        if (!SpotifyPlaybackGuard.shouldCorrectRestoredBlankDocument(
                browserParkedForNativePlayback,
                expected,
                url,
                now,
                restoredDocumentCorrectionDeadlineMs,
            )
        ) {
            return false
        }
        pageReadyState = false
        controlsAvailable = false
        if (restoredDocumentCorrectionPending) return true
        restoredDocumentCorrectionPending = true
        Log.w(TAG, "correcting stale about:blank after restore uri=" + expected)
        mainHandler.post {
            restoredDocumentCorrectionPending = false
            if (browserParkedForNativePlayback || restoredDocumentUri != expected) return@post
            try {
                session.loadUri(expected)
            } catch (error: Throwable) {
                Log.w(TAG, "failed to restore Spotify after stale blank", error)
            }
        }
        return true
    }

    private fun clearRestoredDocumentCorrection() {
        restoredDocumentUri = ""
        restoredDocumentCorrectionDeadlineMs = 0L
        restoredDocumentCorrectionPending = false
    }

    // ---------------------------------------------------------------------------------------
    // Transport
    // ---------------------------------------------------------------------------------------

    /**
     * Starts [trackId] in the web player.
     *
     * The engine is offered the track first so a native provider can take it. Otherwise the page
     * receives an exact-route command; the page navigates to the track route when it is not already
     * on a playlist the track belongs to. Requests for the item that is already playing with the
     * same context are ignored.
     */
    /**
     * Plays [trackId] as [play] does, then moves it to [startPositionMs] once the page plays that
     * track (see [dispatchPendingResumeSeek]). A newer seek or request cancels the move. A
     * position of one second or less starts the track at the beginning.
     */
    fun playFrom(trackId: String, title: String, artist: String, expectedDurationMs: Long, startPositionMs: Long) {
        play(trackId = trackId, title = title, artist = artist, expectedDurationMs = expectedDurationMs)
        if (startPositionMs <= 1000L || lastRequestedKind != "track" || lastRequestedTrack != trackId ||
            !playbackRequestedState
        ) return
        pendingResumePositionMs = startPositionMs
        pendingResumeSeekArmed = true
        resumeStartedAt = SystemClock.elapsedRealtime()
    }

    fun play(
        trackId: String,
        title: String = "",
        artist: String = "",
        expectedDurationMs: Long = 0L,
        contextKind: String = "",
        contextId: String = "",
        contextIndex: Int = -1,
        contextSize: Int = 0,
    ) {
        if (FirefoxEngineRuntime.selectTrack(trackId, title, artist, expectedDurationMs, contextKind, contextId, contextIndex, contextSize)) {
            return
        }
        FirefoxEngineRuntime.nativeSelection()
        var kind = contextKind
        var id = contextId
        var index = contextIndex
        var size = contextSize
        if (FirefoxEngineRuntime.direct(trackId)) {
            kind = ""
            id = ""
            index = -1
            size = 0
        }
        FirefoxEngineRuntime.wake()
        if (!spotifyIdPattern.matches(trackId)) {
            setStatus("Track id missing", "invalid Spotify track id")
            return
        }
        val context = (kind to id).takeIf {
            (it.first == "playlist" && spotifyIdPattern.matches(it.second)) ||
                (it.first == "collection" && it.second == "tracks")
        }
        if (ownsPlaybackState && playbackRequestedState && rawBrowserPlaying &&
            lastRequestedKind == "track" && lastRequestedTrack == trackId &&
            currentItemKindState == "track" && currentItemIdState == trackId &&
            lastRequestedContextKind == context?.first && lastRequestedContextId == context?.second
        ) {
            Log.d(TAG, "ignoring duplicate play for already-running exact track=" + trackId)
            return
        }
        resetPlaybackRecoveryForNewRequest()
        clearShuffleTransportTransition()
        consumePreparedShuffleTransition()
        armNativeOutputGate("requested-track:$trackId")
        guardedNativeHandoff = false
        silentPrefetchTrack = null
        pendingResumePositionMs = 0L
        pendingResumeSeekArmed = false
        cancelScheduledResumeSeek()
        lastResumeSeekDispatchAt = 0L
        resumeStartedAt = 0L
        resumeOriginMediaSession = null
        lastResumeSeekMediaSession = null
        expectedMediaTitle = title
        expectedMediaArtist = artist
        expectedMediaDurationMs = expectedDurationMs.coerceAtLeast(0L)
        resetVerifiedProgress(expectedMediaDurationMs)
        nativeMediaTitle = ""
        nativeMediaArtist = ""
        nativePositionMs = 0L
        nativeDurationMs = 0L
        lastObservedBridgeClockPositionMs = Long.MIN_VALUE
        lastConfirmedPlaybackKey = ""
        val session = geckoSession
        if (session == null) {
            setStatus("Player unavailable", "WebView session not attached")
            return
        }
        allowBackgroundMedia(session)
        val parked = browserParkedForNativePlayback
        if (!parked) {
            ResourceBrowser.setActive(session, true)
            session.setFocused(false)
        }
        cancelVerifiedNativeEndGuard()
        consumePreparedTransition("track", trackId)
        lastRequestedTrack = trackId
        lastRequestedKind = "track"
        lastRequestedContextKind = context?.first
        lastRequestedContextId = context?.second
        lastRequestedContextIndex = if (context != null && index >= 0) index else -1
        lastRequestedContextSize = if (lastRequestedContextIndex >= 0 && size > 0) size else 0
        lastSuppressedMismatchedItem = null
        startCompletionEpoch()
        lastRouteCommandDispatchKey = ""
        silentRouteCommandPendingSince = 0L
        isPlayingState = false
        playbackRequestedState = true
        ownsPlaybackState = true
        pendingCommand = buildRequestedRouteCommand()
        if (currentItemKindState != "track" || currentItemIdState != trackId || !requestedPageMatches(routeKindState, routeIdState)) {
            val restored = parked && restoreParkedSession(session, requestedPlaybackPrimaryUri("track", trackId), false)
            if (!restored && (!requestedPageMatches(routeKindState, routeIdState) ||
                    currentItemKindState != "track" || currentItemIdState != trackId)
            ) {
                navigateForPlayback(session, "track", trackId)
            }
        }
        scheduleFallbackIfPlaybackDoesNotStart(trackId)
        setStatus("Spotify playback requested")
        Log.d(
            TAG,
            "request track=" + trackId + " context=" + (context?.first ?: "") + ":" + (context?.second ?: "") +
                " route=" + routeKindState + ":" + routeIdState +
                " current=" + currentItemKindState + ":" + currentItemIdState,
        )
        dispatchPendingCommand()
        onStateChangedCallback?.invoke()
    }

    /** Starts [episodeId] in the web player. */
    fun playEpisode(
        episodeId: String,
        title: String = "",
        artist: String = "",
        expectedDurationMs: Long = 0L,
    ) {
        if (FirefoxEngineRuntime.selectEpisode(episodeId, title, artist, expectedDurationMs)) return
        FirefoxEngineRuntime.nativeSelection()
        if (!spotifyIdPattern.matches(episodeId)) {
            setStatus("Episode id missing", "invalid Spotify episode id")
            return
        }
        if (ownsPlaybackState && playbackRequestedState && rawBrowserPlaying &&
            lastRequestedKind == "episode" && lastRequestedTrack == episodeId &&
            currentItemKindState == "episode" && currentItemIdState == episodeId
        ) {
            Log.d(TAG, "ignoring duplicate play for already-running exact episode=" + episodeId)
            return
        }
        resetPlaybackRecoveryForNewRequest()
        clearShuffleTransportTransition()
        consumePreparedShuffleTransition()
        armNativeOutputGate("requested-episode:$episodeId")
        guardedNativeHandoff = false
        silentPrefetchTrack = null
        pendingResumePositionMs = 0L
        pendingResumeSeekArmed = false
        cancelScheduledResumeSeek()
        lastResumeSeekDispatchAt = 0L
        resumeStartedAt = 0L
        resumeOriginMediaSession = null
        lastResumeSeekMediaSession = null
        expectedMediaTitle = title
        expectedMediaArtist = artist
        expectedMediaDurationMs = expectedDurationMs.coerceAtLeast(0L)
        resetVerifiedProgress(expectedMediaDurationMs)
        nativeMediaTitle = ""
        nativeMediaArtist = ""
        nativePositionMs = 0L
        nativeDurationMs = 0L
        lastObservedBridgeClockPositionMs = Long.MIN_VALUE
        lastConfirmedPlaybackKey = ""
        val session = geckoSession
        if (session == null) {
            setStatus("Player unavailable", "WebView session not attached")
            return
        }
        allowBackgroundMedia(session)
        val parked = browserParkedForNativePlayback
        if (!parked) {
            ResourceBrowser.setActive(session, true)
            session.setFocused(false)
        }
        cancelVerifiedNativeEndGuard()
        consumePreparedTransition("episode", episodeId)
        lastRequestedTrack = episodeId
        lastRequestedKind = "episode"
        lastRequestedContextKind = null
        lastRequestedContextId = null
        lastRequestedContextIndex = -1
        lastRequestedContextSize = 0
        lastSuppressedMismatchedItem = null
        startCompletionEpoch()
        lastRouteCommandDispatchKey = ""
        silentRouteCommandPendingSince = 0L
        isPlayingState = false
        playbackRequestedState = true
        ownsPlaybackState = true
        pendingCommand = JSONObject()
            .put("type", "playEpisode")
            .put("id", episodeId)
            .put("title", expectedMediaTitle)
            .put("artist", expectedMediaArtist)
        val restored = parked && restoreParkedSession(session, "$SPOTIFY_ORIGIN/episode/$episodeId", false)
        if (!restored) {
            navigateForPlayback(session, "episode", episodeId)
        }
        scheduleFallbackIfPlaybackDoesNotStart(episodeId)
        setStatus("Spotify episode playback requested")
        Log.d(TAG, "request episode=" + episodeId)
        dispatchPendingCommand()
        onStateChangedCallback?.invoke()
    }

    /** Resumes the page, restoring the position that was playing when it was paused. */
    fun resume() {
        if (FirefoxEngineRuntime.resume()) return
        SpicyIdle.wake()
        hostActivityState?.let { setCrossfadeDurationMs(com.music.spotui.data.preferences.getCrossfadeMs(it)) }
        guardedNativeHandoff = false
        exactPlaybackStartedAt = 0L
        playbackRequestedState = true
        adoptObservedBrowserItem()
        val shouldSeek = pendingResumePositionMs > 1000L
        pendingResumeSeekArmed = shouldSeek
        resumeStartedAt = if (shouldSeek) SystemClock.elapsedRealtime() else 0L
        geckoSession?.let { session ->
            try {
                allowBackgroundMedia(session)
                ResourceBrowser.setActive(session, true)
                session.setFocused(false)
            } catch (error: Throwable) {
                Log.w(TAG, "preparing the browser for resume failed", error)
            }
        }
        val track = lastRequestedTrack
        val kind = lastRequestedKind
        if (track != null && !isAudible) {
            scheduleFallbackIfPlaybackDoesNotStart(track)
        }
        if (ownsPlaybackState && track != null && spotifyIdPattern.matches(track) &&
            (kind == "track" || kind == "episode") &&
            (currentItemKindState != kind || currentItemIdState != track)
        ) {
            restoreRequestedRouteCommand()
            val session = geckoSession
            if (session != null && (routeKindState != kind || routeIdState != track)) {
                navigateForPlayback(session, kind, track)
            }
            dispatchPendingCommand()
            return
        }
        try {
            activeGeckoMediaSession?.play()
        } catch (error: Throwable) {
            Log.w(TAG, "native Spotify resume failed", error)
        }
        restoreRequestedRouteCommand()
        if (pendingCommand != null) {
            dispatchPendingCommand()
        } else {
            queueCommand("play")
        }
    }

    /** Pauses the page and remembers the position so a later resume can restore it. */
    fun pause() {
        if (FirefoxEngineRuntime.pause()) return
        playbackRequestedState = false
        cancelPlaybackStartRecovery()
        unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
        unexpectedStopRecovery = null
        mismatchedMediaPause?.let { mainHandler.removeCallbacks(it) }
        mismatchedMediaPause = null
        cancelVerifiedNativeEndGuard()
        resumeSeekRunnable?.let { mainHandler.removeCallbacks(it) }
        resumeSeekRunnable = null
        pendingResumePositionMs = positionState.coerceAtLeast(0L)
        pendingResumeSeekArmed = false
        lastResumeSeekDispatchAt = 0L
        resumeStartedAt = 0L
        resumeOriginMediaSession = activeGeckoMediaSession
        lastResumeSeekMediaSession = null
        try {
            activeGeckoMediaSession?.pause()
        } catch (error: Throwable) {
            Log.w(TAG, "native Spotify pause failed", error)
        }
        geckoSession?.let { session ->
            suspendInactiveMedia(session)
            try {
                ResourceBrowser.setActive(session, false)
            } catch (error: Throwable) {
                Log.w(TAG, "deactivating the browser on pause failed", error)
            }
        }
        isPlayingState = false
        isAudibleState = false
        rawBrowserPlaying = false
        freezeVerifiedProgress()
        queueCommand("pause")
        onStateChangedCallback?.invoke()
    }

    /** Asks the page to advance to the next item. */
    fun next() {
        queueCommand("next")
    }

    /** Asks the page to return to the previous item. */
    fun previous() {
        queueCommand("previous")
    }

    /**
     * Seeks to [positionMs].
     *
     * The engine is offered the seek first. Otherwise the page's media session is used, and a
     * command is queued when that session is not available.
     *
     * @return true when the seek was dispatched.
     */
    fun seekTo(positionMs: Long): Boolean {
        if (FirefoxEngineRuntime.seek(positionMs)) return true
        val target = positionMs.coerceAtLeast(0L)
        // A seek is newer than a start or resume position that has not been applied yet.
        pendingResumePositionMs = 0L
        pendingResumeSeekArmed = false
        cancelScheduledResumeSeek()
        lastObservedBridgeClockPositionMs = Long.MIN_VALUE
        armSeekDecoderTransition(target)
        reconcileVerifiedProgress(target, durationState)
        if (isAudible) {
            ensureVerifiedProgressRunning()
        }
        val mediaSession = activeGeckoMediaSession
        if (mediaSession != null) {
            val applied = try {
                mediaSession.seekTo(target / 1000.0, false)
                Log.d(TAG, "Spotify native seek dispatched positionMs=" + target)
                true
            } catch (error: Throwable) {
                Log.w(TAG, "Spotify native seek failed positionMs=" + target, error)
                false
            }
            if (applied) return true
        }
        queueCommand("seek", target)
        return true
    }

    /** Reports what the native player must do after the web player hands playback over. */
    fun takeNativeHandoffPlan(): NativeHandoffPlan {
        val guarded = guardedNativeHandoff
        guardedNativeHandoff = false
        val decision = NativeHandoffGuard.decision(
            guarded,
            ownsPlaybackState,
            isAudible,
            rawBrowserPlaying,
            activeGeckoMediaSession != null,
        )
        return NativeHandoffPlan(decision.waitForBrowserTeardown, decision.reassertLocalPlayback)
    }

    /** Silences the page and hands transport ownership back to the native player. */
    fun beginNativeHandoff(): NativeHandoffPlan {
        val guarded = guardedNativeHandoff
        val hadSession = activeGeckoMediaSession != null
        val context = requestedPlaybackContext()
        val contextReady = context != null && observedPageKind == context.first && observedPageId == context.second
        guardedNativeHandoff = false
        val silenced = requestNativeHandoffSilence()
        val keepWarm = NativeHandoffGuard.canKeepContextDocumentWarm(
            silenced,
            bridgeConnected,
            pageReadyState,
            authenticated,
            contextReady || hadSession,
        )
        val decision = NativeHandoffGuard.decision(
            guarded,
            ownsPlaybackState,
            isAudible,
            rawBrowserPlaying,
            hadSession,
            silenced,
        )
        abandonPlayback(true, keepWarm)
        return NativeHandoffPlan(decision.waitForBrowserTeardown, decision.reassertLocalPlayback)
    }

    /**
     * Stops the web player and releases the page.
     *
     * The context document is kept warm so a later request can continue the same playlist.
     */
    fun abandonPlayback() {
        FirefoxEngineRuntime.nativeSelection()
        abandonPlayback(false, true)
    }

    private fun abandonPlayback(silenceAlreadyCommanded: Boolean, keepContextDocumentWarm: Boolean) {
        FirefoxEngineRuntime.nativeSelection()
        resetPlaybackRecoveryForNewRequest()
        cancelVerifiedNativeEndGuard()
        if (!silenceAlreadyCommanded) {
            requestNativeHandoffSilence()
        }
        pendingCommand = JSONObject().put("type", "release")
        dispatchPendingCommand()
        if (keepContextDocumentWarm) {
            try {
                geckoSession?.let { session ->
                    session.setFocused(false)
                    suspendInactiveMedia(session)
                    ResourceBrowser.setActive(session, false)
                }
            } catch (error: Throwable) {
                Log.w(TAG, "keeping the context document warm failed", error)
            }
            Log.d(TAG, "Spotify context document kept warm for native handoff page=" + observedPageKind + ":" + observedPageId)
        } else {
            parkSpotifyDocument("native-handoff")
        }
        playbackTimeout?.let { mainHandler.removeCallbacks(it) }
        navigationFallback?.let { mainHandler.removeCallbacks(it) }
        navigationFallback = null
        playbackEndWaitingForPause = null
        lastRouteCommandDispatchKey = ""
        silentRouteCommandPendingSince = 0L
        lastPlaybackSourceKey = ""
        lastCaptureRequestedKey = ""
        lastRequestedTrack = null
        lastRequestedKind = null
        expectedMediaTitle = ""
        expectedMediaArtist = ""
        nativeMediaTitle = ""
        nativeMediaArtist = ""
        nativePositionMs = 0L
        nativeDurationMs = 0L
        lastObservedBridgeClockPositionMs = Long.MIN_VALUE
        expectedMediaDurationMs = 0L
        pendingResumePositionMs = 0L
        pendingResumeSeekArmed = false
        lastResumeSeekDispatchAt = 0L
        resumeStartedAt = 0L
        resumeOriginMediaSession = null
        lastResumeSeekMediaSession = null
        resetVerifiedProgress()
        lastConfirmedPlaybackKey = ""
        lastSuppressedMismatchedItem = null
        startCompletionEpoch()
        preparedTransition = null
        dispatchedPreparedTransition = null
        preparedTransitionAllowsSpotifyAutoNext = false
        preparedRetryAt = 0L
        clearShuffleTransportTransition()
        requestedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        lastDispatchedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        ownsPlaybackState = false
        isPlayingState = false
        isAudibleState = false
        rawBrowserPlaying = false
        lastBridgeTransportPlaying = false
        playbackRequestedState = false
        guardedNativeHandoff = false
        onStateChangedCallback?.invoke()
    }

    /** Disconnects the bridge and shuts the browser down, keeping nothing warm. */
    fun release() {
        polling = false
        resetPlaybackRecoveryForNewRequest()
        cancelVerifiedNativeEndGuard()
        navigationFallback?.let { mainHandler.removeCallbacks(it) }
        mainHandler.removeCallbacksAndMessages(null)
        try {
            geckoSession?.let { ResourceBrowser.setActive(it, false) }
        } catch (error: Throwable) {
            Log.w(TAG, "deactivating the session during release failed", error)
        }
        bridgePort?.disconnect()
        bridgePort = null
        bridgeConnected = false
        detachSurface()
        geckoSession?.close()
        geckoRuntime?.shutdown()
        geckoRuntime = null
        bridgeExtension = null
        geckoSession = null
        activeGeckoMediaSession = null
        tabAudioMuted = false
        tabAudioGateKey = ""
        browserParkedForNativePlayback = false
        currentDocumentUri = ""
        clearRestoredDocumentCorrection()
        pageReadyState = false
        controlsAvailable = false
        loginRequired = true
        loginStateKnown = false
        authenticated = false
        routeKindState = ""
        routeIdState = ""
        observedPageKind = ""
        observedPageId = ""
        currentItemKindState = ""
        currentItemIdState = ""
        canPlayState = false
        ownsPlaybackState = false
        isPlayingState = false
        isAudibleState = false
        guardedNativeHandoff = false
        expectedMediaDurationMs = 0L
        resetVerifiedProgress()
        lastRequestedTrack = null
        lastRequestedKind = null
        lastSuppressedMismatchedItem = null
        pendingCommand = null
        lastToast = null
        browserVisible = false
        browserShownForLogin = false
        mobileLoginViewport = false
        lastLoggedState = ""
        startCompletionEpoch()
        pageErrorRecoveryAttempts = 0
        lastPageErrorRecoveryAt = 0L
        preparedTransition = null
        dispatchedPreparedTransition = null
        preparedTransitionAllowsSpotifyAutoNext = false
        preparedRetryAt = 0L
        clearShuffleTransportTransition()
        requestedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        lastDispatchedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        spotifyShuffleModeState = SpotifyShuffleMode.UNKNOWN
        lastPlaybackSourceKey = ""
        lastCaptureRequestedKey = ""
        lastRouteCommandDispatchKey = ""
        silentRouteCommandPendingSince = 0L
        silentPrefetchTrack = null
        connectionCushionStatusState =
            if (persistentCacheEnabled) "Persistent WebView cache retained" else "Persistent WebView cache disabled"
        setStatus("Released")
    }

    // ---------------------------------------------------------------------------------------
    // Silent prefetch, login refresh and mute
    // ---------------------------------------------------------------------------------------

    /** Reloads the page so it picks up the account that just signed in. */
    fun refreshLogin() {
        SpicyIdle.wake()
        pushStoredAuthCookies()
        val session = geckoSession
        if (session != null && !restoreParkedSession(session, SPOTIFY_HOME, false)) {
            session.reload()
        }
        setStatus("Refreshing WebView Spotify session")
    }

    /** Plays [trackId] with the page muted, so its audio can be cached ahead of time. */
    fun playSilent(trackId: String) {
        if (!spotifyIdPattern.matches(trackId)) return
        resetPlaybackRecoveryForNewRequest()
        clearShuffleTransportTransition()
        consumePreparedShuffleTransition()
        armNativeOutputGate("silent-route:$trackId")
        guardedNativeHandoff = false
        val session = geckoSession ?: return
        val parked = browserParkedForNativePlayback
        if (!parked) {
            ResourceBrowser.setActive(session, true)
            session.setFocused(false)
        }
        cancelVerifiedNativeEndGuard()
        consumePreparedTransition("track", trackId)
        silentPrefetchTrack = trackId
        lastRequestedTrack = trackId
        lastRequestedKind = "track"
        lastRequestedContextKind = null
        lastRequestedContextId = null
        lastRequestedContextIndex = -1
        lastRequestedContextSize = 0
        lastSuppressedMismatchedItem = null
        startCompletionEpoch()
        lastRouteCommandDispatchKey = ""
        silentRouteCommandPendingSince = 0L
        isPlayingState = false
        playbackRequestedState = true
        ownsPlaybackState = true
        pendingCommand = JSONObject().put("type", "playTrackSilent").put("id", trackId)
        val restored = parked && restoreParkedSession(session, "$SPOTIFY_ORIGIN/track/$trackId", false)
        if (!restored) {
            navigateForPlayback(session, "track", trackId)
        }
        postMute()
        dispatchPendingCommand()
        onStateChangedCallback?.invoke()
    }

    /** Stops a silent prefetch and hands transport back to the native player. */
    fun stopSilentPrefetch() {
        if (FirefoxEngineRuntime.active() || silentPrefetchTrack == null) return
        abandonPlayback()
        silentPrefetchTrack = null
    }

    /** Mutes the page output, returning true when the command was sent. */
    fun postMute(): Boolean {
        val port = bridgePort ?: return false
        if (!bridgeConnected) return false
        bridgeOutputSilenced = true
        return try {
            port.postMessage(JSONObject().put("type", "mute"))
            true
        } catch (error: Throwable) {
            Log.w(TAG, "WebView mute could not be sent", error)
            false
        }
    }

    /** Arms the page's startup mute for [kind]:[id]. */
    private fun postStartupMute(kind: String, id: String): Boolean {
        val port = bridgePort ?: return false
        if (!bridgeConnected) return false
        bridgeOutputSilenced = true
        return try {
            val command = JSONObject().put("type", "armStartupMute").put("kind", kind).put("id", id)
            requestedPlaybackContext()?.let { context ->
                command.put("contextKind", context.first)
                command.put("contextId", context.second)
            }
            port.postMessage(command)
            true
        } catch (error: Throwable) {
            Log.w(TAG, "WebView startup mute could not be sent", error)
            false
        }
    }

    /** Silences the page for a native handoff, returning true when either path succeeded. */
    private fun requestNativeHandoffSilence(mediaSession: MediaSession? = activeGeckoMediaSession): Boolean {
        val muted = postMute()
        val paused = if (mediaSession != null) {
            try {
                mediaSession.pause()
                true
            } catch (error: Throwable) {
                Log.w(TAG, "pausing the page for a native handoff failed", error)
                false
            }
        } else {
            false
        }
        if (muted || paused) {
            Log.d(TAG, "native handoff silence requested bridge=" + muted + " mediaSession=" + paused)
        }
        return muted || paused
    }

    /** Sends the stored Spotify session cookies to the page. */
    private fun pushStoredAuthCookies() {
        val port = bridgePort ?: return
        val activity = hostActivityState ?: return
        val cookie = PlaybackAccounts.cookie(activity)
        val keyCookie = PlaybackAccounts.keyCookie(activity)
        if (cookie.isEmpty() && keyCookie.isEmpty()) return
        val message = JSONObject()
        if (cookie.isNotEmpty()) message.put("sp_dc", cookie)
        if (keyCookie.isNotEmpty()) message.put("sp_key", keyCookie)
        port.postMessage(message.put("type", "setAuthCookies"))
        Log.d(TAG, "Selected playback account session sent to WebView bridge")
    }

    /** Shows an in-app message for the web player once per distinct text. */
    private fun showToastOnce(activity: Activity, text: String) {
        if (lastToast == text) return
        lastToast = text
        Lang.toast(activity, text, android.widget.Toast.LENGTH_SHORT)
    }
    // ---------------------------------------------------------------------------------------
    // Queue and context
    // ---------------------------------------------------------------------------------------

    /**
     * Continues a playlist or collection after [completedTrackId] finished, playing [trackId].
     *
     * @return true when the page accepted the continuation.
     */
    fun continueContext(
        completedTrackId: String,
        trackId: String,
        title: String = "",
        artist: String = "",
        expectedDurationMs: Long = 0L,
        contextKind: String,
        contextId: String,
        contextIndex: Int,
        contextSize: Int,
    ): Boolean {
        if (FirefoxEngineRuntime.active() || FirefoxEngineRuntime.directOnly()) return false
        val validContext = (contextKind == "playlist" && spotifyIdPattern.matches(contextId)) ||
            (contextKind == "collection" && contextId == "tracks")
        if (!spotifyIdPattern.matches(completedTrackId) || !spotifyIdPattern.matches(trackId)) return false
        if (completedTrackId == trackId || !validContext) return false
        if (!ownsPlaybackState || browserVisible || browserParkedForNativePlayback) return false
        if (!bridgeConnected || !pageReadyState || !authenticated) return false
        if (observedPageKind != contextKind || observedPageId != contextId) return false
        val session = geckoSession ?: return false
        val shuffleTransition = hasPendingShuffleTransportTransition() &&
            shuffleTransitionPreviousId == completedTrackId
        val priorGeneration = nativePlayGeneration
        val priorTitle = nativeMediaTitle
        val priorArtist = nativeMediaArtist
        val priorPosition = nativePositionMs
        val priorDuration = nativeDurationMs
        val reusedLifecycle = activeGeckoMediaSession != null && priorGeneration > 0
        val alreadyStarted = rawBrowserPlaying && activeGeckoMediaSession != null &&
            SpotifyPlaybackGuard.metadataMatchesExpected(title, artist, priorTitle, priorArtist)
        resetPlaybackRecoveryForNewRequest()
        armNativeOutputGate("spotify-context-next:$trackId")
        guardedNativeHandoff = false
        silentPrefetchTrack = null
        expectedMediaTitle = title
        expectedMediaArtist = artist
        expectedMediaDurationMs = expectedDurationMs.coerceAtLeast(0L)
        resetVerifiedProgress(expectedMediaDurationMs)
        if (alreadyStarted) {
            nativeMediaTitle = priorTitle
            nativeMediaArtist = priorArtist
            nativePositionMs = priorPosition
            nativeDurationMs = priorDuration
            nativePlayGeneration = priorGeneration.coerceAtLeast(1L)
            consumedNativePlayGeneration = 0L
        } else {
            nativeMediaTitle = ""
            nativeMediaArtist = ""
            nativePositionMs = 0L
            nativeDurationMs = 0L
            if (reusedLifecycle) {
                nativePlayGeneration = priorGeneration
                consumedNativePlayGeneration = 0L
                contextContinuationAwaitingFreshClock = true
            }
        }
        lastObservedBridgeClockPositionMs = Long.MIN_VALUE
        lastConfirmedPlaybackKey = ""
        allowBackgroundMedia(session)
        try {
            ResourceBrowser.setActive(session, true)
            session.setFocused(false)
        } catch (error: Throwable) {
            Log.w(TAG, "preparing the browser for a context continuation failed", error)
        }
        cancelVerifiedNativeEndGuard()
        consumePreparedTransition("track", trackId)
        if (shuffleTransition) {
            consumePreparedShuffleTransition()
        }
        lastRequestedTrack = trackId
        lastRequestedKind = "track"
        lastRequestedContextKind = contextKind
        lastRequestedContextId = contextId
        lastRequestedContextIndex = contextIndex.coerceAtLeast(0)
        lastRequestedContextSize = contextSize.coerceAtLeast(0)
        lastSuppressedMismatchedItem = null
        startCompletionEpoch()
        lastRouteCommandDispatchKey = ""
        silentRouteCommandPendingSince = 0L
        isPlayingState = false
        isAudibleState = false
        playbackRequestedState = true
        ownsPlaybackState = true
        pendingCommand = JSONObject()
            .put("type", "continueContext")
            .put("previousId", completedTrackId)
            .put("id", trackId)
            .put("title", title)
            .put("artist", artist)
            .put("expectedDurationMs", expectedMediaDurationMs)
            .put("contextKind", contextKind)
            .put("contextId", contextId)
            .put("contextIndex", lastRequestedContextIndex)
            .put("contextSize", lastRequestedContextSize)
        if (shuffleTransition) {
            clearShuffleTransportTransition()
        }
        scheduleFallbackIfPlaybackDoesNotStart(trackId)
        setStatus("Spotify continuing playlist")
        Log.d(
            TAG,
            "continuing Spotify-owned context " + contextKind + ":" + contextId +
                " completed=" + completedTrackId + " next=" + trackId +
                " alreadyStarted=" + alreadyStarted + " reusedLifecycle=" + reusedLifecycle +
                " priorGeneration=" + priorGeneration,
        )
        dispatchPendingCommand()
        if (alreadyStarted) {
            mainHandler.post {
                try {
                    activeGeckoMediaSession?.play()
                } catch (error: Throwable) {
                    Log.w(TAG, "resuming the continued context failed", error)
                }
            }
        }
        onStateChangedCallback?.invoke()
        return true
    }

    /** True when the page already warmed the item that follows the current one in its context. */
    private fun canContinuePreparedSpotifyContext(): Boolean {
        val prepared = preparedTransition ?: return false
        if (!preparedTransitionAllowsSpotifyAutoNext) return false
        if (!prepared.startsWith("track:") && !prepared.startsWith("shuffle:")) return false
        val context = requestedPlaybackContext() ?: return false
        return bridgeConnected && pageReadyState && !browserVisible &&
            observedPageKind == context.first && observedPageId == context.second
    }

    /** Warms [kind]:[id] in the page so starting it later needs no navigation. */
    fun prepareNext(kind: String, id: String, allowSpotifyAutoNext: Boolean = false): Boolean {
        if (FirefoxEngineRuntime.active()) return false
        if (kind != "track" && kind != "episode") return false
        if (!spotifyIdPattern.matches(id)) return false
        val key = "$kind:$id"
        val autoNext = allowSpotifyAutoNext && kind == "track"
        val queued = !(preparedTransition == key && preparedTransitionAllowsSpotifyAutoNext == autoNext)
        if (queued) {
            preparedTransition = key
            preparedTransitionAllowsSpotifyAutoNext = autoNext
            dispatchedPreparedTransition = null
            preparedRetryAt = 0L
            connectionCushionStatusState =
                if (persistentCacheEnabled) {
                    "Persistent WebView cache • warming next Spotify route"
                } else {
                    "Memory cushion • warming next Spotify route"
                }
            Log.d(TAG, "connection cushion queued next=" + key)
        }
        dispatchPreparedTransition()
        return queued
    }

    private fun dispatchPreparedTransition() {
        if (FirefoxEngineRuntime.active()) return
        val port = bridgePort ?: return
        val prepared = preparedTransition ?: return
        if (browserParkedForNativePlayback || browserVisible || adInterruptionForRequest.isNotBlank()) return
        if (!bridgeConnected || !pageReadyState) return
        if (dispatchedPreparedTransition == prepared) return
        if (SystemClock.elapsedRealtime() < preparedRetryAt) return
        dispatchedPreparedTransition = prepared
        if (prepared.startsWith("shuffle:")) {
            port.postMessage(JSONObject().put("type", "prepareShuffleNext").put("mode", prepared.substringAfter(":")))
        } else {
            port.postMessage(
                JSONObject()
                    .put("type", "prepareNext")
                    .put("kind", prepared.substringBefore(":"))
                    .put("id", prepared.substringAfter(":"))
                    .put("allowSpotifyAutoNext", preparedTransitionAllowsSpotifyAutoNext),
            )
        }
    }

    private fun consumePreparedTransition(kind: String, id: String) {
        if (preparedTransition != "$kind:$id") return
        preparedTransition = null
        dispatchedPreparedTransition = null
        preparedTransitionAllowsSpotifyAutoNext = false
        connectionCushionStatusState =
            if (persistentCacheEnabled) "Persistent WebView cache enabled" else "Persistent WebView cache disabled"
    }

    private fun consumePreparedShuffleTransition() {
        val prepared = preparedTransition ?: return
        if (!prepared.startsWith("shuffle:")) return
        preparedTransition = null
        dispatchedPreparedTransition = null
        preparedTransitionAllowsSpotifyAutoNext = false
        connectionCushionStatusState =
            if (persistentCacheEnabled) "Persistent WebView cache enabled" else "Persistent WebView cache disabled"
    }

    /**
     * Moves the page to the route for [kind]:[id] and asks it to play the item.
     *
     * When the item belongs to a playlist or collection the page is already showing, the page is
     * asked to find the row instead of loading a new document.
     */
    private fun navigateForPlayback(session: GeckoSession, kind: String, id: String) {
        if (FirefoxEngineRuntime.canPlayInPlace()) return
        navigationFallback?.let { mainHandler.removeCallbacks(it) }
        val context = requestedPlaybackContext()
        val primaryUri = requestedPlaybackPrimaryUri(kind, id)
        val port = bridgePort
        if (port != null && bridgeConnected) {
            val command = JSONObject()
                .put("type", if (kind == "track") "navigateTrack" else "navigateEpisode")
                .put("id", id)
                .put("title", expectedMediaTitle)
                .put("artist", expectedMediaArtist)
                .put("expectedDurationMs", expectedMediaDurationMs)
            if (context != null) {
                command.put("contextKind", context.first)
                command.put("contextId", context.second)
                if (lastRequestedContextIndex >= 0) {
                    command.put("contextIndex", lastRequestedContextIndex)
                    command.put("contextSize", lastRequestedContextSize)
                }
            }
            port.postMessage(command)
            setStatus(
                when (context?.first) {
                    "playlist" -> "Opening Spotify playlist"
                    "collection" -> "Opening Spotify Liked Songs"
                    else -> "Opening Spotify " + kind
                },
            )
            if (context == null) {
                val runnable = Runnable {
                    if (lastRequestedTrack != id) return@Runnable
                    if (currentItemKindState == kind && currentItemIdState == id) return@Runnable
                    Log.d(TAG, "Spotify route navigation timed out; loading exact route")
                    session.loadUri(requestedPlaybackRecoveryUri(kind, id))
                }
                mainHandler.postDelayed(runnable, AUTHORITATIVE_BRIDGE_CLOCK_FRESHNESS_MS)
                navigationFallback = runnable
            } else {
                navigationFallback = null
                Log.d(TAG, "Spotify context route retained while locating row " + kind + ":" + id)
            }
            return
        }
        session.loadUri(primaryUri)
    }

    /**
     * Warms [contextKind]:[contextId] around [index] without starting playback.
     *
     * The request is deferred while the page owns playback, and refused when the engine is the
     * active provider.
     */
    fun prepareContextWindow(contextKind: String, contextId: String, index: Int, size: Int): Boolean {
        if (FirefoxEngineRuntime.active() || FirefoxEngineRuntime.directOnly()) return false
        if (isPlayingState || isAudibleState || rawBrowserPlaying) {
            Log.d(TAG, "context window deferred while Spotify playback is active")
            return false
        }
        if (playbackRequestedState && currentItemIdState.isNotBlank()) return false
        if (index < 0 || size <= 0) return false
        val port = bridgePort ?: return false
        if (!bridgeConnected) return false
        return try {
            port.postMessage(
                JSONObject()
                    .put("type", "prepareContextWindow")
                    .put("contextKind", contextKind)
                    .put("contextId", contextId)
                    .put("contextIndex", index)
                    .put("contextSize", size),
            )
            true
        } catch (error: Throwable) {
            Log.w(TAG, "context window warm dispatch failed: " + error.message)
            false
        }
    }

    // ---------------------------------------------------------------------------------------
    // Completion
    // ---------------------------------------------------------------------------------------

    /**
     * Completes an item whose native metadata matches the requested item once its decoder reaches
     * the end, and reports the end to the framework.
     */
    private fun completeVerifiedNativeEndpoint(mediaSession: MediaSession?): Boolean {
        if (!SpotifyPlaybackGuard.shouldCompleteVerifiedNativeEndpoint(
                playbackRequestedState,
                ownsPlaybackState,
                browserVisible,
                isVerifiedOutputOpen,
                exactPlaybackEverConfirmed,
                nativeMetadataMatchesExpected(),
                nativePositionMs,
                nativeDurationMs,
                expectedMediaDurationMs,
            )
        ) {
            return false
        }
        val kind = lastRequestedKind ?: return false
        val id = lastRequestedTrack ?: return false
        Log.d(TAG, "completing verified Spotify item at native endpoint item=" + kind + ":" + id)
        return completeEndpoint(mediaSession, kind, id)
    }

    /**
     * Completes an item the page replaced before autoplay continued, when the native metadata no
     * longer matches the requested item but the decoder reached the end of a plausible duration.
     */
    private fun completeVerifiedEndpointBeforeAutoplay(mediaSession: MediaSession?): Boolean {
        if (!SpotifyPlaybackGuard.shouldCompleteVerifiedEndpointBeforeAutoplay(
                playbackRequestedState,
                ownsPlaybackState,
                browserVisible,
                isVerifiedOutputOpen,
                exactPlaybackEverConfirmed,
                nativeMediaTitle.isNotBlank(),
                nativeMetadataMatchesExpected(),
                nativePositionMs,
                nativeDurationMs,
                expectedMediaDurationMs,
            )
        ) {
            return false
        }
        val kind = lastRequestedKind ?: return false
        val id = lastRequestedTrack ?: return false
        Log.d(TAG, "completing Spotify item before autoplay at native endpoint item=" + kind + ":" + id)
        return completeEndpoint(mediaSession, kind, id)
    }

    /** Reports the end of [kind]:[id] and pauses the page when the framework must advance itself. */
    private fun completeEndpoint(mediaSession: MediaSession?, kind: String, id: String): Boolean {
        val end = completion(kind, id) ?: return false
        endedHandledForRequest = "$kind:$id"
        val handoff = SpotifyPlaybackGuard.completionHandoff(guardedNativeHandoff)
        if (handoff == SpotifyPlaybackGuard.CompletionHandoff.PAUSE_THEN_ADVANCE) {
            try {
                mediaSession?.pause()
            } catch (error: Throwable) {
                Log.w(TAG, "pausing the page at the end of an item failed", error)
            }
        }
        isPlayingState = false
        isAudibleState = false
        rawBrowserPlaying = false
        freezeVerifiedProgress()
        postPlaybackEnded(end)
        return true
    }

    /**
     * Recovers playback that stopped before the end of the requested item.
     *
     * Recovery is retried a limited number of times and backs off, and it is skipped when the
     * position is already inside the last few seconds of the item.
     */
    private fun scheduleUnexpectedStopRecovery(
        reason: String,
        exactItemWasAudible: Boolean,
        initialDelayMs: Long = UNEXPECTED_STOP_GRACE_MS,
    ) {
        // While a held advertisement's clock still moves, the advertisement is playing; recovery nudges
        // would only interrupt it.
        if (advertisementClockAdvancing) {
            Log.d(TAG, "unexpected-stop recovery not scheduled: advertisement clock advancing reason=" + reason)
            return
        }
        unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
        unexpectedStopRecovery = null
        if (!SpotifyPlaybackGuard.shouldRecoverUnexpectedStop(
                playbackRequestedState,
                ownsPlaybackState,
                browserVisible,
                exactItemWasAudible,
                positionState,
                durationState,
            )
        ) {
            return
        }
        val attempt = unexpectedStopRecoveryAttempts + 1
        unexpectedStopRecoveryAttempts = attempt
        if (attempt > 3) {
            Log.w(TAG, "Spotify unexpected stop recovery exhausted reason=" + reason)
            setStatus("Spotify playback stopped", "Automatic recovery did not restart " + reason)
            return
        }
        val delay = initialDelayMs.coerceAtLeast(0L) + (attempt - 1) * PLAYBACK_START_RETRY_MS / 2
        Log.w(TAG, "Spotify unexpected stop reason=" + reason + " attempt=" + attempt + " delayMs=" + delay)
        // A page that paused by itself lost the sound, for example to a call over the internet.
        val lostSound = reason == "media-session-pause" && exactItemWasAudible
        val runnable = object : Runnable {
            override fun run() {
                if (ownsPlaybackState && playbackRequestedState &&
                    SongPlayer.appCtx?.let { PhoneCall.holdsNow(it, lostSound) } == true
                ) {
                    mainHandler.postDelayed(this, PhoneCall.CHECK_MS)
                    return
                }
                unexpectedStopRecovery = null
                if (!ownsPlaybackState || !playbackRequestedState) return
                if (lastRequestedKind == null || lastRequestedTrack == null) return
                lastUnexpectedStopRecoveryAt = SystemClock.elapsedRealtime()
                recoverRequestedPlayback(reason, false)
            }
        }
        mainHandler.postDelayed(runnable, delay)
        unexpectedStopRecovery = runnable
    }

    /** Drops the handoff guard once the native player has taken over. */
    fun clearHandoffGuard() {
        if (SpotifyPlaybackGuard.isRouteCommand(pendingCommand?.optString("type") ?: "")) {
            pendingCommand = null
        }
        guardedNativeHandoff = false
    }

    /** Silences a successor the page started before the requested item was verified. */
    private fun gateUnverifiedNativeSuccessorAtStart() {
        if (!bridgeOutputSilenced || !playbackRequestedState || !ownsPlaybackState || browserVisible) return
        if (!exactPlaybackEverConfirmed) return
        if (nativeMediaTitle.isBlank() || nativeMetadataMatchesExpected()) return
        armNativeOutputGate("unverified-native-successor")
        Log.w(TAG, "silenced early unverified Spotify successor title=" + nativeMediaTitle)
    }

    /** True when the page's own item must not replace the requested one at native start. */
    fun suppressVerifiedRouteReplacementAtNativeStart(mediaSession: MediaSession?): Boolean {
        val kind = lastRequestedKind ?: return false
        val id = lastRequestedTrack ?: return false
        val key = "$kind:$id"
        if (!SpotifyPlaybackGuard.shouldSuppressVerifiedRouteReplacementAtNativeStart(
                rawBrowserPlaying,
                playbackRequestedState,
                ownsPlaybackState,
                browserVisible,
                initialBridgeUnmuteDeliveredKey == key,
                exactPlaybackEverConfirmed,
                nativeMediaTitle.isNotBlank(),
                nativeMetadataMatchesExpected(),
            )
        ) {
            return false
        }
        armNativeOutputGate("unexpected-route-replacement")
        postMute()
        try {
            mediaSession?.pause()
        } catch (error: Throwable) {
            Log.w(TAG, "pausing an unexpected route replacement failed", error)
        }
        Log.w(
            TAG,
            "paused unexpected WebView route replacement title=" + nativeMediaTitle +
                " expected=" + expectedMediaTitle,
        )
        return true
    }

    /** Restores the browser surface size right after the view is created. */
    private fun useDesktopPlayerViewport(session: GeckoSession) {
        ProtectedBrowser.desktop(session)
        mobileLoginViewport = false
    }

    /** Restores the mobile viewport the login page expects. */
    private fun useMobileLoginViewport(session: GeckoSession) {
        ProtectedBrowser.desktop(session)
        mobileLoginViewport = true
    }

    /** Keeps the browser able to continue audio while the app is in the background. */
    private fun allowBackgroundMedia(session: GeckoSession) {
        session.settings.suspendMediaWhenInactive = false
    }

    /** Suspends media work while the page is not playing. */
    private fun suspendInactiveMedia(session: GeckoSession) {
        session.settings.suspendMediaWhenInactive = true
    }
    // ---------------------------------------------------------------------------------------
    // Engine attachment and surfaces
    // ---------------------------------------------------------------------------------------

    /** Hides the browser surface and reports whether it was showing. */
    fun hideBrowser(): Boolean = ProtectedBrowser.dismiss()

    /** Attaches the engine surface to [activity], creating the runtime and session on first use. */
    fun attach(activity: Activity) {
        if (SpicyIdle.deferAttach(activity)) return
        if (geckoView != null && hostActivityState == activity) return
        if (geckoView != null) detachSurface()
        hostActivityState = activity
        try {
            val runtime = geckoRuntime ?: createRuntime(activity.applicationContext).also {
                geckoRuntime = it
            }
            val existing = geckoSession
            val session = existing ?: run {
                val builder = GeckoSessionSettings.Builder()
                    .usePrivateMode(false)
                    .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
                    .allowJavascript(true)
                    .suspendMediaWhenInactive(true)
                    .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
                    .useTrackingProtection(false)
                PlaybackAccounts.configureBrowser(builder)
                GeckoSession(builder.build()).also {
                    geckoSession = it
                    configureSession(it)
                }
            }
            val view = GeckoView(activity)
            view.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            view.setSession(session)
            val decor = activity.window.decorView
            if (decor is ViewGroup) {
                decor.addView(view)
            } else {
                activity.addContentView(view, view.layoutParams)
            }
            geckoView = view
            createReturnToAppControl(activity)
            if (browserVisible) showBrowserSurface() else hideBrowserSurface()
            if (existing == null) {
                setStatus("Starting WebView engine")
                session.open(runtime)
                installAdBlocker(runtime) { installBridge(runtime, session) }
                setStatus("Preparing WebView extensions")
            } else {
                ResourceBrowser.setActive(session, true)
                session.setFocused(browserVisible)
                if (browserVisible && !ownsPlayback) {
                    setStatus("Recovering WebView surface")
                    session.reload()
                }
                setStatus(if (canPlay) "Spotify web player ready" else "WebView session restored")
                Log.d(TAG, "Reattached the existing WebView session to a new Activity surface")
            }
            startPolling()
        } catch (error: Throwable) {
            setStatus("WebView engine failed", error.message ?: error.javaClass.simpleName)
            Log.e(TAG, "attach failed", error)
            release()
        }
    }

    private fun createRuntime(context: Context): GeckoRuntime {
        persistentCacheEnabled = isSpotifyPlaybackCacheEnabled(context)
        connectionCushionStatusState = if (persistentCacheEnabled) {
            "Persistent WebView cache enabled"
        } else {
            "Persistent WebView cache disabled"
        }
        // The engine's disk cache gets half of the web share of the storage limit (see
        // StorageBudget); the sweep trims the files beyond the whole share.
        val diskCacheKb = com.music.spotui.cache.StorageBudget.browserCacheKb(
            com.music.spotui.cache.CacheSettings.limitBytes(context),
        )
        val config = """
            prefs:
              browser.cache.disk.enable: $persistentCacheEnabled
              browser.cache.memory.enable: true
              browser.cache.memory.capacity: 8192
              image.mem.surfacecache.max_size_kb: 16384
              image.mem.surfacecache.min_expiration_ms: 15000
              browser.cache.disk.smart_size.enabled: false
              browser.cache.disk.capacity: $diskCacheKb
              browser.sessionhistory.max_total_viewers: 0
              network.prefetch-next: false
              network.dns.disablePrefetch: true
              network.predictor.enabled: false
              fission.autostart: false
              fission.webContentIsolationStrategy: 0
              dom.ipc.processCount: 1
              dom.ipc.processCount.webIsolated: 1
              dom.ipc.processPrelaunch.enabled: false
              dom.ipc.keepProcessesAlive.web: 0
              dom.ipc.keepProcessesAlive.webIsolated: 0
              dom.ipc.processCount.extension: 1
              dom.ipc.processPrelaunch.fission.number: 0
              dom.serviceWorkers.enabled: false
        """.trimIndent() + "\n"
        val configFile = File(context.filesDir, RUNTIME_CONFIG_FILE)
        return try {
            if (!configFile.exists() || configFile.readText() != config) {
                configFile.writeText(config)
            }
            val settings = GeckoRuntimeSettings.Builder()
                .locales(arrayOf(Lang.tag()))
                .configFilePath(configFile.absolutePath)
                .apply { remoteDebuggingEnabled(false) }
                .build() as GeckoRuntimeSettings
            GeckoRuntime.create(FirefoxEngineRuntime.runtimeContext(context), settings)
        } catch (error: Throwable) {
            Log.e(TAG, "Unable to prepare WebView cache config; using English WebView runtime fallback", error)
            val settings = GeckoRuntimeSettings.Builder()
                .locales(arrayOf(Lang.tag()))
                .apply { remoteDebuggingEnabled(false) }
                .build() as GeckoRuntimeSettings
            GeckoRuntime.create(FirefoxEngineRuntime.runtimeContext(context), settings)
        }
    }

    /** Removes the engine surface from [activity] without closing the shared session. */
    fun detach(activity: Activity) {
        if (hostActivityState != activity) return
        detachSurface()
    }

    private fun detachSurface() {
        geckoView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.releaseSession()
        }
        returnToAppControl?.let { control ->
            (control.parent as? ViewGroup)?.removeView(control)
        }
        returnToAppControl = null
        geckoView = null
        hostActivityState = null
    }

    /** Restores the host activity once it is back in front with the surface attached. */
    fun onHostStarted(activity: Activity) {
        val session = geckoSession
        if (hostActivityState != activity || browserParkedForNativePlayback || session == null) return
        ResourceBrowser.setActive(session, true)
        session.setFocused(browserVisible)
    }

    fun onHostStopped(activity: Activity) = Unit

    fun showSpotifyLogin() {
        ProtectedBrowser.open()
        FirefoxEngineRuntime.wake()
        val session = geckoSession
        if (session == null) {
            setStatus("WebView engine unavailable", "Open the app once before signing in")
            return
        }
        if (!browserShownForLogin) {
            browserShownForLogin = true
            useMobileLoginViewport(session)
            showBrowserSurface()
            val uri = currentDocumentUri
            if (!uri.startsWith(SPOTIFY_HOME) && !uri.startsWith("https://accounts.spotify.com/")) {
                clearHandoffGuard()
                ResourceBrowser.setActive(session, true)
                session.setFocused(true)
                session.loadUri(SPOTIFY_LOGIN)
            }
        }
        setStatus("Opening secure Spotify sign-in in WebView")
        hostActivityState?.let { showToastOnce(it, "Spotify sign-in stays in WebView") }
    }

    private fun showBrowserSurface() {
        if (!ProtectedBrowser.allowShow()) return
        SpicyIdle.wake()
        ResourceBrowser.restoreSurface()
        browserVisible = true
        geckoView?.post { ProtectedBrowser.sync() }
    }

    private fun hideBrowserSurface() {
        val view = geckoView ?: return
        view.post { ProtectedBrowser.sync() }
        returnToAppControl?.post { ProtectedBrowser.sync() }
    }

    private fun createReturnToAppControl(activity: Activity) {
        ProtectedBrowser.install(activity)
    }

    // ---------------------------------------------------------------------------------------
    // Session delegates
    // ---------------------------------------------------------------------------------------

    private fun configureSession(session: GeckoSession) {
        ProtectedBrowser.desktop(session)
        session.setProgressDelegate(
            object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    currentDocumentUri = url
                    pageReadyState = false
                    controlsAvailable = false
                    if (browserParkedForNativePlayback) {
                        enforceParkedDocument(session, url)
                        setStatus("Firefox parked for local playback")
                        return
                    }
                    if (correctStaleRestoredDocument(session, url)) {
                        setStatus("Restoring Firefox Spotify page")
                        return
                    }
                    dispatchedPreparedTransition = null
                    if (url.startsWith("https://accounts.spotify.com/")) {
                        if (browserShownForLogin) useMobileLoginViewport(session)
                        loginStateKnown = true
                        loginRequired = true
                        authenticated = false
                    }
                    updateReadiness()
                    setStatus(
                        if (browserParkedForNativePlayback && url == NATIVE_HANDOFF_URI) {
                            "Firefox parked for local playback"
                        } else {
                            "Loading Spotify page"
                        },
                    )
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    pageReadyState = SpotifyPlaybackGuard.isSpotifyPageReady(
                        success,
                        browserParkedForNativePlayback,
                        currentDocumentUri,
                    )
                    when {
                        browserParkedForNativePlayback -> setStatus("Firefox parked for local playback")
                        success -> {
                            if (restoredDocumentUri.isBlank() || currentDocumentUri != NATIVE_HANDOFF_URI) {
                                if (!browserShownForLogin || !loginRequired) {
                                    setStatus(
                                        if (authenticated && controlsAvailable) {
                                            "Spotify web player ready"
                                        } else {
                                            "Spotify page loaded — waiting for player"
                                        },
                                    )
                                } else {
                                    setStatus("Use your Spotify password — email-code sign-in is temporary")
                                }
                            } else {
                                setStatus("Restoring Firefox Spotify page")
                            }
                        }
                        else -> setStatus("Spotify page failed")
                    }
                    onStateChangedCallback?.invoke()
                }
            },
        )
        ResourceBrowser.setActive(session, true)
        session.setFocused(false)
        session.setPriorityHint(1)
        session.setNavigationDelegate(
            object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(
                    session: GeckoSession,
                    request: GeckoSession.NavigationDelegate.LoadRequest,
                ): GeckoResult<AllowOrDeny>? {
                    ProtectedBrowser.desktop(session)
                    return null
                }

                override fun onLocationChange(
                    session: GeckoSession,
                    url: String,
                    permissions: MutableList<GeckoSession.PermissionDelegate.ContentPermission>?,
                    hasUserGesture: Boolean?,
                ) {
                    val address = url
                    currentDocumentUri = address
                    pageReadyState = !browserParkedForNativePlayback && address.startsWith(SPOTIFY_HOME)
                    if (browserParkedForNativePlayback) {
                        enforceParkedDocument(session, address)
                        Log.d(TAG, "location=$url userGesture=$hasUserGesture (native playback parked)")
                        return
                    }
                    if (correctStaleRestoredDocument(session, address)) {
                        Log.w(TAG, "stale parked document committed after Spotify restore")
                        return
                    }
                    if (address.startsWith(SPOTIFY_ORIGIN) || address.startsWith("https://accounts.spotify.com/")) {
                        clearRestoredDocumentCorrection()
                    }
                    val match = spotifyRoutePattern.find(address)
                    if (requestedPageMatches(match?.groupValues?.getOrNull(1), match?.groupValues?.getOrNull(2))) {
                        navigationFallback?.let { mainHandler.removeCallbacks(it) }
                        navigationFallback = null
                    }
                    if (address.startsWith("https://accounts.spotify.com/")) {
                        loginStateKnown = true
                        loginRequired = true
                        authenticated = false
                        updateReadiness()
                    }
                    Log.d(TAG, "location=$url userGesture=$hasUserGesture")
                }
            },
        )
        session.setPermissionDelegate(
            object : GeckoSession.PermissionDelegate {
                override fun onContentPermissionRequest(
                    session: GeckoSession,
                    permission: GeckoSession.PermissionDelegate.ContentPermission,
                ): GeckoResult<Int> {
                    val decision = if (permission.permission == 4 || permission.permission == 5 ||
                        permission.permission == 6
                    ) {
                        1
                    } else {
                        2
                    }
                    Log.d(TAG, "content permission=${permission.permission} decision=$decision")
                    return GeckoResult.fromValue(decision)
                }
            },
        )
        session.setMediaSessionDelegate(
            object : MediaSession.Delegate {
                override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
                    if (ProtectedSpotify.suppressBrowser(mediaSession, false)) return
                    activeGeckoMediaSession = mediaSession
                }

                override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
                    if (activeGeckoMediaSession != mediaSession) return
                    if (completeVerifiedNativeEndpoint(mediaSession)) {
                        onStateChangedCallback?.invoke()
                        return
                    }
                    val audible = exactPlaybackEverConfirmed && isPlaying && isAudible
                    if (isSeekDecoderTransitionActive()) {
                        activeGeckoMediaSession = null
                        rawBrowserPlaying = false
                        Log.d(TAG, "holding Spotify state through seek decoder deactivation")
                        return
                    }
                    if (shouldIgnoreInitialNativeTerminalCallback(audible)) {
                        holdFirefoxStartupMuteThroughDecoderReplacement("deactivated")
                        Log.d(TAG, "ignoring transient Gecko deactivation during verified startup")
                        return
                    }
                    activeGeckoMediaSession = null
                    rawBrowserPlaying = false
                    if (audible) {
                        isPlayingState = false
                        isAudibleState = false
                        freezeVerifiedProgress()
                        scheduleUnexpectedStopRecovery("media-session-deactivated", true)
                    }
                }

                override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                    if (ProtectedSpotify.suppressBrowser(mediaSession, true)) return
                    if (shouldIgnoreStaleShufflePlay(mediaSession)) {
                        try {
                            mediaSession.pause()
                        } catch (_: Throwable) {
                        }
                        recoverBrowserAuthoritativeShuffleSuccessor()
                        onStateChangedCallback?.invoke()
                        return
                    }
                    gateUnverifiedNativeSuccessorAtStart()
                    activeGeckoMediaSession = mediaSession
                    nativePlayGeneration += 1
                    rawBrowserPlaying = true
                    Log.d(TAG, "Gecko MediaSession onPlay title=$nativeMediaTitle artist=$nativeMediaArtist")
                    if (SpotifyPlaybackGuard.shouldSuppressUnownedNativeMedia(
                            rawBrowserPlaying,
                            ownsPlayback,
                            browserVisible,
                        )
                    ) {
                        postMute()
                        try {
                            mediaSession.pause()
                        } catch (_: Throwable) {
                        }
                        Log.w(TAG, "paused hidden unowned Firefox media during native playback")
                        onStateChangedCallback?.invoke()
                        return
                    }
                    if (!holdNativeAdvertisementIfPresent()) {
                        val previousPhase = nativeOutputGatePhase
                        nativeOutputGatePhase = SpotifyPlaybackGuard.onGuardedNativeBootstrapPlay(
                            nativeOutputGatePhase,
                            playbackRequestedState,
                            ownsPlaybackState,
                            browserVisible,
                            bridgeOutputSilenced,
                        )
                        if (nativeOutputGatePhase != previousPhase) {
                            Log.d(TAG, "observed muted Firefox bootstrap decoder generation=$nativePlayGeneration")
                        }
                        if (!completeVerifiedEndpointBeforeAutoplay(mediaSession)) {
                            if (!suppressVerifiedRouteReplacementAtNativeStart(mediaSession)) {
                                confirmMetadataBackedPlayback()
                                observeExactNativePlay()
                                scheduleMismatchedMediaSuppression(mediaSession)
                            }
                        }
                    }
                    onStateChangedCallback?.invoke()
                }

                override fun onMetadata(
                    session: GeckoSession,
                    mediaSession: MediaSession,
                    meta: MediaSession.Metadata,
                ) {
                    val title = meta.title ?: ""
                    val artist = meta.artist ?: ""
                    if (shouldIgnoreStaleShuffleMetadata(title, artist, mediaSession)) {
                        try {
                            mediaSession.pause()
                        } catch (_: Throwable) {
                        }
                        onStateChangedCallback?.invoke()
                        return
                    }
                    nativeMediaTitle = title
                    nativeMediaArtist = artist
                    if (holdNativeAdvertisementIfPresent()) {
                        onStateChangedCallback?.invoke()
                        return
                    }
                    if (completeVerifiedEndpointBeforeAutoplay(mediaSession)) {
                        onStateChangedCallback?.invoke()
                        return
                    }
                    confirmMetadataBackedPlayback()
                    if (rawBrowserPlaying) observeExactNativePlay()
                    scheduleMismatchedMediaSuppression(mediaSession)
                }

                override fun onPositionState(
                    session: GeckoSession,
                    mediaSession: MediaSession,
                    state: MediaSession.PositionState,
                ) {
                    nativeDurationMs = (state.duration * 1000.0).toLong().coerceAtLeast(0L)
                    nativePositionMs = (state.position * 1000.0).toLong().coerceAtLeast(0L)
                    confirmSeekDecoderPosition(nativePositionMs, "native")
                    confirmResumeSeek(mediaSession, nativePositionMs)
                    if (nativeMetadataMatchesExpected()) {
                        reconcileNativeVerifiedProgress(nativePositionMs, nativeDurationMs)
                        SpicyStreamClock.sample(mediaSession, nativePositionMs, nativeDurationMs)
                        confirmMetadataBackedPlayback()
                        observeStableFirstDecoderProgress()
                        completeVerifiedNativeEndpoint(mediaSession)
                    }
                }

                override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
                    if (activeGeckoMediaSession != mediaSession) {
                        Log.d(TAG, "ignoring pause from stale Gecko MediaSession")
                        return
                    }
                    if (completeVerifiedNativeEndpoint(mediaSession)) {
                        onStateChangedCallback?.invoke()
                        return
                    }
                    if (!playbackRequestedState || isPlaying) {
                        if (isSeekDecoderTransitionActive()) {
                            rawBrowserPlaying = false
                            Log.d(TAG, "ignoring transient Gecko pause during Spotify seek")
                            return
                        }
                        val audible = exactPlaybackEverConfirmed && isPlaying && isAudible
                        if (shouldIgnoreInitialNativeTerminalCallback(audible)) {
                            holdFirefoxStartupMuteThroughDecoderReplacement("pause")
                            Log.d(TAG, "ignoring transient Gecko pause during verified startup")
                            return
                        }
                        cancelVerifiedNativeEndGuard()
                        isPlayingState = false
                        isAudibleState = false
                        rawBrowserPlaying = false
                        freezeVerifiedProgress()
                        scheduleUnexpectedStopRecovery("media-session-pause", audible)
                        onStateChangedCallback?.invoke()
                        return
                    }
                    rawBrowserPlaying = false
                    if (nativeOutputGatePhase == SpotifyPlaybackGuard.NativeOutputGatePhase.WAITING_FOR_FIRST_TERMINAL) {
                        holdFirefoxStartupMuteThroughDecoderReplacement("unverified-pause")
                    }
                    Log.d(TAG, "ignoring terminal Gecko pause while Spotify route is unverified")
                }

                override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
                    if (activeGeckoMediaSession != mediaSession) {
                        Log.d(TAG, "ignoring stop from stale Gecko MediaSession")
                        return
                    }
                    if (completeVerifiedNativeEndpoint(mediaSession)) {
                        onStateChangedCallback?.invoke()
                        return
                    }
                    if (!playbackRequestedState || isPlaying) {
                        if (isSeekDecoderTransitionActive()) {
                            rawBrowserPlaying = false
                            Log.d(TAG, "ignoring transient Gecko stop during Spotify seek")
                            return
                        }
                        val audible = exactPlaybackEverConfirmed && isPlaying && isAudible
                        if (shouldIgnoreInitialNativeTerminalCallback(audible)) {
                            holdFirefoxStartupMuteThroughDecoderReplacement("stop")
                            Log.d(TAG, "ignoring transient Gecko stop during verified startup")
                            return
                        }
                        cancelVerifiedNativeEndGuard()
                        cancelInitialBridgeUnmute(false)
                        isPlayingState = false
                        isAudibleState = false
                        rawBrowserPlaying = false
                        freezeVerifiedProgress()
                        scheduleUnexpectedStopRecovery("media-session-stop", audible)
                        onStateChangedCallback?.invoke()
                        return
                    }
                    rawBrowserPlaying = false
                    if (nativeOutputGatePhase == SpotifyPlaybackGuard.NativeOutputGatePhase.WAITING_FOR_FIRST_TERMINAL) {
                        holdFirefoxStartupMuteThroughDecoderReplacement("unverified-stop")
                    }
                    Log.d(TAG, "ignoring terminal Gecko stop while Spotify route is unverified")
                }
            },
        )
    }

    // ---------------------------------------------------------------------------------------
    // Extension installation
    // ---------------------------------------------------------------------------------------

    private fun installBridge(runtime: GeckoRuntime, session: GeckoSession) {
        runtime.webExtensionController.ensureBuiltIn(BRIDGE_URI, BRIDGE_ID).accept(
            { extension ->
                if (extension == null) {
                    setStatus("Spotify control bridge unavailable", "WebView returned no extension")
                    return@accept
                }
                bridgeExtension = extension
                extension.setMessageDelegate(BridgeMessageDelegate, NATIVE_APP)
                session.webExtensionController.setMessageDelegate(extension, BridgeMessageDelegate, NATIVE_APP)
                session.webExtensionController.setTabDelegate(
                    extension,
                    object : WebExtension.SessionTabDelegate {
                        override fun onUpdateTab(
                            requestedExtension: WebExtension,
                            requestedSession: GeckoSession,
                            details: WebExtension.UpdateTabDetails,
                        ): GeckoResult<AllowOrDeny> {
                            val allowed = SpotifyPlaybackGuard.shouldAllowBridgeTabUpdate(
                                WebExtensionController.BRIDGE_ID,
                                requestedExtension.id,
                                requestedSession == session,
                                details.muted,
                                details.active,
                                details.autoDiscardable,
                                details.highlighted,
                                details.pinned,
                                details.url,
                            )
                            Log.d(
                                "SpotifyWebPlayer",
                                "bridge tab update muted=${details.muted} allowed=$allowed extension=${requestedExtension.id}",
                            )
                            return GeckoResult.fromValue(if (allowed) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
                        }
                    },
                )
                val version = extension.metaData.version
                setStatus("Spotify control bridge $version installed")
                Log.i(TAG, "Spotify control bridge version=$version installed")
                session.loadUri(requestedPlaybackUriOrNull() ?: SPOTIFY_HOME)
            },
            { error ->
                val message = error?.message ?: "unknown WebView extension error"
                setStatus("Spotify control bridge unavailable", message)
                Log.e(TAG, "bridge install failed: $message", error)
            },
        )
    }

    private fun installAdBlocker(runtime: GeckoRuntime, onComplete: () -> Unit) {
        val controller = runtime.webExtensionController
        controller.setPromptDelegate(
            object : WebExtensionController.PromptDelegate {
                private fun isAllowed(extension: WebExtension): Boolean = extension.id == UBLOCK_ID

                private fun decision(extension: WebExtension): GeckoResult<AllowOrDeny> =
                    GeckoResult.fromValue(if (isAllowed(extension)) AllowOrDeny.ALLOW else AllowOrDeny.DENY)

                override fun onInstallPromptRequest(
                    extension: WebExtension,
                    permissions: Array<String>,
                    origins: Array<String>,
                    dataCollectionPermissions: Array<String>,
                ): GeckoResult<WebExtension.PermissionPromptResponse> = GeckoResult.fromValue(
                    WebExtension.PermissionPromptResponse(isAllowed(extension), false, false),
                )

                override fun onUpdatePrompt(
                    currentlyInstalled: WebExtension,
                    newPermissions: Array<String>,
                    newOrigins: Array<String>,
                    newDataCollectionPermissions: Array<String>,
                ): GeckoResult<AllowOrDeny> = decision(currentlyInstalled)

                override fun onOptionalPrompt(
                    extension: WebExtension,
                    permissions: Array<String>,
                    origins: Array<String>,
                    dataCollectionPermissions: Array<String>,
                ): GeckoResult<AllowOrDeny> = decision(extension)
            },
        )
        controller.list().accept(
            { extensions -> installAdBlockerInventory(extensions, controller, onComplete) },
            { error -> finishAdBlocker(onComplete, "uBlock Origin inventory failed", error) },
        )
    }

    private fun installAdBlockerInventory(
        extensions: List<WebExtension>?,
        controller: WebExtensionController,
        onComplete: () -> Unit,
    ) {
        val existing = extensions?.firstOrNull { it.id == UBLOCK_ID }
        if (existing == null) {
            installBundledAdBlocker(controller, onComplete, "uBlock Origin install failed")
            return
        }
        if (shouldResetUBlockDefaults()) {
            adBlockerStatusState = "Resetting uBlock Origin 1.73.0 default filters and cosmetic parsing"
            controller.uninstall(existing).accept(
                { installBundledAdBlocker(controller, onComplete, "uBlock Origin replacement install failed") },
                { error -> finishAdBlocker(onComplete, "uBlock Origin ${existing.metaData.version} ready; replacement uninstall failed", error) },
            )
            return
        }
        if (SpotifyPlaybackGuard.shouldUpgradeBundledExtension(existing.metaData.version, BUNDLED_UBLOCK_VERSION)) {
            adBlockerStatusState = "Updating uBlock Origin ${existing.metaData.version} to $BUNDLED_UBLOCK_VERSION"
            controller.uninstall(existing).accept(
                { installBundledAdBlocker(controller, onComplete, "uBlock Origin replacement install failed") },
                { error -> finishAdBlocker(onComplete, "uBlock Origin ${existing.metaData.version} ready; replacement uninstall failed", error) },
            )
            return
        }
        if (!existing.metaData.enabled) {
            controller.enable(existing, 2).accept(
                { extension -> finishAdBlocker(onComplete, "uBlock Origin ${extension?.metaData?.version ?: ""} ready".trim()) },
                { error -> finishAdBlocker(onComplete, "uBlock Origin enable failed", error) },
            )
            return
        }
        finishAdBlocker(onComplete, "uBlock Origin ${existing.metaData.version} ready")
    }

    private fun installBundledAdBlocker(
        controller: WebExtensionController,
        onComplete: () -> Unit,
        failureText: String,
    ) {
        controller.install(UBLOCK_URI, "install-from-file").accept(
            { extension -> finishAdBlockerInstall(controller, onComplete, extension) },
            { error -> finishAdBlocker(onComplete, failureText, error) },
        )
    }

    private fun finishAdBlockerInstall(
        controller: WebExtensionController,
        onComplete: () -> Unit,
        extension: WebExtension?,
    ) {
        if (extension == null) {
            finishAdBlocker(onComplete, "uBlock Origin install returned no extension")
            return
        }
        val version = extension.metaData.version
        if (version != BUNDLED_UBLOCK_VERSION) {
            finishAdBlocker(onComplete, "uBlock Origin install returned $version; expected $BUNDLED_UBLOCK_VERSION")
            return
        }
        markUBlockDefaultsReset()
        if (extension.metaData.enabled) {
            finishAdBlocker(onComplete, "uBlock Origin $version ready")
            return
        }
        controller.enable(extension, 2).accept(
            { enabled -> finishAdBlocker(onComplete, "uBlock Origin ${enabled?.metaData?.version ?: version} ready") },
            { error -> finishAdBlocker(onComplete, "uBlock Origin $version enable failed", error) },
        )
    }

    private fun finishAdBlocker(onComplete: () -> Unit, text: String, error: Throwable? = null) {
        adBlockerStatusState = text
        if (error == null) {
            Log.d(TAG, text)
        } else {
            Log.w(TAG, text, error)
        }
        onComplete()
    }

    private fun markUBlockDefaultsReset() {
        hostActivityState?.let(FirefoxEngineRuntime::markUBlockDefaultsReset)
    }

    private fun shouldResetUBlockDefaults(): Boolean {
        val activity = hostActivityState ?: return true
        return FirefoxEngineRuntime.shouldResetUBlockDefaults(activity)
    }

    /** Receives extension messages from the bundled page bridge. */
    private object BridgeMessageDelegate : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            bridgePort?.disconnect()
            bridgePort = port
            bridgeConnected = true
            Log.d(TAG, "native control port connected name=${port.name}")
            port.setDelegate(
                object : WebExtension.PortDelegate {
                    override fun onPortMessage(message: Any?, port: WebExtension.Port) {
                        val json = when (message) {
                            is JSONObject -> message
                            is String -> try {
                                JSONObject(message)
                            } catch (_: Throwable) {
                                null
                            }
                            else -> null
                        } ?: return
                        handleBridgeJson(json)
                    }
                },
            )
            updateReadiness()
            setStatus("Spotify control bridge connected")
            dispatchPendingCommand()
            dispatchPreparedTransition()
            dispatchRequestedSpotifyShuffleMode()
        }

        override fun onMessage(
            nativeApp: String,
            message: Any?,
            sender: WebExtension.MessageSender,
        ): GeckoResult<Any?>? {
            val json = when (message) {
                is JSONObject -> message
                is String -> try {
                    JSONObject(message)
                } catch (_: Throwable) {
                    null
                }
                else -> null
            } ?: return null
            return handleBridgeJson(json)
        }
    }
    // ---------------------------------------------------------------------------------------
    // Bridge messages
    // ---------------------------------------------------------------------------------------

    private fun requestAuthCookies() {
        val port = bridgePort ?: return
        authCookiesCaptured = true
        authCookiesRequestedTick = 0
        Log.i(TAG, "AUTH mint request sent to bridge")
        port.postMessage(JSONObject().put("type", "auth-cookies-request"))
    }

    private fun handleBridgeJson(json: JSONObject): GeckoResult<Any?>? {
        if (SpicyStreamClock.consume(json)) return GeckoResult.fromValue(null)
        DrmareBrowser.accept(json)
        return when (json.optString("type")) {
            "tab-mute-state" -> handleTabMuteState(json)
            "state" -> handleStateMessage(json)
            "playback-ended" -> handlePlaybackEnded(json)
            "shuffle-mode-unavailable" -> handleShuffleModeUnavailable(json)
            "context-successor" -> handleContextSuccessor(json)
            "ad-guard-detected" -> {
                spotifyAdGuardStatusState = "SpotUI Ad Guard 1.0 blocking advertisement"
                Log.i(TAG, "Spotify ad guard detected rendered advertisement")
                mainHandler.post { onStateChangedCallback?.invoke() }
                GeckoResult.fromValue(JSONObject().put("ok", true))
            }
            "ad-guard-cleared" -> {
                spotifyAdGuardStatusState = "SpotUI Ad Guard 1.0 ready • last ad cleared"
                Log.i(
                    TAG,
                    "Spotify ad guard cleared advertisement actions=${json.optInt("actionCount")} " +
                        "elapsedMs=${json.optLong("elapsedMs")}",
                )
                mainHandler.post { onStateChangedCallback?.invoke() }
                GeckoResult.fromValue(JSONObject().put("ok", true))
            }
            "ad-guard-action" -> handleAdGuardAction(json)
            "bridge-ready" -> handleBridgeReady(json)
            "command-result" -> handleCommandResult(json)
            "auth-cookies" -> handleAuthCookies(json)
            else -> GeckoResult.fromValue(null)
        }
    }

    private fun handleTabMuteState(json: JSONObject): GeckoResult<Any?> {
        val ok = json.optBoolean("ok")
        val supported = !json.has("supported") || json.optBoolean("supported", true)
        val requestedMuted = json.optBoolean("requestedMuted")
        val muted: Boolean? = if (json.isNull("muted")) null else json.optBoolean("muted")
        val reportedKind = json.optString("routeKind")
        val reportedId = json.optString("routeId")
        val reason = json.optString("reason")
        val generation = json.optLong("generation")
        val attempt = json.optInt("attempt")
        val transaction = json.optString("transaction")
        val key = "$reportedKind:$reportedId"
        if (supported && ok && muted == requestedMuted) {
            tabAudioMuted = requestedMuted
            tabAudioGateKey = if (requestedMuted) key else ""
        }
        if (supported && reason == "verified-startup") {
            if (SpotifyPlaybackGuard.shouldOpenTabOutputFromAck(
                    ok,
                    requestedMuted,
                    muted,
                    playbackRequestedState,
                    ownsPlaybackState,
                    browserVisible,
                    lastRequestedKind,
                    lastRequestedTrack,
                    reportedKind,
                    reportedId,
                    routeKindState,
                    routeIdState,
                    currentItemKindState,
                    currentItemIdState,
                    nativeMetadataMatchesExpected(),
                    tabUnmuteLifecycleGeneration,
                    nativePlayGeneration,
                    generation,
                )
            ) {
                initialBridgeUnmuteDeliveredKey = key
                nativeOutputGatePhase = SpotifyPlaybackGuard.NativeOutputGatePhase.OPEN
                tabUnmuteInFlightKey = ""
                tabUnmuteInFlightSince = 0L
                tabUnmuteRetry?.let { mainHandler.removeCallbacks(it) }
                tabUnmuteRetry = null
                lastHandledTabUnmuteFailure = ""
                Log.d(TAG, "verified WebView tab output opened item=$key generation=$generation")
            }
            Log.d(
                TAG,
                "WebView tab mute ack ok=$ok supported=$supported requested=$requestedMuted actual=$muted " +
                    "item=$key generation=$generation attempt=$attempt reason=$reason detail=${json.optString("detail")}",
            )
            return GeckoResult.fromValue(JSONObject().put("ok", true))
        }
        if (supported && !requestedMuted && reason == "verified-startup") {
            if (ok && muted == false) postMute()
            handleTabUnmuteFailure(reportedKind, reportedId, generation, attempt, transaction, "tab-mute-state")
        }
        Log.d(
            TAG,
            "WebView tab mute ack ok=$ok supported=$supported requested=$requestedMuted actual=$muted " +
                "item=$key generation=$generation attempt=$attempt reason=$reason detail=${json.optString("detail")}",
        )
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    private fun handlePlaybackEnded(json: JSONObject): GeckoResult<Any?> {
        val endedId = json.optString("routeId")
        val endedKind = json.optString("routeKind", "track")
        val handoffGuarded = json.optBoolean("handoffGuarded", false)
        val contextAutoNext = json.optBoolean("contextAutoNext", false) && canContinuePreparedSpotifyContext()
        if (!SpotifyPlaybackGuard.shouldAdvanceCompletion(endedId, silentPrefetchTrack)) {
            Log.d(TAG, "silent Spotify prefetch ended id=$endedId; suppressing queue advance")
            isPlayingState = false
            isAudibleState = false
            mainHandler.post { stopSilentPrefetch() }
            return GeckoResult.fromValue(JSONObject().put("ok", true))
        }
        val completed = completion(endedKind, endedId)
        // Untagged events from a previous occurrence must not end a replay near its start.
        val duration = durationState.takeIf { it > 0L } ?: expectedMediaDurationMs
        // An unknown duration cannot place a repeated track near its start, so the end counts.
        val atEnd = duration <= 0L || positionState >= duration - minOf(2000L, duration / 5L)
        if (completed != null && endedId.isNotBlank() && (!repeatedRoute || atEnd)) {
            cancelVerifiedNativeEndGuard()
            cancelInitialBridgeUnmute(false)
            endedHandledForRequest = "$endedKind:$endedId"
            guardedNativeHandoff = false
            playbackRequestedState = false
            isPlayingState = false
            postMute()
            if (SpotifyPlaybackGuard.completionHandoff(handoffGuarded) ==
                SpotifyPlaybackGuard.CompletionHandoff.ADVANCE
            ) {
                isAudibleState = false
                if (contextAutoNext) {
                    guardedNativeHandoff = false
                    if (spotifyShuffleMode.isEnabled()) {
                        val prepared = preparedTransition
                        if (prepared != null && prepared.startsWith("shuffle:")) {
                            markShuffleTransportTransition(endedId)
                        }
                    }
                    Log.d(TAG, "official Spotify media ended id=$endedId; context transport retained")
                } else {
                    rawBrowserPlaying = false
                    guardedNativeHandoff = true
                    Log.d(TAG, "official Spotify media ended id=$endedId with guarded handoff")
                }
                postPlaybackEnded(completed)
            } else {
                playbackEndWaitingForPause = completed
                pendingCommand = JSONObject().put("type", "pause")
                Log.w(TAG, "Spotify end id=$endedId was not pause-guarded; deferring queue advance")
                mainHandler.post {
                    dispatchPendingCommand()
                    onStateChangedCallback?.invoke()
                }
            }
            lastRequestedTrack = null
            lastRequestedKind = null
            lastSuppressedMismatchedItem = null
        }
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    private fun handleShuffleModeUnavailable(json: JSONObject): GeckoResult<Any?> {
        val requested = SpotifyShuffleMode.fromWireValue(json.optString("requestedMode"))
        val actual = SpotifyShuffleMode.fromWireValue(json.optString("actualMode"))
        if (actual != SpotifyShuffleMode.UNKNOWN) {
            spotifyShuffleModeState = actual
        }
        if (requestedSpotifyShuffleMode == requested) {
            requestedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        }
        lastDispatchedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        Log.w(TAG, "Spotify shuffle mode unavailable requested=$requested actual=$actual")
        mainHandler.post { onStateChangedCallback?.invoke() }
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    private fun handleContextSuccessor(json: JSONObject): GeckoResult<Any?> {
        val previousId = json.optString("previousId")
        val nextId = json.optString("id")
        val mode = SpotifyShuffleMode.fromWireValue(json.optString("shuffleMode"))
        val expectedPrevious = shuffleTransitionPreviousId ?: lastRequestedTrack
        val inContext = activeSpotifyPlaybackContext() != null
        val acceptable = ownsPlaybackState && !browserVisible && mode.isEnabled() &&
            spotifyShuffleMode.isEnabled() && inContext &&
            spotifyIdPattern.matches(previousId) && spotifyIdPattern.matches(nextId) &&
            previousId != nextId && expectedPrevious == previousId &&
            hasPendingShuffleTransportTransition()
        if (acceptable) {
            val successor = ContextSuccessor(
                previousId,
                nextId,
                json.optString("title"),
                json.optString("artist"),
                json.optString("album"),
                json.optString("artwork"),
                (json.optDouble("duration", 0.0) * 1000.0).toLong().coerceAtLeast(0L),
                mode,
                json.optString("reason"),
            )
            mainHandler.post { onContextSuccessorCallback?.invoke(successor) }
        } else {
            Log.w(
                TAG,
                "rejected Spotify context successor previous=$previousId next=$nextId mode=$mode " +
                    "expectedPrevious=$expectedPrevious context=$inContext",
            )
        }
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    private fun handleAdGuardAction(json: JSONObject): GeckoResult<Any?> {
        val action = json.optString("action")
        val ok = json.optBoolean("ok")
        val attempt = json.optInt("attempt")
        spotifyAdGuardStatusState = if (ok) {
            "SpotUI Ad Guard $SPOTIFY_AD_GUARD_VERSION active • $action"
        } else {
            "SpotUI Ad Guard $SPOTIFY_AD_GUARD_VERSION active • waiting"
        }
        Log.i(TAG, "Spotify ad guard action=$action ok=$ok attempt=$attempt")
        mainHandler.post { onStateChangedCallback?.invoke() }
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    private fun handleBridgeReady(json: JSONObject): GeckoResult<Any?> {
        pushStoredAuthCookies()
        hostActivityState?.let { setCrossfadeDurationMs(getCrossfadeMs(it)) }
        val readyUrl = json.optString("url")
        spotifyAdGuardStatusState = "SpotUI Ad Guard $SPOTIFY_AD_GUARD_VERSION ready"
        Log.d(TAG, "content bridge ready url=$readyUrl")
        lastRouteCommandDispatchKey = ""
        dispatchedPreparedTransition = null
        lastDispatchedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        preparedRetryAt = 0L
        restoreRequestedRouteCommand()
        val requestedUri = requestedPlaybackUriOrNull()
        if (requestedUri != null && !isRequestedPlaybackRoute(readyUrl)) {
            mainHandler.post {
                if (requestedUri == requestedPlaybackUriOrNull()) geckoSession?.loadUri(requestedUri)
            }
        } else {
            mainHandler.post { dispatchPendingCommand() }
        }
        mainHandler.post { dispatchPreparedTransition() }
        mainHandler.post { dispatchRequestedSpotifyShuffleMode() }
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    private fun handleCommandResult(json: JSONObject): GeckoResult<Any?> {
        val command = json.optString("command")
        val ok = json.optBoolean("ok")
        val detail = json.optString("detail")
        val id = json.optString("id")
        val generation = json.optLong("generation")
        val key = "$command:$id"
        if (command == "unmute") {
            if (tabUnmuteInFlightKey == "track:$id:$generation" ||
                tabUnmuteInFlightKey == "episode:$id:$generation"
            ) {
                tabUnmuteInFlightKey = ""
                tabUnmuteInFlightSince = 0L
            }
        }
        if (command == "unmute" && SpotifyPlaybackGuard.shouldOpenDomOutputFromAck(
                ok,
                detail,
                playbackRequestedState,
                ownsPlaybackState,
                browserVisible,
                lastRequestedKind,
                lastRequestedTrack,
                id,
                routeKindState,
                routeIdState,
                currentItemKindState,
                currentItemIdState,
                nativeMetadataMatchesExpected(),
                tabUnmuteLifecycleGeneration,
                nativePlayGeneration,
                generation,
            )
        ) {
            val itemKey = "$lastRequestedKind:$lastRequestedTrack"
            initialBridgeUnmuteDeliveredKey = itemKey
            nativeOutputGatePhase = SpotifyPlaybackGuard.NativeOutputGatePhase.OPEN
            bridgeOutputSilenced = false
            tabUnmuteInFlightKey = ""
            tabUnmuteInFlightSince = 0L
            tabUnmuteRetry?.let { mainHandler.removeCallbacks(it) }
            tabUnmuteRetry = null
            lastHandledTabUnmuteFailure = ""
            Log.d(TAG, "verified WebView DOM output opened item=$itemKey generation=$nativePlayGeneration")
        }
        if (!ok && SpotifyPlaybackGuard.isRouteCommand(command) && lastRouteCommandDispatchKey == key) {
            lastRouteCommandDispatchKey = ""
        }
        if (ok && command == "pause" && pendingCommand?.optString("type") == "pause") {
            pendingCommand = null
        }
        if (!ok && command == "unmute") {
            handleTabUnmuteFailure(
                lastRequestedKind ?: "",
                json.optString("id", lastRequestedTrack ?: ""),
                generation,
                json.optInt("attempt"),
                json.optString("transaction"),
                "command-result",
            )
        }
        Log.d(TAG, "command result command=$command id=$id ok=$ok detail=$detail")
        if (ok && (command == "playTrack" || command == "playEpisode") &&
            detail == "already-playing-current-item"
        ) {
            setStatus("Spotify play command accepted")
        }
        if (command == "prepareNext" || command == "prepareShuffleNext") {
            if (ok) {
                connectionCushionStatusState = if (persistentCacheEnabled) {
                    "Persistent WebView cache • next route warmed"
                } else {
                    "Memory cushion • next route warmed"
                }
            } else {
                dispatchedPreparedTransition = null
                preparedRetryAt = SystemClock.elapsedRealtime() + 5000L
                connectionCushionStatusState = if (persistentCacheEnabled) {
                    "Persistent WebView cache • next route waiting for connection"
                } else {
                    "Memory cushion • next route waiting for connection"
                }
            }
        }
        if (command == "setShuffleMode" && !ok) {
            lastDispatchedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
        }
        if (!ok && (command == "shuffleNext" || command == "shufflePrevious")) {
            clearShuffleTransportTransition()
        }
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    /**
     * True while browser playback has a usable token: the separate playback account's token when
     * one is configured, otherwise the token the page minted last, until a minute before it
     * expires.
     */
    private fun browserTokenValid(): Boolean {
        if (PlaybackAccounts.configured()) return PlaybackAccounts.browserTokenValid()
        return System.currentTimeMillis() < pageTokenExpiresAtMs - 60_000L
    }

    private fun handleAuthCookies(json: JSONObject): GeckoResult<Any?> {
        val token = json.optString("accessToken")
        if (token.isEmpty()) {
            Log.w(TAG, "WebView auth-cookies carried no token; native session unchanged")
            authCookiesCaptured = false
        } else {
            // The answer names neither the request it answers nor the account it was minted for,
            // so it cannot be tied to the stored session. It stays with browser playback, and the
            // library session keeps minting its own token from the stored cookie.
            val expires = json.optLong("accessTokenExpirationTimestampMs")
            pageTokenExpiresAtMs = if (expires > 0L) expires else System.currentTimeMillis() + PAGE_TOKEN_FALLBACK_MS
            Log.i(TAG, "Playback browser token kept for browser playback; the library session is unchanged")
            authenticated = true
            loginRequired = false
            authCookiesCaptured = false
        }
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    // ---------------------------------------------------------------------------------------
    // Page state messages
    // ---------------------------------------------------------------------------------------

    private fun handleStateMessage(json: JSONObject): GeckoResult<Any?> {
        if (browserParkedForNativePlayback) {
            pageReadyState = false
            controlsAvailable = false
            rawBrowserPlaying = false
            isPlayingState = false
            isAudibleState = false
            freezeVerifiedProgress()
            return GeckoResult.fromValue(JSONObject().put("ok", true))
        }
        val wasAudible = exactPlaybackEverConfirmed && isPlaying && isAudible
        val url = json.optString("url")
        pageReadyState = url.startsWith(SPOTIFY_HOME)
        controlsAvailable = json.optBoolean("controlsAvailable")
        val reportedLoginRequired = json.optBoolean("loginRequired", !pageReadyState)
        val pageError = json.optBoolean("pageError")
        val playbackError = json.optBoolean("playbackError")
        val documentBlank = json.optBoolean("documentBlank")
        bridgeOutputSilenced = json.optBoolean("outputSilenced", true)
        val pageKind = json.optString("routeKind")
        val pageId = json.optString("routeId")
        observedPageKind = pageKind
        observedPageId = pageId
        val normalized = normalizedRequestedPageRoute(pageKind, pageId)
        routeKindState = normalized?.first ?: ""
        routeIdState = normalized?.second ?: ""
        if (pageReadyState) {
            loginStateKnown = true
            loginRequired = reportedLoginRequired
            authenticated = !reportedLoginRequired
            val spDc = json.optString("spDc")
            if (spDc.isNotEmpty()) {
                hostActivityState?.let { activity ->
                    PlaybackAccounts.cookieFromBrowser(activity, spDc)
                    Log.i(TAG, "Playback browser cookie handled without replacing the primary library session")
                    authCookiesCaptured = true
                }
            }
            if (authCookiesCaptured) {
                authCookiesRequestedTick += 1
                if (authCookiesRequestedTick >= 12) {
                    authCookiesCaptured = false
                    authCookiesRequestedTick = 0
                    if (!browserTokenValid()) requestAuthCookies()
                }
            } else if (!browserTokenValid()) {
                requestAuthCookies()
            }
            if (authenticated && browserShownForLogin) hideBrowser()
        } else if (url.startsWith("https://accounts.spotify.com/")) {
            loginStateKnown = true
            loginRequired = true
            authenticated = false
            authCookiesCaptured = false
        }
        val currentKind = json.optString("currentKind")
        val currentId = json.optString("currentId")
        val mediaTitle = json.optString("mediaTitle")
        val mediaArtist = json.optString("mediaArtist")
        if (mediaTitle.isNotBlank()) {
            nativeMediaTitle = mediaTitle
            nativeMediaArtist = mediaArtist
        }
        val reportedShuffle = SpotifyShuffleMode.fromWireValue(json.optString("shuffleMode"))
        if (reportedShuffle != SpotifyShuffleMode.UNKNOWN) {
            spotifyShuffleModeState = reportedShuffle
            if (requestedSpotifyShuffleMode == reportedShuffle) {
                requestedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
                lastDispatchedSpotifyShuffleMode = SpotifyShuffleMode.UNKNOWN
            }
            if (!reportedShuffle.isEnabled() && !requestedSpotifyShuffleMode.isEnabled()) {
                clearShuffleTransportTransition()
            }
        }
        val requestedTrack = lastRequestedTrack
        val requestedKind = lastRequestedKind
        val position = (json.optDouble("position", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
        val reportedDuration = (json.optDouble("duration", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
        val clockSource = json.optString("clockSource", "unknown")
        val transportPlaying = json.optBoolean("playing") || json.optBoolean("controlPlaying")
        val freshClock = json.optBoolean("freshPlaybackClock", reportedDuration <= 0L)
        val clockExactItem = transportPlaying && reportedDuration > 0L && !freshClock &&
            currentKind == requestedKind && currentId == requestedTrack
        val rawTransportPlaying = transportPlaying && !clockExactItem
        val advertisementMetadata = json.optBoolean("adInterruption") ||
            SpotifyPlaybackGuard.isAdvertisementMetadata(nativeMediaTitle, nativeMediaArtist)
        val requestKey = "$requestedKind:$requestedTrack"
        val advertisementKeyWasBlank = adInterruptionForRequest.isBlank()
        val holdingAdvertisement = SpotifyPlaybackGuard.shouldHoldAdInterruption(
            advertisementMetadata,
            playbackRequestedState,
            ownsPlaybackState,
            browserVisible,
        )
        val advertisement = holdingAdvertisement ||
            (advertisementMetadata && adInterruptionForRequest == requestKey && !browserVisible)
        if (ownsPlaybackState && playbackRequestedState && clockSource != "unavailable" &&
            (advertisement || (currentKind == requestedKind && currentId == requestedTrack))) {
            if (position > startProgressPosition && startProgressPosition >= 0L) {
                startProgressSerial++
                if (advertisement) advertisementProgressAt = android.os.SystemClock.elapsedRealtime()
            }
            startProgressPosition = position
        } else {
            startProgressPosition = -1L
        }
        if (SpotifyPlaybackGuard.shouldArmAdInterruptionGate(
                holdingAdvertisement,
                adInterruptionForRequest,
                requestKey,
            )
        ) {
            adInterruptionForRequest = requestKey
            cancelPlaybackStartRecovery()
            unexpectedStopRecovery?.let { mainHandler.removeCallbacks(it) }
            unexpectedStopRecovery = null
            mismatchedMediaPause?.let { mainHandler.removeCallbacks(it) }
            mismatchedMediaPause = null
            cancelInitialBridgeUnmute(true)
            armNativeOutputGate("spotify-advertisement:$requestKey")
            if (advertisementMetadata) {
                setStatus("Spotify advertisement", "Waiting for Spotify to resume the requested song")
                Log.w(TAG, "holding Spotify advertisement transport for requested item=$requestKey title=$nativeMediaTitle artist=$nativeMediaArtist clock=$clockSource positionMs=$position durationMs=$reportedDuration")
            }
        }
        lastBridgeTransportPlaying = !(rawTransportPlaying || advertisement)
        val exactRequestedPlaying = !advertisement && !clockExactItem &&
            (rawTransportPlaying || rawBrowserPlaying)
        val routeMatchesRequest = !ownsPlaybackState && exactRequestedPlaying &&
            routeKindState == requestedKind && routeIdState == requestedTrack &&
            nativeMetadataMatchesExpected()
        var itemKind = currentKind
        var itemId = currentId
        if (itemId.isBlank()) {
            itemKind = if (routeMatchesRequest || requestedKind == null) "" else requestedKind
            itemId = if (routeMatchesRequest || requestedTrack == null) "" else requestedTrack
        }
        currentItemKindState = itemKind
        currentItemIdState = itemId
        if (currentItemIdState.isNotBlank() && requestedTrack == currentItemIdState &&
            nativeMediaTitle.isNotBlank() && expectedMediaTitle.isNotBlank() &&
            !nativeMetadataMatchesExpected()
        ) {
            currentItemKindState = ""
            currentItemIdState = ""
        }
        if (routeIdState.isNotBlank() && routeIdState == lastRequestedTrack &&
            currentItemKindState == lastRequestedKind && currentItemIdState == lastRequestedTrack
        ) {
            navigationFallback?.let { mainHandler.removeCallbacks(it) }
            navigationFallback = null
        }
        val currentHref = json.optString("currentHref")
        val currentSource = json.optString("currentSource")
        val mediaUrl = json.optString("mediaUrl")
        val clockMoved = position != lastObservedBridgeClockPositionMs
        val clockVerified = !rawTransportPlaying && !(reportedDuration > 0L && !freshClock) &&
            requestedTrack != null && requestedTrack.isNotBlank() &&
            currentItemKindState == requestedKind && currentItemIdState == requestedTrack
        if (!clockVerified && contextContinuationAwaitingFreshClock) {
            contextContinuationAwaitingFreshClock = false
            Log.d(TAG, "fresh Spotify context successor clock verified item=$requestedKind:$requestedTrack")
            confirmMetadataBackedPlayback()
            observeExactNativePlay()
        }
        if (clockSource == "spotify-controls" && reportedDuration > 0L && clockVerified) {
            authoritativeBridgeClockItemKey = "$requestedKind:$requestedTrack"
            authoritativeBridgeClockObservedAtMs = SystemClock.elapsedRealtime()
        }
        when {
            !freshClock && clockSource != "unavailable" && reportedDuration > 0L && clockMoved -> {
                lastObservedBridgeClockPositionMs = position
                reconcileVerifiedProgress(position, reportedDuration)
            }
            reportedDuration > 0L -> updateVerifiedDuration(reportedDuration)
            nativeDurationMs > 0L -> updateVerifiedDuration(nativeDurationMs)
            expectedMediaDurationMs > 0L && durationState <= 0L -> updateVerifiedDuration(expectedMediaDurationMs)
        }
        val signals = SpotifyPlaybackGuard.playbackSignals(
            exactRequestedPlaying,
            ownsPlaybackState,
            playbackRequestedState,
            requestedKind,
            requestedTrack,
            currentItemKindState,
            currentItemIdState,
        )
        if (clockVerified) confirmSeekDecoderPosition(position, "bridge")
        val pendingShuffle = hasPendingShuffleTransportTransition()
        val mismatch = ownsPlaybackState && playbackRequestedState && exactRequestedPlaying &&
            !pendingShuffle && requestedTrack != null && requestedTrack.isNotBlank() &&
            currentItemIdState.isNotBlank() &&
            !(currentItemKindState == requestedKind && currentItemIdState == requestedTrack)
        applyForeignAutoplayVerdict(
            foreignAutoplay.observe(
                android.os.SystemClock.elapsedRealtime(),
                startProgressSerial,
                foreignCurrent = ownsPlaybackState && playbackRequestedState && !browserVisible && !pendingShuffle &&
                    requestedTrack != null && requestedTrack.isNotBlank() &&
                    (currentItemKindState == "track" || currentItemKindState == "episode") &&
                    currentItemIdState.isNotBlank() &&
                    !(currentItemKindState == requestedKind && currentItemIdState == requestedTrack),
                foreignPlaying = transportPlaying && !advertisement,
                routeOnRequest = requestedTrack != null && routeKindState == requestedKind && routeIdState == requestedTrack,
                adHeld = advertisement,
            ),
            "bridge",
        )
        val terminal = !isSeekDecoderTransitionActive() && wasAudible && !signals.audible
        isAudibleState = signals.audible && !terminal
        isPlayingState = signals.exactRequestedItemPlaying && !terminal
        if (isPlaying && clockMoved && clockSource != "unavailable") {
            observeStableFirstDecoderProgress(position, "bridge-$clockSource")
        }
        if (isAudible) {
            ensureVerifiedProgressRunning()
            markPlaybackHealthy()
        } else {
            freezeVerifiedProgress()
            if (advertisement && !pendingShuffle) {
                scheduleUnexpectedStopRecovery("bridge-state", wasAudible)
            }
            if (!advertisement && !advertisementKeyWasBlank) {
                adInterruptionForRequest = ""
                advertisementProgressAt = 0L
                Log.d(TAG, "Spotify advertisement ended; waiting for exact item=$requestKey")
                if (!isAudible && requestedTrack != null && requestedTrack.isNotBlank()) {
                    scheduleFallbackIfPlaybackDoesNotStart(requestedTrack)
                }
            }
            if (isPlaying) dispatchPendingResumeSeek()
            if (!isAudible) {
                playbackEndWaitingForPause?.let { completed ->
                    playbackEndWaitingForPause = null
                    Log.d(TAG, "Spotify browser pause confirmed; releasing deferred queue advance")
                    postPlaybackEnded(completed)
                }
            }
            if (!isPlaying && requestedTrack != null && currentItemKindState == requestedKind &&
                currentItemIdState == requestedTrack
            ) {
                val command = pendingCommand
                val type = command?.optString("type") ?: ""
                if (SpotifyPlaybackGuard.isRouteCommand(type) &&
                    command?.optString("id") == requestedTrack &&
                    lastRouteCommandDispatchKey == "$type:$requestedTrack"
                ) {
                    pendingCommand = null
                }
                silentRouteCommandPendingSince = 0L
                lastRouteCommandDispatchKey = ""
            } else {
                expireSilentRouteCommand(requestedKind, requestedTrack)
            }
            if (SpotifyPlaybackGuard.shouldAutomateMismatchedPlayback(mismatch, browserVisible, advertisement)) {
                val key = "$currentItemKindState:$currentItemIdState->$requestedKind:$requestedTrack"
                if (lastSuppressedMismatchedItem != key) {
                    lastSuppressedMismatchedItem = key
                    Log.w(TAG, "observed unrelated Spotify autoplay $key; awaiting bounded recovery")
                }
            } else if (currentItemIdState == requestedTrack) {
                lastSuppressedMismatchedItem = null
            }
            if (mediaUrl.isNotBlank()) {
                lastPlaybackSourceKey = ""
            } else if (currentItemKindState.isNotBlank() && currentItemIdState.isNotBlank() &&
                (currentItemKindState == "track" || currentItemKindState == "episode")
            ) {
                val exact = !isSilentPrefetching &&
                    currentItemKindState == requestedKind && currentItemIdState == requestedTrack
                val prefetched = isSilentPrefetching && currentItemIdState == silentPrefetchTrack
                if (exact || prefetched) {
                    val key = "$currentItemKindState:$currentItemIdState:$mediaUrl"
                    if (key != lastPlaybackSourceKey) {
                        lastPlaybackSourceKey = key
                        onPlaybackSourceAvailableCallback?.invoke(
                            currentItemKindState,
                            currentItemIdState,
                            mediaUrl,
                        )
                    }
                }
            }
            if (isPlaying && requestedTrack != null && requestedKind != null &&
                currentItemKindState == requestedKind && currentItemIdState == requestedTrack &&
                (currentItemKindState == "track" || currentItemKindState == "episode")
            ) {
                val key = "$currentItemKindState:$currentItemIdState"
                if (key != lastCaptureRequestedKey) {
                    lastCaptureRequestedKey = key
                    onPlaybackSourceAvailableCallback?.invoke(
                        currentItemKindState,
                        currentItemIdState,
                        mediaUrl,
                    )
                }
            }
            if (!ownsPlaybackState && exactRequestedPlaying &&
                (lastRequestedTrack.isNullOrBlank()) && !browserVisible
            ) {
                if (pendingCommand == null) pendingCommand = JSONObject().put("type", "pause")
                dispatchPendingCommand()
            }
            if (playbackError && ownsPlaybackState && playbackRequestedState && !isAudible &&
                !advertisement && !browserVisible
            ) {
                val key = "$requestedKind:$requestedTrack"
                if (playbackErrorRecoveryAttemptedForRequest != key) {
                    playbackErrorRecoveryAttemptedForRequest = key
                    val callback = onPlaybackUnavailableCallback
                    mainHandler.post { callback?.invoke() }
                }
            }
        }
        documentErrored = pageError
        if (controlsAvailable && !pageError) pageErrorRecoveryAttempts = 0
        val stateKey = listOf(
            pageReadyState,
            authenticated,
            controlsAvailable,
            routeKindState,
            routeIdState,
            currentItemKindState,
            currentItemIdState,
            currentHref,
            currentSource,
            isPlaying,
            isAudible,
            freshClock,
            advertisement,
            spotifyShuffleModeState,
            requestedSpotifyShuffleMode,
            pendingShuffle,
        ).joinToString("|")
        if (stateKey != lastLoggedState) {
            lastLoggedState = stateKey
            Log.d(
                TAG,
                "bridge state page=$pageReadyState auth=$authenticated controls=$controlsAvailable " +
                    "route=$routeKindState:$routeIdState current=$currentItemKindState:$currentItemIdState " +
                    "playing=$isPlaying audible=$isAudible currentHref=$currentHref source=$currentSource " +
                    "clock=$clockSource mediaUrl=${mediaUrl.take(48).ifBlank { "<blank>" }} " +
                    "positionMs=$positionMs durationMs=$durationMs freshClock=$freshClock ad=$advertisement " +
                    "shuffle=$spotifyShuffleModeState requestedShuffle=$requestedSpotifyShuffleMode " +
                    "shuffleTransition=$pendingShuffle",
            )
        }
        updateReadiness()
        if (advertisement) {
            setStatus("Spotify advertisement", "Waiting for Spotify to resume the requested song")
        }
        observeBlankSpotifyDocument(url, documentBlank)
        if (pageError) {
            if (exactRequestedPlaying && !browserVisible) {
                val current = pendingCommand
                if (current == null || !SpotifyPlaybackGuard.isRouteCommand(current.optString("type"))) {
                    pendingCommand = JSONObject().put("type", "release")
                    dispatchPendingCommand()
                }
            }
            recoverDocumentError(url)
            onStateChangedCallback?.invoke()
            return GeckoResult.fromValue(JSONObject().put("ok", true))
        }
        if (!advertisement) {
            dispatchPendingCommand()
            dispatchPreparedTransition()
            dispatchRequestedSpotifyShuffleMode()
        }
        onStateChangedCallback?.invoke()
        return GeckoResult.fromValue(JSONObject().put("ok", true))
    }

    private fun expireSilentRouteCommand(kind: String?, track: String?) {
        val command = pendingCommand
        val type = command?.optString("type") ?: ""
        if (!SpotifyPlaybackGuard.isSilentRouteCommand(type)) return
        val now = SystemClock.elapsedRealtime()
        if (silentRouteCommandPendingSince == 0L) silentRouteCommandPendingSince = now
        if (now - silentRouteCommandPendingSince <= 25000L) return
        silentRouteCommandPendingSince = 0L
        pendingCommand = null
        lastRouteCommandDispatchKey = ""
        Log.w(TAG, "silent Spotify prefetch timed out for $kind:$track; stopping")
        mainHandler.post { stopSilentPrefetch() }
    }
}
