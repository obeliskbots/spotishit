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
package com.music.spotui.connect

import android.os.Build
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.connect.auth.SpotifyToken
import com.music.spotui.connect.auth.SpotifyTokenProvider
import com.music.spotui.connect.core.ClusterDelta
import com.music.spotui.connect.core.ClusterParser
import com.music.spotui.connect.core.ClusterSnapshot
import com.music.spotui.connect.core.ConnectStateMachine
import com.music.spotui.connect.core.ConnectionEffect
import com.music.spotui.connect.core.DealerConnectionState
import com.music.spotui.connect.core.DealerFrame
import com.music.spotui.connect.core.AuthRejectionGuard
import com.music.spotui.connect.core.FocusLossGuard
import com.music.spotui.connect.core.RemoteCommandParser
import com.music.spotui.connect.core.StateOrder
import com.music.spotui.connect.core.TakeoverGuard
import com.music.spotui.connect.net.ConnectHttpClient
import com.music.spotui.connect.net.DealerTransport
import com.music.spotui.connect.net.DealerWebSocket
import com.music.spotui.connect.protocol.ConnectDeviceType
import com.music.spotui.connect.protocol.ConnectStateProto
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.PutStateReason
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.playcount.MirrorList
import com.music.spotui.playcount.PageOptions
import com.music.spotui.threads.Workers
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Event-driven coordinator managing the Spotify Connect dealer connection, device presence
 * (`PutState`), cluster active-device tracking, and remote command dispatch through [ConnectHostControl].
 */
