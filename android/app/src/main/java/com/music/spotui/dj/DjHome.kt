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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ThumbUp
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.components.partOfRow
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandNight
import com.music.spotui.ui.onboarding.BrandOutline
import com.music.spotui.ui.onboarding.BrandRed
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.onboarding.BrandSurface
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.window.insidePage
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * The DJ screen: the DJ logo (tap it to start or stop the DJ), what the DJ is saying, the song
 * playing now with feedback controls, vibe presets and a fine-tune mix, requests in plain words,
 * the songs coming up, and a summary of the listener's sound. The first time it opens, the
 * guided set-up opens over it.
 */
object DjHome {
    private val ASKS = listOf("Play my recents", "Something new for me", "Deep cuts from my faves", "Night drive mix")

    @JvmStatic
    fun show(activity: Activity) {
        val engine = DjEngine.get(activity)
        val dialog = DjScreens.open(activity) { close -> DjHomeScreen(activity, engine, close) }
        if (DjSetup.shouldShow(activity)) {
            // "Start the DJ" at the end of the set-up starts a session with the saved mix.
            DjSetup.show(activity, {
                if (!engine.active && !engine.starting && dialog.isShowing) engine.start(engine.mood.copy())
            }, null)
        }
    }

    internal fun asks(): List<String> = ASKS
}

