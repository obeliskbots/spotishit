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
import com.music.spotui.plugin.api.v1.MatchResult
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginDiscoverySource
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.FakeServiceBindingHandle
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.binding.MainThreadGuard
import com.music.spotui.plugin.host.binding.PluginBindingManager
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.registry.BuiltInProvider
import com.music.spotui.plugin.host.registry.InMemoryProviderOrderingStorage
import com.music.spotui.plugin.host.registry.PlaybackClaim
import com.music.spotui.plugin.host.registry.ProviderCapability
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.host.registry.ProviderOrderingStore
import com.music.spotui.plugin.host.registry.ProviderRegistry
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * A source that refuses the sign-in after a long time stands in front of a good one. A tap waits for
 * it as long as the delay before the next source is asked, and not at all once its refusals are
 * known. Where a source answers late, all times are a twentieth of those in the application ([ms]);
 * tests in which every source answers at once use the real ones, which no busy computer uses up.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefusedSignInTest {

    /** What a fixture source does with a song: it answers after a time, or never until the test ends. */
    private sealed interface Answer {
        class Refuses(val afterMs: Long) : Answer
        class RefusesWhen(val told: CountDownLatch) : Answer
        class Fails(val afterMs: Long) : Answer
        class Plays(val afterMs: Long) : Answer
        data object Hangs : Answer
    }

    private val asked = CopyOnWriteArrayList<String>()
    private val end = CountDownLatch(1)
    private var nowMs = 1_000_000L

    /** What each source does; a test may change it between two songs. */
    private val answers = HashMap<String, () -> Answer>()

    private fun ms(real: Long): Long = real / 20L

    private inner class DirectSource : BuiltInProvider {
        override val providerId = ProviderDefaults.DIRECT_ID
        override val displayName = "Direct"
        override val capabilities = setOf(ProviderCapability.STREAM)
        override suspend fun claimPlayback(track: TrackDescriptor): PluginHostResult<PlaybackClaim> {
            asked += "$providerId:${track.title}"
            return PluginHostResult.Success(PlaybackClaim(providerId))
        }
    }

    private fun binder(id: String) = ExampleTonePluginFixtureBinder(
        pluginId = id,
        matchResultOverride = { MatchResult(matched = true, confidence = 100) },
        streamResultOverride = { track, _ ->
            asked += "$id:${track.title}"
            when (val answer = answers.getValue(id)()) {
                is Answer.Refuses -> {
                    end.await(answer.afterMs, TimeUnit.MILLISECONDS)
                    refused()
                }
                is Answer.RefusesWhen -> {
                    // A song that wrongly waits for this answer runs into the time limit of the test.
                    answer.told.await(LIMIT_MS, TimeUnit.MILLISECONDS)
                    refused()
                }
                is Answer.Fails -> {
                    end.await(answer.afterMs, TimeUnit.MILLISECONDS)
                    StreamResult(
                        status = PluginContract.StreamStatus.ERROR,
                        error = PluginError(PluginContract.ErrorCode.ERROR_NETWORK, "HTTP 500"),
                    )
                }
                is Answer.Plays -> {
                    end.await(answer.afterMs, TimeUnit.MILLISECONDS)
                    stream(id)
                }
                Answer.Hangs -> {
                    end.await(LIMIT_MS, TimeUnit.MILLISECONDS)
                    stream(id)
                }
            }
        },
    )

    private fun refused() = StreamResult(
        status = PluginContract.StreamStatus.ERROR,
        error = PluginError(PluginContract.ErrorCode.ERROR_AUTH_REQUIRED, "The session was refused"),
    )

    private fun stream(id: String) = StreamResult(
        status = PluginContract.StreamStatus.OK,
        transportType = PluginContract.TransportType.URL,
        streamUrl = "https://example.invalid/$id",
    )

    private fun track(name: String) =
        TrackDescriptor(name, title = name, spotifyTrackId = name.padEnd(22, 'x'), preferredQuality = PluginContract.Quality.HIGH)

    private val short = HostTimeoutConfig(
        extensionHedgeDelayMs = ms(2_000L), slowRefusalMs = ms(3_000L), longRefusalMs = ms(6_000L), resolveStreamTimeoutMs = LIMIT_MS,
    )

    /** Runs [block] with the sources [order]; "direct" is the built-in one. */
    private fun run(vararg order: String, times: HostTimeoutConfig = short, block: suspend (PluginDispatcher) -> Unit) = runBlocking {
        val plugins = order.filter { it != ProviderDefaults.DIRECT_ID }.map { TestPluginFixtures.discoveredPlugin(it) }
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            for (plugin in plugins) approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector().apply {
            for (plugin in plugins) register(plugin.componentName) { FakeServiceBindingHandle(binder(plugin.pluginId)) }
        }
        val ordering = ProviderOrderingStore(InMemoryProviderOrderingStorage()).apply {
            setProviderOrder(ProviderCapability.STREAM, order.toList())
        }
        val builtIns = if (ProviderDefaults.DIRECT_ID in order) listOf(DirectSource()) else emptyList()
        val conditions = FakeDeviceConditionsProvider()
        val catalog = PluginCatalog(FakePluginDiscoverySource(plugins)).apply { refresh() }
        val fanOut = PlaybackObserverFanOut()
        PluginBindingManager(connector, trust, fanOut, conditions, mainThreadGuard = MainThreadGuard { false }).use { manager ->
            val registry = ProviderRegistry(catalog, trust, ordering, builtInProviders = builtIns)
            val dispatcher = PluginDispatcher(
                registry, manager, trust, catalog, conditions,
                timeoutConfig = times,
                clockMs = { nowMs },
            )
            dispatcher.maxParallelLookups = 2
            try {
                withTimeout(LIMIT_MS / 2) { block(dispatcher) }
            } finally {
                end.countDown()
            }
        }
        fanOut.close()
    }

    private class Tap(val source: String?, val tookMs: Long)

    private suspend fun PluginDispatcher.tap(name: String, isCurrent: () -> Boolean = { true }): Tap {
        val started = System.nanoTime()
        val played = resolvePlayback(track(name), interactiveTap = true, isCurrent = isCurrent).getOrNull()
        return Tap(played?.providerId, (System.nanoTime() - started) / 1_000_000L)
    }

    /** Waits until a refusal that came after the song played was noted. */
    private suspend fun PluginDispatcher.awaitHold(id: String) {
        while (backgroundHoldRemainingMs(id) <= 0L) delay(5L)
    }

    /** Waits until a refusal that came after the song played was counted. */
    private suspend fun PluginDispatcher.awaitRefusal(id: String) {
        val memory = ReflectionHelpers.getField<SourceMemory>(this, "memory")
        while (!memory.refusedSignIn(id)) delay(5L)
    }

    private fun askedFor(name: String) = asked.filter { it.endsWith(":$name") }.map { it.substringBefore(':') }

    @Test
    fun aRefusingSourceCostsItsHeadStartOnceAndNothingAfterwards() = run(REFUSING, GOOD) { dispatcher ->
        val refusals = List(2) { CountDownLatch(1) }
        answers[REFUSING] = { Answer.RefusesWhen(refusals[0]) }
        answers[GOOD] = { Answer.Plays(ms(1_000L)) }
        // The delay of the battery saving modes.
        dispatcher.hedgeDelayOverride = { ms(6_000L) }

        // The refusal comes only later, so the song did not wait for it.
        val first = dispatcher.tap("One")
        assertEquals(GOOD, first.source)
        assertTrue("the first song took ${first.tookMs} ms", first.tookMs >= ms(6_000L))
        refusals[0].countDown()
        dispatcher.awaitRefusal(REFUSING)

        // The second song is asked for at both at once: the good source would never get its turn otherwise.
        answers[REFUSING] = { Answer.RefusesWhen(refusals[1]) }
        dispatcher.hedgeDelayOverride = { NEVER_MS }
        assertEquals(GOOD, dispatcher.tap("Two").source)

        // After the second refusal it is asked last, which means not at all here.
        refusals[1].countDown()
        dispatcher.awaitHold(REFUSING)
        val third = dispatcher.tap("Three")
        assertEquals(GOOD, third.source)
        assertEquals(listOf(GOOD), askedFor("Three"))
    }

    @Test
    fun aRefusalOnEveryAccountCountsOnceAndTheNextSourceIsAskedBesideTheSecondAccount() = run(REFUSING, GOOD) { dispatcher ->
        val second = CountDownLatch(1)
        answers[REFUSING] = { if (askedFor("One").count { it == REFUSING } == 1) Answer.Refuses(ms(14_000L)) else Answer.RefusesWhen(second) }
        answers[GOOD] = { Answer.Plays(ms(1_000L)) }
        dispatcher.hedgeDelayOverride = { NEVER_MS }
        var account = "a"
        dispatcher.accountRefusalRedirect = { _, tried ->
            tried += account
            listOf("a", "b").firstOrNull { it !in tried }?.also { account = it } != null
        }

        // The second account has not answered yet when the good source plays.
        val tap = dispatcher.tap("One")

        assertEquals(GOOD, tap.source)
        assertEquals(listOf(REFUSING, REFUSING, GOOD), askedFor("One").sortedByDescending { it })
        second.countDown()
        dispatcher.awaitRefusal(REFUSING)
        assertEquals("one song is one refusal", 0L, dispatcher.backgroundHoldRemainingMs(REFUSING))
    }

    @Test
    fun directPlaysWhileTheSourceBeforeItIsAskedOnAnotherAccount() = run(REFUSING, ProviderDefaults.DIRECT_ID) { dispatcher ->
        val second = CountDownLatch(1)
        answers[REFUSING] = { if (askedFor("One").size == 1) Answer.Refuses(ms(14_000L)) else Answer.RefusesWhen(second) }
        var moved = false
        dispatcher.accountRefusalRedirect = { _, _ -> !moved.also { moved = true } }

        // Without a time limit for the sources before it, Direct plays only because of the first refusal.
        assertEquals(ProviderDefaults.DIRECT_ID, dispatcher.tap("One").source)

        // The next song does not wait for a source that refused like that, after a long time.
        delay(ms(7_000L))
        second.countDown()
        dispatcher.awaitRefusal(REFUSING)
        answers[REFUSING] = { Answer.Hangs }
        assertEquals(ProviderDefaults.DIRECT_ID, dispatcher.tap("Two").source)
    }

    @Test
    fun aQuickRefusalOfOneSongKeepsTheOrder() = run(REFUSING, GOOD, times = REAL_TIMES) { dispatcher ->
        answers[REFUSING] = { Answer.Refuses(0L) }
        answers[GOOD] = { Answer.Plays(0L) }
        assertEquals(GOOD, dispatcher.tap("One").source)

        answers[REFUSING] = { Answer.Plays(ms(1_000L)) }
        assertEquals("one refusal says little", REFUSING, dispatcher.tap("Two").source)
        assertEquals(listOf(REFUSING), askedFor("Two"))
        answers[REFUSING] = { Answer.Refuses(0L) }
        assertEquals(GOOD, dispatcher.tap("Three").source)
        assertFalse("a served song starts the count anew", dispatcher.isKnownUnavailable(REFUSING, track("Four")))
    }

    @Test
    fun aSourceThatRefusesTheSignInIsAskedFirstAgainAfterAWhileOrWithAnotherAccount() = run(REFUSING, GOOD, times = REAL_TIMES) { dispatcher ->
        answers[REFUSING] = { Answer.Refuses(0L) }
        answers[GOOD] = { Answer.Plays(0L) }
        dispatcher.tap("One")
        dispatcher.tap("Two")
        assertTrue(dispatcher.isKnownUnavailable(REFUSING, track("Three")))
        // Background requests leave it alone meanwhile.
        dispatcher.resolvePlayback(track("Ahead"), interactiveTap = false)
        assertEquals(listOf(GOOD), askedFor("Ahead"))

        nowMs += SourceMemory.SIGN_IN_HOLD_MS + 1L
        answers[REFUSING] = { Answer.Plays(0L) }
        assertEquals(REFUSING, dispatcher.tap("Three").source)

        answers[REFUSING] = { Answer.Refuses(0L) }
        dispatcher.tap("Four")
        dispatcher.tap("Five")
        assertEquals(listOf(GOOD), dispatcher.tap("Six").let { askedFor("Six") })
        dispatcher.forgetTrackMisses(REFUSING)
        answers[REFUSING] = { Answer.Plays(0L) }
        assertEquals(REFUSING, dispatcher.tap("Four").source)
    }

    @Test
    fun aRefusingSourceIsStillAskedWhenNoOtherCanPlayTheSong() = run(REFUSING, GOOD, times = REAL_TIMES) { dispatcher ->
        answers[REFUSING] = { Answer.Refuses(0L) }
        answers[GOOD] = { Answer.Plays(0L) }
        dispatcher.tap("One")
        dispatcher.tap("Two")

        answers[GOOD] = { Answer.Fails(0L) }
        answers[REFUSING] = { Answer.Plays(0L) }
        assertEquals(REFUSING, dispatcher.tap("Three").source)
        assertEquals(listOf(GOOD, REFUSING), askedFor("Three"))
    }

    @Test
    fun theOnlySourceAndAPinnedOneAreAskedAgainAfterARefusal() = run(REFUSING, times = REAL_TIMES) { dispatcher ->
        answers[REFUSING] = { Answer.Refuses(0L) }
        repeat(3) { assertNull(dispatcher.tap("One").source) }
        assertEquals(3, askedFor("One").size)
        answers[REFUSING] = { Answer.Plays(0L) }
        val pinned = dispatcher.resolvePlayback(track("Two"), pinnedProviderId = REFUSING).getOrNull()
        assertEquals(REFUSING, pinned?.providerId)
    }

    @Test
    fun aTapThatFollowsTheOrderExactlyKeepsItButDoesNotRepeatTheRefusalOfASong() = run(REFUSING, GOOD, times = REAL_TIMES) { dispatcher ->
        answers[REFUSING] = { Answer.Refuses(0L) }
        answers[GOOD] = { Answer.Plays(0L) }
        dispatcher.strictOrder = { true }
        dispatcher.tap("One")
        dispatcher.tap("Two")
        dispatcher.tap("Three")
        assertEquals(listOf(REFUSING, GOOD), askedFor("Three"))
        dispatcher.tap("Three")
        assertEquals(listOf(REFUSING, GOOD, GOOD), askedFor("Three"))
    }

    @Test
    fun theNextStartOfASongGoesOnWithTheSourcesThatDidNotFail() = run(FAILING, HANGING, GOOD, times = REAL_TIMES) { dispatcher ->
        answers[FAILING] = { Answer.Fails(0L) }
        answers[HANGING] = { Answer.Hangs }
        answers[GOOD] = { Answer.Plays(0L) }
        dispatcher.strictOrder = { true }
        val progress = dispatcher.tapProgress
        val start = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch { dispatcher.tap("One") }
        while (HANGING !in askedFor("One")) delay(5L)
        assertEquals("asked, failed, asked", progress + 3, dispatcher.tapProgress)
        start.cancel()
        dispatcher.startGivenUp()

        assertEquals(GOOD, dispatcher.tap("One").source)
        assertEquals(listOf(FAILING, HANGING, GOOD), askedFor("One"))

        // Once the song is heard, and for every other song, the order is the listener's.
        dispatcher.forgetGivenUpStarts()
        answers[HANGING] = { Answer.Plays(0L) }
        assertEquals(HANGING, dispatcher.tap("One").source)
        assertEquals(listOf(FAILING, HANGING, GOOD, FAILING, HANGING), askedFor("One"))
    }

    @Test
    fun aLateAnswerForAnotherSongIsNoProgress() = run(REFUSING, GOOD) { dispatcher ->
        answers[REFUSING] = { Answer.Refuses(ms(6_000L)) }
        answers[GOOD] = { Answer.Plays(0L) }
        dispatcher.tap("One", isCurrent = { "Two" !in asked.map { it.substringAfter(':') } })
        val progress = dispatcher.tapProgress
        asked += "$GOOD:Two"
        delay(ms(8_000L))
        assertEquals(progress, dispatcher.tapProgress)
    }

    private companion object {
        const val REFUSING = "plugin.refusing"
        const val FAILING = "plugin.failing"
        const val HANGING = "plugin.hanging"
        const val GOOD = "plugin.good"

        /** A delay that no test waits for, and the longest time that anything in a test may take. */
        const val NEVER_MS = 1_000_000L
        const val LIMIT_MS = 60_000L

        val REAL_TIMES = HostTimeoutConfig(extensionHedgeDelayMs = 2_000L)
    }
}
