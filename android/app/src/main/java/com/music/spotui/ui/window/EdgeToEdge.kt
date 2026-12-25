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
package com.music.spotui.ui.window

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.annotation.ColorInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/**
 * Lets a window of its own reach behind the status and the navigation bar, which stay transparent. A
 * window whose theme does not draw them, such as Android's translucent one, would show both in black.
 */
fun Window.drawBehindSystemBars() {
    WindowCompat.setDecorFitsSystemWindows(this, false)
    addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    @Suppress("DEPRECATION")
    statusBarColor = Color.TRANSPARENT
    @Suppress("DEPRECATION")
    navigationBarColor = Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        isStatusBarContrastEnforced = false
        isNavigationBarContrastEnforced = false
    }
}

/** Whether signs on [background] have to be dark to be seen, such as Android's navigation buttons. */
internal fun needsDarkSigns(@ColorInt background: Int): Boolean =
    ColorUtils.calculateLuminance(ColorUtils.setAlphaComponent(background, 255)) > LIGHT_FROM

private const val LIGHT_FROM = 0.45

/** Shows Android's navigation buttons, which stand on [background] in this window, dark on a light colour and white on a dark one. */
fun Window.navigationButtonsOver(@ColorInt background: Int) {
    WindowCompat.getInsetsController(this, decorView).isAppearanceLightNavigationBars = needsDarkSigns(background)
}

/** [navigationButtonsOver] for a page whose status bar stands on the same colour. */
fun Window.barSignsOver(@ColorInt background: Int) {
    navigationButtonsOver(background)
    WindowCompat.getInsetsController(this, decorView).isAppearanceLightStatusBars = needsDarkSigns(background)
}

/** [navigationButtonsOver] for the window of the dialog or Material sheet that this is drawn in. */
@Composable
internal fun DialogNavigationButtonsOver(background: androidx.compose.ui.graphics.Color) {
    val dialog = LocalView.current.parent as? DialogWindowProvider ?: return
    SideEffect { dialog.window.navigationButtonsOver(background.toArgb()) }
}

/**
 * Lets the window of a sheet at the bottom reach the edge of the screen, behind the navigation bar.
 * What stands on the sheet, [panel], keeps clear of the bar. The sheet has the colour [background].
 */
fun Window.reachBottomEdge(panel: View, @ColorInt background: Int) {
    @Suppress("DEPRECATION")
    navigationBarColor = Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isNavigationBarContrastEnforced = false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        setDecorFitsSystemWindows(false)
        attributes = attributes.apply {
            fitInsetsTypes = 0
            fitInsetsSides = 0
        }
    } else {
        @Suppress("DEPRECATION")
        decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
    // Up to Android 10 the line above also resets the colour of the buttons.
    navigationButtonsOver(background)
    val space = panel.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(panel) { view, insets ->
        view.updatePadding(bottom = space + insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
        insets
    }
    ViewCompat.requestApplyInsets(panel)
}
