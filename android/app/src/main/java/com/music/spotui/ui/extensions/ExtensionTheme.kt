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
package com.music.spotui.ui.extensions

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.haptic
import com.music.spotui.ui.extensions.StorePalette.Accent as AppPalette
import com.music.spotui.ui.extensions.StorePalette.Background as ZiroBackground
import com.music.spotui.ui.extensions.StorePalette.Outline as ZiroOutline
import com.music.spotui.ui.extensions.StorePalette.Red as ZiroRed
import com.music.spotui.ui.extensions.StorePalette.Surface as ZiroSurface
import com.music.spotui.ui.extensions.StorePalette.Raised as ZiroSurfaceRaised
import com.music.spotui.ui.extensions.StorePalette.TextPrimary as ZiroTextPrimary
import com.music.spotui.ui.extensions.StorePalette.TextSecondary as ZiroTextSecondary

/** The handle at the top of the store's sheets, in the store's own colours. */
@Composable
internal fun StoreSheetHandle() {
    Box(
        modifier = Modifier
            .padding(top = 10.dp, bottom = 8.dp)
            .width(40.dp)
            .height(4.dp)
            .clip(CircleShape)
            .background(ZiroOutline),
    )
}

/** Warning tone of the store (amber). */
internal fun extensionWarningColor(): Color = StorePalette.Warning

/** Formats a byte count into a short size label (for example "4.2 MB"). */
internal fun formatExtensionSize(bytes: Long?): String? {
    if (bytes == null || bytes <= 0L) return null
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 0.1) String.format(java.util.Locale.US, "%.1f MB", mb)
    else "${(bytes / 1024L).coerceAtLeast(1L)} KB"
}

/** Short status phrase for [listing] following the Extensions design spec. */
internal fun extensionStatusPhrase(listing: ExtensionListing): String = when {
    listing.phase is ExtensionPhase.Broken -> Lang.t(listing.phase.message.ifBlank { "Couldn't start" })
    listing.phase is ExtensionPhase.Updating -> Lang.t("Updating")
    listing.phase is ExtensionPhase.Installing -> Lang.t("Installing")
    !listing.enabled && listing.phase !is ExtensionPhase.NotInstalled -> Lang.t("Off")
    listing.account is ExtensionAccount.SignedOut -> Lang.t("Sign in needed")
    !listing.statusText.isNullOrBlank() -> listing.statusText!!
    else -> Lang.t("Ready")
}

/** Colour for [listing]'s status phrase. */
internal fun extensionStatusColor(listing: ExtensionListing): Color = when {
    listing.phase is ExtensionPhase.Broken -> ZiroRed
    listing.enabled && listing.account is ExtensionAccount.SignedOut -> extensionWarningColor()
    listing.enabled && listing.setupNeeded -> extensionWarningColor()
    else -> ZiroTextSecondary
}

/**
 * Publisher trust badge:
 * - Official: accent-coloured check glyph + "Obelisk Bots"
 * - Community: "Community" tag + developer name
 * - Unverified: warning-toned "Unverified" pill (rendered only when [developerMode] is true)
 */
