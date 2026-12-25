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
import android.net.Uri
import android.system.Os
import com.music.spotui.cache.CacheSettings
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.stream.DownloadFolder

/** What fills the storage that the downloads lie on, in bytes: they, the songs in the [cache] and [others]. */
internal class DownloadStorage(val total: Long, val free: Long, val downloads: Long, val cache: Long) {
    val others: Long get() = (total - free - downloads - cache).coerceAtLeast(0L)

    companion object {
        /**
         * Reads the storage for the downloads with these [sizes], by their path. Those in a folder of the
         * listener's choice may lie on a memory card; where most bytes lie is the storage that counts.
         * Null when it cannot be read. Blocking.
         */
        fun read(context: Context, sizes: Map<String, Long>): DownloadStorage? {
            val (inFolder, onPhone) = sizes.entries.partition { DownloadFolder.isDocument(it.key) }
            val folderBytes = inFolder.sumOf { it.value }
            val phoneBytes = onPhone.sumOf { it.value }
            val phone = CacheSettings.volume(context)
            val card = if (folderBytes > phoneBytes) volumeOf(context, inFolder.first().key) else null
            // The chosen folder may just as well lie on the phone.
            if (card != null && card.totalBytes != phone.totalBytes) return DownloadStorage(card.totalBytes, card.freeBytes, folderBytes, cache = 0L)
            if (phone.totalBytes <= 0L) return null
            val cached = runCatching { PlaybackCache.cache(context).cacheSpace }.getOrDefault(0L)
            return DownloadStorage(phone.totalBytes, phone.freeBytes, phoneBytes + if (card != null) folderBytes else 0L, cached)
        }

        private fun volumeOf(context: Context, address: String): CacheSettings.Volume? = runCatching {
            context.contentResolver.openFileDescriptor(Uri.parse(address), "r")?.use {
                val volume = Os.fstatvfs(it.fileDescriptor)
                CacheSettings.Volume(volume.f_bavail * volume.f_frsize, volume.f_blocks * volume.f_frsize)
            }
        }.getOrNull()
    }
}
