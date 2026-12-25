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

package com.music.spotui.wear.playback

import androidx.media3.common.C
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** When the audio from the phone is over, and when Bluetooth only broke off. */
class ResponseBodyTest {
    private val buffer = ByteArray(64)

    @Test
    fun theSongEndsAfterItsLastByte() {
        val body = ResponseBody(ByteArray(100).inputStream(), 80)
        assertEquals(64, body.read(buffer, 0, 64))
        assertEquals(16, body.read(buffer, 0, 64))
        assertEquals(C.RESULT_END_OF_INPUT, body.read(buffer, 0, 64))
    }

    @Test
    fun aStreamThatBreaksOffIsNotTheEndOfTheSong() {
        val body = ResponseBody(ByteArray(40).inputStream(), 80)
        assertEquals(40, body.read(buffer, 0, 64))
        assertThrows(IOException::class.java) { body.read(buffer, 0, 64) }
    }

    @Test
    fun aStreamOfUnknownLengthEndsWhereItEnds() {
        val body = ResponseBody(ByteArray(40).inputStream(), C.LENGTH_UNSET.toLong())
        assertEquals(40, body.read(buffer, 0, 64))
        assertEquals(C.RESULT_END_OF_INPUT, body.read(buffer, 0, 64))
    }
}
