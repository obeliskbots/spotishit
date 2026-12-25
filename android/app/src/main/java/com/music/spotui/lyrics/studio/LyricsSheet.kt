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

package com.music.spotui.lyrics.studio

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.lyrics.LyricsTrackOffsets
import com.music.spotui.lyrics.LyricsTranslator
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LyricsMoreSources
import com.music.spotui.stream.SettingsGlyphs
import com.music.spotui.ui.components.rememberSecondTap
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.window.DialogNavigationButtonsOver
import com.music.spotui.vibes.BarButton
import com.music.spotui.vibes.ChoiceRow
import com.music.spotui.vibes.ChoiceTile
import com.music.spotui.vibes.Kit
import com.music.spotui.vibes.KitSliderTrack
import com.music.spotui.vibes.KitSwitch
import com.music.spotui.vibes.KitText
import com.music.spotui.vibes.Segmented
import com.music.spotui.vibes.drawChevron
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

/*
 * The lyrics settings sheet. It uses the fixed true-black palette and the row styles of the
 * Settings screens (SettingsKit, and its Compose form in vibes/CustomizeKit), whose layout
 * follows the settings of BitChord (GPL-3.0, credited in NOTICE.md); the code is Spotishit's
 * own. Both lyrics styles, Studio and Classic, open this sheet. Its first page begins with the
 * choice between them and goes on with the options of the chosen one: for Studio a live sample of
 * the lyrics, the Quick looks and the text size, for Classic the few options that style has. Links
 * lead to one page per further group of options. Every change is saved at once through
 * [StudioActions.saveSetting].
 */

/** The pages of the sheet: the first page and the pages it links to, with their Settings icon. */
private enum class SheetPage(val title: String, val glyph: String) {
    HOME("Lyrics", "lyrics"),
    TEXT("Text", "textsize"),
    COLOUR("Colours", "palette"),
    MOTION("Motion", "glow"),
    LAYOUT("Layout", "layout"),
    BEHAVIOUR("Behaviour", "tap"),
    TIMING("Timing", "clock"),
    SOURCES("Sources", "cloud"),
}

/** The pages that have options for the Classic style too. */
private val CLASSIC_PAGES = setOf(SheetPage.HOME, SheetPage.TIMING, SheetPage.SOURCES)

/** The page the sheet showed last, kept while the app runs, so it opens where the listener left it. */
private var lastPage = SheetPage.HOME

/**
 * In-player settings of the lyrics, using the same preferences as the renderers. Choosing the
 * other style shows its options at once; the lyrics themselves change when the sheet closes (see
 * [com.music.spotui.lyrics.LyricsSurface.showsSettings]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsSheet(state: StudioUiState, clock: LyricsClock, actions: StudioActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var studio by remember { mutableStateOf(SpicyLyrics.studioStyle(context)) }
    var page by remember { mutableStateOf(lastPage.takeIf { studio || it in CLASSIC_PAGES } ?: SheetPage.HOME) }
    // Kept here, so Back from a page returns to the row that opened it.
    val homeScroll = rememberScrollState()
    fun open(next: SheetPage) {
        page = next
        lastPage = next
    }
    // A fixed height, so the sheet does not change size as pages slide in and out.
    val height = (LocalConfiguration.current.screenHeightDp * 0.74f).dp
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        containerColor = Kit.Background,
        contentColor = Kit.Text,
        scrimColor = Color.Black.copy(alpha = 0.5f),
        dragHandle = { Grabber() },
    ) {
        DialogNavigationButtonsOver(Kit.Background)
        // Back on a page returns to the first page; on the first page it closes the sheet.
        BackHandler(enabled = page != SheetPage.HOME) { open(SheetPage.HOME) }
        NavBar(page, onBack = { open(SheetPage.HOME) }, onDone = onDismiss)
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                // Pages slide in from the right and back out to the right, as in Settings.
                val forward = targetState != SheetPage.HOME
                (slideInHorizontally(tween(280)) { if (forward) it else -it / 4 } + fadeIn(tween(220)))
                    .togetherWith(slideOutHorizontally(tween(280)) { if (forward) -it / 4 else it } + fadeOut(tween(180)))
            },
            modifier = Modifier.fillMaxWidth().height(height),
            label = "LyricsSettingsPage",
        ) { shown ->
            val scroll = if (shown == SheetPage.HOME) homeScroll else rememberScrollState()
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 32.dp)) {
                when (shown) {
                    SheetPage.HOME -> HomePage(state, actions, studio, onStyle = {
                        studio = it
                        actions.saveSetting("style", if (it) "studio" else "classic")
                    }, ::open)
                    SheetPage.TEXT -> TextPage(state.config, actions)
                    SheetPage.COLOUR -> ColourPage(state, actions)
                    SheetPage.MOTION -> MotionPage(state.config, actions)
                    SheetPage.LAYOUT -> LayoutPage(state.config, actions)
                    SheetPage.BEHAVIOUR -> BehaviourPage(state.config, actions)
                    SheetPage.TIMING -> TimingPage(state, clock, actions, studio)
                    SheetPage.SOURCES -> SourcesPage(state, actions)
                }
            }
        }
    }
}

// ---- Frame -------------------------------------------------------------------------------------

@Composable
private fun Grabber() {
    Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = 36.dp, height = 5.dp).clip(RoundedCornerShape(50)).background(Kit.Faint))
    }
}

/** The bar at the top: Back on the left of a page, the page title in the middle, Done on the right. */
@Composable
private fun NavBar(page: SheetPage, onBack: () -> Unit, onDone: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 6.dp)) {
        if (page != SheetPage.HOME) {
            val source = remember { MutableInteractionSource() }
            val pressed by source.collectIsPressedAsState()
            Row(
                Modifier
                    .align(Alignment.CenterStart)
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onBack)
                    .padding(start = 4.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val tint = Kit.Accent.copy(alpha = if (pressed) 0.45f else 1f)
                Canvas(Modifier.size(18.dp)) { drawChevron(tint, right = false) }
                KitText(Lang.t("Lyrics"), 16.sp, color = tint)
            }
        }
        KitText(
            Lang.t(page.title),
            17.sp,
            weight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Center).semantics { heading() },
        )
        Box(Modifier.align(Alignment.CenterEnd)) { BarButton(Lang.t("Done"), strong = true, onClick = onDone) }
    }
}

