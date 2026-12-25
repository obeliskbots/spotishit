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

import kotlin.math.abs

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

/**
 * Spaces out new connections while the service keeps refusing the account's tokens. The first
 * refusals are answered with a new token at once, because a token usually has just expired. When
 * the new tokens are refused as well, each connection waits longer than the one before.
 */
class AuthRejectionGuard {
    private var rejections = 0
    private var lastAtMs = 0L

    /** Records a refusal at [nowMs] and returns how long to wait before the next connection. */
    fun pauseAfterRejection(nowMs: Long): Long {
        rejections = if (rejections > 0 && nowMs - lastAtMs <= FORGET_AFTER_MS) rejections + 1 else 1
        lastAtMs = nowMs
        val repeated = rejections - PROMPT_RENEWALS
        return if (repeated <= 0) 0L else ConnectStateMachine.computeBackoffDelayMs(repeated)
    }

    companion object {
        const val PROMPT_RENEWALS: Int = 2

        /** Longer than the longest pause, so a refusal after that pause still counts as repeated. */
        const val FORGET_AFTER_MS: Long = 2 * ConnectStateMachine.MAX_BACKOFF_MS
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
