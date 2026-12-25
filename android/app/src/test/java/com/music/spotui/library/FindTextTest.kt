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
package com.music.spotui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The comparison behind the find field of a playlist, an album, Liked Songs and the other lists. */
class FindTextTest {
    @Test
    fun accentsCaseAndOuterSpacesMakeNoDifference() {
        assertTrue(FindText("beyonce ").isIn("Halo", "Beyoncé"))
        assertTrue(FindText("BEYONCÉ").isIn("beyonce"))
        assertTrue(FindText("sigur ros").isIn("Sigur Rós"))
        // Some files hold an accent as a character of its own.
        assertTrue(FindText("é").isIn("Cafe\u0301"))
        assertTrue(FindText("елка").isIn("Ёлка"))
        assertFalse(FindText("halo b").isIn("Halo", "Beyoncé"))
    }

    @Test
    fun vowelSignsAreLettersOfTheWord() {
        assertTrue(FindText("दिल").isIn("दिल से"))
        assertFalse(FindText("दिल").isIn("दल"))
        assertTrue(FindText("รัก").isIn("ความรัก"))
        assertFalse(FindText("รัก").isIn("รก"))
    }

    @Test
    fun whatWasFoundBeforeIsStillFound() {
        assertTrue(FindText("ΟΔΟΣ Α").isIn("οδοσ α"))
        assertTrue(FindText("ışık").isIn("IŞIK"))
        assertTrue(FindText("がく").isIn("おんがく"))
        assertTrue(FindText("음악").isIn("한국 음악"))
        assertTrue(FindText("  ").isIn("Halo"))
        assertTrue(FindText("").wordsIn("Halo"))
    }
}
