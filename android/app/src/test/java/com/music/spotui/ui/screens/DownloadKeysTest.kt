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
package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadKeysTest {
    @Test
    fun repeatedKeysBecomeUniqueAndFirstKeepsItsKey() {
        val keys = uniqueKeys(listOf("song:/a", "song:/b", "song:/a", "song:/a"))
        assertEquals(listOf("song:/a", "song:/b", "song:/a#1", "song:/a#2"), keys)
        assertEquals(keys.size, keys.toSet().size)
    }
}
