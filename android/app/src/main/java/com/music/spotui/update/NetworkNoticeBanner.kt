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

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.di.SongPlayer.ConnectionWait
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.stream.Lang
import com.music.spotui.ui.extensions.langFormat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map

internal fun ConnectionWait.message(buffering: Boolean = false): String? =
    when (this) {
        ConnectionWait.NONE -> if (buffering) "Buffering audio" else null
        ConnectionWait.OFFLINE -> "Waiting for internet"
        ConnectionWait.RETRYING -> "Retrying playback…"
        ConnectionWait.RETRY_AVAILABLE -> "Couldn't connect · Tap play to retry"
    }

internal val ConnectionWait.canCancel: Boolean
    get() = this == ConnectionWait.OFFLINE || this == ConnectionWait.RETRYING

/** Returns a high-contrast accent color for active playback connection or buffering states. */
internal fun playbackStatusAccent(
    wait: ConnectionWait,
    buffering: Boolean,
    defaultAccent: Color,
): Color = when {
    wait == ConnectionWait.OFFLINE || wait == ConnectionWait.RETRY_AVAILABLE -> Color(0xFFFF7B89)
    wait == ConnectionWait.RETRYING || buffering -> Color(0xFFFFBD59)
    else -> defaultAccent
}

/** Color and icon used by a floating app notice. */
internal enum class NetworkNoticeTone {
    OFFLINE,
    SHITTY,
    SIGN_IN,
    RECOVERED,
    PLAYLIST_DELETED,
    PLAYBACK_LIMITED,
}

/** Resolved title and visual tone for the floating notice. */
internal data class NetworkNoticeSpec(
    val title: String,
    val tone: NetworkNoticeTone,
    val titleArgument: String? = null,
)

/** Maps the published [NetworkBannerState] to a connectivity notice, or null when online. */
internal fun resolveNetworkNoticeSpec(banner: NetworkBannerState): NetworkNoticeSpec? {
    if (banner.state == NetworkState.ONLINE) return null
    val recovering = banner.state == NetworkState.OFFLINE && !banner.offline && banner.reason != "forced_test"
    return when {
        recovering -> NetworkNoticeSpec("Back online", NetworkNoticeTone.RECOVERED)
        banner.state == NetworkState.LIMITED -> NetworkNoticeSpec("Shitty connection", NetworkNoticeTone.SHITTY)
        banner.reason == "sign_in" -> NetworkNoticeSpec("Wi-Fi sign-in needed", NetworkNoticeTone.SIGN_IN)
        banner.reason == "no_internet" -> NetworkNoticeSpec("Connected without internet", NetworkNoticeTone.OFFLINE)
        banner.reason == "blocked" -> NetworkNoticeSpec("Internet access restricted", NetworkNoticeTone.OFFLINE)
        else -> NetworkNoticeSpec("You're offline", NetworkNoticeTone.OFFLINE)
    }
}

internal fun ExtensionEvent.DirectRateLimited.noticeSpec(): NetworkNoticeSpec {
    val wait = when {
        retryAfterSeconds <= 0 -> null
        retryAfterSeconds < 60 -> "${retryAfterSeconds} s"
        else -> "${(retryAfterSeconds + 59L) / 60} min"
    }
    val title = when {
        waitingToRetry && wait != null -> "Direct limit · Retrying in {}"
        waitingToRetry -> "Direct limit · Retrying shortly"
        fellBackToAnotherSource -> "Direct limit · Switching source"
        wait != null -> "Direct limit · Try again in {}"
        else -> "Direct playback temporarily limited"
    }
    val argument = wait?.takeUnless { fellBackToAnotherSource && !waitingToRetry }
    return NetworkNoticeSpec(title, NetworkNoticeTone.PLAYBACK_LIMITED, argument)
}

/** Connectivity and playback-cache availability observed by the app. */
data class NetworkBannerState(
    val state: NetworkState = NetworkState.ONLINE,
    val reason: String = "",
    val offline: Boolean = false,
    val connectivityGeneration: Int = 0,
    val hasSavedSongs: Boolean = false,
)

/** Process-wide observable state updated by [NetworkNotice]. */
object NetworkNoticeStore {
    private val _state = MutableStateFlow(NetworkBannerState())
    val state: StateFlow<NetworkBannerState> = _state.asStateFlow()

    @JvmStatic
    fun publish(next: NetworkBannerState) {
        if (_state.value != next) {
            _state.value = next
        }
    }
}

