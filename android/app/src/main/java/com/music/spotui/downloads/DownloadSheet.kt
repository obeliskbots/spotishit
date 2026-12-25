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
package com.music.spotui.downloads

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.drive.DriveDownloads
import com.music.spotui.play.SearchOverlay
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.DownloadBatch
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SheetKeyboardInset
import com.music.spotui.ui.components.SheetPeek
import com.music.spotui.ui.components.rememberSecondTap
import com.music.spotui.ui.drive.driveGlyph
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The list whose sheet is open, or null. */
private var shownBatch by mutableStateOf<DownloadBatch?>(null)

/**
 * Opens the download sheet for [batch]: every song of the list with what is done for it at the moment, or
 * which source saved it. A tap on a song lets the listener choose its source. The App shell draws the sheet
 * ([DownloadSheetHost]) over the page and the bottom bar. Hiding it does not stop the batch.
 */
internal fun showDownloadSheet(batch: DownloadBatch) {
    SearchOverlay.sheetOpening()
    shownBatch = batch
}

/**
 * Draws the sheet opened through [showDownloadSheet]. Placed once in the App shell, so the sheet and the
 * one with the sources of a song need no windows of their own, each with a full set of window buffers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheetHost() {
    val batch = shownBatch ?: return
    val close = { shownBatch = null }
    val peek = remember { SheetPeek() }
    AppModalBottomSheet(
        onDismissRequest = close,
        containerColor = ZiroSurface,
        shape = MenuSheetShape,
        scrimColor = Color.Black.copy(alpha = 0.55f),
        // The handle belongs to the header of the sheet.
        dragHandle = null,
        peek = peek,
    ) {
        // For the search in the sheet.
        SheetKeyboardInset()
        SheetBody(batch, onClose = { peek.close(close) }, Modifier.behindNavigationBar())
    }
}

/**
 * Lets the sheet's list go on behind the navigation bar, above which a sheet keeps its content. The list
 * itself keeps its last row clear of the bar.
 */
@Composable
private fun Modifier.behindNavigationBar(): Modifier {
    val bar = WindowInsets.navigationBars
    return layout { measurable, constraints ->
        val below = bar.getBottom(this)
        val placeable = measurable.measure(constraints.copy(maxHeight = constraints.maxHeight + below))
        layout(placeable.width, (placeable.height - below).coerceAtLeast(0)) { placeable.place(0, 0) }
    }
}

/** The sheet itself: the header and the songs. [startSearch] opens it with a search. */
@Composable
internal fun SheetBody(batch: DownloadBatch, onClose: () -> Unit, modifier: Modifier = Modifier, startSearch: String? = null) {
    val totals by remember(batch) { derivedStateOf { batch.totals() } }
    val revision = batch.place.revision.value
    val sources by produceState(emptyMap<String, DownloadSources.Source>(), revision) {
        value = withContext(Dispatchers.IO) { batch.place.sources(batch.app) }
    }
    var search by remember(batch) { mutableStateOf(startSearch) }
    // A filter with few songs leaves the sheet as tall as it was, so the filters stay under the finger.
    var tallest by remember(batch) { mutableIntStateOf(0) }
    Column(
        modifier
            .fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * SHEET_SHARE).dp)
            .heightIn(min = with(LocalDensity.current) { tallest.toDp() })
            .onSizeChanged { if (search == null) tallest = maxOf(tallest, it.height) }
            .clip(MenuSheetShape)
            .background(ZiroSurface),
    ) {
        SheetHeader(batch, totals, onClose)
        // The sheet keeps its height while the search has fewer songs to show.
        SongList(batch, totals, sources, search, { search = it }, Modifier.weight(1f, fill = search != null))
    }
}

/** The part of the window's height that the sheet takes at most. */
private const val SHEET_SHARE = 0.9f

