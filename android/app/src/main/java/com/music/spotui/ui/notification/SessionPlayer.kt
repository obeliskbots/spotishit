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

package com.music.spotui.ui.notification

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.audio.OutputVolume
import com.music.spotui.audio.PauseFade
import com.music.spotui.auto.CarArtwork
import com.music.spotui.auto.CarQueue
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.ResumePoint
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.di.TrackRepeat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.flow.firstOrNull

/**
 * The player as the media session sees it: the phone's or the web player, with the current song's
 * metadata, the queue as a car needs it, the state of a song that is being started and of a Cast
 * speaker. What a controller asks for goes to the app's own transport ([SongPlayer]) and queue.
 */
internal class SessionPlayer(base: Player, private val service: PlaybackService) : ForwardingPlayer(base) {
    private val state = service.currentSongState
    private val sessionListeners = CopyOnWriteArraySet<Player.Listener>()
    private val listenerProxies = ConcurrentHashMap<Player.Listener, Player.Listener>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val playerMetadata = SessionMetadataMemo(service::coverAddress)
    private val itemMetadata = SessionMetadataMemo(service::coverAddress)

    /**
     * Wraps each registered [Player.Listener] so callbacks driven by the single-item
     * [ExoPlayer] never overwrite the wrapper's augmented transport commands, resolved track
     * metadata, or framework-managed shuffle and repeat state.
     */
    private inner class ListenerProxy(
        private val delegate: Player.Listener,
    ) : Player.Listener by delegate {

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            delegate.onAvailableCommandsChanged(augmentSessionAvailableCommands(availableCommands))
        }

        override fun onEvents(player: Player, events: Player.Events) {
            delegate.onEvents(this@SessionPlayer, events)
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            delegate.onMediaMetadataChanged(getMediaMetadata())
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            delegate.onMediaItemTransition(getCurrentMediaItem() ?: mediaItem, reason)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            delegate.onPlaybackStateChanged(getPlaybackState())
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val reported = getPlayWhenReady()
            if (fadePauseToldReady && !reported) {
                if (!playWhenReady) fadePauseToldReady = false
                return
            }
            fadePauseToldReady = false
            delegate.onPlayWhenReadyChanged(reported, reason)
        }

