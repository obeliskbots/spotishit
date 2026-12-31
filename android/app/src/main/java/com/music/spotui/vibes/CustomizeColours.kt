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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.stream.ThemeFiles
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.rememberCopyLabel
import com.music.spotui.ui.theme.MontserratSans
import kotlinx.coroutines.delay

/*
 * The Colours panel of the Customize editor: ready-made themes, a picker for any colour, and
 * sharing. Everything here changes colours and nothing else.
 */

/** What the colour rows show: the themes with their names, the colours in use and whether they are the listener's own. */
internal class PaletteList(val items: List<Pair<String, String>>, val current: String, val own: Boolean)

@Composable
internal fun rememberPalettes(context: Context, revision: Int, all: Boolean): PaletteList = remember(revision, all) {
    val current = ThemeStore.current(context)
    val saved = savedColours(context)
    val names = Appearance.FEATURED_COLOURS + (if (all) ThemeStore.NAMES.filter { it !in Appearance.FEATURED_COLOURS } else emptyList())
    val ready = names.mapNotNull { name -> ThemeStore.paletteNamed(name)?.let { name to it } }
    val known = ThemeStore.PALETTES.contains(current) || saved.any { it.second == current }
    // A ready-made theme from further down the list is put first while it is in use.
    val shown = ready + saved
    val used = if (known && shown.none { it.second == current }) listOf(ThemeStore.currentName(context) to current) else emptyList()
    PaletteList(used + shown, current, !known)
}

/** The tile that opens the colour picker; it shows the listener's own colours once there are any. */
@Composable
internal fun PickTile(selected: Boolean, onClick: () -> Unit) {
    ChoiceTile(Lang.t(if (selected) "Yours" else "Pick"), selected, onClick, width = 64.dp, height = 64.dp, circle = true) {
        Canvas(Modifier.fillMaxSize()) { drawColourWheel() }
    }
}

/** A colour theme as a round swatch: background, accent and highlight. */
@Composable
internal fun PaletteTile(name: String, palette: String, selected: Boolean, onClick: () -> Unit) {
    val c = remember(palette) { runCatching { ThemeStore.palette(palette) }.getOrDefault(ThemeStore.DEFAULT) }
    ChoiceTile(name, selected, onClick, width = 64.dp, height = 64.dp, circle = true) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color(c[0]))
            drawArc(Color(c[6]), 0f, 180f, useCenter = true)
            drawCircle(Color(c[8]), size.minDimension * 0.15f, Offset(size.width * 0.5f, size.height * 0.3f))
        }
    }
}

/** The colours a picker can change, in the order the panel lists them: one for everything, then the roles people look for first. */
private val TARGETS = listOf(EditorUi.PICK_SEED, ColourMatch.BACKGROUND, ColourMatch.ACCENT, ColourMatch.TEXT, ColourMatch.HIGHLIGHT, 1, 2, 3, 5, 9, 7)

/** Short names of the roles, in the order of [ThemeStore.ROLES]. */
private val ROLE_NAMES = listOf("Background", "Cards", "Raised", "Buttons", "Text", "Small text", "Accent", "Lines", "Highlight", "Quiet text")

