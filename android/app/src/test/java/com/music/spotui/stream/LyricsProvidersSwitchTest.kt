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
package com.music.spotui.stream

import android.app.Application
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The public lyrics sources ask again after one of them was switched, instead of repeating what they remember. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsProvidersSwitchTest {
    private val previous = LyricsProviders.http
    private val asked: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val track = "Prov1dersProv1dersPr0v"

    @Before fun setUp() {
        val instance = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(instance, app)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, instance)
        LyricsProviders.http = LyricsProviders.Http { url -> asked += url; null }
        @Suppress("UNCHECKED_CAST")
        val identity = LyricsProviders::class.java.getDeclaredField("IDENTITY").apply { isAccessible = true }.get(null) as MutableMap<String, Array<String?>>
        identity[track] = arrayOf("USUG11904206", "200000")
    }

    @After fun tearDown() { LyricsProviders.http = previous }

    /** Looks [track] up until every source answered and returns whether KuGou was among them. */
    private fun asksKuGou(): Boolean {
        asked.clear()
        LyricsProviders.fetch(track, "Song", "Artist", "Album", 200_000L)
        val end = System.currentTimeMillis() + 10_000
        while (LyricsProviders.asking(track)) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(5)
        }
        return asked.any { "kugou" in it }
    }

    @Test fun aSwitchForgetsWhatTheSourcesAnswered() {
        val kuGou = LyricsMoreSources.IDS.indexOf(LyricsMoreSources.KUGOU)
        assertTrue(asksKuGou())
        assertFalse("a remembered answer asks nobody", asksKuGou())
        LyricsMoreSources.setOn(app, kuGou, false)
        assertFalse(asksKuGou())
        assertTrue("the others were asked anew", asked.isNotEmpty())
        LyricsMoreSources.setOn(app, kuGou, true)
        assertTrue(asksKuGou())
    }
}
