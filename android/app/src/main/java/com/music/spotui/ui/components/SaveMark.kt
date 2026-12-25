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

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.PathInterpolator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppPalette
import kotlin.math.min

/** How long the plus takes to become the check, measured on the official app at normal speed. */
private const val MORPH_MS = 500
private const val BACK_MS = 300

/** The rows of the save sheet change with a short cross-fade. */
private const val SWAP_MS = 130

/**
 * Draws the save mark: an outlined circle with a plus that turns into a filled disc with a check.
 * At 0 it is the plus and at 1 the check. In between, the ring thickens inwards until it fills the
 * circle while its colour changes, and the two strokes of the plus turn into those of the check.
 * One drawing serves the Compose controls and the Search overlay's rows.
 */
internal class SaveMarkPainter {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    var filter: ColorFilter?
        get() = paint.colorFilter
        set(value) {
            paint.colorFilter = value
        }

    /**
     * Draws the mark at [cx], [cy] with the outer radius [r] and a line of [line] pixels. [off]
     * colours the plus, [on] the disc and [ink] the check on it; [alpha] fades the whole mark.
     */
    fun draw(canvas: Canvas, cx: Float, cy: Float, r: Float, line: Float, progress: Float, off: Int, on: Int, ink: Int, alpha: Float = 1f) {
        val p = progress.coerceIn(0f, 1f)
        // The ring fills over the first two thirds, the strokes turn over the whole time.
        val fill = (p / 0.66f).coerceIn(0f, 1f)
        val width = line + (r - line) * fill
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width
        paint.color = faded(ColorUtils.blendARGB(off, on, fill), alpha)
        canvas.drawCircle(cx, cy, r - width / 2f, paint)

        val stroke = line * (1f + 0.25f * p)
        val arm = r * 0.5f
        paint.strokeWidth = stroke
        // The strokes stay visible on the filling disc by changing colour as it reaches them.
        paint.color = faded(ColorUtils.blendARGB(off, ink, ((p - 0.2f) / 0.35f).coerceIn(0f, 1f)), alpha)
        fun mix(a: Float, b: Float) = a + (b - a) * p
        // The check's corner lies low and a little left of the centre; the level stroke of the plus
        // becomes its short arm and the upright one its long arm, turning clockwise.
        val cornerX = -0.12f * r
        val cornerY = 0.33f * r
        canvas.drawLine(
            cx + mix(-arm, -0.43f * r), cy + mix(0f, 0.04f * r),
            cx + mix(arm, cornerX), cy + mix(0f, cornerY), paint,
        )
        canvas.drawLine(
            cx + mix(0f, 0.45f * r), cy + mix(-arm, -0.27f * r),
            cx + mix(0f, cornerX), cy + mix(arm, cornerY), paint,
        )
    }

    private fun faded(color: Int, alpha: Float): Int =
        if (alpha >= 1f) color else ColorUtils.setAlphaComponent(color, (android.graphics.Color.alpha(color) * alpha).toInt().coerceIn(0, 255))
}

/**
 * The save mark at [size]: a plus, or a check on a filled disc when [saved]. A change for the same
 * [item] is animated: with the full turn, or with a short cross-fade when [quick]. Another item
 * shows its own state at once.
 */
@Composable
fun SaveMark(
    saved: Boolean,
    size: Dp,
    modifier: Modifier = Modifier,
    item: Any? = null,
    off: Color = Color.White,
    on: Color = AppPalette,
    ink: Color = Color.Black,
    line: Dp = 1.7.dp,
    quick: Boolean = false,
) {
    val progress = remember(item) { Animatable(if (saved) 1f else 0f) }
    LaunchedEffect(saved, progress) {
        val target = if (saved) 1f else 0f
        if (progress.value == target) return@LaunchedEffect
        val spec = when {
            quick -> tween<Float>(SWAP_MS, easing = LinearEasing)
            saved -> tween(MORPH_MS, easing = CubicBezierEasing(0.4f, 0f, 0.3f, 1f))
            else -> tween(BACK_MS, easing = CubicBezierEasing(0.3f, 0f, 0.1f, 1f))
        }
        progress.animateTo(target, spec)
    }
    val painter = remember { SaveMarkPainter() }
    Canvas(modifier.size(size)) {
        val p = progress.value
        val r = min(this.size.width, this.size.height) / 2f
        drawIntoCanvas { canvas ->
            val target = canvas.nativeCanvas
            if (!quick) {
                painter.draw(target, center.x, center.y, r, line.toPx(), p, off.toArgb(), on.toArgb(), ink.toArgb())
            } else {
                if (p < 1f) painter.draw(target, center.x, center.y, r, line.toPx(), 0f, off.toArgb(), on.toArgb(), ink.toArgb(), 1f - p)
                if (p > 0f) painter.draw(target, center.x, center.y, r, line.toPx(), 1f, off.toArgb(), on.toArgb(), ink.toArgb(), p)
            }
        }
    }
}

/**
 * The save button of a song: [SaveMark] with a touch area of [touch] around it. A tap runs
 * [onClick], usually [SaveSheet.tap].
 */
@Composable
fun SaveButton(
    saved: Boolean,
    item: Any?,
    size: Dp,
    touch: Dp,
    modifier: Modifier = Modifier,
    off: Color = Color.White,
    on: Color = AppPalette,
    onClick: () -> Unit,
) {
    val label = Lang.t(if (saved) "Saved" else "Add")
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(touch)
            .semantics { contentDescription = label }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        SaveMark(saved, size, item = item, off = off, on = on)
    }
}

/** The save mark as a drawable, for the Search overlay's rows. */
class SaveMarkDrawable(private val sizePx: Int, private val linePx: Float, private val off: Int, private val on: Int, private val ink: Int) : Drawable() {
    private val painter = SaveMarkPainter()
    private var progress = 0f
    private var saved = false
    private var item = 0
    private var fade = 1f
    private var running: ValueAnimator? = null

    /** Shows whether the song [item] is [saved], animated when it changed for the same song. */
    fun show(item: Int, saved: Boolean) {
        val same = item == this.item
        if (same && saved == this.saved) return
        val animate = same && item != 0
        this.item = item
        this.saved = saved
        running?.cancel()
        val target = if (saved) 1f else 0f
        if (!animate) {
            progress = target
            invalidateSelf()
            return
        }
        running = ValueAnimator.ofFloat(progress, target).apply {
            duration = (if (saved) MORPH_MS else BACK_MS).toLong()
            interpolator = PathInterpolator(0.4f, 0f, 0.3f, 1f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidateSelf()
            }
            start()
        }
    }

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val area = bounds
        painter.draw(canvas, area.exactCenterX(), area.exactCenterY(), min(area.width(), area.height()) / 2f, linePx, progress, off, on, ink, fade)
    }

    override fun setAlpha(alpha: Int) {
        fade = alpha / 255f
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        painter.filter = filter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The phone's touch feedback for saving songs: a confirming tap when a song is saved, and the
 * lighter feedback of a switch when a choice is turned on or off or a song is taken out.
 */
object SaveHaptics {
    @JvmStatic
    fun saved(view: View?) {
        view ?: return
        view.haptic(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY,
        )
    }

    @JvmStatic
    fun toggled(view: View?, on: Boolean) {
        view ?: return
        view.haptic(
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                    if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF
                else -> HapticFeedbackConstants.CLOCK_TICK
            },
        )
    }

    /** A song was taken out of a list. */
    @JvmStatic
    fun removed(view: View?) = toggled(view, on = false)
}
