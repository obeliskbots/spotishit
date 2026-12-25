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

package com.music.spotui.ui

import android.app.Application
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.GivenWebResourceError
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.stream.SourceLanguageTables
import com.music.spotui.ui.screens.SpotifySignInFlow
import com.music.spotui.ui.tv.TvSignInScreen
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper

/** Checks what the sign-in pages show without a connection, and that Back leaves them at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SignInPageTest {

    private lateinit var activity: PageRendererGoneTest.PictureActivity

    @Test
    fun backLeavesAPageThatCouldNotLoad() = show({ SpotifySignInFlow(onSession = { _, _, _ -> }) }) {
        click("Continue with email & password")
        assertTrue(texts().toString(), texts().any { it.startsWith("\u2190") })
        openedBefore(page())
        fail(page())
        assertTrue(texts().any { it.startsWith("Spotify's login page could not load") })
        back()
        assertTheChoicesAreBack()
    }

    @Test
    fun backFromTheChosenPageDoesNotOpenAnotherPage() = show({ SpotifySignInFlow(onSession = { _, _, _ -> }) }) {
        click("Continue with email & password")
        assertTrue(texts().toString(), texts().any { it.startsWith("\u2190") })
        val page = page()
        openedBefore(page)
        checkNotNull(shadowOf(page).webViewClient).onPageFinished(page, "https://accounts.spotify.com/password")
        settle()
        back()
        assertTheChoicesAreBack()
    }

    /** Every retry opens the page of the chosen sign-in method, not the one the app loaded ahead. */
    @Test
    fun aRetryOpensTheChosenPage() = show({ SpotifySignInFlow(onSession = { _, _, _ -> }) }) {
        click("Continue with email & password")
        val chosen = checkNotNull(shadowOf(page()).lastLoadedUrl)
        assertTrue(chosen, "password" in chosen)
        page().loadUrl("about:blank")
        fail(page(), notFound())
        assertTrue(texts().toString(), texts().any { "(1/3)" in it })
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofSeconds(2))
        assertEquals(chosen, shadowOf(page()).lastLoadedUrl)

        fail(page())
        page().loadUrl("about:blank")
        click("Try Again")
        assertEquals(chosen, shadowOf(page()).lastLoadedUrl)
    }

    /** The page loaded ahead of the choice failed; its retry does not replace the page that was opened since. */
    @Test
    fun aRetryLeavesAPageThatWasOpenedSince() = show({ SpotifySignInFlow(onSession = { _, _, _ -> }) }) {
        fail(page(), notFound())
        click("Don't have an account? Sign up")
        val page = page()
        checkNotNull(shadowOf(page).webViewClient).onPageStarted(page, shadowOf(page).lastLoadedUrl, null)
        page.loadUrl("https://www.spotify.com/signup/next")
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofSeconds(8))
        assertEquals("https://www.spotify.com/signup/next", shadowOf(page).lastLoadedUrl)
    }

    @Test
    fun theRetryIsAnnouncedInTheListenersLanguage() = SourceLanguageTables.inLanguage(RuntimeEnvironment.getApplication(), "de") {
        show({ SpotifySignInFlow(onSession = { _, _, _ -> }) }) {
            fail(page(), notFound())
            click("Mit E-Mail und Passwort fortfahren")
            fail(page(), notFound())
            assertTrue(texts().toString(), "Die Anmeldeadresse von Spotify konnte nicht aufgelöst werden. Neuer Versuch… (1/3)" in texts())
        }
    }

    @Test
    fun theTvSaysThatThePageCouldNotLoadAndTriesAgain() {
        var left = 0
        show({ TvSignInScreen(onSignedIn = {}, onBack = { left++ }) }) {
            fail(page())
            assertTrue(texts().any { it.startsWith("Spotify's login page could not load") })
            val opened = checkNotNull(shadowOf(page()).lastLoadedUrl)
            page().loadUrl("about:blank")
            click("Try again")
            assertEquals(opened, shadowOf(page()).lastLoadedUrl)
            assertFalse(texts().any { it.startsWith("Spotify's login page could not load") })
            back()
            assertEquals(1, left)
        }
    }

    private fun show(content: @Composable () -> Unit, check: () -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(40))
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
        activity = controller.get()
        activity.setContentView(ComposeView(activity).apply { setContent(content) })
        settle()
        check()
        controller.pause().stop().destroy()
    }

    private fun settle() = repeat(5) { ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(200)) }

    private fun back() {
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
    }

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    /** Gives [page] another address from before the chosen one, as the page loaded ahead of the choice leaves. */
    private fun openedBefore(page: WebView) {
        shadowOf(page).pushEntryToHistory("https://accounts.spotify.com/login")
        shadowOf(page).pushEntryToHistory("https://accounts.spotify.com/password")
    }

    /** The way back out of a sign-in page is drawn as long as the choices are not shown. */
    private fun assertTheChoicesAreBack() =
        assertFalse("a sign-in page is still open: ${texts()}", texts().any { it.startsWith("\u2190") })

    private fun page(): WebView = views(activity.window.decorView).filterIsInstance<WebView>().single()

    private fun nodes(): List<SemanticsNode> = views(activity.window.decorView).filterIsInstance<RootForTest>()
        .flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }

    private fun SemanticsNode.texts() = config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text }

    private fun texts(): List<String> = nodes().flatMap { it.texts() }

    private fun click(text: String) {
        val node = nodes().first { it.config.contains(SemanticsActions.OnClick) && text in it.texts() }
        checkNotNull(node.config[SemanticsActions.OnClick].action).invoke()
        settle()
    }

    private fun fail(page: WebView, error: WebResourceError? = null) {
        checkNotNull(shadowOf(page).webViewClient).onReceivedError(page, MainPage, error)
        settle()
    }

    /** The error of an address that no name server knows. */
    private fun notFound(): WebResourceError = GivenWebResourceError(WebViewClient.ERROR_HOST_LOOKUP)

    private object MainPage : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse("https://accounts.spotify.com/login")
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }
}
