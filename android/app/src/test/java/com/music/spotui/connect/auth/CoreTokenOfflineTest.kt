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
package com.music.spotui.connect.auth

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.modes.AppModes
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** While a song plays, Connect asks for its token with every update, also on a phone without a connection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CoreTokenOfflineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val defaultToken = SpotifyTokenProvider.tokenSource
    private var requests = 0

    @Before
    fun setUp() {
        SpotifyTokenProvider.tokenSource = { _, _ ->
            requests++
            Result.failure(IOException("no answer in this test"))
        }
        // The modes stay for the whole test process. Read before there is an account, they do not count as chosen.
        AppModes.ensure(context)
        SpotifySession.changeSession(context, "invented-session", "")
    }

    @After
    fun tearDown() {
        SpotifySession.changeSession(context, "", "")
        SpotifyTokenProvider.tokenSource = defaultToken
    }

    @Test
    fun aTokenIsRequestedOnlyWithANetwork() {
        val tokens = CoreSpotifyTokenProvider(context)
        val wifi = connectivity.activeNetworkInfo

        shadowOf(connectivity).setActiveNetworkInfo(null)
        tokens.currentToken()
        assertEquals(0, requests)

        shadowOf(connectivity).setActiveNetworkInfo(wifi)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, ShadowNetworkCapabilities.newInstance())
        tokens.currentToken()
        assertEquals(1, requests)
    }
}