@Composable
internal fun ColourChoices(editor: Editor) {
    val context = LocalContext.current
    val ui = editor.ui
    val revision = ui.revision
    val stored = remember(revision) { ThemeStore.palette(ThemeStore.current(context)) }
    val amoled = remember(revision) { ThemeStore.amoled(context) }
    var draft by remember { mutableStateOf<IntArray?>(null) }
    val palette = draft ?: stored
    // The panel can close while a finger is still on the picker; the colours shown meanwhile were not chosen.
    DisposableEffect(Unit) { onDispose { ThemeStore.draft(context, null) } }

    Spacer(Modifier.height(8.dp))
    ChoiceRow(TARGETS, initial = TARGETS.indexOf(ui.picking).coerceAtLeast(0)) { target ->
        val all = target == EditorUi.PICK_SEED
        ChoiceTile(Lang.t(if (all) "Everything" else ROLE_NAMES[target]), target == ui.picking, onClick = { ui.picking = target }, width = 64.dp, height = 46.dp, corner = 12.dp) {
            if (all) {
                Canvas(Modifier.fillMaxSize()) {
                    val step = size.width / 4
                    intArrayOf(0, 2, 6, 8).forEachIndexed { i, role -> drawRect(Color(palette[role]), Offset(step * i, 0f), androidx.compose.ui.geometry.Size(step + 1f, size.height)) }
                }
            } else {
                Box(Modifier.fillMaxSize().background(Color(palette[target])))
            }
        }
    }

    fun made(colour: Int): IntArray = when (ui.picking) {
        EditorUi.PICK_SEED -> ColourMatch.around(colour)
        ColourMatch.BACKGROUND -> ColourMatch.background(stored, colour)
        ColourMatch.TEXT -> ColourMatch.text(stored, colour)
        ColourMatch.ACCENT -> ColourMatch.accent(stored, colour)
        else -> ColourMatch.role(stored, ui.picking, colour)
    }
    val shown = remember(stored, ui.picking) {
        if (ui.picking == EditorUi.PICK_SEED) ui.seed?.takeIf { ColourMatch.around(it).contentEquals(stored) } ?: stored[ColourMatch.ACCENT]
        else stored[ui.picking]
    }
    ColourPicker(
        colour = shown,
        key = ui.picking,
        onMove = { colour ->
            val next = made(colour)
            draft = next
            ThemeStore.draft(context, next)
        },
        onPick = { colour ->
            draft = null
            val next = made(colour)
            if (ui.picking == EditorUi.PICK_SEED) ui.seed = colour
            editor.change {
                // A page colour the listener picks replaces the pure black page.
                val page = ui.picking == EditorUi.PICK_SEED || ui.picking == ColourMatch.BACKGROUND
                if (page && ThemeStore.amoled(context)) ThemeStore.amoled(context, false)
                Appearance.applyPalette(context, Appearance.OWN_COLOURS, ThemeStore.encode(next))
            }
            // Nothing is stored when the colours stay the same, so the ones shown while picking are put back here.
            ThemeStore.draft(context, null)
        },
    )

    Section(editor, "Ready-made")
    val colours = rememberPalettes(context, revision, all = true)
    ChoiceRow(colours.items, expanded = true, side = 64.dp) { (name, value) ->
        PaletteTile(Lang.t(name), value, value == colours.current) { editor.colours(name, value) }
    }
    Spacer(Modifier.height(14.dp))
    KitGroup {
        SwitchRow(Lang.t("Pure black"), null, amoled) { on -> editor.change { ThemeStore.amoled(context, on) } }
    }
    Section(editor, "Share")
    ColourSharing(editor)
}

/**
 * Picks any colour: a field of strength and brightness, a strip of hues, and the colour's hex code,
 * which can be typed. [onMove] follows the finger; [onPick] runs when it lifts or a code is typed.
 * [key] names what is being coloured, so the picker starts again from [colour] when it changes.
 */
@Composable
private fun ColourPicker(colour: Int, key: Int, onMove: (Int) -> Unit, onPick: (Int) -> Unit) {
    var hue by remember(key) { mutableFloatStateOf(ThemeStore.hsv(colour)[0]) }
    var strength by remember(key) { mutableFloatStateOf(ThemeStore.hsv(colour)[1]) }
    var light by remember(key) { mutableFloatStateOf(ThemeStore.hsv(colour)[2]) }
    val here = ThemeStore.color(hue % 360f, strength, light)
    // Undo, a theme or a typed code moves the handles; a grey or black colour keeps the last hue.
    LaunchedEffect(colour, key) {
        if (ThemeStore.color(hue % 360f, strength, light) != colour) {
            val hsv = ThemeStore.hsv(colour)
            if (hsv[1] > 0.01f && hsv[2] > 0.01f) hue = hsv[0]
            if (hsv[2] > 0.01f) strength = hsv[1]
            light = hsv[2]
        }
    }
    val move by rememberUpdatedState(onMove)
    val pick by rememberUpdatedState(onPick)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 14.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(128.dp)
                .semantics { contentDescription = Lang.t("Colour") }
                .touches({ x, y ->
                    strength = x
                    light = 1f - y
                    move(ThemeStore.color(hue % 360f, strength, light))
                }) { pick(ThemeStore.color(hue % 360f, strength, light)) },
        ) {
            val corner = CornerRadius(14.dp.toPx())
            drawRoundRect(Brush.horizontalGradient(listOf(Color.White, Color(ThemeStore.color(hue % 360f, 1f, 1f)))), cornerRadius = corner)
            drawRoundRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)), cornerRadius = corner)
            val r = 11.dp.toPx()
            val at = Offset((strength * size.width).coerceIn(r, size.width - r), ((1f - light) * size.height).coerceIn(r, size.height - r))
            drawCircle(Color.Black.copy(alpha = 0.35f), r + 1.5.dp.toPx(), at)
            drawCircle(Color.White, r, at)
            drawCircle(Color(here), r - 3.dp.toPx(), at)
        }
        Canvas(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .height(40.dp)
                .semantics { contentDescription = Lang.t("Hue") }
                .touches({ x, _ ->
                    hue = x * 359.9f
                    move(ThemeStore.color(hue, strength, light))
                }) { pick(ThemeStore.color(hue, strength, light)) },
        ) {
            val line = 18.dp.toPx()
            val y = size.height / 2
            drawRoundRect(
                Brush.horizontalGradient((0..6).map { Color(ThemeStore.color(it * 60f % 360f, 1f, 1f)) }),
                Offset(0f, y - line / 2), androidx.compose.ui.geometry.Size(size.width, line), CornerRadius(line / 2),
            )
            val r = 14.dp.toPx()
            val at = Offset((hue / 360f * size.width).coerceIn(r, size.width - r), y)
            drawCircle(Color.Black.copy(alpha = 0.3f), r + 1.5.dp.toPx(), at)
            drawCircle(Color.White, r, at)
            drawCircle(Color(ThemeStore.color(hue % 360f, 1f, 1f)), r - 4.dp.toPx(), at)
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HexField(here) { pick(it) }
            Row(Modifier.weight(1f).padding(start = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                rememberCoverSwatches().forEach { swatch ->
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color(swatch))
                            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) { pick(swatch) }
                            .semantics { contentDescription = "#" + ColourMatch.hex(swatch) },
                    )
                }
            }
        }
    }
}

