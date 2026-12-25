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

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.audio.AudioOffloadPolicy
import com.music.spotui.audio.BitPerfect
import com.music.spotui.audio.OffloadCheck
import com.music.spotui.audio.PlaybackVisualizer
import com.music.spotui.audio.StreamingWakeMode
import com.music.spotui.automix.Automix
import com.music.spotui.automix.Transitions
import com.music.spotui.data.preferences.getCrossfadeMs
import com.music.spotui.data.preferences.isCrossfadeDjMode
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.play.PlayingBars
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.stream.SoundFx
import java.util.WeakHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The longest [PlayerOffload.isReadingFile] waits for the main thread. */
private const val FILE_CHECK_TIMEOUT_MS = 5_000L

/** The time Android gets to close an offloaded output before the next one is opened. */
private const val OFFLOAD_CLOSES_MS = 2_000L

/**
 * Decides which player may hand its audio to the phone's audio chip (hardware offload), which lets
 * the processor sleep while music plays. Only the active player may, and only while nothing needs
 * the decoded sound: effects, transitions, a visualizer that is seen, the picture of a video.
 *
 * Also knows for each player whether it reads from storage, which sets its wake lock.
 *
 * Which player is active is asked of [SongPlayer]. Main thread, unless a member says otherwise.
 */
internal class PlayerOffload(private val scope: CoroutineScope) {
    /** Whether each player reads from storage or the cache; guarded by itself, because workers ask too. */
    private val playerIsLocalSource = WeakHashMap<ExoPlayer, Boolean>()

    /** Whether each player was made for the Direct route; guarded by itself. */
    private val playerIsDirect = WeakHashMap<ExoPlayer, Boolean>()

    /** The player that plays a music video's sound track, which keeps decoded audio (see [applyTo]). */
    @Volatile
    var videoPlayer: ExoPlayer? = null

    /**
     * The standby player that takes over at a track boundary (no overlap) and whose offload
     * choice was made before it started; see [prepareBoundary]. Main thread.
     */
    private var boundaryPlayer: ExoPlayer? = null

    /**
     * The player that stays on decoded audio until its next track, because it was asked to seek
     * while hardware offload was allowed ([holdForSeek]) or because the audio chip did not
     * play its song ([replaceSilent]). Main thread.
     */
    private var decodedHold: ExoPlayer? = null

    /** The paused player whose offloaded output is being replaced ([renewPaused]). Main thread. */
    private var renewingPlayer: ExoPlayer? = null

    /** Notes a player that was just built; [direct] tells that it was made for the Direct route. */
    fun created(built: ExoPlayer, direct: Boolean) {
        synchronized(playerIsDirect) { playerIsDirect[built] = direct }
        synchronized(playerIsLocalSource) { playerIsLocalSource[built] = true }
    }

    fun isLocal(target: ExoPlayer): Boolean = synchronized(playerIsLocalSource) { playerIsLocalSource[target] ?: true }

    /** Records whether [target] reads from local storage/cache and updates its wake lock mode. */
    fun markLocality(target: ExoPlayer?, isLocal: Boolean) {
        if (target == null) return
        synchronized(playerIsLocalSource) {
            playerIsLocalSource[target] = isLocal
        }
        val active = target === SongPlayer.activeExoPlayer() || target === SongPlayer.standbyExoPlayer()
        runCatching { StreamingWakeMode.of(target).use(isActivePlayer = active, isLocalSource = isLocal) }
    }

