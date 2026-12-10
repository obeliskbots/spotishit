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
package com.music.spotui.plugins

import android.os.Bundle
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.ServiceAccessToken
import com.music.spotui.plugin.host.callback.ServiceAccessTokenBroker
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.discovery.PluginCatalog
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugin.host.trust.PluginTrustStore

/** Which Spotify account a host-account request is served with. */
sealed interface HostAccountChoice {
    /** The primary account, through the regular credential path. [accountKey] names it. */
    class Main(val accountKey: String) : HostAccountChoice

    /** An added account with its own token and session cookies. */
    class Added(val accountKey: String, val bearer: String, val cookieHeader: String) : HostAccountChoice

    /** No account may be used for this request. */
    object Unavailable : HostAccountChoice
}

/** Issues short-lived Spotify account tokens only to approved plugins with explicit user consent. */
class SpotifyServiceAccessTokenBroker(
    private val catalog: () -> PluginCatalog?,
    private val trustStore: () -> PluginTrustStore?,
    private val grants: PluginCredentialGrants,
    private val credentials: () -> Pair<String, String>,
    private val now: () -> Long = System::currentTimeMillis,
    private val allowHostAccounts: () -> Boolean = { false },
    private val sessionExtras: () -> Map<String, String> = { emptyMap() },
    private val writeExtra: (Bundle, String, String) -> Unit = { bundle, key, value ->
        bundle.putString(key, value)
    },
    private val credentialsForRequest: ((forceRefresh: Boolean, hostAccountOnly: Boolean) -> Pair<String, String>)? = null,
    /**
     * Chooses the account for a host-account request of the plugin with the given id. When
     * absent, every request uses the primary account.
     */
    private val hostAccountFor: ((pluginId: String, forceRefresh: Boolean) -> HostAccountChoice)? = null,
) : ServiceAccessTokenBroker {
    override fun request(plugin: DiscoveredPlugin, serviceId: String, forceRefresh: Boolean): ServiceAccessToken? {
        val catalog = catalog() ?: return null
        val trustStore = trustStore() ?: return null
        if (serviceId != "spotify" || !plugin.isValid ||
            trustStore.approvalStateFor(plugin) != PluginApprovalState.APPROVED_ENABLED ||
            trustStore.getRecord(plugin.packageName)?.signingCertSha256
                ?.equals(plugin.signingCertSha256, ignoreCase = true) != true ||
            catalog.findById(plugin.pluginId)?.let {
                it.packageName == plugin.packageName &&
                    it.signingCertSha256.equals(plugin.signingCertSha256, ignoreCase = true)
            } != true
        ) return null

        val legacyConnectAllowed = plugin.hasCapability(PluginContract.Capability.CAP_CONNECT_DEVICES) &&
            (trustStore.approvedCapabilitiesFor(plugin) and PluginContract.Capability.CAP_CONNECT_DEVICES) != 0 &&
            grants.isGranted(plugin.packageName, plugin.signingCertSha256)
        val hostAccountAllowed = plugin.hostAccounts.any { it.equals("spotify", ignoreCase = true) } &&
            allowHostAccounts()
        if (!legacyConnectAllowed && !hostAccountAllowed) return null

        val hostAccountOnly = hostAccountAllowed && !legacyConnectAllowed
        val choice = if (hostAccountOnly) hostAccountFor?.invoke(plugin.pluginId, forceRefresh) else null
        if (choice is HostAccountChoice.Unavailable) return null
        if (choice is HostAccountChoice.Added) {
            if (choice.bearer.isBlank()) return null
            val extras = Bundle().apply {
                if (choice.cookieHeader.isNotBlank()) {
                    writeExtra(this, PluginContract.ExtraKeys.EXTENSION_AUTH_COOKIES, choice.cookieHeader)
                }
                writeExtra(this, EXTRA_ACCOUNT_KEY, choice.accountKey)
            }
            return ServiceAccessToken(
                accessToken = choice.bearer,
                clientToken = "",
                expiresAtEpochMs = now() + TOKEN_LIFETIME_MS,
                extras = extras,
            )
        }
        val (bearer, clientToken) = credentialsForRequest?.invoke(forceRefresh, hostAccountOnly)
            ?: credentials()
        if (bearer.isBlank()) return null
        if (legacyConnectAllowed && !hostAccountAllowed && clientToken.isBlank()) return null

        val extras = Bundle().apply {
            if (hostAccountAllowed) {
                sessionExtras().forEach { (key, value) ->
                    if (value.isNotBlank()) writeExtra(this, key, value)
                }
            }
            if (choice is HostAccountChoice.Main) writeExtra(this, EXTRA_ACCOUNT_KEY, choice.accountKey)
        }
        return ServiceAccessToken(
            accessToken = bearer,
            clientToken = clientToken,
            expiresAtEpochMs = now() + TOKEN_LIFETIME_MS,
            extras = extras,
        )
    }

    companion object {
        private const val TOKEN_LIFETIME_MS = 5 * 60 * 1000L

        /** Token extra naming the host account, so an extension can keep per-account state. */
        const val EXTRA_ACCOUNT_KEY = "spotishit.auth.account_key"
    }
}
