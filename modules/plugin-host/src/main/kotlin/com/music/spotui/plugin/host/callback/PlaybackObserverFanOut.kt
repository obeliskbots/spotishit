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
package com.music.spotui.plugin.host.callback

import android.os.IBinder
import android.os.RemoteException
import com.music.spotui.plugin.api.v1.IPlaybackObserver
import com.music.spotui.plugin.api.v1.PlaybackSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable

/**
 * Manages opt-in `IPlaybackObserver` subscriptions and rate-limited fan-out of playback
 * updates onto a background dispatcher.
 *
 * Only plugins that explicitly register an observer (and hold approved `CAP_PLAYBACK_OBSERVER`)
 * receive events. State transitions and track changes bypass rate limiting; high-frequency
 * progress snapshots are coalesced to at most one dispatch per [minStateIntervalMs].
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlaybackObserverFanOut(
    // One at a time: with two, an older state could reach an extension after a newer one.
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val minStateIntervalMs: Long = DEFAULT_MIN_STATE_INTERVAL_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()

    private data class Subscription(
        val pluginId: String,
        val observer: IPlaybackObserver,
        val binder: IBinder?,
        val deathRecipient: IBinder.DeathRecipient?,
    )

    private val subscriptions = linkedMapOf<String, Subscription>()
    private var lastDeliveredAtMs: Long = 0L
    private var lastDeliveredSnapshot: PlaybackSnapshot? = null
    private var pendingSnapshot: PlaybackSnapshot? = null
    private var trailingFlushJob: Job? = null
    private var stateSequence: Long = 0L
    private var deliveredStateSequence: Long = 0L
    private val deliveryMutex = Mutex()

    private val _subscribers = MutableStateFlow(0)

    /** Number of currently subscribed opt-in observers. */
    val subscribers: StateFlow<Int> = _subscribers

    /** Returns `true` if [pluginId] currently has an active observer subscription. */
    fun isSubscribed(pluginId: String): Boolean = synchronized(lock) {
        subscriptions.containsKey(pluginId)
    }

    /** Registers [observer] for [pluginId], replacing any prior subscription for the same plugin. */
    fun register(pluginId: String, observer: IPlaybackObserver) {
        val binder = try {
            observer.asBinder()
        } catch (_: Throwable) {
            null
        }
        lateinit var added: Subscription
        val deathRecipient = if (binder != null) {
            IBinder.DeathRecipient { unregisterIfCurrent(pluginId, added) }
        } else {
            null
        }
        added = Subscription(pluginId, observer, binder, deathRecipient)

        val previous = synchronized(lock) {
            val prev = subscriptions.put(pluginId, added)
            _subscribers.value = subscriptions.size
            prev
        }
        unlinkQuietly(previous)
        if (binder != null && deathRecipient != null) {
            try {
                binder.linkToDeath(deathRecipient, 0)
                if (synchronized(lock) { subscriptions[pluginId] !== added }) unlinkQuietly(added)
            } catch (_: RemoteException) {
                unregisterIfCurrent(pluginId, added)
            } catch (_: UnsupportedOperationException) {
                // Local in-memory test binders may not support linkToDeath.
            }
        }
    }

    /** Unregisters [pluginId] (or matching [observer] if provided). */
    fun unregister(pluginId: String, observer: IPlaybackObserver? = null) {
        val removed = synchronized(lock) {
            val current = subscriptions[pluginId] ?: return
            if (observer != null && current.observer !== observer &&
                (current.binder == null || current.binder !== observer.asBinderOrNull())) {
                return
            }
            subscriptions.remove(pluginId).also { _subscribers.value = subscriptions.size }
        }
        unlinkQuietly(removed)
    }

    /** Removes the subscription only when it is still the current one. */
    private fun unregisterIfCurrent(pluginId: String, expected: Subscription) {
        val removed = synchronized(lock) {
            if (subscriptions[pluginId] !== expected) return
            subscriptions.remove(pluginId).also { _subscribers.value = subscriptions.size }
        }
        unlinkQuietly(removed)
    }

    /**
     * Publishes [snapshot] to subscribed observers, rate-limiting high-frequency progress updates
     * while delivering state, track, provider, shuffle, and repeat changes immediately.
     */
    fun notifyPlaybackStateChanged(snapshot: PlaybackSnapshot) {
        val snapshotTargets: List<Subscription>
        val flushDelayMs: Long?
        var snapshotSequence = 0L

        synchronized(lock) {
            if (subscriptions.isEmpty()) {
                lastDeliveredSnapshot = snapshot
                return
            }
            val now = clockMs()
            val immediate = isSignificantChange(lastDeliveredSnapshot, snapshot) ||
                minStateIntervalMs <= 0L ||
                (now - lastDeliveredAtMs) >= minStateIntervalMs

            if (immediate) {
                trailingFlushJob?.cancel()
                trailingFlushJob = null
                pendingSnapshot = null
                lastDeliveredAtMs = now
                lastDeliveredSnapshot = snapshot
                snapshotTargets = subscriptions.values.toList()
                snapshotSequence = ++stateSequence
                flushDelayMs = null
            } else {
                pendingSnapshot = snapshot
                snapshotTargets = emptyList()
                flushDelayMs = if (trailingFlushJob == null) {
                    (minStateIntervalMs - (now - lastDeliveredAtMs)).coerceAtLeast(1L)
                } else {
                    null
                }
            }
        }

        if (snapshotTargets.isNotEmpty()) {
            dispatchState(snapshotTargets, snapshot, snapshotSequence)
        } else if (flushDelayMs != null) {
            scheduleTrailingFlush(flushDelayMs)
        }
    }

    /** Publishes queue updates to all subscribed observers. */
    fun notifyQueueChanged(queueUris: List<String>, currentIndex: Int) {
        val targets = synchronized(lock) { subscriptions.values.toList() }
        if (targets.isEmpty()) return
        val copy = queueUris.toList()
        scope.launch {
            for (sub in targets) {
                if (synchronized(lock) { subscriptions[sub.pluginId] !== sub }) continue
                try {
                    sub.observer.onQueueChanged(copy, currentIndex)
                } catch (_: RemoteException) {
                    unregisterIfCurrent(sub.pluginId, sub)
                }
            }
        }
    }

    override fun close() {
        val removed = synchronized(lock) {
            trailingFlushJob?.cancel()
            trailingFlushJob = null
            pendingSnapshot = null
            val all = subscriptions.values.toList()
            subscriptions.clear()
            _subscribers.value = 0
            all
        }
        removed.forEach(::unlinkQuietly)
        scope.cancel()
    }

    private fun scheduleTrailingFlush(delayMs: Long) {
        synchronized(lock) {
            if (trailingFlushJob != null) return
            trailingFlushJob = scope.launch {
                delay(delayMs)
                val flushTargets: List<Subscription>
                val snapshotToFlush: PlaybackSnapshot?
                var flushSequence = 0L
                synchronized(lock) {
                    trailingFlushJob = null
                    snapshotToFlush = pendingSnapshot
                    pendingSnapshot = null
                    if (snapshotToFlush != null && subscriptions.isNotEmpty()) {
                        lastDeliveredAtMs = clockMs()
                        lastDeliveredSnapshot = snapshotToFlush
                        flushTargets = subscriptions.values.toList()
                        flushSequence = ++stateSequence
                    } else {
                        flushTargets = emptyList()
                    }
                }
                if (snapshotToFlush != null && flushTargets.isNotEmpty()) {
                    dispatchState(flushTargets, snapshotToFlush, flushSequence)
                }
            }
        }
    }

    private fun dispatchState(targets: List<Subscription>, snapshot: PlaybackSnapshot, sequence: Long) {
        scope.launch {
            deliveryMutex.withLock {
                val newest = synchronized(lock) {
                    if (sequence <= deliveredStateSequence) {
                        false
                    } else {
                        deliveredStateSequence = sequence
                        true
                    }
                }
                if (!newest) return@withLock
                for (sub in targets) {
                    if (synchronized(lock) { subscriptions[sub.pluginId] !== sub }) continue
                    try {
                        sub.observer.onPlaybackStateChanged(snapshot)
                    } catch (_: RemoteException) {
                        unregisterIfCurrent(sub.pluginId, sub)
                    }
                }
            }
        }
    }

    private fun isSignificantChange(previous: PlaybackSnapshot?, current: PlaybackSnapshot): Boolean {
        if (previous == null) return true
        return previous.state != current.state ||
            previous.pauseReason != current.pauseReason ||
            previous.contextUri != current.contextUri ||
            previous.track?.spotishitTrackId != current.track?.spotishitTrackId ||
            previous.activeProviderId != current.activeProviderId ||
            previous.shuffleEnabled != current.shuffleEnabled ||
            previous.repeatMode != current.repeatMode ||
            previous.queueIndex != current.queueIndex
    }

    private fun unlinkQuietly(sub: Subscription?) {
        if (sub?.binder != null && sub.deathRecipient != null) {
            try {
                sub.binder.unlinkToDeath(sub.deathRecipient, 0)
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun IPlaybackObserver.asBinderOrNull(): IBinder? = try {
        asBinder()
    } catch (_: Throwable) {
        null
    }

    companion object {
        const val DEFAULT_MIN_STATE_INTERVAL_MS: Long = 250L
    }
}
