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
package com.music.spotui.lossless

import android.app.Application
import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.addDownload
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** A new copy of a downloaded song has the name of the earlier one, but not its lossless check. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReplacedFileVerdictTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val song = SongsModel(7, "Song", "Album", "Artist", "", "spotify:track:0VjIjW4GlUZAMYd2vXMi3b", "0VjIjW4GlUZAMYd2vXMi3b")
    private val file = File(context.filesDir, "downloads/7.flac")
    private val other = LosslessCheck.savedKey(File(context.filesDir, "downloads/8.flac").path)
    private val results get() = ReflectionHelpers.getField<MutableMap<String, LosslessCheck.Entry>>(LosslessCheck, "results")

    @Before
    @After
    fun clean() {
        synchronized(results) { results.clear() }
        file.delete()
    }

    @Test
    fun aBetterCopyIsCheckedAnew() {
        val lossy = LosslessCheck.Entry(LosslessVerdict(LosslessVerdict.Kind.LOSSY_SOURCE, "", "", 16_000, 22_050, 16), "")
        synchronized(results) {
            results[LosslessCheck.savedKey(file.path)] = lossy
            results[other] = lossy
        }
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(64) { 1 })

        addDownload(context, song, file.path)

        ReflectionHelpers.getField<ExecutorService>(LosslessCheck, "worker").submit {}.get(10, TimeUnit.SECONDS)
        assertEquals("the other song keeps its result", setOf(other), synchronized(results) { results.keys.toSet() })
        val stored = JSONObject(File(context.filesDir, "lossless-checks.json").readText()).getJSONObject("items")
        assertTrue(stored.keys().asSequence().toList() == listOf(other))
    }
}
