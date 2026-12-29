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
import android.content.SharedPreferences
import com.music.spotui.plugin.api.dangerous.DangerousPluginEntry
import com.music.spotui.plugin.api.dangerous.SpotishitDangerousHost
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable

/**
 * Snapshot of an in-process loaded Dangerous Mode plugin.
 */
data class LoadedDangerousPlugin(
    val plugin: DiscoveredPlugin,
    val classLoader: ClassLoader,
    val entry: DangerousPluginEntry,
)

/** Registers host integrations after entry attachment and releases them before entry teardown. */
interface DangerousPluginLifecycle {
    fun onLoaded(plugin: LoadedDangerousPlugin)
    fun onUnloading(plugin: LoadedDangerousPlugin)
}

/**
 * Persists the global Dangerous Mode kill switch across process restarts.
 */
interface DangerousSwitchStorage {
    fun isGloballyEnabled(): Boolean
    fun setGloballyEnabled(enabled: Boolean)
}

/** In-memory [DangerousSwitchStorage] for unit tests. */
class InMemoryDangerousSwitchStorage(initialEnabled: Boolean = true) : DangerousSwitchStorage {
    private var enabled: Boolean = initialEnabled
    override fun isGloballyEnabled(): Boolean = enabled
    override fun setGloballyEnabled(enabled: Boolean) {
        this.enabled = enabled
    }
}

/** Private [SharedPreferences]-backed [DangerousSwitchStorage]. */
class SharedPreferencesDangerousSwitchStorage(
    context: Context,
    prefsName: String = "spotishit_dangerous_switch",
) : DangerousSwitchStorage {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun isGloballyEnabled(): Boolean = prefs.getBoolean(KEY_GLOBAL_ENABLED, true)

    override fun setGloballyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GLOBAL_ENABLED, enabled).apply()
    }

    private companion object {
        const val KEY_GLOBAL_ENABLED = "dangerous_mode_global_enabled"
    }
}

/**
 * Loads explicitly consented Dangerous Mode plugins into the Spotishit process using a
 * dedicated [ClassLoader], attaches [SpotishitDangerousHost], and manages the off switch
 * that takes effect on the next process start.
 */
