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
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentDialog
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.components.PartialComposeView
import com.music.spotui.ui.components.awaitFrameStep
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.partOfRow
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.components.sway
import com.music.spotui.ui.components.switchRow
import com.music.spotui.ui.onboarding.BrandFaint
import com.music.spotui.ui.onboarding.BrandMuted
import com.music.spotui.ui.onboarding.BrandOutline
import com.music.spotui.ui.onboarding.BrandRed
import com.music.spotui.ui.onboarding.BrandRedHot
import com.music.spotui.ui.onboarding.BrandSurface
import com.music.spotui.ui.onboarding.GhostButton
import com.music.spotui.ui.onboarding.GlowButton
import com.music.spotui.ui.onboarding.pressScale
import com.music.spotui.ui.onboarding.riseIn
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.tightened
import com.music.spotui.ui.window.drawBehindSystemBars
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay

// Shared building blocks for the DJ's Compose screens: the set-up, the DJ screen and its settings.

internal val DjGreen = Color(0xFF1ED760)
internal const val GROQ_KEYS = "https://console.groq.com/keys"
private val main = Handler(Looper.getMainLooper())

/** Opens [content] full screen over [activity], in a dialog with transparent system bars. */
internal object DjScreens {
    fun open(activity: Activity, onDismiss: (() -> Unit)? = null, content: @Composable (close: () -> Unit) -> Unit): ComponentDialog {
        val dialog = ComponentDialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar)
        // Only the logo moves on these pages, so only its area is drawn again.
        val view = PartialComposeView(activity) {
            CoversWindowsBelow()
            // These dialogs are outside the app's theme, so the interface font is named here.
            ProvideTextStyle(LocalTextStyle.current.copy(fontFamily = AppSans, letterSpacing = tightened((-0.2).sp))) {
                content { runCatching { dialog.dismiss() } }
            }
        }
        dialog.setContentView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        dialog.setOnDismissListener { onDismiss?.invoke() }
        dialog.window?.let { window ->
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            window.drawBehindSystemBars()
        }
        dialog.show()
        return dialog
    }
}

// ---- the DJ logo ------------------------------------------------------------------------------

/**
 * The Spotishit DJ logo, a glowing ring crossed by an S-shaped curve, drawn with [DjArt.ring]
 * over a soft red halo. [light] is 0.48 at rest, about 0.76 while the DJ plays and 1 while it
 * speaks; the strands move faster and the halo brightens as it rises. With [onClick] the logo is
 * a button described by [label].
 */
@Composable
internal fun DjLogo(
    size: Dp,
    light: Float,
    modifier: Modifier = Modifier,
    label: String = "",
    onClick: (() -> Unit)? = null,
) {
    val shown = animateFloatAsState(light, tween(320), label = "dj-logo-light")
    val speed by rememberUpdatedState(0.5f + 1.7f * shown.value)
    val phase = remember { mutableFloatStateOf(1.2f) }
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        // One full period of the curve's two sine terms, so the motion has no jump when it wraps.
        val period = (Math.PI * 20).toFloat()
        var last = 0L
        while (true) {
            if (!com.music.spotui.lyrics.SpicyPerformance.analyze()) {
                last = 0L
                com.music.spotui.ui.components.awaitVisible()
                continue
            }
            awaitFrameStep { now ->
                if (last != 0L) phase.floatValue = (phase.floatValue + (now - last) / 1_000_000_000f * speed) % period
                last = now
            }
        }
    }
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val interaction = remember { MutableInteractionSource() }
    var base = modifier.size(size)
    if (onClick != null) {
        base = base
            .pressScale(interaction, 0.93f)
            .clip(CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = label
            }
    }
    Canvas(base.redrawnAlone()) {
        val half = this.size.minDimension / 2f
        val glow = shown.value
        drawCircle(
            brush = Brush.radialGradient(
                0f to Color(0xFFF23851).copy(alpha = 0.85f * glow),
                0.44f to Color(0xFFDF2241).copy(alpha = 0.45f * glow),
                1f to Color.Transparent,
                center = center,
                radius = half,
            ),
            radius = half,
        )
        drawIntoCanvas { canvas ->
            DjArt.ring(canvas.nativeCanvas, paint, center.x, center.y, half * 0.56f, phase.floatValue, glow, DjArt.RED)
        }
    }
}

// ---- speech -----------------------------------------------------------------------------------

/**
 * Reads short lines aloud with the DJ's chosen voice. Only the newest line plays: a line still
 * being prepared when another is asked for is dropped. While [muted], lines are skipped unless
 * they are forced (voice previews).
 */