/** The cover and the name of the list, what is done with it, and the two controls for all its songs. */
@Composable
private fun SheetHeader(batch: DownloadBatch, totals: DownloadTotals, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        MenuSheetHandle(below = 14.dp)
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ResilientArtworkImage(
                modifier = Modifier.size(60.dp).clip(RoundedCornerShape(4.dp)).background(ZiroSurfaceRaised),
                url = batch.cover,
                compact = true,
            )
            Column(Modifier.weight(1f).padding(start = 14.dp, end = 4.dp)) {
                DownloadText(
                    batch.title.ifBlank { Lang.t("Download") }, 18.sp,
                    color = ZiroTextPrimary, weight = FontWeight.Bold, maxLines = 2,
                )
                StatusLine(batch, totals, Modifier.padding(top = 3.dp))
            }
            if (batch.removing || (!batch.active && batch.scanned && totals.saved > 0)) RemoveButton(batch)
            MainButton(batch, MainAction.of(batch, totals), onClose)
        }
    }
}

/** What is done with the list now. When every song on its way waits for one source, that source and the time until it is asked again. */
@Composable
private fun StatusLine(batch: DownloadBatch, totals: DownloadTotals, modifier: Modifier) {
    val color = if (batch.finished && batch.started && totals.failed > 0) DownloadColors.Danger else ZiroTextSecondary
    val resting = totals.resting?.takeIf { batch.active && !batch.stopping }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        DownloadText(statusOf(batch, totals), 14.sp, color = color)
        if (resting != null) WaitingFor(resting, 14.sp, Modifier.padding(start = 10.dp))
    }
}

/** The state of the whole list in a few words. */
private fun statusOf(batch: DownloadBatch, totals: DownloadTotals): String {
    val saved = Lang.format("{} of {}", totals.saved, totals.total)
    return when {
        batch.stopping -> Lang.t("Stopping…")
        batch.removing -> Lang.t("Removing…")
        batch.upgradeItems.isNotEmpty() -> copiesStatusOf(batch)
        batch.scanFailed -> Lang.t("Couldn't check")
        !batch.scanned -> Lang.t("Checking…")
        batch.active -> saved
        totals.saved == totals.total -> Lang.t("All saved")
        totals.stopped > 0 -> Lang.t("Stopped") + " · " + saved
        totals.notSaved > 0 -> if (batch.place == DriveDownloads) saved else Lang.format("{} to download", totals.notSaved)
        else -> Lang.format("{} failed", totals.failed)
    }
}

/** The state of the search for lossless copies of saved songs. */
private fun copiesStatusOf(batch: DownloadBatch): String {
    val songs = batch.upgradeItems
    // The first song whose lossless source asked to sign in again names that source.
    val signIn = songs.firstNotNullOfOrNull { item -> item.note?.substringBefore(" · ")?.takeIf { it.endsWith("sign in again") } }
    return when {
        batch.active -> Lang.t("Lossless copies") + " · " + Lang.format("{} of {}", songs.count { !it.upgrading }, songs.size)
        batch.upgradedCount > 0 -> Lang.format("{} now lossless", batch.upgradedCount)
        signIn != null -> Lang.t(signIn)
        else -> Lang.t("No lossless copies")
    }
}

/** What the round button of the sheet does. */
private enum class MainAction(val label: String) {
    BUSY("Checking…"),
    CHECK_AGAIN("Try again"),
    DOWNLOAD("Download"),
    STOP("Stop"),
    RESUME("Resume"),
    RETRY("Retry"),
    DONE("Done");

    fun run(batch: DownloadBatch, close: () -> Unit) {
        when (this) {
            BUSY -> Unit
            CHECK_AGAIN -> batch.scan()
            DOWNLOAD -> batch.start()
            STOP -> batch.stop()
            RESUME -> batch.resume(false)
            RETRY -> batch.resume(true)
            DONE -> {
                batch.applyKeep()
                close()
            }
        }
    }

    companion object {
        fun of(batch: DownloadBatch, totals: DownloadTotals): MainAction = when {
            batch.scanFailed -> CHECK_AGAIN
            !batch.scanned || batch.removing || batch.stopping -> BUSY
            batch.active -> STOP
            totals.notSaved > 0 -> if (batch.started) RESUME else DOWNLOAD
            totals.failed > 0 -> RETRY
            else -> DONE
        }
    }
}

