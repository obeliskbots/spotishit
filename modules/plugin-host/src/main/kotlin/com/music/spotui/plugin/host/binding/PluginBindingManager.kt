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

import android.os.Binder
import android.os.Bundle
import android.os.DeadObjectException
import android.os.IBinder
import android.os.RemoteException
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.IConnectPlugin
import com.music.spotui.plugin.api.v1.IDownloadProvider
import com.music.spotui.plugin.api.v1.ILyricsProvider
import com.music.spotui.plugin.api.v1.IMediaSourcePlugin
import com.music.spotui.plugin.api.v1.IPluginSettingsProvider
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.api.v1.PluginStatus
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.callback.HostCallbackImpl
import com.music.spotui.plugin.host.callback.MediaCacheWarmer
import com.music.spotui.plugin.host.callback.ServiceAccessTokenBroker
import com.music.spotui.plugin.host.conditions.DeviceConditions
import com.music.spotui.plugin.host.callback.PlaybackControlDelegate
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.callback.PluginCallbackListener
import com.music.spotui.plugin.host.conditions.DeviceConditionsProvider
import com.music.spotui.plugin.host.debug.ExtensionDebug
import com.music.spotui.plugin.host.discovery.ApiCompatibilityChecker
import com.music.spotui.plugin.host.discovery.CompatibilityResult
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugin.host.trust.PluginTrustStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import kotlin.math.min

/**
 * Manages lazy service binding, idle unbinding, death recipients with exponential backoff,
 * per-call timeout budgets, cancellation, and main-thread enforcement for sandboxed plugins.
 */
