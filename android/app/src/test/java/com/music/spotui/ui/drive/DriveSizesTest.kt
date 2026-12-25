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
package com.music.spotui.ui.drive

import com.music.spotui.drive.DriveStore.GB
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The sizes on the page of Google Drive. */
class DriveSizesTest {
    @Test
    fun sizesReadAsInGoogleDrive() {
        assertEquals("15 GB", driveSize(15 * GB))
        assertEquals("1.3 TB", driveSize(1_331 * GB))
        assertEquals("8.2 MB", driveSize(8_600_000L))
        assertEquals("130 MB", driveSize(136_000_000L))
        assertEquals("512 KB", driveSize(512L * 1024L))
        assertEquals("0 B", driveSize(0L))
    }

    @Test
    fun aTypedNumberIsReadInGigabytes() {
        assertEquals(80 * GB, roomOf("80"))
        assertEquals(GB * 5 / 2, roomOf("2,5"))
        assertEquals(GB / 2, roomOf(".5"))
        assertEquals(80 * GB, roomOf("٨٠"))
        for (text in arrayOf("", "0", ".", "1.2.3")) assertNull(text, roomOf(text))
    }
}
