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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.additions.EngineCovers
import com.music.spotui.additions.EngineMark
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.playlistedit.cover.CoverEditor
import com.music.spotui.stream.Lang
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.sway
import com.music.spotui.ui.screens.PlaylistGlyphs
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.AppNotice

/** Height of the bar at the top of the editing pages, below the status bar. */
internal val EditPageBarHeight = 55.dp

/** The text colour that reads on the accent fill: black on a light accent, white on a dark one. */
internal fun onAccent(): Color = if (ZiroRed.luminance() > 0.3f) Color.Black else Color.White

/** Draws the playlist editing pages over the app while one is open. Placed once in the app shell. */
@Composable
fun PlaylistEditHost() {
    // Changes started from a page (visibility, deletion) finish even when the page closes first.
    val hostScope = rememberCoroutineScope()
    PlaylistEdit.adding?.let { AddSongsPage(it) }
    PlaylistEdit.editing?.let { PlaylistEditorPage(it, hostScope) }
    PlaylistEdit.designing?.let { StandaloneCoverEditor(it) }
    PlaylistEdit.reordering?.let { ReorderSongsPage(it) }
}

/**
 * Turns off the window animation of the dialog this is placed in, so the page's own motion is the
 * only one seen when it closes. Dialog windows otherwise play the platform's fade on removal.
 */
@Composable
internal fun QuietDialogWindow() {
    val view = LocalView.current
    LaunchedEffect(view) {
        (view.parent as? DialogWindowProvider)?.window?.setWindowAnimations(0)
    }
}

/**
 * The bar at the top of the editing pages: the raised surface colour from the top of the screen,
 * a back arrow, a centred title and an optional control at the end.
 */
@Composable
internal fun EditPageTopBar(
    title: String,
    onBack: () -> Unit,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    center: (@Composable () -> Unit)? = null,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(ZiroSurface)
            .statusBarsPadding()
            .height(EditPageBarHeight),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 4.dp)
                .size(48.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onBack)
                .semantics { contentDescription = Lang.t("Back") },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(28.dp))
        }
        // [center], when given, takes the title's place (the Edit page's undo and redo controls).
        if (center != null) {
            Box(Modifier.align(Alignment.Center)) { center() }
        } else {
            Text(
                title,
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 76.dp),
            )
        }
        if (trailing != null) {
            Box(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp)) { trailing() }
        }
    }
}

/**
 * The cover art editor opened on its own for [target], for example right after the playlist was
 * created. Save uploads the cover at once and closes the editor when the upload succeeds.
 */
@Composable
private fun StandaloneCoverEditor(target: PlaylistEdit.Target) {
    val context = LocalContext.current
    CoverEditor(
        title = target.name,
        coverUrl = target.cover,
        artwork = target.artwork,
        resume = null,
        onCancel = { PlaylistEdit.closeCoverEditor() },
        onSave = { result ->
            val problem = PlaylistEdit.save(context, target, target.name, target.description, result.jpeg)
            if (problem == null) {
                PlaylistEdit.closeCoverEditor()
                true
            } else {
                AppNotice.error(Lang.t(problem))
                false
            }
        },
    )
}

/** The small "Added by" line under a song of a shared playlist. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun AddedByLine(adder: AddedBy, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.padding(top = 3.dp)) {
        Box(
            Modifier.size(15.dp).clip(CircleShape).background(ZiroSurfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            if (adder.image.isNotBlank()) {
                GlideImage(model = adder.image, contentDescription = null, contentScale = ContentScale.Crop, requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform, modifier = Modifier.fillMaxSize())
            } else {
                Text(adder.name.take(1).uppercase(), color = ZiroTextPrimary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(
            Lang.format("Added by {}", adder.name),
            modifier = Modifier.padding(start = 5.dp),
            color = ZiroTextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ── Add to this playlist ─────────────────────────────────────────────

/** Where a song on the Add to this playlist page stands. */
internal enum class AddState { NEW, ADDED, IN_PLAYLIST }

/** A song row's shape in grey, 64 dp tall, shown while search results are read. */
@Composable
internal fun PlaceholderRow() {
    val clock = rememberStepClock()
    val color = ZiroTextSecondary
    val shade = Modifier.drawBehind { drawRect(color.copy(alpha = 0.11f + 0.09f * (clock?.sway(700, LinearEasing) ?: 0f))) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.redrawnAlone().fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(2.dp)).then(shade))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 48.dp)) {
            Box(Modifier.fillMaxWidth(0.7f).height(12.dp).clip(RoundedCornerShape(6.dp)).then(shade))
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(0.45f).height(10.dp).clip(RoundedCornerShape(5.dp)).then(shade))
        }
    }
}

