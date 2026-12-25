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

package com.music.spotui

import android.app.Application
import android.os.Build
import android.os.Process
import android.webkit.WebView
import java.io.File

/**
 * Which of the app's processes this is. The app has several: the main one, one for each sign-in
 * page, one for the lyrics page, one for the lock screen wallpaper, and an isolated one for each
 * extension.
 */
object AppProcess {
    /** The full name, such as "com.music.spotishit:lockglow". */
    @JvmStatic
    val name: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName() else written()
    }

    /** Whether this process has no access to the app's files, as those of the extensions. */
    @JvmStatic
    val isIsolated: Boolean
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Process.isIsolated() else Process.myUid() % USERS in ISOLATED

    /** The folder that the web views of this process keep their data in, where it is not the shared one. */
    @Volatile
    private var webFolder: String? = null

    /**
     * Gives the web views of this process a data folder of their own, and with it cookies of their
     * own. Call it before the first web view. Android 8 has no function for it; there [webFolder]
     * answers the web view's own question for its folder (see [MyApplication.getDir]).
     */
    @JvmStatic
    fun separateWebData(suffix: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) WebView.setDataDirectorySuffix(suffix) else webFolder = "${WEB_FOLDER}_$suffix"
    }

    /** The name of the folder to open when [name] is asked for. */
    fun folder(name: String?): String? = if (name == WEB_FOLDER) webFolder ?: name else name

    /** The name as the system writes it into the arguments of the process, for versions without a function for it. */
    private fun written(): String =
        runCatching { File("/proc/self/cmdline").readText().substringBefore('\u0000').trim() }.getOrDefault("")

    private const val WEB_FOLDER = "webview"

    /** The user ids of one person on the phone, and those among them that belong to isolated processes. */
    private const val USERS = 100_000
    private val ISOLATED = 99_000..99_999
}
