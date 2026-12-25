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

package com.music.spotui.di

import android.content.Context
import android.media.AudioManager
import com.music.spotui.audio.PlayAlongside
import kotlinx.coroutines.delay

/**
 * Keeps playback that restarts by itself, for example after the connection returned, from
 * sounding during a phone call. A start by the listener is not affected.
 */
internal object PhoneCall {
    /** How often a waiting restart looks whether the call has ended. */
    const val CHECK_MS = 1_000L

    /**
     * Whether a restart waits, for the audio [mode] of the phone. Internet calls share their mode
     * with voice recorders and games, during which music may go on, so that mode counts only when
     * playback [lostSound] to it.
     */
    fun holds(mode: Int, lostSound: Boolean): Boolean = when (mode) {
        AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL -> true
        AudioManager.MODE_IN_COMMUNICATION -> lostSound
        else -> false
    }

    /** Whether a call holds a restart now. Never while the listener lets music play alongside other sound. */
    fun holdsNow(context: Context, lostSound: Boolean): Boolean {
        if (PlayAlongside.enabled(context)) return false
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return holds(audio.mode, lostSound)
    }

    /** Returns once no call holds a restart. */
    suspend fun awaitEnd(context: Context, lostSound: Boolean) {
        while (holdsNow(context, lostSound)) delay(CHECK_MS)
    }
}
