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

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetworkCapabilities

/** A VPN that outlives its network counts as offline, unless something answers over it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ActiveNetworkTest {
    private val manager = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
    private val requests = AtomicInteger()
    private val waiting = CountDownLatch(1)
    private val send = ActiveNetwork.reaches

    @Before
    fun startOnWifi() {
        network(NetworkCapabilities.TRANSPORT_WIFI)
        ActiveNetwork.capabilities(manager)
    }

    @After
    fun restore() {
        waiting.countDown()
        ActiveNetwork.reaches = send
        startOnWifi()
    }

    private fun network(vararg transports: Int) {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        transports.forEach { shadowOf(capabilities).addTransportType(it) }
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }

    /** Waits for the result of the request, which its thread hands to the main thread. */
    private fun untilOffline(expected: Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            ShadowLooper.idleMainLooper()
            if ((ActiveNetwork.capabilities(manager) == null) == expected) return
            Thread.sleep(5)
        } while (System.nanoTime() < end)
        assertEquals(expected, ActiveNetwork.capabilities(manager) == null)
    }

    @Test
    fun aCarriedVpnIsOnlineWithoutARequest() {
        ActiveNetwork.reaches = { requests.incrementAndGet(); false }
        network(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_VPN)
        assertNotNull(ActiveNetwork.capabilities(manager))
        assertEquals(0, requests.get())
    }

    @Test
    fun aVpnAloneThatStaysSilentIsOffline() {
        ActiveNetwork.reaches = { waiting.await(5, TimeUnit.SECONDS); false }
        network(NetworkCapabilities.TRANSPORT_VPN)
        assertNotNull(ActiveNetwork.capabilities(manager))
        ShadowLooper.idleMainLooper(2_100, TimeUnit.MILLISECONDS)
        assertNull(ActiveNetwork.capabilities(manager))

        network(NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_VPN)
        assertNotNull(ActiveNetwork.capabilities(manager))
    }

    @Test
    fun aVpnAloneThatAnswersIsOnlineEvenWhenTheAnswerIsLate() {
        ActiveNetwork.reaches = { waiting.await(5, TimeUnit.SECONDS); true }
        network(NetworkCapabilities.TRANSPORT_VPN)
        ActiveNetwork.capabilities(manager)
        ShadowLooper.idleMainLooper(2_100, TimeUnit.MILLISECONDS)
        assertNull(ActiveNetwork.capabilities(manager))

        waiting.countDown()
        untilOffline(false)
    }

    @Test
    fun aSilentVpnIsAskedAgainOnlyAfterAWhile() {
        ActiveNetwork.reaches = { requests.incrementAndGet(); false }
        network(NetworkCapabilities.TRANSPORT_VPN)
        untilOffline(true)
        repeat(5) { ActiveNetwork.capabilities(manager) }
        assertEquals(1, requests.get())

        ActiveNetwork.reaches = { requests.incrementAndGet(); true }
        ShadowLooper.idleMainLooper(15_100, TimeUnit.MILLISECONDS)
        assertNull(ActiveNetwork.capabilities(manager))
        untilOffline(false)
        assertEquals(2, requests.get())
    }
}
