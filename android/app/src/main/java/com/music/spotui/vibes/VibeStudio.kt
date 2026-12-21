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

package com.music.spotui.vibes

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import com.music.spotui.stream.Lang
import com.music.spotui.stream.Looks
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.SpotuiTheme
import kotlinx.coroutines.delay

/**
 * Hosts the Customize editor, the one place for how Spotishit looks. A live preview of Home or
 * Now Playing fills the top of the screen; tapping a part of it (the background glow, the tab bar,
 * the mini player, the cover, the play button and so on) opens a short panel with only the
 * choices for that part. With nothing chosen, the panel offers the colours and points to the
 * preview. The preview shows the song that is playing and the listener's own Home. Every choice
 * is applied at once; Undo steps back, Cancel puts back the look the editor opened with, and Done
 * keeps it.
 */
class VibeStudioActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        Lang.init(this)
        ThemeStore.init(this)
        Vibes.load(this)
        // The activity can be recreated, for example when the screen turns, so the editor's state
        // (undo steps, the part being edited) is kept apart from the instance.
        if (savedInstanceState == null || session == null) {
            opened = appearanceState(this)
            session = EditorUi(Appearance.capture(this)).also {
                it.tapped = prefs(this).getBoolean(KEY_TAPPED, false)
                start(it, intent.getStringExtra(EXTRA_PART))
            }
        }
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        val ui = session ?: EditorUi(Appearance.capture(this)).also { session = it }
        setContent {
            SpotuiTheme {
                CustomizeScreen(ui, finish = { finish() })
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // The screen underneath starts before this one stops, so a change of colours or style is
        // reported while this activity is finishing, not later.
        if (isFinishing) {
            if (opened != null && opened != appearanceState(this)) Vibes.requestRestart() else Vibes.takePaletteChange()
            opened = null
            session = null
        }
    }

    companion object {
        private const val EXTRA_PART = "part"
        private const val KEY_TAPPED = "tapped"

        /** The editor's own settings: whether the listener has found out that parts can be tapped. */
        private fun prefs(context: Context) = context.getSharedPreferences("spotishit_customize", Context.MODE_PRIVATE)

        /** Remembers that the listener has opened a part, so the tapping hints stop. */
        internal fun rememberTapped(context: Context) {
            prefs(context).edit().putBoolean(KEY_TAPPED, true).apply()
        }

        /** The colours, black mode and style when the editor was opened, to notice changes. */
        private var opened: String? = null

        /** The editor's state, kept while the activity is recreated. */
        private var session: EditorUi? = null

        private fun appearanceState(context: Context): String =
            ThemeStore.current(context) + "|" + ThemeStore.amoled(context) + "|" +
                Looks.prefs(context).getString("active", "")

        /** Opens the panel named by [part], as Settings search asks for it, on the right preview. */
        private fun start(ui: EditorUi, part: String?) {
            val chosen = when (part) {
                "colours" -> Part.COLOURS
                "style" -> Part.TABS
                "glow" -> Part.BACKGROUND
                "seek-bar" -> Part.SEEK
                "decorations" -> Part.DECOR
                "buttons" -> Part.BUTTONS
                "home-layout" -> Part.LAYOUT
                "chips" -> Part.CHIPS
                else -> null
            } ?: return
            ui.tab = if (chosen in HOME_PARTS) 0 else 1
            ui.part = chosen
        }

        /**
         * Opens the Customize editor. [part] opens one part's panel straight away: "colours",
         * "style", "glow", "seek-bar", "decorations", "buttons", "home-layout" or "chips".
         */
        @JvmStatic
        @JvmOverloads
        fun open(context: Context, part: String? = null) {
            val intent = Intent(context, VibeStudioActivity::class.java)
            if (part != null) intent.putExtra(EXTRA_PART, part)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}

/** The editor's state. It outlives the screen while the activity is recreated. */
internal class EditorUi(
    /** The look when the editor opened, which Cancel puts back. */
    val start: AppearanceSnapshot,
) {
    /** 0 shows the Home preview, 1 the Now Playing preview. */
    var tab by mutableIntStateOf(0)

    /** The part whose panel is open, or null for the welcome panel. */
    var part by mutableStateOf<Part?>(null)

    /** Choice rows opened with "See all", by name. */
    val expanded = mutableStateMapOf<String, Boolean>()

    /** Counts changes, so everything read from the stores is read again. */
    var revision by mutableIntStateOf(0)

    /** Colours shown while a finger is on the colour strip, before they are applied. */
    var draftPalette by mutableStateOf<IntArray?>(null)

    /** The hue under the finger on the colour strip. */
    var draftHue by mutableStateOf<Float?>(null)

    /** The glow shown while a finger is on the glow strip, before it is applied. */
    var draftGlow by mutableStateOf<Int?>(null)

    /** The hue under the finger on the glow strip. */
    var draftGlowHue by mutableStateOf<Float?>(null)

    /** True once the listener has opened a part, which ends the tapping hints. */
    var tapped by mutableStateOf(false)

    /** Counts colour picks, so the tapping hint can bounce after each one. */
    var nudge by mutableIntStateOf(0)

    /** The receiver of a colours file being saved or opened, held here because the file screen keeps it weakly. */
    var fileReceiver: Any? = null

    /** The looks Undo steps back through, oldest first. */
    val history = mutableStateListOf<AppearanceSnapshot>()

    var playing by mutableStateOf(true)
    var song by mutableIntStateOf(0)

    /** The filter chip chosen on the Home preview, so a chip style's motion can be tried there. */
    var chipPick by mutableIntStateOf(0)
    var liked by mutableStateOf(false)

    /** A short message shown over the preview. */
    var notice by mutableStateOf<String?>(null)

    /** True while "Discard changes?" is asked. */
    var confirmDiscard by mutableStateOf(false)

    /** Plays the cover's song-change animation on the Now Playing preview. */
    var skipPreview: (Int) -> Unit = {}

    /** Where each part sits on the Home preview, in pixels. */
    val homeRegions = mutableStateMapOf<Part, Rect>()

    /** Where each part sits on the Now Playing preview, in pixels. */
    val playerRegions = mutableStateMapOf<Part, Rect>()
}

/** The editor's actions, shared by the screen and the panels. */
internal class Editor(val ui: EditorUi, private val context: Context, private val close: () -> Unit) {
    /** Runs [block], which changes the look, and records the look before it for Undo. */
    fun change(block: () -> Unit) {
        val before = Appearance.capture(context)
        block()
        if (Appearance.capture(context) != before) push(before)
        ui.revision++
    }

    private fun push(snapshot: AppearanceSnapshot) {
        ui.history.add(snapshot)
        while (ui.history.size > MAX_UNDO) ui.history.removeAt(0)
    }

    /** Puts back the look before the last change. */
    fun undo() {
        val last = ui.history.removeLastOrNull() ?: return
        Appearance.restore(context, last)
        ui.revision++
        ui.notice = Lang.t("Undone")
    }

    /** Applies the colours [palette] (in [ThemeStore] text format) under [name]. */
    fun colours(name: String, palette: String) {
        change { Appearance.applyPalette(context, name, palette) }
        ui.nudge++
    }

    /** Applies the OG Spotify colours with the plain classic look. */
    fun ogSpotify() {
        change { Appearance.ogSpotify(context) }
        ui.notice = Lang.t("OG Spotify: black and green, with the classic look")
        ui.nudge++
    }

    /** Puts back the standard look; Undo can bring the old one back. */
    fun resetAll() {
        change { Appearance.resetAll(context) }
        ui.part = null
        ui.notice = Lang.t("Back to the standard look. Tap Undo to bring yours back.")
    }

    /** Opens the panel for [part], switching to the preview that shows it. */
    fun select(part: Part) {
        if (part !in partsFor(ui.tab)) ui.tab = if (part in HOME_PARTS) 0 else 1
        ui.part = part
        if (!ui.tapped) {
            ui.tapped = true
            VibeStudioActivity.rememberTapped(context)
        }
        if (part == Part.COVER || part == Part.BUTTONS) ui.playing = true
    }

    /** Switches the preview to [tab], closing a panel the new preview has no part for. */
    fun setTab(tab: Int) {
        ui.tab = tab
        ui.part?.let { if (it !in partsFor(tab)) ui.part = null }
    }

    /** Steps back from a part to the welcome panel. Returns false when there was nothing to close. */
    fun back(): Boolean {
        if (ui.part == null) return false
        ui.part = null
        return true
    }

    /** Keeps the look and closes the editor. */
    fun done() = close()

    /** Closes the editor, asking first when Cancel would throw changes away. */
    fun cancel() {
        if (Appearance.capture(context) == ui.start) close() else ui.confirmDiscard = true
    }

    /** Puts back the look the editor opened with and closes it. */
    fun discard() {
        ui.confirmDiscard = false
        Appearance.restore(context, ui.start)
        close()
    }

    private fun partsFor(tab: Int) = if (tab == 0) HOME_PARTS else PLAYER_PARTS

    private companion object {
        const val MAX_UNDO = 40
    }
}

@Composable
private fun CustomizeScreen(ui: EditorUi, finish: () -> Unit) {
    val context = LocalContext.current
    val editor = remember(ui) { Editor(ui, context, finish) }
    val revision = ui.revision
    val applied = remember(revision) { Appearance.palette() }
    val palette = ui.draftPalette ?: applied
    val look = remember(revision) { Appearance.look(context) }
    val appliedGlow = remember(revision) { Appearance.glow(context) }
    val glow = ui.draftGlow ?: appliedGlow

    BackHandler { if (!editor.back()) editor.done() }

    BoxWithConstraints(Modifier.fillMaxSize().background(Kit.Background)) {
        val panelHeight = (maxHeight * 0.42f).coerceIn(280.dp, 380.dp)
        Column(Modifier.fillMaxSize()) {
            TopBar(editor)
            Stage(editor, palette, look, glow, Modifier.weight(1f).fillMaxWidth())
            Panel(editor, palette, look, glow, panelHeight)
        }
    }
    if (ui.confirmDiscard) DiscardDialog(editor)
}

/** Cancel, the preview switch and Done. */
@Composable
private fun TopBar(editor: Editor) {
    Box(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 6.dp)) {
        Box(Modifier.align(Alignment.CenterStart)) { BarButton(Lang.t("Cancel"), false) { editor.cancel() } }
        Segmented(
            listOf(Lang.t("Home"), Lang.t("Now Playing")),
            editor.ui.tab,
            { editor.setTab(it) },
            modifier = Modifier.align(Alignment.Center).width(212.dp),
            height = 32.dp,
        )
        Box(Modifier.align(Alignment.CenterEnd)) { BarButton(Lang.t("Done"), true) { editor.done() } }
    }
}

/** The preview, the layer that turns its parts into buttons, Undo and short messages. */
@Composable
private fun Stage(editor: Editor, palette: IntArray, look: Looks.Look, glow: Int, modifier: Modifier) {
    val ui = editor.ui
    val song = rememberNowSong()
    val progress = rememberSongProgress()
    val home = rememberHomeContent(song, progress)
    BoxWithConstraints(modifier) {
        val phoneHeight = maxHeight - 24.dp
        // Room is kept on both sides for the Undo button.
        val phoneWidth = min(maxWidth - 120.dp, phoneHeight * 0.58f)
        Box(Modifier.align(Alignment.Center).size(phoneWidth, phoneHeight)) {
            Crossfade(ui.tab, animationSpec = tween(220), label = "Preview") { tab ->
                if (tab == 0) {
                    HomeMock(
                        ui.revision, palette, look, glow, home, ui.homeRegions, Modifier.fillMaxSize(),
                        chips = Vibes.saved.chips,
                        chipPick = ui.chipPick,
                        onChipPick = { ui.chipPick = it },
                    )
                } else {
                    PlayerMock(ui, ui.revision, palette, ui.playerRegions, Modifier.fillMaxSize())
                }
            }
            PartOverlay(
                if (ui.tab == 0) ui.homeRegions else ui.playerRegions,
                ui.part,
                { editor.select(it) },
                Modifier.fillMaxSize(),
                tour = ui.part == null && !ui.tapped,
            )
            Box(Modifier.fillMaxSize().phoneEdge())
        }
        AnimatedVisibility(
            visible = ui.history.isNotEmpty(),
            enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.7f),
            exit = fadeOut(tween(160)) + scaleOut(targetScale = 0.7f),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 12.dp),
        ) {
            UndoButton { editor.undo() }
        }
        val notice = ui.notice
        LaunchedEffect(notice) {
            if (notice != null) {
                delay(2600)
                ui.notice = null
            }
        }
        // Until a part has been opened once, a hint says that the preview can be tapped. It
        // bounces in again after each colour pick, the moment the listener is most likely to try.
        AnimatedVisibility(
            visible = notice == null && ui.part == null && !ui.tapped,
            enter = fadeIn(tween(220)) + slideInVertically { -it / 2 },
            exit = fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp, start = 64.dp, end = 64.dp),
        ) {
            HintPill(
                Lang.t(if (ui.nudge > 0) "Nice! Now tap any part" else "Tap any part to change it"),
                ui.nudge,
            )
        }
        // Messages show at the top of the stage, clear of the parts that can be tried out.
        AnimatedVisibility(
            visible = notice != null,
            enter = fadeIn(tween(180)) + slideInVertically { -it / 2 },
            exit = fadeOut(tween(180)) + slideOutVertically { -it / 2 },
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp, start = 64.dp, end = 64.dp),
        ) {
            NoticePill(notice ?: "")
        }
    }
}

