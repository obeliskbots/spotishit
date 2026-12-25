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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a song counts as one that no source has, which leaves it alone for two weeks. */
class NobodyHasSongTest {
    private fun answered(code: Int, text: String = "") = PluginHostError.PluginReported("p", PluginError(code = code, message = text))

    private fun failed(vararg errors: PluginHostError) =
        PluginHostError.AllProvidersFailed("download", errors.map { ProviderAttemptError("p", it) })

    @Test
    fun onlyTheAnswersOfAllSourcesTellIt() {
        assertTrue(nobodyHas(failed(answered(ErrorCode.ERROR_NOT_FOUND), answered(ErrorCode.ERROR_QUALITY_UNAVAILABLE))))
        assertFalse(nobodyHas(failed(answered(ErrorCode.ERROR_NOT_FOUND), answered(ErrorCode.ERROR_NETWORK))))
        assertFalse(nobodyHas(failed(PluginHostError.Timeout("p", "download", 8_000L))))
        assertFalse(nobodyHas(answered(ErrorCode.ERROR_NOT_FOUND)))
    }

    @Test
    fun aSourceWhoseServerFailedTellsNothing() =
        assertFalse(nobodyHas(failed(answered(ErrorCode.ERROR_NOT_FOUND, "search answered HTTP 503"))))

    @Test
    fun aSourceThatIsNotAskedForAWhileTellsNothing() = assertFalse(nobodyHas(failed()))

    /** Such a song was left alone for two weeks in Google Drive, and its row said that no source has it. */
    @Test
    fun aRefusedRequestThatIsReportedAsNotFoundTellsNothing() =
        assertFalse(nobodyHas(failed(answered(ErrorCode.ERROR_NOT_FOUND, "Rate limit reached"))))
}
