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

package com.music.spotui.dj

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks that a screen reader is offered the three buttons that the DJ pill draws into one view. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DjPillViewTest {
    @Test
    fun aScreenReaderIsOfferedEachButton() {
        val labels = DjPillView(RuntimeEnvironment.getApplication()).createAccessibilityNodeInfo()
            .actionList.mapNotNull { it.label?.toString() }
        assertEquals(listOf("Less like this", "More like this", "Switch it up"), labels.sorted())
    }
}
