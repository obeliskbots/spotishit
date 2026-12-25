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

package com.music.spotui.youtube

import android.app.Application
import com.metrolist.innertube.models.response.PlayerResponse
import com.metrolist.music.utils.YTPlayerUtils
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.stream.DirectDeviceVerdict
import com.music.spotui.ui.plugins.testCatalog
import com.music.spotui.ui.plugins.testOrdering
import com.music.spotui.ui.plugins.testPlugin
import com.music.spotui.ui.plugins.testTrust
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** When YouTube takes part as a source of the app itself, and which of its formats a song is read from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BuiltInYouTubeTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @After
    fun tearDown() {
        DirectDeviceVerdict.onChange = null
        scope.cancel()
    }

    private fun installWith(catalog: PluginCatalog): ProviderRegistry {
        val registry = ProviderRegistry(catalog, testTrust(), testOrdering())
        BuiltInYouTube.install(context, catalog, registry, scope)
        return registry
    }

    private fun ProviderRegistry.sources() = listBuiltInProviders().map { it.providerId }

    /** The sources that are asked for a song of the catalog, and for one pinned to YouTube. */
    private fun ProviderRegistry.asked(pin: String? = null) =
        getOrderedProviders(ProviderCapability.STREAM, pinnedProviderId = pin).map { it.id }

    @Test
    fun itTakesPartWhileTheLicenseServiceDeclinesDirect() {
        val registry = installWith(testCatalog())
        assertEquals(emptyList<String>(), registry.asked())
        DirectDeviceVerdict.noteRefusal(context, "track-1", "license rejected: HTTP 403")
        assertEquals(listOf(ProviderDefaults.YOUTUBE_ID), registry.asked())
        DirectDeviceVerdict.noteSuccess(context)
        assertEquals(emptyList<String>(), registry.asked())
    }

    @Test
    fun aSongAddedFromYouTubeIsAlwaysReadFromIt() {
        val registry = installWith(testCatalog())
        assertEquals(listOf(ProviderDefaults.YOUTUBE_ID), registry.asked(pin = ProviderDefaults.YOUTUBE_ID))
    }

    @Test
    fun anInstalledYouTubeExtensionTakesItsPlace() {
        val registry = installWith(testCatalog(testPlugin(id = ProviderDefaults.YOUTUBE_ID, cert = "cc33")))
        DirectDeviceVerdict.noteRefusal(context, "track-1", "license rejected: HTTP 403")
        assertEquals(emptyList<String>(), registry.sources())
    }

    private fun sound(itag: Int, mime: String, bitrate: Int, dubbed: Boolean = false) = PlayerResponse.StreamingData.Format(
        itag = itag, url = "https://example.invalid/$itag?clen=4096", mimeType = mime, bitrate = bitrate,
        width = null, height = null, contentLength = null, quality = "", fps = null, qualityLabel = null,
        averageBitrate = null, audioQuality = null, approxDurationMs = null, audioSampleRate = 48_000, audioChannels = 2,
        loudnessDb = null, lastModified = null, signatureCipher = null, cipher = null,
        audioTrack = if (dubbed) PlayerResponse.StreamingData.Format.AudioTrack("English", "en.3", true) else null,
    )

    private val sounds = listOf(
        sound(600, "audio/webm; codecs=\"opus\"", 34_000),
        sound(249, "audio/webm; codecs=\"opus\"", 52_000),
        sound(140, "audio/mp4; codecs=\"mp4a.40.2\"", 130_000),
        sound(251, "audio/webm; codecs=\"opus\"", 128_000),
        sound(251, "audio/webm; codecs=\"opus\"", 160_000, dubbed = true),
    )

    private fun pick(lowData: Boolean = false, aacOnly: Boolean = false) =
        YTPlayerUtils.pickSongFormat(sounds, lowData, aacOnly)

    @Test
    fun aSongIsReadInTheBestFormatForItsUse() {
        assertEquals("Opus over AAC at a similar bitrate, without the dubbed track", 128_000, pick()?.bitrate)
        assertEquals("the data saver keeps a usable bitrate", 249, pick(lowData = true)?.itag)
        assertEquals("a saved file is AAC", 140, pick(aacOnly = true)?.itag)
        assertNull(YTPlayerUtils.pickSongFormat(emptyList(), lowData = false, aacOnly = false))
    }

    @Test
    fun theFormatIsDescribedForThePlayerAndTheCache() {
        fun described(itag: Int) = YouTubeProvider.audioOf(
            YTPlayerUtils.SongPlaybackData(
                url = sounds.first { it.itag == itag }.url.orEmpty(), headers = emptyMap(), rangeBytes = 1L,
                format = sounds.first { it.itag == itag }, durationMs = 0L, expiresInSeconds = 0,
            ),
        )
        val opus = described(249)
        assertEquals(listOf("audio/webm", "webm", "opus", "OPUS 52 kbps"), listOf(opus.mimeType, opus.container, opus.codec, opus.qualityLabel))
        assertEquals(4_096L, opus.contentLengthBytes)
        val aac = described(140)
        assertEquals(listOf("audio/mp4", "m4a", "aac", "AAC 130 kbps"), listOf(aac.mimeType, aac.container, aac.codec, aac.qualityLabel))
    }
}
