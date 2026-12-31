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

package com.music.spotui.stream

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.music.spotui.dj.DjWidgetBridge
import com.music.spotui.threads.Workers
import com.music.spotui.ui.components.haptic
import com.music.spotui.ui.widget.ColorSources
import com.music.spotui.ui.widget.SpotishitWidgets
import com.music.spotui.ui.widget.WidgetConfig
import com.music.spotui.ui.widget.WidgetCovers
import com.music.spotui.ui.widget.WidgetKind
import com.music.spotui.ui.widget.WidgetPalette
import com.music.spotui.ui.widget.WidgetStyle
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * The widget studio: one screen, over the home screen wallpaper, where a placed widget gets its
 * look. The widget is shown at its real size at the top and every tap restyles it at once: a row
 * of Looks to swipe through, accent colours, the cover's shape, how see-through it is, and tiles
 * that switch its features (lyrics, glow, the AI DJ and the buttons). Surprise me picks a random
 * combination. Done keeps the result; the close button puts the widget back as it was.
 *
 * It is opened by the launcher's Customize action ([com.music.spotui.ui.widget.WidgetConfigureActivity])
 * and from Settings > Appearance > Widgets.
 */
internal object WidgetStudio {
    private const val TAG = "WidgetStudio"

    private val renderer = Workers.single("spotishit-widget-studio")
    private val main = Handler(Looper.getMainLooper())

    private const val INK = 0xfff5f5f7.toInt()
    private const val INK_MUTED = 0xb3f5f5f7.toInt()
    private const val PANEL = 0x26ffffff

    /** Builds the studio for widget [widgetId] into [activity]. */
    fun show(activity: Activity, widgetId: Int) {
        val described = SpotishitWidgets.describe(activity, widgetId)
        if (described == null) {
            activity.finish()
            return
        }
        val build = { Session(activity, widgetId, described.first, described.second, described.third).build() }
        val app = activity.applicationContext
        if (!WidgetCovers.lacksTrackArt(app)) {
            build()
            return
        }
        // The Looks show the cover of the current song, which is not stored yet for the first widget.
        renderer.execute {
            WidgetCovers.awaitTrackArt(app)
            main.post { if (!activity.isDestroyed) build() }
        }
    }

