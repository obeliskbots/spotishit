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

package com.music.spotui.di

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** Checks which failures mean that a stream's address is no longer accepted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RefusedAddressTest {

    private fun answered(code: Int) =
        InvalidResponseCodeException(code, null, null, emptyMap(), DataSpec(Uri.parse("https://media.invalid/a")), ByteArray(0))

    @Test
    fun aRefusalIsFoundAnywhereInTheChain() {
        for (code in listOf(401, 403, 404, 410)) assertTrue("$code", PlaybackRecoveryPolicy.isRefusedAddress(answered(code)))
        assertTrue(PlaybackRecoveryPolicy.isRefusedAddress(RuntimeException(IOException(answered(403)))))
    }

    @Test
    fun busyServersAndLostConnectionsAreNoRefusal() {
        for (code in listOf(416, 429, 500, 503)) assertFalse("$code", PlaybackRecoveryPolicy.isRefusedAddress(answered(code)))
        assertFalse(PlaybackRecoveryPolicy.isRefusedAddress(IOException("connection reset")))
    }
}
