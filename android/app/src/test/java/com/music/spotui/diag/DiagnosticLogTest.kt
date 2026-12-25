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
package com.music.spotui.diag

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks which processes count as log recorders left over from an earlier start. */
class DiagnosticLogTest {
    private val file = "/data/user/0/com.music.spotishit/files/logs/app.log"

    private fun command(vararg arguments: String) = arguments.joinToString("\u0000", postfix = "\u0000")

    @Test
    fun aRecorderOfTheSameFileIsALeftover() {
        assertTrue(DiagnosticLog.isRecorder(command("logcat", "-v", "threadtime", "-f", file, "-r", "2048"), file))
        assertTrue(DiagnosticLog.isRecorder(command("/system/bin/logcat", "-f", file), file))
    }

    @Test
    fun otherProcessesAreLeftAlone() {
        assertFalse(DiagnosticLog.isRecorder(command("logcat", "-d", "-v", "threadtime"), file))
        assertFalse(DiagnosticLog.isRecorder(command("logcat", "-f", "/data/local/tmp/other.log"), file))
        assertFalse(DiagnosticLog.isRecorder(command("com.music.spotishit"), file))
        assertFalse(DiagnosticLog.isRecorder("", file))
    }
}