internal class DjNarrator(private val engine: DjEngine, private val context: Context) {
    var muted by mutableStateOf(false)
    var speaking by mutableStateOf(false)
        private set
    private val ticket = AtomicInteger()

    fun say(line: String, force: Boolean = false, onDone: () -> Unit = {}) {
        if (muted && !force) {
            onDone()
            return
        }
        val mine = ticket.incrementAndGet()
        Thread({
            if (mine != ticket.get()) {
                main.post(onDone)
                return@Thread
            }
            val out = java.io.File(engine.store.file("voice"), "say_" + mine + ".wav")
            val ok = DjVoice.render(context, engine.settings, line, out)
            main.post {
                if (!ok || mine != ticket.get() || (muted && !force)) {
                    out.delete()
                    onDone()
                } else {
                    speaking = true
                    DjVoice.play(out) {
                        out.delete()
                        if (mine == ticket.get()) speaking = false
                        onDone()
                    }
                }
            }
        }, "dj-say").start()
    }

    fun hush() {
        ticket.incrementAndGet()
        if (speaking) DjVoice.stopNow()
        speaking = false
    }
}

@Composable
internal fun rememberNarrator(engine: DjEngine): DjNarrator {
    val context = LocalContext.current.applicationContext
    val narrator = remember { DjNarrator(engine, context) }
    DisposableEffect(Unit) { onDispose { narrator.hush() } }
    return narrator
}

/**
 * The voice pack download, shared by every open screen and kept going when a screen closes:
 * [progress] is null while idle, else 0..1; [failed] is set when the last attempt failed.
 */
internal object VoiceDownload {
    val progress = mutableStateOf<Float?>(null)
    val failed = mutableStateOf(false)

    fun start(context: Context, engine: DjEngine, done: () -> Unit) {
        if (progress.value != null) return
        val app = context.applicationContext
        progress.value = 0f
        failed.value = false
        Thread({
            val ok = runCatching {
                DjVoicePack.download(app) { got, total ->
                    val fraction = got.toFloat() / total.coerceAtLeast(1L)
                    main.post { progress.value = fraction.coerceIn(0f, 1f) }
                }
            }.onFailure { android.util.Log.w(DjSource.TAG, "DJ voice pack download failed", it) }.isSuccess
            main.post {
                progress.value = null
                failed.value = !ok
                if (ok) {
                    engine.voiceChanged()
                    done()
                }
            }
        }, "dj-voice-download").start()
    }
}

// ---- voice panel ------------------------------------------------------------------------------

/** One phone text-to-speech voice offered as a chip. */
internal data class PhoneVoiceOption(val name: String, val label: String)

/**
 * Lists the phone's installed voices for the device language (all languages when it has none),
 * best quality first, at most [limit], labelled by region and number, such as "US 2".
 */
private fun phoneVoiceOptions(context: Context, limit: Int = 12): List<PhoneVoiceOption> {
    val all = runCatching { DjPhoneVoice.voices(context) }.getOrDefault(emptyList())
    val language = java.util.Locale.getDefault().language
    val local = all.filter { it.locale.language == language }.ifEmpty { all }
    val sorted = local.sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }.thenBy { it.name }).take(limit)
    val counts = HashMap<String, Int>()
    return sorted.map { voice ->
        val region = voice.locale.country.ifEmpty { voice.locale.language.uppercase(java.util.Locale.ROOT) }
        val n = (counts[region] ?: 0) + 1
        counts[region] = n
        PhoneVoiceOption(voice.name, "$region $n")
    }
}

private sealed interface OnlineState {
    data object Idle : OnlineState
    data object Checking : OnlineState
    data object Ok : OnlineState
    data class Failed(val reason: String) : OnlineState
}

/**
 * Chooses the DJ's voice: the online Gemini voice (with the listener's own Gemini API key), the
 * on-device Supertonic voice (downloaded here, also the online voice's offline backup), or the
 * phone's text-to-speech, each with its own voices to pick. Tapping a voice saves it and plays a
 * short preview.
 */
