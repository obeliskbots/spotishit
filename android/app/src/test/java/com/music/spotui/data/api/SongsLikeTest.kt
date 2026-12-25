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

package com.music.spotui.data.api

import org.junit.Assert.assertEquals
import org.junit.Test

/** The order of the songs that are like another one. */
class SongsLikeTest {
    private fun like(radio: String, named: String) = mostAlike(radio.toList(), named.toList()) { it.toString() }.joinToString("")

    @Test
    fun songsThatBothNameComeFirst() {
        assertEquals("the order of the radio, then in turn", "dbahcef", like(radio = "adbcef", named = "hbd"))
    }

    @Test
    fun oneOfThemIsEnough() {
        assertEquals("abc", like(radio = "abc", named = ""))
        assertEquals("abc", like(radio = "", named = "abc"))
        assertEquals("", like(radio = "", named = ""))
    }
}
