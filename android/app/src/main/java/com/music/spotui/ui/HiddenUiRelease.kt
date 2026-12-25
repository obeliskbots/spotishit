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
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.bumptech.glide.Glide
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.lyrics.BackgroundMemory
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.ui.notification.ForegroundWatch
import com.music.spotui.webengine.FirefoxEngineRuntime
import java.lang.ref.WeakReference

/**
 * Releases the main activity instance after the app has been hidden for a while.
 *
 * Music keeps playing from the playback service while the app is hidden, so the system keeps the
 * process in the foreground and never asks it to trim its interface: the window, its graphics
 * renderer and GPU context, the composition and the screens' view models stayed in memory for as
 * long as the music played. [Activity.releaseInstance] asks the system to destroy the activity
 * while keeping its task and saved state. When the user returns, the system creates the activity
 * again from that state, so the navigation stack, saved scroll positions and the player screen
 * are restored. Playback, the media session, the notification, widgets, lock screen controls,
 * Spotify Connect and the Count plays page run outside the activity and are not affected.
 *
 * A quick switch to another app returns to the same instance: the release waits [HIDDEN_MS]. The
 * activity also stays while a screen shown as a dialog (Settings and other full-screen pages) or
 * a web page such as a sign-in page is open, because the state of those screens is not part of
 * the saved state. Screens whose state lives only in their composition (the queue sheet, Search,
 * an unsaved Library order, sign-in, TV pairing, the cover designer) hold the activity through
 * [KeepWhile] or [hold] while they are open. Full-screen lyrics save whether they are open and
 * do not hold it. When the task or the window list
 * cannot be read, the activity is kept.
 */
object HiddenUiRelease {
    private const val TAG = "SpotishitHiddenUi"

    /** Time the app must stay hidden before its activity is released. */
    private const val HIDDEN_MS = 30_000L

    /** Interval between further attempts while something still needs the activity. */
    private const val RETRY_MS = 60_000L

    /** Attempts per hidden period, so a lasting reason costs at most a few wake-ups. */
    private const val MAX_ATTEMPTS = 5

    /**
     * Time after a track change while the activity is released before the image loader's memory
     * cache is emptied. By then the playback service has loaded the session covers of the new
     * track and its neighbours; it keeps them as compressed bytes, so the decoded copies left in
     * the memory cache serve no screen.
     */
    private const val ARTWORK_CLEAR_MS = 25_000L

    /** Processed widget bitmaps kept after a track change while released: one drawing's worth. */
    private const val WIDGET_ART_KEEP_BYTES = 3 * 1024 * 1024

    private val main = Handler(Looper.getMainLooper())
    private var target = WeakReference<Activity>(null)
    private var hiddenAt = 0L
    private var attempts = 0
    private var application: Context? = null

    /** True from a successful release until the activity is started again. */
    @Volatile
    private var released = false

    private val release = Runnable { attempt() }

    /** Open screens that need the activity, by reason, with a count per reason. */
    private val holds = HashMap<String, Int>()

    /**
     * Keeps the activity while a screen whose state is not saved is open. Every call is matched
     * by one call to [unhold] with the same [reason].
     */
    @JvmStatic
    fun hold(reason: String) {
        synchronized(holds) { holds[reason] = (holds[reason] ?: 0) + 1 }
    }

    /** Ends one [hold] made with the same [reason]. */
    @JvmStatic
    fun unhold(reason: String) {
        synchronized(holds) {
            val count = (holds[reason] ?: return) - 1
            if (count <= 0) holds.remove(reason) else holds[reason] = count
        }
    }

    /** Holds the activity with [reason] while [active] is true and the caller is in composition. */
    @Composable
    fun KeepWhile(active: Boolean, reason: String) {
        DisposableEffect(active, reason) {
            if (active) hold(reason)
            onDispose { if (active) unhold(reason) }
        }
    }

    private fun heldFor(): String? = synchronized(holds) {
        holds.keys.takeIf { it.isNotEmpty() }?.joinToString()
    }

    private val clearArtwork = Runnable { clearDecodedArtwork("after a track change") }

    /**
     * Empties the image loader's memory cache and bitmap pool and trims the widgets' processed
     * bitmaps while the activity is released. Main thread.
     */
    private fun clearDecodedArtwork(occasion: String) {
        val context = application
        if (!released || context == null || SpicyPerformance.analyze()) return
        try {
            Glide.get(context).clearMemory()
            // The widgets keep their processed bitmaps of every track drawn so far (up to 8 MB);
            // the least recently drawn go, the current track's stay.
            com.music.spotui.ui.widget.WidgetArt.trimMemory(WIDGET_ART_KEEP_BYTES)
            // The index of the image disk cache (about 3 MB) is opened again by the next cover
            // that is read or stored.
            ImageDiskCache.park(occasion)
            Log.i(TAG, "Decoded artwork released $occasion while the main screen is released")
        } catch (error: Throwable) {
            Log.w(TAG, "Artwork release unavailable", error)
        }
    }

    /**
     * Called once after the activity was released, before the collection that returns its memory.
     * The destroyed screen handed the covers it showed back to the image loader's memory cache,
     * and the session cover loads of the playback service leave their decoded copies there too;
     * no screen uses them until the activity is created again, which reads them back from the
     * disk cache. Main thread.
     */
    @JvmStatic
    fun releaseDecodedArtwork() = clearDecodedArtwork("with the screen")

    /** True while the main activity is released and no window of it exists. */
    @JvmStatic
    fun isReleased(): Boolean = released

