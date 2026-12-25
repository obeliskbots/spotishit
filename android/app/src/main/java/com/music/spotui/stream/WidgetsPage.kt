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

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.music.spotui.threads.Workers
import com.music.spotui.ui.widget.CompactWidget
import com.music.spotui.ui.widget.CoverWidget
import com.music.spotui.ui.widget.LibraryWidget
import com.music.spotui.ui.widget.SpotishitWidgets
import com.music.spotui.ui.widget.WidgetConfig
import com.music.spotui.ui.widget.WidgetConfigureActivity
import com.music.spotui.ui.widget.WidgetKind
import com.music.spotui.ui.widget.WidgetStyle
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * Settings > Appearance > Widgets: the widgets on the home screen, each of which opens the widget
 * studio ([WidgetStudio]), and live previews of the three widgets with buttons that place them.
 * Styling happens in the studio, on the widget itself.
 */
object WidgetsPage {
    const val TITLE = "Widgets"
    private const val TAG = "WidgetsPage"
    private const val MARKER = "widgets-page"

    /** A widget to open directly the next time the page is shown, set by the launcher's reconfigure action. */
    @Volatile
    private var pendingWidget = AppWidgetManager.INVALID_APPWIDGET_ID

    /** Draws the previews off the main thread; the newest request wins. */
    private val renderer = Workers.single("spotishit-widget-preview")
    private val main = Handler(Looper.getMainLooper())

    /** A preview size choice: its label and size in dp. */
    private class Size(val label: String, val width: Int, val height: Int)

    /** One widget the launcher offers, with the sizes the preview can show it at. */
    private class Offer(val kind: WidgetKind, val name: String, val about: String, val provider: Class<*>, val sizes: List<Size>)

    private val OFFERS = listOf(
        Offer(
            WidgetKind.PLAYER,
            "Player",
            "Resize it from one row to a full player with what plays next.",
            CompactWidget::class.java,
            listOf(Size("1 row", 320, 98), Size("2 rows", 320, 217), Size("Tall", 320, 337), Size("Narrow", 150, 217)),
        ),
        Offer(
            WidgetKind.FOR_YOU,
            "For you",
            "A greeting, the DJ, places to jump back into and picks for the time of day.",
            LibraryWidget::class.java,
            listOf(Size("Medium", 320, 217), Size("Large", 320, 456)),
        ),
        Offer(
            WidgetKind.COVER,
            "Cover",
            "The artwork across the whole widget, with the controls on top.",
            CoverWidget::class.java,
            listOf(Size("Small", 150, 150), Size("Large", 260, 260)),
        ),
    )

    @JvmStatic
    fun summary(context: Context): String {
        val count = runCatching { SpotishitWidgets.placed(context, AppWidgetManager.getInstance(context)).size }.getOrDefault(0)
        return when (count) {
            0 -> Lang.t("Player, For you and Cover widgets")
            1 -> Lang.t("1 on your home screen")
            else -> Lang.format("{} on your home screen", count)
        }
    }

    /** Opens the studio of widget [widgetId], or this page when it is not one of ours. */
    @JvmStatic
    fun startAt(widgetId: Int) {
        pendingWidget = widgetId
        SettingsHome.startAt(TITLE)
    }

