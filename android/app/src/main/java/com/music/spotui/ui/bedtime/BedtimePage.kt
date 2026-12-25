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
package com.music.spotui.ui.bedtime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.bedtime.Bedtime
import com.music.spotui.bedtime.BedtimePlan
import com.music.spotui.drive.Drive
import com.music.spotui.drive.DriveStore
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.drive.DriveActivity
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandNight
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.OnboardingFrame
import com.music.spotui.ui.onboarding.ToggleRow
import com.music.spotui.ui.onboarding.headingScrolls
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.theme.AppTitle
import kotlin.random.Random

/** The question for a bedtime on the first start. [onDone] goes on, with or without one. */
@Composable
internal fun BedtimeSetup(onDone: () -> Unit) {
    val context = LocalContext.current
    var plan by remember { mutableStateOf(Bedtime.now(context)) }
    LaunchedEffect(Unit) { Bedtime.markAsked(context) }
    BedtimeFrame(plan, { plan = it }) {
        GlowButton(Lang.t("Turn on"), onClick = {
            Bedtime.set(context, plan.copy(on = true))
            onDone()
        })
        Text(
            text = Lang.t("Not now"),
            color = BrandMuted,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(50))
                .clickable(role = Role.Button, onClick = onDone)
                .padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/** The bedtime as a page of the app: what is changed applies at once. */
@Composable
internal fun BedtimeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val stored by Bedtime.state(context).collectAsState()
    val plan = stored ?: BedtimePlan()
    Box(Modifier.fillMaxSize()) {
        BedtimeFrame(plan, { Bedtime.set(context, it) }) {
            if (plan.on) GhostButton(Lang.t("Turn off"), onClick = { Bedtime.set(context, plan.copy(on = false)) })
            else GlowButton(Lang.t("Turn on"), onClick = { Bedtime.set(context, plan.copy(on = true)) })
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .statusBarsPadding()
                .padding(start = 8.dp, top = 6.dp)
                .size(44.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onBack),
        ) { LineIcon("back", Color.White, 24.dp, Modifier.semantics { contentDescription = Lang.t("Back") }) }
    }
}

/** The row that opens the bedtime from a menu, with its hours while it is on. */
@Composable
internal fun bedtimeOption(open: () -> Unit): MenuOption {
    val plan by Bedtime.state(LocalContext.current).collectAsState()
    val hours = plan?.takeIf { it.on }?.let { "${timeText(it.from)} – ${timeText(it.to)}" }.orEmpty()
    return MenuOption(MenuGlyphs.Moon, Lang.t("Bedtime"), value = Lang.name(hours), onClick = open)
}

/** The dial above the title, what is done at night, and the [buttons]. */
@Composable
private fun BedtimeFrame(plan: BedtimePlan, onChange: (BedtimePlan) -> Unit, buttons: @Composable () -> Unit) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().nightSky()) {
        OnboardingFrame(
            horizontalPadding = 22.dp,
            art = { side, height ->
                if (!side) Spacer(Modifier.height(if (headingScrolls(height)) 8.dp else 44.dp))
                BedtimeDial(plan, (height * if (side) 0.78f else 0.38f).coerceIn(196.dp, 300.dp), onChange, Modifier.riseIn(60))
            },
        ) { side, _ ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            ) {
                Heading(Modifier.padding(top = if (side) 16.dp else 26.dp, bottom = 22.dp).riseIn(140))
                if (Drive.available(context)) {
                    val drive by DriveStore.state(context).collectAsState()
                    ToggleRow(
                        title = Lang.name("Google Drive"),
                        caption = Lang.t("Playlists you play often"),
                        on = plan.playlists && drive.connected,
                        onTurnOn = {
                            onChange(plan.copy(playlists = true))
                            if (!drive.connected) DriveActivity.open(context)
                        },
                        onTurnOff = { onChange(plan.copy(playlists = false)) },
                        icon = { Icon(DriveMenuGlyph, null, tint = Color.White, modifier = Modifier.size(24.dp)) },
                        modifier = Modifier.riseIn(220, 16.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                }
                if (Bedtime.catchupOffered(context)) {
                    ToggleRow(
                        title = Lang.name("Spotify Catchup"),
                        caption = Lang.t("Plays that Spotify missed"),
                        on = plan.catchup,
                        onTurnOn = { onChange(plan.copy(catchup = true)) },
                        onTurnOff = { onChange(plan.copy(catchup = false)) },
                        icon = { LineIcon("spark", Color.White, 22.dp) },
                        modifier = Modifier.riseIn(290, 16.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.heightIn(min = 100.dp).riseIn(380, 30.dp)) { buttons() }
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun Heading(modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(Lang.t("Bedtime"), color = Color.White, fontFamily = AppTitle, fontSize = 30.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
        Text(
            Lang.t("Spotishit works while you sleep"),
            color = BrandMuted,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** A dark sky with a few stars, which stay where they are. */
private fun Modifier.nightSky(): Modifier = drawWithCache {
    val sky = Brush.verticalGradient(0f to Color(0xFF14163A), 0.45f to Color(0xFF0C0B1E), 1f to BrandNight)
    val random = Random(7)
    val stars = List(46) {
        // More of them near the top.
        val height = random.nextFloat() * random.nextFloat() * 0.7f
        Triple(Offset(random.nextFloat() * size.width, height * size.height), (0.5f + random.nextFloat() * 0.9f).dp.toPx(), 0.15f + random.nextFloat() * 0.5f)
    }
    onDrawBehind {
        drawRect(sky)
        for ((at, radius, light) in stars) drawCircle(Color.White, radius, at, alpha = light)
    }
}
