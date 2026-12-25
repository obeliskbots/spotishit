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
import android.os.Looper
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.SourceLanguageTables
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The rules of the lyrics lookups in [SpicyData]: one lookup per track at a time, every waiting
 * callback answered, Try again scoped to the requests made after it, an answer that left a
 * lyrics extension out marked as incomplete, and downloads and views in front that wait for a
 * lookup that may ask every extension. The sources are replaced by [Fake], so each test
 * decides what every source answers and where a lookup waits. Each test uses its own track.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpicyDataLookupTest {

    /** One answer given to a callback. */
    data class Answer(val data: JSONObject?, val status: String, val incomplete: Boolean)

    /**
     * A callback that records its answers in order, and optionally names them in [log]. With
     * [splitPreviews] the saved lyrics shown while a lookup runs are kept in [previews] instead.
     */
    class Recorder(private val log: MutableList<String>? = null, private val name: String = "", private val splitPreviews: Boolean = false) : SpicyData.Callback {
        val answers: MutableList<Answer> = Collections.synchronizedList(mutableListOf())
        val previews: MutableList<Answer> = Collections.synchronizedList(mutableListOf())
        override fun preview(data: JSONObject?, incomplete: Boolean) {
            if (splitPreviews) previews += Answer(data, "", incomplete) else done(data, "", true, incomplete)
        }
        override fun done(data: JSONObject?, status: String?, cached: Boolean) = done(data, status, cached, false)
        override fun done(data: JSONObject?, status: String?, cached: Boolean, incomplete: Boolean) {
            answers += Answer(data, status.orEmpty(), incomplete)
            log?.add("$name:${data?.optString("mode") ?: "none"}")
        }
    }

    /** Sources that answer from the fields below. The extension leaves itself out unless it may start or is running. */
    private open class Fake : LyricsSources() {
        @Volatile var inFront = false
        @Volatile var extensionRunning = false
        @Volatile var extensionLyrics: JSONObject? = null
        @Volatile var providerLyrics: JSONObject? = null
        val extensionStarts: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())
        val surfaced = AtomicInteger()
        @Volatile var selected: SongsModel? = null
        @Volatile var importedLyrics: JSONObject? = null
        @Volatile var importThread: Thread? = null
        override fun online(context: Context) = true
        override fun selectedSong(): SongsModel? = selected
        override fun imported(context: Context, spotifyId: String): JSONObject? { importThread = Thread.currentThread(); return importedLyrics }
        override fun front() = inFront
        override fun clientKey(context: Context) = ""
        override fun providers(spotifyId: String, title: String, artist: String, album: String, duration: Long): JSONObject? = providerLyrics
        override fun hasExtensions() = true
        override fun extensions(spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>): JSONObject? {
            extensionStarts += start
            if (!start && !extensionRunning) { omitted += "lyrics.extension"; return null }
            return extensionLyrics
        }
        override fun spotify(context: Context, spotifyId: String): JSONObject? = null
        override fun lrclib(title: String, artist: String, album: String, duration: Long): JSONObject? = null
        override fun surfaces(context: Context, spotifyId: String, title: String, artist: String) { surfaced.incrementAndGet() }
    }

    private val app: Application get() = RuntimeEnvironment.getApplication()

    @After fun realSources() { SpicyData.sources = LyricsSources() }

    private fun lines(): JSONArray = JSONArray()
        .put(JSONObject().put("text", "First line").put("start", 1_000).put("end", 3_000))
        .put(JSONObject().put("text", "Second line").put("start", 3_000).put("end", 5_000))

    private fun lineTimed(source: String = "Spotify") = JSONObject().put("mode", "Line").put("source", source).put("lines", lines())

    private fun wordTimed(source: String = "Extension"): JSONObject {
        val words = JSONArray().put(JSONObject().put("text", "First").put("start", 1_000).put("end", 1_500))
        val first = JSONObject().put("text", "First line").put("start", 1_000).put("end", 3_000).put("words", words)
        return JSONObject().put("mode", "Syllable").put("source", source).put("exactMatch", true).put("lines", JSONArray().put(first))
    }

    private fun request(track: String, callback: SpicyData.Callback) =
        SpicyData.request(app, track, "Song $track", "Artist", "Album", 200_000L, callback)

    /** Runs the main thread's queue until [done] holds, for up to 10 s. */
    private fun until(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > end) throw AssertionError("timed out")
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aSongWithoutLyricsIsNamedInTheChosenLanguage() {
        SpicyData.sources = Fake()
        val view = Recorder()
        SourceLanguageTables.inLanguage(app, "de") {
            request("track-german", view)
            until { view.answers.isNotEmpty() }
        }
        assertEquals("Für diesen Song gibt es noch keine Lyrics", view.answers.last().status)
    }

    /** The lyrics file a lookup wrote for [track]. */
    private fun saved(track: String): JSONObject? {
        val file = File(File(app.filesDir, "spicy-lyrics"), "$track.json")
        return if (file.isFile) JSONObject(file.readText()) else null
    }

    /**
     * The lyrics a lookup kept for [track], as written to its file. Used where a file is written a
     * second time: the platform's atomic file replaces it by a rename, which a Windows test host
     * refuses over an existing file, so there the file itself keeps its first content.
     */
    private fun stored(track: String): JSONObject? = SpicyData.remembered(track)

    @Test
    fun callbackThatMissedTheSavedCopyIsAnsweredWhenNothingChanged() {
        val lookup = LyricsLookup(LyricsLookup.Request(app, "", "t", "a", "", 0, 0, "", "preview-test"))
        val sawPreview = Recorder()
        val joinedLater = Recorder()
        lookup.waiters += sawPreview
        lookup.answered += sawPreview
        lookup.waiters += joinedLater

        assertEquals(listOf(joinedLater), lookup.toAnswer(false))
        assertEquals(listOf(sawPreview, joinedLater), lookup.toAnswer(true))
    }

    /** M9 at the join point: after Try again a request waits for a lookup queued after the running one. */
    @Test
    fun requestAfterTryAgainWaitsForTheLookupQueuedAfterTheRunningOne() {
        val request = LyricsLookup.Request(app, "1111111111111111111111", "t", "a", "", 0, 0, "", "join-test")
        val running = LyricsLookup.join(request, Recorder(), false, false)!!
        running.startedAt = SpicyData.stamp()
        assertNull("a second request joins", LyricsLookup.join(request, Recorder(), false, false))

        SpicyData.retry()
        val afterRetry = Recorder()
        assertNull("no second lookup is started", LyricsLookup.join(request, afterRetry, false, false))
        val queued = running.next
        assertNotNull(queued)
        assertTrue(afterRetry in queued!!.waiters)
        assertFalse(afterRetry in running.waiters)

        LyricsLookup.finish(running, true)
        val again = Recorder()
        assertNull("the queued lookup takes the running one's place", LyricsLookup.join(request, again, false, false))
        assertTrue(again in queued.waiters)
        LyricsLookup.finish(queued, true)
    }

    @Test
    fun lyricsLeftWithoutAnExtensionAreNotRefreshedWhileTheAppIsHidden() {
        val data = lineTimed()
            .put("providerVersion", SpicyCatalog.LOOKUP_VERSION)
            .put("lookupAt", System.currentTimeMillis())
            .put("lookupAfter", System.currentTimeMillis() + 3_600_000L)
            .put("pluginPending", true)

        // The app is not in front in this test, so the stored lyrics are kept as they are.
        assertFalse(SpicyPerformance.analyze())
        assertTrue(SpicyCatalog.quality(data) > 0)
        assertFalse(SpicyData.needsRefresh(data))
    }

    /**
     * H5 and N4: a hidden lookup leaves the only lyrics extension out, and a view opened in front
     * while its last source is still running does not take that lookup's answer. It waits for the
     * lookup queued after it, which asks the extension, so the view gets word timing. The hidden
     * request's own empty answer still says it is incomplete.
     */
    @Test
    fun viewInFrontWaitsForALookupThatAsksTheExtensionALookupLeftOut() {
        val track = "5555555555555555555555"
        val omittedStep = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = object : Fake() {
            override fun extensions(spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>): JSONObject? =
                super.extensions(spotifyId, title, artist, album, duration, start, omitted).also { omittedStep.countDown() }
            override fun spotify(context: Context, spotifyId: String): JSONObject? { if (!extensionStarts.contains(true)) release.await(5, TimeUnit.SECONDS); return null }
        }
        fake.extensionLyrics = wordTimed()
        SpicyData.sources = fake
        val widget = Recorder()
        request(track, widget)
        assertTrue(omittedStep.await(5, TimeUnit.SECONDS))
        fake.inFront = true
        val view = Recorder()
        request(track, view)
        release.countDown()
        until { widget.answers.isNotEmpty() && view.answers.isNotEmpty() }

        assertEquals(listOf(false, true), fake.extensionStarts.toList())
        assertNull(widget.answers.last().data)
        assertTrue("the hidden request is told the answer is incomplete", widget.answers.last().incomplete)
        assertEquals(1, view.answers.size)
        assertEquals("Syllable", view.answers.last().data?.optString("mode"))
        assertFalse(view.answers.last().incomplete)
    }

    /**
     * N4: the view opens in front with saved lyrics that a hidden lookup marked as found without
     * an extension, while that lookup is still running. The saved lyrics come as a preview; the
     * view's final answer comes from the lookup that asks the extension.
     */
    @Test
    fun savedLyricsShownWhileALookupRunsAreFollowedByTheExtensionsAnswer() {
        val track = "5656565656565656565656"
        val directory = File(app.filesDir, "spicy-lyrics").apply { mkdirs() }
        val old = System.currentTimeMillis() - 3_600_000L
        File(directory, "$track.json").writeText(lineTimed()
            .put("schema", 2).put("key", track).put("trackId", track)
            .put("providerVersion", SpicyCatalog.LOOKUP_VERSION)
            .put("lookupAt", old).put("lookupAfter", old + 60_000L).put("savedAt", old)
            .put("pluginPending", true).toString())
        val omittedStep = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = object : Fake() {
            override fun extensions(spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>): JSONObject? =
                super.extensions(spotifyId, title, artist, album, duration, start, omitted).also { omittedStep.countDown() }
            override fun lrclib(title: String, artist: String, album: String, duration: Long): JSONObject? { if (!extensionStarts.contains(true)) release.await(5, TimeUnit.SECONDS); return null }
            override fun spotify(context: Context, spotifyId: String): JSONObject? { if (!extensionStarts.contains(true)) release.await(5, TimeUnit.SECONDS); return null }
        }
        fake.extensionLyrics = wordTimed()
        SpicyData.sources = fake
        val widget = Recorder()
        request(track, widget)
        assertTrue(omittedStep.await(5, TimeUnit.SECONDS))
        fake.inFront = true
        val view = Recorder(splitPreviews = true)
        request(track, view)
        until { view.previews.isNotEmpty() }
        assertTrue("the preview is saved lyrics an extension was left out of", view.previews.last().incomplete)
        assertTrue("nothing final reaches the view before the extension was asked", view.answers.isEmpty())
        release.countDown()
        until { view.answers.isNotEmpty() }

        assertEquals(listOf(false, true), fake.extensionStarts.toList())
        assertEquals("Syllable", view.answers.last().data?.optString("mode"))
        assertFalse(view.answers.last().incomplete)
    }

    /**
     * M7: line timing saved after a hidden lookup left an extension out, and due again. A second
     * hidden lookup still reaches the extension step (the marker sets the word-timing threshold),
     * so the marker stays; the lookup in front then asks the extension and removes the marker.
     */
    @Test
    fun markerStaysUntilAnExtensionIsAskedOrWordTimingWins() {
        val track = "7777777777777777777777"
        val directory = File(app.filesDir, "spicy-lyrics").apply { mkdirs() }
        val old = System.currentTimeMillis() - 3_600_000L
        val stored = lineTimed()
            .put("schema", 2).put("key", track).put("trackId", track)
            .put("providerVersion", SpicyCatalog.LOOKUP_VERSION)
            .put("lookupAt", old).put("lookupAfter", old + 60_000L).put("savedAt", old)
            .put("pluginPending", true)
        File(directory, "$track.json").writeText(stored.toString())
        val fake = Fake()
        fake.extensionLyrics = wordTimed()
        SpicyData.sources = fake

        val hidden = Recorder()
        request(track, hidden)
        until { hidden.answers.size >= 2 }
        assertEquals("the extension step was reached while hidden", listOf(false), fake.extensionStarts.toList())
        assertTrue(stored(track)!!.optLong("lookupAt") > old)
        assertTrue(stored(track)!!.optBoolean("pluginPending"))
        assertTrue(hidden.answers.last().incomplete)

        fake.inFront = true
        val reopened = Recorder()
        request(track, reopened)
        until { reopened.answers.any { it.data?.optString("mode") == "Syllable" } }
        assertEquals(listOf(false, true), fake.extensionStarts.toList())
        assertFalse(stored(track)!!.has("pluginPending"))
        assertFalse(reopened.answers.last().incomplete)
    }

    /**
     * M8: Try again on track B while track A's lookup waits on a source. A still saves its
     * lyrics and answers its callback.
     */
    @Test
    fun tryAgainOnAnotherTrackKeepsTheRunningLookupsWork() {
        val trackA = "8888888888888888888888"
        val trackB = "9999999999999999999999"
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = object : Fake() {
            override fun providers(spotifyId: String, title: String, artist: String, album: String, duration: Long): JSONObject? {
                if (spotifyId == trackA) { waiting.countDown(); release.await(5, TimeUnit.SECONDS) }
                return lineTimed()
            }
        }
        fake.extensionRunning = true
        SpicyData.sources = fake
        val download = Recorder()
        request(trackA, download)
        assertTrue(waiting.await(5, TimeUnit.SECONDS))

        SpicyData.retry()
        val other = Recorder()
        request(trackB, other)
        until { other.answers.isNotEmpty() }
        release.countDown()
        until { download.answers.isNotEmpty() }

        assertEquals("Line", download.answers.last().data?.optString("mode"))
        assertEquals("Line", saved(trackA)?.optString("mode"))
    }

    /**
     * M9: a widget's lookup waits in a source when Try again is used and the view asks. No second
     * lookup runs for the track meanwhile; the fresh one starts after the first ended, so the
     * word timing it finds is the last answer anyone gets.
     */
    @Test
    fun aTrackNeverHasTwoLookupsAtOnce() {
        val track = "6666666666666666666666"
        val events = Collections.synchronizedList(mutableListOf<String>())
        val active = AtomicInteger()
        val most = AtomicInteger()
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val passes = AtomicInteger()
        val fake = object : Fake() {
            override fun providers(spotifyId: String, title: String, artist: String, album: String, duration: Long): JSONObject? {
                val pass = passes.incrementAndGet()
                most.accumulateAndGet(active.incrementAndGet()) { a, b -> maxOf(a, b) }
                events += "start$pass"
                try {
                    if (pass == 1) { waiting.countDown(); release.await(5, TimeUnit.SECONDS); return lineTimed() }
                    return wordTimed("Catalog")
                } finally { active.decrementAndGet(); events += "end$pass" }
            }
        }
        fake.extensionRunning = true
        SpicyData.sources = fake
        val widget = Recorder(events, "widget")
        request(track, widget)
        assertTrue(waiting.await(5, TimeUnit.SECONDS))

        SpicyData.retry()
        val view = Recorder(events, "view")
        request(track, view)
        Thread.sleep(100)
        assertEquals("the fresh lookup waits for the running one", 1, passes.get())
        release.countDown()
        until { view.answers.isNotEmpty() && widget.answers.isNotEmpty() }

        assertEquals(1, most.get())
        assertEquals("view:Syllable", events.last())
        assertTrue(events.indexOf("end1") < events.indexOf("start2"))
        assertTrue(events.indexOf("widget:Line") < events.indexOf("view:Syllable"))
        assertEquals("Syllable", stored(track)?.optString("mode"))
    }

    /**
     * A source with word timing answers slowly. The line-timed lyrics are shown meanwhile, and the
     * word timing replaces them in the answer and in the saved file.
     */
    @Test
    fun lineTimedLyricsAreShownWhileASlowSourceIsWaitedFor() {
        val track = "4545454545454545454545"
        val release = CountDownLatch(1)
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val fake = object : Fake() {
            override fun asking(spotifyId: String) = running.get()
            override fun later(spotifyId: String, waitMs: Long): JSONObject? {
                if (!release.await(waitMs, TimeUnit.MILLISECONDS)) return null
                running.set(false)
                return wordTimed("Catalog")
            }
        }
        fake.providerLyrics = lineTimed()
        SpicyData.sources = fake
        val view = Recorder(splitPreviews = true)
        request(track, view)
        until { view.previews.isNotEmpty() }
        assertEquals("Line", view.previews.last().data?.optString("mode"))
        assertTrue("the lookup's own answer follows", view.previews.last().incomplete)
        assertTrue(view.answers.isEmpty())
        release.countDown()
        until { view.answers.isNotEmpty() }
        assertEquals("Syllable", view.answers.last().data?.optString("mode"))
        assertEquals("Syllable", saved(track)?.optString("mode"))
    }

    /** M9: the fresh lookup after Try again is not held back by the miss the older lookup recorded. */
    @Test
    fun freshLookupAfterTryAgainIgnoresTheOlderLookupsMiss() {
        val track = "6767676767676767676767"
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val passes = AtomicInteger()
        val fake = object : Fake() {
            override fun providers(spotifyId: String, title: String, artist: String, album: String, duration: Long): JSONObject? {
                if (passes.incrementAndGet() == 1) { waiting.countDown(); release.await(5, TimeUnit.SECONDS); return null }
                return wordTimed("Catalog")
            }
        }
        fake.extensionRunning = true
        SpicyData.sources = fake
        val widget = Recorder()
        request(track, widget)
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        SpicyData.retry()
        val view = Recorder()
        request(track, view)
        release.countDown()
        until { view.answers.isNotEmpty() }

        assertNull(widget.answers.last().data)
        assertEquals(2, passes.get())
        assertEquals("Syllable", view.answers.last().data?.optString("mode"))
    }

    /**
     * The clock of the phone was an hour ahead and is set right while the app runs: a song without
     * lyrics is still looked up again after a minute.
     */
    @Test
    fun aMissHoldsTheNextLookupBackForAMinuteAlsoAfterTheClockIsSetBack() {
        val last = SpicyData::class.java.getDeclaredField("lastStamp").apply { isAccessible = true }
        val before = last.getLong(null)
        last.setLong(null, System.currentTimeMillis() + 3_600_000)
        try {
            val track = "6868686868686868686868"
            val fake = Fake().apply { extensionRunning = true }
            SpicyData.sources = fake
            fun answer(): JSONObject? {
                val view = Recorder()
                request(track, view)
                until { view.answers.isNotEmpty() }
                return view.answers.last().data
            }
            assertNull(answer())
            fake.providerLyrics = wordTimed("Catalog")
            assertNull("the miss is a moment old", answer())
            ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
            assertEquals("Syllable", answer()?.optString("mode"))
        } finally {
            last.setLong(null, before)
        }
    }

    /**
     * M10: a hidden lookup left the only extension out and waits in a later source when a saved
     * file asks. The saved file's request waits for a lookup queued after it, which may start the
     * extension, so the file gets the extension's lyrics.
     */
    @Test
    fun savedFileGetsTheExtensionsLyricsEvenWhenHidden() {
        val track = "4444444444444444444444"
        val omittedStep = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = object : Fake() {
            override fun extensions(spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>): JSONObject? =
                super.extensions(spotifyId, title, artist, album, duration, start, omitted).also { omittedStep.countDown() }
            override fun spotify(context: Context, spotifyId: String): JSONObject? { release.await(5, TimeUnit.SECONDS); return null }
        }
        fake.extensionLyrics = wordTimed()
        SpicyData.sources = fake
        val widget = Recorder()
        request(track, widget)
        assertTrue(omittedStep.await(5, TimeUnit.SECONDS))

        val saving = Thread { SpicyData.awaitDownload(app, songOf(track)) }
        saving.start()
        Thread.sleep(100)
        release.countDown()
        until { !saving.isAlive }

        assertEquals(listOf(false, true), fake.extensionStarts.toList())
        assertEquals("Syllable", saved(track)?.optString("mode"))
        assertFalse(saved(track)!!.has("pluginPending"))
    }

    /**
     * N2: a hidden lookup is inside the extension step, which it entered without starting
     * extensions, when a download asks for the same track. The download waits for the lookup
     * queued after it, which starts the extension, instead of taking the hidden lookup's answer
     * or waiting the full 35 s.
     */
    @Test
    fun downloadDuringAHiddenExtensionStepGetsTheExtensionsLyricsPromptly() {
        val track = "3333333333333333333333"
        val inStep = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = object : Fake() {
            override fun extensions(spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>): JSONObject? {
                if (!start) { inStep.countDown(); release.await(5, TimeUnit.SECONDS) }
                return super.extensions(spotifyId, title, artist, album, duration, start, omitted)
            }
        }
        fake.extensionLyrics = wordTimed()
        SpicyData.sources = fake
        request(track, Recorder())
        assertTrue(inStep.await(5, TimeUnit.SECONDS))

        val started = System.nanoTime()
        val saving = Thread { SpicyData.awaitDownload(app, songOf(track)) }
        saving.start()
        Thread.sleep(100)
        release.countDown()
        until { !saving.isAlive }
        val waitedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("waited $waitedMs ms", waitedMs < 10_000L)
        assertEquals(listOf(false, true), fake.extensionStarts.toList())
        assertEquals("Syllable", saved(track)?.optString("mode"))
    }

    /**
     * N2: lyrics saved while an extension was left out, not yet due by time. A download asks the
     * lookup, which asks the extension even though the app is hidden, and answers with its lyrics.
     */
    @Test
    fun downloadOfSavedLyricsThatLeftAnExtensionOutAsksTheExtension() {
        val track = "3434343434343434343434"
        val directory = File(app.filesDir, "spicy-lyrics").apply { mkdirs() }
        val now = System.currentTimeMillis()
        File(directory, "$track.json").writeText(lineTimed()
            .put("schema", 2).put("key", track).put("trackId", track)
            .put("providerVersion", SpicyCatalog.LOOKUP_VERSION)
            .put("lookupAt", now).put("lookupAfter", now + 3_600_000L).put("savedAt", now)
            .put("pluginPending", true).toString())
        val fake = Fake()
        fake.extensionLyrics = wordTimed()
        SpicyData.sources = fake

        val started = System.nanoTime()
        val saving = Thread { SpicyData.awaitDownload(app, songOf(track)) }
        saving.start()
        until { !saving.isAlive }
        val waitedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("waited $waitedMs ms", waitedMs < 10_000L)
        assertEquals(listOf(true), fake.extensionStarts.toList())
        assertEquals("Syllable", stored(track)?.optString("mode"))
        assertFalse(stored(track)!!.has("pluginPending"))
    }

    /** N2: complete saved lyrics answer a download at once, without asking any source. */
    @Test
    fun downloadOfCompleteSavedLyricsDoesNotWait() {
        val track = "3535353535353535353535"
        val directory = File(app.filesDir, "spicy-lyrics").apply { mkdirs() }
        val now = System.currentTimeMillis()
        File(directory, "$track.json").writeText(wordTimed()
            .put("schema", 2).put("key", track).put("trackId", track)
            .put("providerVersion", SpicyCatalog.LOOKUP_VERSION)
            .put("lookupAt", now).put("lookupAfter", now + 3_600_000L).put("savedAt", now).toString())
        val fake = Fake()
        SpicyData.sources = fake

        val started = System.nanoTime()
        val saving = Thread { SpicyData.awaitDownload(app, songOf(track)) }
        saving.start()
        until { !saving.isAlive }
        val waitedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("waited $waitedMs ms", waitedMs < 5_000L)
        assertTrue(fake.extensionStarts.isEmpty())
    }

    /**
     * F1: a hidden lookup of saved lyrics an extension was left out of is inside the extension
     * step, which it entered without starting extensions, and the extension's process is running.
     * A download and a view in front ask for the same track: each is shown the incomplete saved
     * copy and waits for the lookup queued after the hidden one. The hidden lookup gets the
     * extension's word-timed lyrics, so the queued lookup finds nothing to change. Each callback
     * still gets the final answer: the download does not wait 35 s and the view shows the
     * extension's lyrics.
     */
    @Test
    fun callbacksQueuedBehindALookupGetItsAnswerAfterAnIncompleteSavedCopy() {
        val track = "3636363636363636363636"
        val directory = File(app.filesDir, "spicy-lyrics").apply { mkdirs() }
        val now = System.currentTimeMillis()
        File(directory, "$track.json").writeText(lineTimed()
            .put("schema", 2).put("key", track).put("trackId", track)
            .put("providerVersion", SpicyCatalog.LOOKUP_VERSION)
            .put("lookupAt", now - 7_200_000L).put("lookupAfter", now - 1_000L).put("savedAt", now - 7_200_000L)
            .put("pluginPending", true).toString())
        val inStep = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = object : Fake() {
            override fun extensions(spotifyId: String, title: String, artist: String, album: String, duration: Long, start: Boolean, omitted: MutableList<String>): JSONObject? {
                if (!start) { inStep.countDown(); release.await(5, TimeUnit.SECONDS) }
                return super.extensions(spotifyId, title, artist, album, duration, start, omitted)
            }
        }
        fake.extensionRunning = true
        fake.extensionLyrics = wordTimed()
        SpicyData.sources = fake
        request(track, Recorder())
        assertTrue(inStep.await(5, TimeUnit.SECONDS))

        val started = System.nanoTime()
        val saving = Thread { SpicyData.awaitDownload(app, songOf(track)) }
        saving.start()
        fake.inFront = true
        val view = Recorder(splitPreviews = true)
        request(track, view)
        until { view.previews.isNotEmpty() }
        Thread.sleep(200)
        release.countDown()
        until { !saving.isAlive && view.answers.isNotEmpty() }
        val waitedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("waited $waitedMs ms", waitedMs < 10_000L)
        assertTrue("the view was shown the incomplete saved copy", view.previews.last().incomplete)
        assertEquals("Syllable", view.answers.last().data?.optString("mode"))
        assertFalse(view.answers.last().incomplete)
        assertEquals(listOf(false), fake.extensionStarts.toList())
    }

    /**
     * N8: a lookup that started before Try again but found nothing after it records a miss with
     * its own start, so the lookup queued after Try again still asks the sources.
     */
    @Test
    fun missOfALookupThatStartedBeforeTryAgainDoesNotHoldBackTheNextOne() {
        val track = "2222222222222222222222"
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstOnline = java.util.concurrent.atomic.AtomicBoolean(true)
        val passes = AtomicInteger()
        val fake = object : Fake() {
            override fun online(context: Context): Boolean {
                if (firstOnline.getAndSet(false)) { waiting.countDown(); release.await(5, TimeUnit.SECONDS) }
                return true
            }
            override fun providers(spotifyId: String, title: String, artist: String, album: String, duration: Long): JSONObject? =
                if (passes.incrementAndGet() == 1) null else wordTimed("Catalog")
        }
        fake.extensionRunning = true
        SpicyData.sources = fake
        val widget = Recorder()
        request(track, widget)
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        SpicyData.retry()
        val view = Recorder()
        request(track, view)
        release.countDown()
        until { view.answers.isNotEmpty() }

        assertNull(widget.answers.last().data)
        assertEquals(2, passes.get())
        assertEquals("Syllable", view.answers.last().data?.optString("mode"))
    }

    /** M5: imported lyrics are read on the lookup worker, not on the thread that asked, and win. */
    @Test
    fun importedLyricsAreReadOnTheLookupWorker() {
        val track = "1212121212121212121212"
        val fake = Fake()
        fake.importedLyrics = wordTimed("Your TTML")
        fake.providerLyrics = lineTimed()
        SpicyData.sources = fake
        val view = Recorder()
        request(track, view)
        until { view.answers.isNotEmpty() }

        assertNotNull(fake.importThread)
        assertFalse(fake.importThread === Thread.currentThread())
        assertEquals("Your TTML", view.answers.last().data?.optString("source"))
        assertTrue(fake.extensionStarts.isEmpty())
    }

    /**
     * M6: a song without a catalog id is asked for by the widget (no album, the player's length)
     * and by the view (album and catalog length). Both use the selected song's metadata for the
     * key, so they share one lookup.
     */
    @Test
    fun songWithoutAnIdSharesOneLookupAcrossSurfaces() {
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val passes = AtomicInteger()
        val fake = object : Fake() {
            override fun lrclib(title: String, artist: String, album: String, duration: Long): JSONObject? {
                passes.incrementAndGet(); waiting.countDown(); release.await(5, TimeUnit.SECONDS); return lineTimed("LRCLIB")
            }
        }
        fake.extensionRunning = true
        fake.selected = SongsModel(id = 0, title = "Local song", album = "Local album", singer = "Local artist", coverUri = "", url = "", durationMs = 201_000)
        SpicyData.sources = fake
        val widget = Recorder()
        SpicyData.request(app, "", "Local song", "Local artist", "", 200_400L, widget)
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        val view = Recorder()
        SpicyData.request(app, "", "Local song", "Local artist", "Local album", 201_000L, view)
        release.countDown()
        until { widget.answers.isNotEmpty() && view.answers.isNotEmpty() }

        assertEquals(1, passes.get())
        assertEquals("Line", widget.answers.last().data?.optString("mode"))
        assertEquals("Line", view.answers.last().data?.optString("mode"))
    }

    /** M6: lyrics read from a file next to the song count as an improvement, so the surfaces are told. */
    @Test
    fun localLyricsChosenByALookupAreAnnouncedToTheSurfaces() {
        val track = "1313131313131313131313"
        val folder = File(app.cacheDir, "local-song").apply { mkdirs() }
        val audio = File(folder, "song.mp3").apply { writeBytes(ByteArray(16)) }
        File(folder, "song.lrc").writeText("[00:01.00] First line\n[00:03.00] Second line\n")
        val fake = Fake()
        fake.extensionRunning = true
        SpicyData.sources = fake

        val saving = Thread { SpicyData.awaitDownload(app, songOf(track, audio.absolutePath)) }
        saving.start()
        // The download is answered by the preview of the local lyrics; the lookup then ends.
        until { !saving.isAlive && fake.surfaced.get() > 0 }

        assertEquals("Local LRC", stored(track)?.optString("source"))
        assertEquals(1, fake.surfaced.get())
    }

    /** A lyrics file that the listener corrects replaces the lyrics that were saved from it before. */
    @Test
    fun aCorrectedLocalFileReplacesTheSavedLyrics() {
        val track = "1414141414141414141414"
        val folder = File(app.cacheDir, "corrected-song").apply { mkdirs() }
        val song = songOf(track, File(folder, "song.mp3").apply { writeBytes(ByteArray(16)) }.absolutePath)
        val lyrics = File(folder, "song.lrc").apply { writeText("[00:01.00]Wrong\n[00:03.00]Second line\n") }
        SpicyData.sources = Fake().apply { extensionRunning = true }
        fun first() = stored(track)?.optJSONArray("lines")?.optJSONObject(0)?.optString("text")

        Thread { SpicyData.awaitDownload(app, song) }.start()
        until { first() == "Wrong" }
        lyrics.writeText("[00:01.00]Right\n[00:03.00]Second line\n")
        SpicyData.retry()
        Thread { SpicyData.awaitDownload(app, song) }.start()
        until { first() == "Right" }
    }

    @Test
    fun anEarlierTimingCorrectionIsUndoneBeforeTheCheckRunsAgain() {
        val lines = JSONArray()
        for (i in 0 until 6) lines.put(JSONObject().put("text", "line $i").put("start", 2_000L + i * 4_000).put("end", 4_000L + i * 4_000)
            .put("words", JSONArray().put(JSONObject().put("from", 0).put("to", 6).put("start", 2_000L + i * 4_000).put("end", 3_000L + i * 4_000))))
        val original = JSONObject().put("mode", "Syllable").put("lines", lines)
        val moved = LyricsTiming.transformed(original, 1.09, 8_000.0)
            .put("timingCheck", JSONObject().put("version", 1).put("applied", true).put("slope", 1.09).put("interceptMs", 8_000.0))
        val undone = LyricsTimingCheck.undoEarlierCorrection(moved)
        assertFalse(undone.has("timingCheck"))
        for (i in 0 until 6) {
            val line = undone.getJSONArray("lines").getJSONObject(i)
            assertEquals(2_000L + i * 4_000, line.getLong("start"))
            assertEquals(2_000L + i * 4_000, line.getJSONArray("words").getJSONObject(0).getLong("start"))
        }
        // A check made by the current version, or one that moved nothing, is kept as it is.
        val current = JSONObject(moved.toString()).put("timingCheck", JSONObject().put("version", LyricsTimingCheck.VERSION).put("applied", true).put("slope", 1.09).put("interceptMs", 8_000.0))
        assertTrue(LyricsTimingCheck.undoEarlierCorrection(current) === current)
        val unmoved = JSONObject(original.toString()).put("timingCheck", JSONObject().put("version", 1).put("applied", false))
        assertTrue(LyricsTimingCheck.undoEarlierCorrection(unmoved) === unmoved)
    }

    /** A song to save, with the catalog id [track]. */
    private fun songOf(track: String, url: String = "") =
        SongsModel(id = 0, title = "Song $track", album = "Album", singer = "Artist", coverUri = "", url = url, spotifyTrackId = track, durationMs = 200_000)
}
