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
            assertTrue(lastHandle.unbindCount >= 1)
            assertTrue(slowFixture.shutdownCalled)
        } finally {
            manager.close()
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
            delay(150L)
            assertEquals(2, connector.bindCalls[plugin.componentName])
            assertTrue(manager.isBound(plugin.pluginId))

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
