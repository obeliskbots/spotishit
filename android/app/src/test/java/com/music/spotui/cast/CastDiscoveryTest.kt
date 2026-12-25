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
package com.music.spotui.cast

import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Looper
import java.net.InetAddress
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNsdManager

/** Checks the search for speakers when the system does not answer about one of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [CastDiscoveryTest.Network::class])
class CastDiscoveryTest {

    /** A network whose answers the test gives. */
    @Implements(NsdManager::class)
    class Network : ShadowNsdManager() {
        @Implementation
        fun discoverServices(type: String, protocol: Int, listener: NsdManager.DiscoveryListener) {
            search = listener
        }

        @Implementation
        fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) = Unit

        @Implementation
        fun resolveService(info: NsdServiceInfo, listener: NsdManager.ResolveListener) {
            asked += info.serviceName
            if (info.serviceName == refused) listener.onResolveFailed(info, NsdManager.FAILURE_ALREADY_ACTIVE)
            if (info.serviceName.startsWith("off")) return
            info.host = InetAddress.getByName("192.168.1.31")
            info.port = 8009
            if (info.serviceName != refused) listener.onServiceResolved(info)
        }

        @Implementation
        fun stopServiceResolution(listener: NsdManager.ResolveListener) {
            stopped++
        }
    }

    @Before
    fun search() {
        asked.clear()
        stopped = 0
        refused = null
        CastDiscovery.start(RuntimeEnvironment.getApplication())
        pass(0)
    }

    @After
    fun end() {
        CastDiscovery.stop()
        pass(60_000)
        for (device in CastDiscovery.devices.value) search.onServiceLost(service(device.name))
        pass(0)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun service(name: String) = NsdServiceInfo().apply { serviceName = name }

    @Test
    fun aSpeakerThatIsSwitchedOffDoesNotHideTheOthers() {
        search.onServiceFound(service("off-1"))
        search.onServiceFound(service("kitchen"))
        pass(6_000)
        assertEquals(listOf("off-1", "kitchen"), asked)
        assertEquals(listOf("kitchen"), CastDiscovery.devices.value.map { it.name })
        assertEquals(1, stopped)
    }

    @Test
    fun nothingIsAskedAfterTheSheetCloses() {
        refused = "busy"
        search.onServiceFound(service("busy"))
        pass(1_000)
        CastDiscovery.stop()
        pass(0)
        val before = asked.size
        assertTrue("it was not asked again while the sheet was open", before > 1)
        pass(60_000)
        assertEquals(before, asked.size)
    }

    companion object {
        lateinit var search: NsdManager.DiscoveryListener
        val asked = ArrayList<String>()
        var stopped = 0
        var refused: String? = null
    }
}
