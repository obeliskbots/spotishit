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
package com.music.spotui.downloads

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.music.spotui.lossless.LosslessVerdict
import com.music.spotui.quality.QualityMark
import com.music.spotui.quality.QualityMarkIcon
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsKit
import com.music.spotui.ui.theme.AppSans

/*
 * Shared parts of the download sheet and the Downloads page. Both use the fixed true-black
 * palette of the Settings screens (SettingsKit), whose layout follows BitChord (GPL-3.0, credited
 * in NOTICE.md), so they look the same whatever colours the listener picks.
 */

/** The fixed colours of the download screens. */
internal object DownloadColors {
    val Group = Color(SettingsKit.GROUP)
    val Raised = Color(SettingsKit.PRESSED)
    val Line = Color(SettingsKit.LINE)
    val Text = Color(SettingsKit.TEXT)
    val Muted = Color(SettingsKit.MUTED)
    val Faint = Color(SettingsKit.FAINT)
    val Accent = Color(SettingsKit.ACCENT)
    val Danger = Color(SettingsKit.DANGER)
    /** Track of a progress bar. */
    val Track = Color(0xFF3A3A3C)
    /** A file the lossless check found is not what its format suggests. */
    val Warning = Color(0xFFFF9F0A)
}

/** How a [DownloadButton] is drawn. */
internal enum class ButtonStyle { PRIMARY, SECONDARY, DANGER }

/**
 * A full-width button in the iOS style of the Settings screens: a filled green button for the
 * main action, a grey one for the other, and a grey one with red text for actions that stop or
 * remove something. It darkens and shrinks slightly while pressed and does not ripple.
 */
@Composable
internal fun DownloadButton(
    text: String,
    style: ButtonStyle,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(120), label = "button press")
    val fill = when (style) {
        ButtonStyle.PRIMARY -> DownloadColors.Accent
        ButtonStyle.SECONDARY, ButtonStyle.DANGER -> DownloadColors.Raised
    }
    val ink = when (style) {
        ButtonStyle.PRIMARY -> Color.Black
        ButtonStyle.SECONDARY -> DownloadColors.Text
        ButtonStyle.DANGER -> DownloadColors.Danger
    }
    Box(
        modifier
            .height(50.dp)
            .scale(scale)
            .clip(RoundedCornerShape(12.dp))
            .background(fill.copy(alpha = if (!enabled) 0.45f else if (pressed) 0.8f else 1f))
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        DownloadText(Lang.t(text), 16.sp, color = ink.copy(alpha = if (enabled) 1f else 0.6f), weight = FontWeight.SemiBold)
    }
}

/** Text in the app font, one line by default, ending in an ellipsis when it does not fit. */
@Composable
internal fun DownloadText(
    text: String,
    size: TextUnit,
    modifier: Modifier = Modifier,
    color: Color = DownloadColors.Text,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = 1,
) {
    Text(
        text,
        modifier = modifier,
        color = color,
        fontSize = size,
        fontWeight = weight,
        fontFamily = AppSans,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        lineHeight = size * 1.3f,
    )
}

/** [DownloadText] for text with styled spans. */
@Composable
internal fun DownloadText(
    text: AnnotatedString,
    size: TextUnit,
    modifier: Modifier = Modifier,
    color: Color = DownloadColors.Muted,
    maxLines: Int = 1,
) {
    Text(
        text,
        modifier = modifier,
        color = color,
        fontSize = size,
        fontFamily = AppSans,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        inlineContent = SourceLineMarks,
        lineHeight = size * 1.3f,
    )
}

/** A thin rounded progress bar; [fraction] slides to its new value. */
@Composable
internal fun ThinBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp, color: Color = DownloadColors.Accent) {
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(320), label = "bar")
    Box(modifier.height(height).clip(RoundedCornerShape(50)).background(DownloadColors.Track)) {
        if (shown > 0f) {
            Box(Modifier.fillMaxWidth(shown).fillMaxHeight().clip(RoundedCornerShape(50)).background(color))
        }
    }
}

