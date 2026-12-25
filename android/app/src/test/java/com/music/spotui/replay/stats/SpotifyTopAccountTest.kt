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

package com.music.spotui.replay.stats

import android.app.Application
import android.content.Context
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Review M9: the stored Spotify ranking of Replay belongs to the account it was fetched for;
 * another account signed in on the same phone does not see it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpotifyTopAccountTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val defaultSource = SpotifyTokenProvider.tokenSource

    @Before
    fun setUp() {
        SpotifySession.replaceSession(context, "")
        HomeCache.clear(context)
        Spotify.accessToken = null
        // No token can be minted, so nothing is asked of the network.
        SpotifyTokenProvider.tokenSource = { _, _ -> Result.failure(IllegalStateException("offline")) }
    }

    @After
    fun tearDown() {
        SpotifyTokenProvider.tokenSource = defaultSource
        SpotifySession.replaceSession(context, "")
        HomeCache.clear(context)
        File(context.filesDir, "replay-spotify-top.json").delete()
    }

    @Test
    fun rankingOfOneAccountIsNotShownToAnother() = runBlocking {
        SpotifySession.replaceSession(context, "cookie-top-a")
        val keyA = HomeCache.accountCacheKey(context)
        val now = System.currentTimeMillis()
        File(context.filesDir, "replay-spotify-top.json").writeText(
            """{"tops":[{"range":"SHORT","artists":[{"id":"a1","name":"Artist A"}],"tracks":[],"fetchedAt":$now,"account":"$keyA"}]}""",
        )
        assertEquals(listOf("a1"), SpotifyTop.get(context, SpotifyTop.Range.SHORT)?.artists?.map { it.id })

        SpotifySession.replaceSession(context, "cookie-top-b")
        assertNull(SpotifyTop.get(context, SpotifyTop.Range.SHORT))

        SpotifySession.replaceSession(context, "cookie-top-a")
        assertEquals(listOf("a1"), SpotifyTop.get(context, SpotifyTop.Range.SHORT)?.artists?.map { it.id })
    }

    @Test
    fun rankingOnScreenIsHiddenAfterAnAccountChange() {
        SpotifySession.replaceSession(context, "cookie-top-a")
        val loadedFor = SpotifyTop.accountGeneration.value
        val top = SpotifyTop.Top(SpotifyTop.Range.SHORT, listOf(SpotifyTop.Artist("a1", "Artist A")), emptyList(), 1L)
        assertEquals(top, SpotifyTop.shown(top, loadedFor, SpotifyTop.accountGeneration.value, SpotifyTop.Range.SHORT))

        SpotifySession.replaceSession(context, "cookie-top-b")
        val now = SpotifyTop.accountGeneration.value
        assertNotEquals("an account change is published to the page", loadedFor, now)
        assertNull("the previous account's ranking is not shown", SpotifyTop.shown(top, loadedFor, now, SpotifyTop.Range.SHORT))
        assertNull("nor one for another range", SpotifyTop.shown(top, now, now, SpotifyTop.Range.LONG))
    }
}
