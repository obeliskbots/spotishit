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
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.music.spotui.BuildConfig
import com.music.spotui.auto.CarDevice
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers

/** What the active network is, kept until Android reports a change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MeteredNetworkTest {
    private val context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    @Before
    @After
    fun forget() {
        ReflectionHelpers.setField(MeteredNetwork, "watching", false)
        ReflectionHelpers.callInstanceMethod<Unit>(MeteredNetwork, "changed")
    }

    @After
    fun backToThePhoneBuild() {
        CarDevice.carBuild = BuildConfig.IS_CAR
    }

    private fun network(transport: Int): NetworkCapabilities {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(transport)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        return capabilities
    }

    @Test
    fun theKindOfNetworkIsKeptUntilItChanges() {
        network(NetworkCapabilities.TRANSPORT_WIFI)
        assertFalse(MeteredNetwork.isMobile(context))

        val mobile = network(NetworkCapabilities.TRANSPORT_CELLULAR)
        assertFalse("the system is not asked again without a change", MeteredNetwork.isMobile(context))

        val network = checkNotNull(manager.activeNetwork)
        shadowOf(manager).networkCallbacks.forEach { it.onCapabilitiesChanged(network, mobile) }
        assertTrue(MeteredNetwork.isMobile(context))

        // Android reports no active network to an app whose use of it is held back.
        shadowOf(manager).setNetworkCapabilities(network, null)
        shadowOf(manager).networkCallbacks.forEach { it.onBlockedStatusChanged(network, true) }
        assertFalse(MeteredNetwork.isMobile(context))
    }

    /** Some cars call the mobile connection they have built in an Ethernet network without limits. */
    @Test
    fun aCarWithoutWifiIsOnMobileData() {
        CarDevice.carBuild = true
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, true)
        network(NetworkCapabilities.TRANSPORT_ETHERNET)
        assertTrue(MeteredNetwork.isMobile(context))
        assertTrue(MeteredNetwork.isMetered(context))
        assertTrue(MeteredNetwork.isBuiltIn(context))

        forget()
        network(NetworkCapabilities.TRANSPORT_WIFI)
        assertFalse(MeteredNetwork.isMobile(context))
        assertFalse(MeteredNetwork.isBuiltIn(context))
    }

    @Test
    fun withoutANetworkItIsNotAMobileOne() {
        shadowOf(manager).setDefaultNetworkActive(false)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
        assertFalse(MeteredNetwork.isMobile(context))
    }
}
