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

package com.music.spotui.ui.components

import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.SettingsGlyphs
import com.music.spotui.stream.SettingsKit

/**
 * The Settings look for Compose screens: the fixed true-black palette of [SettingsKit], rounded
 * groups of rows with hairlines, rows with a line icon, a value and a chevron, and switches. The
 * profile sidebar and the Spotify Catchup page use it so they match Settings, which is built from
 * framework views with the same measures.
 */
object SettingsLook {
    val Background = Color(SettingsKit.BACKGROUND)
    val Group = Color(SettingsKit.GROUP)
    val Pressed = Color(SettingsKit.PRESSED)
    val Line = Color(SettingsKit.LINE)
    val Text = Color(SettingsKit.TEXT)
    val Muted = Color(SettingsKit.MUTED)
    val Faint = Color(SettingsKit.FAINT)
    val Accent = Color(SettingsKit.ACCENT)
    val Danger = Color(SettingsKit.DANGER)

    /** Corner radius of a group. */
    val GroupRadius = 14.dp

    /** Gap between a group and the screen edge. */
    val Inset = 16.dp

    /** Where a row's text starts when the row has an icon; hairlines start there too. */
    val TextInset = 52.dp
}

/**
 * One of the Settings line icons ([SettingsGlyphs]) in [tint]. The icon is a vector path drawn
 * straight onto the canvas, so it keeps no bitmap in memory.
 */
@Composable
fun LineIcon(name: String, tint: Color, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val glyph = remember(name, tint, px) { SettingsGlyphs(name, tint.toArgb(), px) }
    Canvas(modifier.size(size)) {
        drawIntoCanvas { canvas ->
            glyph.setBounds(0, 0, this.size.width.toInt(), this.size.height.toInt())
            glyph.setLayoutDirection(if (layoutDirection == LayoutDirection.Rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR)
            glyph.draw(canvas.nativeCanvas)
        }
    }
}

/** Draws [block] mirrored in a layout that runs from right to left: for arrows that point along the text. */
internal inline fun DrawScope.alongText(block: DrawScope.() -> Unit) =
    scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f, block = block)

/** A line icon in white on a round [fill], for a row that leads a page or a group. */
@Composable
fun GlyphCircle(name: String, fill: androidx.compose.ui.graphics.Brush, size: Dp, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(fill),
    ) {
        LineIcon(name, Color.White, size * 0.52f)
    }
}

/** A rounded group of rows with the Settings fill. */
@Composable
fun SettingsGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .padding(horizontal = SettingsLook.Inset)
            .fillMaxWidth()
            .clip(RoundedCornerShape(SettingsLook.GroupRadius))
            .background(SettingsLook.Group),
        content = content,
    )
}

/** The hairline between two rows of a group, starting at [start]. */
@Composable
fun SettingsDivider(start: Dp = SettingsLook.TextInset) {
    Box(
        Modifier
            .padding(start = start)
            .fillMaxWidth()
            .height(0.6.dp)
            .background(SettingsLook.Line),
    )
}

/** A section header: small capitals above a group. */
@Composable
fun SettingsHeader(label: String, modifier: Modifier = Modifier) {
    Text(
        text = com.music.spotui.stream.Lang.t(label).uppercase(),
        color = SettingsLook.Muted,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.5.sp,
        modifier = modifier.padding(start = SettingsLook.Inset + 16.dp, end = SettingsLook.Inset + 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

/** A short note under a group. */
@Composable
fun SettingsFooter(message: String, modifier: Modifier = Modifier) {
    Text(
        text = com.music.spotui.stream.Lang.t(message),
        color = SettingsLook.Muted,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = modifier.padding(start = SettingsLook.Inset + 16.dp, end = SettingsLook.Inset + 16.dp, top = 8.dp),
    )
}

/**
 * A row of a group: an optional line [icon], the [title], an optional [value] on the right and a
 * chevron when [chevron]. Pressing it shades the row, as in Settings; there is no ripple. Where the
 * title and the value have no room beside each other, as with large text, the value stands beneath.
 * [end] replaces the value when given, and [trailing] the value and chevron.
 */
@Composable
fun SettingsRow(
    title: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    icon: String? = null,
    iconTint: Color = SettingsLook.Text,
    value: String = "",
    titleColor: Color = SettingsLook.Text,
    subtitle: String = "",
    chevron: Boolean = onClick != null,
    leading: (@Composable () -> Unit)? = null,
    end: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    SettingsPressRow(onClick, modifier) {
        if (leading != null) {
            leading()
        } else if (icon != null) {
            LineIcon(icon, iconTint)
            Box(Modifier.width(14.dp))
        }
        FlowRow(
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            val hasValue = trailing == null && value.isNotEmpty()
            Column(
                // A subtitle takes the lines it needs beside the value.
                Modifier.then(if (subtitle.isEmpty()) Modifier else Modifier.weight(1f))
                    .padding(end = if (hasValue || end != null) 10.dp else 0.dp),
            ) {
                Text(
                    text = com.music.spotui.stream.Lang.t(title),
                    color = titleColor,
                    fontSize = 16.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        color = SettingsLook.Muted,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (end != null) {
                Row(verticalAlignment = Alignment.CenterVertically, content = end)
            } else if (hasValue) {
                Text(
                    text = value,
                    color = SettingsLook.Muted,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 170.dp),
                )
            }
        }
        if (trailing != null) {
            trailing()
        } else if (chevron) {
            LineIcon("chevron", SettingsLook.Faint, 16.dp, Modifier.padding(start = 4.dp))
        }
    }
}

/**
 * The vertical padding and least height of group rows. Settings uses the default; the profile
 * sidebar provides a compact size so its whole list fits on one screen.
 */
data class SettingsRowSize(val vertical: Dp = 11.dp, val minHeight: Dp = 50.dp)

/** The [SettingsRowSize] that [SettingsPressRow] uses. */
val LocalSettingsRowSize = androidx.compose.runtime.staticCompositionLocalOf { SettingsRowSize() }

/**
 * The frame of a group row with free [content]: the Settings row height and padding (see
 * [LocalSettingsRowSize]), and the pressed shade instead of a ripple.
 */
@Composable
fun SettingsPressRow(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val rowSize = LocalSettingsRowSize.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = rowSize.minHeight)
            .background(if (pressed) SettingsLook.Pressed else Color.Transparent)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(start = 16.dp, end = 12.dp, top = rowSize.vertical, bottom = rowSize.vertical),
        content = content,
    )
}

/** A row with a switch; a tap anywhere on the row flips it. */
@Composable
fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    icon: String? = null,
    subtitle: String = "",
) {
    SettingsRow(
        title = title,
        onClick = { onChange(!checked) },
        modifier = Modifier.switchRow(checked),
        icon = icon,
        subtitle = subtitle,
        chevron = false,
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = SettingsLook.Accent,
                    checkedBorderColor = Color.Transparent,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color(0xFF39393D),
                    uncheckedBorderColor = Color.Transparent,
                ),
                modifier = Modifier.partOfRow().padding(start = 12.dp),
            )
        },
    )
}
