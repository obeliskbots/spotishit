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
package com.music.spotui.orpheon

import android.util.Log
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.match.RecordingIdentity
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Verifies that an audio URL returned by an Orpheon extension corresponds to the requested
 * Spotify track before playback or precaching accepts it.
 *
 * Probes the initial bytes of the stream with an HTTP Range request. For FLAC streams (or
 * streams whose container starts with `fLaC`), parses `STREAMINFO` and `VORBIS_COMMENT` blocks
 * to validate actual audio duration and embedded ISRC against Spotify track metadata, and
 * populates accurate [AudioMetadata]. For non-FLAC streams, validates reachability, media
 * content type, and reported duration against Spotify track metadata. The fetched prefix bytes
 * are returned so callers can seed the host intro cache without a second network request.
 */
object OrpheonTrackVerifier {

    private const val TAG = "OrpheonVerify"
    private const val DURATION_TOLERANCE_MS = 5_000L
    private const val MIN_NON_FLAC_BYTES = 16 * 1024L
    private const val MAX_PLAYLIST_BYTES = 256 * 1024
    const val DEFAULT_PROBE_BYTES = 32 * 1024
    const val PREFETCH_PROBE_BYTES = 1024 * 1024
    private const val MIN_AUDIO_AFTER_METADATA_BYTES = 512 * 1024
    private const val MAX_FLAC_TOPUP_BYTES = 2 * 1024 * 1024

    private val probeClient = OrpheonEngine.sharedHttpClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .build()

    private val interactiveProbeClient = probeClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    /** Outcome of verifying one Orpheon stream candidate against a Spotify [TrackDescriptor]. */
    sealed class Result {
        data class Verified(
            val audio: AudioMetadata,
            val prefixBytes: ByteArray,
        ) : Result()

        /** [otherRecording] is true when the file's own title or artist says that it is another recording. */
        data class Rejected(val reason: String, val otherRecording: Boolean = false) : Result()
    }

    /** Parsed FLAC `STREAMINFO` and optional `VORBIS_COMMENT` metadata. */
    data class FlacHeader(
        val sampleRateHz: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val totalSamples: Long,
        val isrc: String = "",
        val title: String = "",
        val artist: String = "",
        val audioDataOffset: Int = 0,
    ) {
        val durationMs: Long
            get() = if (sampleRateHz <= 0) 0L else totalSamples * 1_000L / sampleRateHz

        fun qualityLabel(): String {
            val khz = if (sampleRateHz % 1_000 == 0) {
                (sampleRateHz / 1_000).toString()
            } else {
                String.format(Locale.ROOT, "%.1f", sampleRateHz / 1_000.0)
            }
            return "$bitsPerSample-bit/$khz kHz"
        }
    }

