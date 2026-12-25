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

package com.music.spotui.extensions

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.bumptech.glide.Glide
import com.bumptech.glide.load.MultiTransformation
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.ui.extensions.ExtensionGlyph
import com.music.spotui.ui.extensions.StorePalette
import com.music.spotui.ui.extensions.drawGlyph
import com.music.spotui.ui.extensions.drawIconBackground
import com.music.spotui.ui.extensions.glyphFor
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.File

/**
 * An extension's own icon for screens built from Android views, such as the play order on the
 * Settings quality pages. The icon is the one the extension store shows: the catalog picture or
 * the icon inside the installed package. While it loads, and for sources without a picture (the
 * built-in Direct source), the store's drawn art in the extension's brand colour is shown.
 */
object ExtensionIcons {
    /** Gives Java views access to the extension store that the app's screens use. */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface StoreAccess {
        fun extensionStore(): ExtensionStore
    }

    /** Shows the icon of [providerId] (named [name]) in [view] at [sizePx] pixels square. */
    @JvmStatic
    fun into(view: ImageView, providerId: String, name: String, sizePx: Int) {
        val context = view.context
        val listing = listing(context, providerId)
        val fallback = fallback(context, providerId, name, listing?.brandColor, sizePx)
        val model: Any? = listing?.iconUrl?.takeIf { it.isNotBlank() } ?: packageIcon(providerId)
        view.setImageDrawable(fallback)
        if (model == null) return
        Glide.with(context.applicationContext)
            .load(model)
            .transform(MultiTransformation(CenterCrop(), RoundedCorners((sizePx * CORNER).toInt().coerceAtLeast(1))))
            .override(sizePx, sizePx)
            .placeholder(fallback)
            .error(fallback)
            .into(view)
    }

    /** Where the icon of [providerId] is read from: the store's picture or the file inside the package; null without one. */
    internal fun address(context: Context, providerId: String): String? =
        listing(context, providerId)?.iconUrl?.takeIf { it.isNotBlank() } ?: packageIcon(providerId)?.path

    /** What the store shows for the installed extension [providerId], or null. */
    internal fun listing(context: Context, providerId: String): ExtensionListing? = runCatching {
        val store = EntryPointAccessors.fromApplication(context.applicationContext, StoreAccess::class.java).extensionStore()
        val bareId = providerId.removePrefix(OrpheonRuntime.PROVIDER_PREFIX)
        store.state.value.installed.firstOrNull { it.id == providerId || it.id == bareId }
    }.getOrNull()

    /** The icon file inside an installed package, used before the store has listed the extension. */
    private fun packageIcon(providerId: String): File? = runCatching {
        SpotishitPlugins.host?.bundleRepository?.findInstalled(providerId)?.iconFile
            ?: OrpheonRuntime.packageForId(providerId)?.let { OrpheonRuntime.iconFile(it) }
    }.getOrNull()

    /** The store's drawn icon: a gradient in the brand colour with the source's glyph or initial. */
    private fun fallback(context: Context, providerId: String, name: String, brandColor: Long?, sizePx: Int): Drawable {
        val size = sizePx.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val brand = brandColor?.let { Color(it.toInt()) } ?: StorePalette.Accent
        val glyph = glyphFor(providerId.ifBlank { name })
        CanvasDrawScope().draw(
            Density(context),
            LayoutDirection.Ltr,
            androidx.compose.ui.graphics.Canvas(bitmap.asImageBitmap()),
            Size(size.toFloat(), size.toFloat()),
        ) {
            drawIconBackground(brand, size * CORNER)
            if (glyph != ExtensionGlyph.None) drawGlyph(glyph)
        }
        if (glyph == ExtensionGlyph.None) {
            val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = size * 0.46f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
            android.graphics.Canvas(bitmap).drawText(initial, size / 2f, y, paint)
        }
        return BitmapDrawable(context.resources, bitmap)
    }

    /** Corner radius as a share of the icon's side, the app-icon shape the store uses. */
    private const val CORNER = 0.22f
}
