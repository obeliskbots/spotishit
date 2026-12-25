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

import android.app.Application
import android.os.Looper
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Changes of the Library's folders that the account does not take, such as without a connection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FoldersWithoutConnectionTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun settle() {
        val until = System.nanoTime() + 1_500_000_000L
        while (System.nanoTime() < until) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        }
    }

    /** The second change was taken back to a list that still had the first one, whose folder then stayed. */
    @Test
    fun severalChangesAreAllTakenBack() {
        val outer = LibraryFolders.create(context, "Outer")
        LibraryFolders.create(context, "Inner", into = outer)
        assertEquals(listOf("Outer", "Inner"), LibraryFolders.tree.folders.map { it.name })
        settle()
        assertEquals(emptyList<LibraryFolder>(), LibraryFolders.tree.folders)
    }
}
