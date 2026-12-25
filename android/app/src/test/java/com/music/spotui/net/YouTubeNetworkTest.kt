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

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which networks reach YouTube over IPv4 only, and which names that concerns. */
class YouTubeNetworkTest {
    private var stored: String? = null
    private var now = 1_000_000_000L
    private fun families() = AddressFamilies({ stored }, { stored = it }, { now })
    private val halfAnHour = 30L * 60_000L

    @Test
    fun aNetworkWhereIpv4HelpsIsRemembered() {
        val families = families()
        assertFalse(families.usesIpv4("home"))
        assertTrue(families.begin("home", refused = true))
        assertTrue("the second try goes over IPv4", families.usesIpv4("home"))
        assertFalse("one try at a time", families.begin("home", refused = true))
        assertTrue(families.end("home", helped = true))
        assertTrue(families.usesIpv4("home"))
        assertFalse(families.usesIpv4("work"))
        assertTrue("after a restart too", families().usesIpv4("home"))
    }

    @Test
    fun aNetworkWhereItDoesNotHelpIsLeftAloneForAWhile() {
        val families = families()
        assertTrue(families.begin("home", refused = true))
        assertFalse(families.end("home", helped = false))
        assertFalse(families.usesIpv4("home"))
        assertFalse(families.begin("home", refused = true))
        now += halfAnHour
        assertTrue(families.begin("home", refused = true))
    }

    @Test
    fun onlyARefusalIsAReason() {
        assertFalse(families().begin("home", refused = false))
    }

    @Test
    fun aNetworkOnIpv4ThatFailsGoesBackToBoth() {
        stored = "home\nwork"
        val families = families()
        assertTrue("its IPv4 may be gone", families.begin("home", refused = false))
        assertFalse(families.usesIpv4("home"))
        assertFalse(families.end("home", helped = true))
        assertFalse(families.usesIpv4("home"))
        assertEquals("work", stored)
        assertFalse("not at once back again", families.begin("home", refused = true))
    }

    @Test
    fun theLastNetworksAreKept() {
        val families = families()
        for (i in 1..20) {
            families.begin("n$i", refused = true)
            families.end("n$i", helped = true)
        }
        assertEquals((5..20).map { "n$it" }, stored!!.lines())
    }

    @Test
    fun onlyYouTubesNamesAreConcerned() {
        for (host in listOf("rr1---sn-ab.googlevideo.com", "music.youtube.com", "youtubei.googleapis.com", "YouTube.com")) {
            assertTrue(host, YouTubeNetwork.isYouTube(host))
        }
        for (host in listOf("notyoutube.com", "www.googleapis.com", "api.spotify.com")) assertFalse(host, YouTubeNetwork.isYouTube(host))
    }

    @Test
    fun aNameWithoutIpv4KeepsItsAddresses() {
        val four = InetAddress.getByName("192.0.2.1")
        val six = InetAddress.getByName("2001:db8::1")
        assertEquals(listOf(four), YouTubeNetwork.ipv4Of(listOf(six, four)))
        assertEquals(listOf(six), YouTubeNetwork.ipv4Of(listOf(six)))
    }
}
