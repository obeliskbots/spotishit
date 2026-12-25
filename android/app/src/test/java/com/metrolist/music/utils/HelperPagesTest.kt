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
package com.metrolist.music.utils

import android.app.Application
import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import com.metrolist.music.utils.cipher.CipherDeobfuscator
import com.metrolist.music.utils.cipher.CipherException
import com.metrolist.music.utils.cipher.CipherWebView
import com.metrolist.music.utils.potoken.PoTokenException
import com.metrolist.music.utils.potoken.PoTokenWebView
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Checks the hidden pages of the YouTube source. They stay open between songs and share their
 * renderer with every other page of the app, which may end it at any time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HelperPagesTest {

    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob())

    @After
    fun tearDown() {
        scope.cancel()
        openPage().set(CipherDeobfuscator, null)
    }

    @Test
    fun aCipherPageThatLosesItsRendererWhileItOpensFailsItsCreator() {
        val (page, opened) = cipherPage()

        assertTrue(loseRenderer(page))

        assertTrue(result(opened).exceptionOrNull() is CipherException)
    }

    @Test
    fun aCipherPageThatLosesItsRendererFailsTheWaitingAndTheNextCaller() {
        val (page, opened) = cipherPage()
        page.onDiscoveryDone("sig", "n", "")
        page.onPlayerJsLoaded()
        assertEquals(page, result(opened).getOrThrow())
        val waiting = scope.async(Dispatchers.Default) { page.transformN("AAA") }
        waitForScript(page, "AAA")

        assertTrue(loseRenderer(page))

        assertTrue(result(waiting).exceptionOrNull() is CipherException)
        assertTrue(result(scope.async(Dispatchers.Default) { page.transformN("BBB") }).exceptionOrNull() is CipherException)
    }

    @Test
    fun twoSongsPreparedAtOnceEachGetTheirOwnAnswer() {
        val (page, _) = cipherPage()
        page.onDiscoveryDone("sig", "n", "")
        page.onPlayerJsLoaded()
        openPage().set(CipherDeobfuscator, page)

        val first = scope.async(Dispatchers.Default) { CipherDeobfuscator.transformNParamInUrl("https://example.org/a?n=AAA") }
        waitForScript(page, "AAA")
        val second = scope.async(Dispatchers.Default) { CipherDeobfuscator.transformNParamInUrl("https://example.org/b?n=BBB") }
        repeat(20) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
        page.onNResult("aaa")
        waitForScript(page, "BBB")
        page.onNResult("bbb")

        assertEquals("https://example.org/a?n=aaa", result(first).getOrThrow())
        assertEquals("https://example.org/b?n=bbb", result(second).getOrThrow())
    }

    @Test
    fun aTokenPageThatLosesItsRendererFailsTheWaitingAndTheNextCaller() {
        lateinit var page: PoTokenWebView
        val opened = scope.async(Dispatchers.Unconfined) {
            suspendCancellableCoroutine<PoTokenWebView> { page = construct(app, it) }
        }
        page.onMinterCreated()
        assertEquals(page, result(opened).getOrThrow())
        val waiting = scope.async(Dispatchers.Default) { page.generatePoToken("AAA") }
        waitForScript(page, "AAA")

        assertTrue(loseRenderer(page))

        assertTrue(result(waiting).exceptionOrNull() is PoTokenException)
        assertTrue(result(scope.async(Dispatchers.Default) { page.generatePoToken("BBB") }).exceptionOrNull() is PoTokenException)
    }

    private fun cipherPage(): Pair<CipherWebView, Deferred<CipherWebView>> {
        lateinit var page: CipherWebView
        val opened = scope.async(Dispatchers.Unconfined) {
            suspendCancellableCoroutine<CipherWebView> { page = construct(app, "", null, null, it) }
        }
        return page to opened
    }

    private inline fun <reified T> construct(context: Context, vararg rest: Any?): T =
        T::class.java.declaredConstructors
            .single { it.parameterTypes.lastOrNull() == CancellableContinuation::class.java }
            .apply { isAccessible = true }
            .newInstance(context, *rest) as T

    private fun openPage() =
        CipherDeobfuscator::class.java.getDeclaredField("cipherWebView").apply { isAccessible = true }

    private fun webView(page: Any): WebView =
        page.javaClass.getDeclaredField("webView").apply { isAccessible = true }.get(page) as WebView

    /** What Android calls when the renderer of [page] has ended; false makes Android end the app. */
    private fun loseRenderer(page: Any): Boolean {
        val view = webView(page)
        val client = checkNotNull(shadowOf(view).webViewClient) { "The page has no client, so the app ends with its renderer" }
        return client.onRenderProcessGone(view, Killed)
    }

    private fun waitForScript(page: Any, part: String) =
        waitUntil("the script for $part") { shadowOf(webView(page)).lastEvaluatedJavascript.orEmpty().contains(part) }

    private fun <T> result(job: Deferred<T>): Result<T> {
        waitUntil("an answer") { job.isCompleted }
        return runCatching { runBlocking { job.await() } }
    }

    private fun waitUntil(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000L
        while (!done()) {
            check(System.currentTimeMillis() < end) { "Waited too long for $what" }
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
    }

    /** A renderer the system ended to free memory. */
    private object Killed : RenderProcessGoneDetail() {
        override fun didCrash() = false
        override fun rendererPriorityAtExit() = WebView.RENDERER_PRIORITY_WAIVED
    }
}