class ConnectSessionCoordinator(
    private val storage: ConnectStorage,
    private val tokenProvider: SpotifyTokenProvider,
    private val clientTokenClient: ClientTokenClient,
    private val clockElapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val softwareVersion: String = "1.0.0",
    private val displayName: String = "Spotishit",
    private val manufacturer: String = Build.MANUFACTURER.orEmpty(),
    private val model: String = Build.MODEL.orEmpty(),
    private val isModeEnabled: () -> Boolean = { true },
    private val socketFactory: (String, String, DealerTransport.Listener) -> DealerTransport = { host, token, listener ->
        DealerWebSocket(host = host, accessToken = token, listener = listener, userAgent = "Spotishit/$softwareVersion")
    },
    private val httpClientFactory: (onRejected: (String, Int) -> Unit) -> ConnectHttpClient = { onRejected ->
        ConnectHttpClient(clientTokenClient = clientTokenClient, onAuthRejected = onRejected)
    },
    private val executor: ScheduledExecutorService = Workers.timer("SpotishitConnectCoord"),
    /**
     * True while the play count page (see `com.music.spotui.playcount.PlayCountMirror`) holds the
     * account's playback for the song Spotishit plays. This device then stays registered but does
     * not claim to be the active player, so the two never compete for the active slot.
     */
    private val mirrorHolds: () -> Boolean = { false },
    /** Device ids of the play count page. They belong to this phone and are never a takeover. */
    private val mirrorDeviceIds: () -> Set<String> = { emptySet() },
    /**
     * Told what another device plays on the account, and null when no other device is the active
     * one. Called on the coordinator's thread, and only when that changed.
     */
    private val onRemotePlayback: (RemotePlayback?) -> Unit = {},
    /** How long a song paused on this phone keeps the phone the account's active device. */
    private val pausedReleaseMs: () -> Long = { PAUSED_RELEASE_MS },
    /** How long a song another device asked for may take to start. */
    private val pendingStartMs: Long = PENDING_START_MS,
) {
    private data class ActivePlay(
        val trackId: String,
        val playbackIdHex: String,
        var contextUri: String,
        var snapshot: ConnectSnapshot,
        var positionTimestampMs: Long,
        var totalPlayedMs: Long,
        var lastPositionMs: Long,
        var lastPlaying: Boolean,
    )

    private data class SelectedRemoteTarget(
        val deviceId: String,
        val selectedAtMs: Long,
    )

    /**
     * A start that another device asked for and this phone accepted, while its song is still being
     * looked up or loaded. The player shows the song it held before until then, so the
     * account is told about the requested song instead.
     */
    private class PendingStart(
        val trackId: String?,
        val contextUri: String?,
        val paused: Boolean,
        /** The song the player held when the start was accepted. */
        val heldTrackId: String?,
    )

    private val stateMachine = ConnectStateMachine()

    /** How often in a row the connection waited for a failing sign-in service. */
    private var signInWaits = 0
    private val focusLossGuard = FocusLossGuard()
    private val authRejections = AuthRejectionGuard()
    private val logRing = ArrayDeque<String>(MAX_LOG_ENTRIES)

    private val deviceId: String = storage.getOrCreateDeviceId()
    private val observerId: String = storage.getOrCreateObserverId()
    private val sessionId: String = SharedPreferencesConnectStorage.randomHex(16)
    private val coreIds: Set<String> = setOf(deviceId, observerId)

    /** This phone's devices: its own Connect device, its observer and the play count page. */
    private val ownIds: Set<String>
        get() {
            val page = mirrorDeviceIds()
            return if (page.isEmpty()) coreIds else coreIds + page
        }

    private val httpClient: ConnectHttpClient = httpClientFactory { rejectedBearer, code ->
        executor.execute { handleHttpAuthRejection(rejectedBearer, code) }
    }

    @Volatile
    private var hostControl: ConnectHostControl? = null

    @Volatile
    private var onStatusChanged: ((ConnectStatus) -> Unit)? = null

    @Volatile
    private var lastClusterSnapshot: ClusterSnapshot? = null

    /**
     * Grows with every account change ([forgetAccountState]). A device list or cluster read
     * while it had an older value belongs to the previous account and is neither kept nor
     * returned.
     */
    private val accountMark = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Held while [accountMark] is raised with the cluster cleared, and while a cluster or chosen
     * device read under a mark is kept, so nothing read for the previous account is kept after
     * [forgetAccountState] cleared it.
     */
    private val markLock = Any()

    /** Keeps [cluster] as the last cluster read when the account did not change since [mark]. */
    private fun keepCluster(mark: Long, cluster: ClusterSnapshot): Boolean = synchronized(markLock) {
        if (accountMark.get() != mark) return false
        lastClusterSnapshot = cluster
        true
    }

    /**
     * Forgets the devices of the account that was signed in: the last cluster read and the
     * remote device chosen from it, so another account never sees them, also not as the fallback
     * of a failed lookup. A token refresh of the same account does not call this, so the
     * cluster survives it. Called when the account data is retired (sign-in, sign-out, language
     * change; see `ConnectManager.init`).
     */
    fun forgetAccountState() {
        // The chosen device is cleared under the same lock as the mark, at once, so a device a
        // newer account chooses afterwards is never cleared by a delayed task (M45).
        synchronized(markLock) {
            accountMark.incrementAndGet()
            lastClusterSnapshot = null
            selectedRemote = null
        }
        executor.execute {
            activeElsewhere = null
            claimConfirmed = false
            quietElsewhere = false
            publishRemotePlayback(null)
        }
    }

    @Volatile
    private var currentStatus: ConnectStatus = ConnectStatus(
        ready = false,
        authenticated = false,
        statusText = "Waiting for playback",
        badgeLevel = ConnectBadgeLevel.NEUTRAL,
    )

    private var liveSocket: DealerTransport? = null
    private var shutDown: Boolean = false

    private var activePlay: ActivePlay? = null
    private var isDeviceActive: Boolean = false
    private var activeSinceEpochMs: Long = 0L
    private var lastPutElapsedMs: Long = 0L
    private var lastSampleElapsedMs: Long = 0L
    private var handedOff: Boolean = false
    private var putDirty: Boolean = false

    /** Why the last state was sent when the service did not take it; null once a state arrived. */
    private var lostReason: PutStateReason? = null

    /** How many states in a row the service did not take. */
    private var lostStates: Int = 0
    private var putMessageCounter: Int = 0
    private var lastCommandDeviceId: String? = null
    private var lastCommandId: Int = 0
    private var latestSnapshot: ConnectSnapshot? = null
    @Volatile
    private var selectedRemote: SelectedRemoteTarget? = null
    /** The other device the account last named as its active one; null when it was this phone or none. */
    @Volatile
    private var activeElsewhere: String? = null
    private val stateOrder = StateOrder()

    /** Whether the account named this phone as the active device since the phone's playback started. */
    private var claimConfirmed: Boolean = false
    private var pendingStart: PendingStart? = null

    /** When this phone last told the account, or was told by another device, that it plays. */
    private var lastStartAcceptedMs: Long = Long.MIN_VALUE / 2
    private var handedOffAtMs: Long = 0L

    /** Whether the phone's player was seen stopped since playback moved to another device. */
    private var stoppedSinceHandOff: Boolean = false

    /** When the player was first seen stopped; 0 while it plays. */
    private var stoppedAtMs: Long = 0L
    private var lastDealerMessageMs: Long = 0L

    /** Whether the song was paused from another device, which then expects to resume it here. */
    private var pausedByRemote: Boolean = false

    @Volatile
    private var remotePlayback: RemotePlayback? = null

    /** Whether the account was last seen without another device that plays; also kept without a connection. */
    private var quietElsewhere = false
    /** The last updates of the account's devices that were handled. Those that follow each other closely can arrive mixed. */
    private val lastUpdates = kotlin.collections.ArrayDeque<ClusterDelta>()
    private var lastClusterLogLine: String = ""
    private var lastClusterLogElapsedMs: Long = 0L

    private var retryFuture: ScheduledFuture<*>? = null
    private var debouncePutFuture: ScheduledFuture<*>? = null
    private var idleFuture: ScheduledFuture<*>? = null
    private var pingFuture: ScheduledFuture<*>? = null
    private var focusCheckFuture: ScheduledFuture<*>? = null
    private var takeoverFuture: ScheduledFuture<*>? = null
    private var pausedReleaseFuture: ScheduledFuture<*>? = null
    private var pendingStartFuture: ScheduledFuture<*>? = null

    fun initialize(
        control: ConnectHostControl?,
        statusListener: ((ConnectStatus) -> Unit)? = null,
    ) {
        executor.execute {
            shutDown = false
            hostControl = control
            onStatusChanged = statusListener
            appendLog("connect initialized device=${deviceId.take(8)} enabled=${effectiveEnabled()}")
            evaluateConnection(clockElapsedMs())
        }
    }

    fun shutdown() {
        executor.execute {
            shutDown = true
            cancelAllTimers()
            if (isDeviceActive && stateMachine.state is DealerConnectionState.Connected) {
                sendPutState(PutStateReason.BECAME_INACTIVE, isActive = false)
            }
            isDeviceActive = false
            activePlay = null
            pendingStart = null
            publishRemotePlayback(null)
            closeLiveSocket()
            releaseObserverAsync()
            hostControl = null
            onStatusChanged = null
            publishStatus()
        }
    }

    fun onAuthenticationOrModeChanged() {
        executor.execute {
            if (shutDown) return@execute
            tokenProvider.clearRejection()
            evaluateConnection(clockElapsedMs())
        }
    }

    fun queryStatus(): ConnectStatus = currentStatus

    fun miniPlayerOutput(): Int? {
        val remote = lastClusterSnapshot?.devices?.firstOrNull { it.active && it.deviceId !in ownIds }
        if (remote != null) return ConnectGlyphs.forType(remote.deviceType)
        return if (currentStatus.statusText.startsWith("Playing on Spotify as ") ||
            currentStatus.statusText.startsWith("Paused on Spotify as ")
        ) ConnectGlyphs.PHONE else null
    }

    /** An update of the player that is queued and not handled yet; a newer one of the same moment replaces it. */
    private class QueuedUpdate(var snapshot: ConnectSnapshot)

    private val updates = Any()

    /** The update that was queued last, while nothing else of the player was queued after it. Guarded by [updates]. */
    private var lastQueued: QueuedUpdate? = null

    /**
     * Takes the player's state. While a request keeps the executor busy, only the newest state of a
     * song that goes on is kept; a pause, another song and a start from the beginning are kept in order.
     */
    fun onPlaybackSnapshot(snapshot: ConnectSnapshot) = synchronized(updates) {
        val queued = lastQueued
        if (queued != null && snapshot.goesOnFrom(queued.snapshot)) {
            queued.snapshot = snapshot
            return
        }
        val update = QueuedUpdate(snapshot)
        lastQueued = update
        executor.execute {
            val newest = synchronized(updates) {
                if (lastQueued === update) lastQueued = null
                update.snapshot
            }
            if (shutDown) return@execute
            handlePlaybackSnapshot(newest, clockElapsedMs())
        }
    }

    private fun ConnectSnapshot.goesOnFrom(earlier: ConnectSnapshot): Boolean =
        state == earlier.state && pauseReason == earlier.pauseReason && spotifyTrackId == earlier.spotifyTrackId &&
            trackUri == earlier.trackUri && contextUri == earlier.contextUri && positionMs >= earlier.positionMs

    fun onPositionDiscontinuity(newPositionMs: Long, durationMs: Long) {
        synchronized(updates) { lastQueued = null }
        executor.execute {
            if (shutDown) return@execute
            val current = latestSnapshot ?: return@execute
            val updated = current.copy(
                positionMs = newPositionMs.coerceAtLeast(0L),
                durationMs = if (durationMs > 0L) durationMs else current.durationMs,
            )
            handlePlaybackSnapshot(updated, clockElapsedMs())
        }
    }

    fun onQueueChanged(queueUris: List<String>, currentIndex: Int) {
        synchronized(updates) { lastQueued = null }
        executor.execute {
            if (shutDown) return@execute
            val current = latestSnapshot ?: return@execute
            val updated = current.copy(queueUris = queueUris, queueIndex = currentIndex)
            handlePlaybackSnapshot(updated, clockElapsedMs())
        }
    }

    /**
     * The play count page started or stopped holding the account's playback. While it holds, this
     * device reports itself inactive once; when it lets go, the current snapshot is applied again so
     * the device becomes the active player again while Spotishit plays.
     */
    fun onMirrorChanged() {
        executor.execute {
            if (shutDown) return@execute
            if (mirrorHolds()) {
                if (isDeviceActive) {
                    isDeviceActive = false
                    cancelIdleTimer()
                    cancelPausedRelease()
                    // A state update that says "not active" (Spotify answers BECAME_INACTIVE with
                    // HTTP 422 while the device still has a current track).
                    if (stateMachine.state is DealerConnectionState.Connected) {
                        sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = false)
                    }
                    appendLog("play count page holds playback; device inactive")
                }
            } else {
                val snapshot = latestSnapshot
                if (snapshot != null) {
                    putDirty = true
                    handlePlaybackSnapshot(snapshot, clockElapsedMs())
                }
            }
            publishStatus()
        }
    }

    /**
     * A Spotify Connect player command that reached the play count page from another device. The
     * page runs it on itself; this runs the same command on Spotishit's player, so the song that is
     * heard follows it. No reply is sent: the page replies on its own connection. Commands sent by
     * this phone's devices, and a play of [ignoreTrackId] (the page's own start), are not repeated.
     */
    fun onMirrorCommand(dealerText: String, ignoreTrackId: String?) {
        executor.execute {
            if (shutDown) return@execute
            val frame = RemoteCommandParser.parseDealerFrame(dealerText) as? DealerFrame.Request ?: return@execute
            val envelope = frame.envelope
            if (envelope.sentByDeviceId != null && envelope.sentByDeviceId in ownIds) return@execute
            val current = try {
                latestSnapshot ?: hostControl?.currentSnapshot()
            } catch (_: Throwable) {
                latestSnapshot
            }
            val command = envelope.resolveCommand(current)
            if (command == null) {
                appendLog("play count page command endpoint=${envelope.endpoint} not handled")
                return@execute
            }
            if (ignoreTrackId != null &&
                (command.commandType == ConnectCommandType.PLAY || command.commandType == ConnectCommandType.TRANSFER) &&
                command.spotifyTrackId == ignoreTrackId
            ) {
                return@execute
            }
            val result = executeHostCommand(command)
            noteRemotePause(command, result)
            appendLog("play count page command endpoint=${envelope.endpoint} handled=${result.isSuccess}")
        }
    }

    /** Runs [command] on Spotishit's player to follow a change asked of the play count page. */
    fun onMirrorFollow(command: ConnectCommand) {
        executor.execute {
            if (shutDown) return@execute
            val result = executeHostCommand(command)
            noteRemotePause(command, result)
            appendLog("play count page state followed type=${command.commandType} handled=${result.isSuccess}")
        }
    }

    /**
     * Starts [trackId] at [positionMs] on the play count page's own device [pageDeviceId]. Unlike
     * [transferToRemote], the page is not remembered as a selected remote output, because the song
     * keeps playing on Spotishit's own player. With [list], the page is given the songs around it as
     * well, so other Spotify apps show Spotishit's queue; [options] are Spotishit's shuffle and repeat.
     */
    fun playOnMirrorDevice(
        pageDeviceId: String,
        trackId: String,
        positionMs: Long,
        list: MirrorList? = null,
        options: PageOptions? = null,
    ): ConnectResult {
        if (pageDeviceId.isBlank() || !TrackUri.isValidTrackId(trackId)) {
            return ConnectResult.failure("No page device or track")
        }
        val token = tokenProvider.currentToken()
            ?: return ConnectResult.failure("Spotify authentication required")
        return sendSpclientPlayCommand(token, pageDeviceId, trackId, positionMs, list, options)
    }

    fun setConnectEnabled(value: Boolean) {
        storage.setConnectEnabled(value)
        executor.execute {
            appendLog("setting connect_enabled=$value")
            evaluateConnection(clockElapsedMs())
        }
    }

    fun setDeviceTypePreference(value: String) {
        if (value.isBlank()) return
        storage.setDeviceTypePreference(value)
        executor.execute {
            if (stateMachine.state is DealerConnectionState.Connected) {
                sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = isDeviceActive && activePlay != null)
            }
        }
    }

    /** Checks again whether the connection should be open, for example after Offline mode changed. */
    fun reevaluate() {
        executor.execute { evaluateConnection(clockElapsedMs()) }
    }

    /** Whether [id] is one of this phone's devices ([ownIds]). Any thread. */
    fun isOwnDevice(id: String): Boolean = id in ownIds

    fun getRemoteDevices(): List<ConnectDevice> {
        if (!effectiveEnabled()) return emptyList()
        val mark = accountMark.get()
        val token = tokenProvider.currentToken() ?: return emptyList()
        val cluster = fetchObserverCluster(token)
        if (accountMark.get() != mark) return emptyList()
        if (cluster == null) return lastClusterSnapshot?.devices.orEmpty()
        return if (keepCluster(mark, cluster)) cluster.devices else emptyList()
    }

    /**
     * Whether a device other than this phone's own (its Connect device, observer and play count
     * page) is playing on the account right now, or null when that could not be read. Spotify Catchup
     * asks this before it plays, so that it never takes playback away from another device. Call off
     * the main thread.
     */
    fun otherDevicePlaying(): Boolean? {
        val token = tokenProvider.currentToken() ?: return null
        val mark = accountMark.get()
        val cluster = fetchObserverCluster(token)?.takeIf { keepCluster(mark, it) } ?: return null
        val activeId = cluster.activeDeviceId ?: return false
        return activeId !in ownIds && cluster.activePlaying
    }

    fun transferToRemote(
        deviceId: String,
        spotifyTrackId: String,
        positionMs: Long,
    ): ConnectResult {
        if (deviceId.isBlank()) {
            return ConnectResult.failure("Target deviceId must not be blank")
        }
        val mark = accountMark.get()
        val token = tokenProvider.currentToken()
            ?: return ConnectResult.failure("Spotify authentication required to transfer playback")

        val validTrackId = spotifyTrackId.takeIf { TrackUri.itemUri(it) != null }
        val result = sendSpclientPlayCommand(token, deviceId, validTrackId, positionMs)
        if (result.isSuccess) {
            // A transfer answered after an account change chose a device of the previous account.
            synchronized(markLock) {
                if (accountMark.get() == mark) {
                    selectedRemote = SelectedRemoteTarget(deviceId = deviceId, selectedAtMs = clockElapsedMs())
                }
            }
        }
        return result
    }

    fun pauseRemote(deviceId: String): ConnectResult {
        if (deviceId.isBlank()) {
            return ConnectResult.failure("Target deviceId must not be blank")
        }
        val token = tokenProvider.currentToken()
            ?: return ConnectResult.failure("Spotify authentication required")
        val result = sendSpclientPauseCommand(token, deviceId)
        if (result.isSuccess && selectedRemote?.deviceId == deviceId) selectedRemote = null
        return result
    }

    fun queryRemoteTrackPosition(spotifyTrackId: String): Long {
        val mark = accountMark.get()
        val token = tokenProvider.currentToken() ?: return 0L
        val cluster = fetchObserverCluster(token) ?: lastClusterSnapshot ?: return 0L
        if (!keepCluster(mark, cluster)) return 0L
        return cluster.estimateTrackPositionMs(spotifyTrackId, clockEpochMs())
    }

    fun logsSnapshot(): List<String> = synchronized(logRing) { logRing.toList() }

    private fun effectiveEnabled(): Boolean = storage.isConnectEnabled() && isModeEnabled()

    private fun evaluateConnection(nowMs: Long) {
        if (shutDown) return
        val enabled = effectiveEnabled()
        val token = if (enabled) tokenProvider.currentToken()?.accessToken else null
        val effects = stateMachine.evaluate(enabled = enabled, token = token, nowMs = nowMs)
        applyConnectionEffects(effects)
        awaitSignInService()
        publishStatus()
    }

    /**
     * While the sign-in service fails, asks for a token again after growing waits. A new token of
     * any other caller opens the connection sooner ([onAuthenticationOrModeChanged]).
     */
    private fun awaitSignInService() {
        if (stateMachine.state !is DealerConnectionState.WaitingForAuth) {
            signInWaits = 0
        } else if (tokenProvider.serviceFails()) {
            scheduleRetry(ConnectStateMachine.computeBackoffDelayMs(++signInWaits))
        }
    }

    private fun applyConnectionEffects(effects: List<ConnectionEffect>) {
        for (effect in effects) {
            when (effect) {
                is ConnectionEffect.CancelRetry -> {
                    retryFuture?.cancel(false)
                    retryFuture = null
                }
                is ConnectionEffect.CloseSocket -> {
                    val connId = effect.sendInactiveConnectionId
                    if (connId != null && isDeviceActive) {
                        sendPutState(PutStateReason.BECAME_INACTIVE, isActive = false, explicitConnectionId = connId)
                    }
                    isDeviceActive = false
                    cancelConnectionScopedTimers()
                    closeLiveSocket()
                    activeElsewhere = null
                    // Without a connection nothing tells when the other device stops.
                    if (stateMachine.state !is DealerConnectionState.Connecting) publishRemotePlayback(null)
                }
                is ConnectionEffect.OpenSocket -> {
                    closeLiveSocket()
                    val socket = socketFactory(effect.host, effect.token, socketListener)
                    liveSocket = socket
                    appendLog("dealer connecting host=${effect.host}")
                    socket.start()
                }
                is ConnectionEffect.ScheduleRetry -> {
                    cancelConnectionScopedTimers()
                    scheduleRetry(effect.delayMs)
                }
                is ConnectionEffect.RegisterConnectDevice -> {
                    registerDevice()
                    startPingTimer()
                }
            }
        }
    }

    private fun scheduleRetry(delayMs: Long) {
        retryFuture?.cancel(false)
        appendLog("dealer scheduled retry in ${delayMs}ms")
        retryFuture = executor.schedule({
            if (!shutDown) evaluateConnection(clockElapsedMs())
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    /**
     * Joins the account's devices on a new connection. Only a phone that plays joins as the active
     * device. When the account had this phone as its active device before the connection
     * was lost, another device may have taken over meanwhile without this phone hearing of it, so
     * the phone joins inactive, reads the account's state from the answer and then either
     * goes on as the active device or pauses. Without an answer the account is read separately.
     */
    private fun registerDevice() {
        val playing = activePlay?.lastPlaying == true && !handedOff && pendingStart == null
        val rejoins = playing && claimConfirmed
        isDeviceActive = !mirrorHolds() && !rejoins && (playing || pendingStart != null)
        val answer = sendPutState(PutStateReason.NEW_DEVICE, isActive = isDeviceActive && activePlay != null)
        if (!rejoins) {
            if (activePlay != null) appendLog("rejoined active=$isDeviceActive playing=$playing")
            return
        }
        val player = if (answer != null) answer.player else readAccount()?.player
        if (activeElsewhere != null && player?.playing != false) {
            appendLog("rejoined while another device plays")
            yieldPlayback()
            return
        }
        appendLog("rejoined; no other device plays")
        if (mirrorHolds()) return
        isDeviceActive = true
        sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = true)
    }

    private val socketListener = object : DealerTransport.Listener {
        override fun onMessage(source: DealerTransport, text: String) {
            executor.execute {
                if (shutDown || source !== liveSocket) return@execute
                lastDealerMessageMs = clockElapsedMs()
                handleDealerMessage(source, text)
            }
        }

        override fun onClosed(source: DealerTransport, reason: String) {
            executor.execute {
                if (source !== liveSocket) return@execute
                liveSocket = null
                lastUpdates.clear()
                cancelConnectionScopedTimers()
                // Not known without a connection; the answer to the next registration tells.
                activeElsewhere = null
                if (shutDown) return@execute
                val effects = stateMachine.onSocketClosed(
                    reason = reason,
                    nowMs = clockElapsedMs(),
                    enabled = effectiveEnabled(),
                )
                appendLog("dealer closed reason=$reason")
                applyConnectionEffects(effects)
                publishStatus()
            }
        }
    }

    private fun handleDealerMessage(source: DealerTransport, text: String) {
        val now = clockElapsedMs()
        val frame = RemoteCommandParser.parseDealerFrame(text) ?: return
        when (frame) {
            is DealerFrame.ConnectionAssigned -> {
                val effects = stateMachine.onConnectionAssigned(frame.connectionId, now)
                appendLog("dealer connected id=${frame.connectionId.take(8)}")
                applyConnectionEffects(effects)
                publishStatus()
            }
            is DealerFrame.ClusterUpdate -> handleClusterUpdate(frame, now)
            is DealerFrame.Request -> handleRemoteRequest(source, frame, now)
            is DealerFrame.Logout -> {
                appendLog("Spotify requested Connect logout for this session")
                val effects = stateMachine.onLogout()
                applyConnectionEffects(effects)
                publishStatus()
            }
            is DealerFrame.Other -> Unit
        }
    }

    private fun handleClusterUpdate(frame: DealerFrame.ClusterUpdate, nowMs: Long) {
        val delta = ClusterParser.parseDealerCluster(frame.root) ?: return
        // The second form of an update that was handled a moment ago says nothing new.
        if (lastUpdates.any(delta::isSameUpdate)) return
        lastUpdates.addLast(delta)
        if (lastUpdates.size > KEPT_UPDATES) lastUpdates.removeFirst()
        if (!stateOrder.accept(delta.serverTimeMs, nowMs)) {
            appendLog("Connect cluster older than the last answer; left out")
            return
        }
        val foreignChanged = delta.changedDeviceIds.any { id -> id !in ownIds && !id.startsWith("hobs_") }
        if (foreignChanged) {
            focusLossGuard.onForeignClusterActivity(nowMs)
        }

        val activeLabel = when {
            delta.activeDeviceId.isNullOrEmpty() -> "none"
            else -> clusterLabel(delta.activeDeviceId, delta.deviceNames)
        }
        val changedLabels = delta.changedDeviceIds.joinToString(",") { id -> clusterLabel(id, delta.deviceNames) }
        val clusterLine = "Connect cluster reason=${delta.updateReason} active=$activeLabel changed=$changedLabels"
        if (clusterLine != lastClusterLogLine || nowMs - lastClusterLogElapsedMs > 60_000L || foreignChanged) {
            lastClusterLogLine = clusterLine
            lastClusterLogElapsedMs = nowMs
            appendLog(clusterLine)
        }

        val currentSelected = selectedRemote
        if (currentSelected != null && TakeoverGuard.shouldClearSelectedRemote(
                activeDeviceId = delta.activeDeviceId,
                selectedRemoteId = currentSelected.deviceId,
                selectedSinceMs = currentSelected.selectedAtMs,
                nowMs = nowMs,
            )
        ) {
            appendLog("clearing selected remote device; active moved")
            selectedRemote = null
        }

        noteAccountState(delta)
        if (activeElsewhere == null) {
            takeoverFuture?.cancel(false)
            takeoverFuture = null
        } else if (TakeoverGuard.shouldPauseLocalOnClusterChange(
                activeDeviceId = delta.activeDeviceId,
                ownDeviceIds = ownIds,
                isLocallyActive = holdsPlayback(),
                nowMs = nowMs,
                lastPutMs = lastClaimMs(),
            )
        ) {
            yieldPlayback()
        } else if (holdsPlayback()) {
            // The update may have been written before the account took this phone's last state, or
            // it may be a real takeover. The account is read once that state has settled.
            scheduleTakeoverCheck()
        }
    }

    /**
     * Whether this phone is the one that plays for the account. While the play count page holds
     * playback this device reports itself inactive, yet the song still plays here, so a takeover by
     * another device still pauses it.
     */
    private fun holdsPlayback(): Boolean =
        (isDeviceActive || mirrorHolds()) && (activePlay != null || pendingStart != null) && !handedOff

    /** When this phone last claimed playback, with a state it sent or a start it accepted. */
    private fun lastClaimMs(): Long = maxOf(lastPutElapsedMs, lastStartAcceptedMs)

    /** Another device plays for the account now: pauses this phone and stops claiming playback. */
    private fun yieldPlayback() {
        appendLog("playback moved to another device; pausing local Spotishit")
        val playing = activePlay?.lastPlaying == true
        if (playing || pendingStart != null) {
            executeHostCommand(ConnectCommand(commandType = ConnectCommandType.PAUSE))
        }
        clearPendingStart()
        handedOff = true
        handedOffAtMs = clockElapsedMs()
        stoppedSinceHandOff = !playing
        isDeviceActive = false
        cancelIdleTimer()
        cancelPausedRelease()
        takeoverFuture?.cancel(false)
        takeoverFuture = null
        publishStatus()
    }

    private fun scheduleTakeoverCheck() {
        if (takeoverFuture != null) return
        val wait = (TakeoverGuard.POST_PUT_GRACE_MS - (clockElapsedMs() - lastClaimMs())).coerceIn(0L, TakeoverGuard.POST_PUT_GRACE_MS)
        takeoverFuture = executor.schedule({
            takeoverFuture = null
            if (!shutDown) checkTakeover()
        }, wait, TimeUnit.MILLISECONDS)
    }

    /**
     * Reads which device the account has as its active one and yields to another device. When the
     * account cannot be read, the last device it named counts.
     */
    private fun checkTakeover() {
        if (!holdsPlayback() || activeElsewhere == null) return
        if (clockElapsedMs() - lastClaimMs() < TakeoverGuard.POST_PUT_GRACE_MS) {
            scheduleTakeoverCheck()
            return
        }
        val read = readAccount()
        appendLog("takeover check read=${read != null} active=${if (activeElsewhere != null) "other" else "this phone or none"}")
        if (activeElsewhere != null) yieldPlayback()
    }

    /** Reads the account's state and keeps which device is active there; null when it cannot be read. */
    private fun readAccount(): ClusterSnapshot? {
        val read = tokenProvider.currentToken()?.let { fetchObserverCluster(it, applied = true) } ?: return null
        noteAccountState(
            ClusterDelta(
                updateReason = "",
                activeDeviceId = read.activeDeviceId,
                changedDeviceIds = emptyList(),
                deviceNames = read.devices.associate { it.deviceId to it.name },
                deviceTypes = read.devices.associate { it.deviceId to it.deviceType },
                player = read.player,
            ),
        )
        return read
    }

    /** Keeps which device the account names as active in [state], and what that device plays. */
    private fun noteAccountState(state: ClusterDelta) {
        val id = state.activeDeviceId
        if (id.isNullOrEmpty()) {
            activeElsewhere = null
            quietElsewhere = true
            publishRemotePlayback(null)
            return
        }
        if (id in ownIds || id.startsWith("hobs_")) {
            activeElsewhere = null
            claimConfirmed = true
            quietElsewhere = true
            publishRemotePlayback(null)
            return
        }
        activeElsewhere = id
        val known = remotePlayback?.takeIf { it.deviceId == id }
        val player = state.player?.inLocalTime(state.serverTimeMs, clockEpochMs()) ?: known?.player ?: return
        val begins = player.playing && (quietElsewhere || (known == null && remotePlayback != null))
        quietElsewhere = !player.playing
        publishRemotePlayback(
            RemotePlayback(
                deviceId = id,
                deviceName = state.deviceNames[id]?.takeIf { it.isNotBlank() } ?: known?.deviceName.orEmpty(),
                deviceType = state.deviceTypes[id] ?: known?.deviceType.orEmpty(),
                player = player,
                begins = begins,
            ),
        )
    }

    private fun publishRemotePlayback(playback: RemotePlayback?) {
        if (playback == remotePlayback) return
        remotePlayback = playback
        try {
            onRemotePlayback(playback)
        } catch (error: Throwable) {
            appendLog("remote playback not shown: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Sends [endpoint] ("pause", "resume", "seek_to", "skip_next", "skip_prev") with [arguments] to
     * the player of [targetDeviceId]. Call off the main thread.
     */
    fun controlRemote(targetDeviceId: String, endpoint: String, arguments: Map<String, Any?> = emptyMap()): ConnectResult {
        if (targetDeviceId.isBlank()) return ConnectResult.failure("Target deviceId must not be blank")
        val token = tokenProvider.currentToken()
            ?: return ConnectResult.failure("Spotify authentication required")
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val command = JsonCodec.obj("endpoint" to endpoint, *arguments.map { it.key to it.value }.toTypedArray())
        val result = executeControlHttp(
            method = "POST",
            url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/player/command/from/$observerId/to/$targetDeviceId",
            token = token,
            body = JsonCodec.stringify(JsonCodec.obj("command" to command)),
            connId = connId,
        )
        appendLog("sent $endpoint to the other device ok=${result.isSuccess}")
        return result
    }

    private fun clusterLabel(id: String, names: Map<String, String>): String {
        if (id in ownIds || id.startsWith("hobs_")) return "spotishit"
        val name = names[id]
        val prefix = id.take(6)
        return if (name.isNullOrEmpty()) prefix else "$name:$prefix"
    }

    private fun handleRemoteRequest(
        source: DealerTransport,
        frame: DealerFrame.Request,
        nowMs: Long,
    ) {
        val currentSnapshot = try {
            latestSnapshot ?: hostControl?.currentSnapshot()
        } catch (_: Throwable) {
            latestSnapshot
        }
        val envelope = frame.envelope
        val resolvedCommand = envelope.resolveCommand(currentSnapshot)?.let(::withRemoteSong)
        lastCommandDeviceId = envelope.sentByDeviceId
        lastCommandId = envelope.messageId

        // A pick (PLAY) carries its position and paused state to the host, which applies both
        // when it starts the song; nothing is applied later from here, so a refused pick leaves
        // nothing behind.
        val handled = resolvedCommand != null && executeHostCommand(resolvedCommand).isSuccess

        appendLog("remote command endpoint=${envelope.endpoint}${describe(resolvedCommand)} handled=$handled")
        val replyJson = RemoteCommandParser.buildReplyJson(envelope.key, handled)
        source.send(replyJson)
        if (handled) {
            noteRemotePause(resolvedCommand!!, ConnectResult.ok())
            noteAcceptedStart(resolvedCommand, currentSnapshot, nowMs)
            putDirty = true
            scheduleDebouncedPut(DELAYED_COMMAND_PUT_MS)
        }
    }

    private fun noteRemotePause(command: ConnectCommand, result: ConnectResult) {
        if (result.isSuccess && command.commandType == ConnectCommandType.PAUSE) pausedByRemote = true
    }

    /** What a pick names, for the log: whether it has a song, and the kind of its list. */
    private fun describe(command: ConnectCommand?): String {
        if (command?.commandType != ConnectCommandType.PLAY && command?.commandType != ConnectCommandType.TRANSFER) return ""
        return " song=${command.spotifyTrackId != null} list=${RemoteListAddress.kind(command.contextUri)} rows=${command.queueTrackUris.size}"
    }

    /** A transfer that names no playback hands over what the other device was last seen playing. */
    private fun withRemoteSong(command: ConnectCommand): ConnectCommand {
        if (command.commandType != ConnectCommandType.TRANSFER || command.spotifyTrackId != null) return command
        val player = remotePlayback?.player ?: return command
        val trackId = TrackUri.itemId(player.trackUri) ?: return command
        return command.copy(
            trackUri = player.trackUri,
            spotifyTrackId = trackId,
            positionMs = player.positionAt(clockEpochMs()),
            contextUri = player.contextUri,
            queueTrackUris = player.previous + listOfNotNull(player.trackUri) + player.next,
            shuffle = player.shuffle,
        )
    }

    /**
     * Another device started playback on this phone with [command]. The phone is the active device
     * from now on, also while the song is still being looked up or loaded: a state that says
     * "not active" in between makes the other device drop the phone.
     */
    private fun noteAcceptedStart(command: ConnectCommand, held: ConnectSnapshot?, nowMs: Long) {
        val resume = command.commandType == ConnectCommandType.RESUME
        if (!resume && command.commandType != ConnectCommandType.PLAY && command.commandType != ConnectCommandType.TRANSFER) return
        val heldId = held?.let { TrackUri.itemId(it.trackUri) ?: it.spotifyTrackId }
        val trackId = if (resume) heldId else TrackUri.itemId(command.trackUri) ?: command.spotifyTrackId
        val paused = !resume && command.boolValue
        lastStartAcceptedMs = nowMs
        handedOff = false
        claimConfirmed = false
        cancelIdleTimer()
        cancelPausedRelease()
        if (mirrorHolds()) return
        isDeviceActive = true
        activeSinceEpochMs = clockEpochMs()
        val plays = activePlay?.takeIf { it.trackId == trackId }
        if (resume && plays?.lastPlaying == true) return
        pendingStart = PendingStart(trackId, command.contextUri, paused, heldId)
        activePlay = trackId?.let { id ->
            val positionMs = if (resume) held?.positionMs ?: 0L else command.positionMs.coerceAtLeast(0L)
            val base = if (id == heldId && held != null) held else ConnectSnapshot(shuffleEnabled = held?.shuffleEnabled == true)
            val snapshot = base.copy(
                state = if (paused) ConnectPlaybackState.PAUSED else ConnectPlaybackState.BUFFERING,
                spotifyTrackId = id,
                trackUri = TrackUri.itemUri(id),
                positionMs = positionMs,
                shuffleEnabled = command.shuffle ?: base.shuffleEnabled,
                repeatMode = command.repeatMode ?: held?.repeatMode ?: base.repeatMode,
                contextUri = if (resume) held?.contextUri else command.contextUri,
                reportableToExternalSync = true,
            )
            ActivePlay(
                trackId = id,
                playbackIdHex = plays?.playbackIdHex ?: SharedPreferencesConnectStorage.randomHex(16),
                contextUri = resolveContextUri(snapshot, id),
                snapshot = snapshot,
                positionTimestampMs = clockEpochMs(),
                totalPlayedMs = plays?.totalPlayedMs ?: 0L,
                lastPositionMs = positionMs,
                lastPlaying = false,
            )
        }
        pendingStartFuture?.cancel(false)
        pendingStartFuture = executor.schedule({
            if (!shutDown) expirePendingStart()
        }, pendingStartMs, TimeUnit.MILLISECONDS)
        publishStatus()
    }

    private fun clearPendingStart() {
        pendingStart = null
        pendingStartFuture?.cancel(false)
        pendingStartFuture = null
    }

    /** The song another device asked for did not start; the account is told what the phone does instead. */
    private fun expirePendingStart() {
        if (pendingStart == null) return
        appendLog("remote start did not begin; reporting the player as it is")
        clearPendingStart()
        activePlay = null
        val snapshot = latestSnapshot
        if (snapshot?.state != ConnectPlaybackState.PLAYING) isDeviceActive = false
        putDirty = true
        if (snapshot != null) handlePlaybackSnapshot(snapshot, clockElapsedMs()) else scheduleDebouncedPut(DEBOUNCE_PUT_DELAY_MS)
    }

    /**
     * Whether [snapshot] still shows the player before the accepted start took effect. The start is
     * over once its song plays (or is loaded, for a paused one), or when another song was
     * chosen instead.
     */
    private fun awaitsStart(snapshot: ConnectSnapshot, trackId: String?, playing: Boolean): Boolean {
        val pending = pendingStart ?: return false
        val ready = playing || (pending.paused && snapshot.positionMs > 0L)
        val over = if (pending.trackId != null) {
            if (trackId == pending.trackId) ready else trackId != null && trackId != pending.heldTrackId
        } else {
            ready && trackId != null &&
                (trackId != pending.heldTrackId || (pending.contextUri != null && snapshot.contextUri == pending.contextUri))
        }
        if (over) clearPendingStart()
        return !over
    }

    private fun executeHostCommand(command: ConnectCommand): ConnectResult {
        val control = hostControl ?: return ConnectResult.failure("Host playback control unavailable")
        return try {
            when (command.commandType) {
                ConnectCommandType.PLAY, ConnectCommandType.TRANSFER -> control.playPick(command)
                ConnectCommandType.SET_OPTIONS ->
                    listOfNotNull(command.shuffle?.let(control::setShuffle), command.repeatMode?.let(control::setRepeatMode))
                        .firstOrNull { !it.isSuccess } ?: ConnectResult.ok()
                ConnectCommandType.SET_SHUFFLE -> control.setShuffle(command.boolValue)
                ConnectCommandType.SET_REPEAT -> control.setRepeatMode(command.intValue)
                ConnectCommandType.ALIGN_QUEUE -> control.alignQueue(command.queueTrackUris, command.queueIndex)
                else -> control.executeRemoteCommand(command)
            }
        } catch (error: Throwable) {
            ConnectResult.failure(error.message ?: "Host playback command failed")
        }
    }

    private fun handlePlaybackSnapshot(snapshot: ConnectSnapshot, nowMs: Long) {
        latestSnapshot = snapshot
        val playing = snapshot.state == ConnectPlaybackState.PLAYING
        val trackId = snapshot.spotifyTrackId?.takeIf { TrackUri.itemUri(it) != null }
            ?: TrackUri.itemId(snapshot.trackUri)
        val reportable = snapshot.reportableToExternalSync && trackId != null

        // Only the change from playing: later reports of the same pause must not start the wait again.
        if (!playing && snapshot.pauseReason == ConnectPauseReason.AUDIO_FOCUS_LOSS && activePlay?.lastPlaying == true) {
            focusLossGuard.onAudioFocusLost(nowMs)
            scheduleFocusCheck()
        }

        val currentRemote = selectedRemote
        if (currentRemote != null && TakeoverGuard.shouldReleaseRemoteOnLocalResume(
                isLocalPlaying = playing && reportable,
                selectedRemoteId = currentRemote.deviceId,
                selectedSinceMs = currentRemote.selectedAtMs,
                nowMs = nowMs,
            )
        ) {
            selectedRemote = null
            pauseRemote(currentRemote.deviceId)
        }

        // Samples arrive each second, or every five seconds while a song plays on without changes
        // (ConnectManager.STEADY_SAMPLE_INTERVAL_MS). A longer gap, for example while the process
        // was not running, counts as at most MAX_SAMPLE_GAP_MS of playing time.
        val elapsed = if (lastSampleElapsedMs == 0L) {
            0L
        } else {
            (nowMs - lastSampleElapsedMs).coerceIn(0L, MAX_SAMPLE_GAP_MS)
        }
        lastSampleElapsedMs = nowMs

        if (playing) {
            // A new start here is the listener's own choice, whatever the account named before.
            if (stoppedAtMs != 0L && (handedOff || nowMs - stoppedAtMs >= NEW_START_GAP_MS)) claimConfirmed = false
            stoppedAtMs = 0L
            pausedByRemote = false
        } else if (stoppedAtMs == 0L) {
            stoppedAtMs = nowMs
        }
        if (awaitsStart(snapshot, trackId, playing)) {
            publishStatus()
            return
        }
        if (handedOff && !playing) stoppedSinceHandOff = true
        if (handedOff && playing && reportable) {
            // Playback is taken back only by a start on this phone: after a stop, or with another
            // song well after the hand-off (one right at it is the last song still playing on).
            val otherSong = activePlay?.trackId != trackId
            if (stoppedSinceHandOff || (otherSong && nowMs - handedOffAtMs >= NEW_START_GAP_MS)) {
                handedOff = false
                claimConfirmed = false
                putDirty = true
            }
        }

        val currentPlay = activePlay
        val restarted = currentPlay != null &&
            currentPlay.lastPositionMs > 20_000L &&
            snapshot.positionMs < 3_000L &&
            snapshot.durationMs > 0L &&
            currentPlay.lastPositionMs >= snapshot.durationMs - 4_000L

        if (currentPlay != null && (!reportable || currentPlay.trackId != trackId || restarted)) {
            appendLog("local track ended track=${currentPlay.trackId}")
            activePlay = null
        }

        var newlyStarted = false
        if (reportable && activePlay == null && (playing || snapshot.positionMs > 0L)) {
            newlyStarted = true
            val resolvedTrackId = requireNotNull(trackId)
            val contextUri = resolveContextUri(snapshot, resolvedTrackId)
            activePlay = ActivePlay(
                trackId = resolvedTrackId,
                playbackIdHex = SharedPreferencesConnectStorage.randomHex(16),
                contextUri = contextUri,
                snapshot = snapshot,
                positionTimestampMs = clockEpochMs(),
                totalPlayedMs = 0L,
                lastPositionMs = snapshot.positionMs,
                lastPlaying = playing,
            )
            putDirty = true
            cancelIdleTimer()
        }

        val active = activePlay
        if (active != null) {
            if (!newlyStarted) {
                if (playing && active.lastPlaying) {
                    val delta = snapshot.positionMs - active.lastPositionMs
                    if (delta in 0L..(elapsed + 3_500L)) {
                        active.totalPlayedMs += minOf(elapsed, delta)
                    }
                }
                val expectedPos = active.lastPositionMs + if (active.lastPlaying) elapsed else 0L
                if (abs(snapshot.positionMs - expectedPos) > 3_500L && active.lastPositionMs > 0L) {
                    putDirty = true
                }
                if (playing != active.lastPlaying && !handedOff) {
                    putDirty = true
                }
                if (snapshot.shuffleEnabled != active.snapshot.shuffleEnabled ||
                    snapshot.repeatMode != active.snapshot.repeatMode ||
                    snapshot.queueIndex != active.snapshot.queueIndex
                ) {
                    putDirty = true
                }
                active.snapshot = snapshot
                active.contextUri = resolveContextUri(snapshot, active.trackId)
                active.positionTimestampMs = clockEpochMs()
                active.lastPositionMs = snapshot.positionMs
                active.lastPlaying = playing
            }
            // Only playback makes this phone the active device. A song that is merely shown here,
            // restored or left paused, does not: Spotify apps send Play to the active device, which
            // would start this song instead of the one the listener sees there. A song that was
            // paused from another device goes on being controlled there, also when the play count
            // page that held it closes.
            val controlledFromElsewhere = pausedByRemote && claimConfirmed && activeElsewhere == null
            if ((playing || controlledFromElsewhere) && !isDeviceActive && !handedOff && !mirrorHolds()) {
                if (claimConfirmed && activeElsewhere != null) {
                    yieldPlayback()
                } else {
                    isDeviceActive = true
                    activeSinceEpochMs = clockEpochMs()
                    putDirty = true
                }
            }
            if (isDeviceActive && !playing) schedulePausedRelease() else cancelPausedRelease()
            cancelIdleTimer()
        } else {
            if (isDeviceActive && idleFuture == null) {
                idleFuture = executor.schedule({
                    if (shutDown) return@schedule
                    if (isDeviceActive && activePlay == null) {
                        isDeviceActive = false
                        idleFuture = null
                        sendPutState(PutStateReason.BECAME_INACTIVE, isActive = false)
                        publishStatus()
                    }
                }, IDLE_INACTIVE_DELAY_MS, TimeUnit.MILLISECONDS)
            }
        }

        if (stateMachine.state is DealerConnectionState.Connected && putDirty) {
            scheduleDebouncedPut(DEBOUNCE_PUT_DELAY_MS)
        }
        publishStatus()
    }

    private fun resolveContextUri(snapshot: ConnectSnapshot, trackId: String): String {
        val extraContext = snapshot.contextUri?.trim()
        return if (!extraContext.isNullOrEmpty()) extraContext else TrackUri.itemUri(trackId).orEmpty()
    }

    /** Whether the account last named another device as its active one. Any thread. */
    fun playsElsewhere(): Boolean = activeElsewhere != null

    /** The app left the screen: a song that is paused gives the active slot up sooner (see [pausedReleaseMs]). */
    fun onAppHidden() {
        executor.execute {
            if (pausedReleaseFuture == null) return@execute
            cancelPausedRelease()
            schedulePausedRelease()
        }
    }

    /**
     * A phone left paused stops being the active device after a while, so that Play in another
     * Spotify app plays there and not on a phone that was put away.
     */
    private fun schedulePausedRelease() {
        if (pausedReleaseFuture != null) return
        pausedReleaseFuture = executor.schedule({
            pausedReleaseFuture = null
            if (shutDown || !isDeviceActive || activePlay?.lastPlaying == true || pendingStart != null) return@schedule
            isDeviceActive = false
            pausedByRemote = false
            appendLog("paused for long; no longer the active device")
            sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = false)
            publishStatus()
        }, if (pausedByRemote) PAUSED_RELEASE_MS else pausedReleaseMs(), TimeUnit.MILLISECONDS)
    }

    private fun cancelPausedRelease() {
        pausedReleaseFuture?.cancel(false)
        pausedReleaseFuture = null
    }

    private fun scheduleDebouncedPut(delayMs: Long) {
        if (stateMachine.state !is DealerConnectionState.Connected) return
        // Which song starts is not known yet; the state is sent once it is.
        if (pendingStart != null && activePlay == null) return
        val sinceLast = clockElapsedMs() - lastPutElapsedMs
        if (sinceLast >= DEBOUNCE_PUT_DELAY_MS && delayMs == DEBOUNCE_PUT_DELAY_MS) {
            debouncePutFuture?.cancel(false)
            debouncePutFuture = null
            sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = isDeviceActive && activePlay != null)
            return
        }
        debouncePutFuture?.cancel(false)
        debouncePutFuture = executor.schedule({
            debouncePutFuture = null
            if (!shutDown && putDirty && stateMachine.state is DealerConnectionState.Connected &&
                (pendingStart == null || activePlay != null)
            ) {
                sendPutState(PutStateReason.PLAYER_STATE_CHANGED, isActive = isDeviceActive && activePlay != null)
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    /** Sends this device's state and returns the account's state the service answers with, if any. */
    private fun sendPutState(
        reason: PutStateReason,
        isActive: Boolean,
        explicitConnectionId: String? = null,
    ): ClusterDelta? {
        val connId = explicitConnectionId ?: (stateMachine.state as? DealerConnectionState.Connected)?.connectionId ?: return null
        val token = tokenProvider.currentToken() ?: return null
        putDirty = false
        lastPutElapsedMs = clockElapsedMs()

        val active = activePlay
        val nowEpoch = clockEpochMs()
        val descriptor = ConnectStateProto.DeviceDescriptor(
            deviceId = deviceId,
            sessionId = sessionId,
            displayName = displayName,
            clientId = ClientTokenClient.DEFAULT_WEB_CLIENT_ID,
            softwareVersion = softwareVersion,
            deviceType = ConnectDeviceType.fromPreference(storage.getDeviceTypePreference()),
            manufacturer = manufacturer,
            model = model,
        )
        val activeState = if (isActive && active != null) {
            ConnectStateProto.ActivePlayerState(
                snapshot = active.snapshot,
                trackId = active.trackId,
                playbackIdHex = active.playbackIdHex,
                contextUri = active.contextUri,
                positionTimestampMs = active.positionTimestampMs,
                activeSinceMs = activeSinceEpochMs,
                totalPlayedMs = active.totalPlayedMs,
            )
        } else {
            null
        }
        val payload = ConnectStateProto.buildPutState(
            device = descriptor,
            reason = reason,
            messageId = ++putMessageCounter,
            nowMs = nowEpoch,
            isActive = isActive && activeState != null,
            playerState = activeState,
            lastCommandDeviceId = lastCommandDeviceId,
            lastCommandId = lastCommandId,
        )

        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/devices/$deviceId"
        try {
            val response = httpClient.requestProtobuf(
                method = "PUT",
                url = url,
                token = token,
                body = payload,
                connectionId = connId,
            )
            if (response.isSuccess) {
                lostReason = null
                lostStates = 0
                val activeDevice = ConnectStateProto.parseActiveDeviceId(response.body)
                appendLog(
                    "PutState ${reason.label} ok active=$isActive clusterActive=" +
                        when {
                            activeDevice == null -> "none"
                            activeDevice == deviceId -> "self"
                            else -> "other"
                        },
                )
                if (reason == PutStateReason.NEW_DEVICE) appendLog("device registered")
                val answer = ClusterParser.parseStateAnswer(response.body) ?: return null
                val wasConfirmed = claimConfirmed
                stateOrder.accept(answer.serverTimeMs, clockElapsedMs())
                noteAccountState(answer)
                // The account had this phone as its active device and names another one now, though
                // the phone just reported playing: that device took over.
                if (isActive && wasConfirmed && activeElsewhere != null && holdsPlayback()) scheduleTakeoverCheck()
                return answer
            }
            appendLog("PutState ${reason.label} HTTP ${response.code}")
        } catch (error: Throwable) {
            appendLog("PutState ${reason.label} failed ${error.javaClass.simpleName}")
        }
        if (lostReason != PutStateReason.NEW_DEVICE) lostReason = reason
        lostStates++
        return null
    }

    private fun startPingTimer() {
        pingFuture?.cancel(false)
        pingFuture = executor.scheduleWithFixedDelay(
            ::keepConnection, DEALER_PING_INTERVAL_MS, DEALER_PING_INTERVAL_MS, TimeUnit.MILLISECONDS,
        )
    }

    /**
     * One beat of the open connection, on [executor]: a ping, and the state of a playing phone when
     * it would be older than [ACTIVE_REFRESH_INTERVAL_MS] at the next beat. Both leave in the same
     * moment because every separate transmission keeps a phone's radio awake for many seconds.
     * A state that did not reach the service, such as a pause, is sent again here a few times.
     */
    internal fun keepConnection() {
        if (shutDown || stateMachine.state !is DealerConnectionState.Connected) return
        liveSocket?.send("{\"type\":\"ping\"}")
        val lost = lostReason.takeIf { lostStates <= LOST_STATE_REPEATS && (pendingStart == null || activePlay != null) }
        if (lost == null && (!isDeviceActive || activePlay?.lastPlaying != true)) return
        val nowMs = clockElapsedMs()
        if (lost == null && nowMs - lastPutElapsedMs + DEALER_PING_INTERVAL_MS <= ACTIVE_REFRESH_INTERVAL_MS) return
        // The dealer answers each ping. Without an answer the connection is lost, and with it the
        // news that another device took over, so playback is not claimed again.
        val silentMs = nowMs - lastDealerMessageMs
        if (silentMs > DEALER_PING_INTERVAL_MS + DEALER_PONG_WAIT_MS) {
            appendLog("state not refreshed; dealer silent for ${silentMs / 1000}s")
        } else {
            val reason = if (lost == PutStateReason.NEW_DEVICE) lost else PutStateReason.PLAYER_STATE_CHANGED
            sendPutState(reason, isActive = isDeviceActive && activePlay != null)
        }
    }

    private fun scheduleFocusCheck() {
        focusCheckFuture?.cancel(false)
        focusCheckFuture = executor.schedule({
            if (shutDown) return@schedule
            // Still paused by that loss: a song that was resumed or paused by hand since is left alone.
            val connectPlaying = isDeviceActive && !handedOff && activePlay?.lastPlaying == false &&
                latestSnapshot?.pauseReason == ConnectPauseReason.AUDIO_FOCUS_LOSS
            val otherAudio = hostControl?.isOtherAudioActive() == true
            if (focusLossGuard.evaluateResume(clockElapsedMs(), connectPlaying, otherAudioActive = otherAudio)) {
                appendLog("resuming playback after transient audio focus loss")
                executeHostCommand(ConnectCommand(commandType = ConnectCommandType.RESUME))
            }
        }, FocusLossGuard.FOCUS_CHECK_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun handleHttpAuthRejection(rejectedBearer: String, code: Int) {
        if (shutDown) return
        appendLog("HTTP $code auth rejected")
        tokenProvider.markRejected(rejectedBearer)
        val refreshed = tokenProvider.refreshToken(rejectedBearer)
        val renewed = refreshed != null && refreshed.accessToken != rejectedBearer
        val pauseMs = authRejections.pauseAfterRejection(clockElapsedMs())
        if (renewed && pauseMs == 0L) {
            evaluateConnection(clockElapsedMs())
            return
        }
        applyConnectionEffects(stateMachine.onAuthRejected())
        if (renewed) scheduleRetry(pauseMs) else awaitSignInService()
        publishStatus()
    }

    /** Reads the account's state. [applied] when it replaces what is known, so that older updates are left out. */
    private fun fetchObserverCluster(token: SpotifyToken, applied: Boolean = false): ClusterSnapshot? {
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val body = "{\"member_type\":\"CONNECT_STATE\",\"device\":{\"device_info\":{\"capabilities\":{\"can_be_player\":false,\"hidden\":true,\"needs_full_player_state\":true}}}}"
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/devices/$observerId"
        return try {
            val response = httpClient.requestJson(
                method = "PUT",
                url = url,
                token = token,
                jsonBody = body,
                connectionId = connId,
            )
            if (!response.isSuccess) return null
            val root = JsonCodec.parseObjectOrNull(String(response.body, StandardCharsets.UTF_8)) ?: return null
            val snapshot = ClusterParser.parseObserverSnapshot(root, ownIds)
            if (applied) stateOrder.accept(snapshot.serverTimeMs, clockElapsedMs())
            snapshot.inLocalTime(clockEpochMs())
        } catch (_: Throwable) {
            null
        }
    }

    private fun releaseObserverAsync() {
        val token = tokenProvider.currentToken() ?: return
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/devices/$observerId"
        try {
            httpClient.requestJson(method = "DELETE", url = url, token = token, connectionId = connId)
        } catch (_: Throwable) {
        }
    }

    private fun sendSpclientPlayCommand(
        token: SpotifyToken,
        targetDeviceId: String,
        trackId: String?,
        positionMs: Long,
        list: MirrorList? = null,
        pageOptions: PageOptions? = null,
    ): ConnectResult {
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val commandObj = if (trackId != null) {
            val uri = TrackUri.itemUri(trackId) ?: "${TrackUri.TRACK_PREFIX}$trackId"
            val options = mutableMapOf<String, Any?>(
                "license" to "on-demand",
                "skip_to" to if (list == null) {
                    JsonCodec.obj("track_uri" to uri)
                } else {
                    JsonCodec.obj("page_index" to 0, "track_index" to list.index, "track_uri" to uri)
                },
                "player_options_override" to if (pageOptions == null) {
                    JsonCodec.obj()
                } else {
                    JsonCodec.obj(
                        "shuffling_context" to pageOptions.shuffle,
                        "repeating_context" to (pageOptions.repeat == 1),
                        "repeating_track" to (pageOptions.repeat == 2),
                    )
                },
            )
            if (positionMs > 1_500L) {
                options["seek_to"] = positionMs
            }
            val context = if (list == null) {
                JsonCodec.obj("uri" to uri, "url" to "context://$uri", "metadata" to JsonCodec.obj())
            } else {
                // The songs are named in the order Spotishit plays them, which can differ from the
                // order of the playlist or album they come from. An address to load the list from
                // ("url") is left out on purpose: the service would use that list instead of these songs.
                val songs = list.tracks.map { JsonCodec.obj("uri" to it) }
                JsonCodec.obj(
                    "uri" to list.contextUri,
                    "metadata" to JsonCodec.obj(),
                    "pages" to JsonCodec.arr(JsonCodec.obj("tracks" to JsonCodec.arr(*songs.toTypedArray()))),
                )
            }
            JsonCodec.obj(
                "endpoint" to "play",
                "context" to context,
                "play_origin" to JsonCodec.obj("feature_identifier" to "spotishit", "feature_version" to "connect"),
                "options" to JsonCodec.obj(*options.map { it.key to it.value }.toTypedArray()),
            )
        } else {
            JsonCodec.obj("endpoint" to "transfer")
        }
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/player/command/from/$observerId/to/$targetDeviceId"
        val payload = JsonCodec.stringify(JsonCodec.obj("command" to commandObj))
        return executeControlHttp(method = "POST", url = url, token = token, body = payload, connId = connId)
    }

    private fun sendSpclientPauseCommand(token: SpotifyToken, targetDeviceId: String): ConnectResult {
        val connId = (stateMachine.state as? DealerConnectionState.Connected)?.connectionId
        val url = "${ConnectHttpClient.SPCLIENT_BASE}connect-state/v1/player/command/from/$observerId/to/$targetDeviceId"
        val body = JsonCodec.stringify(JsonCodec.obj("command" to JsonCodec.obj("endpoint" to "pause")))
        return executeControlHttp(method = "POST", url = url, token = token, body = body, connId = connId)
    }

    private fun executeControlHttp(
        method: String,
        url: String,
        token: SpotifyToken,
        body: String?,
        connId: String?,
    ): ConnectResult {
        return try {
            val response = httpClient.requestJson(
                method = method,
                url = url,
                token = token,
                jsonBody = body,
                connectionId = connId,
            )
            when {
                response.isSuccess -> ConnectResult.ok()
                response.code == 401 || response.code == 403 -> ConnectResult.failure(
                    "Spotify authorization required (HTTP ${response.code})",
                )
                response.code == 429 -> ConnectResult.failure(
                    "Rate limited by Spotify Connect",
                    retryable = true,
                    retryAfterMs = response.retryAfterSeconds.coerceAtLeast(1L) * 1000L,
                )
                response.code == 404 -> ConnectResult.failure("Remote device not found")
                else -> ConnectResult.failure(
                    "Connect command failed (HTTP ${response.code})",
                    retryable = response.code >= 500,
                )
            }
        } catch (error: Throwable) {
            ConnectResult.failure(error.message ?: "Network failure", retryable = true).copy(unanswered = true)
        }
    }

    private fun publishStatus() {
        val next = computeConnectStatus()
        if (next == currentStatus) return
        currentStatus = next
        onStatusChanged?.invoke(next)
    }

    private fun computeConnectStatus(): ConnectStatus {
        val snapshot = latestSnapshot
        val connState = stateMachine.state
        val ready = connState is DealerConnectionState.Connected
        val authenticated = tokenProvider.currentToken() != null &&
            connState !is DealerConnectionState.WaitingForAuth &&
            connState !is DealerConnectionState.LoggedOut

        val (text, badge) = when (connState) {
            is DealerConnectionState.Disabled -> "Off" to ConnectBadgeLevel.NEUTRAL
            is DealerConnectionState.WaitingForAuth -> connState.reason to ConnectBadgeLevel.WARN
            is DealerConnectionState.LoggedOut -> "Signed out for this session" to ConnectBadgeLevel.WARN
            is DealerConnectionState.Connecting -> "Connecting to Spotify" to ConnectBadgeLevel.NEUTRAL
            is DealerConnectionState.BackoffWaiting -> "Reconnecting to Spotify" to ConnectBadgeLevel.WARN
            is DealerConnectionState.Connected -> {
                val reportable = snapshot != null &&
                    snapshot.reportableToExternalSync &&
                    (snapshot.spotifyTrackId != null || TrackUri.itemId(snapshot.trackUri) != null)
                val active = activePlay
                val playing = active?.lastPlaying == true ||
                    (reportable && snapshot?.state == ConnectPlaybackState.PLAYING)
                when {
                    handedOff -> "Playback moved to another device" to ConnectBadgeLevel.OK
                    snapshot != null && !snapshot.reportableToExternalSync && snapshot.trackUri != null ->
                        "Playing from ${snapshot.providerLabel.ifBlank { "external source" }} · not shared" to ConnectBadgeLevel.NEUTRAL
                    !reportable -> "Connected · Ready for Connect playback" to ConnectBadgeLevel.OK
                    playing -> "Playing on Spotify as $displayName" to ConnectBadgeLevel.OK
                    !isDeviceActive && !mirrorHolds() -> "Connected · Ready for Connect playback" to ConnectBadgeLevel.OK
                    active != null && (active.lastPositionMs > 0L || (snapshot?.positionMs ?: 0L) > 0L) ->
                        "Paused on Spotify as $displayName" to ConnectBadgeLevel.OK
                    else -> "Connected · Ready for Connect playback" to ConnectBadgeLevel.OK
                }
            }
        }

        val active = activePlay
        val hasPlayback = active != null &&
            (active.lastPlaying || active.lastPositionMs > 0L || (snapshot?.positionMs ?: 0L) > 0L)
        val label = if (ready && hasPlayback) displayName else null
        return ConnectStatus(
            ready = ready,
            authenticated = authenticated,
            statusText = text,
            nowPlayingLabel = label,
            badgeLevel = badge,
        )
    }

    private fun closeLiveSocket() {
        liveSocket?.close()
        liveSocket = null
    }

    private fun cancelIdleTimer() {
        idleFuture?.cancel(false)
        idleFuture = null
    }

    private fun cancelConnectionScopedTimers() {
        pingFuture?.cancel(false)
        pingFuture = null
        debouncePutFuture?.cancel(false)
        debouncePutFuture = null
        takeoverFuture?.cancel(false)
        takeoverFuture = null
        cancelIdleTimer()
        cancelPausedRelease()
    }

    private fun cancelAllTimers() {
        retryFuture?.cancel(false)
        retryFuture = null
        focusCheckFuture?.cancel(false)
        focusCheckFuture = null
        pendingStartFuture?.cancel(false)
        pendingStartFuture = null
        cancelConnectionScopedTimers()
    }

    private fun appendLog(line: String) {
        val formatted = String.format(Locale.US, "%tT %s", clockEpochMs(), line)
        synchronized(logRing) {
            logRing.addLast(formatted)
            while (logRing.size > MAX_LOG_ENTRIES) {
                logRing.removeFirst()
            }
        }
        val publicLine = when {
            line.startsWith("dealer connecting ") -> line
            line.startsWith("dealer connected") -> "dealer connected"
            line == "device registered" -> line
            line.startsWith("PutState ${PutStateReason.NEW_DEVICE.label}") -> line
            line.startsWith("PutState ${PutStateReason.PLAYER_STATE_CHANGED.label}") -> line
            line.startsWith("PutState ${PutStateReason.BECAME_INACTIVE.label}") -> line
            line.startsWith("Connect cluster ") -> line
            line.startsWith("play count page ") -> line
            // What a report about playback that moved, stopped or started by itself needs.
            line.startsWith("remote command ") -> line
            line.startsWith("remote start ") -> line
            line.startsWith("playback moved ") -> line
            line.startsWith("takeover check ") -> line
            line.startsWith("rejoined") -> line
            line.startsWith("paused for long") -> line
            line.startsWith("state not refreshed") -> line
            line.startsWith("sent ") -> line
            // The reason can hold text from the network, so only its kind is shown.
            line.startsWith("dealer closed reason=") -> line.substringBefore(':')
            else -> null
        }
        if (publicLine != null) {
            try {
                android.util.Log.i("SpotishitConnect", String.format(Locale.US, "%tT %s", clockEpochMs(), publicLine))
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val DEBOUNCE_PUT_DELAY_MS: Long = 400L
        const val DELAYED_COMMAND_PUT_MS: Long = 600L
        const val IDLE_INACTIVE_DELAY_MS: Long = 10_000L
        const val DEALER_PING_INTERVAL_MS: Long = 30_000L

        /** The age the state of a playing phone may reach before it is sent again. */
        const val ACTIVE_REFRESH_INTERVAL_MS: Long = 45_000L

        /** How long the dealer may take to answer a ping. */
        const val DEALER_PONG_WAIT_MS: Long = 5_000L

        /** How often a state the service did not take is sent again with the ping. */
        const val LOST_STATE_REPEATS: Int = 3

        /** How long the phone stays the active device after a pause from another device. */
        const val PAUSED_RELEASE_MS: Long = 300_000L

        /** The time a song may take from the command to its first sound on a slow connection. */
        const val PENDING_START_MS: Long = 20_000L

        /** A stop at least this long, unlike the gap between two songs, makes the next play a new start. */
        const val NEW_START_GAP_MS: Long = 2_000L

        /**
         * The longest time between two playback samples that is counted in full, a little more
         * than the steady sample interval of ConnectManager plus scheduling delays.
         */
        const val MAX_SAMPLE_GAP_MS: Long = 7_000L
        private const val MAX_LOG_ENTRIES = 60

        /** How many handled updates are compared with a new one. */
        private const val KEPT_UPDATES = 4
    }
}
