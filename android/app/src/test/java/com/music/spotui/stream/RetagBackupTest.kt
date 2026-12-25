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
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks that the copy of a song made before its tags are written does not outlive the work it was made for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RetagBackupTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val backup = File(context.filesDir, "retag-backup/retag-1.bak").apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(2_000))
    }

    @Test
    fun aCopyWithoutAnEntryIsRemoved() {
        MusicFolder.recoverRetags(context)
        assertFalse(backup.exists())
    }

    @Test
    fun copiesStayWhileAnEntryNeedsAttention() {
        context.getSharedPreferences("spotishit_music_folder", 0).edit().putString("${MusicFolder.JOURNAL}/music/song.flac", "unreadable").commit()
        MusicFolder.recoverRetags(context)
        assertTrue(backup.exists())
    }
}
