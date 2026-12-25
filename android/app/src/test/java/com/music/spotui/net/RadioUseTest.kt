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

package com.music.spotui.net

import android.app.Application
import android.os.Looper
import com.music.spotui.lyrics.SpicyPerformance
import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Connections of a hidden app close a moment after the last request, and lookups wait for other requests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RadioUseTest {
    private val original = RadioUse.closeUnused
    private val main get() = shadowOf(Looper.getMainLooper())

    @Before
    fun hide() {
        SpicyPerformance.foreground(false)
        pass(10_000)
        // Hiding the app closes connections on the worker, which would otherwise count for the test that follows.
        RadioUse.worker.submit {}.get(5, TimeUnit.SECONDS)
        // The looper of an earlier test ended with the check it had planned.
        RadioUse.planned.set(false)
    }

    @After
    fun restore() {
        RadioUse.closeUnused = original
        RadioUse.inCar = false
    }

    private fun pass(ms: Long) = main.idleFor(Duration.ofMillis(ms))

    @Test
    fun connectionsCloseOnceAfterTheLastRequest() {
        val closed = Semaphore(0)
        RadioUse.closeUnused = { closed.release() }
        RadioUse.used()
        pass(RadioUse.QUIET_MS - 500)
        RadioUse.used()
        pass(RadioUse.QUIET_MS - 500)
        assertEquals(0, closed.availablePermits())
        pass(1_000)
        assertTrue(closed.tryAcquire(5, TimeUnit.SECONDS))
        pass(600_000)
        assertFalse("closed again without a request", closed.tryAcquire(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun connectionsStayOpenWhileTheAppIsUsed() {
        val closed = Semaphore(0)
        RadioUse.closeUnused = { closed.release() }
        RadioUse.inCar = true
        RadioUse.used()
        pass(60_000)
        assertFalse(closed.tryAcquire(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aLookupGoesOutWithTheNextRequest() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            RadioUse.used()
            var direct = false
            scope.launch { RadioUse.awake(); direct = true }
            assertTrue("the network was just used", direct)

            pass(RadioUse.QUIET_MS + 1_000)
            var later = false
            scope.launch { RadioUse.awake(); later = true }
            assertFalse(later)
            RadioUse.used()
            assertTrue(later)
        } finally {
            scope.cancel()
        }
    }
}
