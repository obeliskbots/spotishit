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

package com.music.spotui.audio

import android.os.Handler
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * Sets the wake mode of one player, and keeps the Wi-Fi lock of a stream to the times it loads.
 *
 * A stream loads in bursts: its buffer fills within seconds and then plays for up to half a minute.
 * The Wi-Fi lock keeps the radio out of power saving, so between two bursts it costs battery while
 * nothing is received. The player then holds only the wake lock that keeps the audio running, and
 * takes the Wi-Fi lock again as soon as the next burst starts.
 */
@UnstableApi
internal class StreamingWakeMode private constructor(private val player: ExoPlayer) : Player.Listener {
    private val handler = Handler(player.applicationLooper)
    private val rest = Runnable { if (!player.isReleased) set(loading = false) }
    private var isActivePlayer = false
    private var isLocalSource = true

    /** Applies the mode for a new source, or for a new role of the player. Call on the player's thread. */
    fun use(isActivePlayer: Boolean, isLocalSource: Boolean) {
        this.isActivePlayer = isActivePlayer
        this.isLocalSource = isLocalSource
        set(loading = true)
        onIsLoadingChanged(player.isLoading)
    }

    override fun onIsLoadingChanged(isLoading: Boolean) {
        handler.removeCallbacks(rest)
        // The end of one request is often the start of the next, so the lock is kept for a moment.
        if (isLoading) set(loading = true) else handler.postDelayed(rest, REST_DELAY_MS)
    }

    private fun set(loading: Boolean) {
        player.setWakeMode(AudioOffloadPolicy.recommendedWakeMode(isActivePlayer, isLocalSource, loading))
    }

    companion object {
        private const val REST_DELAY_MS = 3_000L

        /** The objects by player. A player holds its own as a listener, so nothing here keeps it alive. */
        private val byPlayer = WeakHashMap<ExoPlayer, WeakReference<StreamingWakeMode>>()

        /** The object that sets the wake mode of [player], created when it is first asked for. */
        fun of(player: ExoPlayer): StreamingWakeMode = synchronized(byPlayer) {
            byPlayer[player]?.get() ?: StreamingWakeMode(player).also {
                player.addListener(it)
                byPlayer[player] = WeakReference(it)
            }
        }
    }
}
