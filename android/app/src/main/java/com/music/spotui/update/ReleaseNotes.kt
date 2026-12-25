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
package com.music.spotui.update

import android.app.Activity
import android.app.Dialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.dj.DjScreens
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** One subject of the release notes: a mark, a heading and what is new, a few words for each. */
internal class NotesPart(val icon: ImageVector, val title: String, vararg val points: String)

/** What the release brings, shown once after the update by [com.music.spotui.stream.WhatsNew]. */
internal object ReleaseNotes {
    val new: List<NotesPart> by lazy {
        listOf(
            NotesPart(
                MenuGlyphs.Battery, "Lighter",
                "Cooler and smaller while music plays",
                "13 MB instead of 28 MB to download",
                "Lyrics on screen use about a third of the power",
                "Albums open in half the time",
                "Data saver uses about half the data",
                "Runs on Android 8 and later",
            ),
            NotesPart(
                DriveMenuGlyph, Lang.name("Google Drive"),
                "Backs up playlists, history and settings",
                "Everything back on a new phone",
                "Songs from slow sources play from your Drive",
            ),
            NotesPart(
                MenuGlyphs.Download, "Downloads",
                "Source, quality and progress of every song",
                "Several at once, and a search",
                "Save to an SD card or any folder",
            ),
            NotesPart(
                MenuGlyphs.Lines, "Playlists",
                "Folders in Your Library",
                "Songs from extensions and your phone in any playlist",
                "Recommended songs at the end",
                "More like this, in the menu of every song",
            ),
            NotesPart(
                MenuGlyphs.Album, "Now Playing",
                "The queue opens as a sheet",
                "Lyrics in your language",
                "New lights, flowers and snow along the top",
                "6,033 headphone profiles",
            ),
            NotesPart(
                MenuGlyphs.Microphone, "Podcasts",
                "Show and episode pages, chapters and downloads",
                "Episodes go on where you stopped",
            ),
            NotesPart(
                MenuGlyphs.Tablet, "Tablets and foldables",
                "Now Playing beside your music",
            ),
            NotesPart(
                MenuGlyphs.Moon, "Bedtime",
                "Google Drive and Spotify Catchup work while you sleep",
            ),
            NotesPart(
                MenuGlyphs.Watch, "Watch",
                "A tenth of the power on its player page",
                "Plays on when the phone app is closed",
            ),
            NotesPart(
                MenuGlyphs.Globe, "21 languages",
                "Read through and corrected",
            ),
        )
    }

    /** Shown folded, for those who want to read on. */
    val more: List<NotesPart> by lazy {
        listOf(
            NotesPart(
                MenuGlyphs.Checked, "Fixed",
                "Songs that skipped again and again",
                "Local songs that played something else",
                "Pause, shuffle and repeat that got out of step",
                "Music that came back during a call",
                "Saved accounts that were lost",
                "The missing queue button",
                "\"Back online\" each time you opened the app",
                "Songs you skipped in your Spotify history",
            ),
            NotesPart(
                MenuGlyphs.Info, "In case you missed 2.2",
                "The new playlist page",
                "Quality in one word on Now Playing",
                "Cached songs in Your Library",
                "New releases on Home, where you want them",
            ),
        )
    }
}

/** Opens the notes of [version] over [activity]; [onClosed] runs once the listener closes them. */
internal fun openReleaseNotes(activity: Activity, version: String, onClosed: Runnable): Dialog =
    DjScreens.open(activity, onClosed::run) { close -> ReleaseNotesPage(version, close) }

@Composable
internal fun ReleaseNotesPage(version: String, close: () -> Unit) {
    Column(Modifier.fillMaxSize().background(ZiroBackground).systemBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
        ) {
            Text(Lang.name("Spotishit $version"), color = ZiroRed, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(
                "What's new", Modifier.padding(top = 6.dp, bottom = 4.dp).semantics { heading() },
                color = ZiroTextPrimary, fontSize = 32.sp, fontWeight = FontWeight.Black,
            )
            ReleaseNotes.new.forEach { Part(it) }
            ReleaseNotes.more.forEach { FoldedPart(it) }
        }
        Box(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp).clip(CircleShape).background(ZiroRed)
                .clickable(role = Role.Button, onClick = close).heightIn(min = 52.dp),
            Alignment.Center,
        ) {
            Text("Continue", color = onAccent(), fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Part(part: NotesPart) {
    Column(Modifier.padding(top = 26.dp)) {
        Heading(part)
        Points(part)
    }
}

@Composable
private fun FoldedPart(part: NotesPart) {
    var open by rememberSaveable(part.title) { mutableStateOf(false) }
    Column(Modifier.padding(top = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { open = !open }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Heading(part, Modifier.weight(1f))
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(24.dp).rotate(if (open) 180f else 0f), ZiroTextSecondary)
        }
        AnimatedVisibility(open) { Points(part) }
    }
}

@Composable
private fun Heading(part: NotesPart, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(part.icon, null, Modifier.size(24.dp), ZiroRed)
        Text(
            part.title, Modifier.padding(start = 16.dp).semantics { heading() },
            color = ZiroTextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold,
        )
    }
}

/** The points stand below the heading, in line with its words. */
@Composable
private fun Points(part: NotesPart) {
    Column(Modifier.padding(start = 40.dp)) {
        for (point in part.points) Text(point, Modifier.padding(top = 8.dp), color = ZiroTextSecondary, fontSize = 15.sp, lineHeight = 20.sp)
    }
}
