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
import com.music.spotui.plugin.api.v1.IHostCallback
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
import com.music.spotui.plugin.host.discovery.DiscoveredPlugin
import com.music.spotui.plugin.host.media.PluginStreamBridge
import com.music.spotui.plugin.host.trust.PluginApprovalState
import com.music.spotui.plugin.host.trust.PluginTrustStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.math.min

/** The [PluginHostError.BindingFailed] message of a call that needed a running session and found none. */
const val SESSION_NOT_RUNNING = "Extension is not running"

/**
 * Manages lazy service binding, idle unbinding, death recipients with exponential backoff,
 * per-call timeout budgets, cancellation, and main-thread enforcement for sandboxed plugins.
 */
class PluginBindingManager(
    connector: PluginServiceConnector,
    private val trustStore: PluginTrustStore,
    private val observerFanOut: PlaybackObserverFanOut,
    private val deviceConditionsProvider: DeviceConditionsProvider,
    private val timeoutConfig: HostTimeoutConfig = HostTimeoutConfig(),
    compatibilityChecker: ApiCompatibilityChecker = ApiCompatibilityChecker(),
    private val mainThreadGuard: MainThreadGuard = MainThreadGuard(),
    private val ipcDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(8),
    timerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val playbackControlDelegate: PlaybackControlDelegate? = null,
    private val callbackListener: PluginCallbackListener = object : PluginCallbackListener {},
    private val hostLocaleProvider: () -> String = { "en-US" },
    private val hostAppVersionProvider: () -> String = { "1.0.0" },
    private val tokenBroker: ServiceAccessTokenBroker? = null,
    private val cacheWarmer: MediaCacheWarmer? = null,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + timerDispatcher)
    private val table = SessionTable()
    private val lock = table.lock
    private val entries = table.entries
    private val closing = SessionClosing(table, timeoutConfig, mainThreadGuard)
    private val leases = SessionLeases(table, closing, scope, observerFanOut, timeoutConfig)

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

    private val starter = SessionStarter(
        table, closing, calls, connector, trustStore, compatibilityChecker, deviceConditionsProvider, timeoutConfig,
        mainThreadGuard, ::buildHostConfig, ::hostCallback,
    )

    /**
     * Longest time a stream's handed-over hold waits for the stream bridge to adopt it. The
     * bridge adopts a stream right after the call that returned it; tests shorten the wait.
     */
    internal var handoffMaxMs: Long by leases::handoffMaxMs

    /** Longest wait of a bind or teardown for a connection release; tests shorten it. */
    internal var releaseWaitMs: Long by closing::releaseWaitMs

    /**
     * Optional idle window per extension, in milliseconds. A null result keeps
     * [HostTimeoutConfig.idleUnbindTimeoutMs]; a value of 0 or less keeps the session bound. The
     * host app uses it to close extensions it is not using sooner while it is in the background,
     * which frees their processes.
     */
    var idleUnbindPolicy: ((pluginId: String) -> Long?)? by leases::idleUnbindPolicy

    /**
     * Most extensions kept bound at once; 0, the default, sets no limit. When a bind brings the
     * number of bound extensions above the limit, the extensions that have been idle longest are
     * closed until it is met again. Only extensions without a call in progress, a hold
     * ([holdLease], for example a stream that is playing) or a playback observer subscription are
     * closed, and never the one just bound, so the limit can be exceeded while more extensions
     * are working. Each extension runs in its own process, so the limit bounds the memory that
     * extensions keep while they wait for work.
     */
    var boundSessionLimit: Int by leases::boundSessionLimit

    /**
     * The longest idle window, in milliseconds, of an extension that was started only for calls
     * that ask for nothing further ([ERRANDS]): the lyrics of a song, or a download.
     */
    var errandIdleMs: Long by leases::errandIdleMs

    /**
     * Applies the current [idleUnbindPolicy] to every bound extension that has no call in
     * progress. Time already spent idle counts toward the new window.
     */
    fun refreshIdleUnbind() = leases.refreshIdleUnbind()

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
    fun holdLease(pluginId: String, maxHoldMs: Long = 0L): AutoCloseable = leases.hold(pluginId, maxHoldMs)

    /**
     * Like [holdLease], but only while [pluginId] is bound. The check and the hold are taken under
     * one lock, so an idle close cannot run between them. Returns null when it is not bound.
     */
    fun holdLeaseIfBound(pluginId: String, maxHoldMs: Long = 0L): AutoCloseable? = leases.holdIfBound(pluginId, maxHoldMs)

    /**
     * Returns the hold for a stream that [execute] returned for [pluginId], identified by its file
     * descriptor [stream]. The call that produced the stream handed a short hold over before its
     * own lease ended, so the session cannot be closed as idle between the call and this
     * adoption; the hold then gets [maxHoldMs] as its limit. Returns null when there is no
     * handed-over hold for the stream: its session was closed or lost before or after the call
     * returned, so its producer is gone, or the hold was not adopted within [handoffMaxMs]. A
     * session bound since then is never held for such a stream.
     */
    fun adoptProducerLease(pluginId: String, stream: Any, maxHoldMs: Long): AutoCloseable? =
        leases.adoptHandedOver(pluginId, stream, maxHoldMs)

    /** Connection lifecycle state per plugin ID. */
    val connectionStates: StateFlow<Map<String, PluginConnectionState>> = table.connectionStates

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
            CallJournal.call(
                plugin.pluginId, ExtensionDebug.Level.DEBUG,
                "$operationName cancelled by the host", System.currentTimeMillis() - started,
            )
            throw cancel
        }
        CallJournal.ended(plugin.pluginId, operationName, result, System.currentTimeMillis() - started)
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
        validateTrustAndCompatibility(plugin)?.let { return PluginHostResult.Failure(it) }
        // For a call that does not count as use, the start of the current idle window, which the
        // session keeps afterwards; NOT_IDLE when the session is not idle now (the call then counts).
        val passiveSince = if (extendsIdle) SessionLeases.NOT_IDLE else leases.idleSince(plugin.pluginId)
        val countsAsUse = passiveSince == SessionLeases.NOT_IDLE

        // The lease is taken before the session is looked up, so an idle close that is due cannot
        // close the session between the lookup and the call.
        var leaseGeneration = leases.take(plugin.pluginId)
        var sent = false
        try {
            val session = when (val found = if (onlyIfBound) runningSession(plugin) else acquireSession(plugin, foreground)) {
                is PluginHostResult.Success -> found.value
                is PluginHostResult.Failure -> return found.also { sent = true }
            }
            leaseGeneration = leases.renew(plugin.pluginId, session, leaseGeneration)
            return try {
                // The caller gets its result or its timeout on time; a call that is still running
                // at the deadline keeps its thread, and a result it returns later is closed.
                val outcome = calls.run<PluginHostResult<T>>(
                    deadlineMs = timeoutMs,
                    withdrawIfLate = true,
                    key = session.root.asBinder(),
                    foreground = foreground,
                    onUnclaimed = { late -> closeUnclaimed(plugin.pluginId, operationName, late.getOrNull()) },
                ) {
                    if (countsAsUse) leases.markActivity(plugin.pluginId)
                    try {
                        mainThreadGuard.requireBackgroundThread(operationName)
                        block(session)
                    } finally {
                        if (countsAsUse) leases.markActivity(plugin.pluginId)
                    }
                }
                sent = outcome !is DeadlineCalls.Outcome.Withdrawn
                when (outcome) {
                    is DeadlineCalls.Outcome.Returned -> outcome.result.getOrThrow()
                        .also { leases.handOffProducer(plugin.pluginId, session, leaseGeneration, it) }
                    DeadlineCalls.Outcome.Withdrawn -> timedOut(
                        plugin, operationName, timeoutMs,
                        "$operationName not sent within $timeoutMs ms: earlier calls to this extension have not returned",
                    )
                    is DeadlineCalls.Outcome.Late -> timedOut(
                        plugin, operationName, timeoutMs,
                        "$operationName did not return within $timeoutMs ms; the caller continued without it",
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                PluginHostResult.Failure(callFailure(plugin, operationName, session, error))
            }
        } catch (cancel: CancellationException) {
            sent = true
            throw cancel
        } finally {
            val use = if (operationName in ERRANDS) SessionLeases.Use.ERRAND else SessionLeases.Use.CALL
            leases.release(plugin.pluginId, leaseGeneration, unsent = !sent, passiveSince = passiveSince, use = use)
        }
    }

    /** The session of [plugin] when it is bound; it is not bound for the call. */
    private fun runningSession(plugin: DiscoveredPlugin): PluginHostResult<BoundPluginSession> =
        synchronized(lock) { entries[plugin.pluginId]?.session }
            ?.let { PluginHostResult.Success(it) }
            ?: PluginHostResult.Failure(PluginHostError.BindingFailed(plugin.pluginId, SESSION_NOT_RUNNING))

    private fun timedOut(
        plugin: DiscoveredPlugin,
        operationName: String,
        timeoutMs: Long,
        message: String,
    ): PluginHostResult.Failure {
        CallJournal.call(plugin.pluginId, ExtensionDebug.Level.WARN, message, timeoutMs)
        return PluginHostResult.Failure(PluginHostError.Timeout(plugin.pluginId, operationName, timeoutMs))
    }

    /**
     * Why a call on [session] ended with [error]. When the extension's process has ended, the
     * session is taken off as well, without a reconnect.
     */
    private fun callFailure(
        plugin: DiscoveredPlugin,
        operationName: String,
        session: BoundPluginSession,
        error: Throwable,
    ): PluginHostError = when {
        error is MainThreadException -> error.hostError
        error is DeadObjectException || (error is RemoteException && !session.root.asBinder().isBinderAlive) -> {
            handleBinderDeath(plugin.pluginId, triggerReconnect = false, expected = session)
            PluginHostError.RemoteDead(plugin.pluginId, cause = error)
        }
        error is RemoteException ->
            PluginHostError.BindingFailed(plugin.pluginId, "$operationName IPC failed (${error.javaClass.simpleName})", error)
        else -> PluginHostError.BindingFailed(
            pluginId = plugin.pluginId,
            message = error.message ?: "IPC execution error during $operationName",
            cause = error,
        )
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
            val entry = table.entryLocked(plugin.pluginId)
            entry.idleJob?.cancel()
            entry.idleJob = null
            val existing = entry.session
            if (existing != null) {
                // A caller without a lease (a warm-up, for example) counts as use: the idle
                // window starts again instead of being left cancelled.
                if (entry.activeLeases == 0) leases.scheduleIdleLocked(entry)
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
                table.updateStateLocked(entry, PluginConnectionState.BINDING)
                val priority = AtomicBoolean(foreground)
                val attempt = BindAttempt(plugin, entry, foreground = { priority.get() })
                val created = scope.async { performBindAndInitialize(attempt) }
                entry.inFlightBind = created
                entry.inFlightBindForeground = priority
                created
            }
        }
        if (raised) calls.priorityRaised()
        return try {
            deferred.await()
        } catch (_: CancellationException) {
            // An extension that is updated or switched off while it starts ends the bind, which is a
            // failure of this extension and not the end of what the caller does.
            currentCoroutineContext().ensureActive()
            PluginHostResult.Failure(PluginHostError.BindingFailed(plugin.pluginId, "The extension was closed while it was being started"))
        }
    }

    /**
     * Unbinds [pluginId] immediately, calling `shutdown()` on a background dispatcher if bound.
     */
    suspend fun unbind(pluginId: String) {
        release(pluginId, evenInUse = true)
    }

    /**
     * Unbinds [pluginId] as soon as nothing uses its session, neither a call nor a song that it still
     * sends. A session that is in use for longer than [atMostMs] is unbound all the same.
     */
    suspend fun unbindAtRest(pluginId: String, atMostMs: Long) {
        val end = System.nanoTime() + atMostMs * 1_000_000
        while (!release(pluginId, evenInUse = System.nanoTime() >= end)) delay(REST_CHECK_MS)
    }

    /** Ends the session of [pluginId]. False when it is in use and [evenInUse] is not set. */
    private suspend fun release(pluginId: String, evenInUse: Boolean): Boolean {
        val callerJob = currentCoroutineContext()[Job]
        val detached = synchronized(lock) {
            val entry = entries[pluginId] ?: return true
            if (!evenInUse && entry.activeLeases > 0) return false
            table.detachLocked(entry, callerJob)
        }
        closing.teardown(detached)
        return true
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
        val detached = synchronized(lock) {
            leases.clearLocked()
            table.clearLocked()
        }
        // The sessions are released on the release threads, so closing the host makes no call
        // into an extension process on the caller's thread, which can be the main thread.
        for (each in detached) {
            if (each.session != null) closing.launchRelease(each.session.handle, each.recipient)
        }
        scope.cancel()
    }

    /** Starts a session and puts it in place. Runs in [scope], once per extension at a time. */
    private suspend fun performBindAndInitialize(attempt: BindAttempt): PluginHostResult<BoundPluginSession> {
        val entry = attempt.entry
        val plugin = attempt.plugin
        // unbind(), an idle close and close() cancel this job under the lock when they replace
        // the bind; a cancelled bind leaves the entry's state to them.
        val bindJob = currentCoroutineContext()[Job]
        try {
            table.awaitTeardowns(entry, closing.teardownLimitMs)
            // Approval is checked again after the wait: an uninstall or a disable that ran while
            // this bind waited for the previous session's teardown has withdrawn it.
            validateTrustAndCompatibility(plugin)?.let { return failBind(attempt, it) }
            return install(attempt, starter.start(attempt), bindJob)
        } catch (_: TimeoutCancellationException) {
            return failBind(attempt, attempt.timeout(), degraded = true)
        } catch (_: PhaseTimeout) {
            return failBind(attempt, attempt.timeout(), degraded = true)
        } catch (cancel: CancellationException) {
            attempt.handle?.let { handle ->
                withContext(NonCancellable) { closing.release(plugin.pluginId, handle) }
            }
            synchronized(lock) {
                // The canceller has reset the entry and may have started another bind since.
                if (bindJob?.isCancelled != true) {
                    entry.inFlightBind = null
                    if (entry.session == null) {
                        table.updateStateLocked(entry, PluginConnectionState.IDLE)
                    }
                }
            }
            throw cancel
        } catch (refused: BindRefused) {
            return failBind(attempt, refused.error)
        } catch (mainErr: MainThreadException) {
            return failBind(attempt, mainErr.hostError)
        } catch (error: Throwable) {
            val message = error.message ?: "Failed to bind ${plugin.pluginId}"
            return failBind(attempt, PluginHostError.BindingFailed(plugin.pluginId, message, error), degraded = true)
        }
    }

    private fun BindAttempt.timeout(): PluginHostError = PluginHostError.Timeout(plugin.pluginId, phase, phaseLimitMs)

    /** What became of a session that was ready to be put in place. */
    private enum class Installed { YES, CANCELLED, REFUSED }

    /** Makes [session] the current one of its extension, unless the bind has been overtaken meanwhile. */
    private suspend fun install(
        attempt: BindAttempt,
        session: BoundPluginSession,
        bindJob: Job?,
    ): PluginHostResult<BoundPluginSession> {
        val entry = attempt.entry
        val plugin = attempt.plugin
        // The recipient acts only while its own session is current: slots are reused, so a
        // late notification for an earlier session must not close the session bound since.
        // A death before the session is installed is remembered, so that the bind fails
        // instead of installing a session whose process has already ended.
        val died = AtomicBoolean(false)
        val deathRecipient = IBinder.DeathRecipient {
            died.set(true)
            val shouldReconnect = observerFanOut.isSubscribed(plugin.pluginId)
            handleBinderDeath(plugin.pluginId, triggerReconnect = shouldReconnect, expected = session)
        }
        session.handle.linkToDeath(deathRecipient)
        // Approval is checked once more before the session is installed. An uninstall or a
        // disable withdraws approval before it unbinds, and its unbind cancels this bind under
        // the lock, so a withdrawal after this check is seen as a cancel below.
        val withdrawn = validateTrustAndCompatibility(plugin)

        var overLimit: List<DetachedSession> = emptyList()
        val installed = synchronized(lock) {
            // A cancel after the last suspension point is seen here, because the cancel is
            // made under the same lock. The session is then released instead of installed.
            if (bindJob?.isCancelled == true) return@synchronized Installed.CANCELLED
            if (died.get() || withdrawn != null) return@synchronized Installed.REFUSED
            installLocked(attempt, session, deathRecipient)
            overLimit = leases.detachOverLimitLocked(keep = entry)
            Installed.YES
        }
        // Extensions closed for the limit are torn down on the manager's scope, so this bind
        // returns without waiting for their shutdown.
        for (detached in overLimit) {
            CallJournal.lifecycle(
                detached.entry.pluginId, ExtensionDebug.Level.INFO,
                "closed while idle: more than $boundSessionLimit extensions were running",
            )
            scope.launch { closing.teardown(detached) }
        }
        if (installed != Installed.YES) runCatching { session.handle.unlinkToDeath(deathRecipient) }
        return when (installed) {
            Installed.YES -> {
                recordStatus(plugin.pluginId, session.initialStatus)
                callbackListener.onStatusChanged(plugin.pluginId, session.initialStatus)
                PluginHostResult.Success(session)
            }
            // The caller's cancellation handler releases the handle.
            Installed.CANCELLED -> throw CancellationException("Bind of ${plugin.pluginId} was cancelled")
            Installed.REFUSED ->
                if (withdrawn != null) failBind(attempt, withdrawn) else failDuringBind(attempt, bindJob)
        }
    }

    private fun installLocked(attempt: BindAttempt, session: BoundPluginSession, deathRecipient: IBinder.DeathRecipient) {
        val entry = attempt.entry
        val info = session.pluginInfo
        entry.session = session
        entry.deathRecipient = deathRecipient
        entry.inFlightBind = null
        entry.consecutiveFailures = 0
        entry.nextRetryAllowedAtMs = 0L
        entry.lastActivityMs = System.nanoTime() / 1_000_000L
        table.updateStateLocked(entry, PluginConnectionState.CONNECTED)
        entry.cachedPluginInfo = info.copy(defaultPriority = attempt.livePriority ?: info.defaultPriority)
        if (supportsV11(session)) entry.conditionsJob = forwardConditions(session, attempt.conditions)
        if (entry.activeLeases == 0) leases.scheduleIdleLocked(entry)
    }

    /** Tells the extension of [session] when the device conditions are no longer the [initial] ones. */
    private fun forwardConditions(session: BoundPluginSession, initial: DeviceConditions): Job = scope.launch(ipcDispatcher) {
        var previous = initial
        deviceConditionsProvider.conditions.collect { latest ->
            if (previous != latest && trustStore.isPluginEnabled(session.discovered)) {
                previous = latest
                runCatching { session.root.onDeviceConditionsChanged(latest.writeHostConfigExtras(Bundle())) }
            }
        }
    }

    /** Ends a bind whose extension process ended before the session was in place. */
    private suspend fun failDuringBind(attempt: BindAttempt, bindJob: Job?): PluginHostResult<BoundPluginSession> {
        val entry = attempt.entry
        val plugin = attempt.plugin
        val failure = PluginHostError.RemoteDead(plugin.pluginId, "The extension process ended while it was being bound")
        val result = failBind(attempt, failure, degraded = true)
        if (observerFanOut.isSubscribed(plugin.pluginId)) {
            synchronized(lock) {
                // The same reconnect a lost session gets, unless something else has
                // bound or started binding since.
                if (bindJob?.isCancelled != true && entry.session == null && entry.inFlightBind == null &&
                    entry.consecutiveFailures <= timeoutConfig.maxReconnectAttempts
                ) {
                    table.updateStateLocked(entry, PluginConnectionState.RECONNECTING)
                    scheduleReconnectLocked(entry, plugin, entry.consecutiveFailures)
                }
            }
        }
        return result
    }

    /** What the host lets the extension of [attempt] call, as long as its session is the current one. */
    private fun hostCallback(attempt: BindAttempt, capabilities: Int): IHostCallback {
        val entry = attempt.entry
        val plugin = attempt.plugin
        return HostCallbackImpl(
            pluginId = plugin.pluginId,
            approvedCapabilities = capabilities,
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
                    synchronized(lock) { entry.callbackOwner === attempt } &&
                    trustStore.isPluginEnabled(plugin)
            },
            currentCapabilities = { trustStore.approvedCapabilitiesFor(plugin) },
            onPriorityChanged = { priority ->
                synchronized(lock) {
                    if (entry.callbackOwner === attempt) {
                        attempt.livePriority = priority
                        if (entry.session != null) {
                            entry.cachedPluginInfo = entry.cachedPluginInfo?.copy(defaultPriority = priority)
                        }
                    }
                }
            },
        )
    }

    /** Releases what [attempt] had bound and holds the next bind back for a growing time. */
    private suspend fun failBind(
        attempt: BindAttempt,
        error: PluginHostError,
        degraded: Boolean = false,
    ): PluginHostResult<BoundPluginSession> {
        val entry = attempt.entry
        val bindJob = currentCoroutineContext()[Job]
        attempt.handle?.let { handle ->
            withContext(NonCancellable) { closing.release(entry.pluginId, handle) }
        }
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
            table.updateStateLocked(entry, if (degraded) PluginConnectionState.DEGRADED else PluginConnectionState.IDLE)
        }
        return PluginHostResult.Failure(error)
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
            table.endLeasesLocked(entry)
            discoveredForReconnect = oldSession?.discovered
            entry.consecutiveFailures += 1
            attempt = entry.consecutiveFailures
            if (triggerReconnect && discoveredForReconnect != null && attempt <= timeoutConfig.maxReconnectAttempts) {
                table.updateStateLocked(entry, PluginConnectionState.RECONNECTING)
                scheduleReconnectLocked(entry, discoveredForReconnect, attempt)
            } else {
                table.updateStateLocked(entry, PluginConnectionState.IDLE)
            }
            teardown = table.beginTeardownLocked(entry, oldSession)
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
            closing.launchRelease(oldSession.handle, oldRecipient) { table.endTeardown(entry, teardown) }
        }
    }

    /** Calls admitted into extension processes that have not returned yet. Tests only. */
    internal fun outstandingCallCount(): Int = calls.outstandingCount()

    /** Connection releases that are queued or running. Tests only. */
    internal fun pendingReleaseCount(): Int = closing.pendingReleaseCount()

    private fun scheduleReconnectLocked(entry: ManagedPlugin, plugin: DiscoveredPlugin, attempt: Int) {
        entry.reconnectJob?.cancel()
        val delayMs = computeBackoffMs(attempt)
        entry.reconnectJob = scope.launch {
            delay(delayMs)
            if (trustStore.isPluginEnabled(plugin)) {
                // No listener waits for a reconnect, so it does not use the foreground threads.
                val result = acquireSession(plugin, foreground = false)
                if (result !is PluginHostResult.Success) {
                    synchronized(lock) {
                        // A failed reconnect is tried again, with a longer wait, while attempts remain.
                        val failures = entry.consecutiveFailures
                        if (entry.session == null && entry.inFlightBind == null &&
                            failures > attempt && failures <= timeoutConfig.maxReconnectAttempts &&
                            trustStore.isPluginEnabled(plugin)
                        ) {
                            scheduleReconnectLocked(entry, plugin, failures)
                        }
                    }
                }
            }
        }
    }

    internal fun computeBackoffMs(failureCount: Int): Long {
        val shift = (failureCount - 1).coerceIn(0, 10)
        val raw = timeoutConfig.reconnectInitialBackoffMs * (1L shl shift)
        return min(raw, timeoutConfig.reconnectMaxBackoffMs)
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

    private fun buildHostConfig(conditions: DeviceConditions): Bundle {
        val bundle = Bundle().apply {
            putString(PluginContract.ExtraKeys.HOST_LOCALE_TAG, hostLocaleProvider())
            putString(PluginContract.ExtraKeys.HOST_APP_VERSION, hostAppVersionProvider())
            // Tells extensions that a seekable file descriptor may still be growing while it plays.
            putBoolean(PluginStreamBridge.EXTRA_PROGRESSIVE_FD, true)
        }
        conditions.writeHostConfigExtras(bundle)
        return bundle
    }

    private companion object {

        /** How often [unbindAtRest] looks whether a session is still in use. */
        const val REST_CHECK_MS = 500L

        /**
         * Operations that count as foreground calls unless the caller says otherwise: playback
         * starts and stream continuations, station starts, and download cancellations, which
         * clean up and must reach the extension.
         */
        val FOREGROUND_OPERATIONS = setOf("matchTrack", "resolveStream", "resolveStation", "cancelDownload")

        /** Operations that leave nothing in the extension that a later call would use. */
        val ERRANDS = setOf("fetchLyrics", "canDownload", "startDownload", "cancelDownload", "cancelPrefetch")

        /** Threads for calls into extension processes, as the shared IPC dispatcher had. */
        const val CALL_THREADS = 8

        /** Calls one extension instance may have outstanding, queued or running. */
        const val CALLS_PER_INSTANCE = 3

        /** Call threads that only foreground calls may use. */
        const val FOREGROUND_RESERVE = 2
    }
}