/** Reports the place of a finger as fractions of the element from the first touch on, and [done] when it lifts. */
@Composable
internal fun Modifier.touches(at: (Float, Float) -> Unit, done: () -> Unit): Modifier {
    val move by rememberUpdatedState(at)
    val lift by rememberUpdatedState(done)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            fun send(p: Offset) = move((p.x / size.width).coerceIn(0f, 1f), (p.y / size.height).coerceIn(0f, 1f))
            down.consume()
            send(down.position)
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    change.consume()
                    break
                }
                // Every move is taken, so the panel does not scroll under the finger.
                change.consume()
                send(change.position)
            }
            lift()
        }
    }
}

/** The hex code of [colour] in a box; typing a whole code picks it. */
@Composable
private fun HexField(colour: Int, onPick: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    // The text while the field is in use; the code of the colour otherwise.
    var typed by remember { mutableStateOf<TextFieldValue?>(null) }
    val code = ColourMatch.hex(colour)
    fun take(text: String) = ColourMatch.parse(text)?.let { if (it != colour) onPick(it) }
    var used by remember { mutableStateOf(false) }
    val box = remember { BringIntoViewRequester() }
    val room = with(LocalDensity.current) { 54.dp.toPx() }
    // The touch that opens the field also places the cursor. The whole code is selected after that,
    // so typing replaces it.
    LaunchedEffect(used) {
        if (!used) return@LaunchedEffect
        delay(80)
        typed = typed?.let { it.copy(selection = TextRange(0, it.text.length)) }
        // Only the cursor's line is kept above the keyboard by itself; the whole box should be.
        delay(320)
        box.bringIntoView(Rect(0f, 0f, 1f, room))
    }
    Row(
        Modifier
            .bringIntoViewRequester(box)
            .width(142.dp)
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Kit.Raised)
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Color(colour)).border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(8.dp)))
        KitText("#", 16.sp, color = Kit.Muted, weight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp, end = 2.dp))
        BasicTextField(
            value = typed ?: TextFieldValue(code),
            onValueChange = { next ->
                // A pasted code may come with its sign, in lower case, or as 8-digit ARGB.
                val digits = next.text.filter { it.digitToIntOrNull(16) != null }.uppercase()
                val clean = (if (digits.length == 8) digits.takeLast(6) else digits).take(6)
                val before = next.text.substring(0, next.selection.end.coerceIn(0, next.text.length))
                val keptBefore = before.count { it.digitToIntOrNull(16) != null }
                val at = (keptBefore - (digits.length - clean.length)).coerceIn(0, clean.length)
                typed = next.copy(text = clean, selection = if (clean == next.text) next.selection else TextRange(at))
                if (clean.length == 6) take(clean)
            },
            singleLine = true,
            textStyle = TextStyle(color = Kit.Text, fontSize = 16.sp, fontFamily = MontserratSans, fontWeight = FontWeight.SemiBold),
            cursorBrush = SolidColor(Kit.Accent),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                typed?.let { take(it.text) }
                focus.clearFocus()
            }),
            modifier = Modifier
                .weight(1f)
                .roomForKeyboard()
                .onFocusChanged {
                    used = it.isFocused
                    typed = if (it.isFocused) TextFieldValue(code, TextRange(0, code.length)) else null
                }
                .semantics { contentDescription = Lang.t("Colour code") },
        )
    }
}

