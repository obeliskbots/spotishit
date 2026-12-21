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
package com.music.spotui.stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;

/** Checks that the list states kept for playlist, album and Liked Songs screens keep no screen that has gone. */
public class PlaybackPlaylistTopTest {

    /** A view model store owner stand-in whose lifecycle the test drives. */
    private static final class Owner implements LifecycleOwner {
        final LifecycleRegistry registry = LifecycleRegistry.createUnsafe(this);
        @Override public Lifecycle getLifecycle() { return registry; }
    }

    @Test
    public void listStatesAreForgottenWhenTheirOwnerIsDestroyed() {
        Owner owner = new Owner();
        owner.registry.setCurrentState(Lifecycle.State.RESUMED);
        int before = PlaybackPlaylistTop.keptOwners();
        Object first = new Object();
        assertSame(first, PlaybackPlaylistTop.keep(owner, "playlist", first));
        assertSame(first, PlaybackPlaylistTop.keep(owner, "playlist", new Object()));
        assertEquals(before + 1, PlaybackPlaylistTop.keptOwners());

        owner.registry.setCurrentState(Lifecycle.State.DESTROYED);
        assertEquals(before, PlaybackPlaylistTop.keptOwners());

        // A destroyed owner keeps nothing: each call gets the state it created.
        Object created = new Object();
        assertSame(created, PlaybackPlaylistTop.keep(owner, "playlist", created));
        assertEquals(before, PlaybackPlaylistTop.keptOwners());
    }
}