private val playlistDeletionEvents = MutableSharedFlow<Unit>(
    extraBufferCapacity = 1,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
)

internal fun showPlaylistDeletedNotice() {
    playlistDeletionEvents.tryEmit(Unit)
}

internal class NoticePillState(val spec: NetworkNoticeSpec?, val dismiss: () -> Unit)

internal val LocalNoticePill = compositionLocalOf { NoticePillState(null) {} }

@Composable
internal fun rememberNoticePillState(): NoticePillState {
    val network by NetworkNoticeStore.state.collectAsState()
    val networkSpec = resolveNetworkNoticeSpec(network)
    var dismissed by remember(networkSpec?.tone) { mutableStateOf(false) }
    var playlistDeleted by remember { mutableStateOf(false) }
    var playbackNotice by remember { mutableStateOf<NetworkNoticeSpec?>(null) }
    LaunchedEffect(Unit) {
        playlistDeletionEvents.collectLatest {
            playlistDeleted = true
            delay(2_500)
            playlistDeleted = false
        }
    }
    LaunchedEffect(Unit) {
        ExtensionEvents.events.filterIsInstance<ExtensionEvent.DirectRateLimited>().collectLatest {
            playbackNotice = it.noticeSpec()
            delay(5_000)
            playbackNotice = null
        }
    }
    val spec = when {
        playbackNotice != null -> playbackNotice
        playlistDeleted -> NetworkNoticeSpec("Playlist Deleted", NetworkNoticeTone.PLAYLIST_DELETED)
        dismissed -> null
        else -> networkSpec
    }
    return NoticePillState(spec) {
        if (spec?.tone == NetworkNoticeTone.PLAYBACK_LIMITED) playbackNotice = null
        else dismissed = true
    }
}

@Composable
internal fun RefreshCatalogOnConnectionChange(onRefresh: () -> Unit) {
    val refresh by rememberUpdatedState(onRefresh)
    LaunchedEffect(Unit) {
        NetworkNoticeStore.state.map { it.offline to it.connectivityGeneration }
            .distinctUntilChanged().drop(1).collect { refresh() }
    }
}