@Composable
internal fun DjVoicePanel(engine: DjEngine, narrator: DjNarrator, previewLine: () -> String, showCredit: Boolean) {
    val context = LocalContext.current
    val settings = engine.settings
    val onDevicePossible = remember { DjVoicePack.runtimeClassesPresent() && DjVoicePack.abi() != null }
    var installed by remember { mutableStateOf(DjOfflineVoice.isAvailable(context)) }
    var choice by remember {
        mutableIntStateOf(settings.voiceEngine().let { if (it == DjSettings.ENGINE_ON_DEVICE && !onDevicePossible) DjSettings.ENGINE_PHONE else it })
    }
    var phoneVoice by remember { mutableStateOf(settings.phoneVoice()) }
    var onlineReady by remember { mutableStateOf(settings.hasTtsKey()) }
    var previewing by remember { mutableStateOf(false) }

    fun preview() {
        if (previewing) return
        previewing = true
        narrator.say(previewLine(), force = true) { previewing = false }
    }
    fun choose(value: Int) {
        choice = value
        if (settings.voiceEngine() != value) {
            settings.put("voiceEngine", value)
            engine.voiceChanged()
        }
    }

    val size = remember { DjVoicePack.voiceDownloadSize(context.applicationContext) }
    Column(Modifier.fillMaxWidth()) {
        ChoiceCard(
            title = Lang.t("Gemini voice"),
            detail = Lang.t("Gemini 3.8 Flash TTS · free key, needs internet"),
            badge = Lang.t("Best"),
            selected = choice == DjSettings.ENGINE_ONLINE,
            glyph = "✧",
            onClick = { choose(DjSettings.ENGINE_ONLINE) },
        )
        Spacer(Modifier.height(10.dp))
        if (onDevicePossible) {
            ChoiceCard(
                title = Lang.t("Offline AI voice"),
                detail = if (installed) Lang.t("Supertonic on your phone · 10 voices") else Lang.t("Supertonic on your phone · one-time") + " " + megabytes(size),
                badge = null,
                selected = choice == DjSettings.ENGINE_ON_DEVICE,
                glyph = "✦",
                onClick = { choose(DjSettings.ENGINE_ON_DEVICE) },
            )
            Spacer(Modifier.height(10.dp))
        }
        ChoiceCard(
            title = Lang.t("Phone voice"),
            detail = Lang.t("Your phone's own speech · no download"),
            badge = null,
            selected = choice == DjSettings.ENGINE_PHONE,
            glyph = "◉",
            onClick = { choose(DjSettings.ENGINE_PHONE) },
        )
        AnimatedContent(
            targetState = choice,
            transitionSpec = { fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(120)) },
            label = "dj-voice-engine",
        ) { shown ->
            Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                when (shown) {
                    DjSettings.ENGINE_ONLINE -> {
                        OnlinePanel(engine, previewing, onReady = { onlineReady = it }, onVoice = { preview() })
                        if (onDevicePossible) {
                            Spacer(Modifier.height(16.dp))
                            PanelLabel(Lang.t("Offline backup"))
                            if (installed) {
                                SmallNote(
                                    Lang.t("Without internet, or if Gemini doesn't answer, I use Supertonic") + " (" +
                                        DjOfflineVoice.NAMES[settings.localVoice()] + ").",
                                )
                            } else {
                                SupertonicPart(
                                    engine,
                                    previewing,
                                    showCredit = false,
                                    backup = true,
                                    onInstalled = { installed = true },
                                    onVoice = { preview() },
                                )
                            }
                        }
                    }
                    DjSettings.ENGINE_ON_DEVICE -> SupertonicPart(
                        engine,
                        previewing,
                        showCredit = showCredit,
                        backup = false,
                        onInstalled = {
                            installed = true
                            if (choice == DjSettings.ENGINE_ON_DEVICE) preview()
                        },
                        onVoice = { preview() },
                    )
                    else -> PhonePanel(phoneVoice, previewing) { name ->
                        phoneVoice = name
                        if (settings.phoneVoice() != name) {
                            settings.put("phoneVoice", name)
                            engine.voiceChanged()
                        }
                        preview()
                    }
                }
            }
        }
        val canHear = when (choice) {
            DjSettings.ENGINE_ON_DEVICE -> installed
            DjSettings.ENGINE_ONLINE -> onlineReady
            else -> true
        }
        if (canHear) {
            Spacer(Modifier.height(14.dp))
            GhostButton(
                if (previewing) Lang.t("Warming up my voice…") else Lang.t("Hear me"),
                { preview() },
                leading = if (previewing) ({ SpeakingBars(Color.White) }) else null,
            )
        }
    }
}

