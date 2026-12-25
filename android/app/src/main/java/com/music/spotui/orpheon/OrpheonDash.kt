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

import android.net.Uri
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import java.io.ByteArrayInputStream

/**
 * Lossless DASH answers of Orpheon `audio-source` hooks.
 *
 * An extension may answer with `{ manifest }` instead of `{ url }`: an MPEG-DASH manifest, base64
 * encoded and at most 1 MB, of FLAC in fragmented MP4 described by a `SegmentTemplate` with a
 * `SegmentTimeline` and absolute https addresses. The host carries the manifest to the player as
 * a `data:` address with the DASH MIME type, and the player reads its segments in order.
 */
object OrpheonDash {
    /** MIME type the player uses to recognise a DASH manifest. */
    const val MIME_TYPE = "application/dash+xml"

    private const val DATA_PREFIX = "data:$MIME_TYPE;base64,"
    private const val MAX_MANIFEST_BYTES = 1024 * 1024

    /** A checked manifest: its text, its stated length and whether its audio is FLAC. */
    data class Manifest(val base64: String, val xml: String, val durationMs: Long, val flac: Boolean) {
        /** The address the player opens for this manifest. */
        val dataUri: String get() = DATA_PREFIX + base64
    }

    /**
     * Decodes [base64] and checks that it is a DASH manifest of the documented form. Returns null
     * when it is not valid base64, larger than 1 MB, not an MPD, has segment addresses that are
     * not https, or cannot be read by the player.
     */
    fun parse(base64: String?): Manifest? {
        val compact = base64?.filterNot { it.isWhitespace() }?.takeIf { it.isNotEmpty() } ?: return null
        if (compact.length > MAX_MANIFEST_BYTES * 4 / 3 + 4) return null
        val bytes = runCatching { Base64.decode(compact, Base64.DEFAULT) }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_MANIFEST_BYTES) return null
        val xml = String(bytes, Charsets.UTF_8)
        if (!xml.contains("<MPD")) return null
        if (!xml.contains("SegmentTemplate")) return null
        val addresses = Regex("""(?:initialization|media)\s*=\s*"([^"]*)"""").findAll(xml).map { it.groupValues[1] }.toList()
        if (addresses.isEmpty() || addresses.any { !it.replace("&amp;", "&").startsWith("https://") }) return null
        if (!playable(bytes)) return null
        val codecs = Regex("""codecs\s*=\s*"([^"]*)"""").findAll(xml).map { it.groupValues[1].lowercase() }.toList()
        val flac = codecs.any { it.startsWith("flac") } || (codecs.isEmpty() && xml.contains("audio/flac"))
        return Manifest(compact, xml, durationMs(xml), flac)
    }

    /**
     * Whether the player's own parser reads [manifest] as a complete recording. The player is given
     * the manifest on the main thread, where a manifest it cannot read would end the app.
     */
    @OptIn(UnstableApi::class)
    private fun playable(manifest: ByteArray): Boolean = runCatching {
        val read = DashManifestParser().parse(Uri.EMPTY, ByteArrayInputStream(manifest))
        !read.dynamic && read.periodCount > 0
    }.getOrDefault(false)

    /** True when [url] is a manifest address made by [Manifest.dataUri]. */
    fun isDataUri(url: String?): Boolean = url?.startsWith(DATA_PREFIX) == true

    /** The manifest bytes held in a [Manifest.dataUri], or null for any other address. */
    fun bytesOf(url: String?): ByteArray? {
        if (!isDataUri(url)) return null
        return runCatching { Base64.decode(url!!.substring(DATA_PREFIX.length), Base64.DEFAULT) }.getOrNull()
    }

    /**
     * Length stated by the manifest's `mediaPresentationDuration` (ISO 8601, for example
     * `PT3M24.346S`), or 0 when it has none.
     */
    fun durationMs(xml: String): Long {
        val value = Regex("""mediaPresentationDuration\s*=\s*"([^"]*)"""").find(xml)?.groupValues?.get(1) ?: return 0L
        val match = Regex("""^P(?:(\d+(?:\.\d+)?)D)?T?(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?$""")
            .find(value.trim()) ?: return 0L
        val (days, hours, minutes, seconds) = match.destructured
        val totalSeconds = (days.toDoubleOrNull() ?: 0.0) * 86_400 +
            (hours.toDoubleOrNull() ?: 0.0) * 3_600 +
            (minutes.toDoubleOrNull() ?: 0.0) * 60 +
            (seconds.toDoubleOrNull() ?: 0.0)
        return (totalSeconds * 1000).toLong()
    }
}
