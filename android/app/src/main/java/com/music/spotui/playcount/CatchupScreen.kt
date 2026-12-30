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

package com.music.spotui.playcount

import android.text.format.DateUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.BuildConfig
import com.music.spotui.stream.AppAlert
import com.music.spotui.stream.Lang
import com.music.spotui.ui.bedtime.bedtimeOption
import com.music.spotui.ui.components.CatchupPink
import com.music.spotui.ui.components.CatchupViolet
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.PageMenu
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SettingsDivider
import com.music.spotui.ui.components.SettingsFooter
import com.music.spotui.ui.components.SettingsGroup
import com.music.spotui.ui.components.SettingsHeader
import com.music.spotui.ui.components.SettingsLook
import com.music.spotui.ui.components.SettingsPressRow
import com.music.spotui.ui.components.SettingsRow
import com.music.spotui.ui.components.SettingsSwitchRow
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.window.pagePadding
import java.util.Locale

/**
 * The Spotify Catchup page, laid out like a Settings page: what Catchup holds or sends now with
 * its actions, the plays waiting, the last few sent (all of them on request), and its settings.
 * Lists are lazy and covers load at their small shown size, so a long backlog stays light.
 */
@Composable
fun CatchupScreen(onBack: () -> Unit, onBedtime: () -> Unit) {
    val context = LocalContext.current
    val state by SpotifyCatchup.state.collectAsState()
    LaunchedEffect(Unit) { SpotifyCatchup.refresh() }
    var showAllSent by remember { mutableStateOf(false) }
    var leaveOutAds by remember { mutableStateOf(PlayCountSettings.leaveOutAds(context)) }
    val countingOn = remember(state) { PlayCountSettings.enabled(context) }

    Box(Modifier.fillMaxSize().background(SettingsLook.Background)) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding()) {
            item(key = "top", contentType = "top") {
                Column(Modifier.statusBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button, onClick = onBack),
                        ) {
                            LineIcon("back", SettingsLook.Text, 24.dp, Modifier.semantics { contentDescription = Lang.t("Back") })
                        }
                        Spacer(Modifier.weight(1f))
                        if (!BuildConfig.IS_TV || state.pending.isNotEmpty()) PageMenu("Spotify Catchup", mark = { LineIcon("spark", SettingsLook.Text, 24.dp) }) {
                            buildList {
                                if (!BuildConfig.IS_TV) add(bedtimeOption(onBedtime))
                                if (state.pending.isNotEmpty()) add(
                                    MenuOption(MenuGlyphs.Trash, Lang.t("Remove waiting plays")) {
                                        AppAlert.confirm(context, "Remove waiting plays?", "", "Remove") { SpotifyCatchup.removeAll() }
                                    },
                                )
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 14.dp),
                    ) {
                        Text(
                            "Spotify Catchup",
                            color = SettingsLook.Text,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            item(key = "status", contentType = "status") { StatusGroup(state, countingOn) }

            if (state.otherAccount > 0) {
                item(key = "other", contentType = "other") {
                    SettingsHeader("Another sign-in")
                    SettingsGroup {
                        SettingsRow(
                            title = Lang.view(SpotifyCatchup.plays(state.otherAccount) + " from another sign-in"),
                            onClick = null,
                            icon = "people",
                        )
                        SettingsDivider()
                        SettingsRow(
                            title = "Send with this account",
                            onClick = { SpotifyCatchup.adoptOtherSignIn() },
                            icon = "account",
                            iconTint = SettingsLook.Accent,
                            titleColor = SettingsLook.Accent,
                            chevron = false,
                        )
                    }
                    SettingsFooter("Only if it is the same Spotify account.")
                }
            }

            if (state.pending.isNotEmpty()) {
                item(key = "pending-header", contentType = "header") { SettingsHeader("Waiting") }
                groupItems(state.pending, key = { "p:" + it.id }) { entry ->
                    val sending = state.running?.entryId == entry.id
                    PlayRow(
                        cover = entry.cover,
                        title = entry.title.ifBlank { "Song" },
                        detail = listOf(Lang.name(entry.artist), duration(entry.listenedMs)).filter { it.isNotBlank() }.joinToString(" · "),
                    ) {
                        if (sending) {
                            LineIcon("upload", SettingsLook.Accent, 20.dp, Modifier.padding(end = 8.dp))
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { SpotifyCatchup.remove(entry.id) },
                            ) {
                                LineIcon("close", SettingsLook.Faint, 18.dp)
                            }
                        }
                    }
                }
            }

            if (state.recent.isNotEmpty()) {
                val more = state.recent.size > SENT_PREVIEW
                val shown = if (showAllSent || !more) state.recent else state.recent.take(SENT_PREVIEW)
                item(key = "recent-header", contentType = "header") { SettingsHeader("Recently sent") }
                groupItems(
                    shown,
                    key = { "r:" + it.id + ":" + it.doneAt },
                    footer = if (more) {
                        {
                            SettingsRow(
                                title = if (showAllSent) "Show fewer" else Lang.format("Show all {}", state.recent.size),
                                onClick = { showAllSent = !showAllSent },
                                icon = "history",
                                iconTint = SettingsLook.Muted,
                                titleColor = SettingsLook.Muted,
                                chevron = false,
                            )
                        }
                    } else {
                        null
                    },
                ) { done ->
                    val detail = when (done.outcome) {
                        SpotifyCatchup.UNAVAILABLE -> "Couldn't be played"
                        else -> if (System.currentTimeMillis() - done.doneAt < 60_000L) "Just now" else DateUtils.getRelativeTimeSpanString(
                            done.doneAt,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS,
                            DateUtils.FORMAT_ABBREV_RELATIVE,
                        ).toString()
                    }
                    PlayRow(
                        cover = done.cover,
                        title = done.title.ifBlank { "Song" },
                        detail = listOf(Lang.name(done.artist), detail).filter { it.isNotBlank() }.joinToString(" · "),
                    ) {
                        when (done.outcome) {
                            SpotifyCatchup.UNAVAILABLE -> LineIcon("close", SettingsLook.Danger, 18.dp, Modifier.padding(end = 9.dp))
                            SpotifyCatchup.PARTIAL -> LineIcon("check", SettingsLook.Muted, 18.dp, Modifier.padding(end = 9.dp))
                            else -> LineIcon("check", SettingsLook.Accent, 18.dp, Modifier.padding(end = 9.dp))
                        }
                    }
                }
            }

            item(key = "settings", contentType = "settings") {
                SettingsHeader("Settings")
                SettingsGroup {
                    SettingsSwitchRow(
                        title = "Spotify Catchup",
                        checked = state.enabled,
                        onChange = { SpotifyCatchup.setEnabled(context, it) },
                        icon = "spark",
                    )
                    SettingsDivider()
                    SettingsSwitchRow(
                        title = "Use mobile data",
                        checked = state.mobileData,
                        onChange = { SpotifyCatchup.setMobileData(context, it) },
                        icon = "cell",
                    )
                    SettingsDivider()
                    // The same setting as Count plays on Spotify's: Catchup sends its plays
                    // through that page.
                    SettingsSwitchRow(
                        title = "Leave out advertisements",
                        checked = leaveOutAds,
                        onChange = {
                            leaveOutAds = it
                            PlayCountSettings.setLeaveOutAds(context, it)
                        },
                        icon = "block",
                    )
                }
                SettingsFooter("Sent for as long as you listened. Never twice.")
                Spacer(Modifier.height(bottomChromeInset(28.dp)))
            }
        }
        // The page scrolls under the status bar; this band keeps the clock and icons readable.
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .background(SettingsLook.Background.copy(alpha = 0.94f)),
        )
    }
}

