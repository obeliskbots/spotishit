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
package com.music.spotui.ui.drive

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.drive.BackupPart
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveBackup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the listener is on the way to a connected Google Drive. */
internal sealed interface LinkStep {
    /** Nothing was asked yet; [failed] after an attempt that did not work. */
    data class Offer(val failed: Boolean = false) : LinkStep
    data object Connecting : LinkStep

    /** Connected, and Drive holds [backups] of other installs; [suggested] belongs on this phone. */
    class Choose(val backups: List<DriveBackup.Found>, val suggested: DriveBackup.Found?) : LinkStep

    /** A backup of [choice] is put on the phone, or could not be ([failed]). */
    data class Restoring(val choice: Choose, val failed: Boolean = false) : LinkStep

    /** Connected; with [restored] the app has to start again with the settings of the backup. */
    data class Done(val restored: Boolean = false) : LinkStep
}

/** Connects Google Drive for a page: the account sheet of Google Play services, then the backups found. */
internal class DriveLink(private val context: Context, private val scope: CoroutineScope) {
    var step by mutableStateOf<LinkStep>(LinkStep.Offer())
        private set

    lateinit var showSheet: (IntentSenderRequest) -> Unit

    fun connect() = advance { Drive.connect(context) }

    fun answered(data: Intent?) = advance { Drive.answered(context, data) }

    private fun advance(sign: () -> Drive.Step) {
        step = LinkStep.Connecting
        scope.launch {
            when (val next = withContext(Dispatchers.IO) { sign() }) {
                is Drive.Step.Sheet -> showSheet(IntentSenderRequest.Builder(next.intent.intentSender).build())
                is Drive.Step.Refused -> step = LinkStep.Offer()
                is Drive.Step.Failed -> step = LinkStep.Offer(failed = true)
                is Drive.Step.Connected -> if (next.backups.isEmpty()) begin() else step = LinkStep.Choose(next.backups, next.suggested)
            }
        }
    }

    /** Goes on with the settings of this phone. */
    fun begin() {
        Drive.begin(context)
        step = LinkStep.Done()
    }

    /** Puts the parts [wanted] of [found], one of [choice], on this phone. */
    fun restore(choice: LinkStep.Choose, found: DriveBackup.Found, wanted: Set<BackupPart>) {
        step = LinkStep.Restoring(choice)
        scope.launch {
            val worked = withContext(Dispatchers.IO) { Drive.restore(context, found, wanted) }
            step = if (worked) LinkStep.Done(restored = true) else LinkStep.Restoring(choice, failed = true)
        }
    }
}

@Composable
internal fun rememberDriveLink(): DriveLink {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link = remember(context) { DriveLink(context, scope) }
    val sheet = rememberLauncherForActivityResult(StartIntentSenderForResult()) { link.answered(it.data) }
    link.showSheet = sheet::launch
    return link
}
