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

package com.music.spotui.ui.screens

import android.app.Application
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.ShownPage
import com.music.spotui.ui.open
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** The Spotify sign-in after something went wrong: with the stored session, or with the renderer of its web page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SignInPageTest {
    private val asked = ArrayList<String>()

    @Before
    fun showApp() {
        // The turning circle over the page asks for one frame after the other.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        visible(true)
    }

    @After
    fun hideApp() {
        visible(false)
        CookieManager.getInstance().removeAllCookies(null)
    }

    private fun visible(on: Boolean) = SpicyPerformance::class.java.getDeclaredField("visible").apply { isAccessible = true }.setBoolean(null, on)

    private fun session(cookie: String) = CookieManager.getInstance().setCookie("https://open.spotify.com", "sp_dc=$cookie")

    private fun views(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun page(): WebView = WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<WebView>().first()

    /** Time for some looks at the cookies, which are 250 ms apart by the clock of the computer. */
    private fun ShownPage.looks() = repeat(35) {
        Thread.sleep(20)
        pass(20)
    }

    private fun lose(web: WebView) = checkNotNull(shadowOf(web).webViewClient).onRenderProcessGone(web, object : RenderProcessGoneDetail() {
        override fun didCrash() = false
        override fun rendererPriorityAtExit() = 0
    })

    @Test
    fun refusedSessionIsNotReadAgainByItself() = PhoneWindow(411, 891).open({
        SpotifySignInFlow(onSession = { dc, _, progress ->
            asked += dc
            progress.setStatus("Login failed: no connection")
            progress.setError(true)
            progress.release()
        })
    }) {
        session("first")
        assertTrue(until { asked.isNotEmpty() })
        looks()
        assertEquals(listOf("first"), asked)
        assertTrue(shows("Login failed: no connection", "Back to sign-in"))

        // The methods stay on screen, although the page's cookies still hold the refused session.
        press("Back to sign-in")
        looks()
        assertEquals(listOf("first"), asked)
        assertTrue(shows("Continue with email & password"))

        // A new session is read, and so is the same one after Spotify's page has accepted it.
        press("Continue with email & password")
        session("second")
        assertTrue(until { asked.size > 1 })
        press("Back to sign-in")
        press("Continue with email & password")
        looks()
        assertEquals(listOf("first", "second"), asked)
        val web = page()
        checkNotNull(shadowOf(web).webViewClient).onPageStarted(web, "https://open.spotify.com/", null)
        looks()
        assertEquals(listOf("first", "second", "second"), asked)
    }

    /** Android may end the renderer of the web page to get memory back. The next method opens in a new page. */
    @Test
    fun methodChosenAfterTheRendererEndedIsCoveredWhileItOpens() = PhoneWindow(411, 891).open({
        SpotifySignInFlow(onSession = { _, _, _ -> }, onClose = {})
    }) {
        press("Continue with email & password")
        lose(page())
        settle()
        press("Choose another sign-in method")
        press("Email me a sign-in code")
        settle()
        assertTrue(texts().toString(), texts().containsAll(listOf("Opening Spotify email sign-in…", "Cancel")))
        // The methods have left with everything on them.
        assertFalse("Close" in descriptions())
        assertFalse("Connect Spotify" in texts())

        // The same once more, by the way Back takes to the methods.
        lose(page())
        settle()
        press("← Methods")
        assertTrue(shows("Connect Spotify"))
        press("Continue with email & password")
        settle()
        assertTrue(texts().toString(), texts().containsAll(listOf("Opening Email & Password sign-in…", "Cancel")))
        assertFalse("Close" in descriptions())
        assertFalse("Connect Spotify" in texts())
    }
}
