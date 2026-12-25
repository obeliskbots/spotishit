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

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi

/**
 * Pure policy for deciding when ExoPlayer may use hardware audio offload and which wake lock level
 * matches the current playback source.
 */
@UnstableApi
object AudioOffloadPolicy {

    /**
     * Returns true when compressed audio can be handed directly to the platform audio DSP without
     * breaking any active audio feature.
     */
    @JvmStatic
    fun shouldEnableOffload(
        directOwned: Boolean,
        soundFxActive: Boolean,
        speedOrPitchChanged: Boolean,
        crossfadeActive: Boolean,
        liveVisualizerActive: Boolean,
    ): Boolean {
        return !directOwned &&
            !soundFxActive &&
            !speedOrPitchChanged &&
            !crossfadeActive &&
            !liveVisualizerActive
    }

    /**
     * Whether [item] is a Direct song, which is decoded in the app. Direct names the disk cache
     * entry of its items after the asset, in `ProtectedSpotify` and `StandbyDirect`.
     */
    @JvmStatic
    fun isDirectItem(item: MediaItem?): Boolean =
        item?.localConfiguration?.customCacheKey?.startsWith(DIRECT_CACHE_KEY) == true

    private const val DIRECT_CACHE_KEY = "spotishit-protected:"

    /**
     * Builds the Media3 [TrackSelectionParameters.AudioOffloadPreferences] corresponding to
     * [enableOffload].
     */
    @JvmStatic
    fun buildPreferences(enableOffload: Boolean): TrackSelectionParameters.AudioOffloadPreferences {
        return if (enableOffload) {
            TrackSelectionParameters.AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(
                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED,
                )
                .setIsGaplessSupportRequired(false)
                .setIsSpeedChangeSupportRequired(false)
                .build()
        } else {
            TrackSelectionParameters.AudioOffloadPreferences.Builder()
                .setAudioOffloadMode(
                    TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
                )
                .build()
        }
    }

    /**
     * Selects the lowest ExoPlayer wake mode that keeps playback reliable for the source:
     * - Idle standby players hold no wake or Wi-Fi lock until promoted.
     * - Local files and fully cached tracks hold only a local wake lock (which ExoPlayer releases
     *   automatically while sleeping for hardware audio offload) and never hold a Wi-Fi lock.
     * - Active network streams hold both CPU and Wi-Fi locks while they load, so playback continues
     *   with the screen off, and only the CPU lock while they play from their buffer.
     */
    @JvmStatic
    fun recommendedWakeMode(isActivePlayer: Boolean, isLocalSource: Boolean, isLoading: Boolean): Int {
        if (!isActivePlayer) return C.WAKE_MODE_NONE
        return if (isLocalSource || !isLoading) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
    }
}
