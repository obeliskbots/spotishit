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

/**
 * A playback position estimate that advances in real time between reports.
 *
 * The clock stores an anchor (a position observed at a wall-clock time) and advances it while
 * [start]ed. Every estimate is clamped to `[0, duration]` once a positive duration is known.
 * All methods are synchronized, so reports and reads may come from different threads.
 */
class VerifiedPlaybackClock {
    private var anchorPositionMs: Long = 0L
    private var anchorRealtimeMs: Long = 0L
    private var durationMs: Long = 0L
    private var running: Boolean = false

    /** A position and duration pair returned by every clock method. */
    data class Snapshot(
        val positionMs: Long,
        val durationMs: Long,
    )

    /**
     * Clears the anchor and stops the clock. The duration becomes [expectedDurationMs], clamped to
     * zero or more, until a report replaces it.
     */
    @Synchronized
    fun reset(expectedDurationMs: Long = 0L): Snapshot {
        anchorPositionMs = 0L
        anchorRealtimeMs = 0L
        durationMs = expectedDurationMs.coerceAtLeast(0L)
        running = false
        return snapshotLocked(0L)
    }

    /** Starts advancing from [nowMs]. A clock that is already running keeps its anchor. */
    @Synchronized
    fun start(nowMs: Long): Snapshot {
        if (!running) {
            anchorRealtimeMs = nowMs
            running = true
        }
        return snapshotLocked(nowMs)
    }

    /**
     * Replaces the anchor with a reported [positionMs] observed at [nowMs]. A positive
     * [reportedDurationMs] also replaces the duration.
     */
    @Synchronized
    fun reconcile(positionMs: Long, reportedDurationMs: Long, nowMs: Long): Snapshot {
        if (reportedDurationMs > 0) durationMs = reportedDurationMs
        anchorPositionMs = clamp(positionMs.coerceAtLeast(0L))
        anchorRealtimeMs = nowMs
        return snapshotLocked(nowMs)
    }

    /**
     * Applies a positive [reportedDurationMs] at [nowMs] and re-anchors the estimate at the
     * current position under the new duration. Non-positive values only return the current snapshot.
     */
    @Synchronized
    fun updateDuration(reportedDurationMs: Long, nowMs: Long): Snapshot {
        if (reportedDurationMs <= 0L) return snapshotLocked(nowMs)
        val estimate = estimatedPositionLocked(nowMs)
        anchorPositionMs = estimate
        anchorRealtimeMs = nowMs
        durationMs = reportedDurationMs
        anchorPositionMs = clamp(estimate)
        return snapshotLocked(nowMs)
    }

    /** Freezes the estimate at [nowMs] and stops the clock. */
    @Synchronized
    fun pause(nowMs: Long): Snapshot {
        anchorPositionMs = estimatedPositionLocked(nowMs)
        anchorRealtimeMs = nowMs
        running = false
        return Snapshot(anchorPositionMs, durationMs)
    }

    /** Returns the current estimate at [nowMs] without changing the clock. */
    @Synchronized
    fun snapshot(nowMs: Long): Snapshot = snapshotLocked(nowMs)

    private fun snapshotLocked(nowMs: Long): Snapshot =
        Snapshot(estimatedPositionLocked(nowMs), durationMs)

    private fun estimatedPositionLocked(nowMs: Long): Long {
        val elapsed = if (running) (nowMs - anchorRealtimeMs).coerceAtLeast(0L) else 0L
        return clamp(anchorPositionMs + elapsed)
    }

    private fun clamp(value: Long): Long =
        if (durationMs > 0L) value.coerceIn(0L, durationMs) else value.coerceAtLeast(0L)
}
