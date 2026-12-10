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
package com.music.spotui.ui.plugins

import com.music.spotui.plugin.host.dangerous.DangerousClassLoaderFactory
import com.music.spotui.plugin.host.dangerous.DangerousModeLoader
import com.music.spotui.plugin.host.dangerous.InMemoryDangerousSwitchStorage
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.trust.PluginTrustStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DangerousModeControlTest {
    @Test
    fun grantingAndEnablingModeUseTheHostWideApprovedPluginLoader() {
        val plugin = testPlugin(id = "com.example.dangerous", dangerous = true)
        val trust = testTrust().apply { approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities) }
        val switch = InMemoryDangerousSwitchStorage(initialEnabled = false)
        var loads = 0
        val loader = loader(trust, switch)
        val control = LoaderDangerousModeControl(loader, trust) { loads++ }

        assertTrue(control.grant(plugin))
        assertEquals(0, loads)

        control.setGloballyEnabled(true)
        assertEquals(1, loads)

        control.setGloballyEnabled(false)
        assertEquals(1, loads)
        loader.close()
    }

    @Test
    fun grantingDangerousApprovalLoadsAllApprovedEntriesWhenModeIsOn() {
        val plugin = testPlugin(id = "com.example.dangerous", dangerous = true)
        val trust = testTrust().apply { approvePlugin(plugin.packageName, plugin.signingCertSha256, plugin.capabilities) }
        val loader = loader(trust, InMemoryDangerousSwitchStorage(initialEnabled = true))
        var loads = 0
        val control = LoaderDangerousModeControl(loader, trust) { loads++ }

        assertTrue(control.grant(plugin))
        assertEquals(1, loads)
        loader.close()
    }

    private fun loader(trust: PluginTrustStore, switch: InMemoryDangerousSwitchStorage) =
        DangerousModeLoader(
            trustStore = trust,
            classLoaderFactory = object : DangerousClassLoaderFactory {
                override fun createClassLoader(plugin: DiscoveredPlugin): ClassLoader = javaClass.classLoader!!
            },
            hostProvider = { error("The approved-plugin callback is replaced in this unit test") },
            switchStorage = switch,
        )
}
