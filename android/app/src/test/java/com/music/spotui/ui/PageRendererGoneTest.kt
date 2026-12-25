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
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import com.music.spotui.extensions.ExtensionSignInActivity
import com.music.spotui.orpheon.OrpheonPageActivity
import com.music.spotui.orpheon.OrpheonPages
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.runLeftoverComposeWork
import com.music.spotui.ui.screens.SpotifySignInFlow
import com.music.spotui.ui.tv.TvSignInScreen
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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

/**
 * Checks that every page shown in the app handles the end of its renderer, for example when
 * memory is low. Android ends the whole app when a page does not.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PageRendererGoneTest {

    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun anExtensionSignInCloses() {
        val intent = Intent(app, ExtensionSignInActivity::class.java)
            .putExtra(ExtensionSignInActivity.EXTRA_EXTENSION_ID, "test.page")
            .putExtra(ExtensionSignInActivity.EXTRA_SIGN_IN_URL, "https://example.org/login")
        val controller = Robolectric.buildActivity(ExtensionSignInActivity::class.java, intent).setup()

        assertTrue(loseRenderer(page(controller.get().window.decorView)))

        assertTrue(controller.get().isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun anExtensionPageCloses() {
        val id = "test.page"
        val folder = File(app.filesDir, "orpheon/$id").apply { mkdirs() }
        File(folder, "main.js").writeText("myspoti.provide('page', function () { return null; });")
        File(folder, "manifest.json").writeText(
            """{"id":"$id","name":"Page","version":"1.0.0","main":"main.js","actions":[{"name":"webview.page"}]}""",
        )
        PluginHost(app).use { host ->
            OrpheonRuntime.initialize(app, host)
            val intent = Intent(app, OrpheonPageActivity::class.java).putExtra(OrpheonPages.EXTRA_ID, id)
            val controller = Robolectric.buildActivity(OrpheonPageActivity::class.java, intent).setup()
            assertFalse(controller.get().isFinishing)

            assertTrue(loseRenderer(page(controller.get().window.decorView)))

            assertTrue(controller.get().isFinishing)
            controller.pause().stop().destroy()
            OrpheonRuntime.remove(id)
            OrpheonRuntime.resetForTest()
        }
    }

    @Test
    fun theTvSignInGoesBack() {
        var back = 0
        show({ TvSignInScreen(onSignedIn = {}, onBack = { back++ }) }) { root ->
            assertTrue(loseRenderer(page(root)))
            assertEquals(1, back)
        }
    }

    @Test
    fun theSpotifySignInOpensTheNextChoiceInANewPage() {
        show({ SpotifySignInFlow(onSession = { _, _, _ -> }) }) { root ->
            val first = page(root)

            assertTrue(loseRenderer(first))
            assertTrue(shadowOf(first).wasDestroyCalled())
            click(root, "Continue with email & password")
            settle()

            val second = page(root)
            assertNotSame(first, second)
            assertTrue(shadowOf(second).lastLoadedUrl.orEmpty().startsWith("https://accounts.spotify.com/"))
        }
    }

    private fun show(content: @Composable () -> Unit, check: (View) -> Unit) {
        // Frames follow the test's clock, so that an endless animation does not run forever.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(40))
        runLeftoverComposeWork()
        val controller = Robolectric.buildActivity(PictureActivity::class.java).setup()
        controller.get().setContentView(ComposeView(controller.get()).apply { setContent(content) })
        settle()
        check(controller.get().window.decorView)
        controller.pause().stop().destroy()
    }

    private fun settle() = repeat(5) { ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(200)) }

    private fun views(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())

    private fun page(root: View): WebView = views(root).filterIsInstance<WebView>().single()

    private fun click(root: View, text: String) {
        val nodes = views(root).filterIsInstance<RootForTest>().flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }
        val node = nodes.first { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == text }
        }
        checkNotNull(node.config[SemanticsActions.OnClick].action).invoke()
    }

    /** What Android calls when the renderer of [page] has ended; false makes Android end the app. */
    private fun loseRenderer(page: WebView): Boolean =
        checkNotNull(shadowOf(page).webViewClient)
            .onRenderProcessGone(page, Killed)

    /** Gives every picture of the app as one pixel and texts as nothing: unit tests run without the app's resources. */
    class PictureActivity : ComponentActivity() {
        private val pictures by lazy {
            @Suppress("DEPRECATION")
            object : Resources(super.getResources().assets, super.getResources().displayMetrics, super.getResources().configuration) {
                override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                    if (id ushr 24 == APP_PACKAGE) outValue.string = "picture.png" else super.getValue(id, outValue, resolveRefs)
                }

                override fun getText(id: Int): CharSequence = if (id ushr 24 == APP_PACKAGE) "" else super.getText(id)

                override fun getDrawable(id: Int, theme: Theme?): Drawable =
                    if (id ushr 24 == APP_PACKAGE) {
                        BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
                    } else {
                        super.getDrawable(id, theme)
                    }
            }
        }

        override fun getResources(): Resources = pictures
    }

    /** A renderer the system ended to free memory. */
    private object Killed : RenderProcessGoneDetail() {
        override fun didCrash() = false
        override fun rendererPriorityAtExit() = WebView.RENDERER_PRIORITY_WAIVED
    }

    private companion object {
        /** The first byte of the ids of the app's own resources. */
        const val APP_PACKAGE = 0x7f
    }
}
