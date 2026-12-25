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

package com.music.spotui.connect

import android.app.Application
import android.os.Looper
import com.music.spotui.cast.CastDevice
import com.music.spotui.cast.CastMediaStatus
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.tvsync.PairedTv
import com.music.spotui.tvsync.TvCast
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Picking a Spotify device while a speaker or a TV is the output: the phone's controls and the
 * shown position belong to the picked device from then on, not to the output before it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChooseRemoteTest {

    @After
    fun tearDown() {
        set(SpeakerCast, "device", null)
        set(SpeakerCast, "status", null)
        set(TvCast, "target", null)
        ConnectState.clearExternalRemote()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aSpeakerIsLeftWhenASpotifyDeviceIsPicked() {
        val speaker = CastDevice("speaker", "Speaker", "Model", "127.0.0.1", 1, false)
        set(SpeakerCast, "device", speaker)
        set(SpeakerCast, "status", CastMediaStatus(1, CastMediaStatus.PAUSED, "", 90_000L, 200_000L, "song"))
        ConnectState.setExternalRemote(speaker.outputId, speaker.name, SpeakerCast.OUTPUT_TYPE)

        ConnectState.chooseRemote("desktop", "Desk", "Computer")

        assertEquals("desktop", ConnectState.remote()?.id)
        assertFalse("the speaker no longer receives the controls", SpeakerCast.active)
        assertNull("nor gives the position", SpeakerCast.positionMs())
    }

    @Test
    fun aTvIsLeftWhenASpotifyDeviceIsPicked() {
        set(TvCast, "target", PairedTv("pair", "tv", "TV", "127.0.0.1", 1, "AAAA", 0L))
        ConnectState.setExternalRemote(TvCast.OUTPUT_PREFIX + "pair", "TV", TvCast.OUTPUT_TYPE)

        ConnectState.chooseRemote("desktop", "Desk", "Computer")

        assertEquals("desktop", ConnectState.remote()?.id)
        assertFalse("the TV no longer receives the controls", TvCast.active)
    }

    private fun set(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }
}