class DangerousModeLoader(
    private val trustStore: PluginTrustStore,
    private val classLoaderFactory: DangerousClassLoaderFactory,
    private val hostProvider: () -> SpotishitDangerousHost,
    private val switchStorage: DangerousSwitchStorage = InMemoryDangerousSwitchStorage(),
    private val lifecycle: DangerousPluginLifecycle = object : DangerousPluginLifecycle {
        override fun onLoaded(plugin: LoadedDangerousPlugin) = Unit
        override fun onUnloading(plugin: LoadedDangerousPlugin) = Unit
    },
) : Closeable {

    private val lock = Any()
    private val loadLock = Any()
    private val loaded = linkedMapOf<String, LoadedDangerousPlugin>()

    /** Value latched at process start so disabling takes effect on the next process start. */
    @Volatile private var enabledForCurrentProcess: Boolean = switchStorage.isGloballyEnabled()

    private val _loadedPlugins = MutableStateFlow<Map<String, LoadedDangerousPlugin>>(emptyMap())

    /** Currently attached in-process Dangerous Mode plugins keyed by package name. */
    val loadedPlugins: StateFlow<Map<String, LoadedDangerousPlugin>> = _loadedPlugins.asStateFlow()

    private val _restartRequired = MutableStateFlow(false)

    /**
     * Becomes `true` if Dangerous Mode is switched off for an already-loaded plugin or
     * globally during the current process lifetime.
     */
    val restartRequired: StateFlow<Boolean> = _restartRequired.asStateFlow()

    /** Returns `true` if the persisted global Dangerous Mode switch is enabled for future starts. */
    fun isGloballyEnabledForNextStart(): Boolean = switchStorage.isGloballyEnabled()

    /**
     * Toggles the global Dangerous Mode switch. Disabling takes effect on the next process
     * start and sets [restartRequired] if any dangerous plugin is currently loaded.
     */
    fun setGloballyEnabled(enabled: Boolean) {
        switchStorage.setGloballyEnabled(enabled)
        enabledForCurrentProcess = enabled
        synchronized(lock) {
            if (!enabled && loaded.isNotEmpty()) {
                _restartRequired.value = true
            }
        }
    }

    /**
     * Disables Dangerous Mode for [packageName] in [trustStore]. If the plugin is currently
     * loaded in-process, marks [restartRequired] so the user can restart Spotishit to finish
     * unloading its code cleanly on the next process start.
     */
    fun disableForPlugin(packageName: String) {
        trustStore.revokeDangerousMode(packageName)
        synchronized(lock) {
            if (loaded.containsKey(packageName)) {
                _restartRequired.value = true
            }
        }
    }

    /**
     * Loads and attaches [plugin] if and only if:
     * - The global Dangerous Mode switch was enabled at process start
     * - The plugin is valid, API-compatible, and requests Dangerous Mode
     * - [PluginTrustStore] confirms explicit Dangerous Mode consent for its exact signing cert
     */
    fun loadIfApproved(plugin: DiscoveredPlugin): PluginHostResult<LoadedDangerousPlugin> {
        return synchronized(loadLock) {
        if (!enabledForCurrentProcess || !switchStorage.isGloballyEnabled()) {
            return PluginHostResult.Failure(
                PluginHostError.DangerousModeNotApproved(
                    plugin.packageName,
                    "Dangerous mode off switch is active",
                ),
            )
        }
        if (!plugin.isValid || !plugin.requestsInProcessExecution) {
            return PluginHostResult.Failure(
                PluginHostError.DangerousModeNotApproved(
                    plugin.packageName,
                    "Plugin ${plugin.packageName} is not a valid dangerous-mode plugin",
                ),
            )
        }
        if (!trustStore.isDangerousModeApproved(plugin)) {
            return PluginHostResult.Failure(PluginHostError.DangerousModeNotApproved(plugin.packageName))
        }
        val entryClassName = plugin.dangerousEntryClass
        if (entryClassName.isNullOrBlank()) {
            return PluginHostResult.Failure(
                PluginHostError.DangerousLoadFailed(plugin.packageName, "Missing DANGEROUS_ENTRY class name"),
            )
        }

        synchronized(lock) {
            loaded[plugin.packageName]?.let { return PluginHostResult.Success(it) }
        }

        return try {
            val loader = classLoaderFactory.createClassLoader(plugin)
            val clazz = Class.forName(entryClassName, true, loader)
            if (!DangerousPluginEntry::class.java.isAssignableFrom(clazz)) {
                return PluginHostResult.Failure(
                    PluginHostError.DangerousLoadFailed(
                        plugin.packageName,
                        "$entryClassName does not implement DangerousPluginEntry",
                    ),
                )
            }
            val instance = clazz.getDeclaredConstructor().newInstance() as DangerousPluginEntry
            val host = hostProvider()
            instance.onAttachHost(host)

            val record = LoadedDangerousPlugin(
                plugin = plugin,
                classLoader = loader,
                entry = instance,
            )
            try {
                lifecycle.onLoaded(record)
            } catch (error: Throwable) {
                runCatching { lifecycle.onUnloading(record) }
                runCatching { instance.onDetachHost() }
                throw error
            }
            synchronized(lock) {
                loaded[plugin.packageName] = record
                _loadedPlugins.value = loaded.toMap()
            }
            PluginHostResult.Success(record)
        } catch (error: Throwable) {
            PluginHostResult.Failure(
                PluginHostError.DangerousLoadFailed(
                    plugin.packageName,
                    error.message ?: "Failed to load $entryClassName",
                    error,
                ),
            )
        }
        }
    }

    /**
     * Reconciles loaded dangerous plugins against trust state (for instance after a certificate
     * change or manual revocation) and flags [restartRequired] if any loaded plugin lost consent.
     */
    fun checkRestartRequired(plugins: List<DiscoveredPlugin>): Boolean {
        val byPkg = plugins.associateBy { it.packageName }
        val needsRestart = synchronized(lock) {
            loaded.any { (pkg, _) ->
                val p = byPkg[pkg]
                !switchStorage.isGloballyEnabled() || p == null || !trustStore.isDangerousModeApproved(p)
            }
        }
        if (needsRestart) {
            _restartRequired.value = true
        }
        return needsRestart
    }

    /** Detaches all loaded [DangerousPluginEntry] instances during host shutdown. */
    override fun close() {
        val entries = synchronized(lock) {
            val list = loaded.values.toList()
            loaded.clear()
            _loadedPlugins.value = emptyMap()
            list
        }
        for (item in entries) {
            try {
                lifecycle.onUnloading(item)
            } catch (_: Throwable) {
            }
            try {
                item.entry.onDetachHost()
            } catch (_: Throwable) {
            }
        }
    }
}