// ---- First page --------------------------------------------------------------------------------

@Composable
private fun HomePage(
    state: StudioUiState,
    actions: StudioActions,
    studio: Boolean,
    onStyle: (Boolean) -> Unit,
    open: (SheetPage) -> Unit,
) {
    val config = state.config
    SheetGap(6.dp)
    // The style comes first in both styles, so each of them leads back to the other.
    SheetGroup {
        ChoiceItem("Lyrics style", listOf("Studio", "Classic"), if (studio) 0 else 1) { onStyle(it == 0) }
        ItemDivider()
        TranslationItems(config, actions)
    }
    if (studio) StudioOptions(state, actions) else ClassicOptions(config, actions)
    ScreenOption(config, actions)
    SheetHeader("Customize")
    SheetGroup {
        val pages = listOf(
            SheetPage.TEXT to "${lyricFontName(config.font)} · ${config.sizePercent} %",
            SheetPage.COLOUR to Lang.t(StudioPrefs.HIGHLIGHT_NAMES.pick(config.highlight)),
            SheetPage.MOTION to Lang.t(StudioPrefs.SWEEP_NAMES.pick(config.sweep)),
            SheetPage.LAYOUT to Lang.t(StudioPrefs.POSITION_NAMES.pick(config.position)),
            SheetPage.BEHAVIOUR to "",
            SheetPage.TIMING to timingSummary(state),
            SheetPage.SOURCES to state.timing.source,
        ).filter { (target, _) -> studio || target in CLASSIC_PAGES }
        pages.forEachIndexed { index, (target, value) ->
            if (index > 0) ItemDivider(inset = ICON_INSET)
            LinkItem(target.glyph, target.title, value) { open(target) }
        }
    }
    SheetGap()
    SheetGroup { ResetItem(actions) }
}

/** The Studio options of the first page: a sample of the lyrics, the Quick looks and the text size. */
@Composable
private fun StudioOptions(state: StudioUiState, actions: StudioActions) {
    val config = state.config
    SheetGap(10.dp)
    LivePreview(config, state.accent)
    QuickLooks(state, actions)
    SheetGap()
    SheetGroup {
        SliderItem("Text size", config.sizePercent, StudioPrefs.SIZE_RANGE, step = 5, format = { "$it %" }) {
            actions.saveSetting("size", it)
        }
    }
    if (config.pinch) SheetFooter("You can also pinch the full screen lyrics with two fingers to resize them.")
}

/** The options of the Classic style, whose lyrics are visible above the sheet as they change. */
@Composable
private fun ClassicOptions(config: StudioConfig, actions: StudioActions) {
    SheetHeader("Text")
    SheetGroup {
        SliderItem("Text size", config.classicSize, StudioPrefs.SIZE_RANGE, step = 5, format = { "$it %" }) {
            actions.saveSetting("classic_size", it)
        }
        ItemDivider()
        BoldItem(config, actions)
        ItemDivider()
        SpacingItem(config, actions)
        ItemDivider()
        AlignmentItem(config, actions)
        ItemDivider()
        RomanizedItem(config, actions)
    }
    SheetHeader("The list")
    SheetGroup {
        OtherLinesItem(config, actions)
        ItemDivider()
        BlurItem(config, actions)
        ItemDivider()
        SmoothItem(config, actions)
        ItemDivider()
        SliderItem("Early scroll", config.scrollLeadMs, StudioPrefs.SCROLL_LEAD_RANGE, step = 50, format = { "$it ms" }) {
            actions.saveSetting("scroll_lead", it)
        }
        ItemDivider()
        SwitchItem("Horizontal lyric lines", null, config.horizontal) { actions.saveSetting("horizontal", it) }
    }
}

/** When the screen stays on over the lyrics, in either style. */
@Composable
private fun ScreenOption(config: StudioConfig, actions: StudioActions) {
    SheetHeader("Screen")
    SheetGroup {
        ChoiceItem("Keep the screen on", StudioPrefs.AWAKE_NAMES.toList(), config.awake) { actions.saveSetting("awake_mode", it) }
    }
    SheetFooter(
        when (config.awake) {
            StudioPrefs.AWAKE_OFF -> "The screen turns off after the usual timeout, also while lyrics are open."
            StudioPrefs.AWAKE_ALWAYS -> "The screen stays on while full screen lyrics are open, also when the music is paused."
            else -> "The screen stays on while full screen lyrics are open and music plays."
        },
    )
}

private fun Array<String>.pick(index: Int): String = this[index.coerceIn(0, lastIndex)]

/** The timing shown next to Timing: this song's own offset, else the offset for all songs. */
private fun timingSummary(state: StudioUiState): String {
    val song = state.timing.trackOffsetMs
    val all = state.config.offsetMs
    return when {
        song != 0 -> "${Lang.t("This song")} ${signedMs(song)}"
        all != 0 -> signedMs(all)
        state.config.autoTiming -> Lang.t("Automatic")
        else -> ""
    }
}

private fun signedMs(ms: Int): String = if (ms > 0) "+$ms ms" else if (ms < 0) "−${abs(ms)} ms" else "0 ms"

