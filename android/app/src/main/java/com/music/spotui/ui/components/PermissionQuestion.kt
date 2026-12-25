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

package com.music.spotui.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import com.music.spotui.update.findActivity

/**
 * Android's question for one permission. After a refusal Android asks once more; after the second
 * one it answers by itself without showing anything, and then only the app's page in the system
 * settings helps.
 */
internal class PermissionQuestion(
    private val context: Context,
    private val permission: String,
    private val refusedForGood: MutableState<Boolean>,
) {
    internal lateinit var launcher: ActivityResultLauncher<String>
    private var askedAt = 0L
    private var settingsInstead = true

    /** Whether Android no longer shows its question. */
    val blocked: Boolean get() = refusedForGood.value

    /**
     * Asks, or opens the system settings when Android no longer shows its question. Without
     * [settingsInstead] the settings stay closed if that turns out only now, for a question that
     * another one follows.
     */
    fun ask(settingsInstead: Boolean = true) {
        if (blocked) return openAppSettings(context)
        this.settingsInstead = settingsInstead
        askedAt = SystemClock.elapsedRealtime()
        launcher.launch(permission)
    }

    /**
     * Takes in the answer. Android names a reason to ask again only between the first and the
     * second refusal. A refusal that comes at once is Android's own: nobody has seen a question, so
     * the settings open without another tap.
     */
    internal fun answered(granted: Boolean) {
        val activity = context.findActivity()
        refusedForGood.value = !granted &&
            (activity == null || !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission))
        val shown = SystemClock.elapsedRealtime() - askedAt >= NOT_SHOWN_MS
        if (blocked && !shown && settingsInstead) openAppSettings(context)
    }

    private companion object {
        const val NOT_SHOWN_MS = 500L
    }
}

/** The question for [permission]; [onAnswer] hears each answer. */
@Composable
internal fun rememberPermissionQuestion(permission: String, onAnswer: (granted: Boolean) -> Unit): PermissionQuestion {
    val context = LocalContext.current
    val refusedForGood = rememberSaveable(permission) { mutableStateOf(false) }
    val question = remember(context, permission) { PermissionQuestion(context, permission, refusedForGood) }
    question.launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        question.answered(granted)
        onAnswer(granted)
    }
    return question
}

/** Opens this app's page in the system settings, for permissions the dialog no longer offers. */
internal fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
