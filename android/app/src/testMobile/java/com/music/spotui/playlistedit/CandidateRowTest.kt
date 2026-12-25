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
package com.music.spotui.playlistedit

import android.app.Application
import com.music.spotui.ui.PhoneWindow
import com.music.spotui.ui.open
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A song on the Add to this playlist page: a tap on it plays it, and only its mark adds it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class CandidateRowTest {
    @Test
    fun aTapOnTheSongPlaysItAndOnlyThePlusAddsIt() {
        val song = AddCandidate("3n3Ppam7vgaVa1iaRUc9Lp", "Harbour Lights", "Ada", "", 180_000, false)
        var played = 0
        var added = 0
        PhoneWindow(411, 830).open({ CandidateRow(song, AddState.NEW, marked = false, player = null, onPlay = { played++ }, onAdd = { added++ }) }) {
            press("Harbour Lights")
            assertEquals(1 to 0, played to added)
            press("Add Harbour Lights to playlist")
            assertEquals(1 to 1, played to added)
        }
    }
}