/**
 * A sample of the lyrics drawn with the current choices: font, size, letter case and spacing,
 * alignment, colours, glow, shadow and background. It changes as soon as an option does.
 */
@Composable
private fun LivePreview(config: StudioConfig, accent: Color?) {
    val lyrics = LocalStudioFont.current
    val font = remember(config.font, lyrics) { lyricFontFamily(config.font, lyrics) }
    val highlight = studioHighlight(config, accent)
    val unsung = StudioPrefs.UNSUNG_ALPHA[config.unsung.coerceIn(0, StudioPrefs.UNSUNG_ALPHA.lastIndex)]
    val other = floatArrayOf(0.22f, 0.34f, 0.5f)[config.dim.coerceIn(0, 2)]
    val align = when (config.align) {
        1 -> TextAlign.Center
        2 -> TextAlign.End
        else -> TextAlign.Start
    }
    val size = (19f * config.sizePercent / 100f).coerceIn(12f, 32f)
    val tracking = when (config.tracking) {
        0 -> (-0.4f).sp
        2 -> 1.2f.sp
        else -> 0.sp
    }
    val glowAlpha = floatArrayOf(0.35f, 0.6f, 0.9f)[config.glowStrength.coerceIn(0, 2)]
    val shadow = when {
        config.glow -> Shadow(highlight.copy(alpha = glowAlpha), Offset.Zero, 18f)
        config.shadow -> Shadow(Color.Black.copy(alpha = 0.7f), Offset(0f, 2f), 8f)
        else -> null
    }
    val style = TextStyle(
        fontFamily = font,
        fontWeight = if (config.bold) FontWeight.Bold else FontWeight.Normal,
        fontSize = fixedSp(size),
        lineHeight = fixedSp(size * (1.2f + 0.08f * config.spacing)),
        letterSpacing = tracking,
        textAlign = align,
    )
    fun cased(text: String) = when (config.letterCase) {
        StudioPrefs.CASE_UPPER -> text.uppercase()
        StudioPrefs.CASE_LOWER -> text.lowercase()
        else -> text
    }
    val side = when (config.margin) {
        0 -> 14.dp
        2 -> 32.dp
        else -> 22.dp
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .height(150.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(backgroundFill(config.background, accent))
            .background(Color.Black.copy(alpha = config.darken / 100f))
            .semantics(mergeDescendants = true) { contentDescription = Lang.t("Preview of the lyrics") },
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = side, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        ) {
            if (config.past == StudioPrefs.PAST_DIM) {
                Text(
                    cased(Lang.t("The night was ours to keep")),
                    style = style,
                    color = Color.White.copy(alpha = other),
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = highlight, shadow = shadow)) { append(cased(Lang.t("Sing along")) + " ") }
                    withStyle(SpanStyle(color = Color.White.copy(alpha = unsung))) { append(cased(Lang.t("with me"))) }
                },
                style = style,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                cased(Lang.t("Under the city lights")),
                style = style,
                color = Color.White.copy(alpha = other),
                maxLines = 1,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** The fill behind a lyrics sample for a background choice; the cover colour stands in for the cover. */
private fun backgroundFill(background: Int, accent: Color?): Brush = when (background) {
    StudioPrefs.BACKGROUND_BLACK -> SolidColor(Color.Black)
    StudioPrefs.BACKGROUND_DARK -> Brush.linearGradient(listOf(Color(0xFF121016), Color(0xFF17141D)))
    StudioPrefs.BACKGROUND_COVER -> Brush.linearGradient(listOf((accent ?: Color(0xFF7A4B6B)).copy(alpha = 0.6f), Color(0xFF1B1420)))
    else -> Brush.linearGradient(listOf((accent ?: Color(0xFF3A2456)).copy(alpha = 0.85f), Color(0xFF16202B)))
}

/** Quick looks: one tap sets the text, colours and motion together. */
@Composable
private fun QuickLooks(state: StudioUiState, actions: StudioActions) {
    val context = LocalContext.current
    val selected = remember(state.config) { StudioPrefs.lookIndex(StudioPrefs.prefs(context)) }
    SheetHeader("Quick looks")
    ChoiceRow(StudioPrefs.LOOKS, initial = selected.coerceAtLeast(0)) { look ->
        val index = StudioPrefs.LOOKS.indexOf(look)
        ChoiceTile(
            Lang.t(look.name),
            selected == index,
            onClick = { actions.applyLook(index) },
            width = 104.dp,
            height = 62.dp,
            corner = 12.dp,
            fill = Color.Transparent,
        ) {
            LookSample(look, state.accent)
        }
    }
    SheetFooter(
        if (selected >= 0) StudioPrefs.LOOKS[selected].hint
        else "Your own mix. Each look sets the text, colours and motion at once; fine-tune them on the pages below.",
    )
}

/** The picture of a Quick look: "Sing along" in its font and colours over its background. */
@Composable
private fun LookSample(look: StudioPrefs.Look, accent: Color?) {
    val background = (look.values["background"] as? Int) ?: StudioPrefs.BACKGROUND_MOVING
    val highlightIndex = (look.values["highlight"] as? Int) ?: StudioPrefs.HIGHLIGHT_WHITE
    val highlight = if (highlightIndex == StudioPrefs.HIGHLIGHT_COVER) {
        accent ?: Color(0xFFFFCDDB)
    } else {
        Color(StudioPrefs.HIGHLIGHT_COLORS[highlightIndex])
    }
    val font = lyricFontFamily((look.values["font"] as? Int) ?: StudioPrefs.FONT_LYRICS, LocalStudioFont.current)
    val bold = (look.values["bold"] as? Boolean) ?: true
    Box(Modifier.fillMaxSize().background(backgroundFill(background, accent)), contentAlignment = Alignment.Center) {
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = highlight)) { append(Lang.t("Sing") + " ") }
                withStyle(SpanStyle(color = Color.White.copy(alpha = 0.45f))) { append(Lang.t("along")) }
            },
            style = TextStyle(fontFamily = font, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, fontSize = fixedSp(15f)),
            maxLines = 1,
        )
    }
}