        // Delegation leaves out the methods that Java interfaces have a body for, which are all
        // of this one, so each event the session needs has its method here. Without these three
        // the position on the lock screen ran on while a call held the audio, or at another speed.
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val reported = isPlaying()
            if (fadePauseToldPlaying && !reported) {
                if (!wrappedPlayer.playWhenReady) fadePauseToldPlaying = false
                return
            }
            fadePauseToldPlaying = false
            delegate.onIsPlayingChanged(reported)
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            delegate.onPlaybackSuppressionReasonChanged(getPlaybackSuppressionReason())
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            delegate.onPlaybackParametersChanged(playbackParameters)
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            delegate.onShuffleModeEnabledChanged(getShuffleModeEnabled())
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            delegate.onRepeatModeChanged(getRepeatMode())
        }

        // While a car is connected the session reports the queue timeline (see
        // carQueueTimeline); the player's own single-item timeline and positions are mapped
        // onto it, so the timeline, the current index and the positions always agree.
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            delegate.onTimelineChanged(getCurrentTimeline(), reason)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            delegate.onPositionDiscontinuity(carPosition(oldPosition), carPosition(newPosition), reason)
        }
    }

    // ------------------------------------------------------------------------------------
    // Car queue

    /** The queue timeline last built, and what it was built from. */
    private var carTimeline: CarQueue.QueueTimeline? = null
    private var carTimelineQueue: List<SongsModel>? = null
    private var carTimelineKey: List<Any?>? = null

    /** The queue row of the timeline's first window. */
    private var carWindowStart = 0

    /**
     * The queue around the current song as a timeline, while a car is connected and the
     * player holds a song; null otherwise, when the player's own timeline is reported.
     * Rebuilt only when the queue, the current row, its length or its metadata change.
     */
    private fun carQueueTimeline(): CarQueue.QueueTimeline? {
        if (!service.carActive || service.showingWeb) return null
        if (super.getCurrentTimeline().isEmpty) return null
        val queue = state.queue.value
        val songId = state.songId.value
        val stored = state.songIndex.value
        val row = if (stored in queue.indices && queue[stored].id == songId) stored else queue.indexOfFirst { it.id == songId }
        if (row < 0) return null
        val range = CarQueue.window(queue.size, row)
        if (range.isEmpty()) return null
        val reported = getDuration()
        val durationUs = if (reported == C.TIME_UNSET || reported <= 0L) C.TIME_UNSET else reported * 1000L
        val seekable = super.isCurrentMediaItemSeekable()
        val key = listOf(
            row,
            songId,
            range.first,
            range.last,
            durationUs,
            seekable,
            state.title.value,
            state.coverUri.value,
        )
        val cached = carTimeline
        if (cached != null && carTimelineQueue === queue && carTimelineKey == key) return cached
        val items = ArrayList<MediaItem>(range.count())
        val lengths = LongArray(range.count())
        val ids = ArrayList<Any>(range.count())
        val current = getCurrentMediaItem()
        for ((position, index) in range.withIndex()) {
            val song = queue[index]
            items += if (index == row && current != null) {
                // The playing row is the session's current item, with a cover the car can read.
                val art = CarArtwork.uri(service, state.coverUri.value)
                current.buildUpon().setMediaMetadata(current.mediaMetadata.buildUpon().setArtworkUri(art).build()).build()
            } else {
                service.carLibrary.tree.queueItem(song, index)
            }
            lengths[position] = if (song.durationMs > 0) song.durationMs * 1000L else C.TIME_UNSET
            ids += CarQueue.RowId(index, song.id)
        }
        val timeline = CarQueue.QueueTimeline(items, lengths, row - range.first, durationUs, seekable, ids)
        carTimeline = timeline
        carTimelineQueue = queue
        carTimelineKey = key
        carWindowStart = range.first
        return timeline
    }

    /** [position] of the player's own timeline, moved onto the car queue timeline when it is reported. */
    private fun carPosition(position: Player.PositionInfo): Player.PositionInfo {
        val timeline = carQueueTimeline() ?: return position
        val index = timeline.currentIndex
        val uid = timeline.getUidOfPeriod(index)
        return Player.PositionInfo(
            uid,
            index,
            getCurrentMediaItem(),
            uid,
            index,
            position.positionMs,
            position.contentPositionMs,
            position.adGroupIndex,
            position.adIndexInAdGroup,
        )
    }

    /** Plays the queue row shown at [windowIndex] of the car queue timeline. */
    private fun playCarQueueRow(windowIndex: Int) {
        val row = carWindowStart + windowIndex
        state.noteUserSelection()
        ResumePoint.noteSeek()
        service.skipToRow(row)
    }

    // ------------------------------------------------------------------------------------
    // A song that is being started

    /**
     * The current song as the session's only item while it is looked up, or waits for the
     * connection, and the player holds nothing; null otherwise.
     *
     * Media3 starts the foreground service only for a session that has an item. Without this
     * one the service would start when the song is found, which can be after the listener left
     * the app. Android then refuses the start and stops the app's network access, so the song
     * would not play.
     */
    private fun startingTimeline(): CarQueue.QueueTimeline? {
        if (!SongPlayer.awaitsSong || state.title.value.isBlank()) return null
        if (!super.getCurrentTimeline().isEmpty) return null
        val songId = state.songId.value
        val item = MediaItem.Builder().setMediaId(songId.toString()).setMediaMetadata(getMediaMetadata()).build()
        return startingSongTimeline(item, songId, getDuration())
    }

    /** The timeline the session reports in place of the player's own, or null. */
    private fun sessionTimeline(): CarQueue.QueueTimeline? = carQueueTimeline() ?: startingTimeline()

    /** Whether the session reports the current song as loading in place of the player's own state. */
    private fun showsStart(): Boolean =
        state.title.value.isNotBlank() && sessionShowsStart(
            awaitingStart = SongPlayer.awaitingStart,
            playerState = super.getPlaybackState(),
            playerPlayWhenReady = super.getPlayWhenReady(),
            holdsEarlierSong = SongPlayer.showsPreviousSong(),
        )

    private val emitStart = Runnable {
        val timeline = getCurrentTimeline()
        val playbackState = getPlaybackState()
        val playWhenReady = getPlayWhenReady()
        sessionListeners.forEach { listener ->
            listener.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            listener.onPlaybackStateChanged(playbackState)
            listener.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }
    }

    /** Runs [emit] now on the main thread, or after what already waits there when called from another one. */
    private fun onMain(emit: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) emit.run() else mainHandler.post(emit)
    }

    /** Tells the session that a song is being started, or that its start ended. */
    fun startChanged() {
        // A failed start that waits for the connection changes twice in a row; one report follows.
        mainHandler.removeCallbacks(emitStart)
        mainHandler.post(emitStart)
    }

    /** Tells the session that the queue it reports changed (a new queue, another row, a car). */
    fun notifyQueueChanged() = onMain {
        val timeline = getCurrentTimeline()
        sessionListeners.forEach { listener ->
            listener.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
        }
    }

    override fun getCurrentTimeline(): Timeline = sessionTimeline() ?: super.getCurrentTimeline()

    override fun getCurrentMediaItemIndex(): Int = sessionTimeline()?.currentIndex ?: super.getCurrentMediaItemIndex()

    @Deprecated("Deprecated in Player")
    override fun getCurrentWindowIndex(): Int = getCurrentMediaItemIndex()

    override fun getCurrentPeriodIndex(): Int = sessionTimeline()?.currentIndex ?: super.getCurrentPeriodIndex()

    override fun getMediaItemCount(): Int = sessionTimeline()?.windowCount ?: super.getMediaItemCount()

    override fun getNextMediaItemIndex(): Int {
        val timeline = carQueueTimeline() ?: return super.getNextMediaItemIndex()
        return (timeline.currentIndex + 1).takeIf { it < timeline.windowCount } ?: C.INDEX_UNSET
    }

    override fun getPreviousMediaItemIndex(): Int {
        val timeline = carQueueTimeline() ?: return super.getPreviousMediaItemIndex()
        return (timeline.currentIndex - 1).takeIf { it >= 0 } ?: C.INDEX_UNSET
    }

    // A browser pick, a voice request or a resume is started by the service itself, which
    // answers the session's request with no items (see LibraryCallback). The session then
    // sets that empty list on the player; it is ignored, so the start is not cleared.
    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        if (mediaItems.isEmpty()) return
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        if (mediaItems.isEmpty()) return
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    private fun catalogDurationMs(): Int {
        val queue = state.queue.value
        val songId = state.songId.value
        val index = state.songIndex.value
        val current = queue.getOrNull(index)?.takeIf { it.id == songId }
            ?: queue.firstOrNull { it.id == songId }
        return current?.durationMs ?: 0
    }

    // While the local player still holds the song before the current one (the current song
    // is prepared, or its start failed or was paused first), its length and position are that
    // song's; the current song's catalog length and start position are reported instead.
    private fun currentSongLength(reported: Long): Long =
        if (SongPlayer.showsPreviousSong()) C.TIME_UNSET else reported

    override fun getDuration(): Long =
        SpeakerCast.durationMs()?.takeIf { it > 0L }
            ?: resolveSessionDurationMs(currentSongLength(super.getDuration()), catalogDurationMs())

    override fun getContentDuration(): Long =
        SpeakerCast.durationMs()?.takeIf { it > 0L }
            ?: resolveSessionDurationMs(currentSongLength(super.getContentDuration()), catalogDurationMs())

    // While a Cast speaker is the output (see SpeakerCast), the session reports the speaker's
    // play state, position and volume, so the notification and lock screen follow it, the
    // playback service stays in the foreground while it plays, and volume keys reach it.

    override fun isPlaying(): Boolean =
        SpeakerCast.isPlaying() ?: (super.isPlaying() && !PauseFade.toPause(wrappedPlayer))

    override fun getCurrentPosition(): Long =
        SpeakerCast.positionMs()
            ?: if (SongPlayer.showsPreviousSong()) SongPlayer.getCurrentPosition() else super.getCurrentPosition()

    override fun getContentPosition(): Long =
        SpeakerCast.positionMs()
            ?: if (SongPlayer.showsPreviousSong()) SongPlayer.getCurrentPosition() else super.getContentPosition()

    override fun getBufferedPosition(): Long =
        SpeakerCast.positionMs() ?: super.getBufferedPosition()

    override fun getDeviceInfo(): DeviceInfo =
        if (OutputVolume.isActive) {
            DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMinVolume(0).setMaxVolume(OutputVolume.steps).build()
        } else {
            super.getDeviceInfo()
        }

    override fun getDeviceVolume(): Int =
        if (OutputVolume.isActive) {
            OutputVolume.step
        } else {
            super.getDeviceVolume()
        }

    override fun isDeviceMuted(): Boolean =
        if (OutputVolume.isActive) false else super.isDeviceMuted()

    @Deprecated("Deprecated in Player")
    override fun setDeviceVolume(volume: Int) {
        if (OutputVolume.isActive) {
            OutputVolume.setStep(volume)
        } else {
            @Suppress("DEPRECATION")
            super.setDeviceVolume(volume)
        }
    }

    override fun setDeviceVolume(volume: Int, flags: Int) {
        if (OutputVolume.isActive) {
            OutputVolume.setStep(volume)
        } else {
            super.setDeviceVolume(volume, flags)
        }
    }

    @Deprecated("Deprecated in Player")
    override fun increaseDeviceVolume() {
        @Suppress("DEPRECATION")
        if (!OutputVolume.adjust(true)) super.increaseDeviceVolume()
    }

    override fun increaseDeviceVolume(flags: Int) {
        if (!OutputVolume.adjust(true)) super.increaseDeviceVolume(flags)
    }

    @Deprecated("Deprecated in Player")
    override fun decreaseDeviceVolume() {
        @Suppress("DEPRECATION")
        if (!OutputVolume.adjust(false)) super.decreaseDeviceVolume()
    }

    override fun decreaseDeviceVolume(flags: Int) {
        if (!OutputVolume.adjust(false)) super.decreaseDeviceVolume(flags)
    }

    /** Tells the session that the Cast speaker's state, the output or its volume changed. */
    fun castChanged() = onMain {
        val playing = isPlaying()
        val playbackState = getPlaybackState()
        val playWhenReady = getPlayWhenReady()
        val info = getDeviceInfo()
        val volume = getDeviceVolume()
        val commands = getAvailableCommands()
        sessionListeners.forEach { listener ->
            listener.onAvailableCommandsChanged(commands)
            listener.onDeviceInfoChanged(info)
            listener.onDeviceVolumeChanged(volume, false)
            listener.onPlaybackStateChanged(playbackState)
            listener.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            listener.onIsPlayingChanged(playing)
        }
    }

    private var fadePauseToldReady = false
    private var fadePauseToldPlaying = false

    /** Tells the session that a pause was decided, or taken back, while the player still fades (see [PauseFade]). */
    fun pauseReported() = onMain {
        val playWhenReady = getPlayWhenReady()
        val playing = isPlaying()
        val toPause = PauseFade.toPause(wrappedPlayer)
        fadePauseToldReady = toPause && !playWhenReady
        fadePauseToldPlaying = toPause && !playing
        sessionListeners.forEach { listener ->
            listener.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            listener.onIsPlayingChanged(playing)
        }
    }

    /** Tells the session that the volume of the output changed, or whose volume the keys change. */
    fun volumeChanged() = onMain {
        val info = getDeviceInfo()
        val volume = getDeviceVolume()
        val commands = getAvailableCommands()
        sessionListeners.forEach { listener ->
            listener.onAvailableCommandsChanged(commands)
            listener.onDeviceInfoChanged(info)
            listener.onDeviceVolumeChanged(volume, false)
        }
    }

    override fun getMediaMetadata(): MediaMetadata =
        playerMetadata.resolve(
            base = super.getMediaMetadata(),
            title = state.title.value,
            artist = state.singer.value,
            album = state.songAlbum.value,
            coverUri = state.coverUri.value,
            artworkData = service.covers.current(),
        )

    override fun getCurrentMediaItem(): MediaItem? {
        val item = super.getCurrentMediaItem()
            ?: return startingTimeline()?.let { it.getWindow(it.currentIndex, Timeline.Window()).mediaItem }
        return withCurrentSong(item)
    }

    /** [item] of the player with the metadata of the current song. */
    private fun withCurrentSong(item: MediaItem): MediaItem {
        val merged = itemMetadata.resolve(
            base = item.mediaMetadata,
            title = state.title.value,
            artist = state.singer.value,
            album = state.songAlbum.value,
            coverUri = state.coverUri.value,
            artworkData = service.covers.current(),
        )
        return if (merged == item.mediaMetadata) {
            item
        } else {
            item.buildUpon().setMediaMetadata(merged).build()
        }
    }

    override fun getMediaItemAt(index: Int): MediaItem {
        sessionTimeline()?.let { timeline ->
            return timeline.getWindow(index, Timeline.Window()).mediaItem
        }
        val item = super.getMediaItemAt(index)
        return if (index == currentMediaItemIndex) withCurrentSong(item) else item
    }

    override fun addListener(listener: Player.Listener) {
        sessionListeners.add(listener)
        val proxy = ListenerProxy(listener)
        val previous = listenerProxies.put(listener, proxy)
        if (previous != null) {
            super.removeListener(previous)
        }
        super.addListener(proxy)
    }

    override fun removeListener(listener: Player.Listener) {
        sessionListeners.remove(listener)
        val proxy = listenerProxies.remove(listener)
        super.removeListener(proxy ?: listener)
    }

    fun notifyMetadataChanged() = onMain {
        val resolved = getMediaMetadata()
        val currentItem = getCurrentMediaItem()
        sessionListeners.forEach { listener ->
            listener.onMediaMetadataChanged(resolved)
            if (currentItem != null) {
                listener.onMediaItemTransition(
                    currentItem,
                    Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                )
            }
        }
    }

    fun notifyShuffleModeChanged() = onMain {
        val enabled = getShuffleModeEnabled()
        sessionListeners.forEach { listener ->
            listener.onShuffleModeEnabledChanged(enabled)
        }
    }

    fun notifyRepeatModeChanged() = onMain {
        val mode = getRepeatMode()
        sessionListeners.forEach { listener ->
            listener.onRepeatModeChanged(mode)
        }
    }

    override fun getShuffleModeEnabled(): Boolean =
        SpotifyWebPlayer.displayedSpotifyShuffleMode.isEnabled() || state.shuffle.value

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        val target = if (shuffleModeEnabled) SpotifyShuffleMode.SHUFFLE else SpotifyShuffleMode.OFF
        SpotifyWebPlayer.setSpotifyShuffleMode(target)
        state.updateShuffleState(false)
        notifyShuffleModeChanged()
        service.refreshSystemMediaButtons()
    }

    override fun getRepeatMode(): Int = when (state.trackRepeat.value) {
        TrackRepeat.OFF -> Player.REPEAT_MODE_OFF
        TrackRepeat.LIST -> Player.REPEAT_MODE_ALL
        TrackRepeat.ONCE, TrackRepeat.ON -> Player.REPEAT_MODE_ONE
    }

    override fun setRepeatMode(repeatMode: Int) {
        val target = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> TrackRepeat.ON
            Player.REPEAT_MODE_ALL -> TrackRepeat.LIST
            else -> TrackRepeat.OFF
        }
        state.setTrackRepeat(target)
        notifyRepeatModeChanged()
    }

    override fun getPlaybackState(): Int {
        if (SpeakerCast.active) {
            return if (SpeakerCast.isBuffering()) Player.STATE_BUFFERING else Player.STATE_READY
        }
        return if (showsStart()) Player.STATE_BUFFERING else super.getPlaybackState()
    }

    override fun getPlayWhenReady(): Boolean {
        SpeakerCast.isPlaying()?.let { return it }
        return showsStart() || (super.getPlayWhenReady() && !PauseFade.toPause(wrappedPlayer))
    }

    override fun hasNextMediaItem(): Boolean = true

    override fun hasPreviousMediaItem(): Boolean = true

    /**
     * Seeks the current song to [positionMs]. While the session wraps the phone's own player,
     * the seek goes through [SongPlayer.seekTo], which sends it to an active remote output (a
     * paired TV or a Cast speaker), a Direct attempt, the start target of a song that is
     * still being started (the player may still hold the previous song then), or the player.
     * Otherwise the remote output, a Direct attempt and then [local] take it. Only seeks
     * applied on this phone are saved for a cold start.
     */
    private fun seekCurrentItem(positionMs: Long, local: () -> Unit) {
        val own = SongPlayer.activeExoPlayer()
        if (own == null || wrappedPlayer === own) {
            SongPlayer.seekTo(positionMs)
            return
        }
        if (SongPlayer.forwardSeekToRemote(positionMs)) return
        ResumePoint.noteSeek()
        com.music.spotui.abloop.AbLoops.sought(positionMs)
        if (SongPlayer.seekDirect(positionMs)) return
        local()
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        carQueueTimeline()?.let { timeline ->
            if (mediaItemIndex == timeline.currentIndex) {
                seekCurrentItem(positionMs) { super.seekTo(super.getCurrentMediaItemIndex(), positionMs) }
            } else if (mediaItemIndex in 0 until timeline.windowCount) {
                playCarQueueRow(mediaItemIndex)
            }
            return
        }
        if (mediaItemIndex == 0 || mediaItemIndex == currentMediaItemIndex) {
            seekCurrentItem(positionMs) { super.seekTo(mediaItemIndex, positionMs) }
            return
        }
        // Another item of the session's window: queue navigation, left to the wrapped player.
        ResumePoint.noteSeek()
        if (wrappedPlayer === SongPlayer.activeExoPlayer()) SongPlayer.holdOffloadForSeek()
        super.seekTo(mediaItemIndex, positionMs)
    }

    override fun seekTo(positionMs: Long) {
        seekCurrentItem(positionMs) { super.seekTo(positionMs) }
    }

    // ForwardingPlayer passes the relative and default-position seeks straight to the wrapped
    // player. They are routed through the seeks above so a remote output receives them,
    // Direct keeps its own transport and the native player gets the offload seek hold. The
    // start position and the length come from the current song even while the player still
    // holds the previous one (see SongPlayer.relativeSeekBase and relativeSeekBound).
    override fun seekBack() {
        seekTo((SongPlayer.relativeSeekBase(currentPosition) - seekBackIncrement).coerceAtLeast(0L))
    }

    override fun seekForward() {
        val target = SongPlayer.relativeSeekBase(currentPosition) + seekForwardIncrement
        val length = SongPlayer.relativeSeekBound(duration, catalogDurationMs().toLong())
        seekTo(if (length != C.TIME_UNSET && length > 0L) target.coerceAtMost(length) else target)
    }

    override fun seekToDefaultPosition() {
        // In a car, Play on an ended player comes through here first. One that was prepared without an item
        // has ended too, and its stored song goes on where it was left.
        if (service.inCar && getPlaybackState() == Player.STATE_ENDED && super.getCurrentTimeline().isEmpty) return
        seekCurrentItem(0L) { super.seekToDefaultPosition() }
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        carQueueTimeline()?.let { timeline ->
            if (mediaItemIndex == timeline.currentIndex) {
                seekCurrentItem(0L) { super.seekToDefaultPosition(super.getCurrentMediaItemIndex()) }
            } else if (mediaItemIndex in 0 until timeline.windowCount) {
                // A tap on a song of the car's queue.
                playCarQueueRow(mediaItemIndex)
            }
            return
        }
        if (mediaItemIndex == 0 || mediaItemIndex == currentMediaItemIndex) {
            seekCurrentItem(0L) { super.seekToDefaultPosition(mediaItemIndex) }
            return
        }
        ResumePoint.noteSeek()
        if (wrappedPlayer === SongPlayer.activeExoPlayer()) SongPlayer.holdOffloadForSeek()
        super.seekToDefaultPosition(mediaItemIndex)
    }

    override fun getAvailableCommands(): Player.Commands {
        val base = augmentSessionAvailableCommands(super.getAvailableCommands())
        if (!OutputVolume.isActive) return base
        return base.buildUpon().apply { for (command in OUTPUT_VOLUME_COMMANDS) add(command) }.build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        isForcedSessionTransportCommand(command) ||
            (OutputVolume.isActive && command in OUTPUT_VOLUME_COMMANDS) ||
            super.isCommandAvailable(command)

    /**
     * A car prepares the session when it shows the app. Without a song that would end the empty
     * player, and the car would then draw its player controls over the library.
     */
    override fun prepare() {
        if (service.inCar && getCurrentTimeline().isEmpty && state.title.value.isBlank()) return
        super.prepare()
    }

    override fun play() {
        if (!service.showingWeb) SongPlayer.playByListener() else super.play()
    }

    override fun pause() {
        if (!service.showingWeb) SongPlayer.pauseByListener() else super.pause()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!service.showingWeb) {
            if (playWhenReady) SongPlayer.playByListener() else SongPlayer.pauseByListener()
        } else {
            super.setPlayWhenReady(playWhenReady)
        }
    }

    override fun seekToNext() = service.skip(forward = true)

    override fun seekToNextMediaItem() = service.skip(forward = true)

    override fun seekToPrevious() = service.skip(forward = false)

    override fun seekToPreviousMediaItem() = service.skip(forward = false)
}