/** The lead group: what Catchup holds or sends now, in one row, and its main actions. */
@Composable
private fun StatusGroup(state: SpotifyCatchup.Snapshot, countingOn: Boolean) {
    val context = LocalContext.current
    val running = state.running
    val headline = when {
        running != null -> if (running.title.isBlank()) Lang.t("Song") else Lang.name(running.title)
        !state.enabled -> Lang.t("Catchup is off")
        state.pending.isNotEmpty() -> Lang.view(SpotifyCatchup.plays(state.pending.size) + " to send")
        state.sentCount > 0 -> Lang.t("All caught up")
        else -> Lang.t("Nothing to send")
    }
    val status = when {
        !countingOn -> Lang.t("Count plays on Spotify is off")
        else -> Lang.view(state.status)
    }
    val detail = when {
        running != null -> Lang.format("Sending {} of {} · {} / {}", running.number, running.total, clock(running.heardMs), clock(running.targetMs))
        !state.enabled -> Lang.t("Plays you miss offline are not kept")
        state.pending.isNotEmpty() -> listOf(duration(state.pendingMs), status).filter { it.isNotEmpty() }.joinToString(" · ")
        state.savingNow -> Lang.t("Keeping this song for later")
        state.sentCount > 0 -> Lang.view(SpotifyCatchup.plays(state.sentCount) + " · " + duration(state.sentMs) + " sent")
        else -> Lang.t("Plays Spotify misses show up here")
    }

    // With nothing to send or being sent, the group leads with a centred emblem; otherwise one
    // row shows the song or the backlog next to a small emblem.
    val idle = running == null && state.pending.isEmpty() && !state.savingNow
    SettingsGroup {
        if (idle) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 26.dp, bottom = 22.dp),
            ) {
                CatchupEmblem(
                    icon = when {
                        !state.enabled -> "pause"
                        state.sentCount > 0 -> "check"
                        else -> "spark"
                    },
                    size = 76.dp,
                    lit = state.enabled,
                    glow = true,
                )
                Text(
                    headline,
                    color = SettingsLook.Text,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 16.dp),
                )
                Text(
                    detail,
                    color = SettingsLook.Muted,
                    fontSize = 13.5.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        } else {
            SettingsPressRow(onClick = null) {
                if (running != null && running.cover.isNotBlank()) {
                    ResilientArtworkImage(
                        url = running.cover,
                        modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)),
                        highRes = false,
                        compact = true,
                    )
                } else {
                    CatchupEmblem(icon = if (state.savingNow) "clock" else "upload", size = 52.dp, lit = true, glow = false)
                }
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(headline, color = SettingsLook.Text, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(detail, color = SettingsLook.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
        if (running != null) {
            val fraction = if (running.targetMs > 0) (running.heardMs.toFloat() / running.targetMs).coerceIn(0f, 1f) else 0f
            Box(
                Modifier
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                    .fillMaxWidth()
                    .height(4.dp)
                    .drawBehind {
                        val radius = CornerRadius(size.height / 2f)
                        drawRoundRect(SettingsLook.Line, cornerRadius = radius)
                        drawRoundRect(SettingsLook.Accent, size = size.copy(width = size.width * fraction), cornerRadius = radius)
                    },
            )
        }
        when {
            !state.enabled -> {
                SettingsDivider()
                ActionRow("Turn on", "spark") { SpotifyCatchup.setEnabled(context, true) }
            }
            running != null -> {
                SettingsDivider()
                ActionRow("Stop", "pause", accent = false) { SpotifyCatchup.pause() }
            }
            state.pending.isNotEmpty() -> {
                SettingsDivider()
                ActionRow("Catch up now", "upload") { SpotifyCatchup.catchUpNow() }
                if (!state.paused) {
                    SettingsDivider()
                    ActionRow("Pause", "pause", accent = false) { SpotifyCatchup.pause() }
                }
            }
        }
    }
}

