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
package com.music.spotui.ui.extensions

import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.window.drawBehindSystemBars
import com.music.spotui.ui.window.insideWindow

/**
 * A short warning or confirmation in the true-black style of the Settings screens (after BitChord,
 * GPL-3.0, credited in NOTICE.md): a sheet that slides up from the bottom with an icon, a title, a
 * few lines of text, optional points, and one or two buttons. It lives in its own window, so the
 * Settings pages (Android views) and the Compose screens show it the same way.
 */
object BitNotice {

    /**
     * Asks before Lossless streaming is chosen for Wi-Fi ([wifi] true) or mobile data: lossless files
     * are several times larger than High, so songs take longer to start. The sheet compares the size
     * of a typical song at both qualities. [current] names the quality kept on the second button.
     */
    @JvmStatic
    fun losslessStreaming(context: Context, wifi: Boolean, current: String, onUse: Runnable) {
        show(
            context,
            title = if (wifi) "Lossless on Wi-Fi is slower" else "Lossless on mobile data is slower",
            body = "Songs can take much longer to start.",
            bars = listOf(Bar("High", "8 MB", 0.22f), Bar("Lossless", "35 MB", 1f)),
            primary = "Use Lossless",
            secondary = Lang.format("Keep {}", Lang.t(current)),
            onPrimary = onUse,
        )
    }

    /** One bar of a size comparison: a [label], the [value] shown at its end and its length as a [fraction]. */
    class Bar(val label: String, val value: String, val fraction: Float)

    /**
     * Shows the sheet over the activity of [context]. [onPrimary] runs after the main button,
     * [onSecondary] after the second button or when the sheet is dismissed (drag, Back, tap outside).
     * Texts are passed through [Lang]. Without an activity, the sheet is skipped and [onPrimary] runs.
     */
    @JvmStatic
    @JvmOverloads
    fun show(
        context: Context,
        title: String,
        body: String,
        points: List<String> = emptyList(),
        bars: List<Bar> = emptyList(),
        primary: String,
        secondary: String?,
        warning: Boolean = true,
        onPrimary: Runnable,
        onSecondary: Runnable? = null,
    ) {
        val activity = context.findActivity()
        if (activity == null) {
            onPrimary.run()
            return
        }
        val dialog = ComponentDialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        val closing = mutableStateOf<Runnable?>(null)
        val view = ComposeView(activity).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                NoticeSheet(
                    title = Lang.t(title),
                    body = Lang.t(body),
                    points = points.map { Lang.t(it) },
                    bars = bars,
                    primary = Lang.t(primary),
                    secondary = secondary?.let { Lang.t(it) },
                    warning = warning,
                    closing = closing.value != null,
                    onChoose = { first ->
                        if (closing.value == null) closing.value = if (first) onPrimary else (onSecondary ?: Runnable { })
                    },
                    onClosed = {
                        runCatching { dialog.dismiss() }
                        closing.value?.run()
                    },
                )
            }
        }
        dialog.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dialog.window?.let { window ->
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            window.setWindowAnimations(0)
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.drawBehindSystemBars()
        }
        dialog.show()
    }

    private tailrec fun Context.findActivity(): ComponentActivity? = when (this) {
        is ComponentActivity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}

/** The sheet and its scrim. [closing] plays the exit animation, after which [onClosed] runs. */
@Composable
private fun NoticeSheet(
    title: String,
    body: String,
    points: List<String>,
    bars: List<BitNotice.Bar>,
    primary: String,
    secondary: String?,
    warning: Boolean,
    closing: Boolean,
    onChoose: (Boolean) -> Unit,
    onClosed: () -> Unit,
) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(closing) {
        if (closing) {
            shown.animateTo(0f, tween(180))
            onClosed()
        } else {
            shown.animateTo(1f, tween(260))
        }
    }
    BackHandler { onChoose(false) }
    val ink = if (warning) StorePalette.Warning else StorePalette.Accent
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = shown.value }
                .background(Color.Black.copy(alpha = 0.6f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onChoose(false) },
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .insideWindow()
                .fillMaxWidth()
                .graphicsLayer { translationY = (1f - shown.value) * size.height }
                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                .background(StorePalette.Surface)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                .navigationBarsPadding()
                .padding(horizontal = 22.dp)
                .padding(top = 10.dp, bottom = 18.dp),
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(38.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(StorePalette.Outline),
            )
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(ink.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                StoreIcon(if (warning) StoreGlyph.Clock else StoreGlyph.Spark, ink, size = 24.dp)
            }
            Spacer(Modifier.height(14.dp))
            StoreText(title, 21.sp, weight = FontWeight.Bold, maxLines = 3, lineHeight = 26.sp)
            StoreText(body, 15.sp, color = StorePalette.TextSecondary, maxLines = 8, lineHeight = 21.sp, modifier = Modifier.padding(top = 6.dp))
            if (points.isNotEmpty()) {
                Column(
                    Modifier
                        .padding(top = 14.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(StorePalette.Raised)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    points.forEach { point ->
                        Row(verticalAlignment = Alignment.Top) {
                            Box(
                                Modifier
                                    .padding(top = 7.dp)
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(ink),
                            )
                            Spacer(Modifier.width(10.dp))
                            StoreText(point, 14.sp, maxLines = 4, lineHeight = 19.sp)
                        }
                    }
                }
            }
            if (bars.isNotEmpty()) {
                Column(
                    Modifier.padding(top = 16.dp).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    bars.forEachIndexed { index, bar ->
                        val grow = remember { Animatable(0f) }
                        LaunchedEffect(Unit) { grow.animateTo(1f, tween(520, delayMillis = 160 + index * 120)) }
                        val color = if (index == bars.lastIndex) ink else StorePalette.TextSecondary
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StoreText(Lang.t(bar.label), 13.sp, color = StorePalette.TextSecondary, modifier = Modifier.width(72.dp))
                            Box(Modifier.weight(1f).height(10.dp)) {
                                Box(
                                    Modifier
                                        .fillMaxWidth((bar.fraction * grow.value).coerceIn(0.02f, 1f))
                                        .height(10.dp)
                                        .clip(CircleShape)
                                        .background(color),
                                )
                            }
                            StoreText(bar.value, 13.sp, color = color, weight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            StorePill(primary, primary = true, large = true, modifier = Modifier.fillMaxWidth()) { onChoose(true) }
            if (secondary != null) {
                Spacer(Modifier.height(8.dp))
                StorePill(secondary, primary = false, large = true, modifier = Modifier.fillMaxWidth()) { onChoose(false) }
            }
        }
    }
}