/**
 * The Supertonic voice: its download, then its ten voices. As the online voice's [backup] it
 * offers only the download.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SupertonicPart(
    engine: DjEngine,
    previewing: Boolean,
    showCredit: Boolean,
    backup: Boolean,
    onInstalled: () -> Unit,
    onVoice: () -> Unit,
) {
    val context = LocalContext.current
    val settings = engine.settings
    var installed by remember { mutableStateOf(DjOfflineVoice.isAvailable(context)) }
    var localVoice by remember { mutableIntStateOf(settings.localVoice()) }
    val downloadProgress by VoiceDownload.progress
    val downloadFailed by VoiceDownload.failed
    val size = remember { DjVoicePack.voiceDownloadSize(context.applicationContext) }
    when {
        installed -> {
            PanelLabel(Lang.t("Tap a voice to hear it"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DjOfflineVoice.NAMES.forEachIndexed { index, voiceName ->
                    VoiceChip(voiceName, index == localVoice, speaking = previewing && index == localVoice) {
                        localVoice = index
                        if (settings.localVoice() != index) {
                            settings.put("localVoice", index)
                            engine.voiceChanged()
                        }
                        onVoice()
                    }
                }
            }
            if (showCredit) {
                Spacer(Modifier.height(12.dp))
                // The model's licence (OpenRAIL-M) asks that its use restrictions reach users and
                // that generated speech is identified as machine generated.
                SmallNote(
                    Lang.t("Voice model: Supertonic 3 by Supertone Inc., under the OpenRAIL-M licence, which does not allow some uses (for example impersonating people). DJ speech is machine generated."),
                )
            }
        }
        downloadProgress != null -> DownloadBar(downloadProgress ?: 0f)
        else -> {
            val startDownload: () -> Unit = {
                VoiceDownload.start(context, engine) {
                    installed = DjOfflineVoice.isAvailable(context)
                    if (installed) onInstalled()
                }
            }
            if (backup) {
                SmallNote(Lang.t("Download Supertonic so I can still talk without internet."))
                Spacer(Modifier.height(10.dp))
                GhostButton(
                    (if (downloadFailed) Lang.t("Try the download again") else Lang.t("Download Supertonic")) + " · " + megabytes(size),
                    startDownload,
                )
            } else {
                GlowButton(
                    text = if (downloadFailed) Lang.t("Try the download again") else Lang.t("Download the AI voice"),
                    onClick = startDownload,
                )
            }
            if (downloadFailed) {
                Spacer(Modifier.height(8.dp))
                Text(Lang.t("The download didn't finish. Check your connection and try again."), color = BrandRedHot, fontSize = 12.5.sp)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhonePanel(selected: String, previewing: Boolean, onVoice: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    var options by remember { mutableStateOf<List<PhoneVoiceOption>?>(null) }
    LaunchedEffect(Unit) {
        Thread({
            val found = phoneVoiceOptions(context)
            main.post { options = found }
        }, "dj-phone-voices").start()
    }
    PanelLabel(Lang.t("Tap a voice to hear it"))
    val list = options
    if (list == null) {
        SmallNote(Lang.t("Looking for your phone's voices…"))
        return
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        VoiceChip(Lang.t("Default"), selected.isEmpty(), speaking = previewing && selected.isEmpty()) { onVoice("") }
        list.forEach { option ->
            VoiceChip(option.label, option.name == selected, speaking = previewing && option.name == selected) { onVoice(option.name) }
        }
    }
    if (list.isEmpty()) {
        Spacer(Modifier.height(8.dp))
        SmallNote(Lang.t("Only the default voice is installed. More voices can be added in your phone's text-to-speech settings."))
    }
}

/**
 * The online Gemini voice: the key steps (Google AI Studio), then the 30 Gemini voices and the
 * choice between Flash and the faster Flash-Lite model.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnlinePanel(engine: DjEngine, previewing: Boolean, onReady: (Boolean) -> Unit, onVoice: () -> Unit) {
    val context = LocalContext.current
    val settings = engine.settings
    var key by remember { mutableStateOf("") }
    var state by remember { mutableStateOf<OnlineState>(if (settings.hasTtsKey()) OnlineState.Ok else OnlineState.Idle) }
    var voice by remember { mutableStateOf(settings.ttsVoice()) }
    var model by remember { mutableStateOf(settings.ttsModel()) }

    fun connect() {
        val value = key.trim()
        if (value.isEmpty()) return
        state = OnlineState.Checking
        Thread({
            val problem = DjGeminiTts.check(value)
            main.post {
                if (problem != null) {
                    state = OnlineState.Failed(problem)
                } else if (!settings.setTtsKey(value)) {
                    state = OnlineState.Failed(Lang.t("Couldn't store the key on this phone. Try again."))
                } else {
                    key = ""
                    state = OnlineState.Ok
                    onReady(true)
                    engine.voiceChanged()
                    onVoice()
                }
            }
        }, "dj-gemini-check").start()
    }

    if (state == OnlineState.Ok) {
        ConnectedRow(Lang.t("Gemini connected"), model, onChange = { state = OnlineState.Idle })
        Spacer(Modifier.height(14.dp))
        Segmented(
            options = listOf(0 to Lang.t("Flash"), 1 to Lang.t("Flash-Lite · faster")),
            selected = if (model == DjSettings.LITE_TTS_MODEL) 1 else 0,
        ) { which ->
            model = if (which == 1) DjSettings.LITE_TTS_MODEL else DjSettings.DEFAULT_TTS_MODEL
            settings.put("ttsModel", model)
            engine.voiceChanged()
        }
        Spacer(Modifier.height(14.dp))
        PanelLabel(Lang.t("Tap a voice to hear it"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DjGeminiTts.VOICES.forEach { (name, look) ->
                VoiceChip("$name · " + Lang.t(look), name == voice, speaking = previewing && name == voice) {
                    voice = name
                    settings.put("ttsVoice", name)
                    engine.voiceChanged()
                    onVoice()
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SmallNote(Lang.t("The DJ's lines are sent to the Gemini API to be spoken."))
    } else {
        KeySetupSteps(
            openStep = Lang.t("Open Google AI Studio and sign in. It's free."),
            url = DjGeminiTts.KEYS_PAGE,
            onPaste = { key = it },
        )
        SecretField(key, if (settings.hasTtsKey()) Lang.t("Saved · paste a new key to replace it") else Lang.t("Gemini API key")) {
            key = it
            if (state is OnlineState.Failed) state = OnlineState.Idle
        }
        StatusLine(
            when (val s = state) {
                is OnlineState.Failed -> Lang.t("That didn't work") + " · " + s.reason
                OnlineState.Checking -> Lang.t("Checking the key…")
                else -> null
            },
            error = state is OnlineState.Failed,
        )
        if (key.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            GlowButton(
                if (state == OnlineState.Checking) Lang.t("Checking…") else Lang.t("Connect"),
                { connect() },
                enabled = state != OnlineState.Checking,
            )
        }
    }
}

// ---- AI panel ---------------------------------------------------------------------------------

/** The state of the AI provider key check. */
internal sealed interface KeyCheck {
    data object Idle : KeyCheck
    data object Checking : KeyCheck
    data class Ok(val model: String, val note: String = "") : KeyCheck
    data class Failed(val reason: String) : KeyCheck
}

