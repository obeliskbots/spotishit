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

package com.music.spotui.update

/** Network connection state reported to the notice UI. */
enum class NetworkState {
    ONLINE,
    LIMITED,
    OFFLINE,
}

/** Snapshot of ConnectivityManager capabilities and block status for the active network. */
data class ConnectivitySnapshot @JvmOverloads constructor(
    val hasActiveNetwork: Boolean,
    val hasInternet: Boolean,
    val validated: Boolean,
    val metered: Boolean,
    val downstreamKbps: Int,
    val blocked: Boolean,
    val captivePortal: Boolean = false,
) {
    val offline: Boolean get() = !hasActiveNetwork || !hasInternet || !validated || blocked || captivePortal
}

/** Result of evaluating network quality and hysteresis at a point in time. */
data class NetworkEvaluation(
    val state: NetworkState,
    val reason: String,
    val stuckStartActive: Boolean,
    val stuckSongTitle: String,
    val retryAfterMs: Long?,
    /**
     * True when [state] is [NetworkState.LIMITED] only because playback sources were slow to
     * start or answer, while the device's connection showed no sign of trouble: no low link
     * bandwidth and no slow or timed-out request to the app's own services.
     */
    val slowSourceOnly: Boolean = false,
)

/**
 * Pure-logic state machine that combines ConnectivityManager capabilities with app-observed
 * playback start times, slow first bytes, and stream/download timeouts, applying hysteresis so the
 * notice does not flicker on transient drops or brief recoveries.
 */
