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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.music.spotui.lossless.LosslessVerdict
import com.music.spotui.quality.QualityMark
import com.music.spotui.quality.QualityMarkIcon
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsKit
import com.music.spotui.ui.theme.AppSans

/* Shared parts of the download sheet and the Downloads page. */

/** The colours of the download screens that stay the same in every theme. */
internal object DownloadColors {
    val Text = Color(SettingsKit.TEXT)
    val Muted = Color(SettingsKit.MUTED)
    /** Lossless files. */
    val Accent = Color(SettingsKit.ACCENT)
    val Danger = Color(SettingsKit.DANGER)
    /** Track of a progress bar. */
    val Track = Color(0xFF3A3A3C)
    /** A file the lossless check found is not what its format suggests. */
    val Warning = Color(0xFFFF9F0A)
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
 * lossless files. A verified file ends with the seal, a file made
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

/** Size of [bytes] for the Downloads page: one decimal for KB and MB, two for GB. */
internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
