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

package com.music.spotui.stream

import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.host.registry.ProviderDefaults
import org.junit.Assert.assertEquals
import org.junit.Test

/** The format texts of the song's Sources sheet. */
class SongSourcesTest {

    @Test
    fun losslessStreamShowsDepthRateAndTheSourcesOwnLabel() {
        val audio = AudioMetadata(
            mimeType = "audio/flac", codec = "flac", container = "flac",
            bitDepth = 24, sampleRateHz = 96_000, lossless = true, qualityLabel = "HI_RES_LOSSLESS",
        )
        assertEquals("FLAC 24-bit · 96 kHz · HI_RES_LOSSLESS", SongSources.formatOf("tidal", audio))
    }

    @Test
    fun cdQualityLeavesOutTheUsualSampleRate() {
        val audio = AudioMetadata(mimeType = "audio/flac", codec = "flac", bitDepth = 16, sampleRateHz = 44_100, lossless = true)
        assertEquals("FLAC 16-bit", SongSources.formatOf("qobuz", audio))
    }

    @Test
    fun lossyStreamShowsItsBitrate() {
        val audio = AudioMetadata(mimeType = "audio/mp4", codec = "aac", bitrateKbps = 256)
        assertEquals("AAC 256 kbps", SongSources.formatOf("youtube", audio))
    }

    @Test
    fun missingMetadataSaysSo() {
        assertEquals("Format not reported", SongSources.formatOf("x", null))
    }

    @Test
    fun aLabelThatRepeatsTheFormatIsLeftOut() {
        val audio = AudioMetadata(mimeType = "audio/mp4", codec = "aac", bitrateKbps = 256, qualityLabel = "NoteBurner AAC 256 kbps")
        assertEquals("AAC 256 kbps", SongSources.formatOf("noteburner", audio))
        val opus = AudioMetadata(mimeType = "audio/ogg", codec = "opus", bitrateKbps = 147, qualityLabel = "OPUS 147 kbps")
        assertEquals("Opus 147 kbps", SongSources.formatOf("youtube", opus))
        // A label that says where a compressed answer came from stays.
        val fallback = AudioMetadata(mimeType = "audio/mp4", codec = "aac", qualityLabel = "Lossless FLAC · JioSaavn · AAC 320k")
        assertEquals("AAC · Lossless FLAC · JioSaavn · AAC 320k", SongSources.formatOf("lossless", fallback))
        // The name of the source itself is on the row already.
        val named = AudioMetadata(codec = "flac", bitDepth = 24, lossless = true, qualityLabel = "Monochrome · Hi-Res · FLAC · 24-bit · 48kHz")
        assertEquals("FLAC 24-bit · Hi-Res · 48kHz", SongSources.formatOf(ProviderDefaults.MONOCHROME_ID, named))
        // One that says the format in more detail stands alone.
        val alac = AudioMetadata(mimeType = "audio/mp4", codec = "alac", bitDepth = 24, sampleRateHz = 44_100, lossless = true, qualityLabel = "ALAC 24-bit · 44.1 kHz")
        assertEquals("ALAC 24-bit · 44.1 kHz", SongSources.formatOf("ak1ra", alac))
    }

    @Test
    fun errorPagesAreReducedToTheirMessage() {
        val page = "Cyan: Search failed with HTTP 404: <!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-wi"
        assertEquals("Not available", SongSources.tidy(page))
        assertEquals("Not available", SongSources.tidy("ARCOD: ARCOD answered HTTP 500"))
        assertEquals("Monochrome needs a quick browser check", SongSources.tidy("<p>Monochrome needs  a quick browser check</p>"))
        assertEquals(140, SongSources.tidy("x".repeat(500)).length)
    }
}
