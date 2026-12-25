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

import android.os.IBinder
import com.music.spotui.plugin.api.v1.PluginInfo
import com.music.spotui.plugin.host.PluginHostResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** What the host knows about one extension and its session. Guarded by [SessionTable.lock]. */
internal class ManagedPlugin(
    val pluginId: String,
) {
    var session: BoundPluginSession? = null
    /** The attempt that started the session; only the callback it handed over is still answered. */
    var callbackOwner: BindAttempt? = null
    var conditionsJob: Job? = null
    var deathRecipient: IBinder.DeathRecipient? = null
    var activeLeases: Int = 0
    /** How many of [activeLeases] belong to calls; the others keep the session for a stream that is being read. */
    var runningCalls: Int = 0
    /**
     * Counts the times the session was closed or lost while calls may have held leases. A
     * lease taken before that no longer counts when it is released, so it cannot cancel a
     * lease taken on the next session.
     */
    var leaseGeneration: Long = 0L
    var idleJob: Job? = null
    /** Asks the process to give back unused memory while only streams hold the session. */
    var heldRestJob: Job? = null
    /** Monotonic time (ms) at which the session last became idle; 0 while a call runs. */
    var idleSinceMs: Long = 0L
    /**
     * Monotonic time (ms) at which a call last ran in the extension or a session was bound. A
     * call that was never sent does not count as use: its idle window keeps this start.
     */
    var lastActivityMs: Long = 0L
    /** Monotonic time (ms) at which the last call that counts as use returned. */
    var lastUseMs: Long = 0L
    /** The [leaseGeneration] in which the extension last ran an errand, a call that asks for nothing further. */
    var errandGeneration: Long = -1L
    /** The [leaseGeneration] in which it last ran a call that others are likely to follow. */
    var usedGeneration: Long = -1L
    var reconnectJob: Job? = null
    var inFlightBind: Deferred<PluginHostResult<BoundPluginSession>>? = null
    /**
     * Whether [inFlightBind]'s steps are foreground calls. A foreground caller that joins an
     * ordinary bind sets it, and the bind's remaining steps are then admitted as foreground.
     */
    var inFlightBindForeground: AtomicBoolean? = null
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

/** A session taken off its entry under the lock, to be torn down outside it. */
internal class DetachedSession(
    val entry: ManagedPlugin,
    val session: BoundPluginSession?,
    val recipient: IBinder.DeathRecipient?,
    val teardown: CompletableDeferred<Unit>?,
)

/**
 * The extensions the host has used and what is known about the session of each. Functions whose
 * name ends in `Locked` are called with [lock] held; everything that reads or changes an entry
 * holds it as well.
 */
internal class SessionTable {

    val lock = Any()

    /** Keyed by plugin ID. Guarded by [lock]. */
    val entries = linkedMapOf<String, ManagedPlugin>()

    private val _connectionStates = MutableStateFlow<Map<String, PluginConnectionState>>(emptyMap())

    /** Connection lifecycle state per plugin ID. */
    val connectionStates: StateFlow<Map<String, PluginConnectionState>> = _connectionStates.asStateFlow()

    /** The entry of [pluginId], which is added when the extension was not used before. */
    fun entryLocked(pluginId: String): ManagedPlugin = entries.getOrPut(pluginId) { ManagedPlugin(pluginId) }

    /** Moves [entry] to [next]. Outside a session and its bind, what served the session ends as well. */
    fun updateStateLocked(entry: ManagedPlugin, next: PluginConnectionState) {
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

    /**
     * Takes the session off [entry] and returns it for its teardown outside the lock. What was
     * scheduled or in progress for the entry is cancelled, except [callerJob], the job that this
     * runs in. Leases taken on the session no longer count.
     */
    fun detachLocked(entry: ManagedPlugin, callerJob: Job? = null): DetachedSession {
        if (entry.idleJob !== callerJob) entry.idleJob?.cancel()
        entry.idleJob = null
        if (entry.reconnectJob !== callerJob) entry.reconnectJob?.cancel()
        entry.reconnectJob = null
        cancelInFlightBindLocked(entry)
        val session = entry.session
        val recipient = entry.deathRecipient
        entry.session = null
        entry.deathRecipient = null
        endLeasesLocked(entry)
        updateStateLocked(entry, PluginConnectionState.IDLE)
        return DetachedSession(entry, session, recipient, beginTeardownLocked(entry, session))
    }

    /** Ends all leases on [entry], whose session was closed or lost. Their later release changes nothing. */
    fun endLeasesLocked(entry: ManagedPlugin) {
        entry.heldRestJob?.cancel()
        entry.heldRestJob = null
        entry.activeLeases = 0
        entry.runningCalls = 0
        entry.leaseGeneration += 1
    }

    /** Empties the table for good and returns the sessions that were in it. */
    fun clearLocked(): List<DetachedSession> {
        val sessions = entries.values.map { entry ->
            entry.idleJob?.cancel()
            entry.heldRestJob?.cancel()
            entry.reconnectJob?.cancel()
            entry.inFlightBind?.cancel()
            entry.conditionsJob?.cancel()
            entry.callbackOwner = null
            val detached = DetachedSession(entry, entry.session, entry.deathRecipient, teardown = null)
            entry.session = null
            entry.deathRecipient = null
            detached
        }
        entries.clear()
        _connectionStates.value = emptyMap()
        return sessions
    }

    /**
     * Records a teardown of [session] that is about to run outside the lock and returns its
     * completion, or null when there is no session to tear down.
     */
    fun beginTeardownLocked(entry: ManagedPlugin, session: BoundPluginSession?): CompletableDeferred<Unit>? {
        if (session == null) return null
        return CompletableDeferred<Unit>().also { entry.teardowns += it }
    }

    /**
     * Cancels the bind in progress for [entry], if any, and records it as a teardown that ends
     * when the bind's coroutine has finished, including the release of whatever it had bound by
     * then. A bind started after this waits for it like for the teardown of a session, because
     * both reuse the extension's isolated slot.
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
    fun endTeardown(entry: ManagedPlugin, teardown: CompletableDeferred<Unit>?) {
        if (teardown == null) return
        synchronized(lock) { entry.teardowns.remove(teardown) }
        teardown.complete(Unit)
    }

    /**
     * Waits, outside the lock, until every teardown of an earlier session of [entry] has
     * finished, at most [limitMs].
     */
    suspend fun awaitTeardowns(entry: ManagedPlugin, limitMs: Long) {
        val pending = synchronized(lock) { entry.teardowns.toList() }
        if (pending.isEmpty()) return
        withTimeoutOrNull(limitMs) {
            pending.forEach { it.await() }
        }
    }
}
