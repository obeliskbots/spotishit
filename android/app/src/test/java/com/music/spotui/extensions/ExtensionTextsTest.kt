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
package com.music.spotui.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionTextsTest {
    @Test
    fun rowsAreTranslatedInOneCallAndJoinedPerText() {
        var calls = 0
        val result = ExtensionTexts.translateRows(listOf("Uno\nDue", "Tre"), "en") { rows, target ->
            calls++
            assertEquals("en", target)
            assertEquals(listOf("Uno", "Due", "Tre"), rows)
            listOf("One", "", "Three")
        }!!
        assertEquals(1, calls)
        assertEquals("One\nDue", result["Uno\nDue"])
        assertEquals("Three", result["Tre"])
    }

    @Test
    fun aFailedOrShortAnswerTranslatesNothing() {
        assertNull(ExtensionTexts.translateRows(listOf("Uno"), "en") { _, _ -> null })
        assertNull(ExtensionTexts.translateRows(listOf("Uno\nDue"), "en") { _, _ -> listOf("One") })
    }

    @Test
    fun onlySentencesAreSent() {
        assertTrue(ExtensionTexts.worthSending("Scegli la sorgente preferita"))
        assertFalse(ExtensionTexts.worthSending("netease,tidal,qobuz,deezer"))
        assertFalse(ExtensionTexts.worthSending("https://example.com/a b"))
        assertFalse(ExtensionTexts.worthSending("24"))
    }
}
