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

import android.app.Application
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugins.SpotishitPlugins
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** The sources that "Download from" offers for a song, and which of them it calls lossless. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SourceChoiceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val compressed = "com.example.compressed"
    private val host = PluginHost(context, builtInProviders = listOf(source(compressed), source(ProviderDefaults.MONOCHROME_ID)))
        .also { ReflectionHelpers.setField(SpotishitPlugins, "started", it) }

    @After
    fun close() {
        ReflectionHelpers.setField(SpotishitPlugins, "started", null)
        host.close()
    }

    private fun source(id: String) = object : BuiltInProvider {
        override val providerId = id
        override val displayName = id
        override val capabilities = setOf(ProviderCapability.DOWNLOAD)
        override suspend fun canDownload(track: TrackDescriptor) = true
        override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback) = PluginHostResult.Success(Unit)
    }

    private fun lossless() = SourceChoice.of(context, SongsModel(1, "Song", "", "Ada", "", "spotify:track:one")) { true }
        .associate { it.providerId to it.lossless }

    @Test
    fun aCompressedSourceIsNotCalledLosslessWhileItRests() {
        val expected = mapOf(ProviderDefaults.MONOCHROME_ID to true, compressed to false)
        assertEquals(expected, lossless())
        host.registry.recordRateLimitCooldown(compressed, 60_000L)
        assertEquals(expected, lossless())
    }
}