/**
 * Connects the DJ to an AI provider: the free Groq steps and a key field, plus an Advanced part
 * for any OpenAI-compatible endpoint and its models. Models are read from the provider's model
 * list and chosen automatically; picking one by hand pins it. [onCheck] reports each new state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DjBrainPanel(engine: DjEngine, check: KeyCheck, onCheck: (KeyCheck) -> Unit, showPrivacy: Boolean = true) {
    val context = LocalContext.current
    val settings = engine.settings
    var key by remember { mutableStateOf("") }
    var advanced by remember { mutableStateOf(false) }
    var endpoint by remember { mutableStateOf(settings.base()) }
    var model by remember { mutableStateOf(settings.model()) }
    var fast by remember { mutableStateOf(settings.prefsFast()) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var finding by remember { mutableStateOf(false) }
    val groq = endpoint.contains("api.groq.com")

    fun saveEndpoint() {
        val value = endpoint.trim().ifEmpty { DjSettings.DEFAULT_BASE }
        if (value != settings.base()) {
            settings.put("base", value)
            DjLlm.MISSING.clear()
        }
    }
    fun connect(newKey: String?) {
        saveEndpoint()
        onCheck(KeyCheck.Checking)
        Thread({
            val result = DjModels.connect(settings, newKey)
            main.post {
                if (result.ok) {
                    key = ""
                    model = settings.model()
                    fast = settings.prefsFast()
                    if (result.models.isNotEmpty()) models = result.models
                    onCheck(KeyCheck.Ok(settings.model(), result.message))
                    engine.refreshAll()
                } else {
                    onCheck(KeyCheck.Failed(result.message))
                }
            }
        }, "dj-ai-connect").start()
    }
    fun findModels() {
        saveEndpoint()
        finding = true
        Thread({
            val found = runCatching { DjModels.chatModels(DjLlm(settings).models()) }.getOrNull()
            main.post {
                finding = false
                if (found != null) models = found
            }
        }, "dj-ai-models").start()
    }
    fun pin(main: String, fastModel: String) {
        model = main
        fast = fastModel
        settings.put("model", main)
        settings.put("fastModel", fastModel)
        settings.put("modelsPinned", true)
        DjLlm.MISSING.clear()
    }

    Column(Modifier.fillMaxWidth()) {
        if (check is KeyCheck.Ok) {
            ConnectedRow(Lang.t("Connected"), check.model, onChange = { onCheck(KeyCheck.Idle) })
            if (check.note.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                SmallNote(Lang.t(check.note))
            }
        } else {
            if (groq) {
                KeySetupSteps(
                    openStep = Lang.t("Open Groq and sign in. It's free."),
                    url = GROQ_KEYS,
                    onPaste = { key = it },
                )
            }
            SecretField(key, if (settings.hasKey()) Lang.t("Saved · paste a new key to replace it") else Lang.t("Your API key")) {
                key = it
                if (check is KeyCheck.Failed) onCheck(KeyCheck.Idle)
            }
            StatusLine(
                when (check) {
                    is KeyCheck.Failed -> Lang.t("That didn't work") + " · " + Lang.t(check.reason)
                    KeyCheck.Checking -> Lang.t("Connecting…")
                    else -> null
                },
                error = check is KeyCheck.Failed,
            )
            if (key.isNotBlank() || (settings.hasKey() && check !is KeyCheck.Checking) || !groq) {
                Spacer(Modifier.height(12.dp))
                GlowButton(
                    if (check == KeyCheck.Checking) Lang.t("Connecting…") else Lang.t("Connect"),
                    { connect(key.trim().ifEmpty { null }) },
                    enabled = check != KeyCheck.Checking,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Disclosure(Lang.t("Advanced"), advanced) { advanced = !advanced }
        AnimatedVisibility(
            visible = advanced,
            enter = expandVertically(spring(dampingRatio = 1f, stiffness = 400f)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(120)),
        ) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                SmallNote(Lang.t("Any OpenAI-compatible endpoint works. Spotishit reads its model list and picks models for you."))
                Spacer(Modifier.height(10.dp))
                PlainField(endpoint, Lang.t("Endpoint"), DjSettings.DEFAULT_BASE) {
                    endpoint = it
                }
                if (!groq) {
                    Spacer(Modifier.height(6.dp))
                    MiniAction(Lang.t("Use Groq")) { endpoint = DjSettings.DEFAULT_BASE }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PanelLabel(Lang.t("Main model"), Modifier.weight(1f))
                    MiniAction(if (finding) Lang.t("Looking…") else Lang.t("Find models")) { if (!finding) findModels() }
                }
                PlainField(model, Lang.t("Main model"), "") {
                    model = it
                    if (it.isNotBlank()) pin(it.trim(), fast)
                }
                ModelChipList(models, model) { pin(it, fast) }
                Spacer(Modifier.height(12.dp))
                PanelLabel(Lang.t("Fast model for DJ talk"))
                PlainField(fast, Lang.t("Same as the main model"), "") {
                    fast = it
                    pin(model, it.trim())
                }
                ModelChipList(models, fast) { pin(model, it) }
                if (settings.modelsPinned()) {
                    Spacer(Modifier.height(8.dp))
                    MiniAction(Lang.t("Pick models for me")) {
                        settings.put("modelsPinned", false)
                        connect(null)
                    }
                }
            }
        }
        if (showPrivacy) {
            Spacer(Modifier.height(10.dp))
            SmallNote(Lang.t("Only a short summary of your taste is sent to the AI provider."))
        }
    }
}

@Composable
private fun KeySetupSteps(openStep: String, url: String, onPaste: (String) -> Unit) {
    val context = LocalContext.current
    HowToRow(1, openStep, Lang.t("Open")) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    Spacer(Modifier.height(8.dp))
    HowToRow(2, Lang.t("Create an API key and paste it here."), Lang.t("Paste")) {
        clipboardText(context)?.let(onPaste)
    }
    Spacer(Modifier.height(12.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelChipList(models: List<String>, selected: String, onPick: (String) -> Unit) {
    if (models.isEmpty()) return
    Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        models.forEach { id -> ModelChip(id, id == selected) { onPick(id) } }
    }
}

// ---- pieces -----------------------------------------------------------------------------------

internal fun megabytes(bytes: Long): String = String.format(java.util.Locale.US, "%.0f MB", bytes / 1_048_576.0)

internal fun clipboardText(context: Context): String? =
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
        ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

/**
 * A step title that always stays on one line: long titles and translations shrink to fit
 * instead of wrapping. The optional [subtitle] sits below it.
 */
