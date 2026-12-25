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

package com.music.spotui.webengine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteCookiesTest {

    @Test
    fun aCookieIsReplacedOnTheHostAndItsDomains() {
        assertEquals(
            listOf(
                "sp_dc=; Max-Age=0; Path=/; Secure",
                "sp_dc=; Max-Age=0; Path=/; Secure; Domain=open.spotify.com",
                "sp_dc=; Max-Age=0; Path=/; Secure; Domain=spotify.com",
                "sp_key=; Max-Age=0; Path=/; Secure",
                "sp_key=; Max-Age=0; Path=/; Secure; Domain=open.spotify.com",
                "sp_key=; Max-Age=0; Path=/; Secure; Domain=spotify.com",
            ),
            SiteCookies.expired("open.spotify.com", "sp_dc=a=b; sp_key=c"),
        )
        assertTrue(SiteCookies.expired("open.spotify.com", null).isEmpty())
    }
}
