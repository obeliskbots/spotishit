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
import com.music.spotui.play.LikeBus
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks that a destroyed playback service drops the static references [LikeBus] and [Tune] hold
 * to it, and that it never clears a replacement service attached in the meantime.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServiceDetachTest {

    @Test
    fun destroyedServiceIsForgottenOnlyByItself() {
        val first = Service()
        val second = Service()
        LikeBus.attach(first)
        Tune.service(first)
        // A new service can attach before the old one has finished its teardown.
        LikeBus.attach(second)
        Tune.service(second)

        LikeBus.detach(first)
        Tune.detachService(first)
        assertSame(second, likeBusService())
        assertSame(second, Tune.service())

        LikeBus.detach(second)
        Tune.detachService(second)
        assertNull(likeBusService())
        assertNull(Tune.service())
    }

    private class Service : PlaybackCommands {
        override fun skip(forward: Boolean) = Unit
        override fun previousSong() = Unit
        override fun handleSystemLike() = Unit
        override fun handleSystemShuffle(smart: Boolean) = Unit
        override fun refreshSystemMediaButtons() = Unit
    }

    private fun likeBusService(): Any? =
        LikeBus::class.java.getDeclaredField("service").apply { isAccessible = true }.get(null)
}
