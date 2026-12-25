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
package com.music.spotui.preview

import android.app.Application
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Tests what is kept of a clip lookup that got no answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreviewClipsTest {
    private val proxy = mapOf(
        "http.proxyHost" to "127.0.0.1", "http.proxyPort" to "1",
        "https.proxyHost" to "127.0.0.1", "https.proxyPort" to "1",
    )
    private var before = emptyMap<String, String?>()

    /** Sends every request to a port nobody listens on, so each lookup fails as without a connection. */
    @Before
    fun cutTheConnection() {
        before = proxy.mapValues { (name, value) -> System.setProperty(name, value) }
    }

    @After
    fun restoreTheConnection() {
        before.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
    }

    @Test
    fun aLookupWithoutAConnectionIsNotKeptAsASongWithoutAClip() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val song = ReelItem("0000000000000000000001", "Title", "Artist", "Album", "", 200_000, false)
        assertNull(PreviewClips.find(context, song))
        PreviewClips.flush(context)
        val kept = File(context.filesDir, "preview-clips.json").takeIf { it.isFile }?.readText().orEmpty()
        assertFalse(kept.contains(song.id))
    }
}
