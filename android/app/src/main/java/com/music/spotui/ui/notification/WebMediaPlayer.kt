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

import com.music.spotui.stream.ProviderBridge
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.exoplayer.Renderer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.lyrics.SessionQueue
import com.music.spotui.lyrics.SpicyNotification

/**
 * A [SimpleBasePlayer] that mirrors the hidden Spotify web player into a media
 * session.
 *
 * Metadata comes from [CurrentSongState]; position, duration, audibility and
 * shuffle come from [SpotifyWebPlayer]. The queue is exposed as a
 * [SessionQueue] window so the notification and car controls can move through
 * it, while transport actions still run through the app's own playback path.
 */
class WebMediaPlayer(
    looper: Looper,
    private val currentSongState: CurrentSongState,
    private val onAdvance: (Boolean) -> Unit,
    private val artworkProvider: () -> ByteArray? = { null },
    private val onSkipToRow: ((Int) -> Unit)? = null,
    private val coverAddress: (String) -> Uri? = Uri::parse,
) : SimpleBasePlayer(looper) {

    private var lastBatteryRefreshAtMs = 0L
    private var lastBatteryPlaying = false
    private var lastBatterySongId = 0
    private var lastBatteryTitle: String? = null
    private var lastBatteryCover: String? = null
    private var lastBatteryQueueRef: List<SongsModel>? = null
    private var lastBatteryDurationMs = 0L

    override fun getState(): State {
        val title = currentSongState.title.value
        val artist = currentSongState.singer.value
        val cover = currentSongState.coverUri.value
        val songId = currentSongState.songId.value
        val mediaId = songId.toString()

        val currentMetadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .apply {
                normalizeSessionArtworkUriString(cover)?.let(coverAddress)?.let(::setArtworkUri)
                artworkProvider()?.let { bytes ->
                    setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
                currentSongState.songAlbum.value.takeIf { it.isNotBlank() }?.let(::setAlbumTitle)
            }
            .build()

        val queue = currentSongState.queue.value
        val currentIndex = webQueueCurrentIndex(
            queue,
            songId,
            currentSongState.songIndex.value,
        )
        val catalogDurationMs = queue.getOrNull(currentIndex)?.durationMs ?: 0
        val durationMs = resolveSessionDurationMs(
            if (SpotifyWebPlayer.durationMs > 0L) SpotifyWebPlayer.durationMs else C.TIME_UNSET,
            catalogDurationMs,
        ).takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val positionMs = SpotifyWebPlayer.positionMs.coerceAtLeast(0L)
        val windowStart = SessionQueue.start(queue, currentIndex)
        val window = SessionQueue.window(queue, windowStart)
        val windowCurrentIndex = currentIndex - windowStart

        val items: List<MediaItemData> = if (window.isEmpty()) {
            val mediaItem = MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(currentMetadata)
                .build()
            listOf(
                MediaItemData.Builder(mediaId)
                    .setMediaItem(mediaItem)
                    .setMediaMetadata(currentMetadata)
                    .setDurationUs(if (durationMs > 0) durationMs * 1000 else C.TIME_UNSET)
                    .setIsSeekable(true)
                    .build(),
            )
        } else {
            window.mapIndexed { index, song ->
                val uid = webQueueItemUid(index, song)
                val metadata = if (index == windowCurrentIndex) {
                    currentMetadata
                } else {
                    MediaMetadata.Builder()
                        .setTitle(song.title)
                        .setArtist(song.singer)
                        .apply {
                            normalizeSessionArtworkUriString(song.coverUri)?.let(coverAddress)?.let(::setArtworkUri)
                            song.album.takeIf { it.isNotBlank() }?.let(::setAlbumTitle)
                        }
                        .build()
                }
                val mediaItem = MediaItem.Builder()
                    .setMediaId(uid)
                    .setMediaMetadata(metadata)
                    .build()
                MediaItemData.Builder(uid)
                    .setMediaItem(mediaItem)
                    .setMediaMetadata(metadata)
                    .setDurationUs(
                        if (index == windowCurrentIndex && durationMs > 0) {
                            durationMs * 1000
                        } else {
                            C.TIME_UNSET
                        },
                    )
                    .setIsSeekable(index == windowCurrentIndex)
                    .build()
            }
        }

        val commands = webMediaPlayerCommands()

        return State.Builder()
            .setAvailableCommands(commands)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(
                ProviderBridge.current().notificationPlaying(SpotifyWebPlayer.isAudible),
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            )
            .setPlaylist(items)
            .setCurrentMediaItemIndex(windowCurrentIndex)
            .setContentPositionMs(positionMs)
            .setShuffleModeEnabled(SpotifyWebPlayer.displayedSpotifyShuffleMode.isEnabled())
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) SongPlayer.playByListener() else SongPlayer.pauseByListener()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(enabled: Boolean): ListenableFuture<*> {
        val mode = if (enabled) SpotifyShuffleMode.SHUFFLE else SpotifyShuffleMode.OFF
        if (SpotifyWebPlayer.setSpotifyShuffleMode(mode)) {
            invalidateState()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        SpicyNotification.begin()
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            -> onAdvance(false)

            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            -> onAdvance(true)

            Player.COMMAND_SEEK_TO_MEDIA_ITEM -> {
                val queue = currentSongState.queue.value
                val currentIndex = webQueueCurrentIndex(
                    queue,
                    currentSongState.songId.value,
                    currentSongState.songIndex.value,
                )
                val windowStart = SessionQueue.start(queue, currentIndex)
                val targetSong = SessionQueue.window(queue, windowStart).getOrNull(mediaItemIndex)
                // The chosen window row is passed on as its queue row, so another occurrence of
                // the playing song is a jump to that row, not a seek.
                val targetRow = windowStart + mediaItemIndex
                if (targetSong != null && targetRow != currentIndex) {
                    onSkipToRow?.invoke(targetRow)
                } else if (positionMs >= 0) {
                    SongPlayer.seekWebSession(positionMs)
                }
            }

            // A remote output takes the seek first, then a Direct attempt that owns the song,
            // then the web player (see SongPlayer.seekWebSession).
            else -> if (positionMs >= 0) {
                SongPlayer.seekWebSession(positionMs)
            }
        }
        return Futures.immediateVoidFuture()
    }

    /**
     * Pushes the current web state to the session, at most once a second unless
     * the song, title, queue, playing state, duration or [force] changed.
     */
    fun refresh(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val playing = ProviderBridge.current().notificationPlaying(SpotifyWebPlayer.isAudible)
        val songId = currentSongState.songId.value
        val title = currentSongState.title.value
        val cover = currentSongState.coverUri.value
        val queue = currentSongState.queue.value
        val durationMs = SpotifyWebPlayer.durationMs
        if (!force &&
            lastBatteryTitle == title &&
            lastBatteryCover == cover &&
            lastBatterySongId == songId &&
            lastBatteryPlaying == playing &&
            lastBatteryQueueRef === queue &&
            lastBatteryDurationMs == durationMs &&
            now - lastBatteryRefreshAtMs < Renderer.DEFAULT_DURATION_TO_PROGRESS_US
        ) {
            return
        }
        lastBatteryRefreshAtMs = now
        lastBatteryPlaying = playing
        lastBatterySongId = songId
        lastBatteryTitle = title
        lastBatteryCover = cover
        lastBatteryQueueRef = queue
        lastBatteryDurationMs = durationMs
        invalidateState()
    }
}

/** Commands advertised by [WebMediaPlayer] to system, watch, car and lock-screen controllers. */
internal fun webMediaPlayerCommands(): Player.Commands =
    Player.Commands.Builder()
        .addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_GET_VOLUME,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_VOLUME,
        )
        .build()

/** Stable media id for a song at a position in the exposed queue window. */
internal fun webQueueItemUid(index: Int, song: SongsModel): String =
    "spotui-web:$index:${song.id}"

/** Index of the current song in the queue, preferring the stored index when it still matches. */
internal fun webQueueCurrentIndex(
    queue: List<SongsModel>,
    currentSongId: Int,
    storedIndex: Int,
): Int {
    if (queue.isEmpty()) return 0
    if (storedIndex in queue.indices && queue[storedIndex].id == currentSongId) {
        return storedIndex
    }
    val found = queue.indexOfFirst { it.id == currentSongId }
    val resolved = if (found >= 0) found else storedIndex
    return resolved.coerceIn(0, queue.lastIndex)
}
