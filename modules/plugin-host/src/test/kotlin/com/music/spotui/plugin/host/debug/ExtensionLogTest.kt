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
package com.music.spotui.plugin.host.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The end of an extension's log file, as the console and the report show it. */
class ExtensionLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun log(id: String, text: String): List<String> {
        ExtensionDebug.registerExtensionLog(id, folder.newFile().apply { writeText(text) })
        return ExtensionDebug.extensionLog(id, maxLines = 5)
    }

    @Test
    fun aShortLogIsReadWhole() {
        assertEquals(emptyList<String>(), log("empty", ""))
        assertEquals(listOf("one", "two"), log("short", "one\n\ntwo\n"))
    }

    @Test
    fun theNewestLinesAreReadWhole() {
        val short = (1..2_000).map { "line $it" }
        assertEquals(short.takeLast(5), log("many", short.joinToString("\n")))
        val long = (1..40).map { "$it " + "x".repeat(3_000) + "é" }
        assertEquals(long.takeLast(5), log("long", long.joinToString("\n", postfix = "\n")))
    }

    @Test
    fun theReportHoldsTheJournalAndTheLog() {
        log("both", "from the extension\n")
        ExtensionDebug.record("both", ExtensionDebug.Kind.CALL, ExtensionDebug.Level.WARN, "search timed out", 12)
        val report = ExtensionDebug.report("both", "Phone: test")
        assertTrue(report, "Phone: test\n\nCalls: 1 (failed 1, timed out 1, average 12 ms)\n" in report)
        assertTrue(report, " WARN  CALL      search timed out (12 ms)\n\n----- Extension log" in report)
        assertTrue(report, report.endsWith("-----\nfrom the extension\n"))
    }
}
