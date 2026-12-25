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
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandOutline
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.onboarding.BrandSurface
import com.music.spotui.ui.onboarding.FitOrScroll
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.OnboardingFrame
import com.music.spotui.ui.onboarding.SignatureBackdrop
import com.music.spotui.ui.onboarding.StepDots
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import kotlinx.coroutines.delay

/**
 * A guided set-up for the DJ in the look of the welcome flow: the DJ introduces itself, the
 * listener picks its voice, tells it what to call them, connects an AI provider key so the DJ
 * can write its own lines and suggest new songs, and chooses how often it talks. The DJ reads
 * each step's line aloud with the chosen voice. Every step can be skipped, and every choice stays
 * available in the DJ's settings.
 *
 * It opens once, the first time the DJ screen opens ([shouldShow]), and again from the DJ's
 * settings.
 */
object DjSetup {
    private const val DONE_KEY = "setupDone"

    /** True until the set-up was finished or put off once. */
    @JvmStatic
    fun shouldShow(context: Context): Boolean =
        !context.getSharedPreferences("spotishit_dj", 0).getBoolean(DONE_KEY, false)

    /**
     * Opens the set-up over [activity]. [onStart] runs when the listener finishes with "Start the
     * DJ"; [onClosed] runs whenever the set-up closes.
     */
    @JvmStatic
    fun show(activity: Activity, onStart: Runnable?, onClosed: Runnable?) {
        val engine = DjEngine.get(activity)
        DjScreens.open(activity, onDismiss = { onClosed?.run() }) { close ->
            DjSetupScreen(
                engine = engine,
                onClose = { start ->
                    engine.settings.put(DONE_KEY, true)
                    close()
                    if (start) onStart?.run()
                },
            )
        }
    }
}

private enum class SetupStep { HELLO, VOICE, NAME, BRAIN, STYLE, READY }

/** What the DJ offers on the first step. */
private const val HELLO = "I pick songs I think you'll love, tell you why, and keep the mix going. Give me a minute to get ready?"

/** The DJ's greeting on the first step as it is spoken; the voices speak English. */
private fun helloLine(name: String): String = (if (name.isNotEmpty()) "Hey $name! " else "Hey! ") + HELLO

/** The greeting as its bubble shows it, in the language of the app. */
private fun helloText(name: String): String =
    (if (name.isNotEmpty()) Lang.format("Hey {}!", name) else Lang.t("Hey!")) + " " + Lang.t(HELLO)

/** The DJ's last line as it is spoken. */
private fun readyLine(name: String): String =
    "Ready when you are" + (if (name.isNotEmpty()) ", $name" else "") + ". Let's find something good."

/** The last line as its bubble shows it. */
private fun readyText(name: String): String =
    if (name.isNotEmpty()) {
        Lang.format("Ready when you are, {}. Let's find something good.", name)
    } else {
        Lang.t("Ready when you are. Let's find something good.")
    }

