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
package com.music.spotui.connect

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.music.spotui.cast.CastDiscovery
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.SearchOverlay
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.BeatReactivePlayingBars
import com.music.spotui.ui.components.CustomSlider
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.SheetPeek
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.scrollingText
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.ThisDevice
import com.music.spotui.update.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The sheet that lists where the music can play, opened from the device mark of the players. */
object ConnectSheet {
    internal var open by mutableStateOf(false)
        private set

    @JvmStatic
    fun show() {
        // The sheet covers the page, so the page's keyboard goes with it.
        SearchOverlay.sheetOpening()
        open = true
    }

    internal fun closed() {
        open = false
    }
}

/** How often the account's devices are read while the sheet is open. */
private const val READ_EVERY_MS = 5_000L

/** Draws the sheet opened through [ConnectSheet]. Placed once in the App shell. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSheetHost() {
    if (!ConnectSheet.open) return
    val activity = LocalContext.current.findActivity() ?: return
    val peek = remember { SheetPeek() }
    val picker = remember(activity) { ConnectPicker(activity) { peek.close(ConnectSheet::closed) } }
    Follow(picker)
    AppModalBottomSheet(
        onDismissRequest = ConnectSheet::closed,
        containerColor = ZiroSurface,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle() },
        peek = peek,
    ) {
        ConnectSheetContent(picker)
    }
}

/** Keeps [picker] current while the sheet is seen: the phone's outputs, the speakers on this Wi-Fi and the account's devices. */
@Composable
private fun Follow(picker: ConnectPicker) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current
    DisposableEffect(picker) {
        val listener = Runnable(picker::changed)
        ConnectState.init(app)
        ConnectState.refresh()
        ConnectState.listen(listener)
        onDispose {
            ConnectState.unlisten(listener)
            picker.leave()
        }
    }
    // Another device of the account began to play, or stopped.
    LaunchedEffect(picker) { RemoteFollow.activeName.collect { picker.changed() } }
    LaunchedEffect(picker, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            CastDiscovery.start(app)
            try {
                while (true) {
                    picker.show(withContext(Dispatchers.IO) { ConnectManager.getRemoteDevices() })
                    delay(READ_EVERY_MS)
                }
            } finally {
                CastDiscovery.stop()
            }
        }
    }
}

@Composable
internal fun ColumnScope.ConnectSheetContent(picker: ConnectPicker) {
    val speakers by CastDiscovery.devices.collectAsState()
    val searching by CastDiscovery.searching.collectAsState()
    val choices = picker.choices(speakers)

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 4.dp)) {
        Text(
            Lang.t("Connect"),
            color = ZiroTextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        Box(Modifier.weight(1f).padding(start = 12.dp)) {
            this@Row.AnimatedVisibility(searching || !picker.searched, enter = fadeIn(), exit = fadeOut()) {
                CircularProgressIndicator(color = ZiroTextSecondary, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            }
        }
        HeaderAction(Lang.t("Add a speaker by address"), picker::addSpeaker) {
            Icon(MenuGlyphs.Plus, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(22.dp))
        }
        HeaderAction(Lang.t("Bluetooth"), picker::openBluetooth) {
            OutputGlyph(ConnectGlyphs.BLUETOOTH, ZiroTextPrimary, Modifier.size(22.dp))
        }
    }
    CurrentOutput(picker.current())
    Column(Modifier.weight(1f, fill = false).animateContentSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 8.dp)) {
        for (choice in choices) OutputRow(choice, picker.answer?.takeIf { it.key == choice.key })
        if (choices.isEmpty() && !searching && picker.searched) {
            Text(
                Lang.t("No other devices found"),
                color = ZiroTextSecondary,
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun HeaderAction(label: String, onClick: () -> Unit, icon: @Composable () -> Unit) = Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier
        .size(48.dp)
        .clip(LookUi.round(24f))
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label },
) { icon() }

/** The output the music plays on: its name, the quality it gets, the song, and a speaker's volume. */
@Composable
private fun CurrentOutput(output: ConnectState.Output) {
    val remote = output.kind == ConnectState.REMOTE
    val state = SongPlayer.currentState()
    val title = state?.title?.value ?: ConnectState.title
    val singer = state?.singer?.value ?: ConnectState.singer
    val quality = if (remote) "" else SongPlayer.currentQuality
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(LookUi.round(12f))
            .background(ZiroSurfaceRaised)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutputGlyph(ConnectGlyphs.forDevice(output), ZiroRed, Modifier.size(28.dp))
            Column(Modifier.weight(1f).padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (output.kind == ConnectState.PHONE) ThisDevice.name() else Lang.name(output.name),
                        color = ZiroRed,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (quality.isNotBlank()) QualityChip(quality)
                }
                if (title.isNotEmpty()) {
                    val song = if (singer.isEmpty()) title else "$title • $singer"
                    val playing = state?.playingState?.value == true
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BeatReactivePlayingBars(songId = state?.songId?.value ?: 0, isPlaying = playing, color = ZiroRed)
                        Text(
                            Lang.name(song),
                            color = ZiroTextSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.redrawnAlone(room = 4.dp).scrollingText(song, if (playing) Int.MAX_VALUE else 0),
                        )
                    }
                }
            }
        }
        if (remote && SpeakerCast.active) SpeakerVolume()
    }
}

