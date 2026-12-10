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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectDeviceVerdictTest {

    @Test
    fun licenseRefusalsCountButRateLimitsDoNot() {
        assertTrue(DirectDeviceVerdict.isDeviceRefusal("Firefox fallback: license rejected: HTTP 403"))
        assertTrue(DirectDeviceVerdict.isDeviceRefusal("track=x phase=Firefox fallback: license rejected: HTTP 403 stage=license-and-player-prepare"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal("license rejected: HTTP 429"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal("Direct standby HTTP 403"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal("too many requests"))
        assertFalse(DirectDeviceVerdict.isDeviceRefusal(null))
    }
}