    /** Called from the main activity's onStop; starts the hidden period. */
    @JvmStatic
    fun stopped(activity: Activity) {
        target = WeakReference(activity)
        application = activity.applicationContext
        hiddenAt = SystemClock.elapsedRealtime()
        attempts = 0
        main.removeCallbacks(release)
        main.postDelayed(release, HIDDEN_MS)
    }

    /** Called from the main activity's onStart; ends the hidden period. */
    @JvmStatic
    fun started(activity: Activity) {
        main.removeCallbacks(release)
        main.removeCallbacks(clearArtwork)
        // The screens read covers again, so the image index stays open from now on.
        ImageDiskCache.unpark()
        target = WeakReference(activity)
        if (released) {
            released = false
            Log.i(TAG, "Main screen created again from its saved state")
        }
    }

    /** Called on the main thread when the playing track changes. */
    @JvmStatic
    fun trackChanged() {
        if (!released) return
        main.removeCallbacks(clearArtwork)
        main.postDelayed(clearArtwork, ARTWORK_CLEAR_MS)
    }

    private fun attempt() {
        val activity = target.get() ?: return
        if (activity.isFinishing || activity.isDestroyed || SpicyPerformance.analyze()) return
        attempts++
        val reason = keepReason(activity)
        if (reason != null) {
            Log.i(TAG, "Main screen kept while hidden: $reason")
            if (attempts == 1) BackgroundMemory.uiKept()
            if (attempts < MAX_ATTEMPTS) main.postDelayed(release, RETRY_MS)
            return
        }
        val hiddenFor = (SystemClock.elapsedRealtime() - hiddenAt) / 1000L
        val done = try {
            activity.releaseInstance()
        } catch (error: Throwable) {
            Log.w(TAG, "Main screen release unavailable", error)
            false
        }
        Log.i(TAG, "Main screen released after ${hiddenFor}s hidden: $done")
        if (done) {
            released = true
            BackgroundMemory.uiReleased()
        } else if (attempts < MAX_ATTEMPTS) {
            main.postDelayed(release, RETRY_MS)
        }
    }

    @Suppress("DEPRECATION")
    private fun idOf(task: ActivityManager.RecentTaskInfo): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) task.taskId else task.id

    /** Returns why the activity has to stay, or null when it may be released. */
    private fun keepReason(activity: Activity): String? {
        if (activity.isChangingConfigurations) return "configuration change"
        // Without the foreground service the activity is what keeps Android from stopping the process,
        // for example while the display is locked over it.
        if (ForegroundWatch.lostWhileHidden()) return "music plays without the foreground service"
        // The web playback engine draws its page in a view of this activity and wakes it from
        // there, so the activity stays while that engine is available.
        if (FirefoxEngineRuntime.isInstalled() || SpotifyWebPlayer.geckoSession != null) {
            return "web playback engine"
        }
        heldFor()?.let { return "a screen whose state is not saved is open ($it)" }
        // A screen opened on top of this activity in its task, such as a file picker, a sign-in
        // page or another screen of the app, may deliver a result to it. When the task cannot be
        // read, the activity is kept.
        val manager = activity.getSystemService(ActivityManager::class.java) ?: return "task unknown"
        val top = try {
            manager.appTasks.map { it.taskInfo }.firstOrNull { idOf(it) == activity.taskId }?.topActivity
        } catch (error: Throwable) {
            null
        } ?: return "task unknown"
        if (top.packageName != activity.packageName || top.className != activity.javaClass.name) {
            return "another screen is open above it"
        }
        extraWindows(activity)?.let { return it }
        // A web page such as a sign-in page would start again from its first step.
        activity.window?.peekDecorView()?.let { decor -> if (webPage(decor)) return "a web page is open" }
        return null
    }

    /** True when [view]'s tree shows a web page outside the lyrics views, which keep their own state. */
    private fun webPage(view: View): Boolean {
        if (view.javaClass.name.startsWith("com.music.spotui.lyrics.")) return false
        if (view is WebView) return view.isShown
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) if (webPage(view.getChildAt(index))) return true
        }
        return false
    }

    /**
     * Returns a reason naming the open windows of [activity] other than its own window that can
     * take focus, such as dialogs and pop-up menus, or a reason saying the window list cannot be
     * read; returns null when there are no such windows. The list is the framework's record of the
     * process's windows, read the way window inspection libraries read it.
     */
    private fun extraWindows(activity: Activity): String? {
        val decor = activity.window?.peekDecorView()
        val views = try {
            val type = Class.forName("android.view.WindowManagerGlobal")
            val global = type.getMethod("getInstance").invoke(null)
            val field = type.getDeclaredField("mViews").apply { isAccessible = true }
            ArrayList(field.get(global) as? List<*> ?: return "window list unknown")
        } catch (error: Throwable) {
            Log.i(TAG, "Window list unavailable: ${error.javaClass.simpleName}")
            return "window list unknown"
        }
        // Windows that cannot take focus, such as the brief notice pill, hold no screen state.
        val names = views.filterIsInstance<View>()
            .filter { it !== decor && it.isAttachedToWindow && owner(it.context) === activity }
            .filter {
                val params = it.layoutParams as? WindowManager.LayoutParams
                params == null || params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
            }
            .map { it.javaClass.simpleName }
        return names.takeIf { it.isNotEmpty() }?.let { "a screen shown as a dialog is open (${it.joinToString()})" }
    }

    private fun owner(context: Context?): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }
}
