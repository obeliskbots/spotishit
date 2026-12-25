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
package com.music.spotui.audio

import android.app.Application
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Duration

/** Verifies that the Wi-Fi lock of a stream is held while it loads and given back soon after. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StreamingWakeModeTest {
    private var loading = false
    private var released = false
    private var wakeMode = C.WAKE_MODE_NONE
    private val listeners = mutableListOf<Player.Listener>()

    private val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
        when (method.name) {
            "getApplicationLooper" -> Looper.getMainLooper()
            "isLoading" -> loading
            "isReleased" -> released
            "setWakeMode" -> { check(!released) { "The player is gone" }; wakeMode = args[0] as Int; null }
            "addListener" -> { listeners += args[0] as Player.Listener; null }
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args[0]
            else -> error("Unexpected call: ${method.name}")
        }
    } as ExoPlayer

    private fun load(isLoading: Boolean) {
        loading = isLoading
        listeners.forEach { it.onIsLoadingChanged(isLoading) }
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun aStreamHoldsTheWifiLockOnlyAroundItsBursts() {
        loading = true
        StreamingWakeMode.of(player).use(isActivePlayer = true, isLocalSource = false)
        assertEquals(C.WAKE_MODE_NETWORK, wakeMode)

        load(false)
        pass(1_000)
        assertEquals("A short pause between two requests keeps the lock", C.WAKE_MODE_NETWORK, wakeMode)
        load(true)
        pass(10_000)
        assertEquals("A long burst keeps the lock", C.WAKE_MODE_NETWORK, wakeMode)

        load(false)
        pass(4_000)
        assertEquals("The full buffer plays without the Wi-Fi lock", C.WAKE_MODE_LOCAL, wakeMode)
        load(true)
        assertEquals(C.WAKE_MODE_NETWORK, wakeMode)
    }

    @Test
    fun aPlayerThatIsNoLongerActiveHoldsNothing() {
        val mode = StreamingWakeMode.of(player)
        mode.use(isActivePlayer = true, isLocalSource = false)
        mode.use(isActivePlayer = false, isLocalSource = false)
        assertEquals(C.WAKE_MODE_NONE, wakeMode)
        load(true)
        assertEquals(C.WAKE_MODE_NONE, wakeMode)
    }

    @Test
    fun aPlayerReleasedAfterItsLastBurstIsLeftAlone() {
        StreamingWakeMode.of(player).use(isActivePlayer = true, isLocalSource = false)
        load(false)
        released = true
        pass(4_000)
        assertEquals(C.WAKE_MODE_NETWORK, wakeMode)
    }

    @Test
    fun eachPlayerHasOneObject() {
        assertSame(StreamingWakeMode.of(player), StreamingWakeMode.of(player))
        assertEquals(1, listeners.size)
    }
}
