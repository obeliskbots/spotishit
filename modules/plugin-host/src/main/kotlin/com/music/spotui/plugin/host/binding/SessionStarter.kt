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

import android.os.Bundle
import android.os.IBinder
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.IHostCallback
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.conditions.DeviceConditions
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.debug.ExtensionDebug
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.withTimeout
import java.util.Collections
import java.util.IdentityHashMap

/** One attempt to start the session of [plugin], and how far it has come. */
internal class BindAttempt(
    val plugin: DiscoveredPlugin,
    val entry: ManagedPlugin,
    /** Whether a listener waits for the attempt; can become true while it runs. */
    val foreground: () -> Boolean,
) {
    /** The step in progress and its time limit in milliseconds. */
    var phase: String = "bind"
    var phaseLimitMs: Long = 0L

    /**
     * The connection to the service. It is set as soon as there is one, because a connection
     * returned just as the attempt is cancelled or times out is dropped by `withTimeout` and still
     * has to be released.
     */
    @Volatile
    var handle: ServiceBindingHandle? = null

    /** The conditions the extension was started with. */
    lateinit var conditions: DeviceConditions

    /** A priority the extension reported since it was started. Guarded by [SessionTable.lock]. */
    var livePriority: Int? = null
}

/** Thrown when the extension of a [BindAttempt] cannot be used, with the reason for the caller. */
internal class BindRefused(val error: PluginHostError) : Exception(error.message)

/** Thrown when a step of a [BindAttempt] did not return within its time limit. */
internal class PhaseTimeout : Exception()

/**
 * Starts sessions: connects to an extension's service, checks what it says about itself, hands it
 * the host's configuration and callback, and fetches the parts it may be used for. Every call into
 * the extension runs on a thread of [calls] and has its own time limit.
 */