/** Up to four colours taken from the cover of the song that is playing. */
@Composable
private fun rememberCoverSwatches(): List<Int> {
    val url = com.music.spotui.di.SongPlayer.currentState()?.coverUri?.value
    val picture = rememberPicture(url, 48)
    return remember(picture) { picture?.let { coverSwatches(it) }.orEmpty() }
}

/** The colours that stand out most in [picture] and differ from each other. */
internal fun coverSwatches(picture: Bitmap, count: Int = 4): List<Int> {
    val readable = if (picture.config == Bitmap.Config.HARDWARE) picture.copy(Bitmap.Config.ARGB_8888, false) ?: return emptyList() else picture
    val votes = HashMap<Int, FloatArray>()
    for (y in 0 until readable.height step 2) for (x in 0 until readable.width step 2) {
        val c = readable.getPixel(x, y)
        // Neighbouring shades vote together; strong colours count for more than greys.
        val bucket = (c shr 21 and 7 shl 6) or (c shr 13 and 7 shl 3) or (c shr 5 and 7)
        val hsv = ThemeStore.hsv(c)
        val weight = 0.15f + hsv[1] * hsv[2]
        val sum = votes.getOrPut(bucket) { FloatArray(4) }
        sum[0] += (c shr 16 and 255) * weight
        sum[1] += (c shr 8 and 255) * weight
        sum[2] += (c and 255) * weight
        sum[3] += weight
    }
    val ranked = votes.values.sortedByDescending { it[3] }.map { (0xFF shl 24) or ((it[0] / it[3]).toInt() shl 16) or ((it[1] / it[3]).toInt() shl 8) or (it[2] / it[3]).toInt() }
    val out = ArrayList<Int>()
    for (c in ranked) {
        fun apart(o: Int): Int = listOf(16, 8, 0).sumOf { kotlin.math.abs((c shr it and 255) - (o shr it and 255)) }
        if (out.all { apart(it) > 90 }) out.add(c)
        if (out.size == count) break
    }
    return out
}

/** Copying the colours as a code or saving them to a file, and opening colours from either. */
@Composable
private fun ColourSharing(editor: Editor) {
    val context = LocalContext.current
    val ui = editor.ui
    val receiver = remember(editor) {
        object : ThemeFiles.Receiver {
            override fun opened(name: String?, colors: IntArray?) {
                if (colors == null) return
                editor.colours(name ?: "Imported theme", ThemeStore.encode(colors))
            }

            override fun notice(text: String?) {
                if (!text.isNullOrBlank()) ui.notice = Lang.t(text)
            }
        }
    }
    // The file screen keeps only a weak reference to its receiver, so the editor holds it.
    ui.fileReceiver = receiver
    val clipboard = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    val copyLabel = rememberCopyLabel("Copy")
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ShareButton(copyLabel.text, Modifier.weight(1f)) {
            val code = ThemeStore.share(ThemeStore.currentName(context), ThemeStore.palette(ThemeStore.current(context)))
            clipboard.setPrimaryClip(ClipData.newPlainText("Spotishit colours", code))
            copyLabel.confirm()
        }
        ShareButton("Paste", Modifier.weight(1f)) {
            val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            val name = arrayOf("")
            val one = ColourMatch.parse(text)
            val colours = try { ThemeStore.fromFile(text, name) } catch (_: Exception) { null }
            when {
                colours != null -> editor.colours(name[0].ifBlank { "Imported theme" }, ThemeStore.encode(colours))
                // A plain hex code works too.
                one != null -> editor.colours(Appearance.OWN_COLOURS, Appearance.grow(one)).also { ui.seed = one }
                else -> ui.notice = Lang.t("No colours copied")
            }
        }
        ShareButton("Save", Modifier.weight(1f)) {
            ThemeFiles.save(context, ThemeStore.currentName(context), ThemeStore.palette(ThemeStore.current(context)), receiver)
        }
        ShareButton("Open", Modifier.weight(1f)) { ThemeFiles.open(context, receiver) }
    }
}

@Composable
private fun ShareButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (pressed) Kit.Line else Kit.Raised)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        KitText(Lang.t(text), 14.sp, weight = FontWeight.SemiBold)
    }
}
