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
package com.music.spotui.tvsync

import android.content.Context
import com.music.spotui.extensions.CatalogStatus
import com.music.spotui.extensions.ExtensionIcons
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugin.host.registry.SharedPreferencesProviderOrderingStorage
import com.music.spotui.plugins.SpotishitPlugins
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.io.IOException
import org.json.JSONArray

/**
 * Reads which extensions are installed and in which order they are asked, and sets up the same on
 * another device: on a TV from its paired phone, or on a phone from a backup.
 */
internal object ExtensionSetup {
    private const val PREFS = "spotishit_extensions"
    private const val ORPHEON_PREFS = "orpheon_extensions"

    /** The saved order of the sources for each kind of request. */
    fun order(context: Context): Map<String, List<String>> {
        val prefs = context.getSharedPreferences(
            SharedPreferencesProviderOrderingStorage.DEFAULT_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val out = LinkedHashMap<String, List<String>>()
        for ((key, value) in prefs.all) {
            val raw = value as? String ?: continue
            val list = runCatching {
                val arr = JSONArray(raw)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i)
                        if (item.isNotBlank()) add(item)
                    }
                }
            }.getOrNull() ?: continue
            if (list.isNotEmpty()) out[key] = list
        }
        return out
    }

    /** Saves [orderMap] in place of the order of this device. */
    fun setOrder(context: Context, orderMap: Map<String, List<String>>) {
        val prefs = context.getSharedPreferences(
            SharedPreferencesProviderOrderingStorage.DEFAULT_PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val edit = prefs.edit().clear()
        for ((key, ids) in orderMap) {
            val arr = JSONArray()
            ids.distinct().forEach { arr.put(it) }
            edit.putString(key, arr.toString())
        }
        edit.commit()
    }

    /** The installed extensions with what the listener set in them. */
    fun installed(context: Context): SyncedExtensions {
        val extPrefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val host = SpotishitPlugins.host
        val bundles = host?.bundleRepository?.listInstalled().orEmpty().map { installed ->
            val plugin = host?.catalog?.findById(installed.manifest.id)
            val enabled = plugin?.let { host.trustStore.isPluginEnabled(it) } ?: true
            val kvJson = runCatching {
                host?.bundleRepository?.storageBrokerFor(installed.manifest.id)?.settingsJson()
            }.getOrNull()?.let(ExtensionNotes::toCarry)
            SyncedBundleExtension(
                id = installed.manifest.id,
                name = installed.manifest.name,
                version = installed.activeVersion,
                enabled = enabled,
                kvJson = kvJson,
            )
        }

        val orpheonPrefs = context.getSharedPreferences(ORPHEON_PREFS, Context.MODE_PRIVATE)
        val orpheonSettingsAll = orpheonPrefs.all
        val orpheonList = OrpheonRuntime.installedPackages().map { pkg ->
            val id = pkg.manifest.id
            val prefix = "$id:"
            val strMap = LinkedHashMap<String, String>()
            val boolMap = LinkedHashMap<String, Boolean>()
            for ((k, v) in orpheonSettingsAll) {
                if (!k.startsWith(prefix)) continue
                val sub = k.removePrefix(prefix)
                if (sub == "enabled") continue
                when (v) {
                    is Boolean -> boolMap[sub] = v
                    is String -> strMap[sub] = v
                }
            }
            val sourceTxt = runCatching { File(pkg.directory, "source.txt").readText().trim() }.getOrDefault("")
            SyncedOrpheonExtension(
                id = id,
                name = pkg.manifest.name,
                version = pkg.manifest.version,
                enabled = OrpheonRuntime.isEnabled(id),
                source = sourceTxt,
                settings = strMap,
                boolSettings = boolMap,
            )
        }

        return SyncedExtensions(
            allowHostAccounts = extPrefs.getBoolean("allow_host_accounts", false),
            autoUpdate = extPrefs.getBoolean("auto_update", true),
            developerMode = extPrefs.getBoolean("developer_mode", false),
            catalogIndexUrl = extPrefs.getString("catalog_index_url", null),
            bundles = bundles,
            orpheon = orpheonList,
        )
    }

    private fun store(context: Context): ExtensionStore =
        EntryPointAccessors.fromApplication(context.applicationContext, ExtensionIcons.StoreAccess::class.java).extensionStore()

    /**
     * Installs the extensions of [wanted] from the places they came from and sets them up. Returns
     * how many of them are installed now, and throws when the extension store cannot be reached.
     */
    suspend fun install(context: Context, wanted: SyncedExtensions): Int {
        val store = store(context)
        store.refreshCatalog(force = true)
        (store.state.value.catalogStatus as? CatalogStatus.Offline)?.let { throw IOException(it.message) }
        store.setAllowHostAccounts(wanted.allowHostAccounts)
        store.setAutoUpdate(wanted.autoUpdate)
        for (item in wanted.orpheon) {
            val from = item.source.substringBefore(':')
            val place = item.source.substringAfter(':').trim()
            when {
                OrpheonRuntime.packageForId(item.id) != null || place.isEmpty() -> {}
                from == "address" -> OrpheonRuntime.installFromAddress(context, place)
                from == "catalog" -> store.install(place)
            }
            applySettings(context, item)
        }
        if (wanted.orpheon.isNotEmpty()) OrpheonRuntime.refresh()
        return installBundles(context, wanted.bundles) + wanted.orpheon.count { OrpheonRuntime.packageForId(it.id) != null }
    }

    /** The extensions of [wanted] that could be installed on this device but are not. */
    fun missing(wanted: SyncedExtensions): SyncedExtensions {
        val installed = SpotishitPlugins.host?.bundleRepository
        return wanted.copy(
            bundles = wanted.bundles.filter { installed?.findInstalled(it.id) == null },
            orpheon = wanted.orpheon.filter { it.source.substringAfter(':').isNotBlank() && OrpheonRuntime.packageForId(it.id) == null },
        )
    }

    /** Sets a package extension up as [item] says, whether or not it is installed yet. */
    fun applySettings(context: Context, item: SyncedOrpheonExtension) {
        val edit = context.getSharedPreferences(ORPHEON_PREFS, Context.MODE_PRIVATE).edit()
        edit.putBoolean("${item.id}:enabled", item.enabled)
        for ((name, value) in item.settings) edit.putString("${item.id}:$name", value)
        for ((name, value) in item.boolSettings) edit.putBoolean("${item.id}:$name", value)
        edit.commit()
    }

    /**
     * Installs the bundles of [wanted] from the extension store, unless this device has the same
     * version, and sets them up. Returns how many of them are installed now.
     */
    suspend fun installBundles(context: Context, wanted: List<SyncedBundleExtension>): Int {
        val host = SpotishitPlugins.host ?: return 0
        val store = store(context)
        runCatching { store.refreshCatalog(force = true) }
        var count = 0
        for (bundle in wanted) {
            val current = host.bundleRepository.findInstalled(bundle.id)
            if (current == null || (bundle.version.isNotBlank() && current.activeVersion != bundle.version)) {
                runCatching { store.install(bundle.id) }
            }
            if (host.bundleRepository.findInstalled(bundle.id) == null) continue
            count++
            if (!bundle.kvJson.isNullOrBlank()) {
                runCatching { host.bundleRepository.storageBrokerFor(bundle.id).replaceSettings(bundle.kvJson) }
            }
            runCatching { store.setEnabled(bundle.id, bundle.enabled) }
        }
        host.refreshDiscoveryAndReconcile()
        return count
    }
}
