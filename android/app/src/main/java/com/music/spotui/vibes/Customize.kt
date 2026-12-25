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

import android.content.Context
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import com.music.spotui.R
import com.music.spotui.stream.Lang
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.HiddenUiRelease
import com.music.spotui.ui.theme.AppFonts
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.lang.ref.WeakReference

/**
 * The Customize editor, the one place for how Spotishit looks. The running app moves into a
 * smaller frame at the top of the screen and a panel of choices opens under it; tapping a part of
 * the app (the glow, the tab bar, the Now Playing bar, the cover and so on) opens that part's
 * choices. Every choice is applied to the app at once. Undo steps back, Cancel puts back the look
 * the editor opened with, and Done keeps it.
 */
object Customize {
    private const val HOLD = "customize editor"

    /** The name under which an open editor is kept with the activity's state. */
    private const val KEPT = "customize editor"

    private var host = WeakReference<CustomizeHost>(null)

    /**
     * Opens the editor over the app. [part] opens one part's panel straight away: "designs",
     * "colours", "font", "style", "shapes", "glow", "mini", "seek-bar", "decorations", "buttons",
     * "cover", "home-layout", "chips" or "library".
     */
    @JvmStatic
    @JvmOverloads
    fun open(context: Context, part: String? = null) {
        val ui = CustomizeMode.ui ?: run {
            Lang.init(context)
            ThemeStore.init(context)
            Vibes.load(context)
            AppFonts.load(context)
            EditorUi(Appearance.capture(context)).also {
                CustomizeMode.regions.clear()
                CustomizeMode.ui = it
            }
        }
        partNamed(part)?.let { ui.show(it) }
        host.get()?.attach(ui, animate = true)
    }

    /** The part that [name] opens, as Settings and Settings search name it. */
    internal fun partNamed(name: String?): Part? = when (name) {
        "designs" -> Part.DESIGNS
        "colours" -> Part.COLOURS
        "font" -> Part.FONT
        "style" -> Part.TABS
        "shapes" -> Part.SHAPES
        "glow" -> Part.BACKGROUND
        "mini" -> Part.MINI
        "seek-bar" -> Part.SEEK
        "decorations" -> Part.DECOR
        "buttons" -> Part.BUTTONS
        "cover" -> Part.COVER
        "home-layout" -> Part.LAYOUT
        "chips" -> Part.CHIPS
        "library" -> Part.LIBRARY_LAYOUT
        else -> null
    }

    /** Lets the editor open over [activity], whose content is held by [stage]. An open editor continues there. */
    internal fun register(activity: ComponentActivity, stage: CustomizeStage) {
        continueFrom(activity)
        val next = CustomizeHost(activity, stage)
        host = WeakReference(next)
        // The stage keeps the host for as long as the activity's views exist.
        stage.tag = next
        CustomizeMode.ui?.let { ui -> stage.post { if (CustomizeMode.ui === ui) next.attach(ui, animate = false) } }
    }

    /**
     * Keeps an open editor with the state of [activity] and continues one that Android ended together
     * with the app's process: the look is applied while it is being tried, so without the look the
     * editor opened with nothing could put that one back. Undo starts again.
     */
    private fun continueFrom(activity: ComponentActivity) {
        val state = activity.savedStateRegistry
        val kept = state.consumeRestoredStateForKey(KEPT)
        if (CustomizeMode.ui == null) kept?.let { EditorUi.read(it) }?.let { ui ->
            Lang.init(activity)
            ThemeStore.init(activity)
            Vibes.load(activity)
            AppFonts.load(activity)
            CustomizeMode.ui = ui
        }
        state.registerSavedStateProvider(KEPT) { CustomizeMode.ui?.takeIf { it.closing == Closing.NO }?.write() ?: Bundle() }
    }

    /** Keeps the app's screens in memory while the editor is open, since only its opening look and page are saved. */
    internal fun hold(on: Boolean) = if (on) HiddenUiRelease.hold(HOLD) else HiddenUiRelease.unhold(HOLD)
}

