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
package com.music.spotui.extensions

import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.bundle.ExtensionSetup
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.plugin.api.sandbox.ExtensionStorage

/**
 * Answers what an extension needs the listener to set up outside Spotishit (an account or an API
 * key) and whether that is done.
 *
 * The declaration comes from the extension's manifest or catalog entry (`setup`). Extensions
 * whose published versions predate that key have a declaration here ([known]); a declaration
 * from the extension itself always takes precedence.
 */
object ExtensionSetups {

    /** Declarations for published extensions whose manifests do not carry `setup` yet. */
    private val KNOWN: Map<String, ExtensionSetup> = mapOf(
        ProviderDefaults.AK1RA_ID to ExtensionSetup(
            kind = ExtensionSetup.Kind.API_KEY,
            summary = "Ak1ra needs a wrapper-lite API key.",
            steps = listOf(
                "Send /newkey to @wm_auth_bot on Telegram",
                "Paste the key here and tap Save",
            ),
            url = "https://t.me/wm_auth_bot",
            urlLabel = "Open @wm_auth_bot",
            readyKey = "wrapper_api_key",
        ),
        ProviderDefaults.ARCOD_ID to ExtensionSetup(
            kind = ExtensionSetup.Kind.ACCOUNT,
            summary = "ARCOD needs an ARCOD account before it can play.",
            steps = listOf(
                "Create an account on ARCOD Player",
                "Come back and tap Sign in on this page",
            ),
            url = "https://player.arcod.xyz",
            urlLabel = "Open ARCOD Player",
            readyKey = "arcod.token",
        ),
    )

    /** The declaration Spotishit carries for [id], or null. */
    fun known(id: String): ExtensionSetup? = KNOWN[id]

    /** The declaration that applies to [id]: the extension's own first, then the catalog's, then [known]. */
    fun resolve(id: String, declared: ExtensionSetup?, catalog: ExtensionSetup? = null): ExtensionSetup? =
        declared ?: catalog ?: KNOWN[id]

    /**
     * True when [setup] is done. The extension's last [status] decides when there is one;
     * otherwise a non-blank value under the declaration's `readyKey` in the extension's storage
     * ([stored]) or a signed-in [account] counts as done.
     */
    fun isDone(
        setup: ExtensionSetup,
        status: PluginStatus?,
        account: ExtensionAccount,
        stored: (String) -> String?,
    ): Boolean {
        if (status != null) return status.authenticated
        if (account is ExtensionAccount.SignedIn) return true
        val key = setup.readyKey ?: return false
        return !stored(key).isNullOrBlank()
    }

    /** One installed extension whose setup is not done. */
    data class Pending(val id: String, val name: String, val setup: ExtensionSetup)

    /**
     * Installed, switched-on extensions among [ids] whose setup is not done, in the order of [ids].
     * Reads the host directly, so it works from any screen without the store.
     */
    fun pending(host: PluginHost, ids: List<String>): List<Pending> {
        val plugins = host.catalog.plugins.value.associateBy { it.pluginId }
        val statuses = host.bindingManager.latestStatuses.value
        return ids.mapNotNull { id ->
            val plugin = plugins[id] ?: return@mapNotNull null
            val setup = resolve(id, plugin.setup) ?: return@mapNotNull null
            if (!host.trustStore.isPluginEnabled(plugin)) return@mapNotNull null
            val done = isDone(setup, statuses[id], storedAccount(host, plugin)) { key -> stored(host, plugin, key) }
            if (done) null else Pending(id, plugin.displayName.ifBlank { id }, setup)
        }
    }

    private fun stored(host: PluginHost, plugin: DiscoveredPlugin, key: String): String? =
        if (plugin.isSandboxedBundle) {
            runCatching { host.bundleRepository.storageBrokerFor(plugin.pluginId).getString(key, null) }.getOrNull()
        } else {
            null
        }

    private fun storedAccount(host: PluginHost, plugin: DiscoveredPlugin): ExtensionAccount =
        if (!stored(host, plugin, ExtensionStorage.KEY_AUTH_COOKIES).isNullOrBlank()) {
            ExtensionAccount.SignedIn(null)
        } else {
            ExtensionAccount.NotNeeded
        }
}

/** Short status for an extension whose [setup] is not done, for example "API key needed". */
internal fun setupNeededPhrase(setup: ExtensionSetup): String = when (setup.kind) {
    ExtensionSetup.Kind.API_KEY -> "API key needed"
    ExtensionSetup.Kind.ACCOUNT -> "Account needed"
    ExtensionSetup.Kind.OTHER -> "Setup needed"
}