@Composable
internal fun Heading(title: String, subtitle: String?) {
    Spacer(Modifier.height(10.dp))
    BasicText(
        title,
        maxLines = 1,
        autoSize = shrinkingFrom(28.sp, 16.sp, step = 1.sp),
        style = TextStyle(
            color = Color.White,
            fontFamily = AppTitle,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center,
        ),
        modifier = Modifier.fillMaxWidth().riseIn(40),
    )
    if (!subtitle.isNullOrEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text(
            subtitle,
            color = BrandMuted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().riseIn(110),
        )
    }
}

/**
 * What the DJ says, typed out a few letters at a time in a rounded bubble, like a message
 * arriving. The bubble keeps the full text's size from the start, so nothing below it moves.
 */
@Composable
internal fun SpeechBubble(text: String, startDelayMs: Int) {
    val shown = remember(text) { mutableIntStateOf(0) }
    LaunchedEffect(text) {
        delay(startDelayMs.toLong())
        while (shown.intValue < text.length) {
            shown.intValue = (shown.intValue + 2).coerceAtMost(text.length)
            delay(22)
        }
    }
    val shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomEnd = 22.dp, bottomStart = 6.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .riseIn(startDelayMs - 200)
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF3A1220), BrandSurface)))
            .border(1.dp, BrandOutline, shape)
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        // The invisible full text reserves the bubble's final size.
        Text(text, color = Color.Transparent, fontSize = 16.sp, lineHeight = 23.sp)
        // Only the full text has a translation, so the part shown so far is not looked up.
        Text(Lang.name(text.take(shown.intValue)), color = Color.White, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun Fact(text: String) {
    Text(
        text,
        color = BrandMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** A large selectable card in the style of the welcome flow's mode cards. */
@Composable
internal fun ChoiceCard(
    title: String,
    detail: String,
    badge: String?,
    selected: Boolean,
    glyph: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val light by animateFloatAsState(if (selected) 1f else 0f, tween(280), label = "choice-light")
    val shape = RoundedCornerShape(22.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interaction, 0.97f)
            .clip(shape)
            .background(lerp(BrandSurface.copy(alpha = 0.78f), Color(0xFF34101A), light))
            .border(1.5.dp, lerp(BrandOutline, BrandRedHot, light), shape)
            .choice(selected)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(lerp(Color.White.copy(alpha = 0.06f), BrandRed, light)),
        ) {
            Text(glyph, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (badge != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        badge.uppercase(java.util.Locale.ROOT),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.5.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(BrandRed)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(detail, color = BrandMuted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .border(2.dp, lerp(Color.White.copy(alpha = 0.3f), BrandRedHot, light), CircleShape)
                .padding(5.dp)
                .clip(CircleShape)
                .background(BrandRedHot.copy(alpha = light)),
        )
    }
}

/** One voice in a voice list; the chosen voice shows small moving bars while it speaks. */
@Composable
internal fun VoiceChip(name: String, selected: Boolean, speaking: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(40.dp)
            .clip(shape)
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.08f))
            .border(1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.14f), shape)
            .choice(selected)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        if (speaking) {
            SpeakingBars(if (selected) Color(0xFF111111) else Color.White)
            Spacer(Modifier.width(8.dp))
        }
        Text(name, color = if (selected) Color(0xFF111111) else Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun ModelChip(id: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Text(
        id,
        color = if (selected) Color(0xFF111111) else Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.07f))
            .border(1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.12f), shape)
            .choice(selected)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    )
}