/** The round Undo button over the corner of the stage. */
@Composable
private fun UndoButton(onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(44.dp)
                .graphicsLayer { val k = if (pressed) 0.92f else 1f; scaleX = k; scaleY = k }
                .shadow(6.dp, CircleShape)
                .clip(CircleShape)
                .background(Kit.Raised)
                .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = Lang.t("Undo") },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(20.dp)) { drawUndo(Kit.Text) }
        }
        KitText(Lang.t("Undo"), 11.sp, color = Kit.Muted, modifier = Modifier.padding(top = 4.dp))
    }
}

/** The tapping hint: the preview's dot and a line in an accent pill that bounces on [bounce]. */
@Composable
private fun HintPill(text: String, bounce: Int) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(bounce) {
        scale.snapTo(0.86f)
        scale.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = 520f))
    }
    Row(
        Modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .shadow(10.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .background(Kit.Accent)
            .padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(16.dp)) {
            val r = size.minDimension / 2
            drawCircle(Color.Black.copy(alpha = 0.3f), r)
            drawCircle(Color.White, r * 0.5f)
        }
        KitText(text, 12.5.sp, color = Color.Black, weight = FontWeight.SemiBold, modifier = Modifier.padding(start = 7.dp))
    }
}

/** A short message in a dark pill. */
@Composable
private fun NoticePill(text: String) {
    Box(
        Modifier
            .shadow(8.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .background(Color(0xF02C2C2E))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        KitText(text, 13.sp, weight = FontWeight.Medium, maxLines = 2, align = TextAlign.Center)
    }
}

/** The panel under the preview: the welcome panel with the colours, or one part's choices. */
@Composable
private fun Panel(editor: Editor, palette: IntArray, look: Looks.Look, glow: Int, height: androidx.compose.ui.unit.Dp) {
    val ui = editor.ui
    val screen = ui.part?.name ?: WELCOME
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
            .background(Kit.Group)
            .navigationBarsPadding()
            .height(height),
    ) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                val forward = depth(targetState) > depth(initialState)
                val sign = if (forward) 1 else -1
                (slideInHorizontally(tween(260)) { sign * it / 4 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(260)) { -sign * it / 4 } + fadeOut(tween(160)))
            },
            label = "Panel",
        ) { key ->
            when (key) {
                WELCOME -> WelcomePanel(editor, palette)
                else -> PartPanel(Part.valueOf(key), editor, palette, look, glow)
            }
        }
    }
}

