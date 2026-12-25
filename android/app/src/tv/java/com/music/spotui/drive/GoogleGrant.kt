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
package com.music.spotui.drive

import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** The TV app has no Google Drive connection; the paired phone keeps the listener's settings. */
internal object GoogleGrant {
    sealed interface Answer {
        class Granted(val token: String) : Answer
        class Ask(val sheet: PendingIntent) : Answer
        data object Refused : Answer
        class Unavailable(val why: String) : Answer
    }

    fun available(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = false

    fun ask(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") email: String): Answer =
        Answer.Unavailable("TV")

    fun read(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") data: Intent?): Answer =
        Answer.Unavailable("TV")

    fun forget(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") token: String) = Unit
}
