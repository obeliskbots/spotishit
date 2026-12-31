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
package com.music.spotui.ui.drive

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import com.music.spotui.drive.DriveStore
import kotlin.math.min

/** The mark of Google Drive as the icon of a row made with views, [size] pixels wide and high. */
class DriveMarkDrawable(private val size: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
private var opacityValue = 255

    override fun draw(canvas: Canvas) {
        val scale = min(bounds.width() / DriveMark.WIDTH, bounds.height() / DriveMark.HEIGHT)
        canvas.save()
        canvas.translate(bounds.exactCenterX() - DriveMark.WIDTH * scale / 2f, bounds.exactCenterY() - DriveMark.HEIGHT * scale / 2f)
        canvas.scale(scale, scale)
        for (part in DriveMark.parts) {
            paint.color = part.color.toArgb()
            paint.alpha = (paint.alpha * opacityValue + 127) / 255
            canvas.drawPath(part.path.asAndroidPath(), paint)
        }
        canvas.restore()
    }

    override fun getIntrinsicWidth(): Int = size

    override fun getIntrinsicHeight(): Int = size

    override fun setAlpha(alpha: Int) {
        opacityValue = alpha.coerceIn(0, 255)
        invalidateSelf()
    }
    override fun getAlpha(): Int = opacityValue
    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter
        invalidateSelf()
    }
    override fun getColorFilter(): ColorFilter? = paint.colorFilter

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** The connected account, for the value of the row. */
        @JvmStatic
        fun accountName(context: Context): String = DriveStore.now(context).run { if (connected) email else "" }
    }
}
