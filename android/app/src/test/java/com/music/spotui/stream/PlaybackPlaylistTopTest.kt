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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Checks that the list states kept for playlist, album and Liked Songs screens keep no screen that has gone. */
class PlaybackPlaylistTopTest {
    /** A view model store owner stand-in whose lifecycle the test drives. */
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun listStatesAreForgottenWhenTheirOwnerIsDestroyed() {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.RESUMED
        val before = PlaybackPlaylistTop.keptOwners()
        val first = LazyListState()
        assertSame(first, PlaybackPlaylistTop.keep(owner, "playlist", first))
        assertSame(first, PlaybackPlaylistTop.keep(owner, "playlist", LazyListState()))
        assertEquals(before + 1, PlaybackPlaylistTop.keptOwners())

        owner.registry.currentState = Lifecycle.State.DESTROYED
        assertEquals(before, PlaybackPlaylistTop.keptOwners())

        // A destroyed owner keeps nothing: each call gets the state it created.
        val created = LazyListState()
        assertSame(created, PlaybackPlaylistTop.keep(owner, "playlist", created))
        assertEquals(before, PlaybackPlaylistTop.keptOwners())
    }
}