/** A tappable row with a line icon and no chevron, in the accent colour for the main action. */
@Composable
private fun ActionRow(title: String, icon: String, accent: Boolean = true, onClick: () -> Unit) {
    val color = if (accent) SettingsLook.Accent else SettingsLook.Text
    SettingsRow(title = title, onClick = onClick, icon = icon, iconTint = color, titleColor = color, chevron = false)
}

/** The warm end of the emblem's ring, between Catchup's pink and its violet. */
private val CatchupAmber = Color(0xFFFFB067)

/**
 * Catchup's emblem: a deep disc tinted with Catchup's colours, a ring whose gradient runs from
 * violet through pink and amber, a soft highlight along its top and a white line icon. When it
 * first appears the ring draws itself once around the disc while the emblem settles to full size.
 * [lit] false shows it in the page's quiet colours (Catchup is off); [glow] adds a halo behind it.
 */
@Composable
private fun CatchupEmblem(icon: String, size: Dp, lit: Boolean, glow: Boolean) {
    val appear = remember(icon) { Animatable(0f) }
    LaunchedEffect(icon) { appear.animateTo(1f, tween(durationMillis = 900, easing = FastOutSlowInEasing)) }
    val base = SettingsLook.Group
    val frame = if (glow) size * 1.5f else size
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(frame)) {
        Canvas(
            Modifier
                .size(frame)
                .graphicsLayer {
                    val scale = 0.9f + 0.1f * appear.value
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            val radius = size.toPx() / 2f
            val ring = 2.5.dp.toPx()
            if (glow && lit) {
                drawCircle(
                    Brush.radialGradient(
                        0f to CatchupViolet.copy(alpha = 0.30f),
                        0.55f to CatchupPink.copy(alpha = 0.12f),
                        1f to Color.Transparent,
                        center = center,
                        radius = this.size.minDimension / 2f,
                    ),
                    radius = this.size.minDimension / 2f,
                )
            }
            val top = Offset(center.x, center.y - radius)
            val bottom = Offset(center.x, center.y + radius)
            drawCircle(
                if (lit) {
                    Brush.linearGradient(listOf(lerp(base, CatchupViolet, 0.30f), lerp(base, CatchupPink, 0.16f)), start = top, end = bottom)
                } else {
                    Brush.linearGradient(listOf(SettingsLook.Pressed, SettingsLook.Pressed))
                },
                radius = radius,
            )
            val arcSize = Size(radius * 2f - ring, radius * 2f - ring)
            val arcTopLeft = Offset(center.x - radius + ring / 2f, center.y - radius + ring / 2f)
            if (lit) {
                drawArc(
                    Brush.sweepGradient(listOf(CatchupViolet, CatchupPink, CatchupAmber, CatchupViolet), center = center),
                    startAngle = -90f,
                    sweepAngle = 360f * appear.value,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = ring, cap = StrokeCap.Round),
                )
                drawArc(
                    Color.White.copy(alpha = 0.22f),
                    startAngle = 215f,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = Offset(arcTopLeft.x + ring * 1.6f, arcTopLeft.y + ring * 1.6f),
                    size = Size(arcSize.width - ring * 3.2f, arcSize.height - ring * 3.2f),
                    style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
                )
            } else {
                drawCircle(SettingsLook.Line, radius = radius - ring / 2f, style = Stroke(width = ring))
            }
        }
        LineIcon(icon, if (lit) Color.White else SettingsLook.Muted, size * 0.42f)
    }
}

