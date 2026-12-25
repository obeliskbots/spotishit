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
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.di.SongPlayer.ConnectionWait
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LocalSheetCover
import kotlinx.coroutines.delay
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

    /** Playback sources are slow while the connection itself is working. */
    SLOW_SOURCE,
    SIGN_IN,
    RECOVERED,
    PLAYLIST_DELETED,
    PLAYBACK_LIMITED,

    /** Brief messages posted through [AppNotice]. */
    INFO,
    SUCCESS,
    WARNING,
    ERROR,
    LIKED,
    DOWNLOAD,
}

/**
 * Resolved title and visual tone for the floating notice. [noticeId] is set for brief messages
 * from [AppNotice]; [actionLabel] adds a button to the pill.
 */
internal data class NetworkNoticeSpec(
    val title: String,
    val tone: NetworkNoticeTone,
    val titleArgument: String? = null,
    val noticeId: Long = 0L,
    val actionLabel: String? = null,
)

/** Maps the published [NetworkBannerState] to a connectivity notice, or null when online. */
internal fun resolveNetworkNoticeSpec(banner: NetworkBannerState): NetworkNoticeSpec? {
    if (banner.state == NetworkState.ONLINE) return null
    // Offline mode was chosen by the listener and is shown on Home; no notice is needed.
    if (banner.reason == "offline_mode") return null
    val recovering = banner.state == NetworkState.OFFLINE && !banner.offline && banner.reason != "forced_test"
    return when {
        recovering -> NetworkNoticeSpec("Back online", NetworkNoticeTone.RECOVERED)
        banner.state == NetworkState.LIMITED && banner.slowSourceOnly ->
            NetworkNoticeSpec("Slow extension", NetworkNoticeTone.SLOW_SOURCE)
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
    /** True when [state] is limited only because playback sources are slow; see [NetworkEvaluation.slowSourceOnly]. */
    val slowSourceOnly: Boolean = false,
    /** Whether the connection was lost, and how often a lost one returned; see [ConnectionLosses]. */
    val lost: Boolean = offline,
    val returns: Int = 0,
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

/**
 * What the pill draws now. [dismiss] ends the notice after a tap; [action] runs the button of a
 * brief message. The holder is stable so providing it at the app root does not recompose the root
 * shell when network or brief notices change; only composables that read [spec] recompose.
 */
@Stable
internal class NoticePillState(
    initialSpec: NetworkNoticeSpec? = null,
    val dismiss: () -> Unit = {},
    val action: () -> Unit = {},
) {
    internal var networkSpec by mutableStateOf<NetworkNoticeSpec?>(initialSpec)
    internal var briefItem by mutableStateOf<AppNotice.Item?>(null)
    internal var playbackNotice by mutableStateOf<NetworkNoticeSpec?>(null)
    internal var dismissedTone by mutableStateOf<NetworkNoticeTone?>(null)

    /** The brief message of [AppNotice], which an open sheet shows in place of the page. */
    val briefSpec: NetworkNoticeSpec? by derivedStateOf { briefItem?.toSpec() }

    /** The notice about playback or the connection, which stays on the page beneath a sheet. */
    val standingSpec: NetworkNoticeSpec? by derivedStateOf {
        when {
            playbackNotice != null -> playbackNotice
            networkSpec != null && dismissedTone == networkSpec?.tone -> null
            else -> networkSpec
        }
    }

    val spec: NetworkNoticeSpec? by derivedStateOf { briefSpec ?: standingSpec }

    internal fun dismissCurrent() {
        val brief = briefItem
        val current = spec
        when {
            brief != null -> AppNotice.dismiss(brief.id)
            current?.tone == NetworkNoticeTone.PLAYBACK_LIMITED -> playbackNotice = null
            current != null -> dismissedTone = current.tone
        }
    }

    internal fun runCurrentAction() {
        briefItem?.let { AppNotice.runAction(it.id) }
    }
}

internal val LocalNoticePill = compositionLocalOf { NoticePillState() }

/**
 * Combines the brief messages of [AppNotice], the Direct rate-limit notice and the connection
 * state into the one notice the pill shows. A brief message takes precedence while it is visible.
 * The composition that calls this registers its view as the pill host of [AppNotice].
 */
@Composable
internal fun rememberNoticePillState(): NoticePillState {
    val view = LocalView.current
    DisposableEffect(view) {
        AppNotice.attachHost(view)
        onDispose { AppNotice.detachHost(view) }
    }
    val state = remember {
        lateinit var holder: NoticePillState
        holder = NoticePillState(
            initialSpec = resolveNetworkNoticeSpec(NetworkNoticeStore.state.value),
            dismiss = { holder.dismissCurrent() },
            action = { holder.runCurrentAction() },
        )
        holder.briefItem = AppNotice.hosted.value
        holder
    }
    LaunchedEffect(state) {
        NetworkNoticeStore.state.collect { network ->
            val next = resolveNetworkNoticeSpec(network)
            if (next?.tone != state.networkSpec?.tone) {
                state.dismissedTone = null
            }
            state.networkSpec = next
        }
    }
    LaunchedEffect(state) {
        AppNotice.hosted.collect { brief ->
            state.briefItem = brief
        }
    }
    LaunchedEffect(state) {
        ExtensionEvents.events.filterIsInstance<ExtensionEvent.DirectRateLimited>().collectLatest {
            state.playbackNotice = it.noticeSpec()
            delay(5_000)
            state.playbackNotice = null
        }
    }
    return state
}

/**
 * Calls [onRefresh] when the connection is lost and when it returns, for a page that shows a catalog.
 * A page that is opened while Android still holds the connection of the app back has loaded nothing,
 * so for that one the end of such a wait counts as well.
 */
@Composable
internal fun RefreshCatalogOnConnectionChange(onRefresh: () -> Unit) {
    val refresh by rememberUpdatedState(onRefresh)
    LaunchedEffect(Unit) {
        var waits = NetworkNoticeStore.state.value.offline
        NetworkNoticeStore.state.map {
            waits = waits && it.offline
            Triple(it.lost, it.returns, waits)
        }.distinctUntilChanged().drop(1).collect { refresh() }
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

/** Height of the top row in which a page without a bottom bar shows its messages. */
private val TOP_ROW = 52.dp

/** Room kept free on both sides of that row for the page's own buttons, such as Back. */
private val TOP_ROW_BUTTONS = 72.dp

/**
 * The shared notice over the current page: just above the bars at the bottom, which are [barHeight]
 * high, or, on a page without any (null), in the page's top row between its buttons, because further
 * down it would cover one of the page's rows.
 */
@Composable
internal fun BoxScope.PageNotice(barHeight: Dp?) {
    if (barHeight != null) {
        val inset = if (barHeight > 0.dp) Modifier.padding(bottom = barHeight) else Modifier.navigationBarsPadding()
        NoticePill(Modifier.align(Alignment.BottomCenter).then(inset).padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
    } else {
        Box(
            Modifier.align(Alignment.TopCenter).statusBarsPadding().height(TOP_ROW).padding(horizontal = TOP_ROW_BUTTONS),
            contentAlignment = Alignment.Center,
        ) {
            NoticePill(fromTop = true)
        }
    }
}

/**
 * Renders the shared notice in the current screen's layout. Degraded-connection notices
 * can be dismissed with a tap. While a sheet covers the screen, the sheet draws the brief messages
 * and the screen leaves them out.
 */
@Composable
internal fun NoticePill(modifier: Modifier = Modifier, fromTop: Boolean = false) {
    val notice = LocalNoticePill.current
    val covered = LocalSheetCover.current?.open == true
    NoticePill(if (covered) notice.standingSpec else notice.spec, modifier, fromTop)
}

/**
 * Renders [spec] as the shared notice, or lets the last one leave when it is null. It slides in from
 * below, or from above with [fromTop].
 */
@Composable
internal fun NoticePill(spec: NetworkNoticeSpec?, modifier: Modifier, fromTop: Boolean = false) {
    val notice = LocalNoticePill.current
    val side = if (fromTop) -1 else 1
    var lastSpec by remember { mutableStateOf(spec) }
    if (spec != null) lastSpec = spec
    val active = spec ?: lastSpec ?: return

    val pillColor by animateColorAsState(
        targetValue = noticeColor(active.tone),
        animationSpec = tween(durationMillis = 220),
        label = "Notice color",
    )

    AnimatedVisibility(
        visible = spec != null,
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { side * it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(170)) { side * it / 2 },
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
            val dismissible = state.noticeId != 0L ||
                state.tone == NetworkNoticeTone.SHITTY ||
                state.tone == NetworkNoticeTone.SLOW_SOURCE ||
                state.tone == NetworkNoticeTone.PLAYBACK_LIMITED
            NoticePillBody(
                state = state,
                pillColor = pillColor,
                onTap = if (dismissible) {
                    { if (notice.spec == state) notice.dismiss() }
                } else {
                    null
                },
                onAction = { if (notice.spec == state) notice.action() },
            )
        }
    }
}

/** Background colour of the pill for [tone]. */
internal fun noticeColor(tone: NetworkNoticeTone): Color = when (tone) {
    NetworkNoticeTone.OFFLINE, NetworkNoticeTone.ERROR -> Color(0xFFB4233C)
    NetworkNoticeTone.SHITTY -> Color(0xFFC25E00)
    NetworkNoticeTone.SIGN_IN, NetworkNoticeTone.WARNING -> Color(0xFFB4690E)
    NetworkNoticeTone.PLAYBACK_LIMITED, NetworkNoticeTone.SLOW_SOURCE -> Color(0xFF97510C)
    NetworkNoticeTone.RECOVERED, NetworkNoticeTone.PLAYLIST_DELETED,
    NetworkNoticeTone.SUCCESS, NetworkNoticeTone.LIKED -> Color(0xFF15803D)
    NetworkNoticeTone.INFO -> Color(0xFF3A404B)
    NetworkNoticeTone.DOWNLOAD -> Color(0xFF2C5A9C)
}

/**
 * The pill itself: icon, text and, for brief messages with an action, a button. [onTap] makes the
 * pill dismissible; [onAction] runs the button.
 */
@Composable
internal fun NoticePillBody(
    state: NetworkNoticeSpec,
    pillColor: Color,
    onTap: (() -> Unit)?,
    onAction: () -> Unit,
    button: FocusRequester? = null,
) {
    val brief = state.noticeId != 0L
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .shadow(6.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .background(pillColor.copy(alpha = 0.94f))
            .border(0.5.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(50))
            .then(
                if (onTap != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onTap,
                    )
                } else {
                    Modifier
                },
            )
            .widthIn(max = 340.dp)
            .padding(
                start = 11.dp,
                end = if (state.actionLabel != null) 4.dp else 11.dp,
                top = if (brief) 5.dp else 4.dp,
                bottom = if (brief) 5.dp else 4.dp,
            ),
    ) {
        NetworkToneGlyph(
            tone = state.tone,
            tint = Color.White,
            cutoutColor = pillColor,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = noticeText(state),
            color = Color.White,
            fontSize = if (brief) 12.sp else 11.sp,
            lineHeight = if (brief) 15.sp else 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.1.sp,
            maxLines = if (brief || state.tone == NetworkNoticeTone.PLAYBACK_LIMITED) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        state.actionLabel?.let { label ->
            Text(
                text = Lang.t(label),
                // The control that a remote is on is filled.
                color = if (button == null) Color.White else pillColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = if (button == null) 0.20f else 1f))
                    .then(if (button == null) Modifier else Modifier.focusRequester(button))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 11.dp, vertical = 4.dp),
            )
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
    if (tone == NetworkNoticeTone.LIKED) {
        Icon(Icons.Filled.Favorite, contentDescription = null, modifier = modifier, tint = tint)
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

            NetworkNoticeTone.SIGN_IN, NetworkNoticeTone.WARNING, NetworkNoticeTone.ERROR -> {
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

            NetworkNoticeTone.PLAYBACK_LIMITED, NetworkNoticeTone.SLOW_SOURCE -> {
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

            NetworkNoticeTone.RECOVERED, NetworkNoticeTone.SUCCESS -> {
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
            NetworkNoticeTone.INFO -> {
                drawCircle(
                    color = tint,
                    radius = (minOf(w, h) - stroke) / 2f,
                    style = Stroke(width = stroke),
                )
                drawCircle(
                    color = tint,
                    radius = stroke * 0.65f,
                    center = Offset(w * 0.5f, h * 0.30f),
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.5f, h * 0.46f),
                    end = Offset(w * 0.5f, h * 0.74f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }

            NetworkNoticeTone.DOWNLOAD -> {
                val arrow = Path().apply {
                    moveTo(w * 0.5f, h * 0.10f)
                    lineTo(w * 0.5f, h * 0.62f)
                    moveTo(w * 0.28f, h * 0.42f)
                    lineTo(w * 0.5f, h * 0.64f)
                    lineTo(w * 0.72f, h * 0.42f)
                }
                drawPath(
                    path = arrow,
                    color = tint,
                    style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.18f, h * 0.88f),
                    end = Offset(w * 0.82f, h * 0.88f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }

            NetworkNoticeTone.PLAYLIST_DELETED, NetworkNoticeTone.LIKED -> Unit
        }
    }
}
