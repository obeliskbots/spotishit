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
package com.music.spotui.drive

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.savedPlaybackPath
import com.music.spotui.stream.PluginRoutes

/**
 * Tells which songs their sources give slowly, or not in the quality asked for, so that a copy in
 * Google Drive saves the listener both the next time.
 */
internal object SlowSources {
    /** A source that took this long before a song played counts as slow, and its song belongs in Drive. */
    const val SLOW_MS = 1_500L

    /** A song that played in a lower quality than asked for counts like one that was waited for this long. */
    const val MISSED_MS = 6_000L

    /** How many songs a source must have given before they tell how long it usually takes. */
    private const val ENOUGH = 5

    /**
     * How long [provider] usually takes to find a song, or 0 when it is not slow. A song that was
     * prepared ahead starts at once all the same, and only the next tap on it shows the wait.
     */
    fun usualWaitMs(context: Context, provider: String): Long {
        val lossless = PluginRoutes.isLosslessTier(PluginRoutes.playbackTier(context))
        val usual = PluginRoutes.host()?.dispatcher?.sourceTimings?.summary(provider, lossless) ?: return 0L
        return usual.medianServedMs?.takeIf { it >= SLOW_MS && usual.served >= ENOUGH } ?: 0L
    }

    /**
     * Whether [provider] played [song] compressed although lossless audio is asked for, and one of the
     * lossless sources whose files go to Drive may have it: that one was slow, failed or had too many
     * requests, and did not say that it does not have the song.
     */
    fun missedLossless(context: Context, song: SongsModel, provider: String): Boolean {
        val tier = PluginRoutes.playbackTier(context)
        if (!PluginRoutes.isLosslessTier(tier) || provider !in PluginRoutes.lossySourceIds()) return false
        // A song saved on the phone plays from there in any case.
        if (savedPlaybackPath(context, song, song.url) != null) return false
        val dispatcher = PluginRoutes.host()?.dispatcher ?: return false
        val track = PluginRoutes.descriptor(song, tier, pinned = false)
        return DriveSongs.losslessSources(context, song, tier).any { !dispatcher.isKnownUnavailable(it, track) }
    }
}