/** Resets every lyrics option on the second tap. */
@Composable
private fun ResetItem(actions: StudioActions) {
    val taps = rememberSecondTap()
    ActionItem(
        if (taps.asked) "Tap again to reset every lyrics option" else "Reset all lyrics options",
        color = Kit.Danger,
        centered = true,
    ) { taps.tap(actions::resetLook) }
}

// ---- Pages -------------------------------------------------------------------------------------

@Composable
private fun TextPage(config: StudioConfig, actions: StudioActions) {
    SheetHeader("Size")
    SheetGroup {
        SliderItem("Text size", config.sizePercent, StudioPrefs.SIZE_RANGE, step = 5, format = { "$it %" }) {
            actions.saveSetting("size", it)
        }
    }
    SheetHeader("Font")
    FontTiles(config.font) { actions.saveSetting("font", it) }
    SheetGap()
    SheetGroup { BoldItem(config, actions) }
    SheetHeader("Letters and lines")
    SheetGroup {
        ChoiceItem("Letter case", StudioPrefs.CASE_NAMES.toList(), config.letterCase) { actions.saveSetting("letter_case", it) }
        ItemDivider()
        ChoiceItem("Letter spacing", StudioPrefs.TRACKING_NAMES.toList(), config.tracking) { actions.saveSetting("tracking", it) }
        ItemDivider()
        SpacingItem(config, actions)
        ItemDivider()
        AlignmentItem(config, actions)
    }
    SheetGap()
    SheetGroup {
        SwitchItem("Text shadow", "Keeps words readable over bright covers", config.shadow) { actions.saveSetting("shadow", it) }
        ItemDivider()
        RomanizedItem(config, actions)
    }
}

// The options that both styles have, on the pages of either.

@Composable
private fun BoldItem(config: StudioConfig, actions: StudioActions) =
    SwitchItem("Bold lyrics", null, config.bold) { actions.saveSetting("bold", it) }

@Composable
private fun SpacingItem(config: StudioConfig, actions: StudioActions) =
    ChoiceItem("Line spacing", listOf("Tight", "Normal", "Roomy"), config.spacing) { actions.saveSetting("spacing", it) }

@Composable
private fun AlignmentItem(config: StudioConfig, actions: StudioActions) =
    ChoiceItem("Alignment", listOf("Left", "Centre", "Right"), config.align) { actions.saveSetting("align", it) }

@Composable
private fun RomanizedItem(config: StudioConfig, actions: StudioActions) =
    SwitchItem("Romanized lyrics", "Latin letters for Japanese, Korean, Chinese and other scripts when available", config.romanized) {
        actions.saveSetting("romanized", it)
    }

@Composable
private fun OtherLinesItem(config: StudioConfig, actions: StudioActions) =
    ChoiceItem("Other lines", listOf("Faint", "Normal", "Bright"), config.dim) { actions.saveSetting("dim", it) }

@Composable
private fun BlurItem(config: StudioConfig, actions: StudioActions) =
    SwitchItem("Soft blur on other lines", null, config.blur) { actions.saveSetting("blur", it) }

@Composable
private fun SmoothItem(config: StudioConfig, actions: StudioActions) =
    SwitchItem("Smooth scrolling", null, config.smooth) { actions.saveSetting("smooth_scroll", it) }

/** The fonts as "Aa" tiles drawn in each font. */
@Composable
private fun FontTiles(selected: Int, onPick: (Int) -> Unit) {
    val lyrics = LocalStudioFont.current
    ChoiceRow(StudioPrefs.FONT_NAMES.indices.toList(), initial = selected) { index ->
        ChoiceTile(
            lyricFontName(index),
            selected == index,
            onClick = { if (index != selected) onPick(index) },
            width = 72.dp,
            height = 58.dp,
            corner = 12.dp,
            fill = Kit.Group,
        ) {
            Text(
                "Aa",
                color = Kit.Text,
                style = TextStyle(fontFamily = lyricFontFamily(index, lyrics), fontWeight = FontWeight.Bold, fontSize = 22.sp),
            )
        }
    }
}

/**
 * Translation under each line: the switch, the target language (the app language unless one is
 * picked) and whether songs without a translation of their own may be sent online.
 */
@Composable
private fun TranslationItems(config: StudioConfig, actions: StudioActions) {
    SwitchItem("Show translation", null, config.translate) { actions.saveSetting("translate", it) }
    if (!config.translate) return
    val context = LocalContext.current
    val appLanguage = Lang.t("App language") + " (" + LyricsTranslator.shownName(LyricsTranslator.target(context)) + ")"
    val names = listOf(appLanguage) + LyricsTranslator.TARGETS.map { it[1] }
    val current = config.translateTo
    val index = if (current.isEmpty()) 0 else 1 + LyricsTranslator.TARGETS.indexOfFirst { it[0] == current }.coerceAtLeast(0)
    ItemDivider()
    PickItem("Translate into", names, index, translate = false) { picked ->
        actions.saveSetting("translate_to", if (picked == 0) "" else LyricsTranslator.TARGETS[picked - 1][0])
    }
    ItemDivider()
    SwitchItem(
        "Online translation",
        "Songs without a translation of their own are sent once to Google Translate and kept on this phone.",
        config.translateOnline,
    ) { actions.saveSetting("translate_online", it) }
}

