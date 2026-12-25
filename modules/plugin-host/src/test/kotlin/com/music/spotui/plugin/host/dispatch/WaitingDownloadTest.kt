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
package com.music.spotui.plugin.host.dispatch

import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.PluginContract.ErrorCode
import com.music.spotui.plugin.api.v1.AudioMetadata
import com.music.spotui.plugin.api.v1.DownloadRequest
import com.music.spotui.plugin.api.v1.IDownloadCallback
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.conditions.DeviceConditions
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.registry.ProviderCandidate
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Downloads that wait for a source without an answer, and the order in which they ask their sources. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaitingDownloadTest {
    private val lossless = PluginContract.Quality.LOSSLESS
    private val monochrome = ProviderDefaults.MONOCHROME_ID
    private val arcod = ProviderDefaults.ARCOD_ID
    private val saavn = ProviderDefaults.JIOSAAVN_ID
    private val youTube = ProviderDefaults.YOUTUBE_ID

    private val asked = CopyOnWriteArrayList<String>()
    private val steps = CopyOnWriteArrayList<DownloadStep>()
    private val device = FakeDeviceConditionsProvider()
    private lateinit var staging: File

    @Before
    fun setUp() {
        staging = Files.createTempDirectory("waiting").toFile()
    }

    @After
    fun tearDown() {
        staging.deleteRecursively()
    }

    /** What a source answers: an error code of the plugin API with a text and a wait, or a file. */
    private class Answer(val code: Int = 0, val text: String = "", val waitMs: Long = 0L, val sentBytes: Int = 0)

    private val file = Answer()
    private val absent = Answer(ErrorCode.ERROR_NOT_FOUND, "No such song")

    /** A source that gives [answers] one after the other and repeats the last one. */
    private fun source(id: String, vararg answers: Answer, answer: (song: String) -> Answer? = { null }) = object : BuiltInProvider {
        private var next = 0
        override val providerId = id
        override val displayName = id
        override val capabilities = setOf(ProviderCapability.DOWNLOAD)
        override val defaultPriority = 0
        override suspend fun canDownload(track: TrackDescriptor) = true
        override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback): PluginHostResult<Unit> {
            asked += id
            val answer = answer(request.track.spotishitTrackId) ?: answers[minOf(next++, answers.lastIndex)]
            if (answer.sentBytes > 0) FileOutputStream(request.targetFd!!.fileDescriptor).write(ByteArray(answer.sentBytes))
            if (answer !== file) return PluginHostResult.Failure(reported(id, answer.code, answer.text, answer.waitMs))
            FileOutputStream(request.targetFd!!.fileDescriptor).apply {
                write(id.toByteArray())
                flush()
            }
            callback.onCompleted(request.requestId, AudioMetadata(mimeType = "audio/flac", lossless = id != youTube && id != saavn))
            return PluginHostResult.Success(Unit)
        }
    }

    private lateinit var registry: ProviderRegistry

    /** A dispatcher whose sources stand in the order given, at the tier [tier]. */
    private fun dispatcher(
        vararg sources: BuiltInProvider,
        tier: String = lossless,
        patience: DownloadPatienceLimits = DownloadPatienceLimits(busyMs = 2_000L, failingMs = 400L, retryMs = 100L, offlineMs = 5_000L),
    ): PluginDispatcher {
        val catalog = PluginCatalog(FakePluginDiscoverySource(emptyList())).apply { refresh() }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage())
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.DOWNLOAD, sources.map { it.providerId }, tier)
        }
        registry = ProviderRegistry(catalog, trust, ordering, sources.toList())
        return PluginDispatcher(
            registry = registry,
            bindingManager = PluginBindingManager(
                connector = FakePluginServiceConnector(),
                trustStore = trust,
                observerFanOut = PlaybackObserverFanOut(),
                deviceConditionsProvider = device,
                mainThreadGuard = MainThreadGuard { false },
            ),
            trustStore = trust,
            catalog = catalog,
            deviceConditionsProvider = device,
            downloadPatience = patience,
            downloadPace = DownloadPace(pauseMs = 0L),
        )
    }

    private fun PluginDispatcher.load(song: String = "t1", only: String? = null, tier: String = lossless) = runBlocking {
        request(song, only, tier)
    }

    private suspend fun PluginDispatcher.request(
        song: String, only: String? = null, tier: String = lossless, busy: BusySources = BusySources.AWAITED,
    ) = startDownload(TrackDescriptor(song), staging, tier, only, busy = busy, onStep = { steps += it })

    /** Three songs of a list, and those for Google Drive besides, reached the same sources at the same moment. */
    @Test
    fun theSourcesAreAskedForOneSongAtATime() = runBlocking {
        val atWork = AtomicInteger()
        val most = AtomicInteger()
        val slow = source(monochrome, file) { _ ->
            most.accumulateAndGet(atWork.incrementAndGet(), ::maxOf)
            Thread.sleep(30L)
            atWork.decrementAndGet()
            null
        }
        val dispatcher = dispatcher(slow, source(youTube, file))
        val songs = (1..6).map { async(Dispatchers.IO) { dispatcher.request("t$it", busy = BusySources.entries[it % 3]) } }.awaitAll()
        assertEquals(List(6) { monochrome }, songs.map { it.getOrNull()?.providerId })
        assertEquals(1, most.get())
        assertTrue("the others say that they wait", steps.count { it is DownloadStep.InLine } in 1..5)
    }

    /** One slow song of one source kept all others waiting, also those that another source could have sent. */
    @Test
    fun songsOfDifferentSourcesComeAtTheSameTime() = runBlocking {
        val dispatcher = dispatcher(
            source(monochrome, file) { song -> if (song == "slow") null.also { Thread.sleep(800L) } else absent },
            source(arcod, file),
        )
        val slow = async(Dispatchers.IO) { dispatcher.request("slow", only = monochrome) }
        delay(50L)
        assertEquals(arcod, withTimeout(500L) { dispatcher.request("t2", only = arcod) }.getOrNull()?.providerId)
        assertEquals(monochrome, slow.await().getOrNull()?.providerId)
    }

    /** What the line of one source lets through: when each of [songs] was asked for, in milliseconds. */
    private fun times(lines: SourceLines, source: ProviderCandidate, songs: Int, workMs: Long = 0L): List<Long> = runBlocking {
        val from = System.nanoTime()
        (1..songs).map {
            async(Dispatchers.IO) {
                delay(it * 5L)
                lines.inLine(source, { left, slow -> steps += if (left == null) DownloadStep.InLine("$slow") else DownloadStep.Offline }) {
                    ((System.nanoTime() - from) / 1_000_000).also { delay(workMs) }
                }
            }
        }.awaitAll().sorted()
    }

    @Test
    fun aSourceServesTwoSongsAtOnceUntilItRefusesOne() {
        dispatcher(source(monochrome, file))
        val lines = SourceLines(registry, DownloadPace(slowMs = 60_000L, pauseMs = 100L, longestPauseMs = 150L))
        val source = external("plugin.shared")
        val quick = times(lines, source, 4, workMs = 200L)
        assertTrue("two at once: $quick", quick[1] < 150L && quick[2] in 190L..390L && quick[3] in 190L..390L)
        assertFalse(lines.congested(source))

        lines.refused(source)
        steps.clear()
        val slow = times(lines, source, 3)
        assertTrue("a pause between them: $slow", slow[1] - slow[0] >= 95L && slow[2] - slow[1] >= 95L)
        assertTrue("$steps", DownloadStep.Offline in steps && DownloadStep.InLine("true") in steps)
        assertTrue("the last one has just gone", lines.congested(source))

        lines.refused(source)
        val slower = times(lines, source, 2)
        assertTrue("a longer pause: $slower", slower[1] - slower[0] >= 145L)
        repeat(2 * DownloadPace.CALM_ANSWERS) { lines.answered(source) }
        val calm = times(lines, source, 2)
        assertTrue("shorter again: $calm", calm[1] - calm[0] in 30L..120L)
    }

    /** Songs that stood in line before the source refused one kept the places of their list, while other sources had nothing to do. */
    @Test
    fun theWholeLineIsToldWhenTheSourceBecomesSlow() = runBlocking {
        dispatcher(source(monochrome, file))
        val lines = SourceLines(registry, DownloadPace(pauseMs = 100L))
        val source = external("plugin.shared")
        val told = CopyOnWriteArrayList<Int>()
        val songs = (1..5).map { song ->
            launch(Dispatchers.IO) {
                delay(song * 20L)
                lines.inLine(source, { _, slow -> if (slow) told += song }) { awaitCancellation() }
            }
        }
        delay(300L)
        assertEquals(emptyList<Int>(), told)
        lines.refused(source)
        withTimeout(2_000L) { while (told.toSet().size < 3) delay(5L) }
        assertEquals(setOf(3, 4, 5), told.toSet())
        songs.reversed().forEach { it.cancelAndJoin() }
        assertEquals("the line goes on", 1, times(lines, source, 1).size)
    }

    /** A song that the listener asks for by itself waited behind every song of a long list. */
    @Test
    fun aSongThatIsAskedForByItselfStandsBeforeThoseOfLists() = runBlocking {
        dispatcher(source(monochrome, file))
        val lines = SourceLines(registry, DownloadPace())
        val source = external("plugin.account", hostAccounts = listOf("spotify"))
        val served = CopyOnWriteArrayList<Int>()
        val songs = (1..6).map { song ->
            launch(Dispatchers.IO) {
                delay(song * 40L)
                lines.inLine(source, { _, _ -> }, alone = song == 6) {
                    served += song
                    delay(if (song == 1) 500L else 1L)
                }
            }
        }
        withTimeout(5_000L) { songs.forEach { it.join() } }
        assertEquals(listOf(1, 2, 6, 3, 4, 5), served)
    }

    @Test
    fun nobodyWaitsForAPlaceAtASourceThatRests() {
        dispatcher(source(monochrome, file))
        val lines = SourceLines(registry, DownloadPace(pauseMs = 5_000L))
        val source = external("plugin.shared")
        lines.refused(source)
        times(lines, source, 1)
        registry.recordRateLimitCooldown(source.id, 60_000L)
        assertTrue(times(lines, source, 3).all { it < 1_000L })
    }

    @Test
    fun aSourceWithTheListenersAccountServesOneSongAtATime() {
        dispatcher(source(monochrome, file))
        val lines = SourceLines(registry, DownloadPace())
        val times = times(lines, external("plugin.account", hostAccounts = listOf("spotify")), 2, workMs = 200L)
        assertTrue("$times", times[1] - times[0] >= 190L)
    }

    private fun external(id: String, hostAccounts: List<String> = emptyList()) =
        ProviderCandidate.External(TestPluginFixtures.discoveredPlugin(id).copy(hostAccounts = hostAccounts), null, 0)

    @Test
    fun aSongThatWaitsForItsSourceLeavesItsTurnToTheOthers() = runBlocking {
        val busy = Answer(ErrorCode.ERROR_RATE_LIMITED, "Slow down", waitMs = 1_000L)
        val dispatcher = dispatcher(source(monochrome, busy, file), source(arcod, file) { song -> absent.takeIf { song == "t1" } })
        val waiting = async(Dispatchers.IO) { dispatcher.request("t1") }
        withTimeout(5_000L) { while (steps.none { it is DownloadStep.Waiting }) delay(5L) }
        assertEquals(arcod, withTimeout(800L) { dispatcher.request("t2") }.getOrNull()?.providerId)
        assertTrue(waiting.isActive)
        assertEquals(monochrome, waiting.await().getOrNull()?.providerId)
    }

    /** The Wi-Fi was gone for eight seconds, and the song came from YouTube although the source before it has it. */
    @Test
    fun aSourceThatWasAskedWithoutAConnectionIsAskedAgain() = runBlocking {
        for (answer in listOf(Answer(ErrorCode.ERROR_NETWORK, "Failed to connect"), absent)) {
            val offline = source(monochrome, answer, file) { _ -> null.also { if (asked.size == 1) device.update(DeviceConditions(isConnected = false)) } }
            val dispatcher = dispatcher(offline, source(youTube, file))
            val song = async(Dispatchers.IO) { dispatcher.request("t1") }
            withTimeout(5_000L) { while (DownloadStep.Offline !in steps) delay(5L) }
            delay(100L)
            assertEquals("nothing else is asked meanwhile", listOf(monochrome), asked)
            device.update(DeviceConditions(isConnected = true))
            assertEquals(monochrome, withTimeout(5_000L) { song.await() }.getOrNull()?.providerId)
            assertEquals(listOf(monochrome, monochrome), asked)
            asked.clear()
            steps.clear()
        }
    }

    /** A song whose lossless file had arrived stood in line behind the next one, for sources that are not asked any more. */
    @Test
    fun aSongThatHasItsFileDoesNotGetInLineAgain() = runBlocking {
        val dispatcher = dispatcher(
            source(monochrome, file) { song -> null.also { if (song == "t2") Thread.sleep(600L) } },
            source(saavn, file),
            source(youTube, file),
        )
        val first = async(Dispatchers.IO) {
            dispatcher.startDownload(TrackDescriptor("t1"), staging, lossless, busy = BusySources.AWAITED, rank = { DownloadRank(1L, best = false) })
        }
        delay(5L)
        val second = async(Dispatchers.IO) { dispatcher.request("t2") }
        assertEquals(monochrome, withTimeout(400L) { first.await() }.getOrNull()?.providerId)
        assertEquals(monochrome, second.await().getOrNull()?.providerId)
    }

    /** A source stumbled over the last bytes of its own file, and the whole song was fetched again and again. */
    @Test
    fun aFileThatBreaksOffAtTheSamePlaceIsFetchedTwiceAtMost() = runBlocking {
        val broken = Answer(ErrorCode.ERROR_NETWORK, "Sample beyond the end", sentBytes = 900)
        val dispatcher = dispatcher(source(monochrome, broken), source(youTube, file))
        assertEquals(youTube, dispatcher.request("t1").getOrNull()?.providerId)
        assertEquals(listOf(monochrome, monochrome, youTube), asked)
        // So the search for a lossless copy that follows a list leaves it out.
        assertTrue(steps.filterIsInstance<DownloadStep.Refused>().last().error.tellsNoFile)
    }

    @Test
    fun aFileThatBreaksOffAtAnotherPlaceIsFetchedAgain() = runBlocking {
        fun broken(bytes: Int) = Answer(ErrorCode.ERROR_NETWORK, "Connection reset", sentBytes = bytes)
        val dispatcher = dispatcher(source(monochrome, broken(900), broken(400), file), source(youTube, file))
        assertEquals(monochrome, dispatcher.request("t1").getOrNull()?.providerId)
        assertEquals(listOf(monochrome, monochrome, monochrome), asked)
    }

    @Test
    fun aPhoneThatStaysWithoutAConnectionIsNotWaitedForWithoutEnd() = runBlocking {
        val broken = Answer(ErrorCode.ERROR_NETWORK, "Failed to connect")
        val dispatcher = dispatcher(source(monochrome, file, broken), patience = DownloadPatienceLimits(offlineMs = 100L))
        dispatcher.request("t1")
        device.update(DeviceConditions(isConnected = false))
        assertTrue(withTimeout(5_000L) { dispatcher.request("t2") } is PluginHostResult.Failure)
        assertEquals(listOf(monochrome, monochrome), asked)
        assertEquals(1, steps.count { it is DownloadStep.Offline })
    }

    /** Android does not name every network as one with internet access, although the sources answer there. */
    @Test
    fun aPhoneThatNeverNamedAConnectionIsNotWaitedFor() = runBlocking {
        device.update(DeviceConditions(isConnected = false))
        val dispatcher = dispatcher(source(monochrome, absent), source(youTube, file))
        assertEquals(youTube, withTimeout(5_000L) { dispatcher.request("t1") }.getOrNull()?.providerId)
        assertTrue(steps.none { it is DownloadStep.Offline })
    }

    @Test
    fun aSongThatIsStoppedInLineLeavesTheOthersAlone() = runBlocking {
        val dispatcher = dispatcher(source(monochrome, file) { _ -> Thread.sleep(150L).let { null } })
        val first = async(Dispatchers.IO) { dispatcher.request("t1") }
        delay(50L)
        launch(Dispatchers.IO) { dispatcher.request("t2") }.also { delay(30L) }.cancelAndJoin()
        assertEquals(monochrome, first.await().getOrNull()?.providerId)
        assertEquals(monochrome, dispatcher.request("t3").getOrNull()?.providerId)
        assertEquals(2, asked.size)
    }

    /** Every song that begins to play stops the transfers that nobody waits for. Their half files stayed on the phone. */
    @Test
    fun aTransferThatIsStoppedLeavesNoFile() = runBlocking {
        val endless = object : BuiltInProvider by source(monochrome, file) {
            override suspend fun startDownload(request: DownloadRequest, callback: IDownloadCallback): PluginHostResult<Unit> {
                FileOutputStream(request.targetFd!!.fileDescriptor).write(ByteArray(900))
                callback.onProgress(request.requestId, 900L, 90_000L)
                return PluginHostResult.Success(Unit)
            }
        }
        val transfer = launch(Dispatchers.IO) { dispatcher(endless).request("t1") }
        withTimeout(5_000L) { while (staging.listFiles().orEmpty().none { it.length() == 900L }) delay(5L) }
        transfer.cancelAndJoin()
        assertEquals(emptyList<String>(), staging.list().orEmpty().toList())
    }

    /** A song that is stopped while its file is being checked leaves nothing either. */
    @Test
    fun aFileThatIsBeingCheckedIsDeletedWhenItsSongIsStopped() = runBlocking {
        for (step in listOf("verify", "rank")) {
            val dispatcher = dispatcher(source(monochrome, file))
            var checked = false
            val transfer = launch(Dispatchers.IO) {
                dispatcher.startDownload(
                    TrackDescriptor("t1"), staging, lossless, busy = BusySources.AWAITED,
                    verify = { if (step == "verify") awaitCancellation().also { checked = true } else null },
                    rank = { awaitCancellation().also { checked = true } },
                )
            }
            withTimeout(5_000L) { while (staging.listFiles().orEmpty().none { it.length() > 0L }) delay(5L) }
            delay(50L)
            transfer.cancelAndJoin()
            assertFalse(checked)
            assertEquals(step, emptyList<String>(), staging.list().orEmpty().toList())
        }
    }

    /** Songs that nobody waits for used to ask a source as fast as it answered, until it asked for a pause. */
    @Test
    fun downloadsThatNobodyWaitsForTakeTurnsAtASource() = runBlocking {
        val dispatcher = dispatcher(source(monochrome, absent), source(youTube, file)).apply { backgroundSpacingMs = 200L }
        fun ms(busy: BusySources) = measureTimeMillis { runBlocking { repeat(3) { dispatcher.request("$busy$it", busy = busy) } } }
        assertTrue("the listener's own are not held back", ms(BusySources.AWAITED) < 200L)
        assertTrue(ms(BusySources.REPORTED) >= 400L)
    }

    @Test
    fun aBusyLosslessSourceIsWaitedForBeforeYouTubeIsAsked() {
        val dispatcher = dispatcher(
            source(monochrome, Answer(ErrorCode.ERROR_RATE_LIMITED, "Slow down", waitMs = 150L), file),
            source(youTube, file),
        )
        assertEquals(monochrome, dispatcher.load().getOrNull()?.providerId)
        assertEquals(listOf(monochrome, monochrome), asked)
        val waiting = steps.filterIsInstance<DownloadStep.Waiting>().single()
        assertEquals(monochrome, waiting.providerId)
    }

    @Test
    fun anotherLosslessSourceIsAskedWhileOneRests() {
        val dispatcher = dispatcher(source(monochrome, file), source(arcod, file), source(youTube, file))
        registry.recordRateLimitCooldown(monochrome, 60_000L)
        assertEquals(arcod, dispatcher.load().getOrNull()?.providerId)
        assertEquals(listOf(arcod), asked)
    }

    @Test
    fun aSourceThatRestsForTooLongIsNotWaitedFor() {
        val dispatcher = dispatcher(source(monochrome, file), source(youTube, file))
        registry.recordRateLimitCooldown(monochrome, 60_000L)
        assertEquals(youTube, dispatcher.load().getOrNull()?.providerId)
        assertEquals(listOf(youTube), asked)
        assertTrue(steps.none { it is DownloadStep.Waiting })
    }

    @Test
    fun youTubeComesAfterEveryOtherSourceAtLossless() {
        val dispatcher = dispatcher(source(youTube, file), source(saavn, file), source(monochrome, absent))
        assertEquals(saavn, dispatcher.load().getOrNull()?.providerId)
        assertEquals(listOf(monochrome, saavn), asked)
    }

    @Test
    fun atHighTheOrderOfTheListenerCounts() {
        val high = PluginContract.Quality.HIGH
        val dispatcher = dispatcher(source(youTube, file), source(saavn, file), tier = high)
        assertEquals(youTube, dispatcher.load(tier = high).getOrNull()?.providerId)
        assertEquals(listOf(youTube), asked)
    }

    @Test
    fun aSourceThatFailsIsTriedAgainOnlyForAShortTime() {
        val broken = Answer(ErrorCode.ERROR_UNKNOWN, "Search failed with HTTP 500")
        val dispatcher = dispatcher(source(monochrome, broken), source(youTube, file))
        assertEquals(youTube, dispatcher.load().getOrNull()?.providerId)
        val first = asked.count { it == monochrome }
        assertTrue("asked $first times", first in 2..5)
        // The next song asks it in passing and does not wait for it again.
        asked.clear()
        assertEquals(youTube, dispatcher.load("t2").getOrNull()?.providerId)
        assertEquals(listOf(monochrome, youTube), asked)
    }

    /** A source that words its rate limit as another error was asked every 15 seconds for ten minutes. */
    @Test
    fun aSourceThatNamesNoRestIsAskedLessAndLessOften() {
        val worded = Answer(ErrorCode.ERROR_UNKNOWN, "HTTP 429 Too Many Requests")
        val patience = DownloadPatienceLimits(busyMs = 1_600L, failingMs = 400L, retryMs = 40L)
        val dispatcher = dispatcher(source(monochrome, worded), source(youTube, file), patience = patience)
        val tookMs = measureTimeMillis { assertEquals(youTube, dispatcher.load().getOrNull()?.providerId) }
        val times = asked.count { it == monochrome }
        assertTrue("asked $times times", times in 5..9)
        assertTrue("the whole patience is used: $tookMs", tookMs >= patience.busyMs)
    }

    @Test
    fun aSourceWithoutTheSongIsAskedOnce() {
        val dispatcher = dispatcher(source(monochrome, absent), source(arcod, absent), source(youTube, file))
        assertEquals(youTube, dispatcher.load().getOrNull()?.providerId)
        assertEquals(listOf(monochrome, arcod, youTube), asked)
        assertEquals(listOf(monochrome, arcod), steps.filterIsInstance<DownloadStep.Refused>().map { it.providerId })
    }

    @Test
    fun nothingIsWaitedForWithoutAConnection() {
        device.update(DeviceConditions(isConnected = false))
        val dispatcher = dispatcher(source(monochrome, Answer(ErrorCode.ERROR_NETWORK, "No connection")), source(youTube, absent))
        assertTrue(dispatcher.load().isFailure)
        assertEquals(listOf(monochrome, youTube), asked)
    }

    @Test
    fun aChosenSourceIsWaitedForAndAskedAnywayAfterAVeryLongRest() {
        val dispatcher = dispatcher(source(monochrome, file), source(youTube, file))
        registry.recordRateLimitCooldown(monochrome, 200L)
        assertEquals(monochrome, dispatcher.load(only = monochrome).getOrNull()?.providerId)
        assertEquals(1, steps.count { it is DownloadStep.Waiting })
        registry.recordRateLimitCooldown(monochrome, 3_600_000L)
        assertEquals(monochrome, dispatcher.load("t2", only = monochrome).getOrNull()?.providerId)
        assertEquals(listOf(monochrome, monochrome), asked)
    }

    @Test
    fun withoutWaitingTheNextSourceFollowsAtOnce() = runBlocking {
        val dispatcher = dispatcher(
            source(monochrome, Answer(ErrorCode.ERROR_RATE_LIMITED, "Slow down", waitMs = 150L), file),
            source(youTube, file),
        )
        assertEquals(youTube, dispatcher.startDownload(TrackDescriptor("t1"), staging, lossless).getOrNull()?.providerId)
        assertEquals(listOf(monochrome, youTube), asked)
    }

    /** A source that rests every few songs was given up ten minutes after its first rest, although it had sent files since. */
    @Test
    fun aSourceThatSentAFileSinceIsWaitedForAgain() {
        val busy = Answer(ErrorCode.ERROR_RATE_LIMITED, "Slow down", waitMs = 150L)
        val dispatcher = dispatcher(
            source(monochrome, busy, file, busy, file),
            source(youTube, file),
            patience = DownloadPatienceLimits(busyMs = 600L, failingMs = 400L, retryMs = 100L),
        )
        assertEquals(monochrome, dispatcher.load().getOrNull()?.providerId)
        Thread.sleep(600L)
        assertEquals(monochrome, dispatcher.load("t2").getOrNull()?.providerId)
    }

    /** A song that its source failed for was asked for again without end while that source answered for the other songs of the list. */
    @Test
    fun aSongIsNotWaitedForWithoutEndWhileTheOthersGetAnswers() {
        val broken = Answer(ErrorCode.ERROR_UNKNOWN, "Search failed with HTTP 500")
        for (others in listOf(absent, file)) {
            val dispatcher = dispatcher(source(monochrome, broken) { song -> others.takeIf { song != "t1" } }, source(youTube, file))
            val song = runBlocking {
                val list = launch(Dispatchers.IO) {
                    while (true) {
                        dispatcher.request("other")
                        delay(20L)
                    }
                }
                withTimeoutOrNull(3_000L) { dispatcher.request("t1") }.also { list.cancelAndJoin() }
            }
            assertEquals(youTube, song?.getOrNull()?.providerId)
        }
    }

    /** An answer about another song, whose turn comes as the first one begins to wait, ended that wait. */
    @Test
    fun aSongWaitsForItsSourceAlsoWhenThatAnswersForAnotherOne() = runBlocking {
        val busy = Answer(ErrorCode.ERROR_RATE_LIMITED, "Slow down", waitMs = 150L)
        val others = CopyOnWriteArrayList<Deferred<PluginHostResult<DownloadOutcome>>>()
        val scope = CoroutineScope(Dispatchers.IO)
        lateinit var dispatcher: PluginDispatcher
        dispatcher = dispatcher(
            source(monochrome, busy, file) { song -> absent.takeIf { song == "other" } },
            source(arcod, absent) { song ->
                // Another song gets in line while the sources are asked for the first one.
                if (song == "t1" && others.isEmpty()) {
                    others += scope.async { dispatcher.request("other", only = monochrome) }
                    Thread.sleep(50L)
                }
                null
            },
            source(youTube, file),
        )
        assertEquals(monochrome, withContext(Dispatchers.IO) { dispatcher.request("t1") }.getOrNull()?.providerId)
        assertTrue("the other song is not there", others.awaitAll().single().isFailure)
    }

    /** The time without a connection counted as silence of the source, which was then given up at its first failure. */
    @Test
    fun aSourceKeepsItsPatienceWhileThePhoneIsOffline() {
        val broken = Answer(ErrorCode.ERROR_UNKNOWN, "Search failed with HTTP 500")
        val dispatcher = dispatcher(
            source(monochrome, Answer(ErrorCode.ERROR_NETWORK, "No connection"), broken, file),
            source(youTube, absent, file),
            patience = DownloadPatienceLimits(busyMs = 2_000L, failingMs = 400L, retryMs = 100L, offlineMs = 50L),
        )
        device.update(DeviceConditions(isConnected = false))
        assertTrue(dispatcher.load().isFailure)
        Thread.sleep(500L)
        device.update(DeviceConditions())
        assertEquals(monochrome, dispatcher.load().getOrNull()?.providerId)
    }
}
