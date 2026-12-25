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
package com.music.spotui.replay

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.navigation.compose.rememberNavController
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.runLeftoverComposeWork
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Unit tests have no string resources; every text is empty here. */
private class NoTexts(base: Context) : ContextWrapper(base) {
    @Suppress("DEPRECATION")
    private val texts = object : Resources(base.assets, base.resources.displayMetrics, base.resources.configuration) {
        override fun getText(id: Int): CharSequence = ""
        override fun getQuantityText(id: Int, quantity: Int): CharSequence = ""
    }

    override fun getResources(): Resources = texts
}

/** The year story that Wrapped opens on a phone that heard nothing in that year. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EmptyYearTest {
    /** The page stayed without the bars of the app, as if the story covered it. */
    @Test
    fun aYearWithoutListeningShowsThePageWithItsBars() {
        runLeftoverComposeWork()
        // Tests that ran before in this process may have counted songs.
        ListeningStats.init(RuntimeEnvironment.getApplication())
        ListeningStats.importAll(emptyList())
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val immersive = ArrayList<Boolean>()
        controller.get().setContentView(
            ComposeView(NoTexts(controller.get())).apply {
                setContent { ReplayRoute(rememberNavController(), onImmersive = { immersive += it }, openYear = 2001) }
            },
        )
        val until = System.nanoTime() + 5_000_000_000L
        while (immersive.lastOrNull() != false && System.nanoTime() < until) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        }
        assertEquals(false, immersive.lastOrNull())
        controller.pause().stop().destroy()
    }
}
