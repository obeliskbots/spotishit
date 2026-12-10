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

import com.music.spotui.ui.navigation.bottomChromeInset
import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.music.spotui.browser.ManagedTabPurpose
import com.music.spotui.browser.SpotUiFeature
import com.music.spotui.browser.SpotUiSurfaceCoordinator
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.preferences.StreamQuality
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * Settings. The screen content is produced by the settings host; this
 * composable only passes the navigation controller through.
 */
@Composable
fun SettingsScreen(navController: NavController) {
    AndroidView(
        factory = SettingsHook(SettingsHook.MODE_CREATE, navController, null, null) as (Context) -> View,
        modifier = Modifier.fillMaxSize().padding(bottom = bottomChromeInset()),
        update = SettingsHook(SettingsHook.MODE_UPDATE, navController, null, null) as (View) -> Unit,
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        color = AppPalette,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = ZiroTextSecondary, fontSize = 12.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ZiroTextPrimary,
                checkedTrackColor = AppPalette,
                uncheckedThumbColor = ZiroTextSecondary,
                uncheckedTrackColor = ZiroSurfaceRaised,
            ),
        )
    }
}

@Composable
private fun QualityPicker(
    title: String,
    selected: StreamQuality,
    onSelect: (StreamQuality) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        StreamQuality.entries.forEach { q ->
            val isSelected = q == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LookUi.round(10f))
                    .clickable { onSelect(q) }
                    .then(
                        LookUi.bgd(
                            Modifier,
                            (if (isSelected) ZiroSurfaceRaised else Color.Transparent).value.toLong(),
                            null,
                            2,
                            null,
                        ),
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(q.label, color = ZiroTextPrimary, fontSize = 15.sp)
                    Text(q.detail, color = ZiroTextSecondary, fontSize = 12.sp)
                }
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "Selected",
                        tint = AppPalette,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}

/**
 * Control-panel settings host. Available for future navigation; currently
 * nothing routes to it.
 */
@Composable
private fun SpotuiControlPanelSettings(navController: NavController, onDismiss: () -> Unit) {
    AndroidView(
        factory = SettingsHook(SettingsHook.MODE_CREATE, navController, onDismiss, null) as (Context) -> View,
        modifier = Modifier.fillMaxSize(),
        update = SettingsHook(SettingsHook.MODE_UPDATE, navController, onDismiss, null) as (View) -> Unit,
    )
}

/**
 * Log-out action used by the settings host.
 *
 * Clears the saved session cookie and the cached feeds, runs [callback], then
 * navigates to the login route, popping back to it inclusively.
 */
internal fun logout(context: Context, callback: () -> Unit, nav: NavController) {
    SpotifySession.setSpDc(context, "")
    Api.HomeCache.clear()
    callback()
    nav.navigate(Routes.Login.route) {
        popUpTo(Routes.Login.route) { inclusive = true }
    }
}

/**
 * Default log-out callback used when the settings host passes none. It does
 * nothing beyond the cache and navigation work in [logout].
 */
internal fun logoutDefault() = Unit

/** Opens the Spotify browser surface (or the fallback web player view). */
internal fun openBrowser() {
    val host = SpotUiFeature.browserHost()
    if (host != null) {
        host.setManagedTabPurpose(
            if (SpotifyWebPlayer.requiresLogin) {
                ManagedTabPurpose.LOGIN
            } else {
                ManagedTabPurpose.PLAYER
            },
        )
        if (host.ensureManagedSpotifyTab()) {
            SpotUiSurfaceCoordinator.showBrowserAtSpotify()
        }
    } else if (SpotifyWebPlayer.requiresLogin) {
        SpotifyWebPlayer.showSpotifyLogin()
    } else {
        SpotifyWebPlayer.showSpotifyPlayer()
    }
}
