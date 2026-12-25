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

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants

/**
 * Transport commands that the media session always exposes even while the underlying ExoPlayer
 * holds a single media item.
 */
internal val SESSION_TRANSPORT_COMMANDS: IntArray = intArrayOf(
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
)

internal fun isForcedSessionTransportCommand(command: Int): Boolean =
    command in SESSION_TRANSPORT_COMMANDS

/**
 * Returns [base] with all [SESSION_TRANSPORT_COMMANDS] present so Media3 and legacy controllers
 * always keep previous and next enabled across track transitions.
 */
internal fun augmentSessionAvailableCommands(base: Player.Commands): Player.Commands {
    if (SESSION_TRANSPORT_COMMANDS.all(base::contains)) return base
    return base.buildUpon().apply {
        for (command in SESSION_TRANSPORT_COMMANDS) add(command)
    }.build()
}

/** Volume steps the session offers for a Cast speaker. */
internal const val CAST_VOLUME_STEPS = 20

/** Device volume commands offered while a Cast speaker is the output. */
@Suppress("DEPRECATION")
internal val CAST_VOLUME_COMMANDS = intArrayOf(
    Player.COMMAND_GET_DEVICE_VOLUME,
    Player.COMMAND_SET_DEVICE_VOLUME,
    Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
    Player.COMMAND_ADJUST_DEVICE_VOLUME,
    Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
)

/**
 * Session extras that reserve the skip-to-previous and skip-to-next transport slots on Wear OS,
 * Android Auto and other system controllers so custom actions stay in secondary or overflow slots.
 */
@OptIn(UnstableApi::class)
internal fun buildSessionExtras(): Bundle = Bundle().apply {
    putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
    putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
}
