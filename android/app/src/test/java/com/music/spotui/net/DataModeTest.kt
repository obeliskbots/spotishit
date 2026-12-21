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
package com.music.spotui.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataModeTest {
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun theDataSaverSuggestionComesAtMostTwiceThreeWeeksApart() {
        val now = 100 * day
        assertTrue(DataMode.suggestionDue(0L, 0, now))
        assertFalse(DataMode.suggestionDue(now - 2 * day, 1, now))
        assertTrue(DataMode.suggestionDue(now - 21 * day, 1, now))
        assertFalse(DataMode.suggestionDue(now - 60 * day, 2, now))
    }

    @Test
    fun localAddressesStayReachableOffline() {
        for (host in listOf("localhost", "printer.local", "::1", "[fe80::1]", "fd12:3456::1", "127.0.0.1", "10.0.0.4",
            "192.168.1.20", "172.16.0.1", "172.31.255.255", "169.254.3.3")) {
            assertTrue(host, SharedHttp.localHost(host))
        }
        for (host in listOf("example.com", "8.8.8.8", "172.32.0.1", "192.169.0.1", "fd.example.com", "10.0.0", "300.1.1.1")) {
            assertFalse(host, SharedHttp.localHost(host))
        }
    }
}