@Composable
internal fun CatalogUnavailable(title: String, modifier: Modifier = Modifier, onRetry: () -> Unit) {
    val network by NetworkNoticeStore.state.collectAsState()
    Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(Lang.t(title), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            if (network.offline) {
                Text(
                    Lang.t("Connect to the internet to load this page"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            } else {
                TextButton(onClick = onRetry) { Text(Lang.t("Try again")) }
            }
        }
    }
}

/**
 * Renders the shared notice in the current screen's layout. Degraded-connection notices
 * can be dismissed with a tap.
 */
@Composable
internal fun NoticePill(modifier: Modifier = Modifier) {
    val notice = LocalNoticePill.current
    val spec = notice.spec
    var lastSpec by remember { mutableStateOf(spec) }
    if (spec != null) lastSpec = spec
    val active = spec ?: lastSpec ?: return

    val targetColor = when (active.tone) {
        NetworkNoticeTone.OFFLINE -> Color(0xFFB4233C)
        NetworkNoticeTone.SHITTY -> Color(0xFFC25E00)
        NetworkNoticeTone.SIGN_IN -> Color(0xFFB4690E)
        NetworkNoticeTone.PLAYBACK_LIMITED -> Color(0xFF97510C)
        NetworkNoticeTone.RECOVERED, NetworkNoticeTone.PLAYLIST_DELETED -> Color(0xFF15803D)
    }
    val pillColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(durationMillis = 220),
        label = "Notice color",
    )

    AnimatedVisibility(
        visible = spec != null,
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(170)) { it / 2 },
        modifier = modifier,
    ) {
        AnimatedContent(
            targetState = active,
            contentAlignment = Alignment.Center,
            transitionSpec = {
                (fadeIn(tween(160)) + slideInVertically(tween(180)) { it / 3 }) togetherWith
                    (fadeOut(tween(110)) + slideOutVertically(tween(140)) { -it / 3 })
            },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            label = "App notice",
        ) { state ->
            val dismissible = state.tone == NetworkNoticeTone.SHITTY ||
                state.tone == NetworkNoticeTone.PLAYBACK_LIMITED
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .shadow(6.dp, RoundedCornerShape(50))
                    .clip(RoundedCornerShape(50))
                    .background(pillColor.copy(alpha = 0.94f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(50))
                    .then(
                        if (dismissible) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (notice.spec == state) notice.dismiss()
                            }
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 11.dp, vertical = 4.dp),
            ) {
                NetworkToneGlyph(
                    tone = state.tone,
                    tint = Color.White,
                    cutoutColor = pillColor,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = state.titleArgument?.let { langFormat(state.title, it) } ?: Lang.t(state.title),
                    color = Color.White,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.1.sp,
                    maxLines = if (state.tone == NetworkNoticeTone.PLAYBACK_LIMITED) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Draws the icon for the current app notice. */
@Composable
private fun NetworkToneGlyph(
    tone: NetworkNoticeTone,
    tint: Color,
    cutoutColor: Color,
    modifier: Modifier = Modifier,
) {
    if (tone == NetworkNoticeTone.PLAYLIST_DELETED) {
        Icon(Icons.Outlined.Delete, contentDescription = null, modifier = modifier, tint = tint)
        return
    }
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = (w * 0.115f).coerceAtLeast(1.4f)
        when (tone) {
            NetworkNoticeTone.OFFLINE -> {
                val cx = w * 0.5f
                val cy = h * 0.78f
                val arcStroke = Stroke(width = stroke, cap = StrokeCap.Round)
                val rOuter = w * 0.50f
                val rInner = w * 0.28f
                drawArc(
                    color = tint,
                    startAngle = 225f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(cx - rOuter, cy - rOuter),
                    size = Size(rOuter * 2f, rOuter * 2f),
                    style = arcStroke,
                )
                drawArc(
                    color = tint,
                    startAngle = 225f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(cx - rInner, cy - rInner),
                    size = Size(rInner * 2f, rInner * 2f),
                    style = arcStroke,
                )
                drawCircle(
                    color = tint,
                    radius = stroke * 0.72f,
                    center = Offset(cx, cy),
                )
                val slashStart = Offset(w * 0.16f, h * 0.16f)
                val slashEnd = Offset(w * 0.84f, h * 0.84f)
                drawLine(
                    color = cutoutColor,
                    start = slashStart,
                    end = slashEnd,
                    strokeWidth = stroke * 2.4f,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = slashStart,
                    end = slashEnd,
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }

            NetworkNoticeTone.SHITTY -> {
                val barW = w * 0.19f
                val gap = w * 0.11f
                val left = (w - (barW * 3f + gap * 2f)) / 2f
                val heights = floatArrayOf(0.28f, 0.52f, 0.76f)
                val alphas = floatArrayOf(1f, 0.36f, 0.24f)
                for (i in 0..2) {
                    val bh = h * heights[i]
                    drawRoundRect(
                        color = tint.copy(alpha = alphas[i]),
                        topLeft = Offset(left + i * (barW + gap), h * 0.86f - bh),
                        size = Size(barW, bh),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                    )
                }
            }

            NetworkNoticeTone.SIGN_IN -> {
                drawCircle(
                    color = tint,
                    radius = (minOf(w, h) - stroke) / 2f,
                    style = Stroke(width = stroke),
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.5f, h * 0.26f),
                    end = Offset(w * 0.5f, h * 0.56f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = tint,
                    radius = stroke * 0.65f,
                    center = Offset(w * 0.5f, h * 0.74f),
                )
            }

            NetworkNoticeTone.PLAYBACK_LIMITED -> {
                drawCircle(
                    color = tint,
                    radius = (minOf(w, h) - stroke) / 2f,
                    style = Stroke(width = stroke),
                )
                val hands = Path().apply {
                    moveTo(w * 0.5f, h * 0.26f)
                    lineTo(w * 0.5f, h * 0.5f)
                    lineTo(w * 0.69f, h * 0.61f)
                }
                drawPath(
                    path = hands,
                    color = tint,
                    style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }

            NetworkNoticeTone.RECOVERED -> {
                drawCircle(
                    color = tint,
                    radius = (minOf(w, h) - stroke) / 2f,
                    style = Stroke(width = stroke),
                )
                val check = Path().apply {
                    moveTo(w * 0.28f, h * 0.52f)
                    lineTo(w * 0.44f, h * 0.68f)
                    lineTo(w * 0.74f, h * 0.34f)
                }
                drawPath(
                    path = check,
                    color = tint,
                    style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            NetworkNoticeTone.PLAYLIST_DELETED -> Unit
        }
    }
}
