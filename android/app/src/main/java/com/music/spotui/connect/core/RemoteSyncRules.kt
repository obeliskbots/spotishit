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
package com.music.spotui.connect.core

import com.music.spotui.connect.protocol.JsonValue
import com.music.spotui.connect.protocol.TrackUri
import kotlin.math.abs

/**
 * Accepts repeated stale `replace_state` updates after two occurrences within 60 s,
 * and immediately accepts state when the local player currently holds no state (`idle`).
 */
class ResyncTracker {
    private val lock = Any()
    private var lastPrevId: String? = null
    private var count: Int = 0
    private var firstAtMs: Long = 0L

    fun insisted(prevId: String?, localStateId: String?, nowMs: Long): Boolean = synchronized(lock) {
        if (prevId.isNullOrEmpty() || prevId == localStateId) {
            lastPrevId = null
            count = 0
            return false
        }
        if (prevId != lastPrevId || nowMs - firstAtMs > WINDOW_MS) {
            lastPrevId = prevId
            count = 0
            firstAtMs = nowMs
        }
        count++
        if (count < INSISTED_COUNT) return false
        lastPrevId = null
        count = 0
        true
    }

    fun shouldAcceptReplaceState(
        prevStateRef: JsonValue.Obj?,
        localStateId: String?,
        nowMs: Long,
    ): Boolean {
        if (prevStateRef == null) return false
        if (idle(prevStateRef, localStateId)) return true
        return insisted(prevStateRef.optStringOrNull("state_id"), localStateId, nowMs)
    }

    fun reset() = synchronized(lock) {
        lastPrevId = null
        count = 0
        firstAtMs = 0L
    }

    companion object {
        const val INSISTED_COUNT: Int = 2
        const val WINDOW_MS: Long = 60_000L

        fun idle(prevStateRef: JsonValue.Obj?, localStateId: String?): Boolean =
            prevStateRef != null && localStateId.isNullOrEmpty()
    }
}

object StateMachineNavigator {
    const val DEFAULT_CHAIN_LENGTH: Int = 3

    fun stateUri(machine: JsonValue.Obj?, index: Int): String? {
        if (machine == null || index < 0) return null
        val states = machine.optArray("states") ?: return null
        val tracks = machine.optArray("tracks") ?: return null
        val state = states.optObject(index) ?: return null
        val trackIndex = state.optInt("track", -1)
        if (trackIndex < 0) return null
        val track = tracks.optObject(trackIndex) ?: return null
        val metadata = track.optObject("metadata")
        val uri = metadata?.optString("uri").orEmpty().ifEmpty { track.optString("uri") }
        return uri.takeIf { it.isNotEmpty() }
    }

    fun advanceChain(
        machine: JsonValue.Obj?,
        trackId: String?,
        max: Int = DEFAULT_CHAIN_LENGTH,
    ): List<String> {
        val states = machine?.optArray("states") ?: return emptyList()
        if (trackId.isNullOrEmpty() || max <= 0) return emptyList()

        var at = -1
        for (i in 0 until states.size) {
            if (trackId == TrackUri.extractTrackId(stateUri(machine, i))) {
                at = i
                break
            }
        }
        val ids = ArrayList<String>(max)
        val seen = HashSet<Int>()
        while (at >= 0 && seen.add(at) && ids.size < max) {
            val state = states.optObject(at) ?: break
            val advance = state.optObject("transitions")?.optObject("advance") ?: break
            if (!advance.has("state_index")) break
            at = advance.optInt("state_index", -1)
            val nextId = TrackUri.extractTrackId(stateUri(machine, at)) ?: break
            ids.add(nextId)
        }
        return ids
    }

    fun queueNeedsAlignment(
        localQueueTrackIds: List<String?>,
        currentIndex: Int,
        currentTrackId: String,
        wantedChain: List<String>,
    ): Boolean {
        if (wantedChain.isEmpty()) return false
        if (currentIndex < 0 || currentIndex >= localQueueTrackIds.size) return false
        if (localQueueTrackIds[currentIndex] != currentTrackId) return false
        if (localQueueTrackIds.size <= currentIndex + 1) return true
        for (i in wantedChain.indices) {
            val queuePos = currentIndex + 1 + i
            if (queuePos >= localQueueTrackIds.size) return true
            if (localQueueTrackIds[queuePos] != wantedChain[i]) return true
        }
        return false
    }
}

class FocusLossGuard {
    private val lock = Any()
    private var focusLossAtMs: Long = 0L
    private var foreignClusterAtMs: Long = 0L
    private var lastResumedAtMs: Long = Long.MIN_VALUE

    fun onAudioFocusLost(nowMs: Long) = synchronized(lock) {
        focusLossAtMs = nowMs
    }

    fun onForeignClusterActivity(nowMs: Long) = synchronized(lock) {
        foreignClusterAtMs = nowMs
    }

