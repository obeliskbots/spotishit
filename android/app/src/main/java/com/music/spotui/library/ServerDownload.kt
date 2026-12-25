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
package com.music.spotui.library

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.dispatch.DownloadOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Reads the file of a song from a library extension, for a download. */
internal object ServerDownload {
    private const val COPY_BUFFER_BYTES = 64 * 1024

    /**
     * Copies the file of [song], whose address [ServerLibrary.resolve] names, into [folder] and
     * describes it, in the quality [tier] when the library has a choice. [onProgress] is told the
     * bytes written and the length, or -1. The requests follow the rules of playback: no plain HTTP
     * address after a redirect, and the headers the extension gave. Fails when the file ends early;
     * nothing is left behind then.
     */
    @OptIn(UnstableApi::class)
    suspend fun fetch(song: SongsModel, folder: File, tier: String, onProgress: (Long, Long) -> Unit): Result<DownloadOutcome> {
        val stream = ServerLibrary.resolve(song.url, tier).getOrElse { return Result.failure(it) }
        val requestId = UUID.randomUUID().toString()
        val file = File(folder, "dl-$requestId.part")
        return withContext(Dispatchers.IO) {
            val source = DefaultHttpDataSource.Factory()
                .setUserAgent(SongPlayer.STREAM_USER_AGENT)
                .setAllowCrossProtocolRedirects(false)
                .setDefaultRequestProperties(stream.headers.associate { it.name to it.value })
                .createDataSource()
            runCatching {
                val total = source.open(DataSpec(Uri.parse(stream.streamUrl.orEmpty())))
                var written = 0L
                file.outputStream().use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = source.read(buffer, 0, buffer.size)
                        if (read == C.RESULT_END_OF_INPUT) break
                        output.write(buffer, 0, read)
                        written += read
                        onProgress(written, total)
                    }
                }
                if (written == 0L || written < total) throw IOException("The file ended after $written of $total bytes")
                val type = stream.audio?.mimeType?.takeIf { it.startsWith("audio/") }
                    ?: source.responseHeaders["Content-Type"]?.firstOrNull()?.substringBefore(';')?.trim().orEmpty()
                val audio = (stream.audio ?: AudioMetadata(mimeType = type)).copy(
                    container = stream.audio?.container?.takeIf { it.isNotBlank() } ?: extensionOf(type),
                    contentLengthBytes = written,
                )
                DownloadOutcome(requestId, ServerLibrary.parse(song.url)?.first.orEmpty(), file, audio)
            }.also {
                runCatching { source.close() }
                if (it.isFailure) file.delete()
                currentCoroutineContext().ensureActive()
            }
        }
    }

    /** The file name ending for a [mimeType], for a server that names no container. */
    internal fun extensionOf(mimeType: String): String = when (mimeType.substringAfter('/').lowercase()) {
        "flac", "x-flac" -> "flac"
        "mpeg", "mp3" -> "mp3"
        "ogg", "opus" -> "ogg"
        "wav", "x-wav", "wave" -> "wav"
        else -> "m4a"
    }
}
