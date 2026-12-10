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
) : Closeable {
    /** Releases any held file descriptor if playback is aborted before opening the DataSource. */
    override fun close() {
        try {
            fdToClose?.close()
        } catch (_: IOException) {
        }
    }
}

/**
 * Adapts plugin [StreamResult] payloads (`TRANSPORT_URL`, `TRANSPORT_PIPE_FD`, and
 * `TRANSPORT_SEEKABLE_FD`) into Media3 [MediaItem] + [DataSource.Factory] pairs.
 */
@OptIn(UnstableApi::class)
class PluginStreamBridge(
    private val defaultUserAgent: String? = null,
    private val introCache: HostIntroCache? = null,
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
                val mediaUri = Uri.parse(url)
                val item = buildMediaItem(mediaUri, streamResult.audio?.mimeType, metadata, streamResult)
                val http = HeaderInjectingHttpDataSourceFactory(
                    headers = streamResult.headers,
                    defaultUserAgent = defaultUserAgent,
                )
                val cacheKey = streamResult.extras.getString(PluginContract.ExtraKeys.MEDIA_CACHE_KEY)
                var prefixBytes = streamResult.introPrefixBytes
                var prefix = streamResult.introPrefixFd?.takeIf { fd ->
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
                val factory = ParcelFileDescriptorDataSourceFactory(
                    parcelFileDescriptor = fd,
                    seekable = isSeekable,
                    declaredLengthBytes = lengthBytes,
                    closeFdOnClose = true,
                    growing = growing,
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
            require(streamResult?.drmScheme.equals("widevine", ignoreCase = true)) {
                "Only Widevine DRM is supported for plugin streams"
            }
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
         * Boolean key used in two places. In the host config it tells an extension that the host
         * can play a seekable file descriptor whose file is still being written. In
         * `StreamResult.extras` it marks such a descriptor; `AudioMetadata.contentLengthBytes`
         * then gives the final length. To be moved into `PluginContract.ExtraKeys` with the next
         * plugin API release.
         */
        const val EXTRA_PROGRESSIVE_FD: String = "spotishit.progressive_fd"
    }
}
