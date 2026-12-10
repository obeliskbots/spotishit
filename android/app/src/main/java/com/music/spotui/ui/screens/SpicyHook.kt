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

package com.music.spotui.ui.screens

import android.content.Context
import android.view.View
import com.music.spotui.lyrics.SpicyLyrics

/**
 * Adapter between Compose's `AndroidView` and the Spicy lyrics view.
 *
 * [create] returns a one-argument function. In [MODE_CREATE] the argument is a [Context] and
 * the result is a newly built lyrics view. In [MODE_BIND] the argument is an existing view that
 * is rebound to the current track. The adapter is also a [Runnable]: the lyrics view calls
 * `run` when the user requests an action, and that runs the callback passed to [create].
 */
class SpicyHook private constructor() : (Any?) -> Any?, Runnable {

    private var mode: Int = MODE_CREATE
    private var inline: Boolean = false
    private var title: String = ""
    private var artist: String = ""
    private var album: String = ""
    private var callback: (() -> Unit)? = null

    override fun invoke(target: Any?): Any? {
        if (mode == MODE_CREATE) {
            return SpicyLyrics.build(target as Context, inline, this, title, artist, album)
        }
        SpicyLyrics.bind(target as View, title, artist, album, this)
        return Unit
    }

    override fun run() {
        callback?.invoke()
    }

    companion object {
        /** Builds a new lyrics view from a [Context]. */
        const val MODE_CREATE = 0

        /** Rebinds an existing lyrics view to the current track. */
        const val MODE_BIND = 1

        /** Creates the adapter for one mode, one lyrics layout and one set of track fields. */
        @JvmStatic
        fun create(
            mode: Int,
            inline: Boolean,
            title: String,
            artist: String,
            album: String,
            callback: () -> Unit,
        ): (Any?) -> Any? {
            val hook = SpicyHook()
            hook.mode = mode
            hook.inline = inline
            hook.title = title
            hook.artist = artist
            hook.album = album
            hook.callback = callback
            return hook
        }
    }
}
