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

import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.dangerous.DangerousModeLoader
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.trust.PluginTrustStore

/**
 * Narrow view of Dangerous Mode consent and the loader's next-start switch.
 */
interface DangerousModeControl {
    /** Whether this build has a Dangerous Mode loader configured. */
    val available: Boolean

    /** Returns the persisted device-wide switch value that will apply on the next start. */
    fun isGloballyEnabledForNextStart(): Boolean

    /** Changes the persisted device-wide switch; the current process is unaffected. */
    fun setGloballyEnabled(enabled: Boolean)

    /** Returns `true` when a loaded plugin is waiting for a restart to be unloaded. */
    fun isRestartRequired(): Boolean

    /** Returns `true` when the current signing certificate holds Dangerous Mode consent. */
    fun isApproved(plugin: DiscoveredPlugin): Boolean

    /** Records consent for the plugin's current certificate. */
    fun grant(plugin: DiscoveredPlugin): Boolean

    /** Removes consent and arranges for a loaded plugin to be unloaded on the next start. */
    fun revoke(plugin: DiscoveredPlugin)
}

/** [DangerousModeControl] backed by the host loader and trust store. */
class LoaderDangerousModeControl(
    private val loader: DangerousModeLoader,
    private val trustStore: PluginTrustStore,
    private val loadApprovedPlugins: () -> Unit = {},
) : DangerousModeControl {
    override val available: Boolean get() = true

    override fun isGloballyEnabledForNextStart(): Boolean = loader.isGloballyEnabledForNextStart()

    override fun setGloballyEnabled(enabled: Boolean) {
        loader.setGloballyEnabled(enabled)
        if (enabled) loadApprovedPlugins()
    }

    override fun isRestartRequired(): Boolean = loader.restartRequired.value

    override fun isApproved(plugin: DiscoveredPlugin): Boolean =
        trustStore.isDangerousModeApproved(plugin)

    override fun grant(plugin: DiscoveredPlugin): Boolean {
        val granted = trustStore.grantDangerousMode(plugin.packageName, plugin.signingCertSha256)
        if (granted && loader.isGloballyEnabledForNextStart()) loadApprovedPlugins()
        return granted
    }

    override fun revoke(plugin: DiscoveredPlugin) = loader.disableForPlugin(plugin.packageName)
}

/** The Dangerous Mode control of this host, or null when the build has no loader for it. */
fun PluginHost.dangerousModeControl(): DangerousModeControl? = dangerousLoader?.let { loader ->
    LoaderDangerousModeControl(loader, trustStore, ::loadApprovedDangerousPlugins)
}
