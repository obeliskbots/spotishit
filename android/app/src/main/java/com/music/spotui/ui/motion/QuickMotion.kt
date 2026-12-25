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

package com.music.spotui.ui.motion

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import com.music.spotui.NewerAndroid
import com.music.spotui.ui.components.windowOpened
import java.lang.reflect.Method

/**
 * Plays Spotishit's own animations at half the length the system animation setting gives them,
 * as they run when the developer options' animation scales are set to 0.5x.
 *
 * Two clocks are adjusted, in this process only; the system setting is left as it is:
 *  - Compose: every window's recomposer carries [scale] as its [MotionDurationScale], which
 *    Compose animations, transitions, ripples and list animations read when they start.
 *  - Views: the process-wide duration scale of [ValueAnimator], which property animations,
 *    `View.animate()`, layout transitions and list item animations use.
 *
 * The window manager sets the [ValueAnimator] scale itself when the first window of the process
 * opens and whenever the setting (or a power mode that turns animations off) changes it, so the
 * scale is checked and set again at those moments. Animations that stand for real time, such as
 * a story card timed to a music clip, run under [realTime] instead.
 *
 * Window and activity transitions are drawn by the system and keep the system's speed;
 * [WindowMotion] gives the app's own windows shorter ones. The Settings windows' transition
 * resources are written at the shorter length already.
 */
object QuickMotion {
    private const val TAG = "SpotishitMotion"

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val current = mutableFloatStateOf(QuickMotionRules.FACTOR)

    /** The animator duration scale the system last chose; 1 unless changed in developer options. */
    @Volatile
    private var systemScale = 1f

    /** The value this object last gave [ValueAnimator]; NaN until it has set one. */
    @Volatile
    private var applied = Float.NaN

    @Volatile
    private var setter: Method? = null
    private var installed = false

    // ValueAnimator holds its scale listeners weakly, so this object keeps the listener alive.
    private var scaleListener: Any? = null

    /** The Compose duration scale of every Spotishit window. */
    val scale: MotionDurationScale = object : MotionDurationScale {
        override val scaleFactor: Float get() = current.floatValue
    }

    /**
     * A Compose duration scale of 1, for animations that measure real time, such as a timer
     * drawn as a progress bar. Used with `withContext(QuickMotion.realTime) { ... }`.
     */
    val realTime: MotionDurationScale = object : MotionDurationScale {
        override val scaleFactor: Float get() = 1f
    }

    /**
     * Starts the shorter animations in this process. Called from `Application.onCreate`, before
     * any window or Compose view exists; later calls do nothing.
     */
    @JvmStatic
    fun install(app: Application) {
        if (installed) return
        installed = true
        systemScale = readSetting(app)
        current.floatValue = QuickMotionRules.scaleFor(systemScale)
        installCompose()
        setter = findSetter()
        applyScale()
        watchSetting(app)
        watchAnimatorScale()
        app.registerActivityLifecycleCallbacks(Activities)
        Log.i(TAG, "Animations at ${current.floatValue}x (system ${systemScale}x, views ${if (setter != null) "on" else "unavailable"})")
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun installCompose() {
        // The factory is the one Compose uses by default, with this object's duration scale in
        // place of the one Compose would read from the system setting.
        WindowRecomposerPolicy.setFactory(object : WindowRecomposerFactory {
            override fun createRecomposer(windowRootView: View): Recomposer =
                windowRootView.createLifecycleAwareWindowRecomposer(scale).also { windowOpened(it.effectCoroutineContext) }
        })
    }

    private fun readSetting(app: Application): Float {
        val value = runCatching {
            Settings.Global.getFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        return if (value.isFinite() && value >= 0f) value else 1f
    }

    // ValueAnimator.setDurationScale is the method the window manager's own callback calls. It is
    // not part of the public SDK but is open to apps; when it cannot be found, only the Compose
    // animations are shortened.
    @SuppressLint("DiscouragedPrivateApi")
    private fun findSetter(): Method? = runCatching {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
    }.onFailure { Log.w(TAG, "View animations keep the system speed: ${it.javaClass.simpleName}") }
        .getOrNull()

    /** Sets both clocks for the current system scale. Runs on the main thread. */
    private fun applyScale() {
        val target = QuickMotionRules.scaleFor(systemScale)
        current.floatValue = target
        val method = setter ?: return
        applied = target
        runCatching { method.invoke(null, target) }.onFailure {
            setter = null
            Log.w(TAG, "View animations keep the system speed: ${it.javaClass.simpleName}")
        }
    }

    /** Takes a [ValueAnimator] scale that something else set as the system's new choice. */
    private fun recheck() {
        if (setter == null) return
        // Public since Android 13; earlier versions may refuse the call.
        //noinspection NewApi
        val now = runCatching { ValueAnimator.getDurationScale() }.getOrElse { return }
        if (now == applied) return
        systemScale = now
        applyScale()
        Log.i(TAG, "System set animations to ${now}x; now ${current.floatValue}x")
    }

    private fun watchSetting(app: Application) {
        runCatching {
            app.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                object : ContentObserver(main) {
                    override fun onChange(selfChange: Boolean) {
                        systemScale = readSetting(app)
                        applyScale()
                        Log.i(TAG, "Animation setting changed to ${systemScale}x; now ${current.floatValue}x")
                        // Before Android 13 nothing reports the window manager setting the scale
                        // after the setting changed, so the scale is checked again shortly after.
                        if (Build.VERSION.SDK_INT < 33) {
                            main.postDelayed(::recheck, 400L)
                            main.postDelayed(::recheck, 1_500L)
                        }
                    }
                },
            )
        }.onFailure { Log.w(TAG, "Animation setting not watched: ${it.javaClass.simpleName}") }
    }

    private fun watchAnimatorScale() {
        if (Build.VERSION.SDK_INT < 33 || setter == null) return
        // Called on the thread that set the scale, which for the window manager is a binder
        // thread, and also for this object's own changes, which match [applied] and are skipped.
        val listener = ValueAnimator.DurationScaleChangeListener { value ->
            if (value != applied) main.post(::recheck)
        }
        scaleListener = listener
        NewerAndroid.onAnimatorScale(listener)
    }

    private object Activities : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = WindowMotion.onCreated(activity)

        // The window manager sets the scale when the first window of the process is added, which
        // happens after the activity's onResume, so the check is posted to run once that is done.
        override fun onActivityResumed(activity: Activity) {
            main.post(::recheck)
        }

        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}

/** The arithmetic of [QuickMotion], kept apart from Android so it can be tested on the JVM. */
internal object QuickMotionRules {
    /** Share of the default animation length that Spotishit's animations take. */
    const val FACTOR = 0.5f

    /**
     * The duration scale for a system animator duration scale. Animations never run longer than
     * half their default length; a shorter system choice, including animations off (0), is kept,
     * and a longer one (slow motion for checking animations) is halved.
     */
    fun scaleFor(system: Float): Float = when {
        !system.isFinite() || system < 0f -> FACTOR
        system <= FACTOR -> system
        system < 1f -> FACTOR
        else -> system * FACTOR
    }
}
