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

package com.music.spotui.auto

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.SessionError
import com.music.spotui.MainActivity
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.firstStartPage

/**
 * The sign-in as the car's own media screen (Android Automotive OS) asks for it: a message with a
 * button that opens the app, which the car allows only while it is parked.
 */
@OptIn(UnstableApi::class)
internal object CarSignIn {
    private const val REQUEST = 7

    /** Called on the main thread when the app's pages close, after which the sign-in or the settings can differ. */
    @Volatile
    var onPagesClosed: (() -> Unit)? = null

    /** True while the first start of the app (the listening modes, the sign-in or the setup) is not finished. */
    fun needed(context: Context): Boolean = firstStartPage(context) != null

    /** The answer to a request for the library while the sign-in is [needed]. */
    fun <T : Any> ask(context: Context): LibraryResult<T> {
        Lang.init(context)
        val open = PendingIntent.getActivity(
            context,
            REQUEST,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val extras = Bundle().apply {
            putString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT, Lang.t("Set up"))
            putParcelable(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT, open)
        }
        val message = Lang.t("Set up Spotishit to see your music here. This is possible while the car is parked.")
        return LibraryResult.ofError(SessionError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, message, extras))
    }
}