/**
 * The source line of a saved song: the extension that saved it, the format and the lossless
 * check, for example "● SpotiFLAC · FLAC 16-bit" and the check's seal. The green dot marks
 * lossless files the check did not contradict. A verified file ends with the seal, a file made
 * from a lossy source with the warning and "Lossy" ([QualityMarkIcon]), and the check's other
 * findings with their word in orange. Show the line with [SourceLineMarks] as inline content.
 * [nameColor] draws the extension's name.
 */
internal fun sourceLine(source: DownloadSources.Source, nameColor: Color = DownloadColors.Text): AnnotatedString = buildAnnotatedString {
    if (source.trueLossless) {
        pushStyle(SpanStyle(color = DownloadColors.Accent))
        append("● ")
        pop()
    }
    pushStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.SemiBold))
    append(source.name)
    pop()
    append(" · ")
    append(source.formatName)
    val lossy = source.verdict == LosslessVerdict.Kind.LOSSY_SOURCE.name || source.fromLossyStream
    val verified = source.verdict == LosslessVerdict.Kind.VERIFIED.name || source.verdict == LosslessVerdict.Kind.HIRES_VERIFIED.name
    when {
        // A verified file shows the seal alone; a lossy source the warning and one word.
        verified -> {
            append(" ")
            appendInlineContent(VERIFIED_MARK, "✓")
        }
        lossy -> {
            append(" · ")
            appendInlineContent(LOSSY_MARK, "!")
            pushStyle(SpanStyle(color = DownloadColors.Warning))
            append(" " + Lang.t("Lossy"))
            pop()
        }
        else -> source.checkLabel?.let { check ->
            append(" · ")
            pushStyle(SpanStyle(color = if (source.checkWarning) DownloadColors.Warning else DownloadColors.Accent))
            append(Lang.t(check))
            pop()
        }
    }
}

private const val VERIFIED_MARK = "quality-verified"
private const val LOSSY_MARK = "quality-lossy"

/** Inline content for the marks [sourceLine] places: the verified seal and the lossy-source warning. */
internal val SourceLineMarks: Map<String, InlineTextContent> = mapOf(
    VERIFIED_MARK to InlineTextContent(Placeholder(1.1.em, 1.1.em, PlaceholderVerticalAlign.TextCenter)) {
        QualityMarkIcon(QualityMark.VERIFIED, DownloadColors.Accent, Modifier.fillMaxSize())
    },
    LOSSY_MARK to InlineTextContent(Placeholder(1.1.em, 1.1.em, PlaceholderVerticalAlign.TextCenter)) {
        QualityMarkIcon(QualityMark.LOSSY, DownloadColors.Warning, Modifier.fillMaxSize())
    },
)

/** Per-source counts of a set of saved songs, most first, with the lossless and lossy totals. */
internal data class SourceTally(val bySource: List<Pair<String, Int>>, val lossless: Int, val lossy: Int, val unknown: Int) {
    val isEmpty: Boolean get() = bySource.isEmpty()

    companion object {
        /** Counts [urls] by the source that saved them; songs without a record count as unknown. */
        fun of(urls: Iterable<String>, sources: Map<String, DownloadSources.Source>): SourceTally {
            val byName = LinkedHashMap<String, Int>()
            var lossless = 0
            var lossy = 0
            var unknown = 0
            for (url in urls) {
                val source = sources[url]
                if (source == null) {
                    unknown++
                    continue
                }
                byName[source.name] = (byName[source.name] ?: 0) + 1
                if (source.trueLossless) lossless++ else lossy++
            }
            return SourceTally(byName.entries.sortedByDescending { it.value }.map { it.key to it.value }, lossless, lossy, unknown)
        }
    }
}

/** A hairline between rows of a group, inset to line up with the row text. */
@Composable
internal fun GroupDivider(inset: Dp) {
    Box(Modifier.fillMaxWidth().padding(start = inset).height(0.6.dp).background(DownloadColors.Line))
}

/** Size of [bytes] for the Downloads page: one decimal for KB and MB, two for GB. */
internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