@Composable
private fun QualityChip(quality: String) = Text(
    quality,
    color = ZiroTextPrimary,
    fontSize = 11.sp,
    lineHeight = 14.sp,
    maxLines = 1,
    modifier = Modifier
        .clip(LookUi.round(4f))
        .background(ZiroTextSecondary.copy(alpha = 0.22f))
        .padding(horizontal = 6.dp, vertical = 2.dp),
)

/** The volume of the Cast speaker that is the output. */
@Composable
private fun SpeakerVolume() {
    val volume = SpeakerCast.volume.collectAsState()
    val label = Lang.t("Speaker volume")
    CustomSlider(
        valueProvider = { volume.value },
        onValueChange = SpeakerCast::setVolume,
        activeColor = ZiroRed,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp).semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(volume.value, 0f..1f)
            setProgress { SpeakerCast.setVolume(it); true }
        },
    )
}

/** One output to choose: its picture and name, the way to it at the end, and the [answer] to a tap under the name. */
@Composable
private fun OutputRow(choice: OutputChoice, answer: ConnectPicker.Answer?) {
    val state = when {
        choice.restricted -> Lang.t("Can't be controlled from here")
        choice.playing -> Lang.t("Playing now")
        else -> ""
    }
    val description = listOfNotNull(choice.name, choice.route?.let { Lang.t(it.label) }).joinToString(", ")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .combinedClickable(
                enabled = !choice.restricted && (answer == null || answer.failed),
                role = Role.Button,
                onLongClick = choice.hold,
                onClick = choice.choose,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = description
                stateDescription = state
            }
            .alpha(if (choice.restricted) 0.4f else 1f)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        OutputGlyph(choice.glyph, ZiroTextPrimary, Modifier.size(24.dp))
        Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
            Text(Lang.name(choice.name), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (answer != null) {
                Text(
                    answer.text,
                    color = if (answer.failed) FailedText else ZiroRed,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (choice.playing) {
            BeatReactivePlayingBars(songId = 0, isPlaying = true, color = ZiroTextSecondary)
        } else {
            choice.route?.let { OutputGlyph(it.glyph, ZiroTextSecondary, Modifier.size(18.dp)) }
        }
    }
}

/** The colour of the reason why an output was not connected. */
private val FailedText = Color(0xFFFF8A80)

/** One of the [ConnectGlyphs], drawn in [color]. */
@Composable
private fun OutputGlyph(glyph: Int, color: Color, modifier: Modifier) {
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    Canvas(modifier) {
        drawIntoCanvas { ConnectGlyphs.draw(it.nativeCanvas, glyph, 0f, 0f, size.minDimension, color.toArgb(), paint) }
    }
}
