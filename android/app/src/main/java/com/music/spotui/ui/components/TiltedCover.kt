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

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition

/**
 * A small square cover that stands at an angle, such as on the tiles of the Search page.
 *
 * The edge of a rounded clip on a turned picture is not parallel to the screen. On some devices the
 * graphics library then computes the clip on the processor and uploads it again in every frame in
 * which the page moves. Here the picture is the filling of a rounded rectangle instead, which needs
 * no clip; the picture itself is the one that every other cover uses ([LeanArtwork]), unless [rules]
 * asks for another.
 */
@Composable
internal fun TiltedCover(
    url: String,
    size: Dp,
    shape: RoundedCornerShape,
    degrees: Float,
    modifier: Modifier = Modifier,
    rules: (RequestBuilder<Drawable>) -> RequestBuilder<Drawable> = LeanArtwork.transform,
) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    var picture by remember(url, sizePx) { mutableStateOf<Bitmap?>(null) }
    DisposableEffect(url, sizePx) {
        val requests = Glide.with(context)
        val target = object : CustomTarget<Drawable>(sizePx, sizePx) {
            override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                picture = (resource as? BitmapDrawable)?.bitmap
            }

            override fun onLoadCleared(placeholder: Drawable?) {
                picture = null
            }
        }
        rules(requests.load(url)).into(target)
        onDispose { requests.clear(target) }
    }
    Spacer(
        modifier
            .rotate(degrees)
            .requiredSize(size)
            .drawWithCache {
                val filling = picture?.let { ShaderBrush(coverShader(it, this.size.width, this.size.height)) }
                val corner = CornerRadius(shape.topStart.toPx(this.size, this))
                onDrawBehind { if (filling != null) drawRoundRect(filling, cornerRadius = corner) }
            },
    )
}

/** [picture] as a filling that covers a box of [width] by [height] pixels like a centre crop. */
internal fun coverShader(picture: Bitmap, width: Float, height: Float): BitmapShader {
    val scale = maxOf(width / picture.width, height / picture.height)
    return BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
        setLocalMatrix(
            Matrix().apply {
                setScale(scale, scale)
                postTranslate((width - picture.width * scale) / 2f, (height - picture.height * scale) / 2f)
            },
        )
    }
}
