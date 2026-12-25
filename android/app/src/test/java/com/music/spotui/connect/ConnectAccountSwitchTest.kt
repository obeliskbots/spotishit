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

package com.music.spotui.connect

import android.app.Application
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.connect.auth.SpotifyToken
import com.music.spotui.connect.auth.SpotifyTokenProvider
import com.music.spotui.connect.net.ConnectHttpClient
import com.music.spotui.connect.net.HttpResponse
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Review M10: a Connect device list that was requested for one account and answered after
 * another account signed in is not returned, so the new account never sees the previous
 * account's devices.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConnectAccountSwitchTest {

    private class Storage : ConnectStorage {
        private var cachedToken: String? = "ct-token"
        private var refreshAt: Long = Long.MAX_VALUE
        override fun getOrCreateDeviceId(): String = "0123456789abcdef0123456789abcdef01234567"
        override fun getOrCreateObserverId(): String = "hobs_0123456789abcdef0123456789abcdef01234567"
        override fun isConnectEnabled(): Boolean = true
        override fun setConnectEnabled(enabled: Boolean) {}
        override fun getDeviceTypePreference(): String = "smartphone"
        override fun setDeviceTypePreference(raw: String) {}
        override fun loadToken(): Pair<String?, Long> = cachedToken to refreshAt
        override fun saveToken(token: String, refreshAtEpochMs: Long) {
            cachedToken = token
            refreshAt = refreshAtEpochMs
        }
        override fun getOrCreateClientDeviceId(): String = "0123456789abcdef0123456789abcdef"
    }

    private class Tokens : SpotifyTokenProvider {
        override fun currentToken(): SpotifyToken = SpotifyToken(accessToken = "bearer-a", clientToken = "ct-token")
        override fun refreshToken(rejectedAccessToken: String?): SpotifyToken? = null
        override fun markRejected(accessToken: String) {}
        override fun clearRejection() {}
    }

    private val clusterJson =
        """{"devices":{"speaker-a":{"device_id":"speaker-a","name":"Kitchen speaker","device_type":"SPEAKER","can_play":true}}}"""

    /** Lists the devices once; [duringRequest] runs while the device list request is answered. */
    private fun listDevices(duringRequest: (ConnectSessionCoordinator) -> Unit): List<ConnectDevice> {
        val storage = Storage()
        val clientTokenClient = ClientTokenClient(store = storage, transport = { _, _ -> 200 to "{}" })
        val executor = Executors.newSingleThreadScheduledExecutor()
        lateinit var coordinator: ConnectSessionCoordinator
        try {
            coordinator = ConnectSessionCoordinator(
                storage = storage,
                tokenProvider = Tokens(),
                clientTokenClient = clientTokenClient,
                manufacturer = "Test",
                model = "Device",
                httpClientFactory = { onRejected ->
                    ConnectHttpClient(
                        clientTokenClient = clientTokenClient,
                        onAuthRejected = onRejected,
                        transport = { method, url, _, _ ->
                            if (method == "PUT" && "/connect-state/v1/devices/" in url) {
                                duringRequest(coordinator)
                                HttpResponse(code = 200, body = clusterJson.toByteArray())
                            } else {
                                HttpResponse(code = 404, body = ByteArray(0))
                            }
                        },
                    )
                },
                executor = executor,
            )
            return coordinator.getRemoteDevices()
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun devicesOfTheSignedInAccountAreListed() {
        assertEquals(listOf("speaker-a"), listDevices {}.map { it.deviceId })
    }

    @Test
    fun devicesAnsweredAfterAnAccountChangeAreNotListed() {
        assertTrue(listDevices { it.forgetAccountState() }.isEmpty())
    }
}
