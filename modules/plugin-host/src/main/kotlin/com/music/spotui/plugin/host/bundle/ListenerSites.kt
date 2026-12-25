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
package com.music.spotui.plugin.host.bundle

import android.content.Context
import java.net.URI
import java.util.Locale
import org.json.JSONArray

/**
 * Servers that the listener added for an extension whose manifest sets `listenerSites` (API 1.6),
 * for example a home music server for a library extension.
 *
 * Each entry is a host name taken from an HTTPS address the listener typed. [ExtensionNetBroker]
 * allows these hosts in addition to the manifest's own `sites`. Entries are kept per extension in
 * the host's private preferences and are removed with [revoke] or [clear].
 */
object ListenerSites {
    private const val PREFS = "spotishit_listener_sites"
    private const val MAX_HOSTS = 8

    /**
     * The host of [address], or a failure that explains why the address cannot be used: it must
     * be an HTTPS address with a host and without a user name or password in it.
     */
    fun hostOf(address: String?): Result<String> {
        val value = address?.trim().orEmpty()
        if (value.isEmpty()) return Result.failure(IllegalArgumentException("Enter the server's address"))
        val uri = runCatching { URI(value) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("That address is not valid"))
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme == "http") {
            return Result.failure(IllegalArgumentException("Use an https:// address. Spotishit sends passwords only over encrypted connections"))
        }
        if (scheme != "https") return Result.failure(IllegalArgumentException("The address must start with https://"))
        if (!uri.rawUserInfo.isNullOrEmpty()) {
            return Result.failure(IllegalArgumentException("Leave the user name and password out of the address"))
        }
        val host = SitePolicy.normalizeHost(uri.host)
            ?: return Result.failure(IllegalArgumentException("That address has no server name"))
        return Result.success(host)
    }

    /** Allows the host of [address] for [extensionId]. Returns the host, or why it was refused. */
    fun grant(context: Context, extensionId: String, address: String): Result<String> {
        val host = hostOf(address).getOrElse { return Result.failure(it) }
        synchronized(this) {
            val current = hosts(context, extensionId)
            if (host !in current) {
                if (current.size >= MAX_HOSTS) {
                    return Result.failure(IllegalStateException("This extension already has $MAX_HOSTS servers"))
                }
                write(context, extensionId, current + host)
            }
        }
        return Result.success(host)
    }

    /** Removes [host] from the servers of [extensionId]. */
    fun revoke(context: Context, extensionId: String, host: String) {
        val normalized = SitePolicy.normalizeHost(host) ?: return
        synchronized(this) {
            write(context, extensionId, hosts(context, extensionId) - normalized)
        }
    }

    /**
     * Removes every server of [extensionId]: when the extension is uninstalled, and once more when it is
     * installed anew, because the first removal is not written while the storage is full.
     */
    fun clear(context: Context, extensionId: String) {
        synchronized(this) { prefs(context).edit().remove(extensionId).apply() }
    }

    /** The hosts the listener added for [extensionId]. */
    fun hosts(context: Context, extensionId: String): List<String> {
        val raw = prefs(context).getString(extensionId, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { SitePolicy.normalizeHost(array.optString(it)) }.distinct()
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, extensionId: String, hosts: List<String>) {
        val editor = prefs(context).edit()
        if (hosts.isEmpty()) editor.remove(extensionId) else editor.putString(extensionId, JSONArray(hosts.distinct()).toString())
        editor.apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
