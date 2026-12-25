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

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android keeps one scheduled job per number in an app: two kinds of work with the same number replace each other. */
class JobIdsTest {
    @Test
    fun everyScheduledJobHasANumberOfItsOwn() {
        val users = File("src/main/java").walkTopDown().filter { it.extension == "kt" || it.extension == "java" }
            .flatMap { file -> NUMBER.findAll(file.readText()).map { it.groupValues[1].uppercase() to file.name } }
            .groupBy({ it.first }, { it.second })

        assertTrue("Too few jobs were found: $users", users.size >= 7)
        assertEquals(emptyMap<String, List<String>>(), users.filterValues { it.size > 1 })
    }

    private companion object {
        /** The numbers of the jobs all begin alike. */
        val NUMBER = Regex("""= ?(0x5E1E[0-9A-Fa-f]{2})\b""")
    }
}