    fun evaluateResume(
        nowMs: Long,
        connectPlaying: Boolean,
        otherAudioActive: Boolean,
    ): Boolean = synchronized(lock) {
        val loss = focusLossAtMs
        if (loss <= 0L || nowMs - loss < FOCUS_CHECK_DELAY_MS) return false
        focusLossAtMs = 0L
        val grab = spotifyGrab(loss, foreignClusterAtMs, CLUSTER_WINDOW_MS)
        val sinceLastResume = if (lastResumedAtMs == Long.MIN_VALUE) {
            FOCUS_COOLDOWN_MS + 1L
        } else {
            nowMs - lastResumedAtMs
        }
        val shouldResume = resumeAfterFocus(
            connectPlaying = connectPlaying,
            spotifyGrab = grab,
            otherAudio = otherAudioActive,
            sinceLastResume = sinceLastResume,
        )
        if (shouldResume) {
            lastResumedAtMs = nowMs
        }
        shouldResume
    }

    companion object {
        const val CLUSTER_WINDOW_MS: Long = 8_000L
        const val FOCUS_COOLDOWN_MS: Long = 30_000L
        const val FOCUS_CHECK_DELAY_MS: Long = 1_500L

        fun spotifyGrab(
            lossTimestampMs: Long,
            clusterTimestampMs: Long,
            windowMs: Long = CLUSTER_WINDOW_MS,
        ): Boolean = lossTimestampMs > 0L && clusterTimestampMs > 0L &&
            abs(lossTimestampMs - clusterTimestampMs) <= windowMs

        fun resumeAfterFocus(
            connectPlaying: Boolean,
            spotifyGrab: Boolean,
            otherAudio: Boolean,
            sinceLastResume: Long,
        ): Boolean = connectPlaying && spotifyGrab && !otherAudio && sinceLastResume > FOCUS_COOLDOWN_MS
    }
}

object TakeoverGuard {
    const val POST_PUT_GRACE_MS: Long = 1_500L
    const val REMOTE_TRANSFER_GRACE_MS: Long = 5_000L

    fun shouldPauseLocalOnClusterChange(
        activeDeviceId: String?,
        ownDeviceIds: Set<String>,
        isLocallyActive: Boolean,
        nowMs: Long,
        lastPutMs: Long,
    ): Boolean {
        if (!isLocallyActive || activeDeviceId.isNullOrEmpty()) return false
        if (activeDeviceId in ownDeviceIds || activeDeviceId.startsWith("hobs_")) return false
        return nowMs - lastPutMs >= POST_PUT_GRACE_MS
    }

    fun shouldClearSelectedRemote(
        activeDeviceId: String?,
        selectedRemoteId: String?,
        selectedSinceMs: Long,
        nowMs: Long,
    ): Boolean {
        if (selectedRemoteId.isNullOrEmpty() || activeDeviceId.isNullOrEmpty()) return false
        if (activeDeviceId == selectedRemoteId) return false
        return nowMs - selectedSinceMs >= REMOTE_TRANSFER_GRACE_MS
    }

    fun shouldReleaseRemoteOnLocalResume(
        isLocalPlaying: Boolean,
        selectedRemoteId: String?,
        selectedSinceMs: Long,
        nowMs: Long,
    ): Boolean {
        if (!isLocalPlaying || selectedRemoteId.isNullOrEmpty()) return false
        return nowMs - selectedSinceMs >= REMOTE_TRANSFER_GRACE_MS
    }
}

class PendingTransferTracker {
    data class PendingAdjustment(
        val trackId: String,
        val seekPositionMs: Long?,
        val pauseAfterStart: Boolean,
    )

    private var pendingTrackId: String? = null
    private var pendingAtMs: Long = 0L
    private var pendingSeekMs: Long = 0L
    private var pendingPaused: Boolean = false

    val hasPending: Boolean
        get() = pendingTrackId != null

    fun begin(trackId: String, seekMs: Long, paused: Boolean, nowMs: Long) {
        pendingTrackId = trackId
        pendingAtMs = nowMs
        pendingSeekMs = seekMs.coerceAtLeast(0L)
        pendingPaused = paused
    }

    fun clear() {
        pendingTrackId = null
        pendingAtMs = 0L
        pendingSeekMs = 0L
        pendingPaused = false
    }

    fun onSnapshot(
        trackId: String?,
        isPlaying: Boolean,
        positionMs: Long,
        nowMs: Long,
    ): PendingAdjustment? {
        val wanted = pendingTrackId ?: return null
        if (nowMs - pendingAtMs > HOLD_MS) {
            clear()
            return null
        }
        if (trackId != wanted) return null
        if (!isPlaying && positionMs <= 0L && nowMs - pendingAtMs < SETTLE_MS) {
            return null
        }
        val seekTarget = if (pendingSeekMs > 1_500L && abs(positionMs - pendingSeekMs) > 2_500L) {
            pendingSeekMs
        } else {
            null
        }
        val shouldPause = pendingPaused && isPlaying
        clear()
        return PendingAdjustment(
            trackId = wanted,
            seekPositionMs = seekTarget,
            pauseAfterStart = shouldPause,
        )
    }

    companion object {
        const val HOLD_MS: Long = 20_000L
        const val SETTLE_MS: Long = 10_000L
    }
}
