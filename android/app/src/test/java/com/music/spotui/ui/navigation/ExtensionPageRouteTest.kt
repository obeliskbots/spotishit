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
package com.music.spotui.ui.navigation

import android.app.Application
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** An extension page opened from outside the store has the store beneath it, so Back reaches the store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExtensionPageRouteTest {

    private fun controller(): NavHostController {
        val nav = NavHostController(RuntimeEnvironment.getApplication())
        nav.navigatorProvider.addNavigator(ComposeNavigator())
        nav.graph = nav.createGraph(startDestination = "home") {
            composable("home") {}
            composable(
                EXTENSION_STORE_PATTERN,
                arguments = listOf(navArgument("filter") { type = NavType.StringType; defaultValue = "" }),
            ) {}
            composable("${Routes.Extensions.route}/{extensionId}") {}
        }
        return nav
    }

    /** The routes met by pressing Back from the current screen until the start screen. */
    private fun NavHostController.routesBack(): List<String?> {
        val seen = mutableListOf(currentDestination?.route)
        while (previousBackStackEntry != null && popBackStack()) seen += currentDestination?.route
        return seen
    }

    @Test
    fun aPageOpenedFromHomeHasTheStoreBeneathIt() {
        val nav = controller()
        nav.openExtensionPage("ak1ra")
        assertEquals("ak1ra", nav.currentBackStackEntry?.arguments?.getString("extensionId"))
        assertEquals(listOf("extensions/{extensionId}", EXTENSION_STORE_PATTERN, "home"), nav.routesBack())
    }

    @Test
    fun aPageOpenedFromTheStoreAddsOnlyThePage() {
        val nav = controller()
        nav.navigate(Routes.Extensions.route)
        nav.openExtensionPage("cyan")
        assertEquals(listOf("extensions/{extensionId}", EXTENSION_STORE_PATTERN, "home"), nav.routesBack())
    }

    @Test
    fun forwardedRoutesAreRecognisedOnlyWhenTheyNameAPage() {
        assertEquals("ak1ra", extensionPageId(extensionDetailRoute("ak1ra")))
        assertEquals("com.example/plugin", extensionPageId(extensionDetailRoute("com.example/plugin")))
        assertNull(extensionPageId(Routes.Extensions.route))
        assertNull(extensionPageId("${Routes.Extensions.route}?filter=lossless"))
        assertNull(extensionPageId(extensionDebugRoute("ak1ra")))
        assertNull(extensionPageId(extensionApproveRoute("ak1ra")))
    }
}
