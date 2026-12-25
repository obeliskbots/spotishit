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

import android.view.View
import androidx.media3.session.legacy.MediaSessionCompat
import androidx.media3.session.legacy.PlaybackStateCompat
import com.bumptech.glide.RequestBuilder
import com.music.spotui.audio.PausedPlayer
import com.music.spotui.ui.components.Haptics
import com.music.spotui.ui.notification.SessionAnnouncements
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The build inserts calls to these methods into the libraries (`LibraryHooksClassVisitor` in
 * `build-logic`). The compiler does not see those calls, so a changed signature would only show as
 * a crash when the app draws its first text or picture, or pauses its first song.
 */
class LibraryHookTargetsTest {

    @Test
    fun theMethodsTheLibrariesCallKeepTheirSignatures() {
        assertTarget(Lang::class.java, "t", String::class.java, String::class.java)
        assertTarget(PlaybackArtwork::class.java, "model", Any::class.java, Any::class.java)
        assertTarget(PlaybackArtwork::class.java, "configure", RequestBuilder::class.java, RequestBuilder::class.java)
        assertTarget(
            PausedPlayer::class.java,
            "untilNextLook",
            Long::class.java,
            Long::class.java, Any::class.java, Int::class.java, Boolean::class.java, Boolean::class.java,
        )
        assertTarget(SessionAnnouncements::class.java, "state", Void.TYPE, MediaSessionCompat::class.java, PlaybackStateCompat::class.java)
        assertTarget(SessionAnnouncements::class.java, "queue", Void.TYPE, MediaSessionCompat::class.java, List::class.java)
        assertTarget(Haptics::class.java, "play", Boolean::class.java, View::class.java, Int::class.java)
    }

    private fun assertTarget(owner: Class<*>, name: String, result: Class<*>, vararg parameters: Class<*>) {
        val method = owner.getMethod(name, *parameters)
        assertEquals("$name returns", result, method.returnType)
        assertTrue("$name is static", Modifier.isStatic(method.modifiers))
    }
}
