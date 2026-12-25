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

package com.music.spotui.plugin.host.dispatch

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Checks what is remembered about songs that a source could not play, also over a restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceMemoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val misses by lazy { File(folder.root, "state/misses.txt") }
    private val unavailable by lazy { File(folder.root, "state/unavailable.txt") }
    private var now = System.currentTimeMillis()

    /** The memory as it is after a start of the app. */
    private fun started() = SourceMemory(misses, unavailable, { now }, deathCooldownMs = 0L, timings = null)

    private fun track(name: String) =
        TrackDescriptor(spotishitTrackId = "$name|1", title = name, spotifyTrackId = name.padEnd(22, 'x'), preferredQuality = TIER)

    private fun SourceMemory.refuse(source: String, song: String) = noteExtensionOutcome(
        source, track(song), TIER,
        PluginHostResult.Failure(PluginHostError.PluginReported(source, PluginError(PluginContract.ErrorCode.ERROR_NOT_FOUND))),
    )

    /** Waits until the worker of this memory has written its files. */
    private fun SourceMemory.awaitSaved() {
        ReflectionHelpers.getField<ExecutorService>(this, "missPersistExecutor").submit {}.get(30, TimeUnit.SECONDS)
    }

    @Test
    fun refusalsAreKeptOverARestart() {
        started().apply {
            refuse("one", "first")
            refuse("one", "second")
            reportWrongTrack("two", track("first"))
            awaitSaved()
        }

        val again = started()
        assertTrue(again.isKnownUnavailable("one", track("first")))
        assertTrue(again.isKnownUnavailable("one", track("second")))
        assertTrue(again.trackMissCooldownRemainingMs("one", track("second"), TIER) > 0L)
        assertTrue(again.isWrongTrack("two", track("first")))
        assertFalse(again.isKnownUnavailable("two", track("second")))
        assertEquals("a temporary file was left", setOf(misses, unavailable), folder.root.resolve("state").listFiles()!!.toSet())
    }

    /** Songs prepared in the background, one after the other, while a server takes requests and never answers. */
    @Test
    fun aSilentServerIsLeftAloneInTheBackground() {
        val memory = started()
        var asked = 0
        while (asked < 20 && memory.backgroundHoldRemainingMs("one") == 0L) {
            asked++
            val silent = PluginHostError.Timeout("one", "resolveStream", 20_000L)
            memory.noteExtensionOutcome("one", track("song $asked"), TIER, PluginHostResult.Failure(silent), interactiveTap = false)
        }
        assertEquals("requests before the first pause", SourceMemory.SERVER_FAILURE_STREAK, asked)
    }

    @Test
    fun recordsEndWithTheirTime() {
        val memory = started()
        memory.reportWrongTrack("one", track("first"))
        assertTrue(memory.isWrongTrack("one", track("first")))
        now += 365L * 24 * 3_600_000L
        assertFalse(memory.isWrongTrack("one", track("first")))
        assertEquals(0L, memory.unavailableRemainingMs("one", track("first"), TIER))
    }

    @Test
    fun damagedLinesAreLeftOut() {
        misses.parentFile!!.mkdirs()
        val until = now + 60_000L
        val song = "spotify:track:${"good".padEnd(22, 'x')}|$TIER"
        misses.writeText("\nno time\nx\tone|spotify:track:a|$TIER\n$until\tone|$song\n")
        unavailable.writeText("W\n$until\nW\tx\ty\nS\tone\tx\n$until\ttwo|$song\n")
        val memory = started()
        assertTrue(memory.isKnownUnavailable("one", track("good")))
        assertTrue(memory.isKnownUnavailable("two", track("good")))
        assertFalse(memory.servedRecently("one"))
    }

    private companion object {
        const val TIER = PluginContract.Quality.HIGH
    }
}
