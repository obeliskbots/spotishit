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
package com.music.spotui.ui

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.inspector.WindowInspector
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.window.DialogWindowProvider
import com.music.spotui.BuildConfig
import com.music.spotui.ui.theme.ZiroRed
import java.util.Collections
import java.util.WeakHashMap

/**
 * Draws a ring around the control that has the keyboard's focus, on every page and dialog of the
 * phone app.
 *
 * Most controls draw no focus state of their own. The ring is therefore drawn in one place, over
 * the window's content, at the position the focused view reports. It is shown only while the
 * window is out of touch mode, which Android leaves when a key such as Tab or an arrow is pressed
 * and enters again at the first touch, so nothing changes for a finger. The TV app marks the
 * focused control in its own design and does not use this.
 */
object FocusRing : Application.ActivityLifecycleCallbacks {
    private val followed: MutableSet<Window> = Collections.newSetFromMap(WeakHashMap())

    fun install(app: Application) {
        if (!BuildConfig.IS_TV) app.registerActivityLifecycleCallbacks(this)
    }

    // Not at creation: reading the decor view there would keep an activity from choosing the
    // features of its window.
    override fun onActivityStarted(activity: Activity) = follow(activity.window)

    internal fun follow(window: Window) {
        val callback = window.callback ?: return
        if (followed.add(window)) window.callback = FocusRingCallback(callback, FocusRingDrawer(window.decorView))
    }

    /** Follows the Compose dialogs that are open now; they have a window without an activity. */
    internal fun followDialogs() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        WindowInspector.getGlobalWindowViews().forEach { root -> dialogWindow(root)?.let(::follow) }
    }

    /** The window of a Compose dialog, which its content view, a few levels below the root, gives. */
    private fun dialogWindow(view: View, depth: Int = 0): Window? {
        if (view is DialogWindowProvider) return view.window
        if (view !is ViewGroup || depth == 4) return null
        return (0 until view.childCount).firstNotNullOfOrNull { dialogWindow(view.getChildAt(it), depth + 1) }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/**
 * Passes everything on to [page] and lets [ring] look for the focus in the frame after each key:
 * a key that no control takes moves the focus only after the window has returned it.
 */
internal class FocusRingCallback(
    private val page: Window.Callback,
    val ring: FocusRingDrawer,
) : Window.Callback by page {
    private val look = Runnable(ring::update)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        ring.decor.postOnAnimation(look)
        return page.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        page.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            ring.update()
        } else {
            ring.hide()
            ring.decor.post(FocusRing::followDialogs)
        }
    }

    // Methods with a default body in Java are not passed on by the delegation above.
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        page.onProvideKeyboardShortcuts(data, menu, deviceId)

    override fun onPointerCaptureChanged(hasCapture: Boolean) = page.onPointerCaptureChanged(hasCapture)
}

/** The ring of one window. While it is shown it follows the control through scrolling and motion. */
internal class FocusRingDrawer(val decor: View) :
    ViewTreeObserver.OnPreDrawListener,
    ViewTreeObserver.OnTouchModeChangeListener {
    private val density = decor.resources.displayMetrics.density
    private val line = GradientDrawable().apply { cornerRadius = 8 * density }
    private val focused = Rect()

    /** Where the ring is drawn; empty while there is none. */
    val place = Rect()
    private var following = false

    fun update() {
        if (decor.isInTouchMode || !decor.isAttachedToWindow) return hide()
        if (!following) {
            following = true
            decor.overlay.add(line)
            decor.viewTreeObserver.addOnPreDrawListener(this)
            decor.viewTreeObserver.addOnTouchModeChangeListener(this)
        }
        onPreDraw()
    }

    fun hide() {
        if (!following) return
        following = false
        place.setEmpty()
        line.bounds = place
        decor.overlay.remove(line)
        decor.viewTreeObserver.removeOnPreDrawListener(this)
        decor.viewTreeObserver.removeOnTouchModeChangeListener(this)
    }

    override fun onTouchModeChanged(isInTouchMode: Boolean) {
        if (isInTouchMode) hide()
    }

    override fun onPreDraw(): Boolean {
        if (!findControl()) focused.setEmpty()
        if (focused != place) {
            place.set(focused)
            line.setStroke((2 * density).toInt(), ZiroRed.toArgb())
            line.bounds = place
        }
        return true
    }

    /**
     * Reads the place of the focused control into [focused]. A text field shows its cursor, and a
     * view that fills the window is a page or a list whose controls do not have the focus.
     */
    private fun findControl(): Boolean {
        val view = decor.findFocus() ?: return false
        if (view === decor || view.onCheckIsTextEditor()) return false
        view.getFocusedRect(focused)
        if (focused.isEmpty || focused.left == Int.MIN_VALUE) return false
        (decor as ViewGroup).offsetDescendantRectToMyCoords(view, focused)
        if (focused.width() > decor.width * 0.9f && focused.height() > maxOf(decor.height * 0.5f, 240 * density)) return false
        val gap = (3 * density).toInt()
        focused.inset(-gap, -gap)
        return focused.intersect(0, 0, decor.width, decor.height)
    }
}
