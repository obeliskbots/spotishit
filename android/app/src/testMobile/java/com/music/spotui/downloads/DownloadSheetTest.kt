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
package com.music.spotui.downloads

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.sp
import com.music.spotui.PagePictures
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.stream.DownloadBatch
import com.music.spotui.ui.IconActivity
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.components.InWindowSheetHost
import com.music.spotui.ui.components.LocalSheetCover
import com.music.spotui.ui.components.SheetCover
import com.music.spotui.ui.faults
import com.music.spotui.ui.open
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The sheet of a list download: what each song shows, and the choice of another source for one of them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class DownloadSheetTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** A place that holds the songs [there] and names [reasons] for those that it does not get. */
    private class Place(val there: Set<Int>, val reasons: List<String> = emptyList()) : DownloadPlace {
        val asked = ArrayList<Pair<Int, String?>>()
        val running = ArrayList<(Boolean) -> Unit>()
        override val board = DownloadBoard()
        override val lists = KeptLists("test_lists") {}
        override val revision: State<Int> = mutableIntStateOf(0)
        override fun saved(context: Context, songs: List<SongsModel>) = there
        override fun save(context: Context, song: SongsModel, done: (Boolean) -> Unit) {
            if (reasons.isEmpty()) running += done else done(false)
        }
        override fun saveFrom(context: Context, song: SongsModel, providerId: String?, done: (Boolean) -> Unit) {
            asked += song.id to providerId
            running += done
        }
        override fun upgrade(context: Context, song: SongsModel, done: (Boolean, String?) -> Unit) = done(false, null)
        override fun losslessSource(context: Context): String? = null
        override val rests = MutableStateFlow(0)
        var tidalRestsUntilMs = 0L
        override fun choices(context: Context, song: SongsModel) = listOf(
            SourceChoice("qobuz", "Qobuz", lossless = true, restsUntilMs = System.currentTimeMillis() + 65_000L),
            SourceChoice("tidal", "Tidal", lossless = true, restsUntilMs = tidalRestsUntilMs),
            SourceChoice("youtube", "YouTube", lossless = false),
        )
        override fun failure(url: String) = reasons[url.last().digitToInt() - 1]
        override fun worthAnotherTry(context: Context, url: String) = url.endsWith("3")
        override fun cancel(urls: Collection<String>) = Unit
        override fun sources(context: Context) = mapOf(
            "song:4" to source("tidal", "Tidal", "flac", bits = 24, lossless = true),
            "song:5" to source("youtube", "YouTube", "opus", kbps = 160),
        )
        val removed = ArrayList<Int>()
        override fun remove(context: Context, songs: List<SongsModel>, done: (Int) -> Unit) {
            removed += songs.map { it.id }
            done(songs.size)
        }

        private fun source(id: String, name: String, codec: String, bits: Int = 0, kbps: Int = 0, lossless: Boolean = false) =
            DownloadSources.Source(id, name, codec, codec, bits, 48_000, kbps, lossless, savedAt = 0L)
    }

    private val reasons = listOf("Tidal needs you to sign in again", "No download source has this track.", "Qobuz is receiving too many requests right now")

    private fun batch(place: Place, count: Int): DownloadBatch {
        val titles = listOf("Harbour Lights", "Paper Boats", "Night Train", "Early Snow", "Old Harbour")
        val songs = titles.take(count).mapIndexed { i, title -> SongsModel(id = i + 1, title = title, album = "", singer = "Ada", coverUri = "", url = "song:${i + 1}") }
        return DownloadBatch(context, place, songs).apply {
            title = "Winter"
            keepKind = KeptDownloads.PLAYLIST
            keepId = "winter"
            applySaved(place.there)
        }
    }

    private fun failed() = batch(Place(setOf(4), reasons), 4).started()

    private fun DownloadBatch.started() = apply {
        start()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    }

    /** One song arrives, one is asked for and one waits for its source; two are saved. */
    private fun running() = batch(Place(setOf(4, 5)), 5).started().apply {
        val board = place.board
        // Fewer songs than that come at once by themselves.
        items.take(3).filter { it.status == DownloadBatch.Status.QUEUED }.forEach { from(it, "qobuz") }
        items.take(3).forEach { board.running(it.url) }
        board.work(items[0].url, DownloadBoard.Work.From("Tidal", lossless = true))
        board.progress(items[0].url, 0.43f)
        board.work(items[1].url, DownloadBoard.Work.From("Tidal", lossless = true))
        board.work(items[2].url, DownloadBoard.Work.Waiting("Qobuz", System.currentTimeMillis() + 65_000L))
    }

    @Composable
    private fun Sheet(batch: DownloadBatch) = Box(Modifier.fillMaxSize(), Alignment.BottomCenter) { SheetBody(batch, {}, Modifier) }

    private val windows = listOf(PhoneWindow(411, 830), PhoneWindow(360, 640, 1.3f, buttons = 48), PhoneWindow(320, 568, 1.5f, buttons = 48))

    @After
    fun reset() = RuntimeEnvironment.setFontScale(1f)

    @Test
    fun everyRowTellsWhyInEveryWindow() {
        val batch = failed()
        for (window in windows) window.open({ Sheet(batch) }) {
            val seen = texts().toMutableSet()
            val cut = shortened().toMutableSet()
            repeat(6) {
                scroll(120f)
                seen += texts()
                cut += shortened()
            }
            for (reason in reasons) assertTrue("$window: $seen", reason in seen)
            assertEquals("$window", emptyList<String>(), cut.filter { it in reasons })
        }
    }

    /** The sheet and "Download from" on top of it had a window each, with four buffers of the size of the screen. */
    @Test
    fun theSheetsAreDrawnInTheWindowOfThePage() {
        val batch = failed()
        var page: ComponentActivity? = null
        PhoneWindow(411, 830).open({ activity ->
            page = activity
            val cover = remember { SheetCover() }
            cover.hostView = LocalView.current
            CompositionLocalProvider(LocalSheetCover provides cover) {
                DownloadSheetHost()
                InWindowSheetHost(cover)
            }
        }) {
            assertFalse("${texts()}", "Winter" in texts())
            showDownloadSheet(batch)
            assertTrue("${texts()}", shows("Winter", "Night Train"))
            press("Paper Boats")
            assertTrue("${texts()}", shows("Automatic", "Tidal"))
            assertNull("neither opened a window", ShadowDialog.getLatestDialog())
            val back = page!!.onBackPressedDispatcher
            back.onBackPressed()
            assertTrue("Back closes the upper one: ${texts()}", until { "Automatic" !in texts() } && "Winter" in texts())
            back.onBackPressed()
            assertTrue("then the sheet: ${texts()}", until { "Winter" !in texts() })
            assertFalse("the page is still there", page!!.isFinishing)
        }
    }

    @Test
    fun aRowTellsWhatIsDoneForItsSong() {
        val batch = running()
        PhoneWindow(411, 830).open({ Sheet(batch) }) {
            val texts = texts()
            for (text in listOf("Tidal · Lossless · 43%", "Asking Tidal", "2 of 5")) assertTrue("$text in $texts", text in texts)
            assertTrue("$texts", texts.any { it.matches(Regex("Qobuz · [01]:\\d\\d")) })
            assertTrue("the saved file: $texts", texts.any { "FLAC 24-bit" in it } && texts.any { "Opus 160 kbps" in it })
            assertTrue("the main button stops", controls().any { it.name == "Stop" })
            press("Waiting")
            assertTrue("only the waiting song is left: ${texts()}", "Night Train" in texts() && "Early Snow" !in texts())
            batch.place.board.work(batch.items[2].url, DownloadBoard.Work.Offline)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            assertTrue("${texts()}", "You're offline" in texts())
        }
    }

    @Test
    fun theControlsFitEveryWindow() {
        for (batch in listOf(failed(), running())) for (window in windows) window.open({ Sheet(batch) }) {
            val main = if (batch.active) "Stop" else "Retry"
            // The rows below have a button of the same name, and the last one of them may be cut off.
            val found = controls().filter { it.name == main && it.whole.width >= 56f }
            assertEquals("$window", emptyList<String>(), window.faults(found, listOf(main)))
        }
    }

    @Test
    fun aTapOnASongOffersItsSources() {
        val place = Place(setOf(4), reasons)
        val batch = batch(place, 4).started()
        val item = batch.items[1]
        place.board.running(item.url)
        place.board.forget(item.url)
        PhoneWindow(411, 830).open({ DownloadFromRows(batch, item, null) {} }) {
            val texts = texts()
            for (text in listOf("Automatic", "Qobuz", "Tidal", "YouTube")) assertTrue("$text in $texts", text in texts)
            assertTrue("a source that rests tells how long: $texts", texts.any { it.matches(Regex("● Lossless · [01]:\\d\\d")) })
            press("Tidal")
        }
        assertEquals(listOf(2 to "tidal"), place.asked)
        assertEquals(DownloadBatch.Status.RUNNING, item.status)
        place.running.last()(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(item.saved)
        assertFalse(batch.items[0].saved)
    }

    @Test
    fun aSavedSongIsRemovedInItsMenu() {
        val place = Place(setOf(4), reasons)
        val batch = batch(place, 4)
        PhoneWindow(411, 830).open({ DownloadFromRows(batch, batch.items[0], null) {} }) {
            assertFalse("it is not saved: ${texts()}", "Remove download" in texts())
        }
        var closed = 0
        PhoneWindow(411, 830).open({ DownloadFromRows(batch, batch.items[3], null) { closed++ } }) { press("Remove download") }
        assertEquals(listOf(4), place.removed)
        assertEquals(1, closed)
        assertEquals(0, batch.savedCount)
    }

    /** A filter with one song made the sheet small; a second tap at the same height closed it. */
    @Test
    fun theFiltersStayInPlaceWhenOneIsChosen() {
        val batch = running()
        for (window in windows) window.open({ Sheet(batch) }) {
            fun top() = controls().first { "Downloading" in it.name }.whole.top
            val before = top()
            press("Downloading")
            assertTrue("$window: ${texts()}", "Early Snow" !in texts())
            assertEquals("$window", before, top(), 1f)
            press("All")
            assertEquals("$window", before, top(), 1f)
        }
    }

    @Test
    fun theSearchFindsSongsInEveryWindow() {
        val batch = failed()
        for (window in windows) window.open({ Sheet(batch) }) {
            press("Search")
            type("harb")
            assertTrue("$window: ${texts()}", "Harbour Lights" in texts() && "Paper Boats" !in texts())
            type("nobody")
            assertTrue("$window: ${texts()}", "No songs match ‘nobody’" in texts())
            press("Close search")
            assertTrue("$window: ${texts()}", "Harbour Lights" in texts() && "nobody" !in texts())
        }
    }

    /** The rests and reasons were read once, when the sheet opened. */
    @Test
    fun theOpenSheetFollowsItsSources() {
        val place = Place(setOf(4), reasons)
        val batch = batch(place, 4)
        val item = batch.items[1]
        PhoneWindow(411, 830).open({ DownloadFromRows(batch, item, null) {} }) {
            assertTrue("${texts()}", "● Lossless" in texts())
            place.tidalRestsUntilMs = System.currentTimeMillis() + 3_600_000L
            place.rests.value++
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue("${texts()}", texts().any { it.matches(Regex("● Lossless · (1:00:00|59:\\d\\d)")) })
            place.board.step(item.url, DownloadStep.Refused("youtube", PluginHostError.PluginReported("youtube", PluginError(code = ErrorCode.ERROR_NOT_FOUND, message = "No such song"))))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue("${texts()}", texts().any { it.startsWith("Lossy · ") })
        }
    }

    /** A source may rest for the rest of the day. */
    @Test
    fun aLongRestIsShownInHours() {
        PhoneWindow(360, 640).open({
            Column {
                DownloadText(timeUntil(System.currentTimeMillis() + 5_400_000L), 14.sp)
                DownloadText(timeUntil(System.currentTimeMillis() + 90_000L), 14.sp)
            }
        }) {
            val texts = texts()
            assertTrue("$texts", texts[0].matches(Regex("1:(30:00|29:5\\d)")) && texts[1].matches(Regex("1:(30|2\\d)")))
        }
    }

    private fun picture(name: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w400dp-h780dp-xhdpi")
        PagePictures.take(context, name) {
            val activity = Robolectric.buildActivity(IconActivity::class.java).setup().get()
            val view = ComposeView(activity).apply { setContent(content) }
            activity.setContentView(view, ViewGroup.LayoutParams(800, 1560))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            // The sources of the saved songs are read in the background.
            Thread.sleep(100)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            view.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1560, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 800, 1560)
            PagePictures.of(view)
        }
    }

    @Test
    fun theSheetIsDrawn() {
        val failed = failed()
        picture("downloads-failed") { Sheet(failed) }
        val running = running()
        picture("downloads-running") { Sheet(running) }
        val fresh = batch(Place(setOf(4, 5)), 5)
        picture("downloads-fresh") { Sheet(fresh) }
        picture("downloads-from") { DownloadFromRows(failed, failed.items[3], null) {} }
        picture("downloads-search") {
            Box(Modifier.fillMaxSize(), Alignment.BottomCenter) { SheetBody(running, {}, Modifier, startSearch = "harbour") }
        }
    }
}