/** The round accent button of the sheet. While songs are on their way it is a ring that fills around a stop mark. */
@Composable
private fun MainButton(batch: DownloadBatch, action: MainAction, onClose: () -> Unit) {
    // Read here once: only the ring follows the progress.
    val parts = remember(batch) { derivedStateOf { batch.parts() } }.value
    val filled = action != MainAction.STOP && action != MainAction.BUSY
    val fill by animateColorAsState(if (filled) ZiroRed else ZiroRed.copy(alpha = 0f), tween(180), label = "download button")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(enabled = action != MainAction.BUSY, role = Role.Button) { action.run(batch, onClose) }
            .semantics { contentDescription = Lang.t(action.label) },
    ) {
        AnimatedContent(
            targetState = action,
            transitionSpec = {
                (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.7f)).togetherWith(fadeOut(tween(120)) + scaleOut(tween(120)))
            },
            contentAlignment = Alignment.Center,
            label = "download action",
        ) { shown ->
            val ink = onAccent()
            when (shown) {
                MainAction.BUSY -> CircularProgressIndicator(Modifier.size(30.dp), color = ZiroRed, strokeWidth = 3.dp)
                MainAction.STOP -> StopRing(batch.share(parts))
                MainAction.DOWNLOAD, MainAction.RESUME ->
                    if (batch.place == DriveDownloads) Canvas(Modifier.size(28.dp)) { driveGlyph(center, size.width, ink, 2.2.dp.toPx()) }
                    else DownArrow(ink)
                MainAction.CHECK_AGAIN, MainAction.RETRY -> Icon(Icons.Filled.Refresh, contentDescription = null, Modifier.size(28.dp), ink)
                MainAction.DONE -> Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(30.dp), ink)
            }
        }
    }
}

/** An arrow down, in the weight of the play mark of a playlist. */
@Composable
private fun DownArrow(color: Color) = Canvas(Modifier.size(24.dp)) {
    val line = 2.8.dp.toPx()
    val tip = Offset(center.x, size.height * 0.88f)
    val wing = size.width * 0.3f
    drawLine(color, Offset(center.x, size.height * 0.12f), tip, line, StrokeCap.Round)
    drawLine(color, Offset(center.x - wing, tip.y - wing), tip, line, StrokeCap.Round)
    drawLine(color, Offset(center.x + wing, tip.y - wing), tip, line, StrokeCap.Round)
}

/** A ring that is filled up to [share] around a stop mark. */
@Composable
private fun StopRing(share: Float) {
    val shown = animateFloatAsState(share.coerceIn(0f, 1f), tween(320), label = "download share")
    val accent = ZiroRed
    val mark = ZiroTextPrimary
    Canvas(Modifier.size(48.dp)) {
        val line = 4.dp.toPx()
        val ring = Size(size.width - line, size.height - line)
        val corner = Offset(line / 2f, line / 2f)
        drawArc(accent.copy(alpha = 0.22f), 0f, 360f, false, corner, ring, style = Stroke(line))
        drawArc(accent, -90f, 360f * shown.value, false, corner, ring, style = Stroke(line, cap = StrokeCap.Round))
        val side = 14.dp.toPx()
        drawRoundRect(mark, center - Offset(side / 2f, side / 2f), Size(side, side), CornerRadius(2.dp.toPx()))
    }
}

/**
 * Removes the saved songs of the list. The first tap turns the bin red and shows how many songs go,
 * and a second one within a few seconds removes them.
 */
@Composable
private fun RemoveButton(batch: DownloadBatch) {
    val context = LocalContext.current
    val taps = rememberSecondTap()
    val sure = taps.asked
    val label = when {
        sure -> "Tap again to remove"
        batch.place == DriveDownloads -> "Remove from Drive"
        else -> "Remove downloads"
    }
    val fill by animateColorAsState(if (sure) DownloadColors.Danger else DownloadColors.Danger.copy(alpha = 0f), tween(150), label = "remove fill")
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(end = 8.dp)
            .height(40.dp)
            .widthIn(min = 40.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(enabled = !batch.removing, role = Role.Button) { taps.tap { batch.removeSaved(context) } }
            .semantics { contentDescription = Lang.t(label) }
            .animateContentSize(tween(150))
            .padding(horizontal = if (sure) 12.dp else 8.dp),
    ) {
        Icon(MenuGlyphs.Trash, contentDescription = null, Modifier.size(24.dp), if (sure) Color.White else ZiroTextSecondary)
        if (sure) DownloadText(batch.savedCount.toString(), 15.sp, Modifier.padding(start = 6.dp), Color.White, FontWeight.Bold)
    }
}
