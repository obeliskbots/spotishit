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

package com.music.spotui.ui.window

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThisDeviceTest {
    @Test
    @Config(qualifiers = "w411dp-h890dp")
    fun aPhoneIsCalledAPhone() = assertEquals("This phone", ThisDevice.name())

    @Test
    @Config(qualifiers = "w890dp-h411dp-land")
    fun aPhoneOnItsSideStaysAPhone() = assertEquals("This phone", ThisDevice.name())

    @Test
    @Config(qualifiers = "w800dp-h1280dp")
    fun aTabletIsCalledATablet() = assertEquals("This tablet", ThisDevice.name())
}
