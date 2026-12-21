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

package com.music.spotui.ui.components

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.SpicyPerformance
import kotlinx.coroutines.flow.drop
import kotlin.math.abs

/**
 * Direct draw-phase invalidation signal backed by [DrawModifierNode.invalidateDraw].
 *
 * Calling [invalidate] marks attached draw nodes dirty without writing Compose snapshot state,
 * avoiding GlobalSnapshotManager notifications, recomposition, and layout passes on periodic ticks.
 */
internal class DrawInvalidationSignal {
    private val listeners = ArrayList<() -> Unit>(2)

    fun add(listener: () -> Unit) {
        if (listener !in listeners) listeners.add(listener)
    }

    fun remove(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun invalidate() {
        for (i in 0 until listeners.size) {
            listeners[i].invoke()
        }
    }
}

/**
 * Draws [onDraw] behind the content and repaints directly whenever [signal] fires, without reading
 * or writing any Compose snapshot state.
 */
internal fun Modifier.drawBehindSignal(
    signal: DrawInvalidationSignal,
    onDraw: DrawScope.() -> Unit,
): Modifier = this then DrawSignalElement(signal, onDraw)

/**
 * Draws [onDraw] behind the content via [drawBehindSignal] when [signal] is provided, or standard
 * [drawBehind] when the caller drives redraws from snapshot state.
 */
internal fun Modifier.drawBehindOptionalSignal(
    signal: DrawInvalidationSignal?,
    onDraw: DrawScope.() -> Unit,
): Modifier = if (signal != null) drawBehindSignal(signal, onDraw) else drawBehind(onDraw)

private class DrawSignalElement(
    private val signal: DrawInvalidationSignal,
    private val onDraw: DrawScope.() -> Unit,
) : ModifierNodeElement<DrawSignalNode>() {
    override fun create(): DrawSignalNode = DrawSignalNode(signal, onDraw)

    override fun update(node: DrawSignalNode) {
        node.update(signal, onDraw)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "drawBehindSignal"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DrawSignalElement) return false
        return signal === other.signal && onDraw == other.onDraw
    }

    override fun hashCode(): Int = 31 * System.identityHashCode(signal) + onDraw.hashCode()
}

private class DrawSignalNode(
    private var signal: DrawInvalidationSignal,
    private var onDraw: DrawScope.() -> Unit,
) : Modifier.Node(), DrawModifierNode {
    private val invalidateCallback: () -> Unit = { if (isAttached) invalidateDraw() }

    override fun onAttach() {
        signal.add(invalidateCallback)
    }

    override fun onDetach() {
        signal.remove(invalidateCallback)
    }

    fun update(newSignal: DrawInvalidationSignal, newOnDraw: DrawScope.() -> Unit) {
        if (signal !== newSignal) {
            if (isAttached) signal.remove(invalidateCallback)
            signal = newSignal
            if (isAttached) signal.add(invalidateCallback)
        }
        onDraw = newOnDraw
    }

    override fun ContentDrawScope.draw() {
        onDraw()
        drawContent()
    }
}

/**
 * Local playback progress clock that extrapolates position from the last real player sample.
 *
 * Between drift resyncs, [positionAt] and [fractionAt] compute `anchorPosition + (now - anchorUptime) * speed`
 * without calling into [SongPlayer]. Invalidations go through [signal] directly into the draw phase.
 */
