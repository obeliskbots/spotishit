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
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonSettingsStore
import com.music.spotui.stream.LyricsMoreSources
import com.music.spotui.stream.LyricsSwitches
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Switching a lyrics source on or off takes effect at once: for the song that is shown, for lyrics
 * kept in memory and for lyrics saved in an earlier session. No restart is needed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LyricsSwitchTest {

    /** Answers with KuGou's lyrics while KuGou is switched on, and with [others] otherwise. */
    private inner class Lyrics : LyricsSources() {
        @Volatile var connected = true
        @Volatile var others: JSONObject? = null
        @Volatile var extension: JSONObject? = null
        override fun online(context: Context) = connected
        override fun front() = true
        override fun clientKey(context: Context) = ""
        override fun imported(context: Context, spotifyId: String): JSONObject? = null
        override fun providers(spotifyId: String, title: String, artist: String, album: String, duration: Long): JSONObject? =
            if (LyricsMoreSources.isOn(app, kuGou)) lyrics("KuGou") else others
        override fun hasExtensions() = extension != null
        override fun extensions(spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>): JSONObject? = extension
        override fun spotify(context: Context, spotifyId: String): JSONObject? = null
        override fun lrclib(title: String, artist: String, album: String, duration: Long): JSONObject? = null
        override fun surfaces(context: Context, spotifyId: String, title: String, artist: String) = Unit
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val kuGou = (0 until LyricsMoreSources.count()).first { LyricsMoreSources.name(it) == "KuGou" }
    private val sources = Lyrics()

    @Before fun setUp() {
        val instance = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(instance, app)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, instance)
        SpicyData.sources = sources
    }

    @After fun tearDown() {
        SpicyData.sources = LyricsSources()
        orpheonSettings(null)
    }

    private fun orpheonSettings(store: OrpheonSettingsStore?) =
        OrpheonRuntime::class.java.getDeclaredField("settings").apply { isAccessible = true }.set(OrpheonRuntime, store)

    private fun lyrics(source: String, extension: String? = null) = JSONObject()
        .put("mode", "Line").put("source", source).put("provider", source)
        .put("lines", JSONArray().put(JSONObject().put("text", "Line of $source").put("start", 1_000).put("end", 3_000)))
        .apply { if (extension != null) put(LyricsSwitches.EXTENSION, extension) }

    /** The name of the source whose lyrics a request for [track] ends with, or null without lyrics. */
    private fun shown(track: String): String? {
        val answers = mutableListOf<JSONObject?>()
        SpicyData.request(app, track, "Song", "Artist", "Album", 200_000L) { data, _, _ -> answers += data }
        val end = System.currentTimeMillis() + 10_000
        while (answers.isEmpty()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(5)
        }
        return answers.last()?.optString("source")
    }

    @Test fun aSourceSwitchedOffIsLeftAtOnceAndUsedAgainWhenSwitchedOn() {
        val track = "Sw1tchSw1tchSw1tchSw11"
        assertEquals("KuGou", shown(track))
        val loaded = SpicyData.remembered(track)
        val before = SpicyData.retriedAt()

        sources.others = lyrics("LRCLIB")
        LyricsMoreSources.setOn(app, kuGou, false)
        assertTrue("the open lyrics view is told", SpicyData.retriedAt() != before && SpicyData.needsRefresh(loaded))
        assertEquals("LRCLIB", shown(track))

        sources.others = null
        LyricsMoreSources.setOn(app, kuGou, true)
        assertTrue(SpicyData.needsRefresh(SpicyData.remembered(track) ?: loaded))
    }

    @Test fun aSongWithoutLyricsIsLookedUpAgainWhenASourceIsSwitchedOn() {
        val track = "Sw1tchSw1tchSw1tchSw12"
        LyricsMoreSources.setOn(app, kuGou, false)
        assertNull(shown(track))
        LyricsMoreSources.setOn(app, kuGou, true)
        assertEquals("KuGou", shown(track))
    }

    @Test fun lyricsSavedEarlierFromASwitchedOffSourceAreReplaced() {
        val track = "Sw1tchSw1tchSw1tchSw13"
        assertEquals("KuGou", shown(track))
        // Another session: nothing is in memory, the file is there and the source is off.
        LyricsMoreSources.setOn(app, kuGou, false)
        SpicyData.trim()
        assertNull(shown(track))
        sources.connected = false
        assertEquals("nothing can replace them without a connection", "KuGou", shown(track))
    }

    @Test fun lyricsOfASwitchedOffExtensionAreReplaced() {
        val id = OrpheonRuntime.PROVIDER_PREFIX + "words"
        val store = OrpheonSettingsStore(app)
        orpheonSettings(store)
        LyricsMoreSources.setOn(app, kuGou, false)
        // The extension calls itself like a source that is switched off; its own switch decides.
        val answer = lyrics("KuGou", id)
        assertTrue(LyricsSwitches.allowed(answer))
        store.setEnabled("words", false)
        assertFalse(LyricsSwitches.allowed(answer))
        assertTrue("an extension that is not known is not off", LyricsSwitches.allowed(lyrics("Words", "com.example.words")))
        assertTrue(LyricsSwitches.allowed(lyrics("Spotify")))
    }
}
