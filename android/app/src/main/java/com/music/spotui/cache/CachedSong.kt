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
package com.music.spotui.cache

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.drive.DriveCopy
import java.io.File

/** A complete copy of a song that playing it left in the cache under [key]; [provider] sent it. */
internal class CachedSong private constructor(val key: String, val provider: String, val container: String, val quality: String, val bytes: Long) {

    /** Writes the audio into [target]. Returns false when the cache is letting go of the copy. Blocking. */
    fun writeTo(context: Context, target: File): Boolean {
        val owner = Any()
        return try {
            // The copy stays in the cache while it is read.
            PlaybackCache.hold(owner, key).also { held -> if (held) copyOut(context, target) }
        } finally {
            PlaybackCache.drop(owner)
        }
    }

    @OptIn(UnstableApi::class)
    private fun copyOut(context: Context, target: File) {
        val cached = CacheDataSource(PlaybackCache.cache(context), PlaceholderDataSource.INSTANCE, FileDataSource(), null, 0, null)
        val whole = DataSpec.Builder().setUri(Uri.EMPTY).setKey(key).setLength(bytes).build()
        DataSourceInputStream(cached, whole).use { from -> target.outputStream().use { from.copyTo(it, 256 * 1024) } }
    }

    companion object {
        /** The copy under [key], or null when it is not complete or no stream of a source. Blocking. */
        fun of(context: Context, key: String): CachedSong? {
            val name = PlaybackCache.nameOf(key) ?: return null
            if (!PlaybackCache.isFullyCached(context, key)) return null
            return CachedSong(
                key, name.provider, PlaybackCache.streamContainer(context, key).orEmpty(),
                PlaybackCache.streamQualityLabel(context, key).orEmpty(), PlaybackCache.contentLength(context, key),
            )
        }

        /** A complete copy of [song] from a source that [accepts] allows, as good as the quality [tier] asks for, or null. Blocking. */
        fun find(context: Context, song: SongsModel, tier: String, accepts: (provider: String) -> Boolean): CachedSong? {
            if (song.spotifyTrackId.length != 22) return null
            return PlaybackCache.cache(context).keys.asSequence()
                .filter { key -> song.spotifyTrackId in key && PlaybackCache.nameOf(key)?.let { accepts(it.provider) } == true }
                .mapNotNull { of(context, it) }
                .firstOrNull { DriveCopy.meets(tier, it.container, DriveCopy.kbpsOf(it.bytes, song.durationMs)) }
        }
    }
}
