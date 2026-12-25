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

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.PluginHostError
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the app says about a song of a library extension: its quality, and why it does not play. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ServerLibraryTextTest {
    private fun label(audio: AudioMetadata) = ServerLibrary.qualityLabel(StreamResult(audio = audio))

    @Test
    fun theQualityIsTheOneTheExtensionNames() {
        assertEquals("AAC 320 kbps", label(AudioMetadata(mimeType = "audio/mp4", container = "mp4", qualityLabel = "AAC 320 kbps")))
        assertEquals("FLAC · Lossless", label(AudioMetadata(mimeType = "audio/flac", container = "FLAC", lossless = true)))
    }

    @Test
    fun aStatusNumberIsNotShown() {
        assertEquals("Not available", ServerLibrary.describe(PluginHostError.InvalidStreamResult("a", "JioSaavn: catalogue answered 503")))
        assertEquals("Wrong password", ServerLibrary.describe(PluginHostError.BindingFailed("a", "Wrong password", IllegalStateException())))
    }

    /** The player holds a song whose server fails, and passes over one that is gone. */
    @Test
    fun aFailingServerIsToldFromAMissingSong() {
        fun reported(code: Int, text: String) = PluginHostError.PluginReported("a", PluginError(code, text))
        val passing = listOf(
            PluginHostError.InvalidStreamResult("a", "JioSaavn: catalogue answered 503"),
            PluginHostError.BindingFailed("a", "The server answered 502", IllegalStateException()),
            PluginHostError.BindingFailed("a", "The server did not answer", IllegalStateException()),
            PluginHostError.Timeout("a", "resolveLibraryTrack", 1_000),
            reported(PluginContract.ErrorCode.ERROR_NETWORK, "no answer"),
        )
        for (error in passing) assertTrue("$error", ServerLibrary.failure(error) is IOException)
        val lasting = listOf(
            PluginHostError.InvalidStreamResult("a", "the track cannot be played"),
            PluginHostError.BindingFailed("a", "That folder was not found on the server", IllegalStateException()),
            PluginHostError.Disabled("a"),
            reported(PluginContract.ErrorCode.ERROR_NOT_FOUND, "no such song"),
        )
        for (error in lasting) assertFalse("$error", ServerLibrary.failure(error) is IOException)
        assertEquals("No such song", ServerLibrary.failure(lasting.last()).message)
    }

    @Test
    fun everyTextOfTheAppIsShortAndTranslated() {
        val own = listOf(
            PluginHostError.BindingFailed("a", "bind returned false"),
            PluginHostError.Timeout("a", "resolveLibraryTrack", 1_000),
            PluginHostError.RemoteDead("a"),
            PluginHostError.Disabled("a"),
            PluginHostError.CapabilityDenied("a", 1),
        ).map(ServerLibrary::describe)
        val tables = checkNotNull(File("src/main/assets/lang").listFiles()).map { JSONObject(it.readText()) }
        for (text in own) {
            assertTrue("$text is too long", text.length <= 33)
            assertTrue("$text has no translation", tables.all { it.has(text) })
        }
    }
}
