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

package com.music.spotui.stream

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import java.util.WeakHashMap

/** Keeps the scroll position of playlist, album and Liked Songs pages while they are on the back stack. */
object PlaybackPlaylistTop {
    /**
     * List states by view model store owner (a back-stack entry). A list state refers, through
     * its last layout and item compositions, to the composition locals that name its owner, so
     * the weak key alone never cleared an entry and every visited playlist, album and Liked Songs
     * screen stayed in memory. Entries are removed when the owner's lifecycle is destroyed.
     */
    private val entries = WeakHashMap<Any, MutableMap<String, LazyListState>>()

    private val forgetOwner: LifecycleEventObserver = object : LifecycleEventObserver {
        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (event != Lifecycle.Event.ON_DESTROY) return
            synchronized(entries) { entries.remove(source) }
            source.lifecycle.removeObserver(this)
        }
    }

    /**
     * The list state of the page [key] on this back-stack entry. It is also saved with the
     * screen, so a main screen created again from saved state keeps the position.
     */
    @Composable
    fun rememberListState(key: String): LazyListState {
        val created = rememberSaveable(key, saver = LazyListState.Saver) { LazyListState() }
        return keep(LocalViewModelStoreOwner.current, key, created)
    }

    /** Returns the list state kept for [owner] and [key], keeping [created] when there is none. */
    @JvmStatic
    internal fun keep(owner: Any?, key: String, created: LazyListState): LazyListState {
        if (owner == null || owner is LifecycleOwner && !watch(owner)) return created
        return synchronized(entries) { entries.getOrPut(owner) { HashMap() }.getOrPut(key) { created } }
    }

    /** Number of owners with kept list states, for tests. */
    internal fun keptOwners(): Int = synchronized(entries) { entries.size }

    /**
     * Registers the removal of [owner]'s list states when its lifecycle is destroyed, the first
     * time a state is kept for it. Returns false for an owner that is already destroyed, whose
     * states are then not kept. Runs on the main thread, as composition does.
     */
    private fun watch(owner: LifecycleOwner): Boolean {
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return false
        val known = synchronized(entries) { entries.containsKey(owner) }
        if (!known) owner.lifecycle.addObserver(forgetOwner)
        return true
    }
}
