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

package com.music.spotui.ui.notification

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import com.music.spotui.local.LocalLibraryStore
import java.io.FileNotFoundException

/**
 * Reads the covers of the songs on this phone from Android's media library.
 *
 * The library makes such a cover from a song file of the album. It keeps the ones it made, but for
 * an album without a picture it opens and searches a file again with every request. The session, the
 * notification, the widgets and the covers next in the queue all ask, and ask again later, so each
 * song without a cover cost more than playing it. An album without a picture is therefore
 * remembered until music on the phone changes or the app is opened again.
 */
internal object PhoneCovers {
    private const val ADDRESS = "content://media/"

    /** Albums whose answer is remembered. */
    private const val KNOWN = 256

    /**
     * After the first answer without a picture nobody asks again for this long. The second one
     * counts for good, so that a library that was only starting is asked twice.
     */
    internal const val DOUBT_MS = 1_500L

    private class Answer {
        var missedAt = 0L

        @Volatile
        var missing = false
    }

    private val answers = object : LruCache<String, Answer>(KNOWN) {
        override fun create(key: String) = Answer()
    }

    /**
     * Told on the main thread after [askAgain], so that whoever gave up on the cover of the song that
     * plays looks for it again.
     */
    internal var onAskAgain: (() -> Unit)? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Opens an address of the media library; replaced in tests. */
    internal var open: (Context, String) -> ByteArray? = { context, uri ->
        context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() }
    }

    /** Whether [uri] names a cover in Android's media library. */
    fun isOne(uri: String): Boolean = uri.startsWith(ADDRESS)

    /** Whether the media library has no cover for [uri], as far as the files are known. */
    fun isMissing(uri: String): Boolean = isOne(uri) && answers.get(uri).missing

    /** The encoded picture at [uri], or null without one. Blocks, so it runs on a worker thread. */
    fun read(context: Context, uri: String): ByteArray? {
        val answer = answers.get(uri)
        // Requests for the same cover follow each other, so that one answer serves all of them.
        synchronized(answer) {
            val asked = answer.missedAt > 0L
            if (answer.missing || asked && SystemClock.elapsedRealtime() - answer.missedAt < DOUBT_MS) return null
            try {
                val picture = open(context, uri)
                answer.missedAt = 0L
                return picture
            } catch (_: FileNotFoundException) {
                // Without access to the music every cover is refused, and the access may be given at any time.
                answer.missing = asked && LocalLibraryStore.hasAudioPermission(context)
                answer.missedAt = SystemClock.elapsedRealtime()
                if (asked) LocalLibraryStore.watchFiles(context)
            } catch (_: Exception) {
                // Without the permission for music, for example. Nothing is known about the picture then.
            }
            return null
        }
    }

    /**
     * Has the library asked again for the covers it did not have: music on the phone was added,
     * changed or removed, or the listener was away and may have put a picture beside a song, which
     * Android does not report.
     */
    fun askAgain() {
        answers.evictAll()
        if (onAskAgain != null) main.post { onAskAgain?.invoke() }
    }
}
