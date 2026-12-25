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
package com.music.spotui.downloads

import android.content.Context
import com.music.spotui.additions.EngineSongs
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.PluginRoutes

/**
 * A source that the listener can choose for the file of one song. [lossless] sources deliver lossless
 * audio, and one that takes no requests at the moment has rested at [restsUntilMs].
 */
internal class SourceChoice(val providerId: String, val name: String, val lossless: Boolean, val restsUntilMs: Long = 0L) {

    companion object {
        /**
         * The sources that can save [song] and that the place [takes], those with lossless audio first
         * and otherwise in the Downloads order. A song that belongs to one source has no choice.
         */
        fun of(context: Context, song: SongsModel, takes: (providerId: String) -> Boolean): List<SourceChoice> {
            val host = PluginRoutes.host() ?: return emptyList()
            val fixed = EngineSongs.engineOf(song.url) != null && !EngineSongs.isDescribed(song.url)
            if (fixed || !PluginRoutes.downloadRouted()) return emptyList()
            val lossy = PluginRoutes.lossySourceIds()
            val now = System.currentTimeMillis()
            return (PluginRoutes.downloadSourceIds(PluginRoutes.downloadTier(context)) + PluginRoutes.savingSourceIds())
                .distinct()
                .filter(takes)
                .map { id ->
                    val rest = host.dispatcher.rateLimitRemainingMs(id)
                    SourceChoice(id, DownloadSources.nameOf(id), id !in lossy, if (rest > 0L) now + rest else 0L)
                }
                .sortedByDescending { it.lossless }
        }
    }
}
