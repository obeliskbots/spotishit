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

package com.music.spotui.playlistedit

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.music.spotui.additions.EngineIcon
import com.music.spotui.additions.EngineNames
import com.music.spotui.additions.EngineSearch
import com.music.spotui.additions.PhoneMusic
import com.music.spotui.additions.SongEngine
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary

/** The space above and below the chips. */
private val ChipsMargin = 8.dp
private val ChipGap = 8.dp
private val ChipShape = RoundedCornerShape(50)

/** The space before and after the words of a chip. */
private val ChipEnds = 11.dp

/** How far the first extension reaches below the chip it comes out of. */
private val Tuck = 16.dp

/** Half of this is played ([com.music.spotui.ui.motion.QuickMotion]), as with the filters of the library. */
internal const val CHIPS_MS = 300

@Composable
private fun chipHeight(): Dp = with(LocalDensity.current) { maxOf(32.dp, 24.sp.toDp()) }

/** The room that the line of chips takes above the list. */
@Composable
internal fun chipsHeight(): Dp = chipHeight() + ChipsMargin * 2

/** The name of [engine] on screen: the phone's is a word, all others are names. */
internal fun nameOf(engine: SongEngine): String = nameOf(engine.id, engine.name)

private fun nameOf(id: String, name: String): String = if (id == PhoneMusic.ID) Lang.t(name) else Lang.name(name)

/** One line of chips, each an engine to search, while the listener types. */
@Composable
internal fun EngineChips(engines: EngineSearch, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ChipGap),
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = ChipsMargin),
    ) {
        engines.chips.forEach { (id, name) ->
            val seen = Modifier.seenWhen(id == engines.chosen)
            if (id == EngineSearch.ALL) {
                NameChip(Lang.t(name), selected = id == engines.chosen, seen) { engines.chosen = id }
            } else {
                EngineChip(id, name, selected = id == engines.chosen, first = false, seen) { engines.chosen = id }
            }
        }
    }
}

/**
 * The chips of the [sources], the lists of the page. "Extensions" opens as the official app
 * opens "Following" out of "Music": its chip moves to the start behind a close button, the other
 * chips leave, and the extensions slide out from behind it, each with its icon.
 */
@Composable
internal fun SourceChips(
    sources: List<AddSource>,
    source: AddSource,
    onSource: (AddSource) -> Unit,
    engines: EngineSearch,
    modifier: Modifier = Modifier,
) {
    val opened = source == AddSource.EXTENSIONS
    val opening = animateFloatAsState(if (opened) 1f else 0f, tween(CHIPS_MS, easing = FastOutSlowInEasing), label = "extensions")
    val extensionsShown by remember { derivedStateOf { opening.value > 0f } }
    val chipsShown by remember { derivedStateOf { opening.value < 1f } }
    val scroll = rememberScrollState()
    val extension = engines.extension
    val first = engines.extensions.firstOrNull()
    LaunchedEffect(extension) { if (extension === first) scroll.animateScrollTo(0) }

    @Composable
    fun chip(entry: AddSource) = NameChip(
        Lang.t(entry.label), selected = entry == source,
        if (entry == AddSource.EXTENSIONS) Modifier.setOff() else Modifier.seenWhen(entry == source),
    ) { onSource(entry) }

    val base = sources.indexOf(AddSource.EXTENSIONS)
    Box(
        modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = ChipsMargin),
    ) {
        OpeningRow(
            opening = opening,
            close = { if (extensionsShown) CloseChip { onSource(AddSource.SONGS) } },
            before = { if (chipsShown) sources.take(base.coerceAtLeast(0)).forEach { chip(it) } },
            base = { if (base >= 0) chip(AddSource.EXTENSIONS) },
            after = { if (chipsShown) sources.drop(base + 1).forEach { chip(it) } },
            inner = {
                if (extensionsShown) engines.extensions.forEach { engine ->
                    val chosen = engine === extension
                    // The first one is seen with the row at its start, the others once they are in their places.
                    val seen = Modifier.seenWhen(chosen && engine !== first && !chipsShown)
                    EngineChip(engine.id, engine.name, chosen, first = engine === first, seen) { engines.choose(engine) }
                }
            },
        )
    }
}

/**
 * A line of chips that opens at its [base]. Closed, it is [before], [base] and [after] in a row.
 * Open, it is [close], [base] and the [inner] ones, the first of which reaches below [base]. In between
 * they come out from behind [base] like cards of a hand. [opening], from 0 to 1, is read only
 * while the parts are placed, so the motion composes and measures nothing again.
 */