class PluginBindingManager(
    private val connector: PluginServiceConnector,
    private val trustStore: PluginTrustStore,
    private val observerFanOut: PlaybackObserverFanOut,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig = HostTimeoutConfig(),
    private val compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
    private val mainThreadGuard: MainThreadGuard = MainThreadGuard(),
    private val ipcDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(8),
    private val timerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val playbackControlDelegate: PlaybackControlDelegate? = null,
    private val callbackListener: PluginCallbackListener = object : PluginCallbackListener {},
    private val hostLocaleProvider: () -> String = { "en-US" },
    private val hostAppVersionProvider: () -> String = { "1.0.0" },
    private val tokenBroker: ServiceAccessTokenBroker? = null,
    private val cacheWarmer: MediaCacheWarmer? = null,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + timerDispatcher)
    private val lock = Any()

    private class ManagedPlugin(
        val pluginId: String,
    ) {
        var session: BoundPluginSession? = null
        var callbackOwner: Any? = null
        var conditionsJob: Job? = null
        var deathRecipient: IBinder.DeathRecipient? = null
        var activeLeases: Int = 0
        var idleJob: Job? = null
        var reconnectJob: Job? = null
        var inFlightBind: Deferred<PluginHostResult<BoundPluginSession>>? = null
        var cachedPluginInfo: PluginInfo? = null
        var consecutiveFailures: Int = 0
        var nextRetryAllowedAtMs: Long = 0L
        var state: PluginConnectionState = PluginConnectionState.IDLE
    }

    private val entries = linkedMapOf<String, ManagedPlugin>()
    private val _connectionStates = MutableStateFlow<Map<String, PluginConnectionState>>(emptyMap())

    /** Connection lifecycle state per plugin ID. */
    val connectionStates: StateFlow<Map<String, PluginConnectionState>> = _connectionStates.asStateFlow()

    private val _cachedPluginInfos = MutableStateFlow<Map<String, PluginInfo>>(emptyMap())

    /** Last verified [PluginInfo] received after binding, keyed by plugin ID. */
    val cachedPluginInfos: StateFlow<Map<String, PluginInfo>> = _cachedPluginInfos.asStateFlow()

    private val _latestStatuses = MutableStateFlow<Map<String, PluginStatus>>(emptyMap())

    /** Most recent [PluginStatus] observed from each plugin (on bind or via callback). */
    val latestStatuses: StateFlow<Map<String, PluginStatus>> = _latestStatuses.asStateFlow()

    /** Returns the most recently observed [PluginStatus] for [pluginId], or `null` if unknown. */
    fun getLatestStatus(pluginId: String): PluginStatus? = _latestStatuses.value[pluginId]

    /** Records an updated [PluginStatus] reported by [pluginId]. */
    fun recordStatus(pluginId: String, status: PluginStatus) {
        synchronized(lock) {
            _latestStatuses.value = _latestStatuses.value + (pluginId to status)
        }
    }

    /** Clears the cached [PluginStatus] for [pluginId] (for example after sign-out or uninstall). */
    fun clearStatus(pluginId: String) {
        synchronized(lock) {
            _latestStatuses.value = _latestStatuses.value - pluginId
        }
    }

    /** Returns `true` if [pluginId] currently holds an active bound session. */
    fun isBound(pluginId: String): Boolean = synchronized(lock) {
        entries[pluginId]?.session != null
    }

    /** Returns the cached [PluginInfo] from a previous bind, if available. */
    fun getCachedPluginInfo(pluginId: String): PluginInfo? = synchronized(lock) {
        entries[pluginId]?.cachedPluginInfo
    }

    /**
     * Ensures [plugin] is bound, runs [block] on [ipcDispatcher] under [timeoutMs],
     * and manages active leases and idle unbinding.
     *
     * Never executes Binder IPC on the Android main thread.
     */
    suspend fun <T> execute(
        plugin: DiscoveredPlugin,
        operationName: String,
        timeoutMs: Long,
        block: (BoundPluginSession) -> PluginHostResult<T>,
    ): PluginHostResult<T> {
        val started = System.currentTimeMillis()
        val result = try {
            executeInner(plugin, operationName, timeoutMs, block)
        } catch (cancel: CancellationException) {
            ExtensionDebug.record(
                plugin.pluginId, ExtensionDebug.Kind.CALL, ExtensionDebug.Level.DEBUG,
                "$operationName cancelled by the host", System.currentTimeMillis() - started,
            )
            throw cancel
        }
        val elapsed = System.currentTimeMillis() - started
        when (result) {
            is PluginHostResult.Success -> ExtensionDebug.record(
                plugin.pluginId, ExtensionDebug.Kind.CALL, ExtensionDebug.Level.INFO,
                "$operationName ok" + describeValue(result.value), elapsed,
            )
            is PluginHostResult.Failure -> ExtensionDebug.record(
                plugin.pluginId, ExtensionDebug.Kind.CALL,
                if (result.error is PluginHostError.PluginReported) ExtensionDebug.Level.WARN else ExtensionDebug.Level.ERROR,
                "$operationName failed: ${describeError(result.error)}", elapsed,
            )
        }
        return result
    }

    private suspend fun <T> executeInner(
        plugin: DiscoveredPlugin,
        operationName: String,
        timeoutMs: Long,
        block: (BoundPluginSession) -> PluginHostResult<T>,
    ): PluginHostResult<T> {
        val trustFailure = validateTrustAndCompatibility(plugin)
        if (trustFailure != null) {
            return PluginHostResult.Failure(trustFailure)
        }

        val sessionResult = acquireSession(plugin)
        val session = when (sessionResult) {
            is PluginHostResult.Success -> sessionResult.value
            is PluginHostResult.Failure -> return sessionResult
        }

        incrementLease(plugin.pluginId)
        try {
            return try {
                withTimeout(timeoutMs) {
                    withContext(ipcDispatcher) {
                        mainThreadGuard.requireBackgroundThread(operationName)
                        block(session)
                    }
                }
            } catch (_: TimeoutCancellationException) {
                PluginHostResult.Failure(
                    PluginHostError.Timeout(plugin.pluginId, operationName, timeoutMs),
                )
            } catch (mainErr: MainThreadException) {
                PluginHostResult.Failure(mainErr.hostError)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (dead: DeadObjectException) {
                handleBinderDeath(plugin.pluginId, triggerReconnect = false, expected = session)
                PluginHostResult.Failure(PluginHostError.RemoteDead(plugin.pluginId, cause = dead))
            } catch (remote: RemoteException) {
                if (!session.root.asBinder().isBinderAlive) {
                    handleBinderDeath(plugin.pluginId, triggerReconnect = false, expected = session)
                    PluginHostResult.Failure(PluginHostError.RemoteDead(plugin.pluginId, cause = remote))
                } else {
                    PluginHostResult.Failure(PluginHostError.BindingFailed(
                        plugin.pluginId, "$operationName IPC failed (${remote.javaClass.simpleName})", remote,
                    ))
                }
            } catch (error: Throwable) {
                PluginHostResult.Failure(
                    PluginHostError.BindingFailed(
                        pluginId = plugin.pluginId,
                        message = error.message ?: "IPC execution error during $operationName",
                        cause = error,
                    ),
                )
            }
        } finally {
            releaseLease(plugin.pluginId)
        }
    }

    /**
     * Acquires an active [BoundPluginSession] for [plugin], binding lazily if needed.
     * Callers using [execute] get automatic lease management; direct callers should prefer [execute].
     */
    suspend fun acquireSession(plugin: DiscoveredPlugin): PluginHostResult<BoundPluginSession> {
        validateTrustAndCompatibility(plugin)?.let { return PluginHostResult.Failure(it) }

        val deferred = synchronized(lock) {
            val entry = entries.getOrPut(plugin.pluginId) { ManagedPlugin(plugin.pluginId) }
            entry.idleJob?.cancel()
            entry.idleJob = null
            val existing = entry.session
            if (existing != null) {
                return PluginHostResult.Success(existing)
            }
            val currentBind = entry.inFlightBind
            if (currentBind != null && currentBind.isActive) {
                currentBind
            } else {
                updateStateLocked(entry, PluginConnectionState.BINDING)
                val created = scope.async {
                    performBindAndInitialize(plugin, entry)
                }
                entry.inFlightBind = created
                created
            }
        }
        return deferred.await()
    }

    /**
     * Unbinds [pluginId] immediately, calling `shutdown()` on a background dispatcher if bound.
     */
    suspend fun unbind(pluginId: String) {
        val callerJob = currentCoroutineContext()[Job]
        val sessionToClose: BoundPluginSession?
        val recipientToUnlink: IBinder.DeathRecipient?
        synchronized(lock) {
            val entry = entries[pluginId] ?: return
            if (entry.idleJob !== callerJob) {
                entry.idleJob?.cancel()
            }
            entry.idleJob = null
            if (entry.reconnectJob !== callerJob) {
                entry.reconnectJob?.cancel()
            }
            entry.reconnectJob = null
            entry.inFlightBind?.cancel()
            entry.inFlightBind = null
            sessionToClose = entry.session
            recipientToUnlink = entry.deathRecipient
            entry.session = null
            entry.deathRecipient = null
            entry.activeLeases = 0
            updateStateLocked(entry, PluginConnectionState.IDLE)
        }
        teardownSession(sessionToClose, recipientToUnlink)
    }

    /**
     * Unbinds any active sessions whose package matches [packageName] (e.g., on uninstall,
     * disable, or certificate revocation).
     */
    suspend fun unbindPackage(packageName: String) {
        val matchingIds = synchronized(lock) {
            entries.values
                .filter { it.session?.discovered?.packageName == packageName }
                .map { it.pluginId }
        }
        for (id in matchingIds) {
            unbind(id)
        }
    }

    override fun close() {
        val toClose = synchronized(lock) {
            val list = mutableListOf<Pair<BoundPluginSession?, IBinder.DeathRecipient?>>()
            for (entry in entries.values) {
                entry.idleJob?.cancel()
                entry.reconnectJob?.cancel()
                entry.inFlightBind?.cancel()
                entry.conditionsJob?.cancel()
                entry.callbackOwner = null
                list += entry.session to entry.deathRecipient
                entry.session = null
                entry.deathRecipient = null
            }
            entries.clear()
            _connectionStates.value = emptyMap()
            list
        }
        for ((session, recipient) in toClose) {
            if (session != null) {
                if (recipient != null) {
                    session.handle.unlinkToDeath(recipient)
                }
                session.handle.unbind()
            }
        }
        scope.cancel()
    }

    private suspend fun performBindAndInitialize(
        plugin: DiscoveredPlugin,
        entry: ManagedPlugin,
    ): PluginHostResult<BoundPluginSession> {
        var handle: ServiceBindingHandle? = null
        var activePhase = "bind"
        var activeTimeoutMs = timeoutConfig.bindConnectTimeoutMs
        try {
            handle = withTimeout(timeoutConfig.bindConnectTimeoutMs) {
                connector.bind(plugin.componentName)
            }

            val approvedCaps = trustStore.approvedCapabilitiesFor(plugin)
            val root = handle.rootBinder

            activePhase = "getPluginInfo"
            activeTimeoutMs = timeoutConfig.getPluginInfoTimeoutMs
            val info = withTimeout(timeoutConfig.getPluginInfoTimeoutMs) {
                withContext(ipcDispatcher) {
                    mainThreadGuard.requireBackgroundThread("getPluginInfo")
                    root.getPluginInfo(PluginContract.API_VERSION)
                }
            } ?: return failBind(entry, handle, plugin.pluginId, PluginHostError.BindingFailed(plugin.pluginId, "getPluginInfo returned null"))

            val compat = compatibilityChecker.check(info.apiVersion, info.minHostApiVersion)
            if (compat is CompatibilityResult.Incompatible) {
                return failBind(
                    entry,
                    handle,
                    plugin.pluginId,
                    PluginHostError.IncompatibleApi(plugin.pluginId, info.apiVersion, info.minHostApiVersion, compat.reason),
                )
            }

            if (info.pluginId.isNotBlank() && info.pluginId != plugin.pluginId) {
                return failBind(
                    entry,
                    handle,
                    plugin.pluginId,
                    PluginHostError.BindingFailed(
                        plugin.pluginId,
                        "Plugin reported mismatched id '${info.pluginId}' (manifest declared '${plugin.pluginId}')",
                    ),
                )
            }

            val initialConditions = deviceConditionsProvider.current()
            val hostConfig = buildHostConfig(initialConditions)
            val callbackOwner = Any()
            var livePriority: Int? = null
            synchronized(lock) { entry.callbackOwner = callbackOwner }
            val effectiveCaps = approvedCaps and info.capabilities
            val callback = HostCallbackImpl(
                pluginId = plugin.pluginId,
                approvedCapabilities = effectiveCaps,
                observerFanOut = observerFanOut,
                playbackControlDelegate = playbackControlDelegate,
                listener = callbackListener,
                plugin = plugin,
                tokenBroker = tokenBroker,
                cacheWarmer = cacheWarmer?.let { warmer ->
                    MediaCacheWarmer { caller, key, quality, expectedBytes ->
                        if (deviceConditionsProvider.current().canDispatchPrefetch(urgent = true)) {
                            warmer.openPrefix(caller, key, quality, expectedBytes)
                        } else null
                    }
                },
                authorized = {
                    (plugin.uid == null || Binder.getCallingUid() == plugin.uid) &&
                        synchronized(lock) { entry.callbackOwner === callbackOwner } &&
                        trustStore.isPluginEnabled(plugin)
                },
                currentCapabilities = { trustStore.approvedCapabilitiesFor(plugin) },
                onPriorityChanged = { priority ->
                    synchronized(lock) {
                        if (entry.callbackOwner === callbackOwner) {
                            livePriority = priority
                            entry.cachedPluginInfo?.takeIf { entry.session != null }?.copy(defaultPriority = priority)
                                ?.let { updateCachedInfoLocked(entry, it) }
                        }
                    }
                },
            )

            activePhase = "initialize"
            activeTimeoutMs = timeoutConfig.initializeTimeoutMs
            withTimeout(timeoutConfig.initializeTimeoutMs) {
                withContext(ipcDispatcher) {
                    mainThreadGuard.requireBackgroundThread("initialize")
                    root.initialize(hostConfig, callback)
                }
            }

            activePhase = "fetchCapabilityBinders"
            activeTimeoutMs = timeoutConfig.getPluginInfoTimeoutMs
            val (mediaSource, downloadProvider, lyricsProvider, connectPlugin, settingsProvider, status) =
                withTimeout(timeoutConfig.getPluginInfoTimeoutMs) {
                    withContext(ipcDispatcher) {
                        mainThreadGuard.requireBackgroundThread("fetchCapabilityBinders")
                        val ms: IMediaSourcePlugin? = if (
                            (effectiveCaps and (PluginContract.Capability.CAP_MEDIA_MATCH or
                                PluginContract.Capability.CAP_MEDIA_STREAM or
                                PluginContract.Capability.CAP_PREFETCH)) != 0
                        ) {
                            root.mediaSource
                        } else {
                            null
                        }
                        val dl: IDownloadProvider? =
                            if ((effectiveCaps and PluginContract.Capability.CAP_DOWNLOAD) != 0) root.downloadProvider else null
                        val ly: ILyricsProvider? =
                            if ((effectiveCaps and PluginContract.Capability.CAP_LYRICS) != 0) root.lyricsProvider else null
                        val cn: IConnectPlugin? =
                            if ((effectiveCaps and PluginContract.Capability.CAP_CONNECT_DEVICES) != 0) root.connectPlugin else null
                        val st: IPluginSettingsProvider? =
                            if ((effectiveCaps and PluginContract.Capability.CAP_SETTINGS_SCHEMA) != 0) root.settingsProvider else null
                        val pluginStatus = try {
                            root.status ?: PluginStatus()
                        } catch (_: Throwable) {
                            PluginStatus()
                        }
                        SubBinders(ms, dl, ly, cn, st, pluginStatus)
                    }
                }

            val boundSession = BoundPluginSession(
                discovered = plugin,
                pluginInfo = info,
                initialStatus = status,
                approvedCapabilities = approvedCaps,
                handle = handle,
                root = root,
                mediaSource = mediaSource,
                downloadProvider = downloadProvider,
                lyricsProvider = lyricsProvider,
                connectPlugin = connectPlugin,
                settingsProvider = settingsProvider,
            )

            val deathRecipient = IBinder.DeathRecipient {
                val shouldReconnect = observerFanOut.isSubscribed(plugin.pluginId)
                handleBinderDeath(plugin.pluginId, triggerReconnect = shouldReconnect)
            }
            handle.linkToDeath(deathRecipient)

            synchronized(lock) {
                entry.session = boundSession
                entry.deathRecipient = deathRecipient
                entry.inFlightBind = null
                entry.consecutiveFailures = 0
                entry.nextRetryAllowedAtMs = 0L
                updateStateLocked(entry, PluginConnectionState.CONNECTED)
                updateCachedInfoLocked(entry, info.copy(defaultPriority = livePriority ?: info.defaultPriority))
                if (supportsV11(boundSession)) {
                    entry.conditionsJob = scope.launch(ipcDispatcher) {
                        var previous = initialConditions
                        deviceConditionsProvider.conditions.collect { latest ->
                            if (previous != latest && trustStore.isPluginEnabled(plugin)) {
                                previous = latest
                                runCatching { root.onDeviceConditionsChanged(latest.writeHostConfigExtras(Bundle())) }
                            }
                        }
                    }
                }
                if (entry.activeLeases == 0) {
                    scheduleIdleUnbindLocked(entry)
                }
            }
            recordStatus(plugin.pluginId, status)
            callbackListener.onStatusChanged(plugin.pluginId, status)
            return PluginHostResult.Success(boundSession)
        } catch (_: TimeoutCancellationException) {
            return failBind(
                entry,
                handle,
                plugin.pluginId,
                PluginHostError.Timeout(plugin.pluginId, activePhase, activeTimeoutMs),
                degraded = true,
            )
        } catch (cancel: CancellationException) {
            handle?.unbind()
            synchronized(lock) {
                entry.inFlightBind = null
                if (entry.session == null) {
                    updateStateLocked(entry, PluginConnectionState.IDLE)
                }
            }
            throw cancel
        } catch (mainErr: MainThreadException) {
            return failBind(entry, handle, plugin.pluginId, mainErr.hostError)
        } catch (error: Throwable) {
            return failBind(
                entry,
                handle,
                plugin.pluginId,
                PluginHostError.BindingFailed(plugin.pluginId, error.message ?: "Failed to bind ${plugin.pluginId}", error),
                degraded = true,
            )
        }
    }

    private data class SubBinders(
        val mediaSource: IMediaSourcePlugin?,
        val downloadProvider: IDownloadProvider?,
        val lyricsProvider: ILyricsProvider?,
        val connectPlugin: IConnectPlugin?,
        val settingsProvider: IPluginSettingsProvider?,
        val status: PluginStatus,
    )

    private fun failBind(
        entry: ManagedPlugin,
        handle: ServiceBindingHandle?,
        pluginId: String,
        error: PluginHostError,
        degraded: Boolean = false,
    ): PluginHostResult<BoundPluginSession> {
        handle?.unbind()
        synchronized(lock) {
            entry.inFlightBind = null
            entry.session = null
            entry.deathRecipient = null
            entry.consecutiveFailures += 1
            val delayMs = computeBackoffMs(entry.consecutiveFailures)
            entry.nextRetryAllowedAtMs = System.currentTimeMillis() + delayMs
            updateStateLocked(entry, if (degraded) PluginConnectionState.DEGRADED else PluginConnectionState.IDLE)
        }
        return PluginHostResult.Failure(error)
    }

    /** Short description of a call result for the debug journal, such as a stream's status. */
    private fun describeValue(value: Any?): String = runCatching {
        when (value) {
            null, Unit -> ""
            is com.music.spotui.plugin.api.v1.StreamResult -> buildString {
                append(" (stream status ").append(value.status)
                append(", transport ").append(
                    when (value.transportType) {
                        PluginContract.TransportType.URL -> "URL"
                        PluginContract.TransportType.PIPE_FD -> "pipe"
                        PluginContract.TransportType.SEEKABLE_FD -> "seekable file"
                        else -> value.transportType.toString()
                    },
                )
                value.streamUrl?.takeIf { it.isNotBlank() }?.let { append(", ").append(ExtensionDebug.describeUrl(it)) }
                value.audio?.let { audio ->
                    append(", ").append(audio.mimeType)
                    if (audio.bitrateKbps > 0) append(' ').append(audio.bitrateKbps).append(" kbps")
                    if (audio.sampleRateHz > 0) append(' ').append(audio.sampleRateHz).append(" Hz")
                }
                if (value.introPrefixBytes > 0) append(", intro ").append(value.introPrefixBytes).append(" bytes")
                if (!value.drmScheme.isNullOrBlank()) append(", protected ").append(value.drmScheme)
                value.error?.let { append(", error ").append(errorName(it.code)).append(' ').append(it.message) }
                append(')')
            }
            is com.music.spotui.plugin.api.v1.MatchResult -> " (matched=${value.matched}, confidence=${value.confidence})"
            is Collection<*> -> " (${value.size} item(s))"
            is Boolean, is Number -> " ($value)"
            else -> ""
        }
    }.getOrDefault("")

    /** Error text for the debug journal, including the plugin's own error code when it reported one. */
    private fun describeError(error: PluginHostError): String = when (error) {
        is PluginHostError.PluginReported ->
            "${errorName(error.pluginError.code)}: ${error.pluginError.message.ifBlank { "no message" }}"
        else -> "${error.javaClass.simpleName}: ${error.message}" +
            ((error as? PluginHostError.BindingFailed)?.cause?.let { " [${it.javaClass.simpleName}]" } ?: "")
    }

    private fun errorName(code: Int): String = when (code) {
        PluginContract.ErrorCode.ERROR_NONE -> "NONE"
        PluginContract.ErrorCode.ERROR_UNKNOWN -> "UNKNOWN"
        PluginContract.ErrorCode.ERROR_NETWORK -> "NETWORK"
        PluginContract.ErrorCode.ERROR_NOT_FOUND -> "NOT_FOUND"
        PluginContract.ErrorCode.ERROR_AUTH_REQUIRED -> "AUTH_REQUIRED"
        PluginContract.ErrorCode.ERROR_RATE_LIMITED -> "RATE_LIMITED"
        PluginContract.ErrorCode.ERROR_ACCOUNT_SUSPENDED -> "ACCOUNT_SUSPENDED"
        PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE -> "QUALITY_UNAVAILABLE"
        PluginContract.ErrorCode.ERROR_INVALID_ARGUMENT -> "INVALID_ARGUMENT"
        PluginContract.ErrorCode.ERROR_UNSUPPORTED -> "UNSUPPORTED"
        PluginContract.ErrorCode.ERROR_CANCELLED -> "CANCELLED"
        PluginContract.ErrorCode.ERROR_HOST_REJECTED -> "HOST_REJECTED"
        else -> "ERROR_$code"
    }

    internal fun handleBinderDeath(pluginId: String, triggerReconnect: Boolean, expected: BoundPluginSession? = null) {
        ExtensionDebug.processLost(
            pluginId,
            "Extension process ended or its connection was lost" + if (triggerReconnect) "; reconnecting" else "",
        )
        val oldSession: BoundPluginSession?
        val oldRecipient: IBinder.DeathRecipient?
        val discoveredForReconnect: DiscoveredPlugin?
        val attempt: Int

        synchronized(lock) {
            val entry = entries[pluginId] ?: return
            if (expected != null && entry.session !== expected) return
            entry.idleJob?.cancel()
            entry.idleJob = null
            oldSession = entry.session
            oldRecipient = entry.deathRecipient
            entry.session = null
            entry.deathRecipient = null
            entry.activeLeases = 0
            discoveredForReconnect = oldSession?.discovered
            entry.consecutiveFailures += 1
            attempt = entry.consecutiveFailures
            if (triggerReconnect && discoveredForReconnect != null && attempt <= timeoutConfig.maxReconnectAttempts) {
                updateStateLocked(entry, PluginConnectionState.RECONNECTING)
                scheduleReconnectLocked(entry, discoveredForReconnect, attempt)
            } else {
                updateStateLocked(entry, PluginConnectionState.IDLE)
            }
        }

        if (oldSession != null) {
            if (oldRecipient != null) {
                oldSession.handle.unlinkToDeath(oldRecipient)
            }
            oldSession.handle.unbind()
        }
    }

    private fun scheduleReconnectLocked(entry: ManagedPlugin, plugin: DiscoveredPlugin, attempt: Int) {
        entry.reconnectJob?.cancel()
        val delayMs = computeBackoffMs(attempt)
        entry.reconnectJob = scope.launch {
            delay(delayMs)
            if (trustStore.isPluginEnabled(plugin)) {
                acquireSession(plugin)
            }
        }
    }

    internal fun computeBackoffMs(failureCount: Int): Long {
        val shift = (failureCount - 1).coerceIn(0, 10)
        val raw = timeoutConfig.reconnectInitialBackoffMs * (1L shl shift)
        return min(raw, timeoutConfig.reconnectMaxBackoffMs)
    }

    private fun incrementLease(pluginId: String) {
        synchronized(lock) {
            val entry = entries.getOrPut(pluginId) { ManagedPlugin(pluginId) }
            entry.idleJob?.cancel()
            entry.idleJob = null
            entry.activeLeases += 1
        }
    }

    private fun releaseLease(pluginId: String) {
        synchronized(lock) {
            val entry = entries[pluginId] ?: return
            entry.activeLeases = (entry.activeLeases - 1).coerceAtLeast(0)
            if (entry.activeLeases == 0 && entry.session != null) {
                scheduleIdleUnbindLocked(entry)
            }
        }
    }

    private fun scheduleIdleUnbindLocked(entry: ManagedPlugin) {
        entry.idleJob?.cancel()
        val idleMs = timeoutConfig.idleUnbindTimeoutMs
        if (idleMs <= 0L) return
        entry.idleJob = scope.launch {
            delay(idleMs)
            val shouldClose = synchronized(lock) {
                entry.activeLeases == 0 && entry.session != null
            }
            if (shouldClose) {
                unbind(entry.pluginId)
            }
        }
    }

    private suspend fun teardownSession(
        session: BoundPluginSession?,
        recipient: IBinder.DeathRecipient?,
    ) {
        if (session == null) return
        withContext(NonCancellable) {
            if (recipient != null) {
                session.handle.unlinkToDeath(recipient)
            }
            try {
                withTimeout(timeoutConfig.initializeTimeoutMs) {
                    withContext(ipcDispatcher) {
                        mainThreadGuard.requireBackgroundThread("shutdown")
                        session.root.shutdown()
                    }
                }
            } catch (_: Throwable) {
                // Best-effort shutdown before unbinding.
            } finally {
                session.handle.unbind()
            }
        }
    }

    private fun validateTrustAndCompatibility(plugin: DiscoveredPlugin): PluginHostError? {
        if (!plugin.compatibility.isCompatible) {
            return PluginHostError.IncompatibleApi(
                pluginId = plugin.pluginId,
                pluginApiVersion = plugin.apiVersion,
                pluginMinHostApiVersion = plugin.minHostApiVersion,
            )
        }
        return when (trustStore.approvalStateFor(plugin)) {
            PluginApprovalState.PENDING_APPROVAL -> PluginHostError.NotApproved(plugin.packageName)
            PluginApprovalState.REVOKED_CERT_CHANGED -> {
                val expected = trustStore.getRecord(plugin.packageName)?.signingCertSha256.orEmpty()
                PluginHostError.CertificateMismatch(plugin.packageName, expected, plugin.signingCertSha256)
            }
            PluginApprovalState.APPROVED_DISABLED -> PluginHostError.Disabled(plugin.pluginId)
            PluginApprovalState.APPROVED_ENABLED -> {
                if (!plugin.isValid) {
                    PluginHostError.BindingFailed(
                        plugin.pluginId,
                        plugin.validationErrors.joinToString("; ").ifBlank { "Invalid plugin manifest" },
                    )
                } else {
                    null
                }
            }
        }
    }

    /** Sends credential-free authentication state to active approved Connect plugins. */
    suspend fun notifyHostAuthenticationChanged(serviceId: String, expiresAtEpochMs: Long, signedOut: Boolean) {
        val sessions = synchronized(lock) { entries.values.mapNotNull { it.session } }
        withContext(ipcDispatcher) {
            val state = Bundle().apply {
                putLong(PluginContract.ExtraKeys.AUTH_EXPIRES_AT_MS, expiresAtEpochMs)
                putBoolean(PluginContract.ExtraKeys.AUTH_SIGNED_OUT, signedOut)
            }
            for (session in sessions) {
                val isConnectTarget = session.hasEffectiveCapability(PluginContract.Capability.CAP_CONNECT_DEVICES)
                val isBundleTarget = session.discovered.isSandboxedBundle &&
                    session.discovered.pluginId == serviceId
                if (supportsV11(session) &&
                    (isConnectTarget || isBundleTarget) &&
                    trustStore.isPluginEnabled(session.discovered)
                ) {
                    runCatching { session.root.onHostAuthChanged(serviceId, state) }
                }
            }
        }
    }

    private fun supportsV11(session: BoundPluginSession): Boolean =
        session.discovered.apiVersion >= 2 && session.pluginInfo.apiVersion >= 2

    private fun updateCachedInfoLocked(entry: ManagedPlugin, info: PluginInfo) {
        entry.cachedPluginInfo = info
        _cachedPluginInfos.value = _cachedPluginInfos.value + (entry.pluginId to info)
    }

    private fun buildHostConfig(conditions: DeviceConditions): Bundle {
        val bundle = Bundle().apply {
            putString(PluginContract.ExtraKeys.HOST_LOCALE_TAG, hostLocaleProvider())
            putString(PluginContract.ExtraKeys.HOST_APP_VERSION, hostAppVersionProvider())
            // Tells extensions that a seekable file descriptor may still be growing while it plays.
            putBoolean(com.music.spotui.plugin.host.media.PluginStreamBridge.EXTRA_PROGRESSIVE_FD, true)
        }
        conditions.writeHostConfigExtras(bundle)
        return bundle
    }

    private fun updateStateLocked(entry: ManagedPlugin, next: PluginConnectionState) {
        if (next != PluginConnectionState.CONNECTED && next != PluginConnectionState.BINDING) {
            entry.callbackOwner = null
            entry.conditionsJob?.cancel()
            entry.conditionsJob = null
        }
        if (entry.state != next) {
            entry.state = next
            _connectionStates.value = _connectionStates.value + (entry.pluginId to next)
        }
    }
}