@Composable
private fun DjHomeScreen(activity: Activity, engine: DjEngine, close: () -> Unit) {
    // Every engine change bumps [tick]; reading it below recomposes the screen with fresh values.
    var tick by remember { mutableIntStateOf(0) }
    val promptRequest = remember { AtomicInteger() }
    var draft by remember { mutableStateOf(engine.mood.copy()) }
    var draftVersion by remember { mutableIntStateOf(0) }
    var edited by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var fineTune by remember { mutableStateOf(false) }
    var soundOpen by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current

    DisposableEffect(Unit) {
        val listener = DjEngine.Listener { tick++ }
        engine.listen(listener, true)
        engine.warm()
        onDispose {
            promptRequest.incrementAndGet()
            engine.listen(listener, false)
        }
    }
    BackHandler { close() }

    @Suppress("UNUSED_VARIABLE")
    val observed = tick
    val live = engine.active || engine.starting
    val now = engine.current()
    androidx.compose.runtime.LaunchedEffect(tick) {
        if (!edited && draft.line() != engine.mood.line()) {
            draft = engine.mood.copy()
            draftVersion++
        }
    }

    fun toggle() {
        when {
            pending != null -> {
                promptRequest.incrementAndGet()
                pending = null
            }
            engine.active || engine.starting -> engine.stop()
            else -> {
                edited = false
                engine.start(draft.copy())
            }
        }
        tick++
    }

    fun mixEdited() {
        draftVersion++
        edited = draft.line() != engine.mood.line()
        if (!engine.active && !engine.starting && pending == null) {
            engine.mood = draft.copy()
            engine.settings.put("mood", draft.line())
            edited = false
        }
    }

    fun send(raw: String) {
        val prompt = raw.trim()
        if (prompt.isEmpty() || engine.starting || pending != null) return
        ask = ""
        focus.clearFocus()
        pending = prompt
        val request = promptRequest.incrementAndGet()
        val base = DjMood.preset("For you")
        base.familiarity = draft.familiarity
        engine.runAi {
            val llm = DjLlm(engine.settings)
            val mood = try {
                if (llm.usable()) llm.interpret(prompt, base) else DjMood.fromPrompt(prompt, base)
            } catch (error: Throwable) {
                DjMood.fromPrompt(prompt, base)
            }
            activity.runOnUiThread {
                if (request != promptRequest.get()) return@runOnUiThread
                pending = null
                edited = false
                if (engine.active) {
                    engine.remix(mood, "Okay, " + mood.name.lowercase(Locale.ROOT) + ". Let's go.")
                } else {
                    engine.start(mood)
                }
                tick++
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        DjBackdrop(if (engine.talking) 1f else if (live) 0.8f else 0.55f)
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            // Top bar
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                RoundIcon(onClick = close) {
                    Icon(Icons.Rounded.Close, contentDescription = Lang.t("Close"), tint = Color.White, modifier = Modifier.size(22.dp))
                }
                Text(
                    Lang.t("Spotishit DJ"),
                    color = Color.White,
                    fontFamily = AppTitle,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                RoundIcon(onClick = { DjSettingsScreen.show(activity) }) {
                    Icon(Icons.Rounded.Settings, contentDescription = Lang.t("DJ settings"), tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .insidePage()
                    .padding(horizontal = 20.dp),
            ) {
                // Hero: the logo is the main control.
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    DjLogo(
                        size = 208.dp,
                        light = if (engine.talking) 1f else if (live) 0.8f else 0.5f,
                        label = if (live) Lang.t("Stop the DJ") else Lang.t("Start the DJ"),
                        onClick = { toggle() },
                    )
                    Text(
                        when {
                            pending != null -> Lang.t("Tap to cancel")
                            live -> Lang.t("Tap the logo to stop")
                            else -> Lang.t("Tap the logo to start")
                        },
                        color = BrandFaint,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                    BasicText(
                        Lang.t(
                            when {
                                engine.active && now != null -> DjPlanner.laneName(now.pick.lane, engine.mood)
                                engine.starting -> "Getting your mix ready"
                                else -> "Music for your mood"
                            },
                        ),
                        maxLines = 1,
                        autoSize = shrinkingFrom(30.sp, 18.sp, step = 1.sp),
                        style = TextStyle(
                            color = Color.White,
                            fontFamily = AppTitle,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val headline = when {
                        pending != null -> "“$pending”"
                        live -> engine.caption
                        else -> Lang.t("Pick a vibe or ask for a mix.")
                    }
                    AnimatedContent(
                        targetState = headline,
                        transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(160)) },
                        label = "dj-caption",
                    ) { text ->
                        if (text.isNotEmpty()) {
                            Text(
                                text,
                                color = Color.White.copy(alpha = 0.86f),
                                fontSize = 15.sp,
                                lineHeight = 21.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 8.dp, end = 8.dp),
                            )
                        }
                    }
                    val progress = when {
                        pending != null -> Lang.t("Finding tracks for your request…")
                        engine.starting -> engine.status
                        !engine.active && (engine.status.startsWith("Not enough") || engine.status.startsWith("DJ couldn't")) -> engine.status
                        else -> ""
                    }
                    if (progress.isNotEmpty()) {
                        Text(progress, color = BrandRedHot, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                    }
                    AnimatedVisibility(visible = engine.talking) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .padding(top = 12.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color.White.copy(alpha = 0.1f))
                                .clickable { engine.skipTalk() }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            SpeakingBars(Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text(Lang.t("Skip DJ intro"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Now playing
                AnimatedVisibility(
                    visible = engine.active && now != null,
                    enter = expandVertically(spring(dampingRatio = 1f, stiffness = 400f)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(200)) + fadeOut(tween(120)),
                ) {
                    if (now != null) NowCard(engine, now)
                }

                // Vibe
                SectionTitle(Lang.t("Vibe"))
                val vibeScroll = rememberScrollState()
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().horizontalFadingEdges(vibeScroll).horizontalScroll(vibeScroll),
                ) {
                    DjMood.PRESETS.forEach { preset ->
                        VibeChip(Lang.t(preset), selected = preset == draft.name) {
                            draft = DjMood.preset(preset)
                            mixEdited()
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                @Suppress("UNUSED_VARIABLE")
                val v = draftVersion
                Text(vibeLine(draft), color = BrandFaint, fontSize = 12.5.sp, modifier = Modifier.padding(start = 6.dp))
                Spacer(Modifier.height(6.dp))
                DjCard {
                    Disclosure(Lang.t("Fine-tune the mix"), fineTune) { fineTune = !fineTune }
                    AnimatedVisibility(visible = fineTune) {
                        Column(Modifier.padding(top = 4.dp)) {
                            MixSlider(Lang.t("Energy"), Lang.t("Calm"), Lang.t("High energy"), level(draft, DjFeatures.ENERGY), draftVersion) {
                                draft.override(DjFeatures.ENERGY, it, 0.9f)
                                mixEdited()
                            }
                            MixSlider(Lang.t("Mood"), Lang.t("Dark"), Lang.t("Bright"), level(draft, DjFeatures.VALENCE), draftVersion) {
                                draft.override(DjFeatures.VALENCE, it, 0.9f)
                                mixEdited()
                            }
                            MixSlider(Lang.t("Familiarity"), Lang.t("Favorites"), Lang.t("New finds"), 1f - draft.familiarity, draftVersion) {
                                draft.familiarity = 1f - it
                                mixEdited()
                            }
                        }
                    }
                    if (engine.active && edited && pending == null) {
                        Spacer(Modifier.height(10.dp))
                        GlowButton(Lang.t("Apply mix"), {
                            edited = false
                            engine.remix(draft.copy(), "")
                            tick++
                        })
                    }
                }

                // Ask
                SectionTitle(Lang.t("Ask your DJ"))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .background(BrandSurface.copy(alpha = 0.85f))
                        .border(1.dp, if (ask.isNotEmpty()) BrandRedHot.copy(alpha = 0.6f) else BrandOutline, RoundedCornerShape(28.dp))
                        .padding(start = 18.dp, end = 6.dp),
                ) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (ask.isEmpty()) Text(Lang.t("Try ‘a night drive mix’"), color = BrandFaint, fontSize = 15.sp)
                        BasicTextField(
                            value = ask,
                            onValueChange = { ask = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontFamily = AppSans, fontSize = 15.sp),
                            cursorBrush = SolidColor(BrandRedHot),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { send(ask) }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(if (ask.isNotBlank()) BrandRed else Color.White.copy(alpha = 0.08f))
                            .clickable { send(ask) },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.Send,
                            contentDescription = Lang.t("Send to DJ"),
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                val askScroll = rememberScrollState()
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().horizontalFadingEdges(askScroll).horizontalScroll(askScroll),
                ) {
                    DjHome.asks().forEach { item -> VibeChip(Lang.t(item), selected = false) { send(item) } }
                }
                Spacer(Modifier.height(12.dp))
                LinkRow(Lang.t("Make a playlist with AI")) {
                    close()
                    com.music.spotui.ui.create.CreateFlow.openAi()
                }

                // Coming up
                SectionTitle(Lang.t("Coming up"))
                DjCard {
                    val items = engine.upcoming(8).filter { it !== now }.take(5)
                    if (items.isEmpty()) {
                        Text(
                            if (engine.active) Lang.t("Lining up the next songs…") else Lang.t("Your next songs show up here once the DJ starts."),
                            color = BrandMuted,
                            fontSize = 13.sp,
                        )
                    }
                    items.forEachIndexed { index, planned ->
                        if (index > 0) Spacer(Modifier.height(12.dp))
                        TrackRow(
                            planned.pick.track.cover,
                            planned.pick.track.title,
                            Lang.name(planned.pick.track.leadDisplay() + "  ·  " + Lang.view(planned.pick.reason)),
                            46.dp,
                        )
                    }
                }

                // Your sound
                Spacer(Modifier.height(18.dp))
                DjCard {
                    Disclosure(Lang.t("Your sound"), soundOpen) { soundOpen = !soundOpen }
                    AnimatedVisibility(visible = soundOpen) { SoundPart(engine) }
                }
                Spacer(Modifier.height(24.dp))
            }

            // The start button stays at the bottom, next to the logo's own control.
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, BrandNight.copy(alpha = 0.92f))))
                    .navigationBarsPadding()
                    .insidePage()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                val label = when {
                    pending != null -> Lang.t("Cancel request")
                    engine.starting -> Lang.t("Cancel start")
                    engine.active -> Lang.t("Stop DJ")
                    else -> Lang.t("Start DJ")
                }
                if (live || pending != null) GhostButton(label, { toggle() }) else GlowButton(label, { toggle() })
            }
        }
    }
}

private fun level(mood: DjMood, dim: Int): Float = if (mood.weight[dim] > 0.1f) mood.target[dim] else 0.5f

private fun vibeLine(mood: DjMood): String {
    val parts = ArrayList<String>()
    parts.add(Lang.t(mood.name))
    if (mood.weight[DjFeatures.ENERGY] > 0.1f) {
        val e = mood.target[DjFeatures.ENERGY]
        parts.add(Lang.t(if (e < 0.35f) "Calm" else if (e > 0.65f) "High energy" else "Medium energy"))
    }
    if (mood.weight[DjFeatures.VALENCE] > 0.1f) {
        val m = mood.target[DjFeatures.VALENCE]
        parts.add(Lang.t(if (m < 0.35f) "Darker mood" else if (m > 0.65f) "Brighter mood" else "Balanced mood"))
    }
    val fresh = 1f - mood.familiarity
    parts.add(Lang.t(if (fresh < 0.25f) "Mostly favorites" else if (fresh > 0.75f) "Mostly new" else "Familiar and new"))
    return parts.joinToString("  ·  ")
}

@Composable
private fun NowCard(engine: DjEngine, now: DjEngine.Planned) {
    val thumb = engine.currentThumb()
    Column(Modifier.padding(top = 20.dp)) {
        DjCard {
            TrackRow(now.pick.track.cover, now.pick.track.title, now.pick.track.artist, 64.dp, bold = true)
            if (now.pick.reason.isNotEmpty()) {
                Text(
                    Lang.view(now.pick.reason),
                    color = Color(0xFFFF8A96),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                FeedbackButton(Lang.t("Less like this"), on = thumb < 0, size = 52.dp, onClick = { engine.thumb(false) }) {
                    Icon(Icons.Rounded.ThumbUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp).rotate(180f))
                }
                FeedbackButton(Lang.t("Switch it up"), on = null, size = 60.dp, onClick = { engine.switchItUp() }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp))
                }
                FeedbackButton(Lang.t("More like this"), on = thumb > 0, size = 52.dp, onClick = { engine.thumb(true) }) {
                    Icon(Icons.Rounded.ThumbUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
            }
        }
    }
}

@Composable
private fun FeedbackButton(label: String, on: Boolean?, size: Dp, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val light by animateFloatAsState(if (on == true) 1f else 0f, tween(200), label = "feedback")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(androidx.compose.ui.graphics.lerp(Color.White.copy(alpha = 0.08f), BrandRed, light))
                .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                .then(if (on == null) Modifier else Modifier.choice(on))
                .semantics { contentDescription = label }
                .clickable(onClick = onClick),
        ) { icon() }
        Text(label, color = BrandMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp).partOfRow())
    }
}

@Composable
private fun TrackRow(cover: String, title: String, sub: String, art: Dp, bold: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(art).clip(RoundedCornerShape(if (art > 50.dp) 12.dp else 8.dp)).background(Color.White.copy(alpha = 0.06f))) {
            if (cover.isNotEmpty()) ResilientArtworkImage(url = cover, modifier = Modifier.fillMaxSize(), compact = true)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                Lang.name(title),
                color = Color.White,
                fontSize = if (bold) 16.sp else 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(sub, color = BrandMuted, fontSize = if (bold) 13.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun VibeChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        text,
        color = if (selected) Color(0xFF111111) else Color.White,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.08f))
            .border(1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.14f), shape)
            .choice(selected)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun LinkRow(text: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(BrandSurface.copy(alpha = 0.72f))
            .border(1.dp, BrandOutline.copy(alpha = 0.8f), RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 15.dp),
    ) {
        Text("✦", color = BrandRedHot, fontSize = 16.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(12.dp))
        Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = BrandMuted)
    }
}