@Composable
private fun ColourPage(state: StudioUiState, actions: StudioActions) {
    val config = state.config
    SheetHeader("Words being sung")
    SheetGroup {
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp)) {
            Swatches(config.highlight, state.accent) { actions.saveSetting("highlight", it) }
        }
    }
    SheetFooter(StudioPrefs.HIGHLIGHT_NAMES.pick(config.highlight))
    SheetHeader("Other words")
    SheetGroup {
        ChoiceItem("Words not sung yet", StudioPrefs.UNSUNG_NAMES.toList(), config.unsung) { actions.saveSetting("unsung", it) }
        ItemDivider()
        OtherLinesItem(config, actions)
    }
    SheetHeader("Background")
    SheetGroup {
        PickItem("Background", StudioPrefs.BACKGROUND_NAMES.toList(), config.background) { actions.saveSetting("background", it) }
        ItemDivider()
        SliderItem("Darken the background", config.darken, 0..70, step = 5, format = { "$it %" }) { actions.saveSetting("darken", it) }
    }
    if (config.background == StudioPrefs.BACKGROUND_BLACK) SheetFooter("Black saves battery on phones with OLED screens.")
}

/** Colour circles for the highlight colour; the cover colour circle shows this song's colour. */
@Composable
private fun Swatches(selected: Int, accent: Color?, onChange: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = StudioPrefs.HIGHLIGHT_NAMES.size
        val size = ((maxWidth - 6.dp * (count - 1)) / count).coerceAtMost(40.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StudioPrefs.HIGHLIGHT_NAMES.forEachIndexed { index, name ->
                val fill = if (index == StudioPrefs.HIGHLIGHT_COVER) {
                    Brush.sweepGradient(listOf(accent ?: Color(0xFFFFCDDB), Color(0xFF5CE1E6), Color(0xFFFFD54F), accent ?: Color(0xFFFFCDDB)))
                } else {
                    SolidColor(Color(StudioPrefs.HIGHLIGHT_COLORS[index]))
                }
                val ring by animateFloatAsState(if (selected == index) 1f else 0f, tween(160), label = "Swatch")
                Box(
                    Modifier
                        .size(size)
                        .border(2.5.dp, Kit.Accent.copy(alpha = ring), CircleShape)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(fill)
                        .selectable(
                            selected = selected == index,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { if (index != selected) onChange(index) },
                        )
                        .semantics { contentDescription = Lang.t(name) },
                )
            }
        }
    }
}

@Composable
private fun MotionPage(config: StudioConfig, actions: StudioActions) {
    if (config.lightEffects) SheetFooter("Glow, blur and rising words are kept light on this phone so playback stays smooth.")
    SheetHeader("Sung words")
    SheetGroup {
        ChoiceItem("How words light up", StudioPrefs.SWEEP_NAMES.toList(), config.sweep) { actions.saveSetting("sweep", it) }
        ItemDivider()
        SwitchItem("Glow on sung words", null, config.glow) { actions.saveSetting("glow", it) }
        if (config.glow) {
            ItemDivider()
            ChoiceItem("Glow strength", StudioPrefs.STRENGTH_NAMES.toList(), config.glowStrength) { actions.saveSetting("glow_strength", it) }
        }
        ItemDivider()
        SwitchItem("Words rise as they're sung", null, config.lift) { actions.saveSetting("lift", it) }
    }
    SheetHeader("The list")
    SheetGroup {
        ChoiceItem("Focus on the current line", StudioPrefs.EMPHASIS_NAMES.toList(), config.emphasis) { actions.saveSetting("emphasis", it) }
        ItemDivider()
        BlurItem(config, actions)
        ItemDivider()
        ChoiceItem("Scroll speed", StudioPrefs.SPEED_NAMES.toList(), config.scrollSpeed) { actions.saveSetting("scroll_speed", it) }
        ItemDivider()
        SmoothItem(config, actions)
    }
    SheetHeader("Breaks and backing")
    SheetGroup {
        SwitchItem("Dots in long breaks", "Three dots count down to the next line", config.dots) { actions.saveSetting("dots", it) }
        ItemDivider()
        SwitchItem("Backing vocals", "Background vocals under the main line", config.backing) { actions.saveSetting("backing", it) }
    }
}

@Composable
private fun LayoutPage(config: StudioConfig, actions: StudioActions) {
    SheetHeader("Lines")
    SheetGroup {
        ChoiceItem("The line being sung sits at the", StudioPrefs.POSITION_NAMES.toList(), config.position) { actions.saveSetting("position", it) }
        ItemDivider()
        ChoiceItem("Lines already sung", StudioPrefs.PAST_NAMES.toList(), config.past) { actions.saveSetting("past", it) }
        ItemDivider()
        ChoiceItem("Side margins", StudioPrefs.MARGIN_NAMES.toList(), config.margin) { actions.saveSetting("margin", it) }
    }
    SheetHeader("Around the lyrics")
    SheetGroup {
        ChoiceItem("Song details at the top", StudioPrefs.HEADER_NAMES.toList(), config.header) { actions.saveSetting("header", it) }
        ItemDivider()
        ChoiceItem("Player controls", StudioPrefs.CONTROL_NAMES.toList(), config.controls) { actions.saveSetting("controls", it) }
        ItemDivider()
        SwitchItem("Source and timing notes", "Shown after the last line", config.credits) { actions.saveSetting("credits", it) }
    }
    if (config.controls == StudioPrefs.CONTROLS_AUTO) SheetFooter("Touch the screen to bring the controls back.")
    SheetHeader("Duets")
    SheetGroup {
        ChoiceItem("Second singer", StudioPrefs.DUET_NAMES.toList(), config.duet) { actions.saveSetting("duet", it) }
    }
    SheetFooter("When a song has two singers, the second singer's lines can sit on the opposite side.")
}