class NetworkQualityEngine(
    private val unmeteredSlowKbps: Int = DEFAULT_UNMETERED_SLOW_KBPS,
    private val meteredSlowKbps: Int = DEFAULT_METERED_SLOW_KBPS,
    private val stuckStartThresholdMs: Long = DEFAULT_STUCK_START_MS,
    private val slowFirstByteThresholdMs: Long = DEFAULT_SLOW_FIRST_BYTE_MS,
    private val severeFirstByteThresholdMs: Long = DEFAULT_SEVERE_FIRST_BYTE_MS,
    private val timeoutWindowMs: Long = DEFAULT_TIMEOUT_WINDOW_MS,
    private val repeatedTimeoutThreshold: Int = DEFAULT_REPEATED_TIMEOUT_COUNT,
    private val slowByteWindowMs: Long = DEFAULT_SLOW_BYTE_WINDOW_MS,
    private val repeatedSlowByteThreshold: Int = DEFAULT_REPEATED_SLOW_BYTE_COUNT,
    private val appLimitedHoldMs: Long = DEFAULT_APP_LIMITED_HOLD_MS,
    private val toOfflineDelayMs: Long = DEFAULT_TO_OFFLINE_DELAY_MS,
    private val toLimitedNetDelayMs: Long = DEFAULT_TO_LIMITED_NET_DELAY_MS,
    private val minDisplayHoldMs: Long = DEFAULT_MIN_DISPLAY_HOLD_MS,
    private val toOnlineDelayMs: Long = DEFAULT_TO_ONLINE_DELAY_MS,
    private val healthyTransferThresholdMs: Long = DEFAULT_HEALTHY_TRANSFER_MS,
    private val openingGraceMs: Long = DEFAULT_OPENING_GRACE_MS,
) {
    private var snapshot = ConnectivitySnapshot(
        hasActiveNetwork = true,
        hasInternet = true,
        validated = true,
        metered = false,
        downstreamKbps = 0,
        blocked = false,
    )

    private var activeStartToken: Long = 0L
    private var activeStartTitle: String = ""
    private var activeStartLocal: Boolean = false
    private var activeStartAtMs: Long = 0L

    private var externalPreparingSinceMs: Long = 0L
    private var externalPreparingTitle: String = ""

    private val timeoutTimestamps = ArrayDeque<Long>()
    private val slowByteTimestamps = ArrayDeque<Long>()

    private var appLimitedUntilMs: Long = 0L
    private var appLimitedReason: String = ""

    // Time of the last timeout or slow response from a request that does not depend on a playback
    // source (the app's own services). While it is recent, a limited state is attributed to the
    // connection; otherwise slow starts and source timeouts are attributed to the sources.
    private var networkEvidenceAtMs: Long = 0L

    private var shownState: NetworkState = NetworkState.ONLINE
    private var shownReason: String = "init"
    private var shownAtMs: Long = 0L

    private var pendingTarget: NetworkState? = null
    private var pendingSinceMs: Long = 0L

    /** Whether the app is on screen, and when it last came there. */
    private var onScreen: Boolean = true
    private var openedAtMs: Long? = null

    /**
     * Tells whether the app is on screen. A lost connection is only shown there, and after the app
     * was opened only once the phone had [openingGraceMs] to connect: Android holds back the
     * connection of a closed app and gives it back a moment after the app is opened.
     */
    @Synchronized
    fun onScreen(visible: Boolean, nowMs: Long) {
        if (visible && !onScreen) openedAtMs = nowMs
        onScreen = visible
    }

    @Synchronized
    fun updateConnectivity(next: ConnectivitySnapshot, nowMs: Long) {
        if (snapshot.offline && !next.offline) {
            timeoutTimestamps.clear()
            slowByteTimestamps.clear()
            appLimitedUntilMs = nowMs
            networkEvidenceAtMs = 0L
        }
        snapshot = next
    }

    @Synchronized
    fun onPlaybackStartRequested(token: Long, songTitle: String, isLocal: Boolean, nowMs: Long) {
        activeStartToken = token
        activeStartTitle = songTitle.trim()
        activeStartLocal = isLocal
        activeStartAtMs = nowMs
    }

    @Synchronized
    fun onPlaybackStartEnded(token: Long, succeeded: Boolean, timedOut: Boolean, nowMs: Long) {
        val matches = activeStartToken != 0L && (token == 0L || token == activeStartToken)
        if (matches) {
            val elapsed = (nowMs - activeStartAtMs).coerceAtLeast(0L)
            val wasLocal = activeStartLocal
            activeStartToken = 0L
            activeStartTitle = ""
            activeStartLocal = false
            activeStartAtMs = 0L
            if (!wasLocal) {
                if (timedOut) {
                    recordTimeoutLocked(nowMs)
                } else if (succeeded && elapsed >= severeFirstByteThresholdMs) {
                    appLimitedUntilMs = maxOf(appLimitedUntilMs, nowMs + appLimitedHoldMs)
                    appLimitedReason = "slow_start"
                } else if (succeeded && elapsed < healthyTransferThresholdMs) {
                    recordHealthyTransferLocked(elapsed, nowMs)
                } else if (succeeded && appLimitedUntilMs > nowMs) {
                    // Clear temporary slow-start hold quickly once playback actually started.
                    appLimitedUntilMs = minOf(appLimitedUntilMs, nowMs + 500L)
                }
            }
        }
        if (succeeded || timedOut) {
            externalPreparingSinceMs = 0L
            externalPreparingTitle = ""
        }
    }

    @Synchronized
    fun onExternalPreparing(active: Boolean, songTitle: String, nowMs: Long) {
        if (active) {
            if (externalPreparingSinceMs == 0L) {
                externalPreparingSinceMs = nowMs
            }
            if (songTitle.isNotBlank()) {
                externalPreparingTitle = songTitle.trim()
            }
        } else if (externalPreparingSinceMs > 0L) {
            val elapsed = (nowMs - externalPreparingSinceMs).coerceAtLeast(0L)
            externalPreparingSinceMs = 0L
            externalPreparingTitle = ""
            if (elapsed >= severeFirstByteThresholdMs) {
                appLimitedUntilMs = maxOf(appLimitedUntilMs, nowMs + appLimitedHoldMs)
                appLimitedReason = "slow_start"
            }
        }
    }

    /**
     * Records a timed-out request. [sourceSide] is true when the request went to a playback source
     * (an extension or an address it returned), so the timeout says more about that source than
     * about the device's connection.
     */
    @JvmOverloads
    @Synchronized
    fun recordTimeout(nowMs: Long, sourceSide: Boolean = false) {
        if (!sourceSide) networkEvidenceAtMs = nowMs
        recordTimeoutLocked(nowMs)
    }

    private fun recordTimeoutLocked(nowMs: Long) {
        timeoutTimestamps.addLast(nowMs)
        pruneOlderThan(timeoutTimestamps, nowMs - timeoutWindowMs)
        val startStuck = isStartStuckLocked(nowMs)
        val rawNet = classifyConnectivity(snapshot).first
        if (timeoutTimestamps.size >= repeatedTimeoutThreshold || startStuck || rawNet == NetworkState.LIMITED) {
            appLimitedUntilMs = maxOf(appLimitedUntilMs, nowMs + appLimitedHoldMs)
            appLimitedReason = "repeated_timeouts"
        }
    }

    /** Records a slow first response; [sourceSide] has the meaning described at [recordTimeout]. */
    @JvmOverloads
    @Synchronized
    fun recordSlowFirstBytes(elapsedMs: Long, nowMs: Long, sourceSide: Boolean = false) {
        if (elapsedMs < slowFirstByteThresholdMs) return
        if (!sourceSide) networkEvidenceAtMs = nowMs
        slowByteTimestamps.addLast(nowMs)
        pruneOlderThan(slowByteTimestamps, nowMs - slowByteWindowMs)
        if (elapsedMs >= severeFirstByteThresholdMs || slowByteTimestamps.size >= repeatedSlowByteThreshold) {
            appLimitedUntilMs = maxOf(appLimitedUntilMs, nowMs + appLimitedHoldMs)
            appLimitedReason = "slow_first_bytes"
        }
    }

    @Synchronized
    fun recordHealthyTransfer(elapsedMs: Long, nowMs: Long) {
        recordHealthyTransferLocked(elapsedMs, nowMs)
    }

    private fun recordHealthyTransferLocked(elapsedMs: Long, nowMs: Long) {
        if (elapsedMs >= healthyTransferThresholdMs) return
        val rawNet = classifyConnectivity(snapshot).first
        if (rawNet != NetworkState.ONLINE || isStartStuckLocked(nowMs)) return
        timeoutTimestamps.clear()
        slowByteTimestamps.clear()
        networkEvidenceAtMs = 0L
        if (appLimitedUntilMs > nowMs) {
            appLimitedUntilMs = minOf(appLimitedUntilMs, nowMs + 500L)
        }
    }

    @Synchronized
    fun reset() {
        activeStartToken = 0L
        activeStartTitle = ""
        activeStartLocal = false
        activeStartAtMs = 0L
        externalPreparingSinceMs = 0L
        externalPreparingTitle = ""
        timeoutTimestamps.clear()
        slowByteTimestamps.clear()
        appLimitedUntilMs = 0L
        appLimitedReason = ""
        networkEvidenceAtMs = 0L
        shownState = NetworkState.ONLINE
        shownReason = "init"
        shownAtMs = 0L
        pendingTarget = null
        pendingSinceMs = 0L
    }

    @Synchronized
    fun evaluate(nowMs: Long): NetworkEvaluation {
        pruneOlderThan(timeoutTimestamps, nowMs - timeoutWindowMs)
        pruneOlderThan(slowByteTimestamps, nowMs - slowByteWindowMs)

        val (rawNet, rawReason) = classifyConnectivity(snapshot)
        val startStuck = activeStartToken != 0L && !activeStartLocal &&
            (nowMs - activeStartAtMs) >= stuckStartThresholdMs
        val externalStuck = externalPreparingSinceMs > 0L &&
            (nowMs - externalPreparingSinceMs) >= stuckStartThresholdMs
        val stuckActive = startStuck || externalStuck
        val stuckTitle = when {
            startStuck && activeStartTitle.isNotBlank() -> activeStartTitle
            externalStuck && externalPreparingTitle.isNotBlank() -> externalPreparingTitle
            else -> activeStartTitle.ifBlank { externalPreparingTitle }
        }
        val appLimited = stuckActive || nowMs < appLimitedUntilMs

        val desiredState = when {
            rawNet == NetworkState.OFFLINE -> NetworkState.OFFLINE
            rawNet == NetworkState.LIMITED || appLimited -> NetworkState.LIMITED
            else -> NetworkState.ONLINE
        }
        val desiredReason = when {
            rawNet == NetworkState.OFFLINE -> rawReason
            stuckActive -> "stuck_start"
            nowMs < appLimitedUntilMs -> appLimitedReason.ifBlank { "app_slow" }
            rawNet == NetworkState.LIMITED -> rawReason
            else -> "recovered"
        }

        var retryAfterMs: Long? = null

        if (desiredState == shownState) {
            pendingTarget = null
            pendingSinceMs = 0L
            shownReason = desiredReason
        } else if (desiredState == NetworkState.OFFLINE && !onScreen) {
            // Nobody sees a loss while the app is closed, and most of them end when it is opened.
            pendingTarget = null
            pendingSinceMs = 0L
        } else {
            if (pendingTarget != desiredState) {
                pendingTarget = desiredState
                pendingSinceMs = nowMs
            }
            val dwellMs = when (desiredState) {
                NetworkState.OFFLINE -> toOfflineDelayMs
                NetworkState.LIMITED -> if (appLimited) 0L else toLimitedNetDelayMs
                NetworkState.ONLINE -> toOnlineDelayMs
            }
            var readyAt = pendingSinceMs + dwellMs
            if (desiredState == NetworkState.ONLINE && shownAtMs > 0L) {
                readyAt = maxOf(readyAt, shownAtMs + minDisplayHoldMs)
            }
            if (desiredState == NetworkState.OFFLINE) {
                openedAtMs?.let { readyAt = maxOf(readyAt, it + openingGraceMs) }
            }
            if (nowMs >= readyAt) {
                shownState = desiredState
                shownAtMs = nowMs
                shownReason = desiredReason
                pendingTarget = null
                pendingSinceMs = 0L
            } else {
                retryAfterMs = (readyAt - nowMs).coerceAtLeast(1L)
            }
        }

        // Schedule a follow-up check if a start/preparing clock is approaching 4 s.
        if (shownState != NetworkState.OFFLINE && !stuckActive) {
            val nextStuckAt = earliestStuckTimestamp()
            if (nextStuckAt != null) {
                val untilStuck = (nextStuckAt - nowMs).coerceAtLeast(1L)
                retryAfterMs = minOfNullable(retryAfterMs, untilStuck)
            }
        }

        // Schedule a follow-up check when appLimitedUntilMs expires.
        if (shownState == NetworkState.LIMITED && !stuckActive && rawNet == NetworkState.ONLINE && appLimitedUntilMs > nowMs) {
            val untilAppExpires = (appLimitedUntilMs - nowMs).coerceAtLeast(1L)
            retryAfterMs = minOfNullable(retryAfterMs, untilAppExpires)
        }

        val networkEvidence = rawNet == NetworkState.LIMITED ||
            (networkEvidenceAtMs > 0L && nowMs - networkEvidenceAtMs <= timeoutWindowMs)
        return NetworkEvaluation(
            state = shownState,
            reason = shownReason,
            stuckStartActive = stuckActive && shownState == NetworkState.LIMITED,
            stuckSongTitle = if (stuckActive && shownState == NetworkState.LIMITED) stuckTitle else "",
            retryAfterMs = retryAfterMs,
            slowSourceOnly = shownState == NetworkState.LIMITED && !networkEvidence,
        )
    }

    private fun isStartStuckLocked(nowMs: Long): Boolean {
        val startStuck = activeStartToken != 0L && !activeStartLocal &&
            (nowMs - activeStartAtMs) >= stuckStartThresholdMs
        val externalStuck = externalPreparingSinceMs > 0L &&
            (nowMs - externalPreparingSinceMs) >= stuckStartThresholdMs
        return startStuck || externalStuck
    }

    private fun earliestStuckTimestamp(): Long? {
        var earliest: Long? = null
        if (activeStartToken != 0L && !activeStartLocal) {
            earliest = activeStartAtMs + stuckStartThresholdMs
        }
        if (externalPreparingSinceMs > 0L) {
            val extAt = externalPreparingSinceMs + stuckStartThresholdMs
            earliest = if (earliest == null) extAt else minOf(earliest, extAt)
        }
        return earliest
    }

    private fun classifyConnectivity(s: ConnectivitySnapshot): Pair<NetworkState, String> {
        if (!s.hasActiveNetwork) return NetworkState.OFFLINE to "no_active_network"
        if (s.blocked) return NetworkState.OFFLINE to "blocked"
        if (s.captivePortal) return NetworkState.OFFLINE to "sign_in"
        if (!s.hasInternet || !s.validated) return NetworkState.OFFLINE to "no_internet"
        val threshold = if (s.metered) meteredSlowKbps else unmeteredSlowKbps
        if (s.downstreamKbps > 0 && s.downstreamKbps < threshold) {
            return NetworkState.LIMITED to if (s.metered) "low_bandwidth_metered" else "low_bandwidth"
        }
        return NetworkState.ONLINE to "ok"
    }

    private fun pruneOlderThan(queue: ArrayDeque<Long>, cutoffMs: Long) {
        while (queue.isNotEmpty() && queue.first() < cutoffMs) {
            queue.removeFirst()
        }
    }

    private fun minOfNullable(a: Long?, b: Long): Long = if (a == null) b else minOf(a, b)

    companion object {
        const val DEFAULT_UNMETERED_SLOW_KBPS = 150
        const val DEFAULT_METERED_SLOW_KBPS = 150
        const val DEFAULT_STUCK_START_MS = 10_000L
        const val DEFAULT_SLOW_FIRST_BYTE_MS = 6_000L
        const val DEFAULT_SEVERE_FIRST_BYTE_MS = 12_000L
        const val DEFAULT_TIMEOUT_WINDOW_MS = 45_000L
        const val DEFAULT_REPEATED_TIMEOUT_COUNT = 3
        const val DEFAULT_SLOW_BYTE_WINDOW_MS = 45_000L
        const val DEFAULT_REPEATED_SLOW_BYTE_COUNT = 3
        const val DEFAULT_APP_LIMITED_HOLD_MS = 8_000L
        const val DEFAULT_TO_OFFLINE_DELAY_MS = 800L
        const val DEFAULT_TO_LIMITED_NET_DELAY_MS = 3_500L
        const val DEFAULT_MIN_DISPLAY_HOLD_MS = 2_500L
        const val DEFAULT_TO_ONLINE_DELAY_MS = 1_500L
        const val DEFAULT_HEALTHY_TRANSFER_MS = 4_000L
        const val DEFAULT_OPENING_GRACE_MS = 2_000L
    }
}
