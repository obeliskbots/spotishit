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
package com.music.spotui.plugin.host.binding

import android.os.DeadObjectException
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.IPlaybackObserver
import com.music.spotui.plugin.host.conditions.DeviceConditions
import kotlinx.coroutines.withTimeout
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.TrackDescriptor
import com.music.spotui.plugin.host.ExampleTonePluginFixtureBinder
import com.music.spotui.plugin.host.FakeDeviceConditionsProvider
import com.music.spotui.plugin.host.FakePluginServiceConnector
import com.music.spotui.plugin.host.FakeServiceBindingHandle
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BindingManagerTest {

    @Test
    fun conditionsAreInitializedThenPushedAndPriorityCanChangeWithoutRebinding() = runBlocking {
        val base = TestPluginFixtures.exampleToneDiscovered()
        val connect = PluginContract.Capability.CAP_CONNECT_DEVICES
        val plugin = base.copy(apiVersion = 2, capabilities = base.capabilities or connect)
        val trust = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val fixture = ExampleTonePluginFixtureBinder(extraCapabilities = connect)
        val connector = FakePluginServiceConnector().apply {
            register(plugin.componentName) { FakeServiceBindingHandle(fixture) }
        }
        val conditions = FakeDeviceConditionsProvider()
        PluginBindingManager(connector, trust, PlaybackObserverFanOut(), conditions,
            mainThreadGuard = MainThreadGuard { false }).use { manager ->
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            assertTrue(fixture.lastHostConfig!!.getBoolean(PluginContract.ExtraKeys.HOST_PRELOAD_ENABLED))
            conditions.update(DeviceConditions(preloadEnabled = false))
            withTimeout(2_000) { while (fixture.receivedConditions.isEmpty()) delay(10) }
            assertFalse(fixture.receivedConditions.last().getBoolean(PluginContract.ExtraKeys.HOST_PRELOAD_ENABLED))
            manager.notifyHostAuthenticationChanged("spotify", 0, signedOut = true)
            assertEquals("spotify", fixture.lastAuthChange?.first)
            assertTrue(fixture.lastAuthChange?.second?.getBoolean(PluginContract.ExtraKeys.AUTH_SIGNED_OUT) == true)
            fixture.lastHostCallback!!.notifyDefaultPriorityChanged(200)
            assertEquals(200, manager.getCachedPluginInfo(plugin.pluginId)?.defaultPriority)
            manager.unbind(plugin.pluginId)
            fixture.lastHostCallback!!.notifyDefaultPriorityChanged(300)
            assertEquals(200, manager.getCachedPluginInfo(plugin.pluginId)?.defaultPriority)
        }
    }

    @Test
    fun lazyBindsOnlyOnFirstUseAndRefusesUnapproved() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage())
        val connector = FakePluginServiceConnector()
        val fixture = ExampleTonePluginFixtureBinder()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(fixture) }

        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            mainThreadGuard = MainThreadGuard { false },
        )

        try {
            // Unapproved plugin is never bound.
            val unapproved = manager.execute(plugin, "matchTrack", 1_000L) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1")))
            }
            assertTrue(unapproved is PluginHostResult.Failure)
            assertTrue(unapproved.errorOrNull() is PluginHostError.NotApproved)
            assertEquals(0, connector.bindCalls[plugin.componentName] ?: 0)
            assertFalse(manager.isBound(plugin.pluginId))

            // Approve plugin -> first call triggers lazy bind.
            trustStore.approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
            val ok = manager.execute(plugin, "matchTrack", 2_000L) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1", title = "Song")))
            }
            assertTrue(ok is PluginHostResult.Success)
            assertEquals(1, connector.bindCalls[plugin.componentName])
            assertTrue(manager.isBound(plugin.pluginId))
        } finally {
            manager.close()
        }
    }

    @Test
    fun enforcesMainThreadGuard() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()) }

        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            mainThreadGuard = MainThreadGuard { true },
        )
        try {
            val res = manager.execute(plugin, "matchTrack", 1_000L) {
                PluginHostResult.Success(Unit)
            }
            assertTrue(res.errorOrNull() is PluginHostError.MainThreadForbidden)
        } finally {
            manager.close()
        }
    }

    @Test
    fun unbindsAfterIdleTimeoutAndEnforcesCallTimeout() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector()
        lateinit var lastHandle: FakeServiceBindingHandle
        val slowFixture = ExampleTonePluginFixtureBinder(matchDelayMs = 100L)
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(slowFixture).also { lastHandle = it }
        }

        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 100L),
            mainThreadGuard = MainThreadGuard { false },
        )

        try {
            val timedOut = manager.execute(plugin, "matchTrack", timeoutMs = 25L) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1")))
            }
            assertTrue(timedOut.errorOrNull() is PluginHostError.Timeout)
            assertTrue(manager.isBound(plugin.pluginId))

            withTimeout(2_000L) {
                while (!slowFixture.shutdownCalled || lastHandle.unbindCount == 0) delay(10L)
            }
            assertFalse(manager.isBound(plugin.pluginId))
            // The session is marked unbound when its teardown starts; the connection is
            // released a moment later on a release thread.
            withTimeout(2_000L) { while (lastHandle.unbindCount < 1) delay(10L) }
            assertTrue(slowFixture.shutdownCalled)
        } finally {
            manager.close()
        }
    }

    @Test
    fun idleSessionIsToldToRestOnceAndStaysBound() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector()
        lateinit var handle: FakeServiceBindingHandle
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()).also { handle = it }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, idleRestAfterMs = 50L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            // A call that is still running is no idle time.
            manager.execute(plugin, "matchTrack", 2_000L) {
                Thread.sleep(150L)
                assertEquals(0, handle.restCount)
                PluginHostResult.Success(Unit)
            }
            withTimeout(2_000L) { while (handle.restCount == 0) delay(10L) }
            delay(150L)
            assertEquals(1, handle.restCount)
            assertTrue(manager.isBound(plugin.pluginId))
            assertEquals(0, handle.unbindCount)

            // The next call begins a new idle time.
            manager.execute(plugin, "matchTrack", 2_000L) { PluginHostResult.Success(Unit) }
            withTimeout(2_000L) { while (handle.restCount == 1) delay(10L) }
        } finally {
            manager.close()
        }
    }

    @Test
    fun aSessionThatOnlyAStreamHoldsRestsAsWell() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector()
        lateinit var handle: FakeServiceBindingHandle
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()).also { handle = it }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, idleRestAfterMs = 50L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val stream = manager.holdLease(plugin.pluginId)
            manager.execute(plugin, "resolveStream", 2_000L) { PluginHostResult.Success(Unit) }
            withTimeout(2_000L) { while (handle.restCount == 0) delay(10L) }
            delay(150L)
            assertEquals(1, handle.restCount)

            // Not while a call runs, even when another one has just ended.
            manager.execute(plugin, "matchTrack", 2_000L) {
                runBlocking { manager.execute(plugin, "getSettingsSchema", 2_000L) { PluginHostResult.Success(Unit) } }
                Thread.sleep(150L)
                assertEquals(1, handle.restCount)
                PluginHostResult.Success(Unit)
            }
            withTimeout(2_000L) { while (handle.restCount == 1) delay(10L) }

            // The end of the stream begins the idle window, which has a rest of its own.
            stream.close()
            withTimeout(2_000L) { while (handle.restCount == 2) delay(10L) }
            assertTrue(manager.isBound(plugin.pluginId))

            // A call that its process did not survive does not count as running in the next one.
            manager.execute<Unit>(plugin, "matchTrack", 2_000L) { throw DeadObjectException() }
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            manager.holdLease(plugin.pluginId).use {
                manager.execute(plugin, "resolveStream", 2_000L) { PluginHostResult.Success(Unit) }
                withTimeout(2_000L) { while (handle.restCount == 0) delay(10L) }
            }
        } finally {
            manager.close()
        }
    }

    @Test
    fun idlePolicyShortensTheWindowForAnIdleSession() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector()
        lateinit var lastHandle: FakeServiceBindingHandle
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()).also { lastHandle = it }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // The default window keeps the session bound.
            delay(200L)
            assertTrue(manager.isBound(plugin.pluginId))

            // A shorter window applied later counts the time already spent idle.
            manager.idleUnbindPolicy = { 100L }
            manager.refreshIdleUnbind()
            withTimeout(2_000L) {
                while (manager.isBound(plugin.pluginId)) delay(10L)
            }
            // The session is marked unbound when its teardown starts; the connection is
            // released a moment later on a release thread.
            withTimeout(2_000L) { while (lastHandle.unbindCount < 1) delay(10L) }

            // A policy that returns null keeps the configured window for a new session.
            manager.idleUnbindPolicy = { null }
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            delay(200L)
            assertTrue(manager.isBound(plugin.pluginId))
        } finally {
            manager.close()
        }
    }

    /** An extension that was started for the lyrics of a song stayed for a minute after each song. */
    @Test
    fun anExtensionThatOnlyRanErrandsClosesSooner() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), windowMs = 60_000L)
        manager.errandIdleMs = 150L
        suspend fun call(operation: String) =
            assertTrue(manager.execute(plugin, operation, timeoutMs = 1_000L) { PluginHostResult.Success(Unit) } is PluginHostResult.Success)
        try {
            call("fetchLyrics")
            awaitUnbound(manager, plugin.pluginId)

            // A stream keeps its extension, whatever else is asked of it, until its process has ended.
            call("startDownload")
            call("resolveStream")
            call("fetchLyrics")
            delay(500L)
            assertTrue(manager.isBound(plugin.pluginId))
            manager.unbind(plugin.pluginId)
            call("fetchLyrics")
            awaitUnbound(manager, plugin.pluginId)
        } finally {
            manager.close()
        }
    }

    @Test
    fun callsThatDoNotCountAsUseLeaveTheIdleWindowRunning() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), windowMs = 300L)
        try {
            suspend fun call(counts: Boolean) = manager.execute(
                plugin, "prefetchHints", timeoutMs = 1_000L, onlyIfBound = !counts, extendsIdle = counts,
            ) { PluginHostResult.Success(Unit) }

            // Calls that count as use keep the session bound past the window.
            assertTrue(call(counts = true) is PluginHostResult.Success)
            repeat(10) {
                delay(60L)
                assertTrue(call(counts = true) is PluginHostResult.Success)
            }
            assertTrue(manager.isBound(plugin.pluginId))

            // Calls that do not count leave the window running, so the session closes on time,
            // and once it is closed they do not bind it again.
            val started = System.nanoTime()
            while (manager.isBound(plugin.pluginId) && System.nanoTime() - started < 2_000_000_000L) {
                call(counts = false)
                delay(40L)
            }
            assertFalse(manager.isBound(plugin.pluginId))
            assertTrue((System.nanoTime() - started) / 1_000_000L < 1_000L)
            assertTrue(call(counts = false).errorOrNull() is PluginHostError.BindingFailed)
            assertFalse(manager.isBound(plugin.pluginId))
        } finally {
            manager.close()
        }
    }

    /** A manager whose idle window is [windowMs], with a bind counter on the returned connector. */
    private fun shortIdleManager(
        plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin,
        fanOut: PlaybackObserverFanOut,
        windowMs: Long,
    ): Pair<PluginBindingManager, FakePluginServiceConnector> {
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()) }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = windowMs),
            mainThreadGuard = MainThreadGuard { false },
        )
        return manager to connector
    }

    private suspend fun awaitUnbound(manager: PluginBindingManager, pluginId: String) {
        withTimeout(2_000L) { while (manager.isBound(pluginId)) delay(10L) }
    }

    @Test
    fun heldLeaseKeepsAnIdleSessionBoundUntilItIsClosed() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 100L)
        try {
            // A download holds a lease while the extension writes the file between progress
            // callbacks; the idle window must not end the session during that time.
            val lease = manager.holdLease(plugin.pluginId)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            delay(400L)
            assertTrue(manager.isBound(plugin.pluginId))
            lease.close()
            lease.close()
            awaitUnbound(manager, plugin.pluginId)
        } finally {
            manager.close()
        }
    }

    /** An update waits for the song that the old version still sends, but not without end. */
    @Test
    fun aSessionInUseIsUnboundOnceItIsAtRestOrTheTimeIsUp() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 60_000L)
        try {
            val song = manager.holdLease(plugin.pluginId)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val update = async(Dispatchers.Default) { manager.unbindAtRest(plugin.pluginId, 30_000L) }
            delay(200L)
            assertTrue("the song is still sent", manager.isBound(plugin.pluginId))
            song.close()
            withTimeout(5_000L) { update.await() }
            assertFalse(manager.isBound(plugin.pluginId))

            manager.holdLease(plugin.pluginId).use {
                assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
                withTimeout(5_000L) { manager.unbindAtRest(plugin.pluginId, 100L) }
                assertFalse(manager.isBound(plugin.pluginId))
            }
        } finally {
            manager.close()
        }
    }

    @Test
    fun leaseWithATimeLimitIsReleasedWhenTheLimitPasses() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 100L)
        try {
            // A stream source that is never closed must not keep the extension bound for ever.
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val lease = manager.holdLease(plugin.pluginId, maxHoldMs = 300L)
            delay(200L)
            assertTrue(manager.isBound(plugin.pluginId))
            awaitUnbound(manager, plugin.pluginId)
            lease.close()
        } finally {
            manager.close()
        }
    }

    @Test
    fun leaseFromAnEarlierSessionDoesNotReleaseTheNextSession() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 100L)
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val stale = manager.holdLease(plugin.pluginId)
            manager.unbind(plugin.pluginId)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val current = manager.holdLease(plugin.pluginId)
            stale.close()
            delay(400L)
            assertTrue(manager.isBound(plugin.pluginId))
            current.close()
            awaitUnbound(manager, plugin.pluginId)
        } finally {
            manager.close()
        }
    }

    @Test
    fun idleCloseReadsTheWindowAgainWhenItEnds() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 60_000L)
        try {
            // The window is short when the session goes idle (an extension that has not served
            // playback yet) and becomes the full window before it ends (its first stream was
            // recorded after the call returned). The session stays bound.
            var serving = false
            manager.idleUnbindPolicy = { if (serving) null else 150L }
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            serving = true
            delay(500L)
            assertTrue(manager.isBound(plugin.pluginId))
            serving = false
            manager.refreshIdleUnbind()
            awaitUnbound(manager, plugin.pluginId)
        } finally {
            manager.close()
        }
    }

    @Test
    fun subscribedPlaybackObserverKeepsItsExtensionBound() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val fanOut = PlaybackObserverFanOut()
        val (manager, _) = shortIdleManager(plugin, fanOut, 100L)
        val observer = object : IPlaybackObserver.Stub() {
            override fun onPlaybackStateChanged(snapshot: PlaybackSnapshot?) {}
            override fun onPositionDiscontinuity(newPositionMs: Long, durationMs: Long) {}
            override fun onQueueChanged(queueUris: MutableList<String>?, currentIndex: Int) {}
            override fun onAudioRenderingChanged(isRenderingLocally: Boolean, providerId: String?) {}
        }
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            fanOut.register(plugin.pluginId, observer)
            delay(450L)
            assertTrue(manager.isBound(plugin.pluginId))
            fanOut.unregister(plugin.pluginId)
            awaitUnbound(manager, plugin.pluginId)
        } finally {
            manager.close()
            fanOut.close()
        }
    }

    @Test
    fun callStartedWhenTheIdleWindowEndsKeepsItsSession() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, connector) = shortIdleManager(plugin, PlaybackObserverFanOut(), 60L)
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // Calls keep arriving around the end of each window; every call must find a live
            // session (bound again if the idle close won), never one that is being shut down.
            repeat(20) {
                delay(55L)
                val result = manager.execute(plugin, "matchTrack", 2_000L) { session ->
                    PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t$it")))
                }
                assertTrue(result is PluginHostResult.Success)
            }
            assertTrue(connector.bindCalls[plugin.componentName]!! >= 1)
        } finally {
            manager.close()
        }
    }

    @Test
    fun bindAfterAnIdleCloseWaitsForTheTeardownOfTheEarlierSession() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        // An isolated slot is reused when the same extension binds again, so an unbind of the
        // earlier handle that finished after the new bind would unload the new session. The
        // fake handle's unbind is slow, as an unbind behind a shutdown call can be.
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        var binds = 0
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val number = ++binds
            events += "bind$number"
            val delegate = FakeServiceBindingHandle(ExampleTonePluginFixtureBinder())
            object : ServiceBindingHandle by delegate {
                override fun unbind() {
                    Thread.sleep(300L)
                    events += "unbound$number"
                    delegate.unbind()
                }
            }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // The idle close detaches the session at once and tears it down outside the lock.
            awaitUnbound(manager, plugin.pluginId)
            val result = manager.execute(plugin, "matchTrack", 3_000L) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1")))
            }
            assertTrue(result is PluginHostResult.Success)
            assertEquals(listOf("bind1", "unbound1", "bind2"), events.take(3))
        } finally {
            manager.close()
        }
    }

    /** An extension was updated while it started, and the song that had asked it ended as if the listener had stopped it. */
    @Test
    fun aCallThatWaitsForAnExtensionFailsWhenThatIsClosedMeanwhile() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val starting = java.util.concurrent.CountDownLatch(1)
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            starting.countDown()
            Thread.sleep(200L)
            FakeServiceBindingHandle(ExampleTonePluginFixtureBinder())
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            val call = async(Dispatchers.IO) { manager.execute(plugin, "matchTrack", 3_000L) { PluginHostResult.Success(Unit) } }
            starting.await()
            manager.unbind(plugin.pluginId)
            val error = (call.await() as PluginHostResult.Failure).error
            assertTrue("$error", error is PluginHostError.BindingFailed)
            assertTrue("the next call starts it again", manager.acquireSession(plugin) is PluginHostResult.Success)
        } finally {
            manager.close()
        }
    }

    @Test
    fun deathNoticeOfAnEarlierSessionDoesNotCloseTheCurrentOne() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val handles = mutableListOf<FakeServiceBindingHandle>()
        val recipients = mutableListOf<android.os.IBinder.DeathRecipient>()
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val delegate = FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()).also { handles += it }
            object : ServiceBindingHandle by delegate {
                override fun linkToDeath(recipient: android.os.IBinder.DeathRecipient) {
                    recipients += recipient
                    delegate.linkToDeath(recipient)
                }
            }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            manager.unbind(plugin.pluginId)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // A death notice of the first session that was already being delivered when it was
            // closed arrives after the second session bound.
            recipients[0].binderDied()
            assertTrue(manager.isBound(plugin.pluginId))
            assertEquals(0, handles[1].unbindCount)
        } finally {
            manager.close()
        }
    }

    private fun approvedTrust(plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin) =
        PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }

    @Test
    fun bindAfterAnUnbindThatCancelledABindWaitsUntilTheCancelledBindIsReleased() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        // The first bind is still connecting when an unbind cancels it, and a call starts the
        // next bind at once. Both use the same isolated slot, so the second must not load until
        // the first handle has been released.
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val binds = java.util.concurrent.atomic.AtomicInteger(0)
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val number = binds.incrementAndGet()
            if (number == 1) Thread.sleep(300L)
            events += "bind$number"
            val delegate = FakeServiceBindingHandle(ExampleTonePluginFixtureBinder())
            object : ServiceBindingHandle by delegate {
                override fun unbind() {
                    Thread.sleep(150L)
                    events += "unbound$number"
                    delegate.unbind()
                }
            }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = approvedTrust(plugin),
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            val first = async(Dispatchers.Default) { runCatching { manager.acquireSession(plugin) } }
            withTimeout(2_000L) { while (binds.get() == 0) delay(5L) }
            manager.unbind(plugin.pluginId)
            val result = manager.execute(plugin, "matchTrack", 3_000L) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1")))
            }
            assertTrue(result is PluginHostResult.Success)
            // The handle of the cancelled bind is released, and before the next bind.
            assertEquals(listOf("bind1", "unbound1", "bind2"), events.take(3))
            first.await()
            assertTrue(manager.isBound(plugin.pluginId))
        } finally {
            manager.close()
        }
    }

    @Test
    fun teardownUnbindsAwayFromTheCallersThreadAndEndsWhenUnlinkFails() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val unbindThreads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val binds = java.util.concurrent.atomic.AtomicInteger(0)
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            binds.incrementAndGet()
            val delegate = FakeServiceBindingHandle(ExampleTonePluginFixtureBinder())
            object : ServiceBindingHandle by delegate {
                override fun unlinkToDeath(recipient: android.os.IBinder.DeathRecipient) {
                    throw IllegalStateException("binder already gone")
                }

                override fun unbind() {
                    unbindThreads += Thread.currentThread()
                    delegate.unbind()
                }
            }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = approvedTrust(plugin),
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, initializeTimeoutMs = 10_000L),
            mainThreadGuard = MainThreadGuard { false },
        )
        // A single-thread dispatcher stands in for the main thread of the app.
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val callerThread = caller.submit<Thread> { Thread.currentThread() }.get()
            kotlinx.coroutines.withContext(caller.asCoroutineDispatcher()) {
                manager.unbind(plugin.pluginId)
            }
            assertEquals(1, unbindThreads.size)
            assertTrue(unbindThreads[0] !== callerThread)
            // The failed unlink did not leave the teardown open: the next bind does not wait
            // for the teardown time limit (initialize timeout plus margin, over 10 s here).
            val started = System.nanoTime()
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            assertTrue((System.nanoTime() - started) / 1_000_000L < 5_000L)
            assertEquals(2, binds.get())
        } finally {
            manager.close()
            caller.shutdownNow()
        }
    }

    @Test
    fun streamThatNeedsItsProducerIsHandedToTheBridgeWithoutAnIdleGap() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 60L)
        val bridge = com.music.spotui.plugin.host.media.PluginStreamBridge(
            producerLease = { pluginId, stream, maxHoldMs -> manager.adoptProducerLease(pluginId, stream, maxHoldMs) },
        )
        val pipe = android.os.ParcelFileDescriptor.createReliablePipe()
        try {
            val stream = manager.execute(plugin, "resolveStream", 2_000L) {
                PluginHostResult.Success(
                    com.music.spotui.plugin.api.v1.StreamResult(
                        status = PluginContract.StreamStatus.OK,
                        transportType = PluginContract.TransportType.PIPE_FD,
                        streamFd = pipe[0],
                    ),
                )
            } as PluginHostResult.Success
            // The bridge adopts the stream later than the idle window; the call handed its hold
            // over, so the producer is still bound.
            delay(250L)
            assertTrue(manager.isBound(plugin.pluginId))
            val source = bridge.bridge(plugin.pluginId, stream.value) as PluginHostResult.Success
            delay(250L)
            assertTrue(manager.isBound(plugin.pluginId))
            source.value.close()
            awaitUnbound(manager, plugin.pluginId)
        } finally {
            pipe[1].close()
            manager.close()
        }
    }

    @Test
    fun streamAdoptedAfterItsSessionWasClosedTakesNoHoldOnTheNextSession() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 100L)
        val pipe = android.os.ParcelFileDescriptor.createReliablePipe()
        try {
            val stream = manager.execute(plugin, "resolveStream", 2_000L) {
                PluginHostResult.Success(
                    com.music.spotui.plugin.api.v1.StreamResult(
                        status = PluginContract.StreamStatus.OK,
                        transportType = PluginContract.TransportType.PIPE_FD,
                        streamFd = pipe[0],
                    ),
                )
            } as PluginHostResult.Success
            manager.unbind(plugin.pluginId)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // The producer of the stream is gone with its session; the new session is not held.
            assertEquals(null, manager.adoptProducerLease(plugin.pluginId, stream.value.streamFd!!, 60_000L))
            awaitUnbound(manager, plugin.pluginId)
            assertEquals(null, manager.holdLeaseIfBound(plugin.pluginId, 60_000L))
        } finally {
            pipe[0].close()
            pipe[1].close()
            manager.close()
        }
    }

    @Test
    fun streamWhoseSessionWasReplacedDuringTheCallTakesNoHoldOnTheNextSession() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 60_000L)
        val pipe = android.os.ParcelFileDescriptor.createReliablePipe()
        try {
            // The session that returns the stream is closed and a new one is bound before the
            // call returns, so the call has no hold to hand over.
            val stream = manager.execute(plugin, "resolveStream", 5_000L) {
                runBlocking {
                    manager.unbind(plugin.pluginId)
                    assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
                }
                PluginHostResult.Success(
                    com.music.spotui.plugin.api.v1.StreamResult(
                        status = PluginContract.StreamStatus.OK,
                        transportType = PluginContract.TransportType.PIPE_FD,
                        streamFd = pipe[0],
                    ),
                )
            } as PluginHostResult.Success
            assertTrue(manager.isBound(plugin.pluginId))
            // The new session did not produce the stream and is not held for it.
            assertEquals(null, manager.adoptProducerLease(plugin.pluginId, stream.value.streamFd!!, 60_000L))
        } finally {
            pipe[0].close()
            pipe[1].close()
            manager.close()
        }
    }

    @Test
    fun streamAdoptedAfterItsHandoffExpiredTakesNoHold() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val (manager, _) = shortIdleManager(plugin, PlaybackObserverFanOut(), 60_000L)
        manager.handoffMaxMs = 100L
        val pipe = android.os.ParcelFileDescriptor.createReliablePipe()
        try {
            val stream = manager.execute(plugin, "resolveStream", 2_000L) {
                PluginHostResult.Success(
                    com.music.spotui.plugin.api.v1.StreamResult(
                        status = PluginContract.StreamStatus.OK,
                        transportType = PluginContract.TransportType.PIPE_FD,
                        streamFd = pipe[0],
                    ),
                )
            } as PluginHostResult.Success
            // The handed-over hold ends unadopted; a later session is not held in its place.
            delay(400L)
            manager.unbind(plugin.pluginId)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            assertEquals(null, manager.adoptProducerLease(plugin.pluginId, stream.value.streamFd!!, 60_000L))
        } finally {
            pipe[0].close()
            pipe[1].close()
            manager.close()
        }
    }

    @Test
    fun teardownContinuesWhenTheExtensionShutdownDoesNotReturn() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        // The first session's shutdown blocks until the test ends, as a call into a stuck
        // extension process can. A blocking Binder call cannot be interrupted, so the teardown
        // has to go on without it.
        val release = java.util.concurrent.CountDownLatch(1)
        val shutdownEntered = java.util.concurrent.CountDownLatch(1)
        val handles = java.util.Collections.synchronizedList(mutableListOf<FakeServiceBindingHandle>())
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val fixture = ExampleTonePluginFixtureBinder()
            val root: com.music.spotui.plugin.api.v1.ISpotishitPlugin =
                if (handles.isEmpty()) {
                    object : com.music.spotui.plugin.api.v1.ISpotishitPlugin by fixture {
                        override fun shutdown() {
                            shutdownEntered.countDown()
                            release.await()
                        }
                    }
                } else {
                    fixture
                }
            FakeServiceBindingHandle(root).also { handles += it }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = approvedTrust(plugin),
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, initializeTimeoutMs = 300L),
            mainThreadGuard = MainThreadGuard { false },
        )
        // The unbind runs outside this test's coroutine, so a teardown that never ends fails the
        // check below instead of keeping the test from finishing.
        val outsideJob = kotlinx.coroutines.SupervisorJob()
        val outside = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + outsideJob)
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val started = System.nanoTime()
            val unbound = outside.async { manager.unbind(plugin.pluginId) }
            assertEquals(true, kotlinx.coroutines.withTimeoutOrNull(3_000L) { unbound.await(); true })
            assertTrue((System.nanoTime() - started) / 1_000_000L < 2_000L)
            // The shutdown was sent and was still blocked when the teardown went on.
            assertTrue(shutdownEntered.await(0, java.util.concurrent.TimeUnit.MILLISECONDS))
            assertEquals(1, handles[0].unbindCount)
            // The teardown ended, so the next bind does not wait for its time limit.
            val rebind = System.nanoTime()
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            assertTrue((System.nanoTime() - rebind) / 1_000_000L < 2_000L)
            assertEquals(2, handles.size)
        } finally {
            release.countDown()
            outsideJob.cancel()
            manager.close()
        }
    }

    @Test
    fun shutdownThatReturnsAroundItsDeadlineNeverBlocksTheNextBind() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        // The extension's process hands out the same root on every bind, and each shutdown
        // returns close to the shutdown deadline, on either side of it.
        val shutdownDelayMs = java.util.concurrent.atomic.AtomicLong(0L)
        val shutdowns = java.util.concurrent.atomic.AtomicInteger(0)
        val returned = java.util.concurrent.atomic.AtomicInteger(0)
        val fixture = ExampleTonePluginFixtureBinder()
        val root = object : com.music.spotui.plugin.api.v1.ISpotishitPlugin by fixture {
            override fun shutdown() {
                shutdowns.incrementAndGet()
                Thread.sleep(shutdownDelayMs.get())
                returned.incrementAndGet()
            }
        }
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(root) }
        val manager = manager(
            connector, plugin,
            config = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, initializeTimeoutMs = 100L),
        )
        try {
            for ((round, delayMs) in (80L..120L step 5L).withIndex()) {
                shutdownDelayMs.set(delayMs)
                // The shutdown call clears its mark right after the extension returns, so a bind
                // may be refused for that moment; a mark left behind would refuse it for good.
                withTimeout(3_000L) { while (manager.acquireSession(plugin) !is PluginHostResult.Success) delay(10L) }
                manager.unbind(plugin.pluginId)
                withTimeout(2_000L) { while (returned.get() <= round) delay(5L) }
                // Every shutdown was sent: none was skipped as still running.
                assertEquals(round + 1, shutdowns.get())
            }
            // Once the last shutdown has returned, the same instance binds again.
            withTimeout(3_000L) { while (manager.acquireSession(plugin) !is PluginHostResult.Success) delay(10L) }
        } finally {
            manager.close()
        }
    }

    @Test
    fun foregroundCallJoiningAnOrdinaryBindUsesTheForegroundThreads() = runBlocking {
        // Three extensions hold all ordinary room with calls that do not return; C is not bound.
        val stuck = (0 until 3).map { TestPluginFixtures.discoveredPlugin("busy$it") }
        val c = TestPluginFixtures.discoveredPlugin("coldC")
        val connector = FakePluginServiceConnector()
        (stuck + c).forEach { plugin ->
            connector.register(plugin.componentName) {
                FakeServiceBindingHandle(ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId))
            }
        }
        val manager = manager(
            connector, *(stuck + c).toTypedArray(),
            config = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, getPluginInfoTimeoutMs = 3_000L, initializeTimeoutMs = 3_000L),
        )
        val latch = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            stuck.forEach { assertTrue(manager.acquireSession(it) is PluginHostResult.Success) }
            val ordinary = stuck.flatMap { plugin ->
                (0 until 2).map {
                    async(Dispatchers.Default) {
                        manager.execute(plugin, "matchTrack", 200L, foreground = false) { _ ->
                            entered.incrementAndGet()
                            latch.await()
                            PluginHostResult.Success(1)
                        }
                    }
                }
            }
            withTimeout(2_000L) { while (entered.get() < 6) delay(10L) }
            ordinary.forEach { it.await() }
            // A warm-up starts an ordinary bind of C, which waits for ordinary room.
            val warmUp = async(Dispatchers.Default) { manager.acquireSession(c, foreground = false) }
            delay(200L)
            assertTrue(warmUp.isActive)
            // A tap on C joins that bind and raises it to foreground.
            val started = System.nanoTime()
            val tap = manager.execute(c, "matchTrack", 2_000L, foreground = true) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1")))
            }
            assertTrue(tap is PluginHostResult.Success)
            assertTrue(msSince(started) < 1_500L)
            assertTrue(warmUp.await() is PluginHostResult.Success)
        } finally {
            latch.countDown()
            manager.close()
        }
    }

    private fun msSince(startNanos: Long) = (System.nanoTime() - startNanos) / 1_000_000L

    private fun approvedTrust(vararg plugins: com.music.spotui.plugin.host.discovery.DiscoveredPlugin) =
        PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            plugins.forEach { approvePlugin(it.packageName, it.signingCertSha256, it.capabilities) }
        }

    @Test
    fun teardownsOfStuckExtensionsUseABoundedPoolWhileAnotherExtensionKeepsWorking() = runBlocking {
        // Five extensions whose shutdown never returns, and one that works normally.
        val release = java.util.concurrent.CountDownLatch(1)
        val stuck = (0 until 5).map { TestPluginFixtures.discoveredPlugin("stuck$it") }
        val healthy = TestPluginFixtures.discoveredPlugin("healthy")
        val entered = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val roots = stuck.associate { plugin ->
            val fixture = ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId)
            plugin.pluginId to object : com.music.spotui.plugin.api.v1.ISpotishitPlugin by fixture {
                override fun shutdown() {
                    entered.getOrPut(plugin.pluginId) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                    release.await()
                }
            }
        }
        val connector = FakePluginServiceConnector()
        // A stuck extension's process hands out the same root on every bind.
        stuck.forEach { plugin ->
            connector.register(plugin.componentName) { FakeServiceBindingHandle(roots.getValue(plugin.pluginId)) }
        }
        val healthyHandles = java.util.Collections.synchronizedList(mutableListOf<FakeServiceBindingHandle>())
        connector.register(healthy.componentName) {
            FakeServiceBindingHandle(ExampleTonePluginFixtureBinder(pluginId = healthy.pluginId)).also { healthyHandles += it }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = approvedTrust(*(stuck + healthy).toTypedArray()),
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, initializeTimeoutMs = 300L),
            mainThreadGuard = MainThreadGuard { false },
        )
        val outsideJob = kotlinx.coroutines.SupervisorJob()
        val outside = kotlinx.coroutines.CoroutineScope(Dispatchers.Default + outsideJob)
        try {
            stuck.forEach { assertTrue(manager.acquireSession(it) is PluginHostResult.Success) }
            // Every teardown ends near its deadline although no shutdown returns.
            val started = System.nanoTime()
            val unbinds = stuck.map { plugin -> outside.async { manager.unbind(plugin.pluginId) } }
            assertEquals(true, kotlinx.coroutines.withTimeoutOrNull(5_000L) { unbinds.forEach { it.await() }; true })
            assertTrue(msSince(started) < 3_000L)
            // Only as many shutdowns started as there are shutdown threads (three); the others were
            // withdrawn at their deadline instead of each taking a thread of its own.
            assertEquals(3, entered.values.sumOf { it.get() })
            assertTrue(stuck.all { !manager.isBound(it.pluginId) })

            // The healthy extension binds, answers a playback call and unbinds meanwhile.
            val call = manager.execute(healthy, "matchTrack", 2_000L) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1")))
            }
            assertTrue(call is PluginHostResult.Success)
            val unbound = outside.async { manager.unbind(healthy.pluginId) }
            assertEquals(true, kotlinx.coroutines.withTimeoutOrNull(3_000L) { unbound.await(); true })
            assertEquals(1, healthyHandles.single().unbindCount)

            // An extension whose shutdown is still running is not bound again on the same
            // process, and its shutdown is not sent a second time.
            val blocked = stuck.first { entered[it.pluginId] != null }
            val rebind = manager.acquireSession(blocked)
            assertTrue(rebind is PluginHostResult.Failure)
            assertFalse(manager.isBound(blocked.pluginId))
            assertEquals(1, entered.getValue(blocked.pluginId).get())

            // Once the shutdowns return, the withdrawn ones are not sent later, and the recovered
            // process (the same root) binds again.
            release.countDown()
            withTimeout(3_000L) {
                while (manager.acquireSession(blocked) !is PluginHostResult.Success) delay(20L)
            }
            delay(300L)
            assertEquals(3, entered.values.sumOf { it.get() })
        } finally {
            release.countDown()
            outsideJob.cancel()
            manager.close()
        }
    }

    private fun manager(
        connector: FakePluginServiceConnector,
        vararg plugins: com.music.spotui.plugin.host.discovery.DiscoveredPlugin,
        config: HostTimeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L),
        timerDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default,
    ) = PluginBindingManager(
        connector = connector,
        trustStore = approvedTrust(*plugins),
        observerFanOut = PlaybackObserverFanOut(),
        deviceConditionsProvider = FakeDeviceConditionsProvider(),
        timeoutConfig = config,
        mainThreadGuard = MainThreadGuard { false },
        timerDispatcher = timerDispatcher,
    )

    @Test
    fun bindAboveTheSessionLimitClosesTheLongestIdleExtensionOnly() = runBlocking {
        // A, B and C are bound in that order with a limit of two; A is idle the longest, B holds
        // a lease, and the bind of C must close A and nothing else.
        val a = TestPluginFixtures.discoveredPlugin("limitA")
        val b = TestPluginFixtures.discoveredPlugin("limitB")
        val c = TestPluginFixtures.discoveredPlugin("limitC")
        val d = TestPluginFixtures.discoveredPlugin("limitD")
        val connector = FakePluginServiceConnector()
        listOf(a, b, c, d).forEach { plugin ->
            connector.register(plugin.componentName) {
                FakeServiceBindingHandle(ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId))
            }
        }
        val manager = manager(connector, a, b, c, d)
        manager.boundSessionLimit = 2
        try {
            assertTrue(manager.acquireSession(a) is PluginHostResult.Success)
            delay(20L)
            assertTrue(manager.acquireSession(b) is PluginHostResult.Success)
            val lease = manager.holdLease(b.pluginId)
            delay(20L)
            assertTrue(manager.acquireSession(c) is PluginHostResult.Success)
            awaitUnbound(manager, a.pluginId)
            assertTrue("a held extension stays bound", manager.isBound(b.pluginId))
            assertTrue("the extension just bound stays bound", manager.isBound(c.pluginId))
            // Every other bound extension holds a lease or was just bound: the limit is exceeded
            // rather than closing an extension that is working.
            val leaseC = manager.holdLease(c.pluginId)
            assertTrue(manager.acquireSession(d) is PluginHostResult.Success)
            delay(100L)
            assertTrue(manager.isBound(b.pluginId))
            assertTrue(manager.isBound(c.pluginId))
            assertTrue(manager.isBound(d.pluginId))
            lease.close()
            leaseC.close()
        } finally {
            manager.close()
        }
    }

    @Test
    fun burstsToStuckExtensionsLeaveRoomForForegroundStartsOnOthers() = runBlocking {
        // A and D stop answering; B is bound and warm, C is not bound yet.
        val a = TestPluginFixtures.discoveredPlugin("stuckA")
        val d = TestPluginFixtures.discoveredPlugin("stuckD")
        val b = TestPluginFixtures.discoveredPlugin("warmB")
        val c = TestPluginFixtures.discoveredPlugin("coldC")
        val connector = FakePluginServiceConnector()
        listOf(a, d, b, c).forEach { plugin ->
            connector.register(plugin.componentName) {
                FakeServiceBindingHandle(ExampleTonePluginFixtureBinder(pluginId = plugin.pluginId))
            }
        }
        val manager = manager(connector, a, d, b, c)
        val latch = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        fun stuckCall(plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin, foreground: Boolean) =
            async(Dispatchers.Default) {
                manager.execute(plugin, "matchTrack", 300L, foreground = foreground) { _ ->
                    entered.getOrPut(plugin.pluginId) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                    latch.await()
                    PluginHostResult.Success(1)
                }
            }
        fun enteredFor(plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin) = entered[plugin.pluginId]?.get() ?: 0
        suspend fun match(plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin, foreground: Boolean) =
            manager.execute(plugin, "matchTrack", 2_000L, foreground = foreground) { session ->
                PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t1")))
            }
        try {
            listOf(a, d, b).forEach { assertTrue(manager.acquireSession(it) is PluginHostResult.Success) }
            // Speculative calls take at most two threads per instance, foreground calls one more.
            val speculative = (0 until 4).flatMap { listOf(stuckCall(a, false), stuckCall(d, false)) }
            withTimeout(2_000L) { while (enteredFor(a) < 2 || enteredFor(d) < 2) delay(10L) }
            val foreground = (0 until 4).flatMap { listOf(stuckCall(a, true), stuckCall(d, true)) }
            withTimeout(2_000L) { while (enteredFor(a) < 3 || enteredFor(d) < 3) delay(10L) }
            (speculative + foreground).forEach { call ->
                val result = call.await()
                assertTrue(result is PluginHostResult.Failure && result.error is PluginHostError.Timeout)
            }
            assertEquals(3, enteredFor(a))
            assertEquals(3, enteredFor(d))
            assertEquals(6, manager.outstandingCallCount())

            // Two threads remain for foreground calls: a warm start, a cold start (its bind steps
            // included) and a speculative call to a healthy extension all run.
            var started = System.nanoTime()
            assertTrue(match(b, foreground = true) is PluginHostResult.Success)
            assertTrue(match(c, foreground = true) is PluginHostResult.Success)
            assertTrue(match(b, foreground = false) is PluginHostResult.Success)
            assertTrue(msSince(started) < 1_500L)

            // A pinned start on the stuck extension is not sent while its calls hold its permits.
            started = System.nanoTime()
            val pinned = stuckCall(a, true).await()
            assertTrue(pinned is PluginHostResult.Failure && pinned.error is PluginHostError.Timeout)
            assertTrue(msSince(started) < 1_500L)
            assertEquals(3, enteredFor(a))

            // Once the calls return, their threads and permits are free again.
            latch.countDown()
            withTimeout(2_000L) { while (manager.outstandingCallCount() > 0) delay(10L) }
            assertTrue(match(a, foreground = false) is PluginHostResult.Success)
            assertTrue(match(d, foreground = true) is PluginHostResult.Success)
        } finally {
            latch.countDown()
            manager.close()
        }
    }

    @Test
    fun overdueSearchesDoNotRefuseAStationStart() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()) }
        val manager = manager(connector, plugin)
        val latch = java.util.concurrent.CountDownLatch(1)
        val entered = java.util.concurrent.atomic.AtomicInteger(0)
        val stations = java.util.concurrent.atomic.AtomicInteger(0)
        fun search() = async(Dispatchers.Default) {
            manager.execute(plugin, "searchStations", 300L) { _ ->
                entered.incrementAndGet()
                latch.await()
                PluginHostResult.Success(1)
            }
        }
        try {
            // Two searches started half a second apart, both cancelled by the listener, are still
            // in the extension when their deadlines pass.
            val first = search()
            withTimeout(2_000L) { while (entered.get() < 1) delay(10L) }
            delay(500L)
            val second = search()
            withTimeout(2_000L) { while (entered.get() < 2) delay(10L) }
            first.cancelAndJoin()
            second.cancelAndJoin()
            delay(400L)
            // A third search waits for a permit and is not sent; a station start is.
            val third = search().await()
            assertTrue(third is PluginHostResult.Failure && third.error is PluginHostError.Timeout)
            assertEquals(2, entered.get())
            val station = manager.execute(plugin, "resolveStation", 2_000L) { _ ->
                stations.incrementAndGet()
                PluginHostResult.Success(1)
            }
            assertTrue(station is PluginHostResult.Success)
            assertEquals(1, stations.get())
            latch.countDown()
            withTimeout(2_000L) { while (manager.outstandingCallCount() > 0) delay(10L) }
            assertTrue(search().await() is PluginHostResult.Success)
        } finally {
            latch.countDown()
            manager.close()
        }
    }

    @Test
    fun resultReadyWhenTheCallerIsCancelledIsClosedAndADeliveredOneStaysOpen() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()) }
        val manager = manager(connector, plugin)
        val callerThread = java.util.concurrent.Executors.newSingleThreadExecutor()
        val caller = callerThread.asCoroutineDispatcher()
        val entered = java.util.concurrent.CountDownLatch(1)
        val proceed = java.util.concurrent.CountDownLatch(1)
        val paused = java.util.concurrent.CountDownLatch(1)
        val pipe = android.os.ParcelFileDescriptor.createPipe()
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val job = kotlinx.coroutines.CoroutineScope(caller).async {
                manager.execute(plugin, "resolveStream", 5_000L) { _ ->
                    entered.countDown()
                    proceed.await()
                    PluginHostResult.Success(pipe[0])
                }
            }
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            // The caller's dispatcher is held, the result becomes ready, then the caller is
            // cancelled before it could receive the result.
            callerThread.execute { paused.await() }
            proceed.countDown()
            withTimeout(2_000L) { while (manager.outstandingCallCount() > 0) delay(10L) }
            job.cancel()
            paused.countDown()
            runCatching { job.await() }
            withTimeout(2_000L) { while (runCatching { pipe[0].fd }.isSuccess) delay(10L) }

            // A result that reaches its caller stays open.
            val delivered = android.os.ParcelFileDescriptor.createPipe()
            val result = manager.execute(plugin, "resolveStream", 2_000L) { _ -> PluginHostResult.Success(delivered[0]) }
            assertTrue(result is PluginHostResult.Success)
            delay(200L)
            assertTrue(runCatching { delivered[0].fd }.isSuccess)
            delivered.forEach { it.close() }
        } finally {
            proceed.countDown()
            paused.countDown()
            pipe[1].close()
            manager.close()
            callerThread.shutdownNow()
        }
    }

    @Test
    fun deathThenCloseReleasesTheConnectionExactlyOnce() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val handles = java.util.Collections.synchronizedList(mutableListOf<FakeServiceBindingHandle>())
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()).also { handles += it }
        }
        val timerThread = java.util.concurrent.Executors.newSingleThreadExecutor()
        val manager = manager(connector, plugin, timerDispatcher = timerThread.asCoroutineDispatcher())
        val paused = java.util.concurrent.CountDownLatch(1)
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // The manager's own dispatcher is held across the death and the close.
            timerThread.execute { paused.await() }
            handles.single().simulateDeath()
            manager.close()
            paused.countDown()
            withTimeout(2_000L) { while (handles.single().unbindCount < 1) delay(10L) }
            delay(200L)
            assertEquals(1, handles.single().unbindCount)
        } finally {
            paused.countDown()
            manager.close()
            timerThread.shutdownNow()
        }
    }

    @Test
    fun releasesThatDoNotReturnLimitNewBindsAndAllDrainAfterwards() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val unblock = java.util.concurrent.CountDownLatch(1)
        val unbinds = java.util.concurrent.ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()
        val failing = java.util.concurrent.atomic.AtomicBoolean(true)
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val index = unbinds.size
            unbinds[index] = java.util.concurrent.atomic.AtomicInteger()
            val fixture = ExampleTonePluginFixtureBinder()
            val root = if (failing.get()) {
                object : com.music.spotui.plugin.api.v1.ISpotishitPlugin by fixture {
                    override fun getPluginInfo(hostApiVersion: Int) = throw IllegalStateException("not ready")
                }
            } else {
                fixture
            }
            object : ServiceBindingHandle by FakeServiceBindingHandle(root) {
                override fun unbind() {
                    unbinds.getValue(index).incrementAndGet()
                    unblock.await()
                }
            }
        }
        val manager = manager(connector, plugin)
        manager.releaseWaitMs = 50L
        try {
            // Every failed bind queues a release that does not return; once eight are pending, a
            // further bind is refused before it connects.
            repeat(12) { assertTrue(manager.acquireSession(plugin) is PluginHostResult.Failure) }
            assertEquals(8, connector.bindCalls[plugin.componentName])
            assertEquals(8, manager.pendingReleaseCount())

            // When the releases return, all of them have run once and binds work again.
            unblock.countDown()
            withTimeout(3_000L) { while (manager.pendingReleaseCount() > 0) delay(10L) }
            assertTrue(unbinds.values.all { it.get() == 1 })
            failing.set(false)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
        } finally {
            unblock.countDown()
            manager.close()
        }
    }

    @Test
    fun callsThatAreNeverSentDoNotKeepAStuckExtensionBound() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(ExampleTonePluginFixtureBinder()) }
        val manager = manager(connector, plugin, config = HostTimeoutConfig(idleUnbindTimeoutMs = 1_000L))
        val latch = java.util.concurrent.CountDownLatch(1)
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // Three calls stop answering and hold the extension's permits.
            val stuck = (0 until 3).map {
                async(Dispatchers.Default) {
                    manager.execute(plugin, "resolveStream", 200L) { _ -> latch.await(); PluginHostResult.Success(1) }
                }
            }
            stuck.forEach { it.await() }
            val lastSent = System.nanoTime()
            // Calls made faster than the idle window are not sent and do not restart it.
            while (manager.isBound(plugin.pluginId) && msSince(lastSent) < 4_000L) {
                val polled = manager.execute(plugin, "resolveStream", 100L) { _ -> PluginHostResult.Success(1) }
                assertTrue(polled is PluginHostResult.Failure)
                delay(50L)
            }
            assertFalse(manager.isBound(plugin.pluginId))
            assertTrue(msSince(lastSent) < 2_500L)
        } finally {
            latch.countDown()
            manager.close()
        }
    }

    @Test
    fun bindStepThatDoesNotReturnFailsOnTimeAndReleasesTheConnection() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val release = java.util.concurrent.CountDownLatch(1)
        val handles = java.util.Collections.synchronizedList(mutableListOf<FakeServiceBindingHandle>())
        val initializeCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val callbacks = java.util.Collections.synchronizedList(mutableListOf<com.music.spotui.plugin.api.v1.IHostCallback?>())
        // Every bind reaches the same service instance; its first initialize does not return
        // until the latch opens.
        val fixture = ExampleTonePluginFixtureBinder()
        val root = object : com.music.spotui.plugin.api.v1.ISpotishitPlugin by fixture {
            override fun initialize(hostConfig: android.os.Bundle?, hostCallback: com.music.spotui.plugin.api.v1.IHostCallback?) {
                if (initializeCalls.incrementAndGet() == 1) release.await()
                callbacks += hostCallback
            }
        }
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) { FakeServiceBindingHandle(root).also { handles += it } }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = approvedTrust(plugin),
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, initializeTimeoutMs = 300L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            val started = System.nanoTime()
            val result = manager.acquireSession(plugin)
            assertTrue(result is PluginHostResult.Failure && result.error is PluginHostError.Timeout)
            assertTrue(msSince(started) < 2_000L)
            assertFalse(manager.isBound(plugin.pluginId))
            assertEquals(1, handles[0].unbindCount)
            // While that initialize has not returned, a bind of the same instance is refused
            // without a second initialize.
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Failure)
            assertEquals(1, initializeCalls.get())
            // Once it returns, the instance binds again, and the newest callback is the last one set.
            release.countDown()
            withTimeout(3_000L) {
                while (manager.acquireSession(plugin) !is PluginHostResult.Success) delay(20L)
            }
            assertEquals(2, initializeCalls.get())
            assertEquals(2, callbacks.size)
            assertTrue(callbacks[1] != null && callbacks[1] !== callbacks[0])
        } finally {
            release.countDown()
            manager.close()
        }
    }

    @Test
    fun extensionThatDiesWhileItIsBeingBoundIsNotInstalled() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val handles = java.util.Collections.synchronizedList(mutableListOf<FakeServiceBindingHandle>())
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val delegate = FakeServiceBindingHandle(ExampleTonePluginFixtureBinder())
            handles += delegate
            val first = handles.size == 1
            object : ServiceBindingHandle by delegate {
                override fun linkToDeath(recipient: android.os.IBinder.DeathRecipient) {
                    // The first process is already gone: the link reports the death at once,
                    // as a link to a dead binder does.
                    if (first) recipient.binderDied() else delegate.linkToDeath(recipient)
                }
            }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = approvedTrust(plugin),
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            val result = manager.acquireSession(plugin)
            assertTrue(result is PluginHostResult.Failure && result.error is PluginHostError.RemoteDead)
            assertFalse(manager.isBound(plugin.pluginId))
            assertEquals(1, handles[0].unbindCount)
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            assertTrue(manager.isBound(plugin.pluginId))
        } finally {
            manager.close()
        }
    }

    @Test
    fun bindWaitingForATeardownFailsWhenTheApprovalIsWithdrawnMeanwhile() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        // The first session's shutdown holds the teardown open until the test lets it return.
        val shutdownEntered = java.util.concurrent.CountDownLatch(1)
        val finishShutdown = java.util.concurrent.CountDownLatch(1)
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val fixture = ExampleTonePluginFixtureBinder()
            FakeServiceBindingHandle(object : com.music.spotui.plugin.api.v1.ISpotishitPlugin by fixture {
                override fun shutdown() {
                    shutdownEntered.countDown()
                    finishShutdown.await()
                }
            })
        }
        val trust = approvedTrust(plugin)
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trust,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L, initializeTimeoutMs = 5_000L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            val unbound = async(Dispatchers.Default) { manager.unbind(plugin.pluginId) }
            assertTrue(shutdownEntered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            // A prefetch asks for the extension while it is being torn down, and the bind waits.
            val queued = async(Dispatchers.Default) { manager.acquireSession(plugin) }
            delay(100L)
            // The extension is uninstalled meanwhile: its approval is withdrawn.
            trust.revokeApproval(plugin.packageName)
            finishShutdown.countDown()
            unbound.await()
            assertTrue(queued.await() is PluginHostResult.Failure)
            assertFalse(manager.isBound(plugin.pluginId))
            assertEquals(1, connector.bindCalls[plugin.componentName])
        } finally {
            finishShutdown.countDown()
            manager.close()
        }
    }

    @Test
    fun closeReleasesConnectionsAwayFromTheCaller() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val finishUnbind = java.util.concurrent.CountDownLatch(1)
        val unbindThreads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val connector = FakePluginServiceConnector()
        connector.register(plugin.componentName) {
            val delegate = FakeServiceBindingHandle(ExampleTonePluginFixtureBinder())
            object : ServiceBindingHandle by delegate {
                override fun unbind() {
                    unbindThreads += Thread.currentThread()
                    finishUnbind.await()
                    delegate.unbind()
                }
            }
        }
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = approvedTrust(plugin),
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(idleUnbindTimeoutMs = 60_000L),
            mainThreadGuard = MainThreadGuard { false },
        )
        try {
            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            // The release blocks, as a call into the system can; close returns without waiting.
            val started = System.nanoTime()
            manager.close()
            assertTrue(msSince(started) < 500L)
            withTimeout(2_000L) { while (unbindThreads.isEmpty()) delay(5L) }
            assertTrue(unbindThreads.none { it === Thread.currentThread() })
        } finally {
            finishUnbind.countDown()
        }
    }

    @Test
    fun deathRecipientReconnectsWithExponentialBackoffAndSupportsCancellation() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val connector = FakePluginServiceConnector()
        var currentHandle: FakeServiceBindingHandle? = null
        connector.register(plugin.componentName) {
            FakeServiceBindingHandle(ExampleTonePluginFixtureBinder(matchDelayMs = 250L)).also {
                currentHandle = it
            }
        }

        val fanOut = PlaybackObserverFanOut()
        val manager = PluginBindingManager(
            connector = connector,
            trustStore = trustStore,
            observerFanOut = fanOut,
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(
                idleUnbindTimeoutMs = 5_000L,
                reconnectInitialBackoffMs = 40L,
                reconnectMaxBackoffMs = 320L,
                maxReconnectAttempts = 3,
            ),
            mainThreadGuard = MainThreadGuard { false },
        )

        try {
            assertEquals(40L, manager.computeBackoffMs(1))
            assertEquals(80L, manager.computeBackoffMs(2))
            assertEquals(160L, manager.computeBackoffMs(3))
            assertEquals(320L, manager.computeBackoffMs(4))
            assertEquals(320L, manager.computeBackoffMs(5))

            // Opt in observer so binder death triggers backoff reconnect.
            fanOut.register(
                plugin.pluginId,
                object : IPlaybackObserver.Stub() {
                    override fun onPlaybackStateChanged(snapshot: PlaybackSnapshot?) {}
                    override fun onPositionDiscontinuity(newPositionMs: Long, durationMs: Long) {}
                    override fun onQueueChanged(queueUris: MutableList<String>?, currentIndex: Int) {}
                    override fun onAudioRenderingChanged(isRenderingLocally: Boolean, providerId: String?) {}
                },
            )

            assertTrue(manager.acquireSession(plugin) is PluginHostResult.Success)
            assertEquals(1, connector.bindCalls[plugin.componentName])

            currentHandle?.simulateDeath()
            withTimeout(5_000L) {
                while (connector.bindCalls[plugin.componentName] != 2 || !manager.isBound(plugin.pluginId)) delay(10L)
            }

            // Coroutine cancellation interrupts long IPC wait cleanly.
            val job = async(Dispatchers.Default) {
                manager.execute(plugin, "matchTrack", 2_000L) { session ->
                    PluginHostResult.Success(session.mediaSource!!.matchTrack(TrackDescriptor("t2")))
                }
            }
            delay(30L)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        } finally {
            manager.close()
            fanOut.close()
        }
    }

    @Test
    fun bindConnectTimeoutReturnsTimeoutFailureInsteadOfThrowingCancellation() = runBlocking {
        val plugin = TestPluginFixtures.exampleToneDiscovered()
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage()).apply {
            approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        }
        val slowConnector = object : PluginServiceConnector {
            override suspend fun bind(componentName: android.content.ComponentName): ServiceBindingHandle {
                delay(500L)
                return FakeServiceBindingHandle(ExampleTonePluginFixtureBinder())
            }
        }
        PluginBindingManager(
            connector = slowConnector,
            trustStore = trustStore,
            observerFanOut = PlaybackObserverFanOut(),
            deviceConditionsProvider = FakeDeviceConditionsProvider(),
            timeoutConfig = HostTimeoutConfig(bindConnectTimeoutMs = 50L),
            mainThreadGuard = MainThreadGuard { false },
        ).use { manager ->
            val result = manager.execute(plugin, "matchTrack", 1_000L) {
                PluginHostResult.Success(Unit)
            }
            assertTrue("expected Failure, got $result", result is PluginHostResult.Failure)
            val err = result.errorOrNull()
            assertTrue("expected Timeout, got $err", err is PluginHostError.Timeout)
            assertEquals("bind", (err as PluginHostError.Timeout).operation)
        }
    }
}
