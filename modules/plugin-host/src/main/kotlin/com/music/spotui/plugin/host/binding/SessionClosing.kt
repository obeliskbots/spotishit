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
import com.music.spotui.plugin.host.HostTimeoutConfig
import com.music.spotui.plugin.host.debug.ExtensionDebug
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Closes sessions: asks an extension to shut down and releases the connection to its process.
 * Both run on threads of their own, because an extension may never return from them. What is
 * running is guarded by the lock of [table].
 */
internal class SessionClosing(
    private val table: SessionTable,
    private val timeoutConfig: HostTimeoutConfig,
    private val mainThreadGuard: MainThreadGuard,
) {
    private val lock = table.lock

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
        Collections.newSetFromMap(IdentityHashMap())

    /**
     * Root binders of extensions whose shutdown call is running, keyed by plugin ID. Guarded by
     * [lock]. The shutdown call itself adds and removes its entry, so the entry lasts exactly as
     * long as the call, including a call that outlived its deadline. Such an extension is not
     * asked to shut down again, and a bind that reaches the same service instance is refused
     * until the call returns, so a late shutdown cannot close what a new session has just set up.
     */
    private val stuckShutdowns = mutableMapOf<String, IBinder>()

    /** See [PluginBindingManager.releaseWaitMs]. */
    @Volatile
    var releaseWaitMs: Long = TEARDOWN_UNBIND_MARGIN_MS

    /** Longest time a teardown takes: the deadline of its shutdown call and that of its release. */
    val teardownLimitMs: Long = timeoutConfig.initializeTimeoutMs + TEARDOWN_UNBIND_MARGIN_MS

    /** Connection releases that are queued or running. */
    fun pendingReleaseCount(): Int = synchronized(lock) { pendingReleases.size }

    /** True while so many releases have not finished that no new connection may be opened. */
    fun isBehind(): Boolean = pendingReleaseCount() >= MAX_PENDING_RELEASES

    /** True while [root] of [pluginId] has not returned from an earlier shutdown call. */
    fun isShuttingDown(pluginId: String, root: IBinder): Boolean = synchronized(lock) { stuckShutdowns[pluginId] } === root

    /** Shuts the extension of [detached] down and releases its connection; nothing when it had no session. */
    suspend fun teardown(detached: DetachedSession) {
        val session = detached.session ?: return
        withContext(NonCancellable) {
            try {
                if (detached.recipient != null) {
                    runCatching { session.handle.unlinkToDeath(detached.recipient) }
                }
                // An extension in an isolated slot is shut down by the unload that the slot's
                // unbind runs, which has its own time limit, so it is not asked twice. Any other
                // extension gets a best-effort shutdown before it is unbound. Both calls run on a
                // teardown thread, never on the caller's thread (which can be the main thread),
                // and the teardown continues after their deadlines whether or not they returned.
                if (!session.discovered.isSandboxedBundle) {
                    shutdownWithin(session)
                }
                release(session.discovered.pluginId, session.handle)
            } finally {
                table.endTeardown(detached.entry, detached.teardown)
            }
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
            CallJournal.lifecycle(
                pluginId, ExtensionDebug.Level.WARN,
                "shutdown not sent: an earlier shutdown of this extension has not returned",
            )
            return
        }
        val outcome = shutdownCalls.run<Unit>(
            deadlineMs = deadlineMs,
            withdrawIfLate = true,
            onUnclaimed = {
                CallJournal.lifecycle(
                    pluginId, ExtensionDebug.Level.INFO,
                    "shutdown returned after its deadline",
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
     * it at most [releaseWaitMs]. Errors are ignored, as for a best-effort release.
     * The release runs to its end even when the wait ends first. A connection whose release is
     * already queued or running is not queued again.
     */
    suspend fun release(pluginId: String, handle: ServiceBindingHandle) {
        if (!synchronized(lock) { pendingReleases.add(handle) }) return
        val outcome = releaseCalls.run<Unit>(releaseWaitMs, withdrawIfLate = false) {
            try {
                handle.unbind()
            } finally {
                synchronized(lock) { pendingReleases.remove(handle) }
            }
        }
        if (outcome is DeadlineCalls.Outcome.Late) {
            CallJournal.lifecycle(
                pluginId, ExtensionDebug.Level.WARN,
                "unbind did not return within $releaseWaitMs ms; it continues in the background",
                releaseWaitMs,
            )
        }
    }

    /**
     * Queues the release of [handle] (and the removal of [recipient]) on a release thread without
     * waiting for it, then runs [after]. A connection whose release is already queued or running
     * is not queued again; [after] then runs at once.
     */
    fun launchRelease(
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

    private companion object {
        /**
         * Deadline for the unbind that follows a teardown's shutdown call. It covers the wait of
         * [com.music.spotui.plugin.host.bundle.ExtensionSlotManager] for a slot's unload.
         */
        const val TEARDOWN_UNBIND_MARGIN_MS = 4_000L

        /** Connection releases that may be outstanding before a new bind is refused. */
        const val MAX_PENDING_RELEASES = 8

        /** Threads for teardown shutdown calls. */
        const val SHUTDOWN_THREADS = 3

        /** Threads for connection releases. */
        const val RELEASE_THREADS = 2
    }
}