    /**
     * Whether a player, the playing one or a prepared standby, has the saved file at [path] open.
     * Such a file must not be written over: the player keeps the positions it read from the
     * file's header and would continue in the middle of other bytes. Any thread; a worker thread
     * waits for the main thread, and gets true when the answer takes too long.
     */
    fun isReadingFile(path: String): Boolean {
        val local = synchronized(playerIsLocalSource) { playerIsLocalSource.filterValues { it }.keys.toList() }
        if (local.isEmpty()) return false
        fun open(): Boolean = local.any { player ->
            player.playbackState != Player.STATE_IDLE &&
                player.currentMediaItem?.localConfiguration?.uri?.path == path
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return open()
        val answer = FutureTask { open() }
        Handler(Looper.getMainLooper()).post(answer)
        return runCatching { answer.get(FILE_CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(true)
    }

    /** Whether a transition runs or could start, so that its processor has to stay in the audio chain. */
    fun isCrossfadeDjActiveOrConfigured(): Boolean {
        if (SongPlayer.isCrossfadeActive()) return true
        val ctx = SongPlayer.appCtx ?: return false
        return transitionsShapeSound(ctx)
    }

    /**
     * True when blends are on (Crossfade or Automix) and the chosen transition style changes the
     * sound of the songs (filters, echo, tape stop). Each player's transition processor then stays
     * in its audio chain, and hardware offload stays off, so the effect can be applied when the
     * blend starts.
     */
    private fun transitionsShapeSound(ctx: Context): Boolean {
        val blends = getCrossfadeMs(ctx) > 0 || Automix.metering
        return blends && (isCrossfadeDjMode(ctx) || Transitions.shapesSound())
    }

    /**
     * Re-evaluates hardware audio offload eligibility for the active player after sound settings,
     * DJ mode, or screen visibility changes.
     */
    fun refresh() {
        val ctx = SongPlayer.appCtx ?: return
        val active = SongPlayer.activeExoPlayer() ?: return
        applyTo(ctx, active, promoting = false)
    }

    /**
     * Moves the active player to decoded audio before a seek while hardware offload is allowed,
     * and keeps it there until its next track starts ([releaseHold]).
     *
     * A seek releases the offloaded audio track and opens a new one on the same offload stream
     * straight away. On the Pixel 7a the platform does not always reset that stream's position
     * in between: the new track then reports the old track's position (AudioTrack logs "startup
     * glitch detected"), and the player stays in BUFFERING, with the audio already loaded, until
     * the next track. Decoded audio is mixed by the platform and does not reuse the offload
     * stream. The rest of the song is decoded in software; the next track is evaluated again.
     * Call it on the player's application thread, before the seek.
     */
    fun holdForSeek() {
        val p = SongPlayer.activeExoPlayer() ?: return
        val context = SongPlayer.appCtx ?: return
        if (Looper.myLooper() != p.applicationLooper) return
        val mode = runCatching { p.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode }.getOrNull()
        if (mode == null || mode == TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED) return
        decodedHold = p
        applyTo(context, p, promoting = false)
    }

    /** Continues the current song with decoded audio after [OffloadCheck] found it silent. Main thread. */
    fun replaceSilent() {
        val p = SongPlayer.activeExoPlayer() ?: return
        val context = SongPlayer.appCtx ?: return
        decodedHold = p
        applyTo(context, p, promoting = false)
    }

    /**
     * Replaces the offloaded output of a song that has been paused for a while by a new one that has
     * not been started, so that the phone's audio chip sleeps (see [OffloadCheck]). The player first
     * changes to decoded audio, which closes the output, and then back: opened at once, the new output
     * could start with the position of the old one (see [holdForSeek]). It is filled from the
     * paused position with audio the player still holds, so Play is heard as soon as before. A song
     * that is played again in between stays on decoded audio until the next one. Main thread.
     */
    fun renewPaused() {
        val p = SongPlayer.activeExoPlayer() ?: return
        val context = SongPlayer.appCtx ?: return
        if (p.isPlaying || p.playbackState != Player.STATE_READY || SongPlayer.isCrossfadeActive() || decodedHold === p) return
        renewingPlayer = p
        applyTo(context, p, promoting = false)
        scope.launch(Dispatchers.Main) {
            delay(OFFLOAD_CLOSES_MS)
            renewingPlayer = null
            if (p.isPlaying) {
                decodedHold = p
            } else if (p === SongPlayer.activeExoPlayer()) {
                applyTo(context, p, promoting = false)
            }
        }
    }

    /** Ends the decoded-audio hold of [target] when a new track starts on it or it is released. */
    fun releaseHold(target: ExoPlayer?) {
        if (target != null && decodedHold === target) decodedHold = null
    }

    /**
     * Chooses hardware audio offload for a prepared standby player that is about to replace the
     * active player at a track boundary, while the standby is still paused. The track selection
     * change then resets its audio renderer before the first sample is heard; made after the start,
     * the same change would interrupt the song that has just begun. The outgoing player has
     * already played to the end of its track at this point. Without this, every song that starts
     * from a prepared standby was decoded in software for its whole length.
     */
    fun prepareBoundary(context: Context, target: ExoPlayer?) {
        if (target == null) return
        boundaryPlayer = target
        applyTo(context, target, promoting = true)
    }

    /** Whether [promoted] had its choice made by [prepareBoundary]. That choice is used up here. */
    fun takeBoundary(promoted: ExoPlayer): Boolean {
        val prepared = boundaryPlayer === promoted
        boundaryPlayer = null
        return prepared
    }

    /** Drops the standby of [prepareBoundary], which does not take over after all. */
    fun clearBoundary() {
        boundaryPlayer = null
    }

    /**
     * Applies the offload choice for [target]. [promoting] is true for a standby that is replacing
     * the active player at a track boundary: it is then treated as the active player, and the
     * handoff itself does not count as a crossfade.
     */
    fun applyTo(context: Context, target: ExoPlayer?, promoting: Boolean) {
        if (target == null) return
        // Only the active player may use hardware offload. The platform keeps one offloaded
        // stream per output, so a standby player that opened its own offloaded track would
        // invalidate the active one; each side then recreates its track and the other loses its
        // queued audio, which is heard as skips, stalls and position jumps. A standby is
        // re-evaluated when it is promoted (see SongPlayer.finalizeCrossfade).
        val standby = !promoting && SongPlayer.activeExoPlayer() != null && target !== SongPlayer.activeExoPlayer()
        // What the player holds decides, not what it was made for: one player plays Direct songs,
        // saved copies and downloads in turn. Off its own thread the item cannot be read; a
        // player made for Direct then keeps decoded audio.
        val holdsDirect = runCatching { AudioOffloadPolicy.isDirectItem(target.currentMediaItem) }
            .getOrElse { synchronized(playerIsDirect) { playerIsDirect[target] == true } }
        val directOwned = holdsDirect ||
            PlaybackStart.isDirectCodecScoped() ||
            PlaybackStart.isDirectOwnedBy(target)
        val soundFxActive = SoundFx.isProcessingActive(context, target)
        val params = runCatching { target.playbackParameters }.getOrNull()
        val speedOrPitchChanged = params != null &&
            (kotlin.math.abs(params.speed - 1f) > 0.001f || kotlin.math.abs(params.pitch - 1f) > 0.001f)
        val crossfadeActive = (SongPlayer.isCrossfadeActive() && !promoting) ||
            (target === SongPlayer.activeExoPlayer() && SongPlayer.activeFilter()?.enabled == true) ||
            (target === SongPlayer.standbyExoPlayer() && SongPlayer.standbyFilter()?.enabled == true) ||
            transitionsShapeSound(context)
        val liveVisualizer = SpicyPerformance.analyze() && (
            PlaybackVisualizer.INSTANCE.isActiveObserver() ||
                PlayingBars.isActiveObserver()
            )
        val held = decodedHold === target || renewingPlayer === target
        val chipPlays = OffloadCheck.trusted(context)
        // A music video's sound stays decoded: its picture is held to this player's position, and
        // offloaded playback reports the position in steps of a quarter of a second.
        val videoSound = target === videoPlayer
        val bitPerfect = BitPerfect.needsDecodedAudio()
        val playerMay = !standby && !held && chipPlays && !videoSound && !bitPerfect
        val enableOffload = playerMay && AudioOffloadPolicy.shouldEnableOffload(
            directOwned = directOwned,
            soundFxActive = soundFxActive,
            speedOrPitchChanged = speedOrPitchChanged,
            crossfadeActive = crossfadeActive,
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
                            "standby=$standby promoting=$promoting held=$held chipPlays=$chipPlays " +
                            "video=$videoSound bitPerfect=$bitPerfect direct=$directOwned fx=$soundFxActive " +
                            "speed=$speedOrPitchChanged crossfade=$crossfadeActive " +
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
}
