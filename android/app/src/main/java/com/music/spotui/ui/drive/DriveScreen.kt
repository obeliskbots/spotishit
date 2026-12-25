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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavController
import com.music.spotui.drive.Drive
import com.music.spotui.ui.navigation.Routes

/**
 * Google Drive as Settings opens it: the offer to connect it ([DrivePage]) or, once it is connected,
 * what is there ([DriveSettingsPage]).
 */
@Composable
internal fun DriveScreen(navController: NavController) {
    val context = LocalContext.current
    var connected by rememberSaveable { mutableStateOf(Drive.connected(context)) }
    fun leave() {
        navController.popBackStack()
    }
    if (connected) {
        DriveSettingsPage(
            onBack = ::leave,
            onSongs = { navController.navigate(Routes.DriveSongs.route) },
            onBedtime = { navController.navigate(Routes.Bedtime.route) },
            onDisconnected = ::leave,
        )
    } else {
        DrivePage(onDone = { connected = true }, onLater = ::leave)
    }
}