internal class PlaybackProgressClock(
    private val uptimeMs: () -> Long = SystemClock::uptimeMillis,
) {
    val signal = DrawInvalidationSignal()

    @Volatile
    var anchorPositionMs: Long = 0L
        private set

    @Volatile
    var anchorUptimeMs: Long = 0L
        private set

    @Volatile
    var durationMs: Long = 0L
        private set

    @Volatile
    var speed: Float = 1f
        private set

    @Volatile
    var playing: Boolean = false
        private set

    @Volatile
    var lastResyncUptimeMs: Long = 0L
        private set

    @Volatile
    private var overrideFraction: Float? = null

    @Volatile
    private var lastDrawnFraction: Float = -1f

    @Volatile
    var lastWidthPx: Float = 0f
        private set

    /** Records an authoritative player sample and invalidates attached draw nodes if visible state changed. */
    fun sync(
        positionMs: Long,
        durationMs: Long,
        speed: Float = 1f,
        playing: Boolean = this.playing,
        nowUptimeMs: Long = uptimeMs(),
    ) {
        val safeDuration = durationMs.coerceAtLeast(0L)
        val safePosition = if (safeDuration > 0L) positionMs.coerceIn(0L, safeDuration) else positionMs.coerceAtLeast(0L)
        val safeSpeed = if (speed.isFinite() && speed > 0f) speed else 1f
        anchorPositionMs = safePosition
        anchorUptimeMs = nowUptimeMs
        this.durationMs = safeDuration
        this.speed = safeSpeed
        this.playing = playing
        lastResyncUptimeMs = nowUptimeMs
        invalidateIfChanged(nowUptimeMs, force = true)
    }

    /** Reads position, duration, and speed once from [SongPlayer] and updates the local anchor. */
    fun syncFromPlayer(playing: Boolean, nowUptimeMs: Long = uptimeMs()) {
        val duration = runCatching { SongPlayer.getDuration() }.getOrDefault(0L)
        val position = runCatching { SongPlayer.getCurrentPosition() }.getOrDefault(0L)
        val rate = runCatching { SongPlayer.getPlaybackSpeed() }.getOrDefault(1f)
        sync(position, duration, rate, playing, nowUptimeMs)
    }

    /** Updates the playing flag locally, freezing the extrapolated position on pause. */
    fun setPlaying(playing: Boolean, nowUptimeMs: Long = uptimeMs()) {
        if (this.playing == playing) return
        anchorPositionMs = positionAt(nowUptimeMs)
        anchorUptimeMs = nowUptimeMs
        this.playing = playing
        invalidateIfChanged(nowUptimeMs, force = true)
    }

    /** Applies or clears a temporary drag preview fraction while the user scrubs a progress bar. */
    fun setScrubFraction(fraction: Float?) {
        overrideFraction = fraction?.coerceIn(0f, 1f)
        lastDrawnFraction = -1f
        signal.invalidate()
    }

    /** Commits a user seek locally so the bar stays at the target immediately without waiting for resync. */
    fun commitSeek(fraction: Float, nowUptimeMs: Long = uptimeMs()): Long {
        val clamped = fraction.coerceIn(0f, 1f)
        val knownDuration = durationMs.takeIf { it > 0L }
            ?: runCatching { SongPlayer.getDuration() }.getOrDefault(0L).coerceAtLeast(0L)
        val targetMs = (clamped * knownDuration.toFloat()).toLong().coerceIn(0L, knownDuration)
        overrideFraction = null
        durationMs = knownDuration
        anchorPositionMs = targetMs
        anchorUptimeMs = nowUptimeMs
        lastResyncUptimeMs = nowUptimeMs
        lastDrawnFraction = -1f
        signal.invalidate()
        return targetMs
    }

    /** Records the latest drawn bar width in pixels for adaptive tick spacing. */
    fun recordWidthPx(widthPx: Float) {
        if (widthPx > 0f) lastWidthPx = widthPx
    }

    /** Extrapolated playback position in milliseconds at [nowUptimeMs]. */
    fun positionAt(nowUptimeMs: Long = uptimeMs()): Long {
        val base = anchorPositionMs
        if (!playing || overrideFraction != null) {
            val dur = durationMs
            return if (dur > 0L) base.coerceIn(0L, dur) else base.coerceAtLeast(0L)
        }
        val elapsed = (nowUptimeMs - anchorUptimeMs).coerceAtLeast(0L)
        val advanced = base + (elapsed * speed).toLong()
        val dur = durationMs
        return if (dur > 0L) advanced.coerceIn(0L, dur) else advanced.coerceAtLeast(0L)
    }

    /** Extrapolated playback fraction in `[0f, 1f]` at [nowUptimeMs]. */
    fun fractionAt(nowUptimeMs: Long = uptimeMs()): Float {
        overrideFraction?.let { return it }
        val dur = durationMs
        if (dur <= 0L) return 0f
        return (positionAt(nowUptimeMs).toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    }

    /** True when enough time has elapsed since the last player sample to correct drift. */
    fun needsDriftResync(nowUptimeMs: Long = uptimeMs(), intervalMs: Long = DRIFT_RESYNC_MS): Boolean =
        playing && overrideFraction == null &&
            (lastResyncUptimeMs == 0L || nowUptimeMs - lastResyncUptimeMs >= intervalMs)

    /**
     * Suggested delay until the next visible progress step, clamped to `[minIntervalMs, maxIntervalMs]`.
     * Long tracks wake less often when a single pixel takes longer than [minIntervalMs].
     */
    fun nextStepMs(
        barWidthPx: Float = lastWidthPx,
        minIntervalMs: Long = DEFAULT_TICK_MS,
        maxIntervalMs: Long = MAX_TICK_MS,
    ): Long {
        val dur = durationMs
        if (!playing || dur <= 0L) return minIntervalMs
        val effectiveRate = if (speed.isFinite() && speed > 0f) speed else 1f
        val steps = if (barWidthPx >= 64f) barWidthPx else 1_000f
        val msPerPixel = (dur.toFloat() / (steps * effectiveRate)).toLong()
        return msPerPixel.coerceIn(minIntervalMs, maxIntervalMs)
    }

    /**
     * Fires [signal] only when the extrapolated fraction has moved by at least [minDelta] (or reached
     * an endpoint), avoiding redundant draw invalidations on stationary or ended tracks.
     */
    fun invalidateIfChanged(
        nowUptimeMs: Long = uptimeMs(),
        minDelta: Float = PROGRESS_EPSILON,
        force: Boolean = false,
    ): Boolean {
        val next = fractionAt(nowUptimeMs)
        val prev = lastDrawnFraction
        val moved = force || prev < 0f || abs(next - prev) >= minDelta ||
            ((next == 0f || next == 1f) && next != prev)
        if (!moved) return false
        lastDrawnFraction = next
        signal.invalidate()
        return true
    }

    companion object {
        /** Minimum visual fraction delta that triggers a hairline redraw. */
        const val PROGRESS_EPSILON = 0.001f

        /** Default minimum tick spacing while playing on Home (at most 1 frame/s). */
        const val DEFAULT_TICK_MS = 1_000L

        /** Upper bound on adaptive tick spacing for very long tracks or podcasts. */
        const val MAX_TICK_MS = 5_000L

        /** Authoritative player resync cadence while playing steadily to correct clock drift or external seeks. */
        const val DRIFT_RESYNC_MS = 8_000L
    }
}

/**
 * Remembers a [PlaybackProgressClock] synchronized with [SongPlayer] on track, playback state,
 * preparing state, route, and [SongPlayer.positionMs] changes, extrapolating locally between
 * periodic drift resyncs while the app is visible.
 */
@Composable
internal fun rememberSyncedProgressClock(
    playing: Boolean,
    songId: Int,
    preparing: Boolean = false,
    resyncKey: Any? = null,
    driftResyncMs: Long = PlaybackProgressClock.DRIFT_RESYNC_MS,
    onDriftResync: (() -> Unit)? = null,
): PlaybackProgressClock {
    val clock = remember { PlaybackProgressClock() }
    val playingNow by rememberUpdatedState(playing)
    val driftCallback by rememberUpdatedState(onDriftResync)

    LaunchedEffect(clock) {
        SongPlayer.positionMs.drop(1).collect {
            if (SpicyPerformance.analyze()) {
                clock.syncFromPlayer(playingNow)
            }
        }
    }

    LaunchedEffect(playing, preparing, songId, resyncKey) {
        clock.syncFromPlayer(playing)
        while (playing || preparing) {
            if (!SpicyPerformance.analyze()) {
                awaitVisible()
                clock.syncFromPlayer(playing)
                continue
            }
            val stepMs = if (preparing) 300L else clock.nextStepMs()
            visibleDelay(stepMs)
            if (!SpicyPerformance.analyze()) continue
            val now = SystemClock.uptimeMillis()
            if (preparing || clock.needsDriftResync(now, driftResyncMs)) {
                clock.syncFromPlayer(playing, now)
                driftCallback?.invoke()
            } else {
                clock.invalidateIfChanged(now)
            }
        }
    }

    return clock
}
