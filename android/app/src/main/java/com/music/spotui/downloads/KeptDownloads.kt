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
import com.music.spotui.data.entity.SongsModel

/**
 * The lists kept downloaded on the phone, and the two choices that control how they are kept up to
 * date. New songs in a kept list are downloaded by [KeptDownloadSync]; songs removed from the list
 * stay on the phone. A song that the listener removed from the phone stays away until they download
 * it again.
 */
object KeptDownloads : KeptLists("spotishit_kept_downloads", { KeptDownloadSync.schedule(it) }) {

    const val PLAYLIST = "playlist"
    const val LIKED = "liked"

    /** The id used for Liked Songs, which has no playlist id. */
    const val LIKED_ID = "liked"

    private const val KEY_ON = "on"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val REMOVED_FILE = "spotishit_removed_downloads"

    /** Whether new songs in kept lists download on their own. On by default. */
    @JvmStatic
    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, true)

    @JvmStatic
    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ON, on).apply()
        changed()
        KeptDownloadSync.schedule(context)
    }

    /** Whether kept lists are only brought up to date on Wi-Fi or another unmetered network. On by default. */
    @JvmStatic
    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WIFI_ONLY, true)

    @JvmStatic
    fun setWifiOnly(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_WIFI_ONLY, on).apply()
        changed()
        KeptDownloadSync.schedule(context)
    }

    /** Notes that the listener removed the song with the address [url] from the phone. */
    internal fun removed(context: Context, url: String) = removedSongs(context).edit().putBoolean(url, true).apply()

    /** Notes that the song with the address [url] is downloaded, so its kept lists follow it again. */
    internal fun wanted(context: Context, url: String) {
        val songs = removedSongs(context)
        if (songs.contains(url)) songs.edit().remove(url).apply()
    }

    /** Those of [songs] that a kept list has to download, at most [limit]; [saved] are the local ids of the ones that are there. */
    internal fun toDownload(context: Context, songs: List<SongsModel>, saved: Set<Int>, limit: Int): List<SongsModel> {
        val removed = removedSongs(context)
        return missing(songs.filterNot { removed.contains(it.url) }, saved, limit)
    }

    private fun removedSongs(context: Context) = context.applicationContext.getSharedPreferences(REMOVED_FILE, Context.MODE_PRIVATE)
}