@Composable
private fun DjSetupScreen(engine: DjEngine, onClose: (start: Boolean) -> Unit) {
    val settings = engine.settings
    var step by remember { mutableStateOf(SetupStep.HELLO) }
    val steps = SetupStep.entries
    val narrator = rememberNarrator(engine)

    var keyCheck by remember { mutableStateOf<KeyCheck>(if (settings.hasKey()) KeyCheck.Ok(settings.model()) else KeyCheck.Idle) }
    var talk by remember { mutableIntStateOf(settings.talk()) }
    var pauseMusic by remember { mutableStateOf(settings.breakMode()) }
    var explicit by remember { mutableStateOf(settings.explicitOk()) }

    // Names: the greeting uses the name the DJ already knows; the name step can change it, and
    // starts with the saved name or, without one, the profile's first name.
    val helloName = remember { DjEngine.listenerName() }
    var nickname by remember { mutableStateOf(settings.nickname().ifEmpty { DjEngine.profileFirstName() }) }
    val name = nickname.trim()

    fun lineFor(shown: SetupStep): String = when (shown) {
        SetupStep.HELLO -> "[cheerful] " + helloLine(helloName)
        SetupStep.VOICE -> "[cheerful] First, pick a voice for me. Tap one to hear it."
        SetupStep.NAME -> "[friendly] Great choice! What should I call you?"
        SetupStep.BRAIN -> "[cheerful] " + (if (name.isNotEmpty()) "Nice to meet you, $name! " else "") +
            "Want me to be smarter? Paste a free AI key and I'll write my own intros."
        SetupStep.STYLE -> "[friendly] So, how much should I talk between songs?"
        SetupStep.READY -> "[excited] " + readyLine(name)
    }
    LaunchedEffect(step) {
        delay(if (step == SetupStep.HELLO) 900 else 420)
        narrator.say(lineFor(step))
    }

    fun go(next: SetupStep) {
        if (step == SetupStep.NAME) settings.put("nickname", name)
        step = next
    }

    fun finish(start: Boolean) {
        settings.put("talk", talk)
        settings.put("voice", talk != DjSettings.TALK_OFF)
        settings.put("breakMode", pauseMusic)
        settings.put("explicit", explicit)
        onClose(start)
    }

    BackHandler {
        val index = steps.indexOf(step)
        if (index <= 0) onClose(false) else step = steps[index - 1]
    }

    val hero = step == SetupStep.HELLO || step == SetupStep.READY

    Box(Modifier.fillMaxSize()) {
        SignatureBackdrop(intensity = if (hero) 1f else 0.7f)
        OnboardingFrame(
            modifier = Modifier.imePadding(),
            art = { side, height ->
                val logoSize by androidx.compose.animation.core.animateDpAsState(
                    when {
                        side -> (height * if (hero) 0.42f else 0.26f).coerceIn(64.dp, 160.dp)
                        hero -> 168.dp
                        else -> 76.dp
                    },
                    spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessLow),
                    label = "dj-logo-size",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = if (hero && !side) 28.dp else 4.dp),
                ) {
                    // The logo glows brighter and moves faster while the DJ speaks.
                    DjLogo(size = logoSize.coerceAtLeast(1.dp), light = if (narrator.speaking) 1f else if (hero) 0.76f else 0.6f)
                }
                if (!hero) {
                    StepDots(
                        count = 4,
                        current = steps.indexOf(step) - 1,
                        modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                    )
                }
            },
        ) { side, _ ->
            AnimatedContent(
                targetState = step,
                modifier = Modifier.weight(1f),
                transitionSpec = { stepMove(targetState.ordinal > initialState.ordinal) },
                label = "dj-setup-step",
            ) { shown ->
                FitOrScroll(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    centred = side,
                ) {
                    when (shown) {
                        SetupStep.HELLO -> HelloStep(
                            name = helloName,
                            onNext = { go(SetupStep.VOICE) },
                            onLater = { onClose(false) },
                        )
                        SetupStep.VOICE -> {
                            Heading(Lang.t("Pick my voice"), null)
                            Spacer(Modifier.height(18.dp))
                            DjVoicePanel(
                                engine = engine,
                                narrator = narrator,
                                previewLine = { "[cheerful] Hey" + (if (name.isNotEmpty()) " $name" else "") + ", this is how I sound." },
                                showCredit = false,
                            )
                            StepFooter(Lang.t("Next")) { go(SetupStep.NAME) }
                        }
                        SetupStep.NAME -> NameStep(
                            name = nickname,
                            profileName = DjEngine.profileFirstName(),
                            onName = { nickname = it.take(40) },
                            onNext = { go(SetupStep.BRAIN) },
                        )
                        SetupStep.BRAIN -> {
                            Heading(Lang.t("Give me a brain"), Lang.t("A free AI key gives you smarter picks and my own intros."))
                            Spacer(Modifier.height(18.dp))
                            DjBrainPanel(engine = engine, check = keyCheck, onCheck = { keyCheck = it })
                            StepFooter(if (keyCheck is KeyCheck.Ok) Lang.t("Next") else Lang.t("Skip for now"), ghost = keyCheck !is KeyCheck.Ok) {
                                go(SetupStep.STYLE)
                            }
                        }
                        SetupStep.STYLE -> StyleStep(
                            talk = talk,
                            pauseMusic = pauseMusic,
                            explicit = explicit,
                            onTalk = { talk = it },
                            onPause = { pauseMusic = it },
                            onExplicit = { explicit = it },
                            onNext = { go(SetupStep.READY) },
                        )
                        SetupStep.READY -> ReadyStep(
                            name = name,
                            voice = voiceSummary(engine),
                            smart = keyCheck is KeyCheck.Ok,
                            talk = talk,
                            onStart = { finish(true) },
                            onDone = { finish(false) },
                        )
                    }
                }
            }
        }
        // Mutes or unmutes the DJ's voice for the rest of the set-up.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 8.dp, end = 12.dp)
                .size(44.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f))
                .clickable {
                    narrator.muted = !narrator.muted
                    if (narrator.muted) narrator.hush() else narrator.say(lineFor(step))
                },
        ) {
            androidx.compose.material3.Icon(
                imageVector = if (narrator.muted) com.music.spotui.replay.compat.ReplayIcons.VolumeOff
                else com.music.spotui.replay.compat.ReplayIcons.VolumeUp,
                contentDescription = if (narrator.muted) Lang.t("Let the DJ talk") else Lang.t("Mute the DJ"),
                tint = Color.White.copy(alpha = if (narrator.muted) 0.6f else 0.95f),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** A short name for the chosen voice, for the last step's summary. */
internal fun voiceSummary(engine: DjEngine): String {
    val settings = engine.settings
    return when (settings.voiceEngine()) {
        DjSettings.ENGINE_ON_DEVICE -> if (DjOfflineVoice.isAvailable(engine.context)) DjOfflineVoice.NAMES[settings.localVoice()]
        else if (VoiceDownload.progress.value != null) Lang.t("AI voice (downloading)") else Lang.t("Phone voice")
        DjSettings.ENGINE_ONLINE -> if (settings.hasTtsKey()) settings.ttsVoice() else Lang.t("Phone voice")
        else -> Lang.t("Phone voice")
    }
}

private fun stepMove(forward: Boolean): ContentTransform {
    val direction = if (forward) 1 else -1
    return (
        slideInHorizontally(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessLow)) { it / 4 * direction } +
            fadeIn(tween(360, delayMillis = 80))
        ) togetherWith (
        slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { -it / 5 * direction } +
            fadeOut(tween(180))
        )
}

// ---- steps ------------------------------------------------------------------------------------

@Composable
private fun ColumnScope.StepFooter(label: String, ghost: Boolean = false, onClick: () -> Unit) {
    Spacer(Modifier.weight(1f))
    Spacer(Modifier.height(22.dp))
    if (ghost) GhostButton(label, onClick) else GlowButton(label, onClick)
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun ColumnScope.HelloStep(name: String, onNext: () -> Unit, onLater: () -> Unit) {
    Spacer(Modifier.height(18.dp))
    Text(
        Lang.t("Meet your DJ"),
        color = Color.White,
        fontFamily = AppTitle,
        fontSize = 34.sp,
        fontWeight = FontWeight.ExtraBold,
        modifier = Modifier.riseIn(300),
    )
    Spacer(Modifier.height(18.dp))
    SpeechBubble(text = helloText(name), startDelayMs = 700)
    Spacer(Modifier.height(18.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.riseIn(1_100)) {
        Fact(Lang.t("A voice"))
        Fact(Lang.t("A brain"))
        Fact(Lang.t("Your style"))
    }
    Spacer(Modifier.weight(1f))
    Spacer(Modifier.height(24.dp))
    GlowButton(Lang.t("Let's set it up"), onNext, modifier = Modifier.riseIn(1_300, 30.dp))
    Spacer(Modifier.height(10.dp))
    GhostButton(Lang.t("Maybe later"), onLater, modifier = Modifier.riseIn(1_400, 30.dp))
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun ColumnScope.NameStep(name: String, profileName: String, onName: (String) -> Unit, onNext: () -> Unit) {
    Heading(Lang.t("What should I call you?"), null)
    Spacer(Modifier.height(22.dp))
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(BrandSurface.copy(alpha = 0.85f))
            .border(1.5.dp, if (name.isNotBlank()) BrandRedHot.copy(alpha = 0.75f) else BrandOutline, RoundedCornerShape(20.dp))
            .clickable { runCatching { focus.requestFocus() } }
            .padding(horizontal = 18.dp),
    ) {
        if (name.isEmpty()) {
            Text(Lang.t("Your name"), color = BrandFaint, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        BasicTextField(
            value = name,
            onValueChange = onName,
            singleLine = true,
            textStyle = TextStyle(
                color = Color.White,
                fontFamily = AppSans,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
            ),
            cursorBrush = SolidColor(BrandRedHot),
            keyboardOptions = KeyboardOptions(
                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onNext() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
    }
    if (profileName.isNotEmpty() && name.trim() != profileName) {
        Spacer(Modifier.height(10.dp))
        Text(
            Lang.format("Use {}", profileName),
            color = BrandMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(50)).clickable { onName(profileName) }.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
    StepFooter(if (name.isBlank()) Lang.t("Skip") else Lang.t("That's me"), onClick = onNext)
}

@Composable
private fun ColumnScope.StyleStep(
    talk: Int,
    pauseMusic: Boolean,
    explicit: Boolean,
    onTalk: (Int) -> Unit,
    onPause: (Boolean) -> Unit,
    onExplicit: (Boolean) -> Unit,
    onNext: () -> Unit,
) {
    Heading(Lang.t("How chatty should I be?"), null)
    Spacer(Modifier.height(18.dp))
    val options = listOf(
        Triple(DjSettings.TALK_EVERY, Lang.t("Radio host"), Lang.t("A few words before every set")),
        Triple(DjSettings.TALK_SOMETIMES, Lang.t("Now and then"), Lang.t("Only when there's something to say")),
        Triple(DjSettings.TALK_OFF, Lang.t("Just the music"), Lang.t("I stay quiet and keep mixing")),
    )
    options.forEachIndexed { index, (value, title, detail) ->
        ChoiceCard(
            title = title,
            detail = detail,
            badge = null,
            selected = talk == value,
            glyph = when (value) {
                DjSettings.TALK_EVERY -> "♪♪"
                DjSettings.TALK_SOMETIMES -> "♪"
                else -> "–"
            },
            onClick = { onTalk(value) },
            modifier = Modifier.riseIn(80 + index * 70),
        )
        Spacer(Modifier.height(10.dp))
    }
    Spacer(Modifier.height(6.dp))
    ToggleRow(Lang.t("Pause the music while I talk"), pauseMusic, enabled = talk != DjSettings.TALK_OFF, onChange = onPause)
    ToggleRow(Lang.t("Explicit songs are okay"), explicit, enabled = true, onChange = onExplicit)
    StepFooter(Lang.t("Next"), onClick = onNext)
}

@Composable
private fun ColumnScope.ReadyStep(name: String, voice: String, smart: Boolean, talk: Int, onStart: () -> Unit, onDone: () -> Unit) {
    Spacer(Modifier.height(18.dp))
    Text(
        Lang.t("You're all set"),
        color = Color.White,
        fontFamily = AppTitle,
        fontSize = 34.sp,
        fontWeight = FontWeight.ExtraBold,
        modifier = Modifier.riseIn(200),
    )
    Spacer(Modifier.height(18.dp))
    SpeechBubble(text = readyText(name), startDelayMs = 500)
    Spacer(Modifier.height(18.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.riseIn(900)) {
        Fact(voice)
        Fact(if (smart) Lang.t("AI on") else Lang.t("AI off"))
        Fact(
            when (talk) {
                DjSettings.TALK_EVERY -> Lang.t("Talks every set")
                DjSettings.TALK_SOMETIMES -> Lang.t("Talks sometimes")
                else -> Lang.t("Quiet")
            },
        )
    }
    Spacer(Modifier.weight(1f))
    Spacer(Modifier.height(24.dp))
    GlowButton(Lang.t("Start the DJ"), onStart, modifier = Modifier.riseIn(1_100, 30.dp))
    Spacer(Modifier.height(10.dp))
    GhostButton(Lang.t("Done"), onDone, modifier = Modifier.riseIn(1_200, 30.dp))
    Spacer(Modifier.height(20.dp))
}
