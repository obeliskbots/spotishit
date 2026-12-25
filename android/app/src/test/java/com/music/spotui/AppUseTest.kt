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

package com.music.spotui

import org.junit.Assert.assertEquals
import org.junit.Test

class AppUseTest {
    @Test
    fun workWaitsUntilTheAppIsInUseAndThenRunsOnceInOrder() {
        val ran = ArrayList<String>()
        // Other tests of this process may have used the app already.
        AppUse::class.java.getDeclaredField("begun").apply { isAccessible = true }.setBoolean(null, false)
        AppUse.whenUsed { ran += "cache" }
        AppUse.whenUsed { ran += "connect" }
        assertEquals(emptyList<String>(), ran)

        AppUse.begin()
        AppUse.begin()
        assertEquals(listOf("cache", "connect"), ran)

        AppUse.whenUsed { ran += "later" }
        assertEquals(listOf("cache", "connect", "later"), ran)
    }
}