/** Shows the editor's own view over the app's [stage] in [activity]. */
internal class CustomizeHost(private val activity: ComponentActivity, private val stage: CustomizeStage) {
    private var view: ComposeView? = null

    /** The window's keyboard mode outside the editor. */
    private var inputMode = 0

    fun attach(ui: EditorUi, animate: Boolean) {
        if (view != null) return
        val parent = stage.parent as? ViewGroup ?: return
        parent.setBackgroundColor(Kit.Background.toArgb())
        stage.editing = true
        Customize.hold(true)
        // Changed by the editor's text fields, see [roomForKeyboard].
        inputMode = activity.window.attributes.softInputMode
        val editor = ComposeView(activity).apply {
            id = R.id.customize_editor
            setContent { CustomizeScreen(ui, stage, animate) { detach(ui) } }
        }
        view = editor
        parent.addView(editor, parent.indexOfChild(stage) + 1, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun detach(ui: EditorUi) {
        val editor = view ?: return
        view = null
        activity.window.setSoftInputMode(inputMode)
        stage.editing = false
        stage.onTap = null
        (editor.parent as? ViewGroup)?.apply {
            background = null
            // Removed after this frame: the call comes from the editor's own composition.
            post { removeView(editor) }
        }
        Customize.hold(false)
        if (CustomizeMode.ui === ui) CustomizeMode.ui = null
        CustomizeMode.regions.clear()
        CustomizeMode.playingDemo = null
        ThemeStore.draft(activity, null)
    }
}

/** What happens when the editor closes: nothing yet, back to where it was opened, or on in the edited app. */
internal enum class Closing { NO, BACK, STAY }

/** The editor's state. It outlives the screen while the activity is recreated. */
internal class EditorUi(
    /** The look when the editor opened, which Cancel puts back. */
    val start: AppearanceSnapshot,
) {
    /** The screen of the app being edited. */
    var page by mutableStateOf(EditorPage.HOME)

    /** The part whose panel is open, or null for the first panel. */
    var part by mutableStateOf<Part?>(null)

    /** True once the app has moved to the edited screen. */
    var entered = false

    var closing by mutableStateOf(Closing.NO)

    /** True while a choice is being looked for by name. */
    var searching by mutableStateOf(false)
    var query by mutableStateOf("")

    /** The heading in the open panel that a search result asks to show, or null. */
    var reveal by mutableStateOf<String?>(null)

    /** Choice rows opened with "See all", by name. */
    val expanded = mutableStateMapOf<String, Boolean>()

    /** Counts changes, so everything read from the stores is read again. */
    var revision by mutableIntStateOf(0)

    /** The role of the colour being picked, as an index of [ThemeStore.ROLES], or [PICK_SEED]. */
    var picking by mutableIntStateOf(PICK_SEED)

    /** The colour the last theme of the listener's own was made around, so the picker can show it again. */
    var seed: Int? = null

    /** The receiver of a colours file being saved or opened, held here because the file screen keeps it weakly. */
    var fileReceiver: Any? = null

    /** The looks Undo steps back through, oldest first. */
    val history = mutableStateListOf<AppearanceSnapshot>()

    /** The looks Redo steps forward through, the next one last. */
    val future = mutableStateListOf<AppearanceSnapshot>()

    /** A short message shown over the app. */
    var notice by mutableStateOf<String?>(null)

    /** True while "Discard changes?" is asked. */
    var confirmDiscard by mutableStateOf(false)

    /** Opens the panel for [next], moving to a screen that shows it. */
    fun show(next: Part) {
        if (next !in EditorPage.EVERYWHERE && next !in page.parts) {
            EditorPage.entries.firstOrNull { next in it.parts }?.let { page = it }
        }
        part = next
    }

    /**
     * What is kept when Android ends the app's process: the look the editor opened with, the page and
     * the part. The look is written as bytes, so the rest of the activity's state can be read by an
     * updated app whose classes differ.
     */
    fun write(): Bundle = Bundle().apply {
        val bytes = ByteArrayOutputStream()
        ObjectOutputStream(bytes).use { it.writeObject(start) }
        putByteArray("start", bytes.toByteArray())
        putString("page", page.name)
        putString("part", part?.name)
    }

    companion object {
        /** The editor kept by [write], or null when there is none or it comes from another version of the app. */
        fun read(kept: Bundle): EditorUi? = runCatching {
            val bytes = kept.getByteArray("start") ?: return null
            EditorUi(ObjectInputStream(bytes.inputStream()).use { it.readObject() as AppearanceSnapshot }).apply {
                page = EditorPage.valueOf(kept.getString("page").orEmpty())
                part = kept.getString("part")?.let(Part::valueOf)
                // The app's own saved pages include the one the editor is on.
                entered = true
            }
        }.getOrNull()

        /** [picking] while one colour is picked and the others are made to match it. */
        const val PICK_SEED = -1
    }
}

/** The editor's actions, shared by the screen and the panels. */
internal class Editor(val ui: EditorUi, val context: Context) {
    /** Runs [block], which changes the look, and records the look before it for Undo. */
    fun change(block: () -> Unit) {
        val before = Appearance.capture(context)
        block()
        record(before)
    }

    /** Records [before] for Undo when the look is no longer the same, for changes made while a finger moved. */
    fun record(before: AppearanceSnapshot) {
        if (Appearance.capture(context) != before) {
            ui.history.add(before)
            while (ui.history.size > MAX_UNDO) ui.history.removeAt(0)
            ui.future.clear()
        }
        ui.revision++
    }

    /** Puts back the look before the last change. */
    fun undo() {
        val last = ui.history.removeLastOrNull() ?: return
        ui.future.add(Appearance.capture(context))
        Appearance.restore(context, last)
        ui.revision++
    }

    /** Puts back the look the last Undo removed. */
    fun redo() {
        val next = ui.future.removeLastOrNull() ?: return
        ui.history.add(Appearance.capture(context))
        Appearance.restore(context, next)
        ui.revision++
    }

    /** Applies the colours [palette] (in [ThemeStore] text format) under [name], and nothing else. */
    fun colours(name: String, palette: String) = change { Appearance.applyPalette(context, name, palette) }

    /** Applies a premade design: colours, bars, fonts and effects together. */
    fun design(design: Design) = change { design.apply(context) }

    /** Deletes a font the listener added; text set in it goes back to Montserrat. */
    fun forget(font: com.music.spotui.ui.theme.AppFont) {
        AppFonts.remove(context, font)
        ui.revision++
    }

    /** Puts back the standard look; Undo can bring the old one back. */
    fun resetAll() {
        change { Appearance.resetAll(context) }
        ui.part = null
    }

    /** Opens the panel for [part], moving to a screen that shows it. */
    fun select(part: Part) {
        ui.reveal = null
        ui.show(part)
        CustomizeMode.playingDemo = if (part == Part.COVER) true else null
    }

    /** Moves to [page], closing a panel the page has no part for. */
    fun turn(page: EditorPage) {
        ui.page = page
        ui.part?.let { if (it !in EditorPage.EVERYWHERE && it !in page.parts) ui.part = null }
        CustomizeMode.playingDemo = null
    }

    /** Steps back from the search or a part to the first panel. Returns false when there was nothing to close. */
    fun back(): Boolean {
        if (ui.searching) {
            ui.searching = false
            ui.query = ""
            return true
        }
        if (ui.part == null) return false
        ui.part = null
        CustomizeMode.playingDemo = null
        return true
    }

    /** Keeps the look and closes the editor, staying in the app when it looks different now. */
    fun done() {
        if (ui.closing != Closing.NO) return
        ui.closing = if (Appearance.capture(context) == ui.start) Closing.BACK else Closing.STAY
    }

    /** Closes the editor, asking first when Cancel would throw changes away. */
    fun cancel() {
        if (Appearance.capture(context) == ui.start) ui.closing = Closing.BACK else ui.confirmDiscard = true
    }

    /** Puts back the look the editor opened with and closes it. */
    fun discard() {
        ui.confirmDiscard = false
        Appearance.restore(context, ui.start)
        ui.closing = Closing.BACK
    }

    private companion object {
        const val MAX_UNDO = 40
    }
}