private const val WELCOME = "welcome"

private fun depth(screen: String) = if (screen == WELCOME) 0 else 1

/** "Discard changes?" in the style of a system alert. */
@Composable
private fun DiscardDialog(editor: Editor) {
    Dialog(onDismissRequest = { editor.ui.confirmDiscard = false }) {
        Column(
            Modifier
                .width(290.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Kit.Raised),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(20.dp))
            KitText(Lang.t("Discard changes?"), 17.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            KitText(
                Lang.t("The look goes back to how it was when you opened Customize."),
                13.sp,
                color = Kit.Muted,
                maxLines = 3,
                align = TextAlign.Center,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 18.dp),
            )
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Kit.Line))
            Row(Modifier.fillMaxWidth().height(48.dp)) {
                DialogButton(Lang.t("Keep editing"), Kit.Accent, FontWeight.SemiBold, Modifier.weight(1f)) { editor.ui.confirmDiscard = false }
                Box(Modifier.width(0.5.dp).height(48.dp).background(Kit.Line))
                DialogButton(Lang.t("Discard"), Kit.Danger, FontWeight.Medium, Modifier.weight(1f)) { editor.discard() }
            }
        }
    }
}

@Composable
private fun DialogButton(text: String, color: Color, weight: FontWeight, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier
            .height(48.dp)
            .background(if (pressed) Kit.Line else Color.Transparent)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        KitText(text, 16.sp, color = color, weight = weight)
    }
}
