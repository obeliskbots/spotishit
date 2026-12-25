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
package com.music.spotui.plugin.host.media

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import okhttp3.Call

/**
 * Media3-ready stream package produced by [PluginStreamBridge] from a plugin [StreamResult].
 */
@OptIn(UnstableApi::class)
data class Media3StreamSource(
    val mediaItem: MediaItem,
    val dataSourceFactory: DataSource.Factory,
    val audioMetadata: AudioMetadata?,
    val nowPlayingLabel: String?,
    val expiresAtEpochMs: Long,
    val seekable: Boolean,
    private val fdToClose: ParcelFileDescriptor? = null,
    val cacheKey: String? = null,
    val hasIntroPrefix: Boolean = false,
    private val producerLease: ProducerLease? = null,
) : Closeable {
    /**
     * Releases any held file descriptor if playback is aborted before opening the DataSource, and
     * ends the hold that keeps the producing extension bound for this stream. Every owner closes
     * the source when it stops using it, including a standby that is cancelled instead of adopted.
     */
    override fun close() {
        producerLease?.release()
        try {
            fdToClose?.close()
        } catch (_: IOException) {
        }
    }
}

/**
 * Keeps the extension that produces a pipe or a still-growing file bound while the host reads
 * from it, so that the idle window of the binding manager cannot close the producer in the
 * middle of a song. It is released once, by whichever comes first: the producer finishing (end of
 * the pipe, or the file reaching its declared length), the read failing because the file stopped
 * growing, or the owner closing the [Media3StreamSource].
 */
class ProducerLease(private val handle: AutoCloseable) {
    private val released = java.util.concurrent.atomic.AtomicBoolean(false)

    /** True once [release] has run. */
    val isReleased: Boolean get() = released.get()

    /** Ends the hold. Calls after the first have no effect. */
    fun release() {
        if (released.compareAndSet(false, true)) {
            runCatching { handle.close() }
        }
    }
}

/**
 * Adapts plugin [StreamResult] payloads (`TRANSPORT_URL`, `TRANSPORT_PIPE_FD`, and
 * `TRANSPORT_SEEKABLE_FD`) into Media3 [MediaItem] + [DataSource.Factory] pairs.
 *
 * [producerLease], when set, is asked for a hold on the extension for every pipe stream and every
 * seekable file that is still being written ([needsProducer]), with the stream's file descriptor
 * and the longest time the hold may last. It returns null when no hold is needed (for example when
 * the extension is not bound). Complete files and URL streams take no hold: their bytes stay
 * readable without the extension.
 */