    private class Session(
        val activity: Activity,
        val widgetId: Int,
        val kind: WidgetKind,
        val widthDp: Int,
        val heightDp: Int,
    ) {
        val context: Context = activity
        val original: WidgetStyle = WidgetConfig.load(activity, widgetId)
        var style: WidgetStyle = original
        val sources: ColorSources
        val cover: Bitmap?

        init {
            val (colorSources, art) = SpotishitWidgets.studioSources(activity)
            sources = colorSources
            cover = art?.let { decode(it, 200) }
        }

        lateinit var preview: Preview
        val lookCards = ArrayList<LookCard>()
        val accentDots = ArrayList<Dot>()
        val shapeChips = ArrayList<ShapeChip>()
        val tiles = ArrayList<Tile>()
        lateinit var opacity: SeekBar

        fun dp(value: Float): Int = SettingsRows.dp(context, value)

        fun build() {
            val root = FrameLayout(context)
            // The wallpaper shows through; a dark wash keeps the controls readable on any wallpaper.
            root.setBackgroundColor(0xb8000000.toInt())
            val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            root.addView(column, FrameLayout.LayoutParams(-1, -1))
            root.setOnApplyWindowInsetsListener { _, insets ->
                @Suppress("DEPRECATION")
                column.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }

            column.addView(header())
            preview = Preview(context, kind, widthDp, heightDp)
            column.addView(preview.box, LinearLayout.LayoutParams(-1, 0, 1f))
            column.addView(label("Looks"))
            column.addView(looks())
            column.addView(colourRow())
            column.addView(shapeRow())
            column.addView(opacityRow())
            column.addView(tileGrid())
            column.addView(footer())

            activity.setContentView(root)
            refresh(animate = false)
        }

        // ---------------------------------------------------------------------------------
        // Sections
        // ---------------------------------------------------------------------------------

        fun header(): View {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(6f), dp(16f), dp(2f))
            }
            val close = ImageView(context).apply {
                setImageDrawable(SoundIcons(SoundIcons.CLOSE, INK, dp(22f)))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = Lang.t("Cancel")
                background = ripple()
                setOnClickListener {
                    // Puts the widget back as it was.
                    WidgetConfig.save(context, widgetId, original)
                    SpotishitWidgets.styleChanged(context)
                    activity.finish()
                }
            }
            row.addView(close, LinearLayout.LayoutParams(dp(44f), dp(44f)))
            val titles = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4f), 0, 0, 0)
            }
            titles.addView(text("Make it yours", 22f, INK, bold = true))
            titles.addView(text(widgetName(), 13f, INK_MUTED))
            row.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
            val surprise = pill("Surprise me", SoundIcons.SPARK, filled = false) {
                it.animate().rotationBy(360f).setDuration(420).setInterpolator(OvershootInterpolator()).start()
                commit(WidgetConfig.surprise(style))
            }
            row.addView(surprise, LinearLayout.LayoutParams(-2, dp(40f)))
            return row
        }

        fun widgetName(): String = Lang.t(
            when (kind) {
                WidgetKind.PLAYER -> "Player widget"
                WidgetKind.FOR_YOU -> "For you widget"
                WidgetKind.COVER -> "Cover widget"
            },
        )

        fun looks(): View {
            val scroller = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                clipToPadding = false
                setPadding(dp(14f), 0, dp(14f), 0)
            }
            val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (look in WidgetConfig.LOOKS) {
                val card = LookCard(context, look, sources, cover)
                card.setOnClickListener {
                    it.haptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    commit(look.apply(style))
                }
                lookCards += card
                strip.addView(card, LinearLayout.LayoutParams(dp(88f), dp(112f)).apply { marginEnd = dp(8f) })
            }
            scroller.addView(strip)
            // Starts with the chosen Look in view.
            scroller.post {
                val index = lookCards.indexOfFirst { it.look.id == style.look }
                if (index > 1) scroller.scrollTo(lookCards[index].left - dp(40f), 0)
            }
            return scroller
        }

        fun colourRow(): View {
            val row = controlRow("Colour")
            for (color in WidgetConfig.ACCENTS) {
                val dot = Dot(context, color)
                dot.contentDescription = Lang.t(if (color == 0) "Colour from the cover" else "Accent colour")
                dot.setOnClickListener {
                    it.haptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    commit(style.copy(accent = color, look = WidgetConfig.LOOK_CUSTOM))
                }
                accentDots += dot
                row.addView(dot, LinearLayout.LayoutParams(0, dp(34f), 1f))
            }
            return row
        }

        fun shapeRow(): View {
            val row = controlRow("Cover")
            WidgetConfig.ART_NAMES.forEachIndexed { index, name ->
                val chip = ShapeChip(context, index, Lang.t(name))
                chip.setOnClickListener {
                    it.haptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    commit(style.copy(art = index, look = WidgetConfig.LOOK_CUSTOM))
                }
                shapeChips += chip
                row.addView(chip, LinearLayout.LayoutParams(0, dp(34f), 1f).apply { marginEnd = dp(6f) })
            }
            return row
        }

        fun opacityRow(): View {
            val row = controlRow("Fill")
            opacity = SeekBar(context).apply {
                max = 100
                progressTintList = android.content.res.ColorStateList.valueOf(INK)
                thumbTintList = android.content.res.ColorStateList.valueOf(INK)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x55ffffff)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    private var held = false
                    private val keep = Runnable { commit(style) }

                    override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                        if (!user) return
                        style = style.copy(opacity = value, look = WidgetConfig.LOOK_CUSTOM)
                        preview.render(style, animate = false)
                        // Keys and screen readers move the slider without a touch that ends.
                        if (!held) {
                            bar.removeCallbacks(keep)
                            bar.postDelayed(keep, SettingsRows.KEYS_DONE_MS)
                        }
                    }

                    override fun onStartTrackingTouch(bar: SeekBar) {
                        held = true
                        bar.removeCallbacks(keep)
                    }

                    override fun onStopTrackingTouch(bar: SeekBar) {
                        held = false
                        commit(style)
                    }
                })
            }
            row.addView(opacity, LinearLayout.LayoutParams(0, -2, 1f))
            return row
        }

        /** The feature tiles for this kind of widget: what it shows and which buttons it has. */
        fun tileGrid(): View {
            val features = when (kind) {
                WidgetKind.PLAYER -> listOf(LYRICS, GLOW, DJ, LIKE, MODES, PROGRESS, UP_NEXT, TAP_PLAYS)
                WidgetKind.COVER -> listOf(LYRICS, DJ, LIKE, MODES, PROGRESS, APP, TAP_PLAYS, RESUME)
                WidgetKind.FOR_YOU -> listOf(DJ, JUMP, PICKS, MADE_FOR_YOU, LIBRARY, PROGRESS, TAP_PLAYS, RESUME)
            }
            val grid = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14f), dp(6f), dp(14f), 0)
            }
            features.chunked(4).forEach { chunk ->
                val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                chunk.forEach { feature ->
                    val tile = Tile(context, feature)
                    tile.setOnClickListener {
                        it.haptic(HapticFeedbackConstants.KEYBOARD_TAP)
                        it.animate().scaleX(0.9f).scaleY(0.9f).setDuration(70).withEndAction {
                            it.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(220).start()
                        }.start()
                        commit(feature.toggle(style))
                    }
                    tiles += tile
                    line.addView(tile, LinearLayout.LayoutParams(0, dp(62f), 1f).apply { setMargins(dp(3f), dp(3f), dp(3f), dp(3f)) })
                }
                repeat(4 - chunk.size) { line.addView(View(context), LinearLayout.LayoutParams(0, dp(62f), 1f)) }
                grid.addView(line)
            }
            return grid
        }

        fun footer(): View {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            }
            val all = pill("Use on all", SoundIcons.COPY, filled = false) {
                val manager = AppWidgetManager.getInstance(context)
                val placed = runCatching { SpotishitWidgets.placed(context, manager) }.getOrDefault(emptyList())
                placed.forEach { (id, _) -> WidgetConfig.save(context, id, style) }
                SpotishitWidgets.styleChanged(context)
                SettingsRows.toast(context, Lang.t("Used on all widgets"))
            }
            row.addView(all, LinearLayout.LayoutParams(-2, dp(48f)))
            row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            val done = pill("Done", SoundIcons.CHECK, filled = true) { activity.finish() }
            row.addView(done, LinearLayout.LayoutParams(dp(132f), dp(48f)))
            return row
        }

        // ---------------------------------------------------------------------------------
        // State
        // ---------------------------------------------------------------------------------

        /** Saves [next] for this widget, redraws it on the home screen and updates the studio. */
        fun commit(next: WidgetStyle) {
            style = next
            WidgetConfig.save(context, widgetId, next)
            SpotishitWidgets.styleChanged(context)
            refresh(animate = true)
        }

        fun refresh(animate: Boolean) {
            lookCards.forEach { it.setChosen(it.look.id == style.look) }
            accentDots.forEach { it.setChosen(it.color == style.accent) }
            shapeChips.forEach { it.setChosen(it.shape == style.art) }
            tiles.forEach { it.setOn(it.feature.on(style)) }
            if (opacity.progress != style.opacity) opacity.progress = style.opacity
            preview.render(style, animate)
        }

        // ---------------------------------------------------------------------------------
        // Small builders
        // ---------------------------------------------------------------------------------

        fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView = TextView(context).apply {
            text = Lang.t(value)
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        fun label(value: String): View = text(value, 13f, INK_MUTED, bold = true).apply {
            setPadding(dp(18f), dp(10f), dp(18f), dp(6f))
            isAllCaps = true
            letterSpacing = 0.08f
        }

        fun controlRow(name: String): LinearLayout {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18f), dp(4f), dp(14f), dp(4f))
            }
            row.addView(text(name, 13f, INK_MUTED, bold = true), LinearLayout.LayoutParams(dp(64f), -2))
            return row
        }

        fun pill(value: String, icon: Int, filled: Boolean, click: (View) -> Unit): View {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(16f), 0, dp(18f), 0)
                background = GradientDrawable().apply {
                    cornerRadius = dp(24f).toFloat()
                    setColor(if (filled) INK else PANEL)
                }
                isClickable = true
                isFocusable = true
                contentDescription = Lang.t(value)
                setOnClickListener {
                    it.haptic(HapticFeedbackConstants.KEYBOARD_TAP)
                    click(it)
                }
            }
            val ink = if (filled) 0xff111114.toInt() else INK
            row.addView(ImageView(context).apply { setImageDrawable(SoundIcons(icon, ink, dp(18f))) }, LinearLayout.LayoutParams(dp(18f), dp(18f)))
            row.addView(text(value, 14f, ink, bold = true).apply { setPadding(dp(8f), 0, 0, 0) })
            return row
        }

        fun ripple(): android.graphics.drawable.Drawable =
            android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff), null, GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            })
    }

    // -------------------------------------------------------------------------------------
    // Features the tiles switch
    // -------------------------------------------------------------------------------------

    /** One feature tile: its name, icon, and how it reads and changes a style. */
    private class Feature(val name: String, val icon: Int, val on: (WidgetStyle) -> Boolean, val set: (WidgetStyle, Boolean) -> WidgetStyle) {
        fun toggle(style: WidgetStyle): WidgetStyle = set(style, !on(style))
    }

    /** Stands in for the AI DJ ring, which is drawn from the DJ's own art. */
    private const val ICON_DJ = -1

    private val LYRICS = Feature("Lyrics", SoundIcons.LYRICS, { it.lyrics }) { s, v -> s.copy(lyrics = v) }
    private val GLOW = Feature("Glow", SoundIcons.GLOW, { it.glow }) { s, v -> s.copy(glow = v, look = WidgetConfig.LOOK_CUSTOM) }
    private val DJ = Feature("AI DJ", ICON_DJ, { it.dj }) { s, v -> s.copy(dj = v) }
    private val LIKE = Feature("Like", SoundIcons.HEART, { it.like }) { s, v -> s.copy(like = v) }
    private val MODES = Feature("Shuffle", SoundIcons.SHUFFLE, { it.modes }) { s, v -> s.copy(modes = v) }
    private val PROGRESS = Feature("Progress", SoundIcons.WAVE, { it.progress }) { s, v -> s.copy(progress = v) }
    private val UP_NEXT = Feature("Up next", SoundIcons.PLAYLIST, { it.upNext }) { s, v -> s.copy(upNext = v) }
    private val TAP_PLAYS = Feature("Tap plays", SoundIcons.TAP, { it.tilePlays }) { s, v -> s.copy(tilePlays = v) }
    private val APP = Feature("App button", SoundIcons.GRID, { it.app }) { s, v -> s.copy(app = v) }
    private val RESUME = Feature("Last song", SoundIcons.HISTORY, { it.resume }) { s, v -> s.copy(resume = v) }
    private val JUMP = Feature("Jump back", SoundIcons.HISTORY, { it.jump }) { s, v -> s.copy(jump = v) }
    private val PICKS = Feature("Picks", SoundIcons.SPARK, { it.picks }) { s, v -> s.copy(picks = v) }
    private val MADE_FOR_YOU = Feature("Mixes", SoundIcons.STAR, { it.madeForYou }) { s, v -> s.copy(madeForYou = v) }
    private val LIBRARY = Feature("Library", SoundIcons.LIBRARY, { it.library }) { s, v -> s.copy(library = v) }

    // -------------------------------------------------------------------------------------
    // Views
    // -------------------------------------------------------------------------------------

    /**
     * The widget at its real size, drawn by the same code as the home screen and scaled down only
     * when it would not fit the space above the controls. Touches are kept from its buttons.
     */
    private class Preview(val context: Context, val kind: WidgetKind, val widthDp: Int, val heightDp: Int) {
        val box: FrameLayout = object : FrameLayout(context) {
            override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(event: MotionEvent): Boolean = true

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                fit()
            }
        }
        private val slot = FrameLayout(context)

        /** The scale [fit] chose. The view's own scale is in between while it animates. */
        private var fitted = 1f
        private val generation = AtomicInteger()
        /** True after the one late draw that waits for fetched covers was scheduled. */
        private var lateRenderScheduled = false
        private val density = context.resources.displayMetrics.density

        init {
            box.clipChildren = false
            box.addView(slot, FrameLayout.LayoutParams((widthDp * density).toInt(), (heightDp * density).toInt(), Gravity.CENTER))
            box.addView(
                TextView(context).apply {
                    text = Lang.t("Resize it on your home screen: it shows more as it grows")
                    setTextColor(INK_MUTED)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    gravity = Gravity.CENTER
                },
                FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = (6 * density).toInt() },
            )
            box.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        /** Scales the widget down to fit the box, keeping a margin. */
        private fun fit() {
            val room = box.width - 32 * density
            val roomHeight = box.height - 44 * density
            if (room <= 0 || roomHeight <= 0) return
            val scale = min(1f, min(room / (widthDp * density), roomHeight / (heightDp * density)))
            fitted = scale
            slot.scaleX = scale
            slot.scaleY = scale
        }

        fun render(style: WidgetStyle, animate: Boolean) {
            val ticket = generation.incrementAndGet()
            renderer.execute {
                if (ticket != generation.get()) return@execute
                val views = runCatching { SpotishitWidgets.preview(context, kind, widthDp, heightDp, style) }
                    .onFailure { Log.w(TAG, "The widget preview could not be drawn", it) }
                    .getOrNull() ?: return@execute
                main.post {
                    if (ticket != generation.get()) return@post
                    runCatching {
                        val view = views.apply(context, slot)
                        slot.removeAllViews()
                        slot.addView(view, FrameLayout.LayoutParams(-1, -1))
                        if (animate) {
                            view.alpha = 0.4f
                            view.animate().alpha(1f).setDuration(180).start()
                            val base = fitted
                            slot.scaleX = base * 0.96f
                            slot.scaleY = base * 0.96f
                            slot.animate().scaleX(base).scaleY(base).setInterpolator(OvershootInterpolator(2.5f)).setDuration(260).start()
                        }
                    }.onFailure { Log.w(TAG, "The widget preview could not be shown", it) }
                }
            }
            // Covers fetched by the first draw arrive a moment later. One late draw is enough.
            if (!animate && !lateRenderScheduled) {
                lateRenderScheduled = true
                main.postDelayed({ if (box.isAttachedToWindow && ticket == generation.get()) render(style, false) }, 1500L)
            }
        }
    }

    /**
     * A small picture of one Look: its background and colours as they would look with the current
     * cover, the cover in the Look's shape, a title, a subtitle and the play button, with its name.
     */
    private class LookCard(context: Context, val look: WidgetConfig.Look, val sources: ColorSources, val cover: Bitmap?) : View(context) {
        private val style = look.apply(WidgetStyle())
        private val colors = WidgetPalette.resolve(style, sources)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val density = resources.displayMetrics.density
        private var chosen = false
        private var lift = 0f

        init {
            // The glow uses a blur, which needs software drawing.
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            contentDescription = Lang.t(look.name) + ". " + Lang.t(look.about)
            isClickable = true
        }

        fun setChosen(value: Boolean) {
            if (chosen == value) return
            chosen = value
            ValueAnimator.ofFloat(lift, if (value) 1f else 0f).apply {
                duration = 220
                interpolator = OvershootInterpolator(2f)
                addUpdateListener {
                    lift = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val cardH = height - 22 * density
            val pad = 3 * density
            val card = RectF(pad, pad, w - pad, cardH - pad)
            val radius = 16 * density
            val scale = 0.94f + 0.06f * lift
            canvas.save()
            canvas.scale(scale, scale, w / 2f, cardH / 2f)

            // The "wallpaper" behind see-through looks.
            paint.shader = null
            paint.color = 0xff2b2f3a.toInt()
            canvas.drawRoundRect(card, radius, radius, paint)
            if (style.theme == WidgetConfig.THEME_ARTWORK && cover != null) {
                paint.shader = crop(cover, card)
                canvas.drawRoundRect(card, radius, radius, paint)
                paint.shader = null
            }
            if (colors.gradientAlpha > 0) {
                paint.color = (colors.gradient and 0x00ffffff) or (colors.gradientAlpha shl 24)
                canvas.drawRoundRect(card, radius, radius, paint)
            }
            if (colors.fillAlpha > 0) {
                paint.color = (colors.fill and 0x00ffffff) or (colors.fillAlpha shl 24)
                canvas.drawRoundRect(card, radius, radius, paint)
            }

            // The cover in the Look's shape, with its glow.
            val art = card.width() * 0.46f
            val ax = card.left + 10 * density
            val ay = card.top + 10 * density
            val artRect = RectF(ax, ay, ax + art, ay + art)
            val round = style.art == WidgetConfig.ART_CIRCLE || style.art == WidgetConfig.ART_VINYL
            if (style.glow) {
                paint.color = (glowColor() and 0x00ffffff) or 0xc0000000.toInt()
                paint.maskFilter = BlurMaskFilter(art * 0.22f, BlurMaskFilter.Blur.NORMAL)
                if (round) canvas.drawCircle(artRect.centerX(), artRect.centerY(), art * 0.5f, paint) else canvas.drawRoundRect(artRect, art * 0.2f, art * 0.2f, paint)
                paint.maskFilter = null
            }
            drawCover(canvas, artRect)

            // Title and subtitle bars and the play button.
            val barLeft = card.left + 10 * density
            val barTop = artRect.bottom + 9 * density
            paint.color = colors.text
            canvas.drawRoundRect(RectF(barLeft, barTop, card.right - 22 * density, barTop + 5 * density), 3 * density, 3 * density, paint)
            paint.color = colors.secondary
            canvas.drawRoundRect(RectF(barLeft, barTop + 9 * density, card.right - 34 * density, barTop + 13 * density), 2 * density, 2 * density, paint)
            paint.color = colors.accent
            canvas.drawCircle(card.right - 16 * density, artRect.centerY(), 9 * density, paint)
            paint.color = colors.onAccent
            val cx = card.right - 16 * density
            val cy = artRect.centerY()
            val tri = Path().apply {
                moveTo(cx - 2.6f * density, cy - 4f * density)
                lineTo(cx + 4.2f * density, cy)
                lineTo(cx - 2.6f * density, cy + 4f * density)
                close()
            }
            canvas.drawPath(tri, paint)

            if (lift > 0.01f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.2f * density
                paint.color = (INK and 0x00ffffff) or ((255 * lift.coerceIn(0f, 1f)).toInt() shl 24)
                canvas.drawRoundRect(card, radius, radius, paint)
                paint.style = Paint.Style.FILL
            }
            canvas.restore()

            // The name.
            paint.color = if (chosen) INK else INK_MUTED
            paint.textSize = 12 * resources.displayMetrics.scaledDensity
            paint.typeface = Typeface.create(Typeface.DEFAULT, if (chosen) Typeface.BOLD else Typeface.NORMAL)
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(Lang.t(look.name), w / 2f, height - 5 * density, paint)
        }

        private fun glowColor(): Int = style.accent.takeIf { it != 0 } ?: WidgetPalette.vivid(sources.albumAccent)

        private fun drawCover(canvas: Canvas, rect: RectF) {
            val r = rect.width() / 2f
            when (style.art) {
                WidgetConfig.ART_VINYL -> {
                    paint.color = 0xff0b0b0d.toInt()
                    canvas.drawCircle(rect.centerX(), rect.centerY(), r, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 0.8f * density
                    paint.color = 0x30ffffff
                    var ring = r * 0.92f
                    while (ring > r * 0.55f) {
                        canvas.drawCircle(rect.centerX(), rect.centerY(), ring, paint)
                        ring -= 2.4f * density
                    }
                    paint.style = Paint.Style.FILL
                    val label = RectF(rect.centerX() - r * 0.48f, rect.centerY() - r * 0.48f, rect.centerX() + r * 0.48f, rect.centerY() + r * 0.48f)
                    fillCover(canvas, label) { canvas.drawOval(label, paint) }
                }
                WidgetConfig.ART_CIRCLE -> fillCover(canvas, rect) { canvas.drawOval(rect, paint) }
                WidgetConfig.ART_SQUARE -> fillCover(canvas, rect) { canvas.drawRect(rect, paint) }
                else -> fillCover(canvas, rect) { canvas.drawRoundRect(rect, r * 0.28f, r * 0.28f, paint) }
            }
        }

        /** Fills a shape with the cover, or a soft placeholder when there is none. */
        private inline fun fillCover(canvas: Canvas, rect: RectF, shape: () -> Unit) {
            if (cover != null) {
                paint.shader = crop(cover, rect)
            } else {
                paint.shader = null
                paint.color = 0x55ffffff
            }
            shape()
            paint.shader = null
        }

        private fun crop(bitmap: Bitmap, rect: RectF): Shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            val scale = maxOf(rect.width() / bitmap.width, rect.height() / bitmap.height)
            setLocalMatrix(
                Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(rect.centerX() - bitmap.width * scale / 2f, rect.centerY() - bitmap.height * scale / 2f)
                },
            )
        }
    }

    /** One accent colour; colour 0 is "from the cover", drawn as a colour wheel. */
    private class Dot(context: Context, val color: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val density = resources.displayMetrics.density
        private var chosen = false

        init {
            isClickable = true
        }

        fun setChosen(value: Boolean) {
            if (chosen == value) return
            chosen = value
            animate().scaleX(if (value) 1.12f else 1f).scaleY(if (value) 1.12f else 1f).setInterpolator(OvershootInterpolator(3f)).setDuration(220).start()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f - 5 * density
            if (color == 0) {
                paint.shader = SweepGradient(cx, cy, intArrayOf(0xffff3b4a.toInt(), 0xffffc247.toInt(), 0xff1ed760.toInt(), 0xff4cc2ff.toInt(), 0xff9b7bff.toInt(), 0xffff3b4a.toInt()), null)
            } else {
                paint.shader = null
                paint.color = color
            }
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, r, paint)
            paint.shader = null
            if (chosen) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.2f * density
                paint.color = INK
                canvas.drawCircle(cx, cy, r + 3.2f * density, paint)
            }
        }
    }

    /** One cover shape: rounded, circle, square or vinyl, with its name. */
    private class ShapeChip(context: Context, val shape: Int, private val name: String) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val density = resources.displayMetrics.density
        private var chosen = false

        init {
            isClickable = true
            contentDescription = name
        }

        fun setChosen(value: Boolean) {
            if (chosen == value) return
            chosen = value
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
            paint.style = Paint.Style.FILL
            paint.color = if (chosen) INK else PANEL
            canvas.drawRoundRect(rect, height / 2f, height / 2f, paint)
            val ink = if (chosen) 0xff111114.toInt() else INK
            val s = 16 * density
            val cx = width / 2f
            val cy = height / 2f
            val icon = RectF(cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f)
            paint.color = ink
            when (shape) {
                WidgetConfig.ART_CIRCLE -> canvas.drawOval(icon, paint)
                WidgetConfig.ART_SQUARE -> canvas.drawRect(icon, paint)
                WidgetConfig.ART_VINYL -> {
                    canvas.drawOval(icon, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 0.9f * density
                    paint.color = if (chosen) 0x66ffffff else 0x66000000
                    canvas.drawCircle(cx, cy, s * 0.36f, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = if (chosen) INK else 0xff3a3a40.toInt()
                    canvas.drawCircle(cx, cy, s * 0.16f, paint)
                }
                else -> canvas.drawRoundRect(icon, s * 0.3f, s * 0.3f, paint)
            }
        }
    }

    /** A feature tile: an icon over a label, filled while the feature is on. */
    private class Tile(context: Context, val feature: Feature) : LinearLayout(context) {
        private val density = resources.displayMetrics.density
        private val icon = ImageView(context)
        private val label = TextView(context)
        private val shape = GradientDrawable().apply { cornerRadius = 18 * density }
        private var on: Boolean? = null

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            background = shape
            isClickable = true
            isFocusable = true
            addView(icon, LayoutParams((22 * density).toInt(), (22 * density).toInt()))
            label.text = Lang.t(feature.name)
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            label.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            label.maxLines = 1
            label.ellipsize = android.text.TextUtils.TruncateAt.END
            label.setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), 0)
            addView(label, LayoutParams(-2, -2))
        }

        fun setOn(value: Boolean) {
            if (on == value) return
            on = value
            val ink = if (value) 0xff111114.toInt() else INK
            shape.setColor(if (value) INK else PANEL)
            label.setTextColor(ink)
            if (feature.icon == ICON_DJ) {
                icon.setImageBitmap(DjWidgetBridge.badge((22 * density).toInt(), value, false))
            } else {
                icon.setImageDrawable(SoundIcons(feature.icon, ink, (22 * density).toInt()))
            }
            contentDescription = Lang.t(feature.name) + ", " + Lang.t(if (value) "On" else "Off")
        }
    }

    private fun decode(file: File, px: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}
