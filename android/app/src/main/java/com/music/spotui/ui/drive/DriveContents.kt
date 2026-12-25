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
package com.music.spotui.ui.drive

import android.content.Context
import com.music.spotui.additions.Additions
import com.music.spotui.dj.DjBackup
import com.music.spotui.drive.DriveSongs
import com.music.spotui.extensions.ExtensionIcons
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.ReplayPeriod
import com.music.spotui.scrobble.Scrobbler
import com.music.spotui.tvsync.ExtensionSetup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the backup of this phone holds, as the page of Google Drive lists it. */
internal class DriveContents(val extensions: List<Extension>, val addedSongs: Int, val plays: Int, val keys: List<String>) {
    class Extension(val id: String, val name: String, val icon: String?, val color: Long?)

    companion object {
        suspend fun read(context: Context): DriveContents = withContext(Dispatchers.IO) {
            val installed = ExtensionSetup.installed(context)
            DriveContents(
                extensions = (installed.bundles.map { it.id to it.name } + installed.orpheon.map { it.id to it.name })
                    .map { (id, name) ->
                        val listing = ExtensionIcons.listing(context, id)
                        Extension(id, name, listing?.iconUrl, listing?.brandColor)
                    },
                addedSongs = with(Additions) {
                    load(context)
                    all.value.values.sumOf { it.size }
                },
                plays = runCatching { ListeningStats.summary(ReplayPeriod.ALL_TIME).totalPlays }.getOrDefault(0),
                keys = DjBackup.keyNames(context) + Scrobbler.accountNames(context),
            )
        }
    }
}
