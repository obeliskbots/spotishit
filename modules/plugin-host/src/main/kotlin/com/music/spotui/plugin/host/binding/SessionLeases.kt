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

import com.music.spotui.plugin.api.v1.StreamResult
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.PluginHostResult
import com.music.spotui.plugin.host.callback.PlaybackObserverFanOut
import com.music.spotui.plugin.host.media.PluginStreamBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Decides how long a session stays bound: as long as a call or a hold has a lease on it, and for
 * its idle window afterwards. Calls take and release leases on their own threads, the windows and
 * the time limits of holds run in [scope]; all of it is guarded by the lock of [table].
 */
internal class SessionLeases(
    private val table: SessionTable,
    private val closing: SessionClosing,
    private val scope: CoroutineScope,
    private val observerFanOut: PlaybackObserverFanOut,
    private val timeoutConfig: HostTimeoutConfig,
) {
    private val lock = table.lock
    private val entries = table.entries

    /** See [PluginBindingManager.idleUnbindPolicy]. */
    @Volatile
    var idleUnbindPolicy: ((pluginId: String) -> Long?)? = null

    /** See [PluginBindingManager.boundSessionLimit]. */
    @Volatile
    var boundSessionLimit: Int = 0

    /** See [PluginBindingManager.handoffMaxMs]. */
    @Volatile
    var handoffMaxMs: Long = HANDOFF_MAX_MS

    /** See [PluginBindingManager.errandIdleMs]. */
    @Volatile
    var errandIdleMs: Long = ERRAND_IDLE_MS

    /**
     * Holds handed over by calls that returned a stream which still needs its producer, keyed by
     * the stream's file descriptor, until the stream bridge adopts them. Guarded by [lock].
     */
    private val handoffs = IdentityHashMap<Any, HeldLease>()

    /** See [PluginBindingManager.holdLease]. */
    fun hold(pluginId: String, maxHoldMs: Long): AutoCloseable {
        val lease = HeldLease(pluginId, synchronized(lock) { takeLocked(table.entryLocked(pluginId)) })
        lease.limit(maxHoldMs)
        return lease
    }

    /** See [PluginBindingManager.holdLeaseIfBound]. */
    fun holdIfBound(pluginId: String, maxHoldMs: Long): AutoCloseable? {
        val generation = synchronized(lock) {
            val entry = entries[pluginId]?.takeIf { it.session != null } ?: return null
            takeLocked(entry)
        }
        return HeldLease(pluginId, generation).also { it.limit(maxHoldMs) }
    }

    /** See [PluginBindingManager.adoptProducerLease]. */
    fun adoptHandedOver(pluginId: String, stream: Any, maxHoldMs: Long): AutoCloseable? {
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
        private val released = AtomicBoolean(false)
        private val expiry = AtomicReference<Job?>(null)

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
         * [adoptHandedOver] took out first is kept. Called with [lock] held.
         */
        fun limitWhileWaiting(maxHoldMs: Long): Boolean = schedule(maxHoldMs, onlyWhileWaiting = true)

        private fun schedule(maxHoldMs: Long, onlyWhileWaiting: Boolean): Boolean {
            val next = if (maxHoldMs > 0L) {
                scope.launch(start = CoroutineStart.LAZY) {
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
                release(pluginId, generation)
                handoffKey?.let { key ->
                    synchronized(lock) { if (handoffs[key] === this) handoffs.remove(key) }
                }
            }
        }
    }

    /** Forgets the holds that wait to be adopted, when the table is emptied for good. */
    fun clearLocked() = handoffs.clear()

    /** Takes the lease of a call on [pluginId] and returns the generation it belongs to. */
    fun take(pluginId: String): Long {
        synchronized(lock) {
            return takeForCallLocked(table.entryLocked(pluginId))
        }
    }

    private fun takeForCallLocked(entry: ManagedPlugin): Long {
        entry.heldRestJob?.cancel()
        entry.heldRestJob = null
        entry.runningCalls += 1
        return takeLocked(entry)
    }

    /** Takes one lease on [entry] and returns its generation. Called with [lock] held. */
    private fun takeLocked(entry: ManagedPlugin): Long {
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
    fun renew(pluginId: String, session: BoundPluginSession, generation: Long): Long = synchronized(lock) {
        val entry = entries[pluginId] ?: return generation
        if (entry.leaseGeneration == generation || entry.session !== session) generation else takeForCallLocked(entry)
    }

    /**
     * Gives a stream that still needs its producer (a pipe, or a file the extension is still
     * writing) a short hold before the call's own lease ends, so that the stream bridge can adopt
     * it through [adoptHandedOver] without an idle close in between. The hold is taken only
     * while [session] is still the current one; one that is not adopted ends after
     * [handoffMaxMs], for example when another source wins and the stream is closed unread.
     */
    fun handOffProducer(
        pluginId: String,
        session: BoundPluginSession,
        generation: Long,
        result: PluginHostResult<*>,
    ) {
        val stream = (result as? PluginHostResult.Success<*>)?.value as? StreamResult ?: return
        val fd = stream.streamFd ?: return
        if (!PluginStreamBridge.needsProducer(stream)) return
        synchronized(lock) {
            val entry = entries[pluginId] ?: return
            if (entry.session !== session || entry.leaseGeneration != generation) return
            takeLocked(entry)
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
     * an extension that does not answer cannot keep it bound. [use] is what the lease was for.
     */
    fun release(
        pluginId: String, generation: Long, unsent: Boolean = false, passiveSince: Long = NOT_IDLE, use: Use = Use.HOLD,
    ) {
        synchronized(lock) {
            val entry = entries[pluginId] ?: return
            if (entry.leaseGeneration == generation) {
                entry.activeLeases = (entry.activeLeases - 1).coerceAtLeast(0)
                if (use != Use.HOLD) {
                    entry.runningCalls = (entry.runningCalls - 1).coerceAtLeast(0)
                    if (entry.activeLeases > 0 && entry.runningCalls == 0 && entry.session != null) scheduleHeldRestLocked(entry)
                }
                when (use) {
                    Use.HOLD -> Unit
                    Use.ERRAND -> entry.errandGeneration = generation
                    Use.CALL -> entry.usedGeneration = generation
                }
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
                        scheduleIdleLocked(entry, keepIdleSince = true)
                    }
                    // A call that does not count as use leaves the window where it was, unless a
                    // call that does count returned while it ran.
                    passiveSince > 0L -> {
                        entry.idleSinceMs = maxOf(passiveSince, entry.lastUseMs)
                        scheduleIdleLocked(entry, keepIdleSince = true)
                    }
                    else -> scheduleIdleLocked(entry)
                }
            }
        }
    }

    /**
     * When the current idle window of [pluginId] began, for a call that does not count as use and
     * leaves the window as it is; [NOT_IDLE] when the session is not idle now.
     */
    fun idleSince(pluginId: String): Long = synchronized(lock) {
        val entry = entries[pluginId]
        if (entry?.session != null && entry.idleSinceMs > 0L) entry.idleSinceMs else NOT_IDLE
    }

    /** Records that a call is running in [pluginId] now, for its idle window. */
    fun markActivity(pluginId: String) {
        synchronized(lock) { entries[pluginId]?.lastActivityMs = System.nanoTime() / 1_000_000L }
    }

    /** See [PluginBindingManager.refreshIdleUnbind]. */
    fun refreshIdleUnbind() {
        synchronized(lock) {
            for (entry in entries.values) {
                if (entry.activeLeases == 0 && entry.session != null) {
                    scheduleIdleLocked(entry, keepIdleSince = true)
                }
            }
        }
    }

    /**
     * The idle window that applies to [entry] now, in milliseconds; 0 or less keeps it bound. An
     * extension that was started for errands alone has a short one: nothing it holds is needed again.
     */
    private fun idleWindowMs(entry: ManagedPlugin): Long {
        val policy = idleUnbindPolicy
        val window = (if (policy != null) runCatching { policy(entry.pluginId) }.getOrNull() else null)
            ?: timeoutConfig.idleUnbindTimeoutMs
        val onlyErrands = entry.errandGeneration == entry.leaseGeneration && entry.usedGeneration != entry.leaseGeneration
        return if (onlyErrands && window > 0L) minOf(window, errandIdleMs) else window
    }

    /** Starts the idle window of [entry], or with [keepIdleSince] goes on with the one that has begun. */
    fun scheduleIdleLocked(entry: ManagedPlugin, keepIdleSince: Boolean = false) {
        entry.idleJob?.cancel()
        entry.idleJob = null
        entry.heldRestJob?.cancel()
        entry.heldRestJob = null
        val now = System.nanoTime() / 1_000_000L
        if (!keepIdleSince || entry.idleSinceMs == 0L) entry.idleSinceMs = now
        val idleMs = idleWindowMs(entry)
        if (idleMs <= 0L) return
        val remainingMs = (idleMs - (now - entry.idleSinceMs)).coerceAtLeast(0L)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val untilRestMs = minOf(timeoutConfig.idleRestAfterMs, remainingMs)
            delay(untilRestMs)
            if (untilRestMs < remainingMs) {
                val self = currentCoroutineContext()[Job]
                rest(entry) { entry.idleJob === self }
                delay(remainingMs - untilRestMs)
            }
            closeIfStillIdle(entry, currentCoroutineContext()[Job])
        }
        entry.idleJob = job
        job.start()
    }

    /**
     * Asks for a rest while a stream still holds the session, if no call follows the last one soon.
     * An extension that supplies the data of a song itself is held until the song is loaded, which
     * can take most of its length, and its idle window, which asks for the other rests, begins
     * only then.
     */
    private fun scheduleHeldRestLocked(entry: ManagedPlugin) {
        entry.heldRestJob?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(timeoutConfig.idleRestAfterMs)
            val self = currentCoroutineContext()[Job]
            rest(entry) { entry.heldRestJob === self }
        }
        entry.heldRestJob = job
        job.start()
    }

    /** Lets the extension's process give back unused memory if that is [stillWanted], which is read with [lock] held. */
    private fun rest(entry: ManagedPlugin, stillWanted: () -> Boolean) {
        val session = synchronized(lock) { entry.session.takeIf { stillWanted() } } ?: return
        session.handle.rest()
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
        val detached = synchronized(lock) {
            if (entry.idleJob !== job || entries[entry.pluginId] !== entry) return
            entry.idleJob = null
            if (entry.session == null || entry.activeLeases != 0) return
            if (observerFanOut.isSubscribed(entry.pluginId)) {
                scheduleIdleLocked(entry)
                return
            }
            val idleMs = idleWindowMs(entry)
            if (idleMs <= 0L) return
            val idleForMs = System.nanoTime() / 1_000_000L - entry.idleSinceMs
            if (idleForMs < idleMs) {
                scheduleIdleLocked(entry, keepIdleSince = true)
                return
            }
            table.detachLocked(entry)
        }
        closing.teardown(detached)
    }

    /**
     * Takes the sessions beyond [boundSessionLimit] off their entries, the longest idle first, and
     * returns them for teardown. [keep] (the session just bound), sessions with a lease and
     * sessions with a playback observer subscription are never taken. Called with [lock] held.
     */
    fun detachOverLimitLocked(keep: ManagedPlugin): List<DetachedSession> {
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
            detached += table.detachLocked(entry)
            excess--
        }
        return detached
    }

    /** What a lease was taken for. */
    enum class Use {
        /** To keep the session while something reads from it. */
        HOLD,

        /** A call whose answer is all that is wanted of the extension, such as the lyrics of a song. */
        ERRAND,

        /** A call after which the extension is likely to be asked again. */
        CALL,
    }

    companion object {
        /** In place of the start of an idle window: the session is not idle. */
        const val NOT_IDLE = -1L

        /** Default for [errandIdleMs]: a few songs skipped in a row still find the extension running. */
        private const val ERRAND_IDLE_MS = 15_000L

        /** Default for [handoffMaxMs]. */
        private const val HANDOFF_MAX_MS = 10_000L
    }
}