@Composable
internal fun PublisherBadge(
    publisherName: String,
    publisherKind: ExtensionPublisherKind,
    developerMode: Boolean = false,
    onArtwork: Boolean = false,
    modifier: Modifier = Modifier,
) {
    when (publisherKind) {
        ExtensionPublisherKind.Official -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = modifier.then(
                    if (onArtwork) {
                        Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.28f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    } else {
                        Modifier
                    },
                ),
            ) {
                Canvas(modifier = Modifier.size(13.dp)) {
                    val w = size.width
                    val h = size.height
                    drawCircle(color = AppPalette.copy(alpha = if (onArtwork) 0.25f else 0.16f))
                    val path = Path().apply {
                        moveTo(w * 0.24f, h * 0.52f)
                        lineTo(w * 0.43f, h * 0.71f)
                        lineTo(w * 0.76f, h * 0.31f)
                    }
                    drawPath(
                        path = path,
                        color = AppPalette,
                        style = Stroke(
                            width = w * 0.17f,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }
                Text(
                    text = publisherName.ifBlank { "Obelisk Bots" },
                    color = if (onArtwork) Color.White.copy(alpha = 0.94f) else ZiroTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ExtensionPublisherKind.Community -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = modifier,
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (onArtwork) Color.Black.copy(alpha = 0.28f) else ZiroSurfaceRaised,
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = Lang.t("Community"),
                        color = if (onArtwork) Color.White.copy(alpha = 0.92f) else ZiroTextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                if (publisherName.isNotBlank()) {
                    Text(
                        text = publisherName,
                        color = if (onArtwork) Color.White.copy(alpha = 0.85f) else ZiroTextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        ExtensionPublisherKind.Unverified -> {
            if (!developerMode) return
            val warn = extensionWarningColor()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = modifier,
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(warn.copy(alpha = if (onArtwork) 0.30f else 0.18f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = Lang.t("Unverified"),
                        color = if (onArtwork) Color.White else warn,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                if (publisherName.isNotBlank() && publisherName != "Unverified") {
                    Text(
                        text = publisherName,
                        color = if (onArtwork) Color.White.copy(alpha = 0.82f) else ZiroTextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Grouped card of the extension pages, drawn like the store's groups: rounded corners on the
 * store's dark group colour. It does not follow the listener's Look, as the store does not.
 */
@Composable
internal fun ExtensionCard(
    modifier: Modifier = Modifier,
    padding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ZiroSurface)
            .padding(padding),
        content = content,
    )
}

/** Thin divider matching [ZiroOutline]. */
@Composable
internal fun ExtensionDivider(modifier: Modifier = Modifier) {
    Spacer(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ZiroOutline),
    )
}

/** Primary pill button using [AppPalette] and [ZiroBackground] on-accent text. */
@Composable
internal fun ExtensionPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = AppPalette,
    contentColor: Color = ZiroBackground,
) {
    ExtensionPill(
        text = text,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        containerColor = if (enabled) containerColor else ZiroSurfaceRaised,
        contentColor = if (enabled) contentColor else ZiroTextSecondary,
    )
}

/** Secondary pill button using [ZiroSurfaceRaised] and [ZiroTextPrimary]. */
@Composable
internal fun ExtensionGhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = ZiroTextPrimary,
) {
    ExtensionPill(
        text = text,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        containerColor = ZiroSurfaceRaised,
        contentColor = if (enabled) contentColor else ZiroTextSecondary,
    )
}

/**
 * Pill used by every Extensions button. Like the rest of the app it draws no press
 * ripple; the action itself (navigation, progress, state change) is the feedback.
 */
@Composable
internal fun ExtensionPill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color,
    contentColor: Color,
    fontSize: Int = 13,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(containerColor)
            .quietClick(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelLarge.copy(
                fontWeight = FontWeight.Bold,
                fontSize = fontSize.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Click handling for the extension screens: no Material ripple, matching the rest of the app.
 * While pressed, the element sinks slightly and dims, and a tap gives a light haptic tick, so
 * every tap target answers the finger the same way.
 */
internal fun Modifier.quietClick(
    enabled: Boolean = true,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val press by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 900f),
        label = "press",
    )
    val view = androidx.compose.ui.platform.LocalView.current
    this
        .graphicsLayer {
            val scale = 1f - 0.025f * press
            scaleX = scale
            scaleY = scale
            alpha = 1f - 0.18f * press
        }
        .clickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            role = role,
        ) {
            storeTick(view)
            onClick()
        }
}

/** A light haptic tick for a tap in the extension screens. */
internal fun storeTick(view: android.view.View) {
    view.haptic(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
}

/** A firmer haptic for a main action such as Install, Save key or Sign in. */
internal fun storeConfirm(view: android.view.View) {
    val constant = if (android.os.Build.VERSION.SDK_INT >= 30) {
        android.view.HapticFeedbackConstants.CONFIRM
    } else {
        android.view.HapticFeedbackConstants.VIRTUAL_KEY
    }
    view.haptic(constant)
}

/** Themed enable switch using [AppPalette] and [ZiroSurfaceRaised]. */
@Composable
internal fun ExtensionSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val view = androidx.compose.ui.platform.LocalView.current
    Switch(
        checked = checked,
        onCheckedChange = { on ->
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                view.haptic(if (on) android.view.HapticFeedbackConstants.TOGGLE_ON else android.view.HapticFeedbackConstants.TOGGLE_OFF)
            } else {
                storeTick(view)
            }
            onCheckedChange(on)
        },
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = ZiroBackground,
            checkedTrackColor = AppPalette,
            uncheckedThumbColor = ZiroTextSecondary,
            uncheckedTrackColor = ZiroSurfaceRaised,
            uncheckedBorderColor = ZiroOutline,
        ),
    )
}

/**
 * Rounded extension icon. Uses the catalog image when there is one; otherwise (and while
 * loading or if remote icon fails) draws a gradient app icon in the brand colour with the
 * extension's glyph (see ExtensionArt.kt), or its initial for unknown extensions.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ExtensionIcon(
    name: String,
    iconUrl: String?,
    brandColor: Long?,
    size: Dp = 44.dp,
    cornerRadius: Float = 12f,
    modifier: Modifier = Modifier,
    id: String? = null,
) {
    val brand = brandColor?.let { Color(it.toInt()) } ?: AppPalette
    // Icons keep an app-icon shape (22 % corners) whatever the Look's corner scale is.
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(percent = 22)
    val glyph = glyphFor(id ?: name)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            drawIconBackground(brand, 0f)
            if (glyph != ExtensionGlyph.None) drawGlyph(glyph)
        }
        if (glyph == ExtensionGlyph.None) {
            val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            Text(
                text = initial,
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
                fontSize = (size.value * 0.42f).sp,
            )
        }
        if (!iconUrl.isNullOrBlank()) {
            GlideImage(
                model = iconUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                modifier = Modifier.size(size),
            )
        }
    }
}

/** Section heading in [ZiroTextPrimary] using the Look font. */
@Composable
internal fun ExtensionSectionHeading(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        color = ZiroTextPrimary,
        style = MaterialTheme.typography.titleMedium.copy(
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
        ),
        modifier = modifier,
    )
}