@Composable
internal fun OutlinePill(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .border(1.dp, ZiroTextSecondary.copy(alpha = 0.6f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
    ) {
        Text(label, color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun Message(text: String, action: String?, onAction: (() -> Unit)?) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, color = ZiroTextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            OutlinePill(action, onAction)
        }
    }
}

/**
 * Plays [song] of the Add to this playlist page, with the [songs] listed around it as the queue. A
 * tap on the song that is playing pauses it, and a second one goes on.
 */
internal fun playCandidate(context: Context, song: AddCandidate, songs: List<AddCandidate>) {
    val state = SongPlayer.currentState() ?: return
    val index = songs.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: return
    val queue = with(PlaylistEdit) { songs.map { it.toSong() } }
    val picked = queue[index]
    if (PlaybackTransitionGuard.isCurrent(picked, state.songId.value)) {
        SongPlayer.togglePlayback()
        return
    }
    SongPlayer.registerSongs(queue)
    state.replaceQueueByUser(queue)
    state.updateSongState(picked.coverUri, picked.title, picked.singer, true, picked.id, index, picked.album)
    SongPlayer.playChosen(picked.url, context)
}

/**
 * One song on the Add to this playlist page: a 48 dp cover, the title and artists, and an add
 * mark at the end that turns into a check in the accent colour once the song is added. A tap on
 * the row plays the song; only the mark adds it.
 */
@Composable
internal fun CandidateRow(
    song: AddCandidate,
    state: AddState,
    marked: Boolean,
    player: CurrentSongState?,
    onPlay: () -> Unit,
    onAdd: () -> Unit,
) {
    val context = LocalContext.current
    val row = remember(song) { with(PlaylistEdit) { song.toSong() } }
    LaunchedEffect(row) { NativePrefetch.row(row) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 4.dp),
    ) {
        ResilientArtworkImage(url = coverOf(song), compact = true, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(2.dp)))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            BeatReactiveTrackTitle(
                text = song.title,
                songId = row.id,
                subtitle = song.id,
                isCurrent = player != null && PlaybackTransitionGuard.isCurrent(row, player.songId.value),
                isPlaying = player?.playingState?.value == true,
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
            )
            ArtistsLine(song, if (state == AddState.IN_PLAYLIST) Lang.t("In this playlist") + " · " + song.artists else song.artists, marked)
        }
        // Only songs added on this visit carry the check, and a tap on it takes them back out.
        // Songs already in the playlist keep the add mark and say so under the title, as in the
        // official app.
        AddMark(
            state == AddState.ADDED,
            Lang.format("Add {} to playlist", song.title),
            plus = 27.dp,
            check = 22.dp,
            Modifier
                .size(52.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onAdd),
        )
    }
}

/**
 * The address of the picture of [song]. An extension with a music library hands it out as a file,
 * which is read for the songs that come on screen.
 */
@Composable
internal fun coverOf(song: AddCandidate): String {
    val context = LocalContext.current
    return produceState(song.cover, song) {
        if (song.cover.isEmpty() && song.address.isNotEmpty()) value = EngineCovers.read(context, song.address)?.path.orEmpty()
    }.value
}

/** The mark that adds a song: a circled plus of the size [plus], and a [check] once it is [added]. */
@Composable
internal fun AddMark(added: Boolean, description: String, plus: Dp, check: Dp, modifier: Modifier) {
    AnimatedContent(
        targetState = added,
        transitionSpec = {
            (fadeIn(tween(110)) + scaleIn(spring(dampingRatio = 0.55f, stiffness = 700f), initialScale = 0.6f))
                .togetherWith(fadeOut(tween(80)))
        },
        contentAlignment = Alignment.Center,
        label = "add mark",
        modifier = modifier,
    ) { done ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (done) {
                Box(Modifier.size(check).clip(CircleShape).background(ZiroRed), contentAlignment = Alignment.Center) {
                    Icon(PlaylistGlyphs.Check, contentDescription = Lang.t("Added"), tint = onAccent(), modifier = Modifier.size(check * 0.68f))
                }
            } else {
                Icon(PlaylistGlyphs.PlusCircle, contentDescription = description, tint = ZiroTextSecondary, modifier = Modifier.size(plus))
            }
        }
    }
}

/**
 * The line under a song's title: the engine it is from when it is [marked], the mark of an explicit
 * song and [text], which names its artists.
 */
@Composable
internal fun ArtistsLine(song: AddCandidate, text: String, marked: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        if (marked) EngineMark(song.address, Modifier.padding(end = 5.dp))
        if (song.explicit) {
            Box(
                Modifier.padding(end = 5.dp).size(13.dp).clip(RoundedCornerShape(2.dp)).background(ZiroTextSecondary),
                contentAlignment = Alignment.Center,
            ) {
                Text("E", color = AppBackground, fontSize = 9.sp, lineHeight = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text(Lang.name(text), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ── Name & details ───────────────────────────────────────────────────
