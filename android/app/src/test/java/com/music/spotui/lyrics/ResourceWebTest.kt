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

package com.music.spotui.lyrics

import android.app.Application
import android.os.Looper
import android.webkit.WebView
import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.function.LongSupplier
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

/** The code of the WebView goes back to the system a while after a page opened or closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class ResourceWebTest {
    private val releases = Semaphore(0)
    private lateinit var release: LongSupplier

    @Before
    fun openApp() {
        release = ResourceWeb.codeRelease
        SpicyPerformance.foreground(true)
        pass(11_000)
        ResourceWeb.codeRelease = LongSupplier { releases.release(); 0L }
    }

    @After
    fun leaveApp() {
        SpicyPerformance.foreground(false)
        ResourceWeb.codeRelease = release
    }

    @Test
    fun theCodeIsReleasedOnceAfterAPageOpenedAndOnceAfterItClosed() {
        val page = page()
        pass(9_000)
        assertFalse("the page still loads", released())
        pass(2_000)
        assertTrue(released())
        pass(120_000)
        assertFalse("an open page is left alone", released())

        ResourceWeb.released(page)
        pass(11_000)
        assertTrue(released())
        pass(120_000)
        assertFalse(released())
    }

    @Test
    fun pagesThatFollowEachOtherHaveOneRelease() {
        ResourceWeb.released(page())
        pass(5_000)
        val next = page()
        pass(9_000)
        assertFalse("the next page still loads", released())
        pass(2_000)
        assertTrue(released())
        assertFalse(released())
        ResourceWeb.released(next)
    }

    @Test
    fun aHiddenAppLeavesItToItsReturn() {
        val page = page()
        SpicyPerformance.foreground(false)
        pass(11_000)
        assertFalse("a hidden app reclaims its whole memory", released())
        SpicyPerformance.foreground(true)
        pass(11_000)
        assertTrue(released())
        ResourceWeb.released(page)
    }

    @Test
    fun nothingIsReleasedWithoutAPage() {
        SpicyPerformance.foreground(false)
        SpicyPerformance.foreground(true)
        pass(11_000)
        assertFalse(released())
    }

    private fun page() = WebView(RuntimeEnvironment.getApplication()).also(ResourceWeb::foreign)

    private fun pass(milliseconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))

    /** Whether the code was released since the last question. The release runs on a thread of its own. */
    private fun released() = releases.tryAcquire(300, TimeUnit.MILLISECONDS)
}
