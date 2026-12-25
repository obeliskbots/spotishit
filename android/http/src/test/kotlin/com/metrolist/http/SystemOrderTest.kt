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

package com.metrolist.http

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

/** The order in which the system names the addresses of a server decides which kind is used. */
class SystemOrderTest {
    private val four = InetAddress.getByName("192.0.2.1")
    private val otherFour = InetAddress.getByName("192.0.2.2")
    private val six = InetAddress.getByName("2001:db8::1")

    @Test
    fun ipv4FirstMeansOnlyIpv4() {
        assertEquals(listOf(four, otherFour), SystemOrder.usable(listOf(four, otherFour, six)))
        assertEquals(listOf(four), SystemOrder.usable(listOf(four, six)))
    }

    @Test
    fun ipv6FirstKeepsEveryAddress() {
        assertEquals(listOf(six, four), SystemOrder.usable(listOf(six, four)))
        assertEquals(listOf(six), SystemOrder.usable(listOf(six)))
    }
}