@Composable
private fun BehaviourPage(config: StudioConfig, actions: StudioActions) {
    SheetHeader("Screen")
    SheetGroup {
        ChoiceItem("Keep the screen on", StudioPrefs.AWAKE_NAMES.toList(), config.awake) { actions.saveSetting("awake_mode", it) }
    }
    SheetFooter("Applies while full screen lyrics are open. Always also keeps the screen on while the music is paused.")
    SheetHeader("Touch")
    SheetGroup {
        SwitchItem("Tap a line to play from it", null, config.tapSeek) { actions.saveSetting("tap_seek", it) }
        ItemDivider()
        SwitchItem("Long-press a line to copy or share it", null, config.lineMenu) { actions.saveSetting("line_menu", it) }
        ItemDivider()
        SwitchItem("Pinch to resize the lyrics", null, config.pinch) { actions.saveSetting("pinch", it) }
    }
    SheetHeader("Scrolling")
    SheetGroup {
        ChoiceItem("Follow the music again after you scroll", StudioPrefs.RESUME_NAMES.toList(), config.resume) { actions.saveSetting("resume", it) }
    }
}

@Composable
private fun TimingPage(state: StudioUiState, clock: LyricsClock, actions: StudioActions, studio: Boolean) {
    val track = LyricsTrackOffsets.song(state.trackId, state.title, state.artist)
    val offset = state.timing.trackOffsetMs
    val limit = LyricsTrackOffsets.LIMIT_MS
    val lines = remember(state.lines) { state.lines.filterNot { it.isGap } }
    val canSync = track.isNotEmpty() && lines.any { it.timeMs > 0 || it.hasKnownEnd }
    SheetHeader("This song")
    if (canSync) {
        SheetGroup {
            key(track) {
                SliderItem("Offset", offset, -limit..limit, step = 100, format = ::signedMs) { actions.setTiming(track, it) }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillButton("−100 ms", offset > -limit, Modifier.weight(1f)) { actions.setTiming(track, offset - 100) }
                PillButton("Reset", offset != 0, Modifier.weight(1f)) { actions.setTiming(track, 0) }
                PillButton("+100 ms", offset < limit, Modifier.weight(1f)) { actions.setTiming(track, offset + 100) }
            }
        }
        SheetFooter("Or tap Now when you hear the start of a line.")
        val nearbyIndex = rememberClockValue(clock, lines) { now ->
            lines.indexOfLast { it.timeMs <= now }.coerceAtLeast(0).toLong()
        }.longValue.toInt()
        SheetGap(10.dp)
        SheetGroup {
            val nearby = lines.subList((nearbyIndex - 1).coerceAtLeast(0), (nearbyIndex + 2).coerceAtMost(lines.size))
            nearby.forEachIndexed { index, line ->
                if (index > 0) ItemDivider()
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    KitText(Lang.name(line.text), 14.5.sp, maxLines = 2, modifier = Modifier.weight(1f).padding(end = 10.dp))
                    PillButton(
                        "Now",
                        enabled = true,
                        modifier = Modifier.semantics { contentDescription = Lang.t("Sync this line to now") + ": " + line.text },
                    ) {
                        val aligned = offset + clock.positionMs - line.timeMs
                        actions.setTiming(track, aligned.coerceIn(-limit.toLong(), limit.toLong()).toInt())
                    }
                }
            }
        }
    } else {
        SheetGroup { InfoItem("Per-song timing is available when synced lyrics are loaded.") }
    }
    SheetHeader("All songs")
    SheetGroup {
        SliderItem("Offset", state.config.offsetMs, -2000..2000, step = 25, format = ::signedMs) { actions.saveSetting("offset", it) }
        ItemDivider()
        SwitchItem("Check lyrics timing automatically", null, state.config.autoTiming) { actions.saveSetting("auto_timing", it) }
        if (!studio) {
            ItemDivider()
            SwitchItem("Seek fade-in compensation", "Start 300 ms before a tapped lyric line.", state.config.seekCompensation) {
                actions.saveSetting("seek_compensation", it)
            }
        }
    }
    SheetFooter("Negative values show lyrics earlier. Positive values show them later.")
}

@Composable
private fun SourcesPage(state: StudioUiState, actions: StudioActions) {
    val track = state.trackId
    val timing = state.timing
    var serializedStatus by remember(track) { mutableStateOf(actions.ttmlStatus()) }
    LaunchedEffect(track) {
        while (true) {
            com.music.spotui.ui.components.visibleDelay(500L)
            serializedStatus = actions.ttmlStatus()
        }
    }
    val status = remember(serializedStatus) { JSONObject(serializedStatus) }
    SheetHeader("This song")
    SheetGroup {
        InfoItem(
            if (timing.source.isEmpty()) Lang.t("Lyrics source unavailable") else Lang.format("Lyrics from {}", timing.source),
            timingNotes(timing).joinToString("\n").takeIf { it.isNotEmpty() },
        )
        ItemDivider()
        ActionItem("Find lyrics again", enabled = state.title.isNotEmpty() && !state.loading) { actions.action("retry") }
    }
    SheetHeader("Your TTML")
    SheetGroup {
        val message = status.optString("message")
        if (message.isNotEmpty()) {
            InfoItem(message, translate = false)
            ItemDivider()
        }
        val imported = status.optBoolean("imported")
        val enabled = track.isNotEmpty() && status.optBoolean("available") && !status.optBoolean("busy")
        ActionItem(if (imported) "Replace TTML" else "Import TTML", enabled = enabled, onClick = actions::importTtml)
        if (imported) {
            ItemDivider()
            ActionItem("Remove", color = Kit.Danger, enabled = enabled, onClick = actions::removeTtml)
        }
    }
    MoreSources()
    CatalogSettings(state, actions)
}

