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

package com.music.spotui.tvsync

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.data.preferences.getSpotifyCachedEntries
import com.music.spotui.stream.PluginRoutes
import java.io.File
import java.io.OutputStream
import java.util.Locale

/**
 * Complete copies in Spotishit Mobile's playback cache that the paired TV may stream over the
 * local network, in addition to the phone's saved downloads.
 *
 * Two kinds of copies are offered: Direct playback copies (whole files in the phone's playback
 * cache folder) and extension streams whose every byte is held in the phone's media cache. Only
 * copies of known length with a Spotify track id are listed, so the TV can match them to the track
 * it is about to play. The TV labels such a track with the source that produced it followed by
 * "Cached".
 */
@OptIn(UnstableApi::class)
internal object PhoneCacheCatalog {

    private const val MIN_COPY_BYTES = 64L * 1024L
    private const val EXTENSION_PREFIX = "extension|"

    /** One cached copy and the manifest entry that describes it to the TV. */
    sealed class Copy {
        abstract val entry: RemoteDownloadEntry

        /** A Direct playback copy stored as a file. */
        data class FileCopy(val file: File, override val entry: RemoteDownloadEntry) : Copy()

        /** An extension stream held completely in the media cache under [key]. */
        data class StreamCopy(val key: String, val length: Long, override val entry: RemoteDownloadEntry) : Copy()
    }

    /** Manifest entries of every complete cached copy. */
    fun entries(context: Context): List<RemoteDownloadEntry> = collect(context, null).map { it.entry }

    /** The complete cached copy of [spotifyId], or null. */
    fun find(context: Context, spotifyId: String): Copy? {
        val id = spotifyId.trim()
        if (id.length != 22) return null
        return collect(context, id).firstOrNull()
    }

    /** Writes the requested byte range of [copy] to the TV. */
    fun serve(context: Context, copy: Copy, output: OutputStream, rangeHeader: String?, headOnly: Boolean) {
        val headers = mapOf(
            TvLanHttp.HEADER_QUALITY to copy.entry.qualityLabel,
            TvLanHttp.HEADER_MIME to copy.entry.mimeType,
        )
        when (copy) {
            is Copy.FileCopy -> TvLanHttp.writeFileResponse(
                output = output,
                file = copy.file,
                contentType = copy.entry.mimeType,
                rangeHeader = rangeHeader,
                headOnly = headOnly,
                extraHeaders = headers,
            )
            is Copy.StreamCopy -> TvLanHttp.writeRangedResponse(
                output = output,
                total = copy.length,
                contentType = copy.entry.mimeType,
                rangeHeader = rangeHeader,
                headOnly = headOnly,
                extraHeaders = headers,
            ) { start, length, sink -> copyFromCache(context, copy.key, start, length, sink) }
        }
    }

    /** Reads [length] bytes of [key] from the media cache, starting at [start]. Never uses the network. */
    private fun copyFromCache(context: Context, key: String, start: Long, length: Long, sink: OutputStream) {
        // With no upstream source and no write sink, the data source reads cached bytes only.
        val source = CacheDataSource.Factory()
            .setCache(PlaybackCache.cache(context))
            .setCacheWriteDataSinkFactory(null)
            .createDataSource()
        val spec = DataSpec.Builder()
            .setUri(Uri.parse("cache://phone-copy"))
            .setKey(key)
            .setPosition(start)
            .setLength(length)
            .build()
        try {
            source.open(spec)
            val buffer = ByteArray(64 * 1024)
            var remaining = length
            while (remaining > 0L) {
                val n = source.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (n <= 0) break
                sink.write(buffer, 0, n)
                remaining -= n
            }
        } finally {
            runCatching { source.close() }
        }
    }

    private fun collect(context: Context, onlyId: String?): List<Copy> {
        val app = context.applicationContext
        val out = ArrayList<Copy>()
        val seen = HashSet<String>()

        runCatching {
            for (meta in getSpotifyCachedEntries(app)) {
                val id = meta.song.spotifyTrackId.trim()
                if (id.length != 22 || (onlyId != null && !id.equals(onlyId, ignoreCase = true))) continue
                val file = File(meta.filePath)
                if (!file.isFile || file.length() < MIN_COPY_BYTES || !seen.add(id)) continue
                val ext = file.extension.lowercase(Locale.ROOT)
                out += Copy.FileCopy(
                    file,
                    RemoteDownloadEntry(
                        songId = meta.song.id,
                        spotifyTrackId = id,
                        url = meta.song.url,
                        title = meta.song.title,
                        singer = meta.song.singer,
                        album = meta.song.album,
                        coverUri = meta.song.coverUri,
                        durationMs = meta.song.durationMs,
                        bytes = file.length(),
                        ext = ext,
                        mimeType = TvSyncSnapshotBuilder.mimeTypeForExtension(ext),
                        qualityLabel = "Direct · Cached",
                        cached = true,
                    ),
                )
            }
        }

        runCatching {
            val cache = PlaybackCache.cache(app)
            val names = runCatching {
                PluginRoutes.sourceRows(app).associate { it.providerId to it.displayName }
            }.getOrDefault(emptyMap())
            for (key in cache.keys) {
                if (!key.startsWith(EXTENSION_PREFIX)) continue
                val id = PlaybackCache.spotifyIdOf(key) ?: continue
                if (onlyId != null && !id.equals(onlyId, ignoreCase = true)) continue
                if (id in seen) continue
                val length = PlaybackCache.contentLength(app, key)
                if (length < MIN_COPY_BYTES || !PlaybackCache.isFullyCached(app, key)) continue
                val container = PlaybackCache.streamContainer(app, key).orEmpty().lowercase(Locale.ROOT)
                val mime = containerMime(container) ?: PlaybackCache.streamMimeType(app, key) ?: continue
                val providerId = key.split('|').getOrNull(1).orEmpty()
                val providerName = names[providerId] ?: providerId.substringAfterLast('.').replaceFirstChar { it.titlecase(Locale.ROOT) }
                val quality = PlaybackCache.streamQualityLabel(app, key).orEmpty()
                val label = TvLanHttp.joinLabel(listOf(providerName, quality, "Cached"))
                seen.add(id)
                out += Copy.StreamCopy(
                    key,
                    length,
                    RemoteDownloadEntry(
                        spotifyTrackId = id,
                        url = "https://open.spotify.com/track/$id",
                        bytes = length,
                        ext = container.ifBlank { mime.substringAfter('/') },
                        mimeType = mime,
                        qualityLabel = label,
                        cached = true,
                    ),
                )
            }
        }
        return out
    }

    private fun containerMime(container: String): String? = when (container) {
        "m4a", "mp4", "aac" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        "webm" -> "audio/webm"
        "mp3", "mpeg" -> "audio/mpeg"
        "wav" -> "audio/wav"
        else -> null
    }
}
