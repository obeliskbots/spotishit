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
package com.music.spotui.plugin.host.dangerous

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.dangerous.DangerousPluginEntry
import com.music.spotui.plugin.api.dangerous.EngineTransportHost
import com.music.spotui.plugin.api.dangerous.HostUiEnvironment
import com.music.spotui.plugin.api.dangerous.SpotishitDangerousHost
import com.music.spotui.plugin.api.dangerous.WebPlaybackCoordinator
import com.music.spotui.plugin.api.v1.IPlaybackHostControl
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.api.v1.RemoteCommand
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.TestPluginFixtures
import com.music.spotui.plugin.host.trust.InMemoryPluginTrustStorage
import com.music.spotui.plugin.host.trust.PluginTrustStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class FakeDangerousEntry : DangerousPluginEntry {
    override fun onAttachHost(host: SpotishitDangerousHost) {
        attachedHosts += host
    }

    override fun onDetachHost() {
        detachCount += 1
    }

    companion object {
        val attachedHosts = mutableListOf<SpotishitDangerousHost>()
        var detachCount = 0

        fun reset() {
            attachedHosts.clear()
            detachCount = 0
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DangerousModeLoaderTest {

    @Test
    fun dangerousLoaderUsesTheWholeAppClassLoaderAsParent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appClassLoader = javaClass.classLoader!!
        val loader = AndroidDangerousClassLoaderFactory(context, appClassLoader)
            .createPathClassLoader("", null)

        assertSame(appClassLoader, loader.parent)
        assertSame(
            PluginContract::class.java,
            Class.forName(PluginContract::class.java.name, false, loader),
        )
        for (hostClass in listOf(
            AndroidDangerousClassLoaderFactory::class.java,
            com.music.spotui.plugin.host.registry.ProviderRegistry::class.java,
        )) {
            assertSame(hostClass, Class.forName(hostClass.name, false, loader))
        }
    }

    private fun stubDangerousHost(context: Context): SpotishitDangerousHost = object : SpotishitDangerousHost {
        override fun getHostApiVersion(): Int = PluginContract.API_VERSION
        override fun getApplicationContext(): Context = context
        override fun getActiveLocaleTag(): String = "en-US"
        override fun getEngineTransportHost(): EngineTransportHost =
            throw UnsupportedOperationException("Not needed in loader test")

        override fun getWebPlaybackCoordinator(): WebPlaybackCoordinator =
            throw UnsupportedOperationException("Not needed in loader test")

        override fun getHostUiEnvironment(): HostUiEnvironment =
            throw UnsupportedOperationException("Not needed in loader test")

        override fun getPlaybackControl(): IPlaybackHostControl = object : IPlaybackHostControl.Stub() {
            override fun executeRemoteCommand(command: RemoteCommand?): PluginError = PluginError.ok()
            override fun getCurrentSnapshot(): PlaybackSnapshot = PlaybackSnapshot()
            override fun playWithContext(contextUri: String?, trackUri: String?, trackIndex: Int, positionMs: Long, startPaused: Boolean) = PluginError.ok()
            override fun transferPlayback(targetDeviceId: String?, trackUri: String?, positionMs: Long, startPaused: Boolean) = PluginError.ok()
            override fun setShuffle(enabled: Boolean) = PluginError.ok()
            override fun setRepeatMode(repeatMode: Int) = PluginError.ok()
            override fun alignQueue(queueTrackUris: List<String>?, currentIndex: Int) = PluginError.ok()
        }
    }

    @Test
    fun loadsOnlyWithExplicitConsentAndFlagsRestartWhenOffSwitchUsed() {
        FakeDangerousEntry.reset()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val plugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "com.music.spotui.plugin.firefox",
            packageName = "com.music.spotui.plugin.firefox",
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            dangerous = true,
            dangerousEntry = FakeDangerousEntry::class.java.name,
            dangerousReason = "Embedded browser playback engine",
        )

        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage())
        val switchStorage = InMemoryDangerousSwitchStorage(initialEnabled = true)
        val lifecycleEvents = mutableListOf<String>()
        val loader = DangerousModeLoader(
            trustStore = trustStore,
            classLoaderFactory = object : DangerousClassLoaderFactory {
                override fun createClassLoader(plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin): ClassLoader =
                    FakeDangerousEntry::class.java.classLoader!!
            },
            hostProvider = { stubDangerousHost(context) },
            switchStorage = switchStorage,
            lifecycle = object : DangerousPluginLifecycle {
                override fun onLoaded(plugin: LoadedDangerousPlugin) {
                    lifecycleEvents += "loaded:${plugin.plugin.packageName}"
                }

                override fun onUnloading(plugin: LoadedDangerousPlugin) {
                    lifecycleEvents += "unloading:${plugin.plugin.packageName}"
                }
            },
        )

        // Approved sandboxed, NOT dangerous -> refused.
        trustStore.approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        val unapproved = loader.loadIfApproved(plugin)
        assertTrue(unapproved.errorOrNull() is PluginHostError.DangerousModeNotApproved)
        assertEquals(0, FakeDangerousEntry.attachedHosts.size)

        // Grant Dangerous Mode -> loads and invokes onAttachHost.
        assertTrue(trustStore.grantDangerousMode(plugin.packageName, plugin.signingCertSha256))
        val loaded = loader.loadIfApproved(plugin)
        assertTrue(loaded is PluginHostResult.Success)
        assertEquals(1, FakeDangerousEntry.attachedHosts.size)
        assertEquals(listOf("loaded:${plugin.packageName}"), lifecycleEvents)
        assertFalse(loader.restartRequired.value)

        // Disabling Dangerous Mode sets restartRequired and revokes future process start permission.
        loader.disableForPlugin(plugin.packageName)
        assertTrue(loader.restartRequired.value)
        assertFalse(trustStore.isDangerousModeApproved(plugin))

        // On next process start (new loader instance), plugin is not loaded.
        val nextProcessLoader = DangerousModeLoader(
            trustStore = trustStore,
            classLoaderFactory = object : DangerousClassLoaderFactory {
                override fun createClassLoader(plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin): ClassLoader =
                    FakeDangerousEntry::class.java.classLoader!!
            },
            hostProvider = { stubDangerousHost(context) },
            switchStorage = switchStorage,
        )
        assertTrue(nextProcessLoader.loadIfApproved(plugin).errorOrNull() is PluginHostError.DangerousModeNotApproved)

        loader.close()
        assertEquals(listOf("loaded:${plugin.packageName}", "unloading:${plugin.packageName}"), lifecycleEvents)
        assertEquals(1, FakeDangerousEntry.detachCount)
    }

    @Test
    fun enablingDangerousModeAllowsApprovedEntryToLoadImmediately() {
        FakeDangerousEntry.reset()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val plugin = TestPluginFixtures.discoveredPlugin(
            pluginId = "com.music.spotui.plugin.firefox",
            packageName = "com.music.spotui.plugin.firefox",
            capabilities = PluginContract.Capability.CAP_MEDIA_STREAM or
                PluginContract.Capability.CAP_DANGEROUS_IN_PROCESS,
            dangerous = true,
            dangerousEntry = FakeDangerousEntry::class.java.name,
            dangerousReason = "Embedded browser playback engine",
        )
        val trustStore = PluginTrustStore(InMemoryPluginTrustStorage())
        val switchStorage = InMemoryDangerousSwitchStorage(initialEnabled = false)
        val loader = DangerousModeLoader(
            trustStore = trustStore,
            classLoaderFactory = object : DangerousClassLoaderFactory {
                override fun createClassLoader(plugin: com.music.spotui.plugin.host.discovery.DiscoveredPlugin): ClassLoader =
                    FakeDangerousEntry::class.java.classLoader!!
            },
            hostProvider = { stubDangerousHost(context) },
            switchStorage = switchStorage,
        )
        trustStore.approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities)
        assertTrue(trustStore.grantDangerousMode(plugin.packageName, plugin.signingCertSha256))
        assertTrue(loader.loadIfApproved(plugin).errorOrNull() is PluginHostError.DangerousModeNotApproved)

        loader.setGloballyEnabled(true)

        assertTrue(loader.loadIfApproved(plugin) is PluginHostResult.Success)
        assertEquals(1, FakeDangerousEntry.attachedHosts.size)
        loader.close()
    }

}
