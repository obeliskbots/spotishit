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

import android.app.Application
import com.music.spotui.plugin.host.PluginHost
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks that an installed source stays visible to playback while [OrpheonRuntime.refresh] runs
 * on another thread, as it does when an extension is installed or updated.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OrpheonRuntimeRefreshTest {

    private lateinit var host: PluginHost

    @After
    fun tearDown() {
        OrpheonRuntime.remove(ID)
        OrpheonRuntime.resetForTest()
        host.close()
    }

    @Test
    fun sourcesStayListedDuringARefresh() {
        val app = RuntimeEnvironment.getApplication()
        val folder = File(app.filesDir, "orpheon/$ID").apply { mkdirs() }
        File(folder, "main.js").writeText("myspoti.provide('audio-source', function () { return null; });")
        File(folder, "manifest.json").writeText(
            """{"id":"$ID","name":"Refresh","version":"1.0.0","main":"main.js","actions":[{"name":"audio.source"}]}""",
        )
        host = PluginHost(app)
        OrpheonRuntime.initialize(app, host)
        assertTrue(OrpheonRuntime.hasStreamProvider())

        val done = AtomicBoolean(false)
        val problem = AtomicReference<String?>(null)
        val reader = thread {
            while (!done.get() && problem.get() == null) {
                val seen = runCatching { OrpheonRuntime.sourceRows().map { it.providerId } }
                if (seen.getOrNull() != listOf("orpheon.$ID")) problem.set(seen.toString())
            }
        }
        repeat(REFRESHES) { OrpheonRuntime.refresh() }
        done.set(true)
        reader.join()
        assertNull("the source list seen during a refresh", problem.get())
    }

    private companion object {
        const val ID = "test.refresh"
        const val REFRESHES = 500
    }
}