internal class SessionStarter(
    private val table: SessionTable,
    private val closing: SessionClosing,
    private val calls: DeadlineCalls,
    private val connector: PluginServiceConnector,
    private val trustStore: PluginTrustStore,
    private val compatibilityChecker: ApiCompatibilityChecker,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig,
    private val mainThreadGuard: MainThreadGuard,
    /** What the host tells an extension about itself. */
    private val hostConfig: (DeviceConditions) -> Bundle,
    /** What an extension with the given capabilities may call in the host. */
    private val hostCallback: (BindAttempt, capabilities: Int) -> IHostCallback,
) {
    /**
     * Root binders whose `initialize` call has started and not returned, including one whose bind
     * gave up on it. A second bind that reaches the same service instance is refused until it
     * returns, so a late initialize cannot replace the callback of the session bound since.
     * Guarded by the lock of [table].
     */
    private val initializingRoots: MutableSet<IBinder> = Collections.newSetFromMap(IdentityHashMap())

    /**
     * Runs all steps of [attempt] and returns the session, which nothing uses yet. Throws
     * [BindRefused], [PhaseTimeout] or `TimeoutCancellationException` when a step fails; the
     * caller then releases [BindAttempt.handle].
     */
    suspend fun start(attempt: BindAttempt): BoundPluginSession {
        val handle = connect(attempt)
        val approved = trustStore.approvedCapabilitiesFor(attempt.plugin)
        val info = readInfo(attempt, handle)
        attempt.conditions = deviceConditionsProvider.current()
        val config = hostConfig(attempt.conditions)
        synchronized(table.lock) { attempt.entry.callbackOwner = attempt }
        initialize(attempt, handle, config, hostCallback(attempt, approved and info.capabilities))
        return call(attempt, handle, "fetchCapabilityBinders", timeoutConfig.getPluginInfoTimeoutMs) {
            fetchParts(attempt.plugin, handle, info, approved)
        }
    }

    private suspend fun connect(attempt: BindAttempt): ServiceBindingHandle {
        val plugin = attempt.plugin
        if (closing.isBehind()) refuse(plugin, "Earlier extension connections are still being released")
        attempt.phase = "bind"
        attempt.phaseLimitMs = timeoutConfig.bindConnectTimeoutMs
        val handle = withTimeout(timeoutConfig.bindConnectTimeoutMs) {
            connector.bind(plugin.componentName).also { attempt.handle = it }
        }
        if (closing.isShuttingDown(plugin.pluginId, handle.rootBinder.asBinder())) {
            refuse(plugin, "The extension has not returned from its previous shutdown")
        }
        return handle
    }

    /** Reads what the service says about itself, which has to fit the host and the manifest. */
    private suspend fun readInfo(attempt: BindAttempt, handle: ServiceBindingHandle): PluginInfo {
        val plugin = attempt.plugin
        val info = call(attempt, handle, "getPluginInfo", timeoutConfig.getPluginInfoTimeoutMs) {
            handle.rootBinder.getPluginInfo(PluginContract.API_VERSION)
        } ?: refuse(plugin, "getPluginInfo returned null")

        val compat = compatibilityChecker.check(info.apiVersion, info.minHostApiVersion)
        if (compat is CompatibilityResult.Incompatible) {
            throw BindRefused(
                PluginHostError.IncompatibleApi(plugin.pluginId, info.apiVersion, info.minHostApiVersion, compat.reason),
            )
        }
        if (info.pluginId.isNotBlank() && info.pluginId != plugin.pluginId) {
            refuse(plugin, "Plugin reported mismatched id '${info.pluginId}' (manifest declared '${plugin.pluginId}')")
        }
        return info
    }

    private suspend fun initialize(
        attempt: BindAttempt,
        handle: ServiceBindingHandle,
        config: Bundle,
        callback: IHostCallback,
    ) {
        val root = handle.rootBinder
        val rootKey = root.asBinder()
        call(attempt, handle, "initialize", timeoutConfig.initializeTimeoutMs) {
            // The root is marked on the call thread, when the call is really sent, and
            // unmarked when it returns, also after this bind has given up on it.
            if (!synchronized(table.lock) { initializingRoots.add(rootKey) }) {
                throw IllegalStateException("The extension has not returned from an earlier initialization")
            }
            try {
                root.initialize(config, callback)
            } finally {
                synchronized(table.lock) { initializingRoots.remove(rootKey) }
            }
        }
    }

    /**
     * Asks the service for the parts that it declares and that are [approved]. An extension is not
     * asked for any other part, so an older one never sees a transaction it does not know.
     */
    private fun fetchParts(
        plugin: DiscoveredPlugin,
        handle: ServiceBindingHandle,
        info: PluginInfo,
        approved: Int,
    ): BoundPluginSession {
        val root = handle.rootBinder
        fun serves(capabilities: Int) = (approved and info.capabilities and capabilities) != 0
        return BoundPluginSession(
            discovered = plugin,
            pluginInfo = info,
            approvedCapabilities = approved,
            handle = handle,
            root = root,
            mediaSource = if (serves(MEDIA_CAPABILITIES)) root.mediaSource else null,
            downloadProvider = if (serves(PluginContract.Capability.CAP_DOWNLOAD)) root.downloadProvider else null,
            lyricsProvider = if (serves(PluginContract.Capability.CAP_LYRICS)) root.lyricsProvider else null,
            connectPlugin = if (serves(PluginContract.Capability.CAP_CONNECT_DEVICES)) root.connectPlugin else null,
            settingsProvider = if (serves(PluginContract.Capability.CAP_SETTINGS_SCHEMA)) root.settingsProvider else null,
            initialStatus = try {
                root.status ?: PluginStatus()
            } catch (_: Throwable) {
                PluginStatus()
            },
            radioProvider = if (serves(PluginContract.Capability.CAP_RADIO)) root.radioProvider else null,
            libraryProvider = if (serves(PluginContract.Capability.CAP_LIBRARY)) root.libraryProvider else null,
        )
    }

    /**
     * Runs one step of [attempt], a call into the service instance of [handle], on a call thread
     * and waits for it at most [limitMs]. Throws [PhaseTimeout] when the deadline passes first; the
     * call then keeps its thread until it returns, and what it returns is closed.
     */
    private suspend fun <T> call(
        attempt: BindAttempt,
        handle: ServiceBindingHandle,
        phase: String,
        limitMs: Long,
        block: () -> T,
    ): T {
        val pluginId = attempt.plugin.pluginId
        attempt.phase = phase
        attempt.phaseLimitMs = limitMs
        val outcome = calls.run<T>(
            deadlineMs = limitMs,
            withdrawIfLate = true,
            key = handle.rootBinder.asBinder(),
            foreground = attempt.foreground,
            onUnclaimed = { late -> closeUnclaimed(pluginId, phase, late.getOrNull()) },
        ) {
            mainThreadGuard.requireBackgroundThread(phase)
            block()
        }
        return when (outcome) {
            is DeadlineCalls.Outcome.Returned -> outcome.result.getOrThrow()
            else -> {
                CallJournal.call(pluginId, ExtensionDebug.Level.WARN, "$phase did not return within $limitMs ms", limitMs)
                throw PhaseTimeout()
            }
        }
    }

    private fun refuse(plugin: DiscoveredPlugin, message: String): Nothing =
        throw BindRefused(PluginHostError.BindingFailed(plugin.pluginId, message))

    private companion object {
        /** The capabilities that the media source of an extension serves. */
        const val MEDIA_CAPABILITIES = PluginContract.Capability.CAP_MEDIA_MATCH or
            PluginContract.Capability.CAP_MEDIA_STREAM or
            PluginContract.Capability.CAP_PREFETCH
    }
}
