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

package com.music.spotui.automix

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.stream.SoundFx
import java.util.WeakHashMap

/**
 * Automix: transitions that follow the music.
 *
 * While Automix is on, each player's sound processor measures the song as it plays
 * ([AutomixMeter]) and [AutomixStore] keeps what it learns. When a song nears its end, the
 * crossfade watcher asks [decide] when to start the blend, how long it lasts, where the next song
 * starts and whether the low ends are exchanged. The first time a song plays, its ending is not
 * known yet and the blend follows what the meter hears ([AutomixPlanner.liveFade]).
 *
 * Measuring needs the decoded audio, so audio offload stays off while Automix is on.
 */
object Automix {
    private const val TAG = "SpotishitAutomix"
    /** Preference in the sound settings that turns Automix on. */
    const val PREF_ENABLED = "automix"

    /** True while players should measure their audio for Automix. Read on the playback thread. */
    @JvmField
    @Volatile
    var metering = false

    private val expected = WeakHashMap<Any, Long>()
    private var lastKey: String? = null
    private var lastOutgoing: TrackShape? = null
    private var lastIncoming: TrackShape? = null
    private var lastPlan: AutomixPlan? = null
    private var lastTiming: TransitionTiming? = null
    private var lastStyleKey: String? = null

    @JvmStatic
    fun enabled(context: Context): Boolean = context.getSharedPreferences("spotishit_sound", 0).getBoolean(PREF_ENABLED, false)

    @JvmStatic
    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences("spotishit_sound", 0).edit().putBoolean(PREF_ENABLED, on).apply()
        refresh(context)
    }

    /** Reads the setting again. Called whenever the sound settings are reloaded. */
    @JvmStatic
    fun refresh(context: Context) {
        AutomixStore.attach(context)
        metering = enabled(context)
    }

    /** True when the players must hand decoded audio to the sound processor. */
    @JvmStatic
    fun needsPcm(): Boolean = metering

    /**
     * The widest time before the end of a song at which a blend may start. The next song is
     * prepared before this point, so the planner can start early on long quiet endings.
     */
    @JvmStatic
    fun window(fadeMs: Int): Int = maxOf(fadeMs, TrackShape.TAIL_MS.toInt())

    /** Notes that [player] is about to start at [startMs], so the meter can place what it hears. */
    @JvmStatic
    fun expect(player: Any?, startMs: Long) {
        if (player == null) return
        synchronized(expected) { expected[player] = startMs }
    }

    /**
     * Places the current measurement of [player] on the song's timeline. Called from the
     * crossfade watcher on the main thread.
     */
    @JvmStatic
    fun observe(player: Any?) {
        if (!metering || player !is ExoPlayer) return
        val meter = SoundFx.meterOf(player) ?: return
        val start = synchronized(expected) { expected[player] } ?: 0L
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        if (meter.observe(player.currentPosition, duration, start)) {
            synchronized(expected) { expected.remove(player) }
            if (meter.runStartMs() == AutomixMeter.UNKNOWN) Log.d(TAG, "measurement not placed (started away from $start ms)")
        }
    }

    /** What the crossfade watcher should do now. */
    class Decision(
        /** Start the blend now. */
        @JvmField val startNow: Boolean,
        @JvmField val fadeMs: Int,
        /** Where the incoming song starts; prepared on the standby player ahead of the blend. */
        @JvmField val incomingStartMs: Long,
        @JvmField val bassSwap: Boolean,
        /** When to check again, in milliseconds. */
        @JvmField val delayMs: Long,
        /** The transition style and timing of the blend, or null while nothing is known. */
        @JvmField val timing: TransitionTiming? = null,
    )

    /**
     * Decides the transition from [current] (playing on [outgoing], [durationMs] long, at
     * [positionMs]) into [next], with blends of at most [maxFadeMs].
     */
    @JvmStatic
    fun decide(
        outgoing: Any?,
        current: Any?,
        next: Any?,
        maxFadeMs: Int,
        durationMs: Long,
        positionMs: Long,
        standbyReady: Boolean,
    ): Decision {
        val remaining = durationMs - positionMs
        val outKey = SoundFx.automixKey(current)
        val inKey = SoundFx.automixKey(next)
        val outShape = AutomixStore.get(outKey)
        val inShape = AutomixStore.get(inKey)
        val key = "$outKey>$inKey@$durationMs/$maxFadeMs"
        val styleKey = "${Transitions.style().id}/${Transitions.tempoMatch()}"
        val plan: AutomixPlan?
        val timing: TransitionTiming?
        synchronized(this) {
            if (key != lastKey || outShape !== lastOutgoing || inShape !== lastIncoming || styleKey != lastStyleKey) {
                lastKey = key
                lastOutgoing = outShape
                lastIncoming = inShape
                lastStyleKey = styleKey
                lastPlan = AutomixPlanner.plan(outShape, inShape, durationMs, maxFadeMs, Transitions.tempoMatch())
                // The style is chosen once per pair of songs, so every check sees the same blend.
                lastTiming = lastPlan?.let {
                    Transitions.timing(it, outShape, inShape, durationMs, it.fadeMs, maxFadeMs, it.incomingStartMs)
                }
                lastPlan?.let { Log.i(TAG, "plan ${it.describe()}, style ${lastTiming?.style?.id}") }
                lastTiming?.let { Transitions.announce(it, durationMs) }
            }
            plan = lastPlan
            timing = lastTiming
        }
        if (plan != null && timing != null) {
            val until = timing.mixOutAtMs - positionMs
            if (until <= 0) {
                val fade = minOf(timing.fadeMs.toLong(), remaining.coerceAtLeast(500)).toInt()
                return Decision(true, fade, timing.standbyStartMs, plan.bassSwap && fade >= 4_000, 0, timing.copy(fadeMs = fade))
            }
            val delay = when {
                !standbyReady -> minOf(500L, until)
                until > 1_200 -> minOf(until - 1_000, 15_000L)
                else -> until
            }
            return Decision(false, timing.fadeMs, timing.standbyStartMs, plan.bassSwap, delay.coerceAtLeast(5), timing)
        }
        val meter = (outgoing as? ExoPlayer)?.let { SoundFx.meterOf(it) }
        val recent = meter?.recentDb(1_000) ?: Float.NaN
        val earlier = meter?.recentDb(1_000, 1_000) ?: Float.NaN
        val reference = meter?.referenceDb() ?: Float.NaN
        val fade = AutomixPlanner.liveFade(remaining, recent, earlier, reference, maxFadeMs)
        val start = AutomixPlanner.incomingStart(inShape)
        if (fade > 0) {
            Log.i(TAG, "live blend ${fade} ms with ${remaining} ms left (level ${"%.1f".format(recent)} dB, reference ${"%.1f".format(reference)} dB)")
            val length = minOf(fade.toLong(), remaining.coerceAtLeast(500)).toInt()
            // Without a plan the chosen style starts now; Smart uses a fade.
            val styled = Transitions.timing(null, outShape, inShape, durationMs, length, maxFadeMs, start)
            val timing = styled.copy(mixOutAtMs = positionMs, fadeMs = minOf(styled.fadeMs.toLong(), remaining.coerceAtLeast(500)).toInt())
            return Decision(true, timing.fadeMs, timing.standbyStartMs, false, 0, timing)
        }
        val window = AutomixPlanner.LIVE_WINDOW_MS + 1_000
        val delay = if (remaining > window) minOf(remaining - window + 500, if (standbyReady) 15_000L else 500L) else 250L
        return Decision(false, 0, start, false, delay.coerceAtLeast(20))
    }
}
