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
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import kotlin.math.min

/** The [PluginHostError.BindingFailed] message of a call that needed a running session and found none. */
const val SESSION_NOT_RUNNING = "Extension is not running"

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
        /**
         * Counts the times the session was closed or lost while calls may have held leases. A
         * lease taken before that no longer counts when it is released, so it cannot cancel a
         * lease taken on the next session.
         */
        var leaseGeneration: Long = 0L
        var idleJob: Job? = null
        /** Monotonic time (ms) at which the session last became idle; 0 while a call runs. */
        var idleSinceMs: Long = 0L
        /**
         * Monotonic time (ms) at which a call last ran in the extension or a session was bound. A
         * call that was never sent does not count as use: its idle window keeps this start.
         */
        var lastActivityMs: Long = 0L
        /** Monotonic time (ms) at which the last call that counts as use returned. */
        var lastUseMs: Long = 0L
        var reconnectJob: Job? = null
        var inFlightBind: Deferred<PluginHostResult<BoundPluginSession>>? = null
        /**
         * Whether [inFlightBind]'s steps are foreground calls. A foreground caller that joins an
         * ordinary bind sets it, and the bind's remaining steps are then admitted as foreground.
         */
        var inFlightBindForeground: java.util.concurrent.atomic.AtomicBoolean? = null
        /**
         * Teardowns of earlier sessions that are still running outside the lock (shutdown and
         * unbind). A new bind waits for them, because an isolated slot is reused for the same
         * extension and an unbind that finished after the new load would unload the new session.
         */
        val teardowns: MutableList<CompletableDeferred<Unit>> = mutableListOf()
        var cachedPluginInfo: PluginInfo? = null
        var consecutiveFailures: Int = 0
        var nextRetryAllowedAtMs: Long = 0L
        var state: PluginConnectionState = PluginConnectionState.IDLE
    }

    private val entries = linkedMapOf<String, ManagedPlugin>()

    /**
     * Holds handed over by calls that returned a stream which still needs its producer, keyed by
     * the stream's file descriptor, until the stream bridge adopts them. Guarded by [lock].
     */
    private val handoffs = java.util.IdentityHashMap<Any, HeldLease>()

    /**
     * Threads for calls into extension processes, including the calls that bind an extension. A
     * Binder call cannot be cancelled or interrupted, so a caller waits for a call only up to its
     * deadline (see [DeadlineCalls]); a call that has not returned by then keeps its thread until
     * it returns. Calls are admitted per extension instance before they are queued: one instance
     * holds at most [CALLS_PER_INSTANCE] threads, and ordinary calls (everything except foreground
     * playback starts, stream continuations, station starts, download cancellations and the binds
     * they cause) leave [FOREGROUND_RESERVE] threads free. An extension that stops answering
     * therefore cannot hold up a foreground start on another extension; see [DeadlineCalls] for
     * the limit of a fixed number of threads.
     */
    private val calls = DeadlineCalls(
        CALL_THREADS,
        "PluginCall",
        perKey = CALLS_PER_INSTANCE,
        ordinaryPerKey = CALLS_PER_INSTANCE - 1,
        ordinaryTotal = CALL_THREADS - FOREGROUND_RESERVE,
    )

    /**
     * Threads for the shutdown calls of teardowns. A shutdown that has not started by its
     * deadline is withdrawn, so shutdowns that do not return cannot make later ones run late.
     */
    private val shutdownCalls = DeadlineCalls(SHUTDOWN_THREADS, "PluginTeardown")

    /**
     * Threads that release connections (unbind) and clean up after a lost process. A release
     * always runs, even after its caller has stopped waiting for it. These threads are separate
     * from the shutdown threads, so a shutdown that does not return cannot delay a release.
     */
    private val releaseCalls = DeadlineCalls(RELEASE_THREADS, "PluginRelease")

    /**
     * Connections whose release is queued or running. A connection is queued for release once,
     * and a new bind is refused while [MAX_PENDING_RELEASES] releases have not finished, so
     * releases that do not return cannot make the queue of connections grow. Guarded by [lock].
     */
    private val pendingReleases: MutableSet<ServiceBindingHandle> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    /**
     * Root binders whose `initialize` call has started and not returned, including one whose bind
     * gave up on it. A second bind that reaches the same service instance is refused until it
     * returns, so a late initialize cannot replace the callback of the session bound since.
     * Guarded by [lock].
     */
    private val initializingRoots: MutableSet<IBinder> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    /**
     * Root binders of extensions whose shutdown call is running, keyed by plugin ID. Guarded by
     * [lock]. The shutdown call itself adds and removes its entry, so the entry lasts exactly as
     * long as the call, including a call that outlived its deadline. Such an extension is not
     * asked to shut down again, and a bind that reaches the same service instance is refused
     * until the call returns, so a late shutdown cannot close what a new session has just set up.
     */
    private val stuckShutdowns = mutableMapOf<String, IBinder>()

    /**
     * Longest time a stream's handed-over hold waits for the stream bridge to adopt it. The
     * bridge adopts a stream right after the call that returned it; tests shorten the wait.
     */
    @Volatile
    internal var handoffMaxMs: Long = HANDOFF_MAX_MS

    /** Longest wait of a bind or teardown for a connection release; tests shorten it. */
    @Volatile
    internal var releaseWaitMs: Long = TEARDOWN_UNBIND_MARGIN_MS

    /**
     * Optional idle window per extension, in milliseconds. A null result keeps
     * [HostTimeoutConfig.idleUnbindTimeoutMs]; a value of 0 or less keeps the session bound. The
     * host app uses it to close extensions it is not using sooner while it is in the background,
     * which frees their processes.
     */
    @Volatile
    var idleUnbindPolicy: ((pluginId: String) -> Long?)? = null

    /**
     * Most extensions kept bound at once; 0, the default, sets no limit. When a bind brings the
     * number of bound extensions above the limit, the extensions that have been idle longest are
     * closed until it is met again. Only extensions without a call in progress, a hold
     * ([holdLease], for example a stream that is playing) or a playback observer subscription are
     * closed, and never the one just bound, so the limit can be exceeded while more extensions
     * are working. Each extension runs in its own process, so the limit bounds the memory that
     * extensions keep while they wait for work.
     */
    @Volatile
    var boundSessionLimit: Int = 0

    /**
     * Applies the current [idleUnbindPolicy] to every bound extension that has no call in
     * progress. Time already spent idle counts toward the new window.
     */
    fun refreshIdleUnbind() {
        synchronized(lock) {
            for (entry in entries.values) {
                if (entry.activeLeases == 0 && entry.session != null) {
                    scheduleIdleUnbindLocked(entry, keepIdleSince = true)
                }
            }
        }
    }

    /**
     * Keeps [pluginId]'s session from being closed as idle until the returned handle is closed,
     * for work that runs in the extension after the call that started it has returned (a download
     * that reports progress through callbacks, for example). Closing the handle more than once
     * has no further effect. A lease taken while the extension is not bound is kept for the
     * session that binds next.
     *
     * With [maxHoldMs] above 0 the lease is released on its own after that time, which bounds the
     * effect of a handle whose owner never closes it.
     */
    fun holdLease(pluginId: String, maxHoldMs: Long = 0L): AutoCloseable {
        val lease = HeldLease(pluginId, incrementLease(pluginId))
        lease.limit(maxHoldMs)
        return lease
    }

    /**
     * Like [holdLease], but only while [pluginId] is bound. The check and the hold are taken under
     * one lock, so an idle close cannot run between them. Returns null when it is not bound.
     */
    fun holdLeaseIfBound(pluginId: String, maxHoldMs: Long = 0L): AutoCloseable? {
        val generation = synchronized(lock) {
            val entry = entries[pluginId]?.takeIf { it.session != null } ?: return null
            takeLeaseLocked(entry)
        }
        return HeldLease(pluginId, generation).also { it.limit(maxHoldMs) }
    }

    /**
     * Returns the hold for a stream that [execute] returned for [pluginId], identified by its file
     * descriptor [stream]. The call that produced the stream handed a short hold over before its
     * own lease ended, so the session cannot be closed as idle between the call and this
     * adoption; the hold then gets [maxHoldMs] as its limit. Returns null when there is no
     * handed-over hold for the stream: its session was closed or lost before or after the call
     * returned, so its producer is gone, or the hold was not adopted within [handoffMaxMs]. A
     * session bound since then is never held for such a stream.
     */
    fun adoptProducerLease(pluginId: String, stream: Any, maxHoldMs: Long): AutoCloseable? {
        // Taking the hold out of the waiting list under the lock decides the race with its own
        // time limit: from here on, that limit can no longer release it.
        val (handed, current) = synchronized(lock) {
            val held = handoffs.remove(stream) ?: return null
            held.handoffKey = null
            val entry = entries[pluginId]
            held to (held.pluginId == pluginId && entry?.session != null && entry.leaseGeneration == held.generation)
        }
        if (current && handed.limit(maxHoldMs)) return handed
        handed.close()
        return null
    }

    /**
     * One hold on an extension's session. It is released once, by [close] or when its time limit
     * passes. [generation] ties it to the session it was taken on, as for a call's lease.
     */
    private inner class HeldLease(val pluginId: String, val generation: Long) : AutoCloseable {
        private val released = java.util.concurrent.atomic.AtomicBoolean(false)
        private val expiry = java.util.concurrent.atomic.AtomicReference<Job?>(null)

        /** Key in [handoffs] while the hold waits to be adopted by the stream bridge. */
        @Volatile
        var handoffKey: Any? = null

        /**
         * Replaces the time limit with [maxHoldMs] from now; 0 or less removes it. Returns false
         * when the hold has already been released.
         */
        fun limit(maxHoldMs: Long): Boolean = schedule(maxHoldMs, onlyWhileWaiting = false)

        /**
         * Sets the limit of a hold that waits in [handoffs] for the stream bridge. When it passes,
         * it releases the hold only if the hold is still waiting there, so a hold that
         * [adoptProducerLease] took out first is kept. Called with [lock] held.
         */
        fun limitWhileWaiting(maxHoldMs: Long): Boolean = schedule(maxHoldMs, onlyWhileWaiting = true)

        private fun schedule(maxHoldMs: Long, onlyWhileWaiting: Boolean): Boolean {
            val next = if (maxHoldMs > 0L) {
                scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    delay(maxHoldMs)
                    if (!onlyWhileWaiting || leaveHandoffs()) close()
                }
            } else {
                null
            }
            expiry.getAndSet(next)?.cancel()
            // The hold may have been released while the new timer was being stored.
            if (released.get()) {
                expiry.getAndSet(null)?.cancel()
                return false
            }
            next?.start()
            return true
        }

        /** Takes this hold out of [handoffs] if it is still waiting there; false when it was adopted. */
        private fun leaveHandoffs(): Boolean = synchronized(lock) {
            val key = handoffKey ?: return@synchronized false
            if (handoffs[key] !== this) return@synchronized false
            handoffs.remove(key)
            handoffKey = null
            true
        }

        override fun close() {
            if (released.compareAndSet(false, true)) {
                expiry.getAndSet(null)?.cancel()
                releaseLease(pluginId, generation)
                handoffKey?.let { key ->
                    synchronized(lock) { if (handoffs[key] === this) handoffs.remove(key) }
                }
            }
        }
    }
    private val _connectionStates = MutableStateFlow<Map<String, PluginConnectionState>>(emptyMap())

    /** Connection lifecycle state per plugin ID. */
    val connectionStates: StateFlow<Map<String, PluginConnectionState>> = _connectionStates.asStateFlow()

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
     * Ensures [plugin] is bound, runs [block] on a call thread under [timeoutMs], and manages
     * active leases and idle unbinding.
     *
     * [foreground] marks a call that a listener is waiting for (a playback start, the continuation
     * of a stream that is playing, a station start) or that cleans up (a download cancellation);
     * such calls may use the threads that ordinary calls leave free. The default follows the
     * operation name; callers that know a playback call is speculative pass false.
     *
     * With [onlyIfBound] the call runs only on a session that is already bound and never binds
     * one; when there is none it fails with [BindingFailed] carrying [SESSION_NOT_RUNNING].
     *
     * With [extendsIdle] false the call does not count as use: an idle session keeps the start of
     * its idle window, so it still closes when the window ends. This is for speculative calls
     * (for example prefetch hints to a fallback extension that is running anyway), which should
     * not keep an extension process alive on their own.
     *
     * Never executes Binder IPC on the Android main thread.
     */
    suspend fun <T> execute(
        plugin: DiscoveredPlugin,
        operationName: String,
        timeoutMs: Long,
        foreground: Boolean = operationName in FOREGROUND_OPERATIONS,
        onlyIfBound: Boolean = false,
        extendsIdle: Boolean = true,
        block: (BoundPluginSession) -> PluginHostResult<T>,
    ): PluginHostResult<T> {
        val started = System.currentTimeMillis()
        val result = try {
            executeInner(plugin, operationName, timeoutMs, foreground, onlyIfBound, extendsIdle, block)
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
        foreground: Boolean,
        onlyIfBound: Boolean,
        extendsIdle: Boolean,
        block: (BoundPluginSession) -> PluginHostResult<T>,
    ): PluginHostResult<T> {
        val trustFailure = validateTrustAndCompatibility(plugin)
        if (trustFailure != null) {
            return PluginHostResult.Failure(trustFailure)
        }
        // For a call that does not count as use, the start of the current idle window, which the
        // session keeps afterwards; -1 when the session is not idle now (the call then counts).
        val passiveSince = if (extendsIdle) -1L else synchronized(lock) {
            val entry = entries[plugin.pluginId]
            if (entry?.session != null && entry.idleSinceMs > 0L) entry.idleSinceMs else -1L
        }

        // The lease is taken before the session is looked up, so an idle close that is due cannot
        // close the session between the lookup and the call.
        var leaseGeneration = incrementLease(plugin.pluginId)
        var sent = false
        try {
            val sessionResult = if (onlyIfBound) {
                synchronized(lock) { entries[plugin.pluginId]?.session }
                    ?.let { PluginHostResult.Success(it) }
                    ?: PluginHostResult.Failure(PluginHostError.BindingFailed(plugin.pluginId, SESSION_NOT_RUNNING))
            } else {
                acquireSession(plugin, foreground)
            }
            val session = when (sessionResult) {
                is PluginHostResult.Success -> sessionResult.value
                is PluginHostResult.Failure -> return sessionResult.also { sent = true }
            }
            leaseGeneration = renewLease(plugin.pluginId, session, leaseGeneration)
            return try {
                // The caller gets its result or its timeout on time; a call that is still running
                // at the deadline keeps its thread, and a result it returns later is closed.
                val outcome = calls.run<PluginHostResult<T>>(
                    deadlineMs = timeoutMs,
                    withdrawIfLate = true,
                    key = session.root.asBinder(),
                    foreground = foreground,
                    onUnclaimed = { late -> unclaimedReturned(plugin.pluginId, operationName, late.getOrNull()) },
                ) {
                    if (passiveSince < 0L) markActivity(plugin.pluginId)
                    try {
                        mainThreadGuard.requireBackgroundThread(operationName)
                        block(session)
                    } finally {
                        if (passiveSince < 0L) markActivity(plugin.pluginId)
                    }
                }
                sent = outcome !is DeadlineCalls.Outcome.Withdrawn
                when (outcome) {
                    is DeadlineCalls.Outcome.Returned -> outcome.result.getOrThrow()
                        .also { handOffProducerLease(plugin.pluginId, session, leaseGeneration, it) }
                    DeadlineCalls.Outcome.Withdrawn -> {
                        ExtensionDebug.record(
                            plugin.pluginId, ExtensionDebug.Kind.CALL, ExtensionDebug.Level.WARN,
                            "$operationName not sent within $timeoutMs ms: earlier calls to this extension have not returned",
                            timeoutMs,
                        )
                        PluginHostResult.Failure(PluginHostError.Timeout(plugin.pluginId, operationName, timeoutMs))
                    }
                    is DeadlineCalls.Outcome.Late -> {
                        ExtensionDebug.record(
                            plugin.pluginId, ExtensionDebug.Kind.CALL, ExtensionDebug.Level.WARN,
                            "$operationName did not return within $timeoutMs ms; the caller continued without it",
                            timeoutMs,
                        )
                        PluginHostResult.Failure(PluginHostError.Timeout(plugin.pluginId, operationName, timeoutMs))
                    }
                }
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
        } catch (cancel: CancellationException) {
            sent = true
            throw cancel
        } finally {
            releaseLease(plugin.pluginId, leaseGeneration, unsent = !sent, passiveSince = passiveSince)
        }
    }

    /**
     * Acquires an active [BoundPluginSession] for [plugin], binding lazily if needed. A bind that
     * this starts counts as a [foreground] call when the caller's call does.
     * Callers using [execute] get automatic lease management; direct callers should prefer [execute].
     */
    suspend fun acquireSession(plugin: DiscoveredPlugin, foreground: Boolean = true): PluginHostResult<BoundPluginSession> {
        validateTrustAndCompatibility(plugin)?.let { return PluginHostResult.Failure(it) }

        var raised = false
        val deferred = synchronized(lock) {
            val entry = entries.getOrPut(plugin.pluginId) { ManagedPlugin(plugin.pluginId) }
            entry.idleJob?.cancel()
            entry.idleJob = null
            val existing = entry.session
            if (existing != null) {
                // A caller without a lease (a warm-up, for example) counts as use: the idle
                // window starts again instead of being left cancelled.
                if (entry.activeLeases == 0) scheduleIdleUnbindLocked(entry)
                return PluginHostResult.Success(existing)
            }
            val currentBind = entry.inFlightBind
            if (currentBind != null && currentBind.isActive) {
                // A foreground caller that joins an ordinary bind raises the bind's priority,
                // so its remaining steps may use the threads kept for foreground calls.
                val priority = entry.inFlightBindForeground
                if (foreground && priority != null && !priority.getAndSet(true)) raised = true
                currentBind
            } else {
                updateStateLocked(entry, PluginConnectionState.BINDING)
                val priority = java.util.concurrent.atomic.AtomicBoolean(foreground)
                val created = scope.async {
                    performBindAndInitialize(plugin, entry, priority)
                }
                entry.inFlightBind = created
                entry.inFlightBindForeground = priority
                created
            }
        }
        if (raised) calls.priorityRaised()
        return deferred.await()
    }

    /**
     * Unbinds [pluginId] immediately, calling `shutdown()` on a background dispatcher if bound.
     */
    suspend fun unbind(pluginId: String) {
        val callerJob = currentCoroutineContext()[Job]
        val sessionToClose: BoundPluginSession?
        val recipientToUnlink: IBinder.DeathRecipient?
        val teardown: CompletableDeferred<Unit>?
        val entry: ManagedPlugin
        synchronized(lock) {
            entry = entries[pluginId] ?: return
            if (entry.idleJob !== callerJob) {
                entry.idleJob?.cancel()
            }
            entry.idleJob = null
            if (entry.reconnectJob !== callerJob) {
                entry.reconnectJob?.cancel()
            }
            entry.reconnectJob = null
            cancelInFlightBindLocked(entry)
            sessionToClose = entry.session
            recipientToUnlink = entry.deathRecipient
            entry.session = null
            entry.deathRecipient = null
            entry.activeLeases = 0
            entry.leaseGeneration += 1
            updateStateLocked(entry, PluginConnectionState.IDLE)
            teardown = beginTeardownLocked(entry, sessionToClose)
        }
        teardownSession(sessionToClose, recipientToUnlink, entry, teardown)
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
            handoffs.clear()
            _connectionStates.value = emptyMap()
            list
        }
        // The sessions are released on the release threads, so closing the host makes no call
        // into an extension process on the caller's thread, which can be the main thread.
        for ((session, recipient) in toClose) {
            if (session != null) launchRelease(session.handle, recipient)
        }
        scope.cancel()
    }

    private suspend fun performBindAndInitialize(
        plugin: DiscoveredPlugin,
        entry: ManagedPlugin,
        priority: java.util.concurrent.atomic.AtomicBoolean,
    ): PluginHostResult<BoundPluginSession> {
        val foreground: () -> Boolean = { priority.get() }
        var handle: ServiceBindingHandle? = null
        var activePhase = "bind"
        var activeTimeoutMs = timeoutConfig.bindConnectTimeoutMs
        // unbind(), an idle close and close() cancel this job under the lock when they replace
        // the bind; a cancelled bind leaves the entry's state to them.
        val bindJob = currentCoroutineContext()[Job]
        // A handle returned just as the bind is cancelled or times out is dropped by withTimeout;
        // it is kept here so that the failure paths below still release it.
        val connected = java.util.concurrent.atomic.AtomicReference<ServiceBindingHandle?>(null)
        try {
            awaitTeardowns(entry)
            // Approval is checked again after the wait: an uninstall or a disable that ran while
            // this bind waited for the previous session's teardown has withdrawn it.
            validateTrustAndCompatibility(plugin)?.let { return failBind(entry, null, plugin.pluginId, it) }
            if (synchronized(lock) { pendingReleases.size } >= MAX_PENDING_RELEASES) {
                return failBind(
                    entry, null, plugin.pluginId,
                    PluginHostError.BindingFailed(plugin.pluginId, "Earlier extension connections are still being released"),
                )
            }
            handle = withTimeout(timeoutConfig.bindConnectTimeoutMs) {
                connector.bind(plugin.componentName).also { connected.set(it) }
            }
            val stuckRoot = synchronized(lock) { stuckShutdowns[plugin.pluginId] }
            if (stuckRoot != null && stuckRoot === handle.rootBinder.asBinder()) {
                return failBind(
                    entry, handle, plugin.pluginId,
                    PluginHostError.BindingFailed(plugin.pluginId, "The extension has not returned from its previous shutdown"),
                )
            }

            val approvedCaps = trustStore.approvedCapabilitiesFor(plugin)
            val root = handle.rootBinder
            val rootKey = root.asBinder()

            activePhase = "getPluginInfo"
            activeTimeoutMs = timeoutConfig.getPluginInfoTimeoutMs
            val info = bindPhase(plugin.pluginId, rootKey, foreground, "getPluginInfo", timeoutConfig.getPluginInfoTimeoutMs) {
                root.getPluginInfo(PluginContract.API_VERSION)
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
            bindPhase(plugin.pluginId, rootKey, foreground, "initialize", timeoutConfig.initializeTimeoutMs) {
                // The root is marked on the call thread, when the call is really sent, and
                // unmarked when it returns, also after this bind has given up on it.
                if (!synchronized(lock) { initializingRoots.add(rootKey) }) {
                    throw IllegalStateException("The extension has not returned from an earlier initialization")
                }
                try {
                    root.initialize(hostConfig, callback)
                } finally {
                    synchronized(lock) { initializingRoots.remove(rootKey) }
                }
            }

            activePhase = "fetchCapabilityBinders"
            activeTimeoutMs = timeoutConfig.getPluginInfoTimeoutMs
            val subBinders =
                bindPhase(plugin.pluginId, rootKey, foreground, "fetchCapabilityBinders", timeoutConfig.getPluginInfoTimeoutMs) {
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
                    // API 1.5. Asked only when the extension declares the radio capability,
                    // so older extensions never see the new transaction.
                    val radio: com.music.spotui.plugin.api.v1.IRadioProvider? =
                        if ((effectiveCaps and PluginContract.Capability.CAP_RADIO) != 0) root.radioProvider else null
                    // API 1.6, asked the same way for the library capability.
                    val library: com.music.spotui.plugin.api.v1.IMusicLibraryProvider? =
                        if ((effectiveCaps and PluginContract.Capability.CAP_LIBRARY) != 0) root.libraryProvider else null
                    SubBinders(ms, dl, ly, cn, st, pluginStatus, radio, library)
                }
            val (mediaSource, downloadProvider, lyricsProvider, connectPlugin, settingsProvider, status) = subBinders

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
                radioProvider = subBinders.radioProvider,
                libraryProvider = subBinders.libraryProvider,
            )

            // The recipient acts only while its own session is current: slots are reused, so a
            // late notification for an earlier session must not close the session bound since.
            // A death before the session is installed is remembered, so that the bind fails
            // instead of installing a session whose process has already ended.
            val died = java.util.concurrent.atomic.AtomicBoolean(false)
            val deathRecipient = IBinder.DeathRecipient {
                died.set(true)
                val shouldReconnect = observerFanOut.isSubscribed(plugin.pluginId)
                handleBinderDeath(plugin.pluginId, triggerReconnect = shouldReconnect, expected = boundSession)
            }
            handle.linkToDeath(deathRecipient)
            // Approval is checked once more before the session is installed. An uninstall or a
            // disable withdraws approval before it unbinds, and its unbind cancels this bind under
            // the lock, so a withdrawal after this check is seen as a cancel below.
            val stillApproved = validateTrustAndCompatibility(plugin)

            var overLimit: List<DetachedSession> = emptyList()
            val installed = synchronized(lock) {
                // A cancel after the last suspension point is seen here, because the cancel is
                // made under the same lock. The session is then released instead of installed.
                if (bindJob?.isCancelled == true) return@synchronized false
                if (died.get() || stillApproved != null) return@synchronized null
                entry.session = boundSession
                entry.deathRecipient = deathRecipient
                entry.inFlightBind = null
                entry.consecutiveFailures = 0
                entry.nextRetryAllowedAtMs = 0L
                entry.lastActivityMs = System.nanoTime() / 1_000_000L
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
                overLimit = detachOverLimitLocked(keep = entry)
                true
            }
            // Extensions closed for the limit are torn down on the manager's scope, so this bind
            // returns without waiting for their shutdown.
            for (detached in overLimit) {
                ExtensionDebug.record(
                    detached.entry.pluginId, ExtensionDebug.Kind.LIFECYCLE, ExtensionDebug.Level.INFO,
                    "closed while idle: more than $boundSessionLimit extensions were running", 0L,
                )
                scope.launch { teardownSession(detached.session, detached.recipient, detached.entry, detached.teardown) }
            }
            if (installed == null) {
                runCatching { handle.unlinkToDeath(deathRecipient) }
                val failure = stillApproved ?: PluginHostError.RemoteDead(
                    plugin.pluginId, "The extension process ended while it was being bound",
                )
                val result = failBind(entry, handle, plugin.pluginId, failure, degraded = stillApproved == null)
                if (stillApproved == null && observerFanOut.isSubscribed(plugin.pluginId)) {
                    synchronized(lock) {
                        // The same reconnect a lost session gets, unless something else has
                        // bound or started binding since.
                        if (bindJob?.isCancelled != true && entry.session == null && entry.inFlightBind == null &&
                            entry.consecutiveFailures <= timeoutConfig.maxReconnectAttempts
                        ) {
                            updateStateLocked(entry, PluginConnectionState.RECONNECTING)
                            scheduleReconnectLocked(entry, plugin, entry.consecutiveFailures)
                        }
                    }
                }
                return result
            }
            if (!installed) {
                // The cancellation handler below releases the handle.
                runCatching { handle.unlinkToDeath(deathRecipient) }
                throw CancellationException("Bind of ${plugin.pluginId} was cancelled")
            }
            recordStatus(plugin.pluginId, status)
            callbackListener.onStatusChanged(plugin.pluginId, status)
            return PluginHostResult.Success(boundSession)
        } catch (_: TimeoutCancellationException) {
            return failBind(
                entry,
                handle ?: connected.get(),
                plugin.pluginId,
                PluginHostError.Timeout(plugin.pluginId, activePhase, activeTimeoutMs),
                degraded = true,
            )
        } catch (_: PhaseTimeout) {
            return failBind(
                entry,
                handle ?: connected.get(),
                plugin.pluginId,
                PluginHostError.Timeout(plugin.pluginId, activePhase, activeTimeoutMs),
                degraded = true,
            )
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) { releaseHandle(plugin.pluginId, handle ?: connected.get()) }
            synchronized(lock) {
                // The canceller has reset the entry and may have started another bind since.
                if (bindJob?.isCancelled != true) {
                    entry.inFlightBind = null
                    if (entry.session == null) {
                        updateStateLocked(entry, PluginConnectionState.IDLE)
                    }
                }
            }
            throw cancel
        } catch (mainErr: MainThreadException) {
            return failBind(entry, handle ?: connected.get(), plugin.pluginId, mainErr.hostError)
        } catch (error: Throwable) {
            return failBind(
                entry,
                handle ?: connected.get(),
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
        val radioProvider: com.music.spotui.plugin.api.v1.IRadioProvider? = null,
        val libraryProvider: com.music.spotui.plugin.api.v1.IMusicLibraryProvider? = null,
    )

    private suspend fun failBind(
        entry: ManagedPlugin,
        handle: ServiceBindingHandle?,
        pluginId: String,
        error: PluginHostError,
        degraded: Boolean = false,
    ): PluginHostResult<BoundPluginSession> {
        val bindJob = currentCoroutineContext()[Job]
        withContext(NonCancellable) { releaseHandle(pluginId, handle) }
        synchronized(lock) {
            // A bind that unbind() or an idle close cancelled no longer owns the entry: another
            // bind may have started, or even finished, since.
            if (bindJob?.isCancelled == true) return PluginHostResult.Failure(error)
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
        val oldSession: BoundPluginSession?
        val oldRecipient: IBinder.DeathRecipient?
        val discoveredForReconnect: DiscoveredPlugin?
        val attempt: Int
        val teardown: CompletableDeferred<Unit>?
        val entry: ManagedPlugin

        synchronized(lock) {
            entry = entries[pluginId] ?: return
            if (expected != null && entry.session !== expected) return
            entry.idleJob?.cancel()
            entry.idleJob = null
            oldSession = entry.session
            oldRecipient = entry.deathRecipient
            entry.session = null
            entry.deathRecipient = null
            entry.activeLeases = 0
            entry.leaseGeneration += 1
            discoveredForReconnect = oldSession?.discovered
            entry.consecutiveFailures += 1
            attempt = entry.consecutiveFailures
            if (triggerReconnect && discoveredForReconnect != null && attempt <= timeoutConfig.maxReconnectAttempts) {
                updateStateLocked(entry, PluginConnectionState.RECONNECTING)
                scheduleReconnectLocked(entry, discoveredForReconnect, attempt)
            } else {
                updateStateLocked(entry, PluginConnectionState.IDLE)
            }
            teardown = beginTeardownLocked(entry, oldSession)
        }
        // Recorded only after the check above: a late notice about an earlier session, whose
        // slot has been reused since, is not a loss of the current one.
        ExtensionDebug.processLost(
            pluginId,
            "Extension process ended or its connection was lost" + if (triggerReconnect) "; reconnecting" else "",
        )

        if (oldSession != null) {
            // This runs on the thread that noticed the loss, which can be the main thread (a call
            // that failed during a tap) or a Binder thread. Releasing the session unloads it from
            // its slot, a call into another process, so it is handed straight to a release thread,
            // where nothing can cancel it (closing the host cancels only its coroutines). The
            // recorded teardown ends when the release has finished; a bind waits for it at most
            // the teardown deadline.
            launchRelease(oldSession.handle, oldRecipient) { endTeardown(entry, teardown) }
        }
    }

    /**
     * Runs one bind step, a call into [pluginId]'s service instance [rootKey], on a call thread and
     * waits for it at most [timeoutMs]. Throws [PhaseTimeout] when the deadline passes first; the
     * call then keeps its thread until it returns, and what it returns is closed.
     */
    private suspend fun <T> bindPhase(
        pluginId: String,
        rootKey: IBinder,
        foreground: () -> Boolean,
        phase: String,
        timeoutMs: Long,
        call: () -> T,
    ): T {
        val outcome = calls.run<T>(
            deadlineMs = timeoutMs,
            withdrawIfLate = true,
            key = rootKey,
            foreground = foreground,
            onUnclaimed = { late -> unclaimedReturned(pluginId, phase, late.getOrNull()) },
        ) {
            mainThreadGuard.requireBackgroundThread(phase)
            call()
        }
        return when (outcome) {
            is DeadlineCalls.Outcome.Returned -> outcome.result.getOrThrow()
            else -> {
                ExtensionDebug.record(
                    pluginId, ExtensionDebug.Kind.CALL, ExtensionDebug.Level.WARN,
                    "$phase did not return within $timeoutMs ms", timeoutMs,
                )
                throw PhaseTimeout()
            }
        }
    }

    /** Thrown by [bindPhase] when a bind step did not return within its time limit. */
    private class PhaseTimeout : Exception()

    /**
     * Runs when a call returns whose result no caller received, because the caller's deadline
     * passed or the caller was cancelled. File descriptors in the result are closed here.
     */
    private fun unclaimedReturned(pluginId: String, operationName: String, value: Any?) {
        closeLateValue(value)
        ExtensionDebug.record(
            pluginId, ExtensionDebug.Kind.CALL, ExtensionDebug.Level.INFO,
            "$operationName returned after its caller stopped waiting; the result was closed", 0L,
        )
    }

    /** Records that a call is running in [pluginId] now, for its idle window. */
    private fun markActivity(pluginId: String) {
        synchronized(lock) { entries[pluginId]?.lastActivityMs = System.nanoTime() / 1_000_000L }
    }

    /** Calls admitted into extension processes that have not returned yet. Tests only. */
    internal fun outstandingCallCount(): Int = calls.outstandingCount()

    /** Connection releases that are queued or running. Tests only. */
    internal fun pendingReleaseCount(): Int = synchronized(lock) { pendingReleases.size }

    /** Closes the file descriptors in a result that no caller received. */
    private fun closeLateValue(value: Any?) {
        when (value) {
            is PluginHostResult.Success<*> -> closeLateValue(value.value)
            is com.music.spotui.plugin.api.v1.StreamResult -> {
                value.streamFd?.let { runCatching { it.close() } }
                value.introPrefixFd?.let { runCatching { it.close() } }
            }
            is com.music.spotui.plugin.api.v1.LyricsResult -> value.contentFd?.let { runCatching { it.close() } }
            is AutoCloseable -> runCatching { value.close() }
        }
    }

    /**
     * Asks [session]'s extension to shut down and waits at most the initialize timeout. The call
     * runs on a shutdown thread. An extension whose earlier shutdown has not returned is not
     * asked again, and a shutdown that cannot start in time is withdrawn.
     */
    private suspend fun shutdownWithin(session: BoundPluginSession) {
        val pluginId = session.discovered.pluginId
        val root = session.root.asBinder()
        val deadlineMs = timeoutConfig.initializeTimeoutMs
        if (synchronized(lock) { stuckShutdowns.containsKey(pluginId) }) {
            ExtensionDebug.record(
                pluginId, ExtensionDebug.Kind.LIFECYCLE, ExtensionDebug.Level.WARN,
                "shutdown not sent: an earlier shutdown of this extension has not returned", 0L,
            )
            return
        }
        val outcome = shutdownCalls.run<Unit>(
            deadlineMs = deadlineMs,
            withdrawIfLate = true,
            onUnclaimed = {
                ExtensionDebug.record(
                    pluginId, ExtensionDebug.Kind.LIFECYCLE, ExtensionDebug.Level.INFO,
                    "shutdown returned after its deadline", 0L,
                )
            },
        ) {
            mainThreadGuard.requireBackgroundThread("shutdown")
            // The call marks itself as running for as long as it runs, so the mark cannot
            // outlast it whichever way the waiter ends.
            synchronized(lock) { stuckShutdowns[pluginId] = root }
            try {
                session.root.shutdown()
            } finally {
                synchronized(lock) { if (stuckShutdowns[pluginId] === root) stuckShutdowns.remove(pluginId) }
            }
        }
        val message = when (outcome) {
            is DeadlineCalls.Outcome.Returned -> return
            DeadlineCalls.Outcome.Withdrawn ->
                "shutdown not sent within $deadlineMs ms: shutdowns of other extensions have not returned"
            is DeadlineCalls.Outcome.Late -> "shutdown did not return within $deadlineMs ms; the teardown continued without it"
        }
        ExtensionDebug.record(pluginId, ExtensionDebug.Kind.LIFECYCLE, ExtensionDebug.Level.WARN, message, deadlineMs)
    }

    /**
     * Releases [handle], a connection to [pluginId]'s process, on a release thread and waits for
     * it at most [TEARDOWN_UNBIND_MARGIN_MS]. Errors are ignored, as for a best-effort release.
     * The release runs to its end even when the wait ends first. A connection whose release is
     * already queued or running is not queued again.
     */
    private suspend fun releaseWithin(pluginId: String, name: String, handle: ServiceBindingHandle) {
        if (!synchronized(lock) { pendingReleases.add(handle) }) return
        val outcome = releaseCalls.run<Unit>(releaseWaitMs, withdrawIfLate = false) {
            try {
                handle.unbind()
            } finally {
                synchronized(lock) { pendingReleases.remove(handle) }
            }
        }
        if (outcome is DeadlineCalls.Outcome.Late) {
            ExtensionDebug.record(
                pluginId, ExtensionDebug.Kind.LIFECYCLE, ExtensionDebug.Level.WARN,
                "$name did not return within $releaseWaitMs ms; it continues in the background",
                releaseWaitMs,
            )
        }
    }

    /**
     * Queues the release of [handle] (and the removal of [recipient]) on a release thread without
     * waiting for it, then runs [after]. A connection whose release is already queued or running
     * is not queued again; [after] then runs at once.
     */
    private fun launchRelease(
        handle: ServiceBindingHandle,
        recipient: IBinder.DeathRecipient?,
        after: () -> Unit = {},
    ) {
        if (!synchronized(lock) { pendingReleases.add(handle) }) {
            after()
            return
        }
        releaseCalls.launch {
            try {
                if (recipient != null) runCatching { handle.unlinkToDeath(recipient) }
                handle.unbind()
            } finally {
                synchronized(lock) { pendingReleases.remove(handle) }
                after()
            }
        }
    }

    /** Releases a handle of a bind that failed or was cancelled, away from the calling thread. */
    private suspend fun releaseHandle(pluginId: String, handle: ServiceBindingHandle?) {
        if (handle == null) return
        releaseWithin(pluginId, "unbind", handle)
    }

    private fun scheduleReconnectLocked(entry: ManagedPlugin, plugin: DiscoveredPlugin, attempt: Int) {
        entry.reconnectJob?.cancel()
        val delayMs = computeBackoffMs(attempt)
        entry.reconnectJob = scope.launch {
            delay(delayMs)
            if (trustStore.isPluginEnabled(plugin)) {
                // No listener waits for a reconnect, so it does not use the foreground threads.
                acquireSession(plugin, foreground = false)
            }
        }
    }

    internal fun computeBackoffMs(failureCount: Int): Long {
        val shift = (failureCount - 1).coerceIn(0, 10)
        val raw = timeoutConfig.reconnectInitialBackoffMs * (1L shl shift)
        return min(raw, timeoutConfig.reconnectMaxBackoffMs)
    }

    /** Takes one lease on [pluginId] and returns the generation it belongs to. */
    private fun incrementLease(pluginId: String): Long {
        synchronized(lock) {
            return takeLeaseLocked(entries.getOrPut(pluginId) { ManagedPlugin(pluginId) })
        }
    }

    /** Takes one lease on [entry] and returns its generation. Called with [lock] held. */
    private fun takeLeaseLocked(entry: ManagedPlugin): Long {
        entry.idleJob?.cancel()
        entry.idleJob = null
        entry.idleSinceMs = 0L
        entry.activeLeases += 1
        return entry.leaseGeneration
    }

    /**
     * Returns the lease generation a call on [session] holds. When the session was closed and a
     * new one bound while the call waited for it, the lease the call took belongs to the closed
     * session and no longer counts; a lease is then taken on the session the call uses, so that
     * session cannot be closed as idle during the call.
     */
    private fun renewLease(pluginId: String, session: BoundPluginSession, generation: Long): Long = synchronized(lock) {
        val entry = entries[pluginId] ?: return generation
        if (entry.leaseGeneration == generation || entry.session !== session) generation else takeLeaseLocked(entry)
    }

    /**
     * Gives a stream that still needs its producer (a pipe, or a file the extension is still
     * writing) a short hold before the call's own lease ends, so that the stream bridge can adopt
     * it through [adoptProducerLease] without an idle close in between. The hold is taken only
     * while [session] is still the current one; one that is not adopted ends after
     * [handoffMaxMs], for example when another source wins and the stream is closed unread.
     */
    private fun handOffProducerLease(
        pluginId: String,
        session: BoundPluginSession,
        generation: Long,
        result: PluginHostResult<*>,
    ) {
        val stream = (result as? PluginHostResult.Success<*>)?.value as? com.music.spotui.plugin.api.v1.StreamResult ?: return
        val fd = stream.streamFd ?: return
        if (!com.music.spotui.plugin.host.media.PluginStreamBridge.needsProducer(stream)) return
        synchronized(lock) {
            val entry = entries[pluginId] ?: return
            if (entry.session !== session || entry.leaseGeneration != generation) return
            takeLeaseLocked(entry)
            val held = HeldLease(pluginId, generation)
            held.handoffKey = fd
            // The limit is set under the lock, so an adoption cannot come between the hold and
            // its limit.
            held.limitWhileWaiting(handoffMaxMs)
            // A stream object handed over twice replaces its earlier hold.
            handoffs.put(fd, held)?.close()
        }
    }

    /**
     * Releases a lease of [generation]. When [unsent] is set, the lease belonged to a call that
     * was never sent to the extension (it was withdrawn before it started), so it does not count
     * as use: the idle window runs from the extension's last real activity, and repeated calls to
     * an extension that does not answer cannot keep it bound.
     */
    private fun releaseLease(pluginId: String, generation: Long, unsent: Boolean = false, passiveSince: Long = -1L) {
        synchronized(lock) {
            val entry = entries[pluginId] ?: return
            if (entry.leaseGeneration == generation) {
                entry.activeLeases = (entry.activeLeases - 1).coerceAtLeast(0)
            }
            if (passiveSince < 0L && !unsent) entry.lastUseMs = System.nanoTime() / 1_000_000L
            // A lease from an earlier session is not counted, but a session bound since then still
            // needs its idle window once nothing holds it.
            if (entry.activeLeases == 0 && entry.session != null &&
                (entry.leaseGeneration == generation || entry.idleJob == null)
            ) {
                when {
                    unsent && entry.lastActivityMs > 0L -> {
                        entry.idleSinceMs = entry.lastActivityMs
                        scheduleIdleUnbindLocked(entry, keepIdleSince = true)
                    }
                    // A call that does not count as use leaves the window where it was, unless a
                    // call that does count returned while it ran.
                    passiveSince > 0L -> {
                        entry.idleSinceMs = maxOf(passiveSince, entry.lastUseMs)
                        scheduleIdleUnbindLocked(entry, keepIdleSince = true)
                    }
                    else -> scheduleIdleUnbindLocked(entry)
                }
            }
        }
    }

    /** The idle window that applies to [pluginId] now, in milliseconds; 0 or less keeps it bound. */
    private fun idleWindowMs(pluginId: String): Long {
        val policy = idleUnbindPolicy
        return (if (policy != null) runCatching { policy(pluginId) }.getOrNull() else null)
            ?: timeoutConfig.idleUnbindTimeoutMs
    }

    private fun scheduleIdleUnbindLocked(entry: ManagedPlugin, keepIdleSince: Boolean = false) {
        entry.idleJob?.cancel()
        entry.idleJob = null
        val now = System.nanoTime() / 1_000_000L
        if (!keepIdleSince || entry.idleSinceMs == 0L) entry.idleSinceMs = now
        val idleMs = idleWindowMs(entry.pluginId)
        if (idleMs <= 0L) return
        val remainingMs = (idleMs - (now - entry.idleSinceMs)).coerceAtLeast(0L)
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            delay(remainingMs)
            closeIfStillIdle(entry, currentCoroutineContext()[Job])
        }
        entry.idleJob = job
        job.start()
    }

    /**
     * Runs when an idle window ends. The checks and the detach happen under one lock, so a call
     * that takes a lease at the same time either keeps the session or binds a new one. The window
     * is read again from [idleUnbindPolicy], because what an extension is doing can have changed
     * since it was scheduled (it may have started serving playback, which keeps the full window).
     * An extension with a playback observer subscription is in use and stays bound; it is checked
     * again after another window.
     */
    private suspend fun closeIfStillIdle(entry: ManagedPlugin, job: Job?) {
        val sessionToClose: BoundPluginSession
        val recipientToUnlink: IBinder.DeathRecipient?
        val teardown: CompletableDeferred<Unit>?
        synchronized(lock) {
            if (entry.idleJob !== job || entries[entry.pluginId] !== entry) return
            entry.idleJob = null
            val session = entry.session ?: return
            if (entry.activeLeases != 0) return
            if (observerFanOut.isSubscribed(entry.pluginId)) {
                scheduleIdleUnbindLocked(entry)
                return
            }
            val idleMs = idleWindowMs(entry.pluginId)
            if (idleMs <= 0L) return
            val idleForMs = System.nanoTime() / 1_000_000L - entry.idleSinceMs
            if (idleForMs < idleMs) {
                scheduleIdleUnbindLocked(entry, keepIdleSince = true)
                return
            }
            entry.reconnectJob?.cancel()
            entry.reconnectJob = null
            cancelInFlightBindLocked(entry)
            sessionToClose = session
            recipientToUnlink = entry.deathRecipient
            entry.session = null
            entry.deathRecipient = null
            entry.leaseGeneration += 1
            updateStateLocked(entry, PluginConnectionState.IDLE)
            teardown = beginTeardownLocked(entry, session)
        }
        teardownSession(sessionToClose, recipientToUnlink, entry, teardown)
    }

    /** A session taken off its entry under the lock, to be torn down outside it. */
    private class DetachedSession(
        val entry: ManagedPlugin,
        val session: BoundPluginSession,
        val recipient: IBinder.DeathRecipient?,
        val teardown: CompletableDeferred<Unit>?,
    )

    /**
     * Takes the sessions beyond [boundSessionLimit] off their entries, the longest idle first, and
     * returns them for teardown. [keep] (the session just bound), sessions with a lease and
     * sessions with a playback observer subscription are never taken. Called with [lock] held.
     */
    private fun detachOverLimitLocked(keep: ManagedPlugin): List<DetachedSession> {
        val limit = boundSessionLimit
        if (limit <= 0) return emptyList()
        val bound = entries.values.filter { it.session != null }
        var excess = bound.size - limit
        if (excess <= 0) return emptyList()
        val candidates = bound
            .filter { it !== keep && it.activeLeases == 0 && !observerFanOut.isSubscribed(it.pluginId) }
            .sortedBy { it.lastActivityMs }
        val detached = mutableListOf<DetachedSession>()
        for (entry in candidates) {
            if (excess <= 0) break
            val session = entry.session ?: continue
            entry.idleJob?.cancel()
            entry.idleJob = null
            entry.reconnectJob?.cancel()
            entry.reconnectJob = null
            cancelInFlightBindLocked(entry)
            val recipient = entry.deathRecipient
            entry.session = null
            entry.deathRecipient = null
            entry.leaseGeneration += 1
            updateStateLocked(entry, PluginConnectionState.IDLE)
            detached += DetachedSession(entry, session, recipient, beginTeardownLocked(entry, session))
            excess--
        }
        return detached
    }

    /**
     * Records a teardown of [session] that is about to run outside the lock and returns its
     * completion, or null when there is no session to tear down. Called with [lock] held.
     */
    private fun beginTeardownLocked(entry: ManagedPlugin, session: BoundPluginSession?): CompletableDeferred<Unit>? {
        if (session == null) return null
        return CompletableDeferred<Unit>().also { entry.teardowns += it }
    }

    /**
     * Cancels the bind in progress for [entry], if any, and records it as a teardown that ends
     * when the bind's coroutine has finished, including the release of whatever it had bound by
     * then. A bind started after this waits for it like for the teardown of a session, because
     * both reuse the extension's isolated slot. Called with [lock] held.
     */
    private fun cancelInFlightBindLocked(entry: ManagedPlugin) {
        val bind = entry.inFlightBind ?: return
        entry.inFlightBind = null
        if (bind.isCompleted) return
        val teardown = CompletableDeferred<Unit>()
        entry.teardowns += teardown
        bind.invokeOnCompletion { endTeardown(entry, teardown) }
        bind.cancel()
    }

    /** Marks [teardown] as finished, which lets a waiting bind of the same extension go ahead. */
    private fun endTeardown(entry: ManagedPlugin, teardown: CompletableDeferred<Unit>?) {
        if (teardown == null) return
        synchronized(lock) { entry.teardowns.remove(teardown) }
        teardown.complete(Unit)
    }

    /**
     * Waits, outside the lock, until every teardown of an earlier session of [entry] has
     * finished. The wait is bounded by the deadlines a teardown works with (the initialize
     * timeout for its shutdown call and the unbind margin); a teardown never takes longer.
     */
    private suspend fun awaitTeardowns(entry: ManagedPlugin) {
        val pending = synchronized(lock) { entry.teardowns.toList() }
        if (pending.isEmpty()) return
        withTimeoutOrNull(timeoutConfig.initializeTimeoutMs + TEARDOWN_UNBIND_MARGIN_MS) {
            pending.forEach { it.await() }
        }
    }

    private suspend fun teardownSession(
        session: BoundPluginSession?,
        recipient: IBinder.DeathRecipient?,
        entry: ManagedPlugin,
        teardown: CompletableDeferred<Unit>?,
    ) {
        if (session == null) return
        withContext(NonCancellable) {
            try {
                if (recipient != null) {
                    runCatching { session.handle.unlinkToDeath(recipient) }
                }
                val pluginId = session.discovered.pluginId
                // An extension in an isolated slot is shut down by the unload that the slot's
                // unbind runs, which has its own time limit, so it is not asked twice. Any other
                // extension gets a best-effort shutdown before it is unbound. Both calls run on a
                // teardown thread, never on the caller's thread (which can be the main thread),
                // and the teardown continues after their deadlines whether or not they returned.
                if (!session.discovered.isSandboxedBundle) {
                    shutdownWithin(session)
                }
                releaseWithin(pluginId, "unbind", session.handle)
            } finally {
                endTeardown(entry, teardown)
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

    private companion object {
        /**
         * Deadline for the unbind that follows a teardown's shutdown call. It covers the wait of
         * [com.music.spotui.plugin.host.bundle.ExtensionSlotManager] for a slot's unload.
         */
        const val TEARDOWN_UNBIND_MARGIN_MS = 4_000L

        /** Default for [handoffMaxMs]. */
        const val HANDOFF_MAX_MS = 10_000L

        /**
         * Operations that count as foreground calls unless the caller says otherwise: playback
         * starts and stream continuations, station starts, and download cancellations, which
         * clean up and must reach the extension.
         */
        val FOREGROUND_OPERATIONS = setOf("matchTrack", "resolveStream", "resolveStation", "cancelDownload")

        /** Threads for calls into extension processes, as the shared IPC dispatcher had. */
        const val CALL_THREADS = 8

        /** Calls one extension instance may have outstanding, queued or running. */
        const val CALLS_PER_INSTANCE = 3

        /** Call threads that only foreground calls may use. */
        const val FOREGROUND_RESERVE = 2

        /** Connection releases that may be outstanding before a new bind is refused. */
        const val MAX_PENDING_RELEASES = 8

        /** Threads for teardown shutdown calls. */
        const val SHUTDOWN_THREADS = 3

        /** Threads for connection releases. */
        const val RELEASE_THREADS = 2

    }
}
