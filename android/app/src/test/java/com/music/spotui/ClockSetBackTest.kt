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

package com.music.spotui

import android.app.Application
import com.music.spotui.accounts.SpotifyAccountPool
import com.music.spotui.connect.auth.ClientTokenClient
import com.music.spotui.connect.auth.ClientTokenStore
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.downloads.KeptList
import com.music.spotui.preview.PreviewClips
import com.music.spotui.stream.DirectDeviceVerdict
import com.music.spotui.ui.tv.TvBackdrops
import com.music.spotui.ui.tv.TvBackdropKey
import com.music.spotui.youtube.YouTubeTrackMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks that nothing waits for a date that was noted while the device's clock was years ahead,
 * after the clock was put right.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClockSetBackTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val ahead = now + 3 * 365 * DAY

    @Test
    fun aListKeptInDriveIsReadAgain() {
        fun list(checkedAt: Long) = KeptList(KeptDownloads.PLAYLIST, "id", "", "", 0L, lastSync = checkedAt)
        assertTrue(list(now - HOUR).checkedWithin(6 * HOUR, now))
        assertFalse(list(now - 7 * HOUR).checkedWithin(6 * HOUR, now))
        assertFalse(list(ahead).checkedWithin(6 * HOUR, now))
        assertFalse("the night reads every list", list(now).checkedWithin(0L, now))
    }

    @Test
    fun aSongThatHadNoUploadIsLookedForAgain() {
        assertTrue(YouTubeTrackMatch.isFresh(found = false, at = now - DAY, now = now))
        assertFalse(YouTubeTrackMatch.isFresh(found = false, at = ahead, now = now))
    }

    @Test
    fun aSongThatHadNoPreviewIsLookedForAgain() {
        assertTrue(PreviewClips.isFresh("", now - HOUR, now))
        assertFalse(PreviewClips.isFresh("", ahead, now))
    }

    @Test
    fun aPictureThatWasMissingOnTheTvIsLookedForAgain() {
        val prefs = app.getSharedPreferences("spotishit_tv_backdrops_v7", 0)
        prefs.edit().putString("pl:kept", "https://a/b\t${now - HOUR}").putString("pl:ahead", "https://a/b\t$ahead").commit()
        assertEquals("https://a/b", TvBackdrops.cached(app, TvBackdropKey.Playlist("kept")))
        assertNull(TvBackdrops.cached(app, TvBackdropKey.Playlist("ahead")))
    }

    @Test
    fun aRefusalOfTheDeviceIsCheckedAgain() {
        val until = DirectDeviceVerdict::class.java.getDeclaredField("cachedUntil").apply { isAccessible = true }
        val prefs = app.getSharedPreferences("spotishit_direct_device", 0)
        // The first look notes the build of the system, which clears what another build left.
        until.setLong(null, -1L)
        DirectDeviceVerdict.unavailable(app)
        fun refusedUntil(time: Long): Boolean {
            until.setLong(null, -1L)
            prefs.edit().putLong("unavailable_until", time).commit()
            return DirectDeviceVerdict.unavailable(app)
        }
        try {
            assertTrue(refusedUntil(now + HOUR))
            assertFalse(refusedUntil(ahead))
        } finally {
            until.setLong(null, -1L)
        }
    }

    @Test
    fun theClientTokenIsRenewed() {
        val store = object : ClientTokenStore {
            override fun loadToken() = "old" to ahead
            override fun saveToken(token: String, refreshAtEpochMs: Long) = Unit
            override fun getOrCreateClientDeviceId() = "device"
        }
        val client = ClientTokenClient(store, clockEpochMs = { now }) { _, _ ->
            200 to """{"granted_token":{"token":"new","refresh_after_seconds":1209600}}"""
        }
        assertEquals("new", client.getOrFetch())
        assertEquals("and kept from then on", "new", client.cached(requireFresh = true))
    }

    @Test
    fun aRestingAccountIsUsedAgain() {
        assertEquals(now + HOUR, SpotifyAccountPool.waitEnd(now + HOUR, now))
        assertEquals(0L, SpotifyAccountPool.waitEnd(now - HOUR, now))
        assertEquals(0L, SpotifyAccountPool.waitEnd(ahead, now))
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
    }
}
