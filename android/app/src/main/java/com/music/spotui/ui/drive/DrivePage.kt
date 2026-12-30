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

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.MainActivity
import com.music.spotui.drive.BackupPart
import com.music.spotui.drive.DriveBackup
import com.music.spotui.drive.DriveStore
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.svgPathNodes
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandNight
import com.music.spotui.ui.onboarding.onboardingSideBySide
import com.music.spotui.ui.onboarding.pressScale
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.window.ThisDevice
import com.music.spotui.vibes.Vibes
import kotlinx.coroutines.delay

/**
 * The page that offers to connect Google Drive: things of the app fly from the mirror ball into
 * Drive ([DriveScene]) above the title, four plain icons and the button. When the account holds
 * backups, the same page then asks with which of them the phone goes on ([Setups]). [onDone] is
 * called a moment after Drive was connected, [onLater] when the listener does not want to connect now.
 */
@Composable
internal fun DrivePage(onDone: () -> Unit, onLater: () -> Unit) {
    val context = LocalContext.current
    val link = rememberDriveLink()
    val step = link.step
    val still = remember { Vibes.reducedMotion(context) }

    LaunchedEffect(Unit) { DriveStore.markIntroShown(context) }
    LaunchedEffect(step) {
        if (step !is LinkStep.Done) return@LaunchedEffect
        delay(DONE_MS)
        if (step.restored) startAgain(context) else onDone()
    }
    BackHandler {
        when (step) {
            is LinkStep.Choose -> link.begin()
            is LinkStep.Restoring -> if (step.failed) link.begin()
            is LinkStep.Done -> Unit
            else -> onLater()
        }
    }

    var picture by remember { mutableStateOf(Rect.Zero) }
    val unit = with(LocalDensity.current) { 1.dp.toPx() }
    Box(Modifier.fillMaxSize().background(BrandNight)) {
        if (!picture.isEmpty) {
            // The picture gives way when the words need more room.
            val room by animateRectAsState(picture, tween(if (still) 0 else 420), label = "drive-picture")
            DriveScene(remember(room, unit) { stageIn(room, unit) }, still, step is LinkStep.Done, Modifier.fillMaxSize())
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val room = Modifier.onGloballyPositioned { picture = it.boundsInRoot() }
            val words: @Composable (Modifier) -> Unit = { modifier -> Words(link, still, onLater, modifier) }
            if (onboardingSideBySide(maxWidth, maxHeight)) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    Box(room.weight(0.48f).fillMaxHeight())
                    words(Modifier.weight(0.52f))
                }
            } else {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(room.weight(1f).fillMaxWidth())
                    words(Modifier.heightIn(min = WORDS_HEIGHT))
                }
            }
        }
    }
}

/** How long "Connected" is shown before the app goes on. */
private const val DONE_MS = 2_200L

/** The words keep this height in every step, so that the picture above them stays where it is. */
private val WORDS_HEIGHT = 276.dp

/** Where the picture stands in the [area] that the words leave free; [dp] is the size of a dp. */
internal fun stageIn(area: Rect, dp: Float): DriveStage {
    val unit = minOf(area.width / 390f, area.height / 490f, dp * 1.7f)
    val top = area.top + (area.height - 490f * unit) / 2f
    return DriveStage(x = area.center.x, ballY = top + 372f * unit, driveY = top + 122f * unit, unit = unit)
}

/** Starts the app anew in a new process, which reads the restored files before anything uses them. */
internal suspend fun startAgain(context: Context) {
    // Changed settings are written to storage in the background.
    delay(SETTLE_MS)
    context.startActivity(Intent.makeRestartActivityTask(ComponentName(context, MainActivity::class.java)))
    Runtime.getRuntime().exit(0)
}

private const val SETTLE_MS = 800L

@Composable
private fun Words(link: DriveLink, still: Boolean, onLater: () -> Unit, modifier: Modifier) {
    AnimatedContent(
        targetState = link.step,
        modifier = modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .widthIn(max = 440.dp)
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = { fadeIn(tween(260, delayMillis = 90)) togetherWith fadeOut(tween(120)) },
        // The steps that show the same words change in place.
        contentKey = {
            when (it) {
                is LinkStep.Offer, is LinkStep.Connecting -> 0
                is LinkStep.Choose, is LinkStep.Restoring -> 1
                is LinkStep.Done -> 2
            }
        },
        label = "drive-step",
    ) { step ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
        ) {
            when (step) {
                is LinkStep.Offer, is LinkStep.Connecting -> Offer(step, still, link::connect, onLater)
                // One place for both, so that the choice stays while it is carried out.
                is LinkStep.Choose, is LinkStep.Restoring -> Setups(step, link)
                is LinkStep.Done -> Connected()
            }
        }
    }
}

@Composable
private fun ColumnScope.Offer(step: LinkStep, still: Boolean, onConnect: () -> Unit, onLater: () -> Unit) {
    // The words arrive when the mark of Drive has closed.
    fun Modifier.arrive(after: Int) = if (still) this else riseIn(WORDS_AT + after)
    Title("Back up to Google Drive", Modifier.arrive(0))
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 18.dp).arrive(90)) {
        for ((name, icon) in KEPT) KeptIcon(icon, name)
    }
    val busy = step is LinkStep.Connecting
    WhiteButton(
        text = when {
            busy -> "Connecting…"
            (step as? LinkStep.Offer)?.failed == true -> "Try again"
            else -> "Connect"
        },
        busy = busy,
        onClick = onConnect,
        modifier = Modifier.padding(top = 26.dp).arrive(180),
    ) {
        Canvas(Modifier.size(width = 22.dp, height = 19.6.dp)) { driveMark() }
    }
    QuietButton("Not now", onLater, Modifier.arrive(260))
}