@OptIn(UnstableApi::class)
class PluginStreamBridge(
    private val defaultUserAgent: String? = null,
    private val introCache: HostIntroCache? = null,
    private val producerLease: ((pluginId: String, stream: ParcelFileDescriptor, maxHoldMs: Long) -> AutoCloseable?)? = null,
) {
    /**
     * Converts [streamResult] from [pluginId] into a [Media3StreamSource].
     */
    fun bridge(
        pluginId: String,
        streamResult: StreamResult,
        title: String? = null,
        artist: String? = null,
        coverUri: String? = null,
        album: String? = null,
    ): PluginHostResult<Media3StreamSource> {
        if (streamResult.status != PluginContract.StreamStatus.OK) {
            runCatching { streamResult.streamFd?.close() }
            runCatching { streamResult.introPrefixFd?.close() }
            return PluginHostResult.Failure(
                PluginHostError.InvalidStreamResult(
                    pluginId,
                    "Cannot bridge non-OK StreamResult (status=${streamResult.status})",
                ),
            )
        }

        val metadata = buildMediaMetadata(
            title = title,
            artist = artist,
            coverUri = coverUri,
            album = album,
        )

        if (streamResult.transportType != PluginContract.TransportType.URL) {
            runCatching { streamResult.introPrefixFd?.close() }
        }
        return when (streamResult.transportType) {
            PluginContract.TransportType.URL -> {
                val url = streamResult.streamUrl?.trim().orEmpty()
                runCatching { streamResult.streamFd?.close() }
                if (url.isEmpty()) {
                    runCatching { streamResult.introPrefixFd?.close() }
                    return PluginHostResult.Failure(
                        PluginHostError.InvalidStreamResult(pluginId, "URL stream missing streamUrl"),
                    )
                }
                if (!streamResult.licenseUrl.isNullOrBlank() &&
                    !streamResult.drmScheme.equals("widevine", ignoreCase = true)
                ) {
                    runCatching { streamResult.introPrefixFd?.close() }
                    return PluginHostResult.Failure(
                        PluginHostError.InvalidStreamResult(pluginId, "Only Widevine DRM is supported for plugin streams"),
                    )
                }
                val mediaUri = Uri.parse(url)
                val item = buildMediaItem(mediaUri, streamResult.audio?.mimeType, metadata, streamResult)
                val http = httpFactory(streamResult, defaultUserAgent)
                val segmented = isSegmentedStream(url, streamResult.audio?.mimeType)
                val cacheKey = streamResult.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)
                    ?.takeUnless { segmented }
                var prefixBytes = streamResult.introPrefixBytes
                // A playlist or manifest and its segments are separate files, so a prefix of one
                // of them must not be served in place of the others.
                if (segmented) runCatching { streamResult.introPrefixFd?.close() }
                var prefix = streamResult.introPrefixFd?.takeUnless { segmented }?.takeIf { fd ->
                    (prefixBytes > 0 && runCatching { fd.statSize >= prefixBytes }.getOrDefault(false))
                        .also { valid -> if (!valid) runCatching { fd.close() } }
                }
                if (prefix == null && cacheKey != null) {
                    val cached = introCache?.lookup(cacheKey, pluginId)
                    if (cached != null) {
                        prefix = runCatching {
                            ParcelFileDescriptor.open(cached.file, ParcelFileDescriptor.MODE_READ_ONLY)
                        }.getOrNull()
                        if (prefix != null) {
                            prefixBytes = cached.sizeBytes
                        }
                    }
                }
                android.util.Log.i(
                    "PluginStreamBridge",
                    "bridge plugin=$pluginId prefixHit=${prefix != null} prefixBytes=$prefixBytes cacheKey=${cacheKey ?: ""}",
                )
                val factory = if (prefix == null) http else DataSource.Factory {
                    IntroPrefixDataSource(http.createDataSource(), prefixBytes,
                        streamResult.audio?.contentLengthBytes ?: C.LENGTH_UNSET.toLong()) { buffer, offset, length, position ->
                        try {
                            Os.pread(prefix.fileDescriptor, buffer, offset, length, position)
                        } catch (_: ErrnoException) {
                            C.RESULT_END_OF_INPUT
                        }
                    }
                }
                PluginHostResult.Success(
                    Media3StreamSource(
                        mediaItem = item,
                        dataSourceFactory = factory,
                        audioMetadata = streamResult.audio,
                        nowPlayingLabel = streamResult.nowPlayingLabel,
                        expiresAtEpochMs = streamResult.expiresAtEpochMs,
                        seekable = streamResult.seekable,
                        fdToClose = prefix,
                        cacheKey = cacheKey,
                        hasIntroPrefix = prefix != null,
                    ),
                )
            }

            PluginContract.TransportType.PIPE_FD,
            PluginContract.TransportType.SEEKABLE_FD -> {
                val fd = streamResult.streamFd
                    ?: return PluginHostResult.Failure(
                        PluginHostError.InvalidStreamResult(pluginId, "FD stream missing streamFd"),
                    )
                val isSeekable = streamResult.transportType == PluginContract.TransportType.SEEKABLE_FD &&
                    streamResult.seekable
                val lengthBytes = streamResult.audio?.contentLengthBytes ?: C.LENGTH_UNSET.toLong()
                val syntheticUri = Uri.parse("$FD_URI_SCHEME://$pluginId/${UUID.randomUUID()}")
                val item = buildMediaItem(syntheticUri, streamResult.audio?.mimeType, metadata)
                // A progressive descriptor points at a file the extension is still writing; reads
                // past its current end wait for the file to grow up to the declared length.
                val growing = isSeekable && lengthBytes > 0L &&
                    streamResult.extras.getBoolean(EXTRA_PROGRESSIVE_FD, false)
                // A pipe is written while it is read, and a growing file until it is complete;
                // both need the extension's process for that whole time.
                val lease = when {
                    !isSeekable -> takeLease(pluginId, fd, PIPE_LEASE_MAX_MS)
                    growing -> takeLease(pluginId, fd, GROWING_LEASE_MAX_MS)
                    else -> null
                }
                val factory = ParcelFileDescriptorDataSourceFactory(
                    parcelFileDescriptor = fd,
                    seekable = isSeekable,
                    declaredLengthBytes = lengthBytes,
                    closeFdOnClose = true,
                    growing = growing,
                    producerLease = lease,
                )
                PluginHostResult.Success(
                    Media3StreamSource(
                        mediaItem = item,
                        dataSourceFactory = factory,
                        audioMetadata = streamResult.audio,
                        nowPlayingLabel = streamResult.nowPlayingLabel,
                        expiresAtEpochMs = streamResult.expiresAtEpochMs,
                        seekable = isSeekable,
                        fdToClose = fd,
                        producerLease = lease,
                    ),
                )
            }

            else -> {
                runCatching { streamResult.streamFd?.close() }
                PluginHostResult.Failure(PluginHostError.InvalidStreamResult(
                    pluginId, "Unsupported transportType=${streamResult.transportType}",
                ))
            }
        }
    }

    private fun takeLease(pluginId: String, fd: ParcelFileDescriptor, maxHoldMs: Long): ProducerLease? {
        val provider = producerLease ?: return null
        val handle = runCatching { provider(pluginId, fd, maxHoldMs) }.getOrNull() ?: return null
        return ProducerLease(handle)
    }

    private fun buildMediaItem(
        uri: Uri,
        mimeType: String?,
        metadata: MediaMetadata,
        streamResult: StreamResult? = null,
    ): MediaItem {
        val builder = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(metadata)
        if (!mimeType.isNullOrBlank()) {
            builder.setMimeType(mimeType)
        }
        val licenseUrl = streamResult?.licenseUrl?.trim().orEmpty()
        if (licenseUrl.isNotEmpty()) {
            val drm = MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                .setLicenseUri(licenseUrl)
                .setLicenseRequestHeaders(streamResult?.licenseHeaders.orEmpty())
                .setMultiSession(true)
                .build()
            builder.setDrmConfiguration(drm)
            builder.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
        }
        return builder.build()
    }

    private fun buildMediaMetadata(
        title: String?,
        artist: String?,
        coverUri: String?,
        album: String?,
    ): MediaMetadata = MediaMetadata.Builder()
        .apply {
            title?.takeIf { it.isNotBlank() }?.let(::setTitle)
            artist?.takeIf { it.isNotBlank() }?.let(::setArtist)
            album?.takeIf { it.isNotBlank() }?.let(::setAlbumTitle)
            normalizeArtworkUri(coverUri)?.let(::setArtworkUri)
        }
        .build()

    private fun normalizeArtworkUri(raw: String?): Uri? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("/")) {
            Uri.Builder().scheme("file").authority("").path(trimmed).build()
        } else {
            Uri.parse(trimmed)
        }
    }

    companion object {
        const val FD_URI_SCHEME: String = "spotishit-plugin-fd"

        /**
         * True when a URL stream is an HLS playlist (by its MIME type or a `.m3u8` path). Such a
         * stream is read as many separate files, so it takes no intro prefix and no single-file
         * cache key, and the player opens it with an HLS media source.
         */
        @JvmStatic
        fun isHlsStream(url: String?, mimeType: String?): Boolean {
            val mime = mimeType?.trim()?.lowercase().orEmpty()
            if (mime == "application/x-mpegurl" || mime == "application/vnd.apple.mpegurl" || mime == "audio/mpegurl" ||
                mime == "audio/x-mpegurl"
            ) {
                return true
            }
            val path = runCatching { java.net.URI(url?.trim().orEmpty()).path }.getOrNull().orEmpty()
            return path.endsWith(".m3u8", ignoreCase = true)
        }

        /** True when a URL stream is a DASH manifest, by its MIME type or a DASH `data:` address. */
        @JvmStatic
        fun isDashStream(url: String?, mimeType: String?): Boolean =
            mimeType?.trim()?.lowercase() == "application/dash+xml" ||
                url?.trim()?.startsWith("data:application/dash+xml", ignoreCase = true) == true

        /**
         * True for streams the player reads as many separate files (HLS or DASH). They take no
         * intro prefix, no single-file cache key and no read-ahead into the playback cache.
         */
        @JvmStatic
        fun isSegmentedStream(url: String?, mimeType: String?): Boolean =
            isHlsStream(url, mimeType) || isDashStream(url, mimeType)

        /**
         * Longest hold for a pipe stream. A pipe is written at the pace it is read, so a paused
         * song keeps it open; the limit only ends a hold whose source was never closed.
         */
        const val PIPE_LEASE_MAX_MS: Long = 3L * 60L * 60L * 1000L

        /**
         * Longest hold for a file that is still being written. The extension writes it as fast as
         * the network allows, independent of playback, so the hold normally ends within seconds;
         * the limit covers a download that stops without the file ever being read again.
         */
        const val GROWING_LEASE_MAX_MS: Long = 30L * 60L * 1000L

        /**
         * Boolean key used in two places. In the host config it tells an extension that the host
         * can play a seekable file descriptor whose file is still being written. In
         * `StreamResult.extras` it marks such a descriptor; `AudioMetadata.contentLengthBytes`
         * then gives the final length. To be moved into `PluginContract.ExtraKeys` with the next
         * plugin API release.
         */
        const val EXTRA_PROGRESSIVE_FD: String = "spotishit.progressive_fd"

        /**
         * Long key in `StreamResult.extras`: the most bytes a pipe whose length is not known yet can
         * have. With it the player can seek in the song while it loads (see [LoadingStreamDataSource]).
         */
        const val EXTRA_LENGTH_AT_MOST: String = "spotishit.length_at_most"

        /**
         * Long key in `StreamResult.extras`: the largest range to ask for in one request. A source
         * sets it for a server that sends an open-ended request at about playback speed, so that
         * the player can still build a buffer (see [RangedReadDataSource]).
         */
        const val EXTRA_RANGE_BYTES: String = "spotishit.range_bytes"

        /**
         * The app's HTTP client for streams with [EXTRA_RANGE_BYTES], or null for the player's own.
         * With it the ranges of one file share a connection.
         */
        @Volatile
        var rangedCalls: (() -> Call.Factory)? = null

        /** The HTTP reader for a URL [stream]: its request headers, and its range size when it names one. */
        @JvmStatic
        fun httpFactory(stream: StreamResult, defaultUserAgent: String?): DataSource.Factory {
            val rangeBytes = stream.extras.getLong(EXTRA_RANGE_BYTES, 0L)
            val calls = if (rangeBytes > 0L) rangedCalls?.invoke() else null
            if (calls != null) return RangedReadDataSource.youTubeFactory(stream.headers.associate { it.name to it.value }, rangeBytes, calls)
            val http = HeaderInjectingHttpDataSourceFactory(stream.headers, defaultUserAgent)
            return if (rangeBytes > 0L) RangedReadDataSource.Factory(http, rangeBytes) else http
        }

        /**
         * True when [streamResult] is read while its extension still writes it: a pipe, or a
         * seekable file marked as still growing. [bridge] holds the extension for such streams,
         * and the binding manager hands a hold over to it when the call that returned the stream
         * ends. The conditions match the ones [bridge] uses.
         */
        @JvmStatic
        fun needsProducer(streamResult: StreamResult): Boolean {
            if (streamResult.status != PluginContract.StreamStatus.OK || streamResult.streamFd == null) return false
            return when (streamResult.transportType) {
                PluginContract.TransportType.PIPE_FD -> true
                PluginContract.TransportType.SEEKABLE_FD -> !streamResult.seekable || (
                    (streamResult.audio?.contentLengthBytes ?: C.LENGTH_UNSET.toLong()) > 0L &&
                        streamResult.extras.getBoolean(EXTRA_PROGRESSIVE_FD, false)
                    )
                else -> false
            }
        }
    }
}
