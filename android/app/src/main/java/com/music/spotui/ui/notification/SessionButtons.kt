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

import android.content.Context
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.stream.Controls
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackButtons
import com.music.spotui.ui.components.SaveSheet

/** Builds the session's own buttons and names the commands they send. */
@OptIn(UnstableApi::class)
internal object SessionButtons {
    const val ACTION_LIKE = "com.music.spotishit.LIKE"
    const val ACTION_SHUFFLE = "com.music.spotishit.SHUFFLE"
    const val ACTION_SMART_SHUFFLE = "com.music.spotishit.SMART_SHUFFLE"
    /** Car button: steps Repeat through off, list and track. */
    const val ACTION_REPEAT = "com.music.spotishit.REPEAT"
    /** Car button: starts a song radio station after the current song. */
    const val ACTION_RADIO = "com.music.spotishit.RADIO"
    /** Car button: steps Shuffle through off, shuffle and Smart Shuffle. */
    const val ACTION_CAR_SHUFFLE = "com.music.spotishit.CAR_SHUFFLE"

    /** The like and shuffle actions shown on the notification, lock screen and connected watches. */
    fun phone(context: Context, song: SongsModel?, liked: Boolean): List<CommandButton> {
        val buttons = ArrayList<CommandButton>(3)
        if (SaveSheet.canSave(song?.url)) {
            buttons += CommandButton.Builder(
                if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
            )
                .setDisplayName(if (liked) Lang.t("Unlike") else Lang.t("Like"))
                .setSessionCommand(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .build()
        }

        val shuffle = SpotifyWebPlayer.displayedSpotifyShuffleMode
        buttons += CommandButton.Builder(
            if (shuffle == SpotifyShuffleMode.SHUFFLE) {
                CommandButton.ICON_SHUFFLE_ON
            } else {
                CommandButton.ICON_SHUFFLE_OFF
            },
        )
            .setDisplayName(if (shuffle == SpotifyShuffleMode.SHUFFLE) Lang.t("Shuffle on") else Lang.t("Shuffle"))
            .setSessionCommand(SessionCommand(ACTION_SHUFFLE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()

        if (SpotifyShuffleMode.SMART_SHUFFLE in SpotifyShuffleMode.offered(context)) {
            buttons += CommandButton.Builder(CommandButton.ICON_SHUFFLE_STAR)
                .setDisplayName(
                    if (shuffle == SpotifyShuffleMode.SMART_SHUFFLE) {
                        Lang.t("Smart Shuffle on")
                    } else {
                        Lang.t("Smart Shuffle")
                    },
                )
                .setSessionCommand(SessionCommand(ACTION_SMART_SHUFFLE, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build()
        }

        val arranged = Controls.buttons(PlaybackButtons.spotify(buttons, shuffle == SpotifyShuffleMode.SMART_SHUFFLE), context)
        return ensureSecondaryButtonSlots(arranged)
    }

    /**
     * The buttons shown while a car is connected, in this order: Like, Shuffle, Repeat and Start
     * song radio. Shuffle is one button that steps through off, shuffle and Smart Shuffle, so the
     * car never shows two shuffle buttons. Each icon shows its state the way Now Playing does: a
     * dot under Shuffle, Repeat and Song radio when they are on, a spark for Smart Shuffle and a
     * 1 for repeating the song. Android Auto reads the buttons of the phone's media session, so
     * the phone's notification lists them too while the car is connected. A song that cannot be
     * saved or is not in the catalog, such as an episode or a song of an extension, has no Like
     * button and no song radio.
     */
    fun car(song: SongsModel?, liked: Boolean, repeat: TrackRepeat, radioOn: Boolean): List<CommandButton> {
        val like = CommandButton.Builder(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
            .setCustomIconResId(if (liked) R.drawable.spotishit_np_added else R.drawable.spotishit_np_add)
            .setDisplayName(if (liked) Lang.t("Remove from Liked Songs") else Lang.t("Add to Liked Songs"))
            .setSessionCommand(SessionCommand(ACTION_LIKE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
        val mode = SpotifyWebPlayer.displayedSpotifyShuffleMode
        val shuffle = CommandButton.Builder(
            when (mode) {
                SpotifyShuffleMode.SHUFFLE -> CommandButton.ICON_SHUFFLE_ON
                SpotifyShuffleMode.SMART_SHUFFLE -> CommandButton.ICON_SHUFFLE_STAR
                else -> CommandButton.ICON_SHUFFLE_OFF
            },
        )
            .setCustomIconResId(
                when (mode) {
                    SpotifyShuffleMode.SHUFFLE -> R.drawable.car_btn_shuffle_on
                    SpotifyShuffleMode.SMART_SHUFFLE -> R.drawable.car_btn_smart_shuffle_on
                    else -> R.drawable.spotishit_np_shuffle
                },
            )
            .setDisplayName(
                when (mode) {
                    SpotifyShuffleMode.SHUFFLE -> Lang.t("Shuffle on")
                    SpotifyShuffleMode.SMART_SHUFFLE -> Lang.t("Smart Shuffle on")
                    else -> Lang.t("Shuffle off")
                },
            )
            .setSessionCommand(SessionCommand(ACTION_CAR_SHUFFLE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()
        val repeatButton = CommandButton.Builder(
            when (repeat) {
                TrackRepeat.OFF -> CommandButton.ICON_REPEAT_OFF
                TrackRepeat.LIST -> CommandButton.ICON_REPEAT_ALL
                TrackRepeat.ONCE, TrackRepeat.ON -> CommandButton.ICON_REPEAT_ONE
            },
        )
            .setCustomIconResId(
                when (repeat) {
                    TrackRepeat.OFF -> R.drawable.car_btn_repeat
                    TrackRepeat.LIST -> R.drawable.car_btn_repeat_all
                    TrackRepeat.ONCE, TrackRepeat.ON -> R.drawable.car_btn_repeat_one
                },
            )
            .setDisplayName(Lang.t(repeat.label))
            .setSessionCommand(SessionCommand(ACTION_REPEAT, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        val radioButton = CommandButton.Builder(CommandButton.ICON_RADIO)
            .setCustomIconResId(if (radioOn) R.drawable.car_btn_radio_on else R.drawable.car_btn_radio)
            .setDisplayName(if (radioOn) Lang.t("Song radio on") else Lang.t("Start song radio"))
            .setSessionCommand(SessionCommand(ACTION_RADIO, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        return listOfNotNull(
            like.takeIf { SaveSheet.canSave(song?.url) },
            shuffle,
            repeatButton,
            radioButton.takeIf { song == null || song.spotifyTrackId.isNotBlank() },
        )
    }
}

/**
 * Keeps only secondary and overflow slot constants ([CommandButton.SLOT_BACK_SECONDARY],
 * [CommandButton.SLOT_FORWARD_SECONDARY], [CommandButton.SLOT_OVERFLOW]) and ensures overflow is
 * always included as a fallback so custom actions never displace primary transport controls.
 */
@OptIn(UnstableApi::class)
internal fun sanitizeSecondaryButtonSlots(rawSlots: IntArray): IntArray {
    val safeSlots = rawSlots.filter { slot ->
        slot == CommandButton.SLOT_BACK_SECONDARY ||
            slot == CommandButton.SLOT_FORWARD_SECONDARY ||
            slot == CommandButton.SLOT_OVERFLOW
    }
    return when {
        safeSlots.isEmpty() -> intArrayOf(CommandButton.SLOT_OVERFLOW)
        CommandButton.SLOT_OVERFLOW !in safeSlots -> (safeSlots + CommandButton.SLOT_OVERFLOW).toIntArray()
        else -> safeSlots.toIntArray()
    }
}

/**
 * Restricts custom command buttons to secondary and overflow slots so no custom action can occupy
 * the primary play/pause, back or forward transport slots on watches, cars or notifications.
 */
@OptIn(UnstableApi::class)
internal fun ensureSecondaryButtonSlots(buttons: List<CommandButton>): List<CommandButton> =
    buttons.map { button ->
        val rawSlots = button.slots.toArray()
        val normalized = sanitizeSecondaryButtonSlots(rawSlots)
        if (normalized.contentEquals(rawSlots)) {
            button
        } else {
            CommandButton.Builder(button.icon)
                .setDisplayName(button.displayName)
                .setEnabled(button.isEnabled)
                .setExtras(button.extras)
                .setSlots(*normalized)
                .apply {
                    if (button.iconResId != 0) setCustomIconResId(button.iconResId)
                    button.iconUri?.let(::setIconUri)
                    if (button.sessionCommand != null) {
                        setSessionCommand(button.sessionCommand!!)
                    } else if (button.playerCommand != Player.COMMAND_INVALID) {
                        setPlayerCommand(button.playerCommand)
                    }
                }
                .build()
        }
    }
