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

package com.music.spotui.update

import android.app.Application
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.open
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * When a page loads its catalog again after the connection was away. Android holds the connection of a
 * closed app back and gives it back a moment after the app is opened; that is not a lost one.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class RefreshAfterReopeningTest {
    private var loads = 0

    private fun connection(offline: Boolean, lost: Boolean = false, returns: Int = 0) =
        NetworkNoticeStore.publish(NetworkBannerState(offline = offline, lost = lost, returns = returns))

    private fun page(use: ShownPage.() -> Unit) =
        PhoneWindow(360, 640).open({ RefreshCatalogOnConnectionChange { loads++ } }, use)

    @After
    fun reset() = NetworkNoticeStore.publish(NetworkBannerState())

    @Test
    fun aPageThatWasOpenBeforeKeepsWhatItShows() {
        connection(offline = false)
        page {
            connection(offline = true)
            settle()
            connection(offline = false)
            settle()
            assertEquals(0, loads)
        }
    }

    /** Its first load failed, since the connection was not back yet. */
    @Test
    fun aPageOpenedBeforeTheConnectionIsBackLoadsAgain() {
        connection(offline = true)
        page {
            assertEquals(0, loads)
            connection(offline = false)
            settle()
            assertEquals(1, loads)
            connection(offline = true)
            settle()
            connection(offline = false)
            settle()
            assertEquals("the page is an open one from now on", 1, loads)
        }
    }

    @Test
    fun aLostConnectionThatReturnsLoadsOnce() {
        connection(offline = true, lost = true)
        page {
            connection(offline = false, returns = 1)
            settle()
            assertEquals(1, loads)
        }
    }
}