@Composable
internal fun SpeakingBars(color: Color) {
    val clock = rememberStepClock()
    // Drawn in a single Canvas so speaking-bar motion runs in the Draw phase with zero recomposition.
    Canvas(Modifier.size(width = 13.dp, height = 14.dp).redrawnAlone(room = 1.dp)) {
        val barW = 3.dp.toPx()
        val gap = 2.dp.toPx()
        val corner = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx())
        val phase = clock?.sway(700)
        for (i in 0 until 3) {
            val level = if (phase != null) 0.35f + 0.65f * ((phase + i * 0.33f) % 1f) else if (i == 1) 0.85f else 0.55f
            val h = size.height * level
            drawRoundRect(
                color = color,
                topLeft = Offset(i * (barW + gap), (size.height - h) / 2f),
                size = androidx.compose.ui.geometry.Size(barW, h),
                cornerRadius = corner,
            )
        }
    }
}

@Composable
internal fun DownloadBar(progress: Float) {
    val shown by animateFloatAsState(progress, tween(400), label = "download")
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Lang.t("Downloading my voice"), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("${(progress * 100).toInt()}%", color = BrandMuted, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f))) {
            Box(
                Modifier
                    .fillMaxWidth(shown.coerceIn(0.02f, 1f))
                    .height(8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Brush.horizontalGradient(listOf(BrandRed, BrandRedHot))),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(Lang.t("You can keep going. It finishes in the background."), color = BrandFaint, fontSize = 12.sp)
    }
}

