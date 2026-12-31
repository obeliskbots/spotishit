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

package com.music.spotui.dj

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandOutline
import com.music.spotui.ui.onboarding.BrandRed
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.window.insidePage

/**
 * The DJ's settings on one scrolling page in the DJ's look: the guided set-up, what the DJ calls
 * the listener, how often it talks, its voice, the AI connection and how it mixes.
 */
object DjSettingsScreen {
    @JvmStatic
    fun show(activity: Activity) {
        val engine = DjEngine.get(activity)
        DjScreens.open(activity) { close -> DjSettingsContent(activity, engine, close) }
    }
}

@Composable
private fun DjSettingsContent(activity: Activity, engine: DjEngine, close: () -> Unit) {
    val settings = engine.settings
    val narrator = rememberNarrator(engine)
    var nickname by remember { mutableStateOf(settings.nickname()) }
    var talk by remember { mutableIntStateOf(if (settings.voice()) settings.talk() else DjSettings.TALK_OFF) }
    var pause by remember { mutableStateOf(settings.breakMode()) }
    var rate by remember { mutableFloatStateOf(((settings.speechRate() - 0.7f) / 0.8f).coerceIn(0f, 1f)) }
    var aiCurate by remember { mutableStateOf(settings.aiCurate()) }
    var explicit by remember { mutableStateOf(settings.explicitOk()) }
    var keyCheck by remember { mutableStateOf<KeyCheck>(if (settings.hasKey()) KeyCheck.Ok(settings.model()) else KeyCheck.Idle) }
    val profileName = remember { DjEngine.profileFirstName() }
    var rebuilding by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val listener = DjEngine.Listener {
            if (rebuilding && !engine.status.startsWith("Refreshing your taste profile")) rebuilding = false
        }
        engine.listen(listener, true)
        onDispose { engine.listen(listener, false) }
    }

    BackHandler { close() }

    Box(Modifier.fillMaxSize()) {
        DjBackdrop(0.4f)
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .insidePage()
                .padding(horizontal = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp)) {
                RoundIcon(onClick = close) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = Lang.t("Back"),
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(Lang.t("DJ settings"), color = Color.White, fontFamily = AppTitle, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
            }

            // The guided set-up, offered first.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF3A1220), Color(0xFF1A0B10))))
                    .border(1.dp, BrandRedHot.copy(alpha = 0.45f), RoundedCornerShape(24.dp))
                    .clickable { DjSetup.show(activity, null, null) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                DjLogo(size = 60.dp, light = 0.62f)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(Lang.t("Set up the DJ"), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                    Text(Lang.t("Voice, name, AI and style, step by step"), color = BrandMuted, fontSize = 13.sp, lineHeight = 18.sp)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = BrandMuted)
            }

            SectionTitle(Lang.t("You"))
            DjCard {
                PanelLabel(Lang.t("What the DJ calls you"))
                PlainField(nickname, profileName.ifEmpty { Lang.t("Your name") }, "") {
                    nickname = it.take(40)
                    settings.put("nickname", nickname.trim())
                }
            }

            SectionTitle(Lang.t("Talking"))
            DjCard {
                PanelLabel(Lang.t("How often the DJ talks"))
                Segmented(
                    options = listOf(
                        DjSettings.TALK_OFF to Lang.t("Never"),
                        DjSettings.TALK_SOMETIMES to Lang.t("Sometimes"),
                        DjSettings.TALK_EVERY to Lang.t("Every set"),
                    ),
                    selected = talk,
                ) { value ->
                    talk = value
                    settings.put("talk", value)
                    settings.put("voice", value != DjSettings.TALK_OFF)
                }
                Spacer(Modifier.height(6.dp))
                ToggleRow(Lang.t("Pause the music while the DJ talks"), pause, enabled = talk != DjSettings.TALK_OFF) {
                    pause = it
                    settings.put("breakMode", it)
                }
            }

            SectionTitle(Lang.t("Voice"))
            DjCard {
                DjVoicePanel(
                    engine = engine,
                    narrator = narrator,
                    previewLine = {
                        val name = DjEngine.listenerName()
                        "[cheerful] Hey" + (if (name.isNotEmpty()) " $name" else "") + ", it's your Spotishit DJ. Let's find something to play."
                    },
                    showCredit = true,
                )
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        Lang.t("Voice speed"),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        String.format(java.util.Locale.US, "%.2f×", 0.7f + 0.8f * rate),
                        color = BrandMuted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Slider(
                    value = rate,
                    onValueChange = { rate = it },
                    onValueChangeFinished = { settings.put("rate", 0.7f + 0.8f * rate) },
                    modifier = Modifier.semantics {
                        contentDescription = "Voice speed"
                        stateDescription = String.format(java.util.Locale.US, "%.2f×", 0.7f + 0.8f * rate)
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = BrandRedHot,
                        inactiveTrackColor = Color.White.copy(alpha = 0.14f),
                    ),
                )
                Row {
                    Text(Lang.t("Slower"), color = BrandFaint, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text(Lang.t("Faster"), color = BrandFaint, fontSize = 12.sp)
                }
            }

            SectionTitle(Lang.t("AI brain"))
            DjCard {
                Text(
                    Lang.t("With a key the DJ writes its own intros and suggests new songs. Without one it still mixes from your history."),
                    color = BrandMuted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(14.dp))
                DjBrainPanel(engine = engine, check = keyCheck, onCheck = { keyCheck = it })
            }

            SectionTitle(Lang.t("Mixing"))
            DjCard {
                ToggleRow(Lang.t("Let AI suggest new songs"), aiCurate, enabled = true, detail = Lang.t("Needs the AI brain")) {
                    aiCurate = it
                    settings.put("aiCurate", it)
                }
                ToggleRow(Lang.t("Allow explicit songs"), explicit, enabled = true) {
                    explicit = it
                    settings.put("explicit", it)
                }
                HorizontalDivider(color = BrandOutline, modifier = Modifier.padding(vertical = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(Lang.t("Taste profile"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        val line = if (rebuilding) "Rebuilding your taste profile" else "Rebuild what the DJ learned from your listening"
                        Text(Lang.t(line), color = BrandFaint, fontSize = 12.5.sp, lineHeight = 17.sp)
                    }
                    Spacer(Modifier.width(10.dp))
                    MiniAction(Lang.t("Rebuild")) {
                        engine.refreshAll()
                        rebuilding = true
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

/** A row of equal options in a rounded track; the chosen one is filled with the signature red. */
@Composable
internal fun Segmented(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .padding(4.dp),
    ) {
        options.forEach { (value, label) ->
            val on = value == selected
            val fill by animateColorAsState(if (on) BrandRed else Color.Transparent, tween(220), label = "segment")
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(fill)
                    .clickable { onSelect(value) },
            ) {
                Text(
                    label,
                    color = if (on) Color.White else BrandMuted,
                    fontSize = 14.sp,
                    fontWeight = if (on) FontWeight.ExtraBold else FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A round translucent icon button for the DJ screens' top bars. */
@Composable
internal fun RoundIcon(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick),
    ) { content() }
}