    /**
     * Probes [url] and validates it against [track] and the extension's [reported] metadata.
     * Fetches up to [probeBytes] so callers can warm the intro cache from the verified prefix.
     */
    fun verify(
        url: String,
        headers: Map<String, String>,
        track: TrackDescriptor,
        reported: AudioMetadata,
        reportedDurationMs: Long = 0L,
        probeBytes: Int = DEFAULT_PROBE_BYTES,
    ): Result {
        val rangeEnd = (probeBytes.coerceAtLeast(4096) - 1).toLong()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "Spotishit/${com.music.spotui.BuildConfig.VERSION_NAME}")
            .header("Range", "bytes=0-$rangeEnd")
        for ((name, value) in headers) {
            if (name.equals("range", ignoreCase = true)) continue
            runCatching { reqBuilder.header(name, value) }
        }
        val client = if (probeBytes <= DEFAULT_PROBE_BYTES) interactiveProbeClient else probeClient
        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.Rejected("HTTP ${response.code}")
                }
                if (com.music.spotui.plugin.host.media.PluginStreamBridge.isHlsStream(url, reported.mimeType)) {
                    return verifyPlaylist(response, track, reported, reportedDurationMs)
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                if (contentType.startsWith("text/") || contentType.contains("json") || contentType.contains("xml")) {
                    return Result.Rejected("unexpected content-type $contentType")
                }
                val totalLength = parseTotalLength(response.header("Content-Range"), response.body?.contentLength() ?: -1L)
                val bodyStream = response.body?.byteStream()
                    ?: return Result.Rejected("empty response body")
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var remaining = probeBytes
                while (remaining > 0) {
                    val read = bodyStream.read(buf, 0, minOf(buf.size, remaining))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
                val bytes = out.toByteArray()
                if (bytes.size < 42) {
                    return Result.Rejected("stream too small (${bytes.size} bytes)")
                }
                val looksFlac = bytes[0] == 'f'.code.toByte() &&
                    bytes[1] == 'L'.code.toByte() &&
                    bytes[2] == 'a'.code.toByte() &&
                    bytes[3] == 'C'.code.toByte()
                val claimedFlac = reported.codec.equals("flac", ignoreCase = true) ||
                    reported.mimeType.equals("audio/flac", ignoreCase = true)

                if (looksFlac || claimedFlac) {
                    val head = parseFlacHeader(bytes, bytes.size)
                        ?: return Result.Rejected("invalid FLAC header")
                    val reason = verifyFlacHeader(head, track.durationMs, track.isrc)
                    if (reason != null) {
                        Log.w(TAG, "Rejected FLAC for '${track.title}': $reason")
                        return Result.Rejected(reason)
                    }
                    if (!track.pinned) {
                        RecordingIdentity.mismatch(
                            wanted = RecordingIdentity.Recording(track.title, track.artists, track.isrc),
                            found = RecordingIdentity.Recording(head.title, listOf(head.artist), head.isrc),
                        )?.let { return Result.Rejected(it, otherRecording = true) }
                    }
                    val bitrateKbps = if (totalLength > 0L && head.durationMs > 0L) {
                        ((totalLength * 8L) / head.durationMs).toInt().coerceAtLeast(0)
                    } else {
                        reported.bitrateKbps
                    }
                    val verifiedAudio = reported.copy(
                        mimeType = "audio/flac",
                        container = "flac",
                        codec = "flac",
                        bitrateKbps = bitrateKbps,
                        bitDepth = head.bitsPerSample,
                        sampleRateHz = head.sampleRateHz,
                        channels = head.channels,
                        qualityLabel = reported.qualityLabel?.takeIf { it.isNotBlank() } ?: head.qualityLabel(),
                        lossless = true,
                        contentLengthBytes = if (totalLength > 0L) totalLength else reported.contentLengthBytes,
                    )
                    // When prefetching a FLAC file with large embedded metadata (such as cover art),
                    // extend the cached prefix past the metadata blocks so ExoPlayer can decode
                    // initial audio frames without stalling on an immediate upstream roundtrip.
                    var prefixBytes = bytes
                    if (probeBytes >= PREFETCH_PROBE_BYTES && head.audioDataOffset > 0) {
                        val desiredEnd = minOf(
                            head.audioDataOffset + MIN_AUDIO_AFTER_METADATA_BYTES,
                            MAX_FLAC_TOPUP_BYTES,
                        )
                        val clampedEnd = if (totalLength > 0L) {
                            minOf(desiredEnd.toLong(), totalLength).toInt()
                        } else {
                            desiredEnd
                        }
                        if (clampedEnd > prefixBytes.size) {
                            val extra = fetchRange(
                                client = client,
                                url = url,
                                headers = headers,
                                startByte = prefixBytes.size.toLong(),
                                endByteInclusive = (clampedEnd - 1).toLong(),
                                maxBytes = clampedEnd - prefixBytes.size,
                            )
                            if (extra != null && extra.isNotEmpty()) {
                                val combined = ByteArray(prefixBytes.size + extra.size)
                                System.arraycopy(prefixBytes, 0, combined, 0, prefixBytes.size)
                                System.arraycopy(extra, 0, combined, prefixBytes.size, extra.size)
                                prefixBytes = combined
                            }
                        }
                    }
                    return Result.Verified(verifiedAudio, prefixBytes)
                }

                // Non-FLAC stream (e.g. AAC/M4A/MP3): reject tiny files and check reported duration.
                if (totalLength in 1L until MIN_NON_FLAC_BYTES) {
                    return Result.Rejected("audio file too small ($totalLength bytes)")
                }
                if (track.durationMs > 0L && reportedDurationMs > 0L &&
                    abs(reportedDurationMs - track.durationMs) > DURATION_TOLERANCE_MS
                ) {
                    return Result.Rejected(
                        "reported duration ${reportedDurationMs}ms differs from Spotify ${track.durationMs}ms",
                    )
                }
                val verifiedAudio = reported.copy(
                    contentLengthBytes = if (totalLength > 0L) totalLength else reported.contentLengthBytes,
                )
                Result.Verified(verifiedAudio, bytes)
            }
        } catch (error: Throwable) {
            Result.Rejected("probe failed: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** Parses FLAC `STREAMINFO` and optional `VORBIS_COMMENT` blocks from [bytes]. */
    /**
     * Checks an HLS playlist answer: it must be an M3U8 playlist, and the lengths it states (the
     * extension's `durationMs`, or the sum of a media playlist's `#EXTINF` values) must match the
     * song. The playlist is not kept as an intro, because the player reads its segments.
     */
    private fun verifyPlaylist(
        response: okhttp3.Response,
        track: TrackDescriptor,
        reported: AudioMetadata,
        reportedDurationMs: Long,
    ): Result {
        val bytes = response.body?.byteStream()?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (out.size() < MAX_PLAYLIST_BYTES) {
                val read = input.read(buf, 0, minOf(buf.size, MAX_PLAYLIST_BYTES - out.size()))
                if (read <= 0) break
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: return Result.Rejected("empty playlist")
        val text = String(bytes, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (!text.startsWith("#EXTM3U")) return Result.Rejected("not an HLS playlist")
        if (track.durationMs > 0L && reportedDurationMs > 0L &&
            abs(reportedDurationMs - track.durationMs) > DURATION_TOLERANCE_MS
        ) {
            return Result.Rejected("reported duration ${reportedDurationMs}ms differs from Spotify ${track.durationMs}ms")
        }
        // A media playlist lists every segment with its length; a master playlist only names
        // other playlists, so its total is not known here.
        val segments = Regex("""#EXTINF:\s*([0-9.]+)""").findAll(text).mapNotNull { it.groupValues[1].toDoubleOrNull() }.toList()
        if (segments.isNotEmpty() && text.contains("#EXT-X-ENDLIST") && track.durationMs > 0L) {
            val totalMs = (segments.sum() * 1000).toLong()
            if (abs(totalMs - track.durationMs) > DURATION_TOLERANCE_MS) {
                return Result.Rejected("playlist length ${totalMs}ms differs from Spotify ${track.durationMs}ms")
            }
        }
        return Result.Verified(reported.copy(contentLengthBytes = -1L), ByteArray(0))
    }

    fun parseFlacHeader(bytes: ByteArray, size: Int = bytes.size): FlacHeader? {
        if (size < 42 || size > bytes.size) return null
        if (bytes[0] != 'f'.code.toByte() ||
            bytes[1] != 'L'.code.toByte() ||
            bytes[2] != 'a'.code.toByte() ||
            bytes[3] != 'C'.code.toByte()
        ) {
            return null
        }
        var head: FlacHeader? = null
        var isrc = ""
        var title = ""
        var artist = ""
        var audioDataOffset = 0
        var at = 4
        while (at + 4 <= size) {
            val headerByte = bytes[at].toInt() and 0xff
            val kind = headerByte and 0x7f
            val isLast = (headerByte and 0x80) != 0
            val length = ((bytes[at + 1].toInt() and 0xff) shl 16) or
                ((bytes[at + 2].toInt() and 0xff) shl 8) or
                (bytes[at + 3].toInt() and 0xff)
            val start = at + 4
            if (head == null && kind != 0) return null
            if (kind == 0) {
                if (length < 34 || start + 18 > size) return null
                var packed = 0L
                for (i in 0 until 8) {
                    packed = (packed shl 8) or (bytes[start + 10 + i].toLong() and 0xffL)
                }
                val sampleRate = (packed ushr 44).toInt()
                val channels = ((packed ushr 41) and 7L).toInt() + 1
                val bits = ((packed ushr 36) and 31L).toInt() + 1
                val totalSamples = packed and 0xFFFFFFFFFL
                head = FlacHeader(
                    sampleRateHz = sampleRate,
                    channels = channels,
                    bitsPerSample = bits,
                    totalSamples = totalSamples,
                )
            } else if (kind == 4 && start + length <= size) {
                parseVorbisComments(bytes, start, start + length) { key, value ->
                    when (key) {
                        "ISRC" -> if (isrc.isEmpty()) isrc = value
                        "TITLE" -> if (title.isEmpty()) title = value
                        "ARTIST" -> if (artist.isEmpty()) artist = value
                    }
                }
            }
            val blockEnd = start + length
            if (blockEnd > audioDataOffset) audioDataOffset = blockEnd
            if (isLast) break
            at = blockEnd
        }
        val resolved = head ?: return null
        if (resolved.sampleRateHz <= 0 || resolved.totalSamples <= 0L) return null
        return resolved.copy(isrc = isrc, title = title, artist = artist, audioDataOffset = audioDataOffset)
    }

    private fun fetchRange(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        startByte: Long,
        endByteInclusive: Long,
        maxBytes: Int,
    ): ByteArray? {
        if (startByte < 0L || endByteInclusive < startByte || maxBytes <= 0) return null
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "Spotishit/${com.music.spotui.BuildConfig.VERSION_NAME}")
            .header("Range", "bytes=$startByte-$endByteInclusive")
        for ((name, value) in headers) {
            if (name.equals("range", ignoreCase = true)) continue
            runCatching { reqBuilder.header(name, value) }
        }
        return runCatching {
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (response.code != 206 && !(response.code == 200 && startByte == 0L)) return@use null
                val stream = response.body?.byteStream() ?: return@use null
                val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
                val buf = ByteArray(16 * 1024)
                var remaining = maxBytes
                while (remaining > 0) {
                    val read = stream.read(buf, 0, minOf(buf.size, remaining))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    remaining -= read
                }
                out.toByteArray()
            }
        }.getOrNull()
    }

    /**
     * Validates a parsed [FlacHeader] against Spotify [expectedDurationMs] and [expectedIsrc].
     * Returns `null` when valid, or a short rejection reason.
     */
    fun verifyFlacHeader(
        head: FlacHeader,
        expectedDurationMs: Long,
        expectedIsrc: String?,
    ): String? {
        val actualMs = head.durationMs
        if (actualMs <= 0L) return "unknown FLAC duration"
        if (expectedDurationMs > 0L && abs(actualMs - expectedDurationMs) > DURATION_TOLERANCE_MS) {
            return "FLAC duration ${actualMs}ms differs from Spotify ${expectedDurationMs}ms"
        }
        val wantIsrc = expectedIsrc?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val gotIsrc = head.isrc.trim().uppercase(Locale.ROOT)
        if (wantIsrc.isNotEmpty() && gotIsrc.isNotEmpty() && wantIsrc != gotIsrc) {
            return "FLAC ISRC $gotIsrc differs from Spotify $wantIsrc"
        }
        return null
    }

    private fun parseVorbisComments(
        bytes: ByteArray,
        start: Int,
        end: Int,
        onField: (String, String) -> Unit,
    ) {
        var pos = start
        if (pos + 4 > end) return
        val vendorLen = readLittleEndianInt(bytes, pos)
        pos += 4 + vendorLen
        if (vendorLen < 0 || pos + 4 > end) return
        val count = readLittleEndianInt(bytes, pos)
        pos += 4
        if (count <= 0 || count > 4096) return
        for (i in 0 until count) {
            if (pos + 4 > end) break
            val len = readLittleEndianInt(bytes, pos)
            pos += 4
            if (len < 0 || pos + len > end) break
            val entry = String(bytes, pos, len, StandardCharsets.UTF_8)
            pos += len
            val eq = entry.indexOf('=')
            if (eq > 0) {
                val key = entry.substring(0, eq).trim().uppercase(Locale.ROOT)
                val value = entry.substring(eq + 1).trim()
                if (value.isNotEmpty()) onField(key, value)
            }
        }
    }

    private fun readLittleEndianInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8) or
            ((bytes[offset + 2].toInt() and 0xff) shl 16) or
            ((bytes[offset + 3].toInt() and 0xff) shl 24)

    private fun parseTotalLength(contentRange: String?, bodyLength: Long): Long {
        if (!contentRange.isNullOrBlank()) {
            val slash = contentRange.lastIndexOf('/')
            if (slash >= 0) {
                val total = contentRange.substring(slash + 1).trim().toLongOrNull()
                if (total != null && total > 0L) return total
            }
        }
        return bodyLength
    }
}