@Composable
internal fun HowToRow(number: Int, text: String, action: String?, onAction: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(BrandSurface.copy(alpha = 0.6f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(28.dp).clip(CircleShape).background(BrandRed)) {
            Text("$number", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.width(12.dp))
        Text(text, color = Color.White, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
        if (action != null) {
            Spacer(Modifier.width(8.dp))
            MiniAction(action, onAction)
        }
    }
}

/** A small outlined pill button. */
@Composable
internal fun MiniAction(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .border(1.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
internal fun ToggleRow(title: String, checked: Boolean, enabled: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .switchRow(checked)
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(vertical = 8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (enabled) Color.White else BrandFaint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            if (detail != null) {
                Text(detail, color = BrandFaint, fontSize = 12.5.sp, lineHeight = 17.sp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            modifier = Modifier.partOfRow(),
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = BrandRed,
                uncheckedThumbColor = Color.White.copy(alpha = 0.8f),
                uncheckedTrackColor = Color.White.copy(alpha = 0.12f),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
internal fun ConnectedRow(title: String, detail: String, onChange: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(DjGreen.copy(alpha = 0.12f))
            .border(1.dp, DjGreen.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text("✓", color = DjGreen, fontSize = 20.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
            if (detail.isNotEmpty()) Text(detail, color = BrandMuted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            Lang.t("Change"),
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onChange).padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
internal fun PanelLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, color = BrandMuted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = modifier.padding(bottom = 8.dp))
}

@Composable
internal fun SmallNote(text: String) {
    Text(text, color = BrandFaint, fontSize = 12.sp, lineHeight = 17.sp)
}

@Composable
private fun StatusLine(text: String?, error: Boolean) {
    AnimatedVisibility(visible = text != null) {
        Text(
            text.orEmpty(),
            color = if (error) BrandRedHot else BrandMuted,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** A row that opens or closes a part below it, with a turning arrow. */
@Composable
internal fun Disclosure(title: String, open: Boolean, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(220), label = "disclosure")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
    ) {
        Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, tint = BrandMuted, modifier = Modifier.size(22.dp).rotate(turn))
    }
}

@Composable
internal fun SecretField(value: String, hint: String, onChange: (String) -> Unit) {
    FieldBox(value.isNotEmpty()) {
        if (value.isEmpty()) Text(hint, color = BrandFaint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontFamily = AppSans, fontSize = 15.sp),
            cursorBrush = SolidColor(BrandRedHot),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun PlainField(value: String, hint: String, fallback: String, onChange: (String) -> Unit) {
    FieldBox(value.isNotEmpty()) {
        if (value.isEmpty()) Text(hint.ifEmpty { fallback }, color = BrandFaint, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontFamily = AppSans, fontSize = 14.sp),
            cursorBrush = SolidColor(BrandRedHot),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FieldBox(filled: Boolean, content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(BrandSurface.copy(alpha = 0.85f))
            .border(1.dp, if (filled) BrandRedHot.copy(alpha = 0.6f) else BrandOutline, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp),
    ) { content() }
}

/** A rounded panel that groups one part of a DJ screen. */
@Composable
internal fun DjCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(BrandSurface.copy(alpha = 0.72f))
            .border(1.dp, BrandOutline.copy(alpha = 0.8f), RoundedCornerShape(24.dp))
            .padding(18.dp),
    ) { content() }
}

/** A small capitalised label above a group on a DJ screen. */
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(java.util.Locale.getDefault()),
        color = BrandFaint,
        fontSize = 12.sp,
        fontWeight = FontWeight.Black,
        letterSpacing = 1.2.sp,
        modifier = modifier.padding(start = 6.dp, top = 22.dp, bottom = 10.dp),
    )
}

/** Fills the space behind a DJ screen: [com.music.spotui.ui.onboarding.SignatureBackdrop]. */
@Composable
internal fun DjBackdrop(intensity: Float) {
    Box(Modifier.fillMaxSize()) { com.music.spotui.ui.onboarding.SignatureBackdrop(intensity = intensity) }
}