private const val WORDS_AT = 2_050

/** What is kept in Drive, by the name a screen reader says. */
private val KEPT = listOf(
    "Appearance" to DriveIcons.LOOK,
    "API keys" to DriveIcons.KEYS,
    "Playlists" to DriveIcons.LISTS,
    "Songs" to DriveIcons.SONGS,
)

@Composable
private fun KeptIcon(outline: String, name: String) {
    val icon = remember(outline) {
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .addPath(svgPathNodes(outline), fill = SolidColor(Color.White))
            .build()
    }
    Box(
        Modifier.size(50.dp).clip(RoundedCornerShape(15.dp)).background(Color.White.copy(alpha = 0.09f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = Lang.t(name), tint = Color.White.copy(alpha = 0.92f), modifier = Modifier.size(24.dp))
    }
}

/**
 * Asks how the phone goes on: with what it has, or with a backup in Drive and which parts of it.
 * What fits this phone is chosen already.
 */
@Composable
private fun ColumnScope.Setups(step: LinkStep, link: DriveLink) {
    val context = LocalContext.current
    val restoring = step as? LinkStep.Restoring
    val choice = restoring?.choice ?: step as LinkStep.Choose
    val failed = restoring?.failed == true
    val busy = restoring != null && !failed
    var chosen by remember(choice) { mutableStateOf(choice.suggested) }
    var wanted by remember(chosen) { mutableStateOf(chosen?.parts.orEmpty()) }
    val taken = chosen?.takeIf { wanted.isNotEmpty() }
    Title("Choose your setup")
    Column(
        Modifier
            .padding(top = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.08f)),
    ) {
        SetupRow(DriveBackup.phoneName(context), ThisDevice.name(), chosen == null, !busy) { chosen = null }
        val shownBackups = if (choice.suggested == null || choice.backups.take(MOST_BACKUPS).any { it === choice.suggested }) {
            choice.backups.take(MOST_BACKUPS)
        } else {
            choice.backups.take(MOST_BACKUPS - 1) + choice.suggested
        }
        for (backup in shownBackups) {
            SetupRow(backup.name, backupDate(backup.savedAt), chosen === backup, !busy) { chosen = backup }
        }
    }
    chosen?.let { backup ->
        PartChips(backup.parts, wanted, !busy, Modifier.padding(top = 14.dp)) { part ->
            wanted = if (part in wanted) wanted - part else wanted + part
        }
    }
    WhiteButton(
        text = when {
            busy -> "Restoring…"
            failed -> "Try again"
            taken == null -> "Continue"
            else -> "Restore"
        },
        busy = busy,
        onClick = { if (taken == null) link.begin() else link.restore(choice, taken, wanted) },
        modifier = Modifier.padding(top = 18.dp, bottom = 12.dp),
    )
}

private const val MOST_BACKUPS = 4

@Composable
private fun SetupRow(name: String, detail: String, chosen: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { selected = chosen }
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        LineIcon("device", if (chosen) Color.White else BrandMuted, 22.dp)
        Text(
            Lang.name(name),
            color = if (chosen) Color.White else BrandMuted,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text(Lang.name(detail), color = BrandMuted, fontSize = 14.sp, maxLines = 1)
        Box(Modifier.padding(start = 10.dp).size(18.dp)) { if (chosen) LineIcon("check", Color.White, 18.dp) }
    }
}

/** The [parts] of a backup to take or to leave. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartChips(parts: Set<BackupPart>, wanted: Set<BackupPart>, enabled: Boolean, modifier: Modifier, onToggle: (BackupPart) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        for (part in parts) {
            val taken = part in wanted
            val ink = if (taken) Color.White else BrandMuted.copy(alpha = 0.6f)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (taken) 0.17f else 0f))
                    .border(1.dp, Color.White.copy(alpha = if (taken) 0f else 0.16f), CircleShape)
                    .toggleable(taken, enabled, Role.Checkbox) { onToggle(part) }
                    .padding(start = 11.dp, end = 14.dp),
            ) {
                LineIcon(part.icon, ink, 17.dp)
                Text(
                    Lang.t(part.title),
                    color = ink,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.Connected() {
    val state by DriveStore.state(LocalContext.current).collectAsState()
    Title("Connected")
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 18.dp, bottom = 110.dp)) {
        AccountPicture(state, 32.dp)
        Text(
            Lang.name(state.email),
            color = BrandMuted,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = Color.White,
        fontSize = 26.sp,
        lineHeight = 31.sp,
        fontWeight = FontWeight.ExtraBold,
        textAlign = TextAlign.Center,
        maxLines = 2,
        modifier = modifier,
    )
}

@Composable
private fun WhiteButton(
    text: String,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(28.dp))
            .background(Color.White)
            .clickable(interaction, indication = null, enabled = !busy, role = Role.Button, onClick = onClick),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.padding(end = 10.dp).size(20.dp), color = BrandNight, strokeWidth = 2.5.dp)
        } else if (leading != null) {
            Box(Modifier.padding(end = 10.dp)) { leading() }
        }
        Text(text, color = BrandNight, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .padding(top = 4.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp),
    ) {
        Text(text, color = BrandMuted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