@Composable
private fun OpeningRow(
    opening: State<Float>,
    close: @Composable () -> Unit,
    before: @Composable () -> Unit,
    base: @Composable () -> Unit,
    after: @Composable () -> Unit,
    inner: @Composable () -> Unit,
) {
    Layout(contents = listOf(close, before, base, after, inner)) { parts, _ ->
        val (closes, befores, bases, afters, cards) = parts.map { part -> part.map { it.measure(Constraints()) } }
        val gap = ChipGap.roundToPx()
        val chips = befores + bases + afters
        val openStart = closes.sumOf { it.width + gap }
        val openWidth = openStart + bases.sumOf { it.width } + cards.sumOf { it.width + gap } - if (cards.isEmpty()) 0 else Tuck.roundToPx() + gap
        val width = maxOf(chips.sumOf { it.width + gap } - gap, openWidth)
        val height = (chips + closes + cards).maxOfOrNull { it.height } ?: 0
        layout(width.coerceAtLeast(0), height) {
            val open = opening.value
            fun middle(part: Placeable) = (height - part.height) / 2
            closes.forEach { part ->
                part.placeRelativeWithLayer(0, middle(part)) {
                    alpha = open
                    scaleX = lerp(0.7f, 1f, open)
                    scaleY = scaleX
                }
            }
            var chipAt = 0
            fun chip(part: Placeable) = part.placeRelativeWithLayer(chipAt, middle(part)) { alpha = (1f - open * 2f).coerceAtLeast(0f) }
                .also { chipAt += part.width + gap }
            befores.forEach(::chip)
            val chosen = bases.firstOrNull()
            if (chosen == null) {
                afters.forEach(::chip)
                return@layout
            }
            val chosenAt = lerp(chipAt, openStart, open)
            chosen.placeRelative(chosenAt, middle(chosen), zIndex = 2f)
            chipAt += chosen.width + gap
            afters.forEach(::chip)
            var cardAt = openStart + chosen.width - Tuck.roundToPx()
            cards.forEachIndexed { index, card ->
                val at = lerp(chosenAt + chosen.width / 2, cardAt, open)
                card.placeRelativeWithLayer(at, middle(card), zIndex = 1f - index * 0.01f) {
                    alpha = ((open - 0.3f) / 0.5f).coerceIn(0f, 1f)
                }
                cardAt += card.width + gap
            }
        }
    }
}

@Composable
private fun NameChip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.height(chipHeight()).chip(selected, onClick).padding(horizontal = ChipEnds),
    ) {
        Text(label, color = inkOn(selected), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Closes "Extensions". */
@Composable
private fun CloseChip(onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(chipHeight())
            .chip(selected = null, onClick)
            .semantics { contentDescription = Lang.t("Clear filters") },
    ) {
        Icon(Icons.Filled.Close, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(18.dp))
    }
}

/**
 * The engine [id] with its icon and the part of its [name] that the icon does not say
 * ([EngineNames.besideMark]). The [first] extension leaves room for the chip that covers its edge.
 */
@Composable
private fun EngineChip(id: String, name: String, selected: Boolean, first: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ink = inkOn(selected)
    val fullName = nameOf(id, name)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .height(chipHeight())
            .chip(selected, onClick)
            .padding(start = (if (first) Tuck else 0.dp) + ChipEnds, end = ChipEnds),
    ) {
        EngineIcon(id, 16.dp, ink, Modifier.clearAndSetSemantics {}, name)
        Text(
            if (id == PhoneMusic.ID) fullName else Lang.name(EngineNames.besideMark(name)),
            color = ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.semantics { contentDescription = fullName },
        )
    }
}

/** The colour of what is written on a chip. */
@Composable
private fun inkOn(selected: Boolean): Color {
    val ink by animateColorAsState(if (selected) onAccent() else ZiroTextPrimary, tween(120), label = "chip ink")
    return ink
}

/** The face of a chip: it shrinks a little below the finger, and the [selected] one takes the accent. */
@Composable
private fun Modifier.chip(selected: Boolean?, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.95f else 1f, tween(90), label = "chip press")
    val fill = animateColorAsState(if (selected == true) ZiroRed else ZiroSurfaceRaised, tween(120), label = "chip fill")
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clip(ChipShape)
        .drawBehind { drawRect(fill.value) }
        .then(if (selected == null) Modifier else Modifier.semantics { role = Role.Tab }.choice(selected))
        .clickable(interactionSource = source, indication = null, onClick = onClick)
}

/** Draws an edge in the colour of the page around the chip, which sets it off from the one that comes out from behind it. */
private fun Modifier.setOff(): Modifier = drawBehind {
    val edge = 2.dp.toPx()
    drawRoundRect(AppBackground, Offset(-edge, -edge), Size(size.width + edge * 2, size.height + edge * 2), CornerRadius(size.height / 2 + edge))
}

/** Scrolls a chip that is partly off the screen fully into view when it becomes the [chosen] one. */
@Composable
private fun Modifier.seenWhen(chosen: Boolean): Modifier {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(chosen) { if (chosen) requester.bringIntoView() }
    return bringIntoViewRequester(requester)
}