@Composable
private fun MixSlider(name: String, left: String, right: String, value: Float, version: Int, onChange: (Float) -> Unit) {
    var shown by remember(version) { mutableFloatStateOf(value) }
    Column(Modifier.padding(top = 10.dp)) {
        Text(name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Slider(
            value = shown,
            onValueChange = { shown = it },
            onValueChangeFinished = { onChange(shown) },
            modifier = Modifier.semantics { contentDescription = name },
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = BrandRedHot,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f),
            ),
        )
        Row {
            Text(left, color = BrandFaint, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Text(right, color = BrandFaint, fontSize = 12.sp)
        }
    }
}

/** What the DJ has learned about the listener: counts, artists, songs on repeat, sound and habits. */
@Composable
private fun SoundPart(engine: DjEngine) {
    val taste = engine.lastTaste()
    Column(Modifier.padding(top = 8.dp)) {
        if (taste == null) {
            Text(Lang.t("Reading your listening history…"), color = BrandMuted, fontSize = 13.sp)
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile(taste.totalPlays.toString(), Lang.t("plays analysed"), Modifier.weight(1f))
            Tile((taste.totalMs / 3_600_000L).toString(), Lang.t("hours listened"), Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tile(taste.liked.size.toString(), Lang.t("liked songs"), Modifier.weight(1f))
            Tile(engine.pool.size.toString(), Lang.t("songs in the crate"), Modifier.weight(1f))
        }
        val lately = taste.topArtists(true, 10)
        if (lately.isNotEmpty()) {
            SubTitle(Lang.t("Lately you're into"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                lately.forEach { Fact(it.display.ifEmpty { it.key }) }
            }
        }
        val repeat = taste.topTracks(true, 4)
        if (repeat.isNotEmpty()) {
            SubTitle(Lang.t("On repeat"))
            repeat.forEachIndexed { index, stat ->
                val track = engine.catalog[stat.key]
                if (index > 0) Spacer(Modifier.height(10.dp))
                TrackRow(
                    track?.cover.orEmpty(),
                    track?.title ?: stat.display,
                    (if (track != null) track.leadDisplay() + "  ·  " else "") + Lang.format("{} full plays in 2 weeks", stat.recentCompletes),
                    40.dp,
                )
            }
        }
        val sound = if (taste.centroidShort.conf > 0.2f) taste.centroidShort else taste.centroidLong
        if (sound.conf > 0.2f) {
            SubTitle(Lang.t("Your vibe right now"))
            Meter(Lang.t("Energy"), sound.v[DjFeatures.ENERGY], Lang.t("laid back"), Lang.t("high energy"))
            Meter(Lang.t("Mood"), sound.v[DjFeatures.VALENCE], Lang.t("dark"), Lang.t("bright"))
            Meter(Lang.t("Danceability"), sound.v[DjFeatures.DANCE], Lang.t("low"), Lang.t("high"))
            val tags = taste.topTags(6)
            if (tags.isNotEmpty()) {
                Text(
                    Lang.t("Styles") + ": " + tags.joinToString(", "),
                    color = BrandMuted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
        }
        SubTitle(Lang.t("Habits"))
        Text(
            Lang.format("You listen most in the {}.", Lang.t(DjTaste.PART_NAMES[taste.activePart()])) + " " +
                when {
                    taste.exploreRate > 0.35 -> Lang.t("You explore new artists a lot.")
                    taste.exploreRate > 0.15 -> Lang.t("You explore new artists sometimes.")
                    else -> Lang.t("You rarely explore new artists.")
                },
            color = Color.White,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        val skipped = taste.skipProne(4)
        if (skipped.isNotEmpty()) {
            Text(
                Lang.format("You usually skip {}.", DjTaste.names(skipped)),
                color = BrandMuted,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (taste.loved.isNotEmpty() || taste.banned.isNotEmpty()) {
            Text(
                Lang.format("{} thumbs up", taste.loved.size) + " · " + Lang.format("{} thumbs down", taste.banned.size),
                color = BrandMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun SubTitle(text: String) {
    Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp, bottom = 8.dp))
}

@Composable
private fun Tile(value: String, label: String, modifier: Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(value, color = Color.White, fontFamily = AppTitle, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, color = BrandMuted, fontSize = 12.sp)
    }
}

@Composable
private fun Meter(name: String, value: Float, left: String, right: String) {
    val shown by animateFloatAsState(value.coerceIn(0f, 1f), tween(500), label = "meter")
    Column(Modifier.padding(top = 10.dp)) {
        Row {
            Text(name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("${(value * 100).toInt()}", color = BrandMuted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f))) {
            Box(
                Modifier
                    .fillMaxWidth(shown.coerceAtLeast(0.02f))
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Brush.horizontalGradient(listOf(BrandRed, BrandRedHot))),
            )
        }
        Row(Modifier.padding(top = 4.dp)) {
            Text(left, color = BrandFaint, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(right, color = BrandFaint, fontSize = 11.sp)
        }
    }
}
