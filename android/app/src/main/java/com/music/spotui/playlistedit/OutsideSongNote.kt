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

package com.music.spotui.playlistedit

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.additions.EngineMark
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveStore
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.drive.DriveActivity
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.screens.SpotuiCircularLogo
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * The note about songs that are not on Spotify: they are part of a playlist in Spotishit, but not
 * in Spotify's own apps. It is shown once, with the first such song that is added on this phone.
 */
internal object OutsideSongNote {
    /** Whether the note has to be shown when [song] is added. */
    fun due(context: Context, song: AddCandidate): Boolean = song.address.isNotEmpty() && !prefs(context).getBoolean(SHOWN, false)

    fun setShown(context: Context) = prefs(context).edit().putBoolean(SHOWN, true).apply()

    private fun prefs(context: Context) = context.getSharedPreferences("spotishit_outside_song_note", Context.MODE_PRIVATE)

    private const val SHOWN = "shown"
}

/** The note for [song], which was just added. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OutsideSongSheet(song: AddCandidate, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val drive by DriveStore.state(context).collectAsState()
    val connected = drive.connected.takeIf { remember { Drive.available(context) } }
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle() },
    ) { OutsideSongBody(song, connected, onDrive = { DriveActivity.open(context) }, onDismiss) }
}

/** What the note says. [connected] tells whether Google Drive is, or is null on a phone without it. */
@Composable
internal fun OutsideSongBody(song: AddCandidate, connected: Boolean?, onDrive: () -> Unit, onDone: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 14.dp),
    ) {
        PlacesOf(song)
        Text(
            Lang.t("Only in Spotishit"),
            color = ZiroTextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp),
        )
        if (connected != null) DriveRow(connected, onDrive)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .clip(RoundedCornerShape(25.dp))
                .background(ZiroRed)
                .clickable(role = Role.Button, onClick = onDone),
        ) { Text(Lang.t("Got it"), color = onAccent(), fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
    }
}

/** The cover of [song] with the mark of its engine, and the two apps with a check and a cross. The text below says it in words. */
@Composable
private fun PlacesOf(song: AddCandidate) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.clearAndSetSemantics {},
    ) {
        Box {
            ResilientArtworkImage(url = coverOf(song), compact = true, modifier = Modifier.size(72.dp).clip(RoundedCornerShape(6.dp)))
            Badge(ZiroSurface) { EngineMark(song.address, size = 16.dp) }
        }
        LineIcon("chevron", ZiroTextSecondary, 22.dp)
        Box {
            SpotuiCircularLogo(56.dp)
            Badge(ZiroRed) { LineIcon("check", onAccent(), 14.dp) }
        }
        Box {
            Icon(painterResource(R.drawable.ic_spotify_mark), contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(56.dp).alpha(0.6f))
            Badge(ZiroSurface) { LineIcon("close", ZiroTextPrimary, 14.dp) }
        }
    }
}

/** A small round mark over the lower corner of a picture, set off from it by a ring in the colour of the sheet. */
@Composable
private fun BoxScope.Badge(fill: Color, mark: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .offset(x = 7.dp, y = 7.dp)
            .size(28.dp)
            .clip(CircleShape)
            .background(ZiroSurface)
            .padding(3.dp)
            .clip(CircleShape)
            .background(fill),
    ) { mark() }
}

/** Says that Google Drive keeps such songs: with a check once it is connected, and before that with a tap that opens its page. */
@Composable
private fun DriveRow(connected: Boolean, onOpen: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (connected) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen))
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp),
    ) {
        Icon(DriveMenuGlyph, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
        Text(Lang.t("Works best with Drive"), color = ZiroTextPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
        if (connected) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(ZiroRed), contentAlignment = Alignment.Center) { LineIcon("check", onAccent(), 15.dp) }
        } else {
            LineIcon("chevron", ZiroTextSecondary, 18.dp)
        }
    }
}
