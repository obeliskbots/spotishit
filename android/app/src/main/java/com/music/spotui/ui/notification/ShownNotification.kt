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

import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import kotlin.math.abs

/**
 * What the media notification of [service] shows, so that it is posted only when that changes.
 *
 * The media library posts it for every event of the player. A change of song has several, and each
 * post starts the service again and has Android read the notification, its buttons and its cover
 * once more. A cover that is still being read is added by the library itself once it is there.
 *
 * Used on the main thread only.
 */
@OptIn(UnstableApi::class)
internal class ShownNotification(private val service: Service) {
    private var shown: Content? = null

    /**
     * Whether the notification that was posted last already shows [session] as it is now, so that it
     * needs no new one. Remembers what is shown from now on otherwise.
     *
     * Only a service that needs the [foreground] state and has it can leave a post out: its
     * notification is there for sure, while one of a paused song may have been swiped away.
     */
    fun isCurrent(session: MediaSession, foreground: Boolean): Boolean {
        val content = Content.of(session, foreground)
        val current = foreground && shown?.matches(content) == true && inForeground()
        shown = content
        return current
    }

    /**
     * Whether the service has the foreground state, which Android can take away without a call to
     * the service. Android tells it from version 10 on.
     */
    private fun inForeground(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            service.foregroundServiceType != ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE

    private class Content(
        private val session: MediaSession,
        private val parts: List<Any?>,
        private val cover: ByteArray?,
        /** The time at which the song would have begun, for the running time in the header, or null. */
        private val begun: Long?,
    ) {
        fun matches(other: Content): Boolean =
            session === other.session &&
                cover.contentEquals(other.cover) &&
                parts == other.parts &&
                (begun == other.begun || begun != null && other.begun != null && abs(begun - other.begun) < SECOND_MS)

        companion object {
            private const val SECOND_MS = 1_000L

            fun of(session: MediaSession, foreground: Boolean): Content {
                val player = session.player
                val details = player.mediaMetadata
                val buttons: List<CommandButton> = session.mediaButtonPreferences
                val commands = player.availableCommands
                val parts = listOf(
                    // The library gives the state up while a song is paused, and asks for it with the next post.
                    foreground,
                    details.title?.toString(),
                    details.artist?.toString(),
                    details.artworkUri,
                    Util.shouldShowPlayButton(player, session.showPlayButtonIfPlaybackIsSuppressed),
                    // Which buttons there are. The other commands change while a song loads, and the
                    // progress bar takes them from the session.
                    commands.contains(Player.COMMAND_PLAY_PAUSE),
                    commands.containsAny(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),
                    commands.containsAny(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
                    commands.contains(Player.COMMAND_GET_METADATA),
                    buttons,
                    buttons.map { it.playerCommand != Player.COMMAND_INVALID && commands.contains(it.playerCommand) },
                    // Without these two the library takes the notification away.
                    player.playbackState == Player.STATE_IDLE,
                    player.currentTimeline.isEmpty,
                )
                return Content(session, parts, details.artworkData, begun(player))
            }

            /** Android 13 and later show the media controls instead of the header with the time. */
            private fun begun(player: Player): Long? {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return null
                val runs = player.isPlaying && !player.isPlayingAd && !player.isCurrentMediaItemDynamic && player.playbackParameters.speed == 1f
                return if (runs) System.currentTimeMillis() - player.contentPosition else null
            }
        }
    }
}
