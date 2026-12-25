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

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The name of the list played last is there again after a start without a connection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayingFromNameTest {
    @Test
    fun aNameThatCannotBeReadComesFromTheLastRunOfTheSameList() {
        val store = RuntimeEnvironment.getApplication().getSharedPreferences("playing_from", Context.MODE_PRIVATE)
        assertEquals("", PlayerContextLink.kept(store, "playlist:a", ""))
        assertEquals("Top Hits", PlayerContextLink.kept(store, "playlist:a", "Top Hits"))
        assertEquals("Top Hits", PlayerContextLink.kept(store, "playlist:a", ""))
        assertEquals("another list has its own name", "", PlayerContextLink.kept(store, "playlist:b", ""))
        assertEquals("Renamed", PlayerContextLink.kept(store, "playlist:a", "Renamed"))
        assertEquals("Renamed", PlayerContextLink.kept(store, "playlist:a", ""))
    }
}
