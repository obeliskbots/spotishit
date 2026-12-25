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
package com.music.spotui.ui.onboarding

import android.app.Application
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import com.music.spotui.modes.AppModes
import com.music.spotui.ui.navigation.Routes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Where closing the sign-in leads: to the page that opened it, or to the choice of the listening modes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SignInClosedTest {
    private val context = RuntimeEnvironment.getApplication()

    @After
    fun resetModes() {
        AppModes.setModes(context, spotify = true, local = false, chosen = false)
    }

    private fun controller(start: String): NavHostController {
        val nav = NavHostController(context)
        nav.navigatorProvider.addNavigator(ComposeNavigator())
        nav.graph = nav.createGraph(startDestination = start) {
            listOf(Routes.Home, Routes.Login, Routes.Onboarding).forEach { page -> composable(page.route) {} }
        }
        return nav
    }

    @Test
    fun theSignInOpenedBySettingsLeadsBackThere() {
        AppModes.setModes(context, spotify = true, local = true, chosen = true)
        val nav = controller(Routes.Home.route)
        nav.navigate(Routes.Login.route)

        chooseModesAgain(nav)

        assertEquals(Routes.Home.route, nav.currentDestination?.route)
        assertFalse(AppModes.spotifyEnabled(context))
        assertTrue(AppModes.localEnabled(context))
    }

    @Test
    fun theSignInOfTheFirstStartLeadsToTheModes() {
        AppModes.setModes(context, spotify = true, local = true, chosen = true)
        val nav = controller(Routes.Login.route)

        chooseModesAgain(nav)

        assertEquals(Routes.Onboarding.route, nav.currentDestination?.route)
        assertTrue(AppModes.spotifyEnabled(context))
    }
}
