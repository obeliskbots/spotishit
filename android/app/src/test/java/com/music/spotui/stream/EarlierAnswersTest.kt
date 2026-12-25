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

import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ProviderAttemptError
import com.music.spotui.plugin.host.dispatch.DownloadStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which answers still hold when the search for a song begins again. */
class EarlierAnswersTest {
    private val answers = EarlierAnswers()

    private fun reported(id: String, code: Int) = PluginHostError.PluginReported(id, PluginError(code = code, message = ""))

    private fun refuses(id: String, code: Int) = answers.note(DownloadStep.Refused(id, reported(id, code)))

    @Test
    fun onlyASourceWithoutTheSongIsLeftOut() {
        refuses("none", ErrorCode.ERROR_NOT_FOUND)
        refuses("compressed", ErrorCode.ERROR_UNSUPPORTED)
        refuses("busy", ErrorCode.ERROR_RATE_LIMITED)
        refuses("unreachable", ErrorCode.ERROR_NETWORK)
        assertEquals(setOf("none", "compressed"), answers.without())
    }

    @Test
    fun anAnswerWithoutAConnectionDoesNotCount() {
        refuses("earlier", ErrorCode.ERROR_NOT_FOUND)
        refuses("offline", ErrorCode.ERROR_NOT_FOUND)
        answers.note(DownloadStep.Offline)
        assertEquals(setOf("earlier"), answers.without())
        refuses("failed", ErrorCode.ERROR_NETWORK)
        answers.note(DownloadStep.Offline)
        assertEquals(setOf("earlier"), answers.without())
    }

    @Test
    fun aSongIsMissingWhenAllAnswersTogetherSaySo() {
        refuses("one", ErrorCode.ERROR_NOT_FOUND)
        fun ended(vararg ids: Pair<String, Int>) = answers.completed(
            PluginHostError.AllProvidersFailed("download", ids.map { (id, code) -> ProviderAttemptError(id, reported(id, code)) }),
        )
        assertTrue("nobody was left to ask", nobodyHas(ended()))
        assertTrue(nobodyHas(ended("two" to ErrorCode.ERROR_NOT_FOUND)))
        assertFalse(nobodyHas(ended("two" to ErrorCode.ERROR_RATE_LIMITED)))
        assertEquals("an answer is listed once", 1, (ended("one" to ErrorCode.ERROR_NOT_FOUND) as PluginHostError.AllProvidersFailed).attempts.size)
    }
}