/** A song row inside a group: a small cover, the title, a detail line and a trailing control. */
@Composable
private fun PlayRow(cover: String, title: String, detail: String, trailing: @Composable () -> Unit) {
    SettingsPressRow(onClick = null) {
        if (cover.isNotBlank()) {
            ResilientArtworkImage(
                url = cover,
                modifier = Modifier.size(42.dp).clip(RoundedCornerShape(6.dp)),
                highRes = false,
                compact = true,
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(42.dp).clip(RoundedCornerShape(6.dp)).background(SettingsLook.Pressed),
            ) {
                LineIcon("song", SettingsLook.Muted, 20.dp)
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(Lang.name(title), color = SettingsLook.Text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, color = SettingsLook.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.width(2.dp))
        trailing()
    }
}

/**
 * Lays [items] out as one rounded group across lazy rows: the first row has the group's top
 * corners, the last its bottom corners, and hairlines sit between rows. A [footer], when given,
 * is the group's last row.
 */
private fun <T> LazyListScope.groupItems(
    items: List<T>,
    key: (T) -> Any,
    footer: (@Composable () -> Unit)? = null,
    row: @Composable (T) -> Unit,
) {
    val last = if (footer != null) items.size else items.lastIndex
    val radius = SettingsLook.GroupRadius
    fun shapeAt(index: Int) = RoundedCornerShape(
        topStart = if (index == 0) radius else 0.dp,
        topEnd = if (index == 0) radius else 0.dp,
        bottomStart = if (index == last) radius else 0.dp,
        bottomEnd = if (index == last) radius else 0.dp,
    )
    itemsIndexed(items, key = { _, item -> key(item) }, contentType = { _, _ -> "group-row" }) { index, item ->
        Column(
            Modifier
                .padding(horizontal = SettingsLook.Inset)
                .fillMaxWidth()
                .clip(shapeAt(index))
                .background(SettingsLook.Group),
        ) {
            row(item)
            if (index != last) SettingsDivider(start = 70.dp)
        }
    }
    if (footer != null) {
        item(key = "group-footer:" + items.size, contentType = "group-footer") {
            Column(
                Modifier
                    .padding(horizontal = SettingsLook.Inset)
                    .fillMaxWidth()
                    .clip(shapeAt(last))
                    .background(SettingsLook.Group),
            ) {
                footer()
            }
        }
    }
}

/** How many sent plays the page lists before "Show all". */
private const val SENT_PREVIEW = 3

/** "2:31" for a song position or length. */
private fun clock(ms: Long): String {
    val seconds = (ms / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
}

/** "45 s", "12 min" or "2 h 5 min" for a listening time. */
private fun duration(ms: Long): String {
    val seconds = (ms / 1000L).coerceAtLeast(0L)
    return when {
        seconds < 60 -> "$seconds s"
        seconds < 3600 -> "${seconds / 60} min"
        else -> Lang.format("{} h {} min", seconds / 3600, (seconds % 3600) / 60)
    }
}
