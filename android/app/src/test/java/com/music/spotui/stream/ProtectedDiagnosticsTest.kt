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

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies the in-memory buffers, limits, ordering, migration, clearing, exporting, crash
 * persistence, and debounced background writes of {@link ProtectedDiagnostics}.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ProtectedDiagnosticsTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        ProtectedDiagnostics.resetForTest()
        context.getSharedPreferences("spotify_protected", Context.MODE_PRIVATE).edit().clear().commit()
        ProtectedDiagnostics.diagnosticsFile(context)?.delete()
        java.io.File(ProtectedDiagnostics.diagnosticsFile(context)!!.path + ".bak").delete()
    }

    @After
    fun tearDown() {
        ProtectedDiagnostics.resetForTest()
        ProtectedDiagnostics.diagnosticsFile(context)?.delete()
        java.io.File(ProtectedDiagnostics.diagnosticsFile(context)!!.path + ".bak").delete()
    }

    @Test
    fun boundedLinesMatchAppendForLineAndCharLimits() {
        val buffer = ProtectedLogText.BoundedLines(ProtectedLogText.MAX_CHARS, ProtectedLogText.MAX_LINES)
        var reference = ""
        for (i in 1..275) {
            val line = "entry-$i " + "a".repeat(20)
            buffer.append(line)
            reference = ProtectedLogText.append(reference, line)
        }
        assertEquals(reference, buffer.toString())
        assertEquals(ProtectedLogText.MAX_LINES, buffer.toString().lines().size)
        assertEquals(ProtectedLogText.tail(reference, 14), buffer.tail(14))

        val charBuffer = ProtectedLogText.BoundedLines(ProtectedLogText.MAX_CHARS, ProtectedLogText.MAX_LINES)
        var charRef = ""
        for (i in 1..40) {
            val longEntry = "block-$i " + "x".repeat(2000)
            charBuffer.append(longEntry)
            charRef = ProtectedLogText.append(charRef, longEntry)
        }
        assertEquals(charRef, charBuffer.toString())
        assertTrue(charBuffer.toString().length <= ProtectedLogText.MAX_CHARS)

        val singleHuge = ProtectedLogText.BoundedLines(ProtectedLogText.MAX_CHARS, ProtectedLogText.MAX_LINES)
        val hugeLine = "z".repeat(ProtectedLogText.MAX_CHARS + 500)
        singleHuge.append(hugeLine)
        assertEquals(ProtectedLogText.append("", hugeLine), singleHuge.toString())
    }

    @Test
    fun reportBufferMatchesReportAppendAcrossOverflowAndReload() {
        val buffer = ProtectedLogText.ReportBuffer()
        var reference = ""
        var checkedFirstOverflow = false
        for (i in 1..140) {
            val line = "event-$i " + "b".repeat(850)
            buffer.append(line)
            if (!checkedFirstOverflow) {
                reference = ProtectedLogText.reportAppend(reference, line)
                if (reference.contains(ProtectedLogText.REPORT_OMITTED_MARKER)) {
                    assertEquals(reference, buffer.toString())
                    checkedFirstOverflow = true
                }
            }
        }
        assertTrue(checkedFirstOverflow)
        val text = buffer.toString()
        assertTrue(text.length <= ProtectedLogText.REPORT_MAX_CHARS)
        assertTrue(text.startsWith("event-1 "))
        assertTrue(text.contains("event-140 "))
        assertEquals(
            text.indexOf(ProtectedLogText.REPORT_OMITTED_MARKER),
            text.lastIndexOf(ProtectedLogText.REPORT_OMITTED_MARKER),
        )

        val reloaded = ProtectedLogText.ReportBuffer()
        reloaded.load(text)
        assertEquals(text, reloaded.toString())
        for (i in 141..155) {
            reloaded.append("event-$i " + "c".repeat(850))
        }
        val afterReload = reloaded.toString()
        assertTrue(afterReload.length <= ProtectedLogText.REPORT_MAX_CHARS)
        assertTrue(afterReload.startsWith("event-1 "))
        assertTrue(afterReload.contains("event-155 "))
        assertEquals(
            afterReload.indexOf(ProtectedLogText.REPORT_OMITTED_MARKER),
            afterReload.lastIndexOf(ProtectedLogText.REPORT_OMITTED_MARKER),
        )
    }

    @Test
    fun recordsPreserveOrderAcrossPreviewExportAndReload() {
        ProtectedDiagnostics.flushDelayMs = 60_000L
        ProtectedDiagnostics.routing(context)
        ProtectedDiagnostics.record(context, "route-step-1")
        ProtectedDiagnostics.begin(context, "trackA", 11L)
        ProtectedDiagnostics.record(context, "attempt-step-1")
        ProtectedDiagnostics.record(context, "attempt-step-2")
        ProtectedDiagnostics.recordStatus(context, "track=trackA phase=playing")
        ProtectedDiagnostics.recordQueueSwipe(context, "accepted")
        ProtectedDiagnostics.setSeek(context, "track=trackA targetMs=5000", "pending")
        ProtectedDiagnostics.setSeekResult(context, "clock advancing")
        ProtectedDiagnostics.setCryptoValidation(context, "valid-cenc")
        ProtectedDiagnostics.comparison(context, "trackA/11", "comp-event", "match-ok")

        val preview = ProtectedDiagnostics.preview(context)
        val idx1 = preview.indexOf("route-step-1")
        val idx2 = preview.indexOf("attempt-step-1")
        val idx3 = preview.indexOf("attempt-step-2")
        assertTrue(idx1 in 0 until idx2 && idx2 < idx3)

        val exportedBefore = ProtectedDiagnostics.export(context)
        assertTrue(exportedBefore.contains("Last status=track=trackA phase=playing"))
        assertTrue(exportedBefore.contains("Last queue swipe=accepted"))
        assertTrue(exportedBefore.contains("Last seek=track=trackA targetMs=5000"))
        assertTrue(exportedBefore.contains("Last seek result=clock advancing"))
        assertTrue(exportedBefore.contains("Last protected validation=valid-cenc"))
        assertTrue(exportedBefore.contains("Last independent comparison=match-ok"))
        assertTrue(exportedBefore.contains("route-step-1"))
        assertTrue(exportedBefore.contains("attempt-step-2"))

        ProtectedDiagnostics.flushNow(context)
        ProtectedDiagnostics.resetForTest()

        assertEquals(preview, ProtectedDiagnostics.preview(context))
        assertEquals(exportedBefore, ProtectedDiagnostics.export(context))
        assertEquals("track=trackA phase=playing", ProtectedDiagnostics.lastStatus(context))
    }

    @Test
    fun migrationMovesLegacyPreferencesAndPreservesSettings() {
        val prefs = context.getSharedPreferences("spotify_protected", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("enabled_default_418", true)
            .putBoolean("enabled", false)
            .putBoolean("first", true)
            .putString("journal", "2026-12-22 00:00:01.000Z legacy-line")
            .putString("attempt_report", "Attempt track=legacyTrack token=7")
            .putString("previous_attempt_report", "Attempt track=olderTrack token=6")
            .putString("attempt_key", "legacyTrack/7")
            .putString("previous_attempt_key", "olderTrack/6")
            .putBoolean("report_started", true)
            .putBoolean("route_started", false)
            .putString("last_crash", "java.lang.RuntimeException")
            .putString("last_queue_swipe", "legacy-swipe")
            .putString("status", "HTTP 429 rate limit")
            .putString("last_seek", "legacy-seek")
            .putString("last_seek_result", "legacy-seek-result")
            .putString("last_crypto_validation", "legacy-crypto")
            .putString("last_native_comparison", "legacy-comp")
            .commit()

        ProtectedDiagnostics.flushDelayMs = 60_000L
        val exported = ProtectedDiagnostics.export(context)

        assertTrue(exported.contains("Native route enabled=false"))
        assertTrue(exported.contains("Last crash=java.lang.RuntimeException"))
        assertTrue(exported.contains("Last queue swipe=legacy-swipe"))
        assertTrue(exported.contains("Last status=HTTP 429 rate limit"))
        assertTrue(exported.contains("Last seek=legacy-seek"))
        assertTrue(exported.contains("Last seek result=legacy-seek-result"))
        assertTrue(exported.contains("Last protected validation=legacy-crypto"))
        assertTrue(exported.contains("Last independent comparison=legacy-comp"))
        assertTrue(exported.contains("Attempt track=legacyTrack token=7"))
        assertTrue(exported.contains("Attempt track=olderTrack token=6"))
        assertEquals("HTTP 429 rate limit", ProtectedDiagnostics.lastStatus(context))
        assertEquals("2026-12-22 00:00:01.000Z legacy-line", ProtectedDiagnostics.preview(context))

        assertFalse(prefs.contains("journal"))
        assertFalse(prefs.contains("attempt_report"))
        assertFalse(prefs.contains("previous_attempt_report"))
        assertFalse(prefs.contains("status"))
        assertFalse(prefs.contains("last_crash"))
        assertFalse(prefs.contains("report_started"))
        assertFalse(prefs.getBoolean("enabled", true))
        assertTrue(prefs.getBoolean("first", false))

        ProtectedDiagnostics.flushNow(context)
        ProtectedDiagnostics.resetForTest()
        assertEquals(exported, ProtectedDiagnostics.export(context))
    }

    @Test
    fun clearResetsHistoryAndReports() {
        ProtectedDiagnostics.flushDelayMs = 60_000L
        ProtectedDiagnostics.begin(context, "track1", 1L)
        ProtectedDiagnostics.record(context, "before-clear")
        ProtectedDiagnostics.begin(context, "track2", 2L)
        ProtectedDiagnostics.record(context, "second-attempt")
        ProtectedDiagnostics.recordQueueSwipe(context, "swiped")
        ProtectedDiagnostics.setSeek(context, "seek-1", "ok")
        ProtectedDiagnostics.setCryptoValidation(context, "val")
        ProtectedDiagnostics.setNativeComparison(context, "comp")

        ProtectedDiagnostics.clear(context)

        val preview = ProtectedDiagnostics.preview(context)
        assertFalse(preview.contains("before-clear"))
        assertFalse(preview.contains("second-attempt"))
        assertTrue(preview.contains("Diagnostic history cleared by user"))

        val exported = ProtectedDiagnostics.export(context)
        assertTrue(exported.contains("Last crash=None recorded"))
        assertTrue(exported.contains("Last queue swipe=No swipe recorded"))
        assertTrue(exported.contains("Last seek=No seek"))
        assertTrue(exported.contains("Last seek result=No seek result"))
        assertTrue(exported.contains("Last protected validation=No validation yet"))
        assertTrue(exported.contains("Last independent comparison=No independent comparison yet"))
        assertTrue(exported.endsWith("\nPrevious attempt report\nNone"))
    }

    @Test
    fun recordCrashWritesImmediatelyToDisk() {
        ProtectedDiagnostics.flushDelayMs = 60_000L
        ProtectedDiagnostics.recordCrash(context, "uncaught app failure; build=1.8.410", IllegalStateException("token Expired"))

        assertEquals(1, ProtectedDiagnostics.writeCount.get())
        assertTrue(ProtectedDiagnostics.diagnosticsFile(context)!!.isFile)

        ProtectedDiagnostics.resetForTest()
        val exported = ProtectedDiagnostics.export(context)
        assertTrue(exported.contains("Last crash=java.lang.IllegalStateException: token Expired"))
        assertTrue(ProtectedDiagnostics.preview(context).contains("uncaught app failure; build=1.8.410"))
    }

    @Test
    fun tenQuickRecordsCoalesceIntoSingleFileWrite() {
        ProtectedDiagnostics.flushDelayMs = 150L
        for (i in 1..10) {
            ProtectedDiagnostics.record(context, "burst-event-$i")
        }

        val deadline = System.currentTimeMillis() + 5_000L
        while (ProtectedDiagnostics.writeCount.get() < 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L)
        }
        Thread.sleep(300L)

        assertEquals(1, ProtectedDiagnostics.writeCount.get())
        val prefs = context.getSharedPreferences("spotify_protected", Context.MODE_PRIVATE)
        assertFalse(prefs.contains("journal"))

        ProtectedDiagnostics.resetForTest()
        val preview = ProtectedDiagnostics.preview(context)
        var lastPos = -1
        for (i in 1..10) {
            val pos = preview.indexOf("burst-event-$i")
            assertTrue("missing burst-event-$i", pos > lastPos)
            lastPos = pos
        }
    }
}