    @JvmStatic
    fun page(context: Context, host: SoundSettings.Host) {
        host.open(TITLE, "Appearance") {
            val content = host.content()
            content.addView(View(context).apply { tag = MARKER }, LinearLayout.LayoutParams(0, 0))
            placedSection(context, content)
            SettingsRows.group(context, content, "Add a widget")
            for (offer in OFFERS) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(SettingsRows.dp(context, 20f), SettingsRows.dp(context, 14f), SettingsRows.dp(context, 16f), SettingsRows.dp(context, 2f))
                }
                row.addView(SettingsRows.label(context, offer.name, 18, 1, SettingsRows.text()), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(pill(context, "Add") { pin(context, offer) }, LinearLayout.LayoutParams(-2, SettingsRows.dp(context, 40f)))
                content.addView(row, LinearLayout.LayoutParams(-1, -2))
                val preview = Preview(context)
                preview.panel.setOnClickListener { pin(context, offer) }
                content.addView(preview.panel, panelParams(context))
                val size = offer.sizes[defaultSize(offer)]
                preview.show(offer.kind, size.width, size.height, null) { WidgetConfig.load(context) }
            }
        }
        val target = pendingWidget
        pendingWidget = AppWidgetManager.INVALID_APPWIDGET_ID
        if (target != AppWidgetManager.INVALID_APPWIDGET_ID && SpotishitWidgets.describe(context, target) != null) {
            openStudio(context, target)
        }
    }

    /** A white pill button with a plus, the style of the widget studio's buttons. */
    private fun pill(context: Context, text: String, click: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(SettingsRows.dp(context, 14f), 0, SettingsRows.dp(context, 18f), 0)
            background = GradientDrawable().apply {
                cornerRadius = SettingsRows.dp(context, 20f).toFloat()
                setColor(0xfff5f5f7.toInt())
            }
            isClickable = true
            isFocusable = true
            contentDescription = Lang.t(text)
            setOnClickListener { click() }
        }
        row.addView(
            android.widget.ImageView(context).apply { setImageDrawable(SoundIcons(SoundIcons.PLUS, 0xff111114.toInt(), SettingsRows.dp(context, 18f))) },
            LinearLayout.LayoutParams(SettingsRows.dp(context, 18f), SettingsRows.dp(context, 18f)),
        )
        row.addView(
            TextView(context).apply {
                this.text = Lang.t(text)
                setTextColor(0xff111114.toInt())
                textSize = 14f
                typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setPadding(SettingsRows.dp(context, 6f), 0, 0, 0)
            },
        )
        return row
    }

    /** The size the preview shows [offer] at: the size the launcher places it at first. */
    private fun defaultSize(offer: Offer): Int = when (offer.kind) {
        WidgetKind.PLAYER -> 1
        else -> 0
    }

    private fun panelParams(context: Context): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(-1, -2)
        params.setMargins(SettingsRows.dp(context, 16f), SettingsRows.dp(context, 6f), SettingsRows.dp(context, 16f), SettingsRows.dp(context, 6f))
        return params
    }

    /** The placed widgets, each drawn as it is on the home screen; tapping one opens its studio. */
    private fun placedSection(context: Context, content: LinearLayout) {
        val placed = runCatching { SpotishitWidgets.placed(context, AppWidgetManager.getInstance(context)) }.getOrDefault(emptyList())
        if (placed.isEmpty()) return
        SettingsRows.group(context, content, "Tap one to style it")
        for ((id, kind) in placed) {
            val described = SpotishitWidgets.describe(context, id) ?: continue
            val preview = Preview(context)
            preview.panel.setOnClickListener { openStudio(context, id) }
            preview.panel.contentDescription = Lang.t(widgetName(kind, 1, 1)) + ". " + Lang.t("Tap to style it")
            content.addView(preview.panel, panelParams(context))
            preview.show(kind, described.second, described.third, id) { WidgetConfig.load(context, id) }
        }
    }

    /** Opens the widget studio for widget [widgetId]. */
    private fun openStudio(context: Context, widgetId: Int) {
        val intent = Intent(context, WidgetConfigureActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure { Log.w(TAG, "The widget studio could not be opened", it) }
    }

    private fun widgetName(kind: WidgetKind, number: Int, total: Int): String {
        val base = when (kind) {
            WidgetKind.PLAYER -> "Player widget"
            WidgetKind.FOR_YOU -> "For you widget"
            WidgetKind.COVER -> "Cover widget"
        }
        return if (total > 1) "${Lang.t(base)} $number" else Lang.t(base)
    }

    private fun icon(kind: WidgetKind): Int = when (kind) {
        WidgetKind.PLAYER -> SoundIcons.PLAY
        WidgetKind.FOR_YOU -> SoundIcons.SPARK
        WidgetKind.COVER -> SoundIcons.ALBUM
    }

    /**
     * Asks the launcher to place a widget of [offer]'s kind. Launchers that do not support it
     * get a short explanation of how to add one by hand.
     */
    private fun pin(context: Context, offer: Offer) {
        val manager = AppWidgetManager.getInstance(context)
        val supported = runCatching { manager.isRequestPinAppWidgetSupported }.getOrDefault(false)
        if (!supported) {
            SettingsRows.toast(context, "Add it from your home screen")
            return
        }
        // Once the launcher has placed it, the studio opens on the new widget.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val studio = PendingIntent.getActivity(
            context,
            offer.kind.ordinal,
            Intent(context, WidgetConfigureActivity::class.java).setAction("com.music.spotui.widget.PLACED:" + offer.kind.name),
            flags,
        )
        val placed = runCatching {
            manager.requestPinAppWidget(ComponentName(context, offer.provider), null, studio)
        }.getOrElse { error ->
            Log.w(TAG, "The launcher refused the widget", error)
            false
        }
        if (!placed) SettingsRows.toast(context, "Add it from your home screen")
    }

    /**
     * A live preview: the widget drawn by the same code as the home screen, on a backdrop that
     * stands in for the wallpaper. Touches are kept from the widget's buttons.
     */
    private class Preview(private val context: Context) {
        val panel: FrameLayout = TouchShield(context)
        private val slot = FrameLayout(context)
        private val generation = AtomicInteger()
        private var kind = WidgetKind.PLAYER
        private var width = 0
        private var height = 0
        private var widgetId: Int? = null
        private var style: () -> WidgetStyle = { WidgetStyle() }

        init {
            val backdrop = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xff4a5d8c.toInt(), 0xff2a2f4f.toInt(), 0xff5a3550.toInt()),
            )
            backdrop.cornerRadius = SettingsRows.dp(context, 24f).toFloat()
            panel.background = backdrop
            val pad = SettingsRows.dp(context, 14f)
            panel.setPadding(pad, pad, pad, pad)
            panel.addView(slot, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            panel.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun show(kind: WidgetKind, widthDp: Int, heightDp: Int, widgetId: Int?, style: () -> WidgetStyle) {
            this.kind = kind
            this.widgetId = widgetId
            this.style = style
            val density = context.resources.displayMetrics.density
            // The panel leaves 16 dp page margins and 14 dp padding on each side.
            val room = (context.resources.displayMetrics.widthPixels / density).toInt() - 60
            width = min(widthDp, room).coerceAtLeast(110)
            height = heightDp
            slot.layoutParams = FrameLayout.LayoutParams(SettingsRows.dp(context, width.toFloat()), SettingsRows.dp(context, height.toFloat()), Gravity.CENTER)
            panel.minimumHeight = SettingsRows.dp(context, height + 28f)
            refresh()
            // Covers that were not stored yet are fetched by the first draw; draw once more after that.
            main.postDelayed({ if (panel.isAttachedToWindow) refresh() }, 1500L)
        }

        fun refresh() {
            val ticket = generation.incrementAndGet()
            val kind = kind
            val width = width
            val height = height
            val current = style()
            renderer.execute {
                if (ticket != generation.get()) return@execute
                val views = runCatching { SpotishitWidgets.preview(context, kind, width, height, current) }
                    .onFailure { Log.w(TAG, "The widget preview could not be drawn", it) }
                    .getOrNull() ?: return@execute
                main.post {
                    if (ticket != generation.get()) return@post
                    runCatching {
                        val view = views.apply(context, slot)
                        slot.removeAllViews()
                        slot.addView(view, FrameLayout.LayoutParams(-1, -1))
                    }.onFailure { Log.w(TAG, "The widget preview could not be shown", it) }
                }
            }
        }
    }

    /** A frame that keeps every touch, so a preview's buttons do not start playback; a tap clicks the whole preview. */
    private class TouchShield(context: Context) : FrameLayout(context) {
        override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            // The whole preview acts as one button when the page gave it a click listener.
            if (event.actionMasked == MotionEvent.ACTION_UP && hasOnClickListeners()) performClick()
            return true
        }
    }
}