/**
 * The lyrics sources that are matched by name, artist and length; each can be switched off. They
 * are sent the song's name and artist, and are only used when the version and length match.
 */
@Composable
private fun MoreSources() {
    val context = LocalContext.current
    SheetHeader("More sources")
    SheetGroup {
        for (index in 0 until LyricsMoreSources.count()) {
            if (index > 0) ItemDivider()
            var on by remember { mutableStateOf(LyricsMoreSources.isOn(context, index)) }
            SwitchItem(LyricsMoreSources.name(index), Lang.t(LyricsMoreSources.detail(index)), on, translate = false) {
                on = it
                LyricsMoreSources.setOn(context, index, it)
            }
        }
    }
    SheetFooter("Found by the song's name, artist and length. Each is sent the name and artist.")
}

@Composable
private fun CatalogSettings(state: StudioUiState, actions: StudioActions) {
    var clientKey by remember { mutableStateOf("") }
    SheetHeader("Spicy Lyrics database")
    SheetGroup {
        val status = when {
            state.catalogNote.isNotEmpty() -> state.catalogNote
            state.config.catalogShared -> Lang.t("Using Spotishit's client key.")
            state.config.catalogConfigured -> Lang.t("Using your client key.")
            else -> Lang.t("Public lyric sources are available without a client key.")
        }
        InfoItem(status, translate = false)
        ItemDivider()
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            BasicTextField(
                value = clientKey,
                onValueChange = { if (it.length <= 512) clientKey = it },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                textStyle = TextStyle(color = Kit.Text, fontFamily = AppSans, fontSize = 15.sp),
                cursorBrush = SolidColor(Kit.Accent),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = Lang.t("Publishable client key") },
                decorationBox = { field ->
                    Box(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Kit.Raised).padding(horizontal = 12.dp, vertical = 11.dp),
                    ) {
                        if (clientKey.isEmpty()) KitText(Lang.t("Publishable client key") + " (sl_pk_…)", 15.sp, color = Kit.Faint)
                        field()
                    }
                },
            )
        }
        ItemDivider()
        ActionItem("Use my key", enabled = clientKey.isNotBlank()) {
            actions.setCatalogKey(clientKey)
            clientKey = ""
        }
        ItemDivider()
        ActionItem("Reset key", enabled = state.config.catalogConfigured && !state.config.catalogShared) {
            actions.setCatalogKey("")
            clientKey = ""
        }
        ItemDivider()
        ActionItem("Open the dashboard", onClick = actions::openCatalogDashboard)
    }
}

// ---- Rows --------------------------------------------------------------------------------------

/** Where the text of a row with an icon starts, and where its divider starts. */
private val ICON_INSET = 52.dp

/** A heading in small capitals above a group. */
@Composable
private fun SheetHeader(text: String) {
    KitText(
        Lang.t(text).uppercase(),
        12.5.sp,
        color = Kit.Muted,
        weight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 22.dp, bottom = 7.dp).semantics { heading() },
    )
}

/** A short note under a group. */
@Composable
private fun SheetFooter(text: String) {
    KitText(
        Lang.t(text),
        12.5.sp,
        color = Kit.Muted,
        maxLines = 5,
        lineHeight = 16.sp,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 7.dp),
    )
}

/** Space between two groups that have no heading between them. */
@Composable
private fun SheetGap(height: Dp = 22.dp) = Spacer(Modifier.height(height))

/** A rounded group of rows on the black page, as in Settings. */
@Composable
private fun SheetGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(Kit.Group),
        content = content,
    )
}

/** A hairline between two rows of a group, inset from the left as in Settings. */
@Composable
private fun ItemDivider(inset: Dp = 16.dp) {
    Box(Modifier.fillMaxWidth().padding(start = inset).height(0.6.dp).background(Kit.Line))
}

/** A row with a switch on the right; a tap anywhere on the row flips it. */
@Composable
private fun SwitchItem(title: String, detail: String?, checked: Boolean, translate: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Switch) { onChange(!checked) }
            .semantics(mergeDescendants = true) { stateDescription = Lang.t(if (checked) "On" else "Off") }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            KitText(if (translate) Lang.t(title) else title, 15.5.sp, maxLines = 2)
            if (detail != null) {
                KitText(
                    if (translate) Lang.t(detail) else detail,
                    12.5.sp,
                    color = Kit.Muted,
                    maxLines = 3,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        KitSwitch(checked)
    }
}

/**
 * A choice between named options: a segmented control under the title when two or three short
 * names fit side by side, otherwise a row that opens a list with a check mark on the chosen one.
 */
@Composable
private fun ChoiceItem(title: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    val labels = options.map { Lang.t(it) }
    val widest = if (labels.size == 2) 18 else 12
    if (labels.size in 2..3 && labels.all { it.length <= widest }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            KitText(Lang.t(title), 15.5.sp, maxLines = 2)
            Segmented(
                labels,
                selected.coerceIn(0, labels.lastIndex),
                onSelect = { if (it != selected) onPick(it) },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                track = Kit.Raised,
            )
        }
    } else {
        PickItem(title, options, selected, onPick = onPick)
    }
}

