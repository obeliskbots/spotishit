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
package com.music.spotui.cache

import java.util.Collections
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies that [RecentMap] keeps only its most recently used entries. */
class RecentMapTest {

    @Test
    fun dropsTheLeastRecentlyUsedEntry() {
        val map = RecentMap<String, Int>(3)
        map["a"] = 1
        map["b"] = 2
        map["c"] = 3
        assertEquals(1, map["a"])
        map["d"] = 4
        assertEquals(3, map.size)
        assertNull("b was the least recently used", map["b"])
        assertTrue(map.containsKey("a"))
        assertTrue(map.containsKey("d"))
    }

    @Test
    fun threadSafeCopyKeepsTheLimit() {
        val map = RecentMap.threadSafe<Int, Int>(50)
        val threads = (0 until 4).map { worker ->
            Thread { repeat(1_000) { map[worker * 1_000 + it] = it } }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(50, map.size)
    }

    @Test
    fun worksAsASet() {
        val set = Collections.newSetFromMap(RecentMap.threadSafe<String, Boolean>(2))
        assertTrue(set.add("x"))
        assertFalse(set.add("x"))
        set.add("y")
        set.add("z")
        assertEquals(setOf("y", "z"), set.toSet())
    }
}
