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
package com.music.spotui.plugin.host.bundle

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.plugin.api.v1.HeaderEntry
import java.net.InetAddress
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** When extensions reach devices on the local network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34])
class LocalNetworkAccessTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun address(text: String): InetAddress = InetAddress.getByName(text)

    @Test
    fun localAddressesAreToldFromInternetAddresses() {
        for (local in listOf("127.0.0.1", "0.0.0.0", "10.1.2.3", "172.16.0.9", "172.31.255.1", "192.168.1.20", "169.254.3.4", "100.64.0.1", "100.127.9.9", "::1", "fe80::1", "fd12:3456::1")) {
            assertTrue(local, LocalNetworkAccess.isLocal(address(local)))
        }
        // 198.18.0.0/15 stands for ordinary websites on phones with a VPN app.
        for (other in listOf("8.8.8.8", "172.32.0.1", "192.169.0.1", "100.63.0.1", "100.128.0.1", "198.18.0.7", "2606:4700::1111")) {
            assertFalse(other, LocalNetworkAccess.isLocal(address(other)))
        }
    }

    @Test
    fun nothingIsRefusedUntilTheListenerChoosesSo() {
        assertEquals(LocalNetworkAccess.Mode.ON, LocalNetworkAccess.mode(context))
        assertFalse(LocalNetworkAccess.refuses(context, "192.168.1.20"))
        LocalNetworkAccess.setMode(context, LocalNetworkAccess.Mode.OFF)
        assertTrue(LocalNetworkAccess.refuses(context, "192.168.1.20"))
        assertTrue(LocalNetworkAccess.refuses(context, "nas.local"))
        assertFalse(LocalNetworkAccess.refuses(context, "8.8.8.8"))
    }

    @Test
    fun theVpnChoiceFollowsTheConnection() {
        LocalNetworkAccess.setMode(context, LocalNetworkAccess.Mode.VPN)
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        assertFalse(LocalNetworkAccess.allowed(context))
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        assertTrue(LocalNetworkAccess.allowed(context))
    }

    @Test
    fun aLookupGivesNoLocalAddressWhileTheyAreRefused() {
        val both = listOf(address("192.168.1.20"), address("8.8.8.8"))
        assertEquals(both, LocalNetworkAccess.filter("mixed.example", both, localAllowed = true))
        assertEquals(both.drop(1), LocalNetworkAccess.filter("mixed.example", both, localAllowed = false))
        assertThrows(UnknownHostException::class.java) { LocalNetworkAccess.filter("nas.example", both.take(1), localAllowed = false) }
    }

    /** A broker for an extension with one site, whose requests all succeed; "door" leads on to a local address. */
    private fun broker(added: List<String>, sent: MutableList<String>) = ExtensionNetBroker(
        extensionId = "ext.one",
        allowedSites = listOf("192.168.1.20", "198.18.0.7"),
        listenerSites = { added },
        refusesLocal = { LocalNetworkAccess.refuses(context, it) },
        transport = { _, url, _, _ ->
            sent += url
            if (url.endsWith("/door")) {
                ExtensionNetBroker.HopResponse(302, "Found", listOf(HeaderEntry("Location", "https://192.168.1.20/in")), null)
            } else {
                ExtensionNetBroker.HopResponse(200, "OK", emptyList(), null)
            }
        },
        onSiteDenied = { _, _, _ -> },
    )

    @Test
    fun aRequestToTheLocalNetworkIsSentOnlyWhileItIsAllowed() {
        val sent = mutableListOf<String>()
        val broker = broker(emptyList(), sent)
        assertEquals(200, broker.request("GET", "https://192.168.1.20/", mutableListOf(), null).statusCode)
        LocalNetworkAccess.setMode(context, LocalNetworkAccess.Mode.OFF)
        sent.clear()
        val answer = broker.request("GET", "https://192.168.1.20/", mutableListOf(), null)
        assertEquals(LocalNetworkAccess.REFUSED, answer.errorMessage)
        assertEquals(emptyList<String>(), sent)
        assertEquals("other hosts go on", 200, broker.request("GET", "https://198.18.0.7/", mutableListOf(), null).statusCode)
        assertEquals("a redirect is checked too", LocalNetworkAccess.REFUSED, broker.request("GET", "https://198.18.0.7/door", mutableListOf(), null).errorMessage)
        assertEquals(listOf("https://198.18.0.7/", "https://198.18.0.7/door"), sent)
    }

    @Test
    fun aServerTheListenerAddedStaysReachable() {
        LocalNetworkAccess.setMode(context, LocalNetworkAccess.Mode.OFF)
        val broker = broker(listOf("192.168.1.20"), mutableListOf())
        assertEquals(200, broker.request("PROPFIND", "https://192.168.1.20/dav/", mutableListOf(), null).statusCode)
        assertEquals(200, broker.request("GET", "https://198.18.0.7/door", mutableListOf(), null).statusCode)
    }
}
