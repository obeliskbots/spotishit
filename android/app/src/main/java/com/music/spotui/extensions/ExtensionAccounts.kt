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

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.sandbox.ExtensionStorage
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.PluginHost
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The accounts of extensions: which one is signed in, and signing in and out. */
internal class ExtensionAccounts(
    private val context: Context,
    private val catalogs: CatalogStore,
) {
    /** The account the screens show for [plugin], whose last report is [status]. */
    fun shown(host: PluginHost, plugin: DiscoveredPlugin, status: PluginStatus?): ExtensionAccount {
        // A browser check is not an account: the app runs it when the extension asks for it.
        if (plugin.signInRequirement == PluginContract.SignIn.NONE || AutomaticChecks.applies(plugin)) {
            return ExtensionAccount.NotNeeded
        }
        // A bundle's sign-in lies in the storage the app keeps for it. An APK plugin keeps its own.
        val storage = if (plugin.isSandboxedBundle) host.bundleRepository.storageBrokerFor(plugin.pluginId) else null
        fun stored(key: String) = storage?.getString(key, null)?.takeIf { it.isNotBlank() }
        val authenticated = status?.authenticated ?: (stored(ExtensionStorage.KEY_AUTH_COOKIES) != null)
        return when {
            authenticated -> ExtensionAccount.SignedIn(
                status?.extras?.getString(PluginContract.ExtraKeys.ACCOUNT_NAME)?.takeIf { it.isNotBlank() }
                    ?: stored(ExtensionStorage.KEY_AUTH_ACCOUNT_NAME),
            )
            plugin.signInRequirement == PluginContract.SignIn.REQUIRED -> ExtensionAccount.SignedOut
            // Optional sign-in extensions do not show an urgent "Sign in needed" banner while anonymous.
            else -> ExtensionAccount.NotNeeded
        }
    }

    /** Starts the sign-in of [id]. Returns false when it has none or its page could not be opened. */
    fun signIn(host: PluginHost, id: String): Boolean {
        val plugin = host.catalog.findById(id) ?: return false
        return when {
            // A sign-in page that only hosts a verification widget runs out of sight and is shown
            // only when the widget asks the listener for an action.
            AutomaticChecks.applies(plugin) -> AutomaticChecks.run(context, id)
            plugin.isSandboxedBundle -> openSignInPage(host, plugin)
            else -> openOwnSignIn(plugin)
        }
    }

    private fun openSignInPage(host: PluginHost, plugin: DiscoveredPlugin): Boolean {
        val id = plugin.pluginId
        val catalogEntry = catalogs.current?.extensions?.firstOrNull { it.id == id }
        // Extensions without a static sign-in address can prepare a short-lived one in their
        // private storage (for example a fresh device-verification challenge).
        val runtimeUrl = runCatching {
            host.bundleRepository.storageBrokerFor(id)
                .getString(AutomaticChecks.KEY_AUTH_START_URL, null)?.trim()
        }.getOrNull()?.takeIf { it.startsWith("https://") }
        val url = plugin.signInUrl ?: catalogEntry?.signInUrl ?: runtimeUrl ?: return false
        val intent = ExtensionSignInActivity.createIntent(
            context = context,
            extensionId = id,
            extensionName = plugin.displayName,
            signInUrl = url,
            doneUrlPrefix = plugin.signInDoneUrlPrefix ?: catalogEntry?.signInDoneUrlPrefix,
            capture = plugin.signInCapture,
            hint = plugin.signInHint,
        )
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** Opens the sign-in screen that an APK plugin brings itself. */
    private fun openOwnSignIn(plugin: DiscoveredPlugin): Boolean {
        val action = plugin.authActivityAction ?: return false
        return try {
            context.startActivity(
                Intent(action).setPackage(plugin.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    /** Removes the sign-in of the installed bundle [id] and tells the running extension. */
    suspend fun signOut(host: PluginHost, id: String) {
        withContext(Dispatchers.IO) {
            val storage = host.bundleRepository.storageBrokerFor(id)
            storage.remove(ExtensionStorage.KEY_AUTH_COOKIES)
            storage.remove(ExtensionStorage.KEY_AUTH_ACCOUNT_NAME)
            storage.remove(ExtensionStorage.KEY_AUTH_DONE_URL)
            storage.remove(YouTubeSignIn.KEY_IDENTITY)
            storage.remove("yt_cookie")
            storage.remove("yt_visitor_data")
            storage.remove("yt_data_sync_id")
            storage.remove("yt_account_label")
            storage.reloadFromDisk()
        }
        // Only a running extension hears about the sign-out and can drop a token of its own.
        if (!host.bindingManager.isBound(id)) {
            host.catalog.findById(id)?.let { plugin ->
                runCatching { host.bindingManager.acquireSession(plugin, foreground = true) }
            }
        }
        host.bindingManager.recordStatus(id, PluginStatus(ready = true, authenticated = false))
        host.bindingManager.notifyHostAuthenticationChanged(id, 0L, signedOut = true)
    }
}