/** A row showing the chosen option on the right; a tap opens the options below it, with a check mark. */
@Composable
private fun PickItem(title: String, options: List<String>, selected: Int, translate: Boolean = true, onPick: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val labels = if (translate) options.map { Lang.t(it) } else options
    val turn by animateFloatAsState(if (open) 90f else 0f, tween(200), label = "Chevron")
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(if (pressed) Kit.Raised else Color.Transparent)
                .clickable(interactionSource = source, indication = null, role = Role.Button) { open = !open }
                .semantics(mergeDescendants = true) { stateDescription = labels.getOrElse(selected) { "" } }
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KitText(Lang.t(title), 15.5.sp, maxLines = 2, modifier = Modifier.weight(1f).padding(end = 10.dp))
            KitText(labels.getOrElse(selected) { "" }, 15.sp, color = Kit.Muted, modifier = Modifier.padding(end = 6.dp))
            Canvas(Modifier.size(13.dp).rotate(if (LocalLayoutDirection.current == LayoutDirection.Rtl) -turn else turn)) {
                drawChevron(Kit.Faint, right = true)
            }
        }
        AnimatedVisibility(
            open,
            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(140)),
        ) {
            Column(Modifier.fillMaxWidth()) {
                labels.forEachIndexed { index, label ->
                    ItemDivider(inset = 32.dp)
                    CheckItem(label, index == selected) {
                        open = false
                        if (index != selected) onPick(index)
                    }
                }
            }
        }
    }
}

/** One option of an open [PickItem]: its name, with a green check mark when chosen. */
@Composable
private fun CheckItem(label: String, checked: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (pressed) Kit.Raised else Color.Transparent)
            .selectable(selected = checked, interactionSource = source, indication = null, role = Role.RadioButton, onClick = onClick)
            .padding(start = 32.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KitText(label, 15.sp, color = if (checked) Kit.Text else Kit.Muted, modifier = Modifier.weight(1f))
        if (checked) Glyph("check", Kit.Accent, 18.dp)
    }
}

/** A row that opens a page: the page's icon, its name, a short value and a chevron. */
@Composable
private fun LinkItem(glyph: String, title: String, value: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (pressed) Kit.Raised else Color.Transparent)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(glyph, Kit.Text, 22.dp)
        Spacer(Modifier.width(14.dp))
        KitText(Lang.t(title), 15.5.sp, modifier = Modifier.weight(1f))
        if (value.isNotEmpty()) {
            KitText(value, 14.5.sp, color = Kit.Muted, modifier = Modifier.padding(start = 10.dp, end = 6.dp).width(150.dp), align = TextAlign.End)
        }
        Canvas(Modifier.size(13.dp)) { drawChevron(Kit.Faint, right = true) }
    }
}

/** A row that does something when tapped, in the accent colour (or [color]); greyed when not [enabled]. */
@Composable
private fun ActionItem(
    text: String,
    color: Color = Kit.Accent,
    enabled: Boolean = true,
    centered: Boolean = false,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        Modifier
            .fillMaxWidth()
            .background(if (pressed && enabled) Kit.Raised else Color.Transparent)
            .clickable(enabled = enabled, interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        contentAlignment = if (centered) Alignment.Center else Alignment.CenterStart,
    ) {
        KitText(Lang.t(text), 15.5.sp, color = color.copy(alpha = if (enabled) 1f else 0.35f))
    }
}

/** A row of text that does nothing when tapped: a title and an optional muted detail. */
@Composable
private fun InfoItem(title: String, detail: String? = null, translate: Boolean = true) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        KitText(if (translate) Lang.t(title) else title, 15.sp, maxLines = 4, lineHeight = 19.sp)
        if (detail != null) {
            KitText(detail, 12.5.sp, color = Kit.Muted, maxLines = 6, lineHeight = 16.sp, modifier = Modifier.padding(top = 3.dp))
        }
    }
}

/** A small rounded button inside a row, such as Now or Reset on the timing page. */
@Composable
private fun PillButton(text: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier
            .height(34.dp)
            .clip(RoundedCornerShape(50))
            .background(if (pressed && enabled) Kit.Line else Kit.Raised)
            .clickable(enabled = enabled, interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        KitText(Lang.t(text), 13.5.sp, color = Kit.Accent.copy(alpha = if (enabled) 1f else 0.35f), weight = FontWeight.SemiBold)
    }
}

/**
 * A titled slider over [range] in steps of [step], with the value on the right. The value follows
 * the finger; it is saved through [onChange] when the finger lifts, and only when it changed.
 */
@Composable
private fun SliderItem(
    title: String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    format: (Int) -> String,
    onChange: (Int) -> Unit,
) {
    var dragging by remember { mutableStateOf<Int?>(null) }
    val shown = dragging ?: value
    val change by rememberUpdatedState(onChange)
    val saved by rememberUpdatedState(value)
    val span = (range.last - range.first).coerceAtLeast(1)
    fun snap(fraction: Float): Int {
        val raw = range.first + fraction * span
        return ((raw / step).roundToInt() * step).coerceIn(range)
    }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            KitText(Lang.t(title), 15.5.sp, modifier = Modifier.weight(1f))
            KitText(format(shown), 14.5.sp, color = Kit.Muted)
        }
        KitSliderTrack(
            fraction = (shown - range.first).toFloat() / span,
            height = 40.dp,
            label = Lang.t(title),
            stateText = format(shown),
            onFraction = { dragging = snap(it) },
            onFinish = {
                val last = dragging
                dragging = null
                if (last != null && last != saved) change(last)
            },
        )
    }
}

/** A Settings line icon ([SettingsGlyphs]) in [color]. */
@Composable
private fun Glyph(name: String, color: Color, size: Dp) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val argb = color.toArgb()
    val drawable = remember(name, argb, px) { SettingsGlyphs(name, argb, px) }
    Canvas(Modifier.size(size)) {
        drawIntoCanvas { canvas ->
            drawable.setBounds(0, 0, this.size.width.toInt(), this.size.height.toInt())
            drawable.draw(canvas.nativeCanvas)
        }
    }
}
