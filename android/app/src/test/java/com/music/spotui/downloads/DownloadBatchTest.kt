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
import androidx.activity.ComponentActivity
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.lossless.LosslessVerdict
import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.dispatch.DownloadStep
import com.music.spotui.stream.DownloadBatch
import com.music.spotui.stream.DownloadPanel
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
import org.robolectric.util.ReflectionHelpers

/** A list that is saved to a place that takes some of its songs, or none. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DownloadBatchTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    /** A place without room, which holds the songs [there]. [again] says whether another try can help. */
    private class Place(var there: Set<Int>, val again: Boolean) : DownloadPlace {
        val asked = ArrayList<Int>()
        var chosen = emptyList<Int>()
        override val board = DownloadBoard()
        override var songsAtOnce = 1
        override val lists = KeptLists("test_lists") {}
        override val revision: State<Int> = mutableIntStateOf(0)
        /** What a request for a song from a chosen source ends with, and the requests that have not ended. */
        var brings = true
        val from = ArrayList<Pair<Int, String?>>()
        var held: ArrayList<(Boolean) -> Unit>? = null
        override fun saveFrom(context: Context, song: SongsModel, providerId: String?, done: (Boolean) -> Unit) {
            from += song.id to providerId
            held?.add(done) ?: done(brings)
        }
        /** The songs that a lossless copy was asked for, and the source that has such files. */
        val upgrades = ArrayList<Int>()
        var lossless: String? = null
        override fun upgrade(context: Context, song: SongsModel, done: (Boolean, String?) -> Unit) = done(false, null).also { upgrades += song.id }
        override fun losslessSource(context: Context): String? = lossless
        override fun compressed(context: Context, songs: List<SongsModel>) = songs.mapTo(HashSet()) { it.url }
        override fun saved(context: Context, songs: List<SongsModel>) = there

        /** What the sources say about each song that is saved. */
        var refusals: (Int) -> List<DownloadStep.Refused> = { emptyList() }
        var saves = false

        /** The songs whose sources have not answered yet, when a test answers itself. */
        var answers: ArrayList<(Boolean) -> Unit>? = null
        override fun save(context: Context, song: SongsModel, done: (Boolean) -> Unit) {
            asked += song.id
            board.running(song.url)
            refusals(song.id).forEach { board.step(song.url, it) }
            answers?.add(done) ?: done(saves)
        }
        override fun failure(url: String) = "No room"

        /** Whether another list fetches the songs at the moment. */
        var fetchedElsewhere = false
        override fun onItsWay(url: String) = fetchedElsewhere
        override fun cancel(urls: Collection<String>) {
            held?.toList()?.forEach { it(false) }
        }
        override fun sources(context: Context) = emptyMap<String, DownloadSources.Source>()
        val removed = ArrayList<Int>()
        override fun remove(context: Context, songs: List<SongsModel>, done: (Int) -> Unit) = done(songs.size).also { removed += songs.map { it.id } }
        override fun worthAnotherTry(context: Context, url: String) = again
        override fun chosenToo(context: Context, songs: List<SongsModel>) = run { chosen = songs.map { it.id } }
    }

    private fun songs(count: Int) = (1..count).map {
        SongsModel(id = it, title = "Song $it", album = "", singer = "Ada", coverUri = "", url = "song:$it")
    }

    private fun started(place: Place) = DownloadBatch(context, place, songs(3)).apply {
        applySaved(place.there)
        start()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
    }

    @Test
    fun aPlaceWithoutRoomSaysSoAtOnce() {
        val place = Place(emptySet(), again = false)
        val batch = started(place)
        assertTrue(batch.finished)
        assertEquals(List(3) { "No room" }, batch.items.map { it.error })
        assertEquals(listOf(1, 2, 3), place.asked)
    }

    @Test
    fun aFewSongsOfAListComeAtTheSameTime() {
        val place = Place(emptySet(), again = false).apply {
            answers = ArrayList()
            songsAtOnce = 2
        }
        started(place)
        assertEquals(listOf(1, 2), place.asked)
        place.board.step("song:1", DownloadStep.InLine())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("behind the songs of this list", listOf(1, 2), place.asked)
        place.board.step("song:1", DownloadStep.InLine("qobuz"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("in the line of a slow source", listOf(1, 2, 3), place.asked)
    }

    @Test
    fun theSongsOfAListComeInTheirOrder() {
        val place = Place(emptySet(), again = false).apply { answers = ArrayList() }
        val batch = started(place)
        assertEquals("one song is at work", listOf(1), place.asked)
        assertEquals(1, batch.flying)

        place.board.step("song:1", DownloadStep.Waiting("qobuz", System.currentTimeMillis() + 60_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("a song that waits for its source lets the next one go", listOf(1, 2), place.asked)

        place.answers!![1](true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(1, 2, 3), place.asked)
        place.board.step("song:1", DownloadStep.Asking("qobuz"))
        place.answers!![2](true)
        place.answers!![0](true)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(batch.finished)
        assertEquals(3, batch.savedCount)
    }

    @Test
    fun aSongThatNoSourceHadIsTriedAgain() {
        val place = Place(emptySet(), again = true)
        assertTrue(started(place).items.all { it.waitingRetry })
        assertEquals(listOf(1, 2, 3, 1, 2, 3), place.asked)
    }

    /** The second list called such a song failed although it arrived a moment later. */
    @Test
    fun aSongThatAnotherListFetchesIsWaitedFor() {
        val place = Place(emptySet(), again = false).apply { fetchedElsewhere = true }
        val batch = started(place)
        assertTrue(batch.items.all { it.waitingRetry })
        assertTrue(batch.items.all { it.autoTries == 0 })
        assertTrue(batch.active)
        place.fetchedElsewhere = false
        place.saves = true
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
        assertEquals(3, batch.savedCount)
        assertTrue(batch.finished)
    }

    private fun await(done: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000L
        while (!done() && System.nanoTime() < until) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A long playlist comes in pages, and its sheet can be opened with the first one. */
    @Test
    fun theRestOfAListThatWasStillReadFollows() {
        val place = Place(setOf(2, 5), again = false)
        val batch = started(place)
        batch.growing = true
        batch.follow(songs(4), whole = false)
        batch.follow(songs(6), whole = true)
        await { batch.items.size == 6 && batch.finished }
        assertEquals("each song once, in the order of the list", (1..6).toList(), batch.items.map { it.song.id })
        assertEquals("the download goes on with those that are not there", listOf(1, 3, 4, 6), place.asked)
        assertTrue("the sheet of the whole list is this one", batch.matches(songs(6)))
        assertFalse(batch.growing)
    }

    @Test
    fun aStoppedDownloadKeepsTheRestForLater() {
        val place = Place(emptySet(), again = true)
        val batch = started(place)
        val asked = place.asked.size
        batch.stop()
        batch.follow(songs(5), whole = true)
        await { batch.items.size == 5 }
        assertEquals("the rest is taken in", 5, batch.items.size)
        assertEquals(asked, place.asked.size)
        assertEquals(DownloadBatch.Status.CANCELLED, batch.items.last().status)
    }

    /** They came again by themselves when a failed song was tried again before they had ended. */
    @Test
    fun stoppedSongsStayStoppedWhenAnotherOneIsTriedAgain() {
        val place = Place(emptySet(), again = false).apply {
            answers = ArrayList()
            songsAtOnce = 2
        }
        val batch = started(place)
        fun answer(at: Int) {
            place.answers!![at](false)
            shadowOf(Looper.getMainLooper()).idle()
        }
        answer(0)
        assertEquals(DownloadBatch.Status.FAILED, batch.items[0].status)
        batch.stop()
        batch.retry(batch.items[0])
        answer(1)
        answer(2)
        assertEquals(List(2) { DownloadBatch.Status.CANCELLED }, batch.items.drop(1).map { it.status })
        assertEquals(listOf(1, 2, 3, 1), place.asked)
    }

    /** A song that is taken out of the list does not come back with the songs that are still on their way. */
    @Test
    fun aSongThatIsTakenOutStaysOut() {
        val place = Place(setOf(1), again = false).apply { answers = ArrayList() }
        val batch = started(place)
        batch.remove(batch.items[0], context)
        assertEquals(listOf(1), place.removed)
        assertEquals(DownloadBatch.Status.REMOVED, batch.items[0].status)
        batch.remove(batch.items[1], context)
        assertEquals("it is not there yet", listOf(1), place.removed)
        repeat(2) {
            place.answers!![it](true)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(listOf(2, 3), place.asked)
        assertFalse(batch.active)
        assertEquals("nothing was stopped", DownloadTotals(total = 3, saved = 2, notSaved = 1), batch.totals())
        batch.resume(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the listener asks for it again", listOf(2, 3, 1), place.asked)
    }

    /** The sheet went on saying "Stopped" when all songs of a stopped list were removed. */
    @Test
    fun aStoppedListBeginsAnewWhenItsSongsAreRemoved() {
        val place = Place(setOf(1, 2), again = false).apply { answers = ArrayList() }
        val batch = started(place)
        batch.stop()
        place.answers!!.single()(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, batch.totals().stopped)
        place.there = emptySet()
        var gone = -1
        batch.removeSaved(context) { gone = it }
        await { gone >= 0 }
        assertEquals(DownloadTotals(total = 3, notSaved = 3), batch.totals())
        batch.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("it can be started again", listOf(3, 1), place.asked)
    }

    @Test
    fun aSongIsTakenOutWhileABetterCopyComes() {
        val place = Place(setOf(1, 2, 3), again = false).apply { held = ArrayList() }
        val batch = DownloadBatch(context, place, songs(3)).apply { applySaved(place.there) }
        val item = batch.items.first()
        batch.from(item, "qobuz")
        batch.remove(item, context)
        assertEquals(0, batch.flying)
        place.held!!.single()(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(DownloadBatch.Status.REMOVED, item.status)
        assertEquals(0, batch.flying)
        assertEquals(2, batch.savedCount)
    }

    /** The other list lost the songs until it was looked at again, and then they were loaded a second time. */
    @Test
    fun songsOfAnotherKeptListStay() {
        val place = Place(setOf(1, 2, 3), again = false)
        val batch = started(place)
        place.lists.keep(context, KeptDownloads.PLAYLIST, "other", "Other", "")
        HomeCache.playlistSongs["other"] = songs(1)
        var gone = -1
        batch.removeSaved(context) { gone = it }
        await { gone >= 0 }
        assertEquals(listOf(2, 3), place.removed)
        HomeCache.playlistSongs["other"] = songs(3)
        gone = -1
        batch.removeSaved(context) { gone = it }
        await { gone >= 0 }
        assertEquals("nothing is left to remove", 0, gone)
        assertEquals(listOf(2, 3), place.removed)
    }

    /** The sheet went on calling a list saved whose songs were removed on the Downloads page. */
    @Test
    fun songsRemovedElsewhereCanBeDownloadedAgain() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val place = Place(setOf(1, 2, 3), again = false)
        fun open(): DownloadBatch {
            DownloadPanel.show(place, activity, songs(3))
            return ReflectionHelpers.getField<List<DownloadBatch>>(DownloadPanel, "batches").last()
        }
        val batch = open()
        await { batch.scanned }
        assertEquals(3, batch.savedCount)
        place.there = setOf(2)
        assertTrue("the same list has the same sheet", open() === batch)
        await { batch.savedCount == 1 }
        assertEquals(1, batch.savedCount)
        assertFalse(batch.started)
        batch.start()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(1, 3), place.asked)
        // Saved by themselves meanwhile, for example with "Download" in the song's menu.
        place.there = setOf(1, 2, 3)
        open()
        await { batch.savedCount == 3 }
        assertEquals(3, batch.savedCount)
    }

    @Test
    fun thePlaceIsToldAboutTheSongsThatAreThere() {
        val place = Place(setOf(2), again = false)
        started(place)
        assertEquals(listOf(2), place.chosen)
        assertEquals(listOf(1, 3), place.asked)
    }

    @Test
    fun aSongThatWaitsForItsNextTryTellsWhy() {
        val waiting = started(Place(emptySet(), again = true)).items.first()
        assertEquals("No room", waiting.reason)
    }

    @Test
    fun aSongDownloadedFromAnotherSourceCountsAsSaved() {
        val place = Place(emptySet(), again = true)
        val batch = started(place)
        batch.items.forEach { batch.from(it, "qobuz") }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(1 to "qobuz", 2 to "qobuz", 3 to "qobuz"), place.from)
        assertEquals(3, batch.savedCount)
        assertTrue(batch.finished)
        val asked = place.asked.size
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(1))
        assertEquals("its next try is called off", asked, place.asked.size)
    }

    @Test
    fun aSavedSongKeepsItsFileWhenTheChosenSourceHasNone() {
        val place = Place(setOf(1, 2, 3), again = true).apply { brings = false }
        val batch = DownloadBatch(context, place, songs(3)).apply { applySaved(place.there) }
        val item = batch.items.first()
        batch.from(item, "qobuz")
        assertTrue("it stays saved meanwhile", item.saved)
        assertEquals(DownloadBatch.Status.RUNNING, item.status)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, batch.savedCount)
        assertEquals("No room", item.note)
        assertTrue(batch.finished)
    }

    @Test
    fun aSongOnItsWayChangesToTheChosenSource() {
        val place = Place(setOf(2, 3), again = true).apply { held = ArrayList() }
        val batch = DownloadBatch(context, place, songs(3)).apply { applySaved(place.there) }
        val item = batch.items.first()
        batch.from(item, "youtube")
        batch.from(item, "qobuz")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(1 to "youtube", 1 to "qobuz"), place.from)
        assertEquals(DownloadBatch.Status.RUNNING, item.status)
        place.held!!.last()(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(DownloadBatch.Status.DONE, item.status)
        assertEquals(3, batch.savedCount)
    }

    /** The song started once more from the source that was picked last. */
    @Test
    fun aSongThatChangesItsSourceIsStoppedToo() {
        val place = Place(emptySet(), again = true).apply { held = ArrayList() }
        val batch = DownloadBatch(context, place, songs(3)).apply { applySaved(place.there) }
        val item = batch.items.first()
        batch.from(item, "youtube")
        batch.from(item, "qobuz")
        batch.stop()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(1 to "youtube"), place.from)
        assertFalse(batch.active)
        assertEquals(DownloadBatch.Status.QUEUED, item.status)
    }

    private fun refused(code: Int, text: String = "") =
        DownloadStep.Refused("qobuz", PluginHostError.PluginReported("qobuz", PluginError(code = code, message = text)))

    /** The lossless sources were asked for the whole list once more, although they had answered for most of it. */
    @Test
    fun losslessCopiesAreAskedForWhereASourceGaveNoAnswer() {
        val place = Place(emptySet(), again = true).apply {
            saves = true
            lossless = "Qobuz"
            refusals = { id -> listOf(if (id == 2) refused(ErrorCode.ERROR_RATE_LIMITED) else refused(ErrorCode.ERROR_NOT_FOUND)) }
        }
        val batch = started(place)
        await { place.upgrades.isNotEmpty() && batch.finished }
        assertEquals(listOf(2), place.upgrades)
        assertEquals("nothing is left to offer", 0, batch.upgradeOffer)
    }

    @Test
    fun aSongIsTriedAgainByItselfUnlessEverySourceSaidNo() {
        val url = "song:tried"
        fun again(vararg steps: DownloadStep.Refused): Boolean {
            DownloadActivity.running(url)
            steps.forEach { DownloadActivity.step(url, it) }
            return PhonePlace.worthAnotherTry(context, url)
        }
        assertTrue("nobody was asked", again())
        assertTrue(again(refused(ErrorCode.ERROR_NETWORK)))
        assertTrue("it says so in its text", again(refused(ErrorCode.ERROR_NOT_FOUND, "Rate limit reached")))
        assertFalse(again(refused(ErrorCode.ERROR_RATE_LIMITED), refused(ErrorCode.ERROR_NOT_FOUND)))
    }

    /** A list that was not started stays so when its picked song is stopped. */
    @Test
    fun stoppingAPickedSongLeavesTheListAsItWas() {
        val place = Place(emptySet(), again = true).apply { held = ArrayList() }
        val batch = DownloadBatch(context, place, songs(3)).apply { applySaved(place.there) }
        val item = batch.items.first()
        batch.from(item, "qobuz")
        batch.stop()
        assertTrue(batch.stopping || !batch.active)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(batch.active)
        assertEquals(DownloadBatch.Status.QUEUED, item.status)
        assertEquals(DownloadTotals(total = 3, notSaved = 3), batch.totals())
    }

    @Test
    fun theSheetCountsEachSongOnce() {
        val batch = started(Place(setOf(2), again = false))
        assertEquals(DownloadTotals(total = 3, saved = 1, failed = 2), batch.totals())
        assertEquals(1f / 3f, batch.share(), 0.001f)
        val stages = batch.items.map(batch::stageOf)
        assertEquals(listOf(SongStage.FAILED, SongStage.SAVED, SongStage.FAILED), stages)
        assertEquals(2, stages.count { DownloadFilter.FAILED.takes(it, null) })
        assertEquals("a file without a record is neither", 0, stages.count { DownloadFilter.LOSSLESS.takes(it, null) || DownloadFilter.LOSSY.takes(it, null) })
    }

    /** CD audio in a 96 kHz file is lossless all the same; a lossless file made from lossy audio is not. */
    @Test
    fun aFileIsLossyOnlyWhenItsAudioIs() {
        fun file(verdict: LosslessVerdict.Kind) =
            DownloadSources.Source("qobuz", "Qobuz", "flac", "flac", 24, 96_000, 0, lossless = true, savedAt = 0L, verdict = verdict.name)
        for (kind in listOf(LosslessVerdict.Kind.VERIFIED, LosslessVerdict.Kind.HIRES_VERIFIED, LosslessVerdict.Kind.UPSAMPLED, LosslessVerdict.Kind.PADDED)) {
            assertTrue("$kind", DownloadFilter.LOSSLESS.takes(SongStage.SAVED, file(kind)))
            assertFalse("$kind", DownloadFilter.LOSSY.takes(SongStage.SAVED, file(kind)))
        }
        assertTrue(DownloadFilter.LOSSY.takes(SongStage.SAVED, file(LosslessVerdict.Kind.LOSSY_SOURCE)))
        assertFalse(DownloadFilter.LOSSLESS.takes(SongStage.SAVED, file(LosslessVerdict.Kind.LOSSY_SOURCE)))
    }

    /** The share of a song stays while its file is stored, and begins anew with another source. */
    @Test
    fun aSongIsStillCompleteWhileItIsStored() {
        val board = DownloadBoard()
        board.running("song")
        board.work("song", DownloadBoard.Work.From("Tidal", lossless = true))
        board.progress("song", 1f)
        board.work("song", DownloadBoard.Work.Saving)
        assertEquals(DownloadBoard.Row(DownloadBoard.Phase.RUNNING, 1f, DownloadBoard.Work.Saving), board.row("song").value)
        board.work("song", DownloadBoard.Work.From("Qobuz"))
        assertEquals(-1f, board.row("song").value?.progress)
    }

    /** Each step of a transfer used to count all songs of the list anew, which an open sheet of thousands shows. */
    @Test
    fun theProgressOfASongDoesNotCountTheListAnew() {
        val place = Place(emptySet(), again = true).apply { held = ArrayList() }
        val batch = DownloadBatch(context, place, songs(3)).apply { applySaved(place.there) }
        val url = batch.items.first().url
        batch.from(batch.items.first(), "qobuz")
        place.board.running(url)
        var counted = 0
        val totals = derivedStateOf {
            counted++
            batch.totals()
        }
        assertEquals(1, totals.value.running)
        place.board.progress(url, 0.6f)
        assertEquals(1, totals.value.running)
        assertEquals(1, counted)
        assertEquals(0.2f, batch.share(), 0.001f)
    }

    /** A source that is asked again later makes its song wait, and the sheet names the one that is ready first. */
    @Test
    fun songsThatWaitForTheirSourceAreToldFromThoseThatArrive() {
        val place = Place(emptySet(), again = true).apply { held = ArrayList() }
        val batch = DownloadBatch(context, place, songs(3)).apply { applySaved(place.there) }
        for ((n, item) in batch.items.take(2).withIndex()) {
            batch.from(item, "qobuz")
            place.board.running(item.url)
            place.board.work(item.url, DownloadBoard.Work.Waiting("Source $n", untilMs = 2_000L - n))
        }
        assertEquals(DownloadTotals(total = 3, waiting = 2, notSaved = 1, resting = DownloadBoard.Work.Waiting("Source 1", 1_999L)), batch.totals())
        place.board.work(batch.items[0].url, DownloadBoard.Work.From("Source 0"))
        val totals = batch.totals()
        assertEquals(1, totals.running)
        assertEquals("another song is on its way", null, totals.resting)
        // Neither a song in line nor one without a connection is downloading at the moment.
        place.board.step(batch.items[0].url, DownloadStep.Offline)
        assertEquals(0 to 2, batch.totals().run { running to waiting })
        place.board.step(batch.items[0].url, DownloadStep.InLine())
        assertEquals(0 to 2, batch.totals().run { running to waiting })
    }
}
