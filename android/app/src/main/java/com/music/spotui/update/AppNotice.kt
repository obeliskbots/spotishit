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

package com.music.spotui.update

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.music.spotui.play.SearchOverlay
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.TvMode
import com.music.spotui.ui.components.InWindowSheets
import com.music.spotui.ui.theme.Montserrat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

/** Kind of a brief app notice. The kind sets the colour and icon of the pill. */
enum class AppNoticeKind {
    /** A neutral message, for example "Copied to clipboard". */
    INFO,

    /** A completed action, for example "Added to queue". */
    SUCCESS,

    /** Something that needs attention but did not fail outright. */
    WARNING,

    /** An action that failed, for example "Couldn't save the playlist". */
    ERROR,

    /** Something was removed or deleted. */
    DELETED,

    /** A song or item was added to the listener's collection. */
    LIKED,

    /** A download started, finished or was queued. */
    DOWNLOAD,
}

/**
 * Brief messages shown in the floating notice pill, the same pill that reports offline and slow
 * connections. It replaces short toasts, snackbars and single-button dialogs.
 *
 * Any thread may call [show]. Messages are shown one at a time in the order they arrive; a newer
 * message shortens the one on screen to a minimum display time, and an identical message that is
 * already visible only restarts its timer. While a brief message is visible it takes the place of
 * the connection notice, which returns when the message ends.
 *
 * Where the pill is drawn depends on what is in front. When the main screen has window focus, the
 * pill in its Compose tree shows the message: the page's own, or that of the sheet covering the
 * page, which keeps it above the sheet's rows. When another window is in front (a dialog such as
 * Settings, or another activity of the app), the message is drawn in a small non-focusable window
 * placed above it, with the same look and animation. On a TV a message with a button takes the keys
 * of the remote until it is used or put away. Messages that arrive while no activity of the
 * app is in the foreground wait up to [PENDING_LIMIT_MS] for one to return and are dropped after
 * that.
 */
object AppNotice {
    /** About how many characters the pill holds in one line on a small phone. */
    private const val ONE_LINE = 33

    /** Default display time, comparable to a short toast. */
    const val SHORT_MS = 2_600L

    /** Display time for longer messages, comparable to a long toast. */
    const val LONG_MS = 4_000L

    private const val MIN_VISIBLE_MS = 1_300L
    private const val MIN_VISIBLE_ACTION_MS = 2_600L
    private const val MAX_WAITING = 4
    private const val GAP_MS = 230L
    private const val PENDING_LIMIT_MS = 15_000L

    /** One message as queued and shown. */
    internal class Item(
        val id: Long,
        val text: String,
        val kind: AppNoticeKind,
        val durationMs: Long,
        val actionLabel: String?,
        val action: Runnable?,
        val createdAt: Long,
    ) {
        var shownAt: Long = 0L
        var inHost: Boolean = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val ids = AtomicLong()
    private val waiting = ArrayDeque<Item>()
    private var current: Item? = null
    private var overlay: NoticeOverlay? = null
    private var resumed: WeakReference<Activity>? = null
    private var host: WeakReference<View>? = null
    @Volatile private var installed = false
    private val finish = Runnable { advance() }
    private val nextRunnable = Runnable { next() }

    private val _hosted = MutableStateFlow<Item?>(null)

    /** The message that the pill in the main screen should draw, or null. */
    internal val hosted: StateFlow<Item?> = _hosted.asStateFlow()

    /**
     * Shows [text] in the notice pill, in the chosen language. [kind] sets the colour and icon, [durationMs] how long it
     * stays. With [actionLabel] and [action] the pill carries a button; a tap on it runs [action]
     * on the main thread. Blank text is ignored.
     */
    @JvmStatic
    @JvmOverloads
    fun show(
        text: CharSequence?,
        kind: AppNoticeKind = AppNoticeKind.INFO,
        durationMs: Long = SHORT_MS,
        actionLabel: String? = null,
        action: Runnable? = null,
    ) {
        val value = text?.toString()?.trim().orEmpty()
        if (value.isEmpty()) return
        val item = Item(
            id = ids.incrementAndGet(),
            text = Lang.view(value),
            kind = kind,
            durationMs = durationMs.coerceIn(1_000L, 10_000L),
            actionLabel = actionLabel?.takeIf { it.isNotBlank() },
            action = action,
            createdAt = SystemClock.elapsedRealtime(),
        )
        main.post { enqueue(item) }
    }

    /**
     * Shows [text] like [show] and makes sure activity tracking is installed for the process of
     * [context]. Use this overload from code that has a context, such as Java settings pages.
     */
    @JvmStatic
    @JvmOverloads
    fun show(
        context: Context?,
        text: CharSequence?,
        kind: AppNoticeKind = AppNoticeKind.INFO,
        durationMs: Long = SHORT_MS,
    ) {
        if (context != null) ensureInstalled(context)
        show(text, kind, durationMs)
    }

    /** Shows a completed action. */
    @JvmStatic
    fun success(text: CharSequence?) = show(text, AppNoticeKind.SUCCESS)

    /** Shows a completed action with [named], which names a playlist or folder, or [plain] when that name is too long for one line. */
    fun successNamed(named: String, plain: String) = success(if (named.length <= ONE_LINE) named else plain)

    /** Shows a failed action, a little longer than other messages. */
    @JvmStatic
    fun error(text: CharSequence?) = show(text, AppNoticeKind.ERROR, LONG_MS)

    /** Shows a warning. */
    @JvmStatic
    fun warning(text: CharSequence?) = show(text, AppNoticeKind.WARNING, LONG_MS)

    /**
     * Returns a [Toast] whose [Toast.show] posts [text] to the notice pill instead of the system
     * toast window. Existing code that builds a toast and calls show() keeps working unchanged.
     */
    @JvmStatic
    fun toast(context: Context, text: CharSequence?, length: Int): Toast {
        ensureInstalled(context)
        return NoticeToast(context.applicationContext ?: context, text, length)
    }

    /** Installs activity tracking for the process. Safe to call more than once. */
    @JvmStatic
    fun install(application: Application) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
        }
        application.registerActivityLifecycleCallbacks(Tracker)
    }

    private fun ensureInstalled(context: Context) {
        if (!installed) {
            (context.applicationContext as? Application)?.let(::install)
        }
        val activity = context.findActivity() ?: return
        main.post {
            if (resumed?.get() == null && !activity.isFinishing && !activity.isDestroyed) {
                resumed = WeakReference(activity)
            }
        }
    }

    /**
     * Distance in pixels from the bottom of the screen to the top of the main screen's bottom
     * chrome (the Now Playing bar and the navigation bar), or 0 when the main screen shows no
     * chrome. Messages above a dialog that names no title ([useHeader]), and on a sheet that
     * reaches the top of the screen, sit at this height, so they appear where a page shows them:
     * just above the Now Playing bar.
     */
    @Volatile
    internal var hostInsetPx: Int = 0

    private var header: WeakReference<View>? = null

    /**
     * Names the [title] at the top of a full-screen window that has no bottom bars, such as
     * Settings. While that window is in front, messages are drawn over its title, because at the
     * main screen's height they would cover one of its rows. Main thread only.
     */
    @JvmStatic
    fun useHeader(title: View) {
        header = WeakReference(title)
    }

    /** The title messages are drawn over, or null when the window in front named none. */
    internal fun headerInFront(): View? = header?.get()?.takeIf { it.isShown && it.hasWindowFocus() && it.width > 0 }

    /** Registers the view that draws the main screen's pill. */
    internal fun attachHost(view: View) {
        main.post {
            host = WeakReference(view)
            InWindowSheets.addListener(sheetsChanged)
        }
    }

    /** Removes [view] as the pill host when it leaves the screen. */
    internal fun detachHost(view: View) {
        main.post {
            if (host?.get() === view) host = null
            val item = current
            if (item != null && item.inHost) {
                // The host left mid-message: the remaining time is not shown elsewhere.
                main.removeCallbacks(finish)
                advance()
            }
        }
    }

    /** Ends the message with [id] early, for example after a tap. */
    internal fun postToast(text: String, kind: AppNoticeKind, durationMs: Long, live: java.util.concurrent.atomic.AtomicBoolean): Long {
        val id = ids.incrementAndGet()
        if (text.isNotBlank()) {
            val item = Item(id = id, text = Lang.view(text.trim()), kind = kind, durationMs = durationMs,
                actionLabel = null, action = null, createdAt = SystemClock.elapsedRealtime())
            main.post { if (live.get()) enqueue(item) }
        }
        return id
    }

    internal fun dismiss(id: Long) {
        main.post {
            waiting.removeAll { it.id == id }
            if (current?.id == id) {
                main.removeCallbacks(finish)
                advance()
            }
        }
    }

    /** Runs the action of the message with [id] and ends the message. */
    internal fun runAction(id: Long) {
        main.post {
            val item = current?.takeIf { it.id == id } ?: return@post
            main.removeCallbacks(finish)
            advance()
            runCatching { item.action?.run() }
        }
    }

    private fun enqueue(item: Item) {
        val showing = current
        if (showing != null && showing.text == item.text && showing.kind == item.kind) {
            main.removeCallbacks(finish)
            main.postDelayed(finish, item.durationMs)
            return
        }
        if (waiting.any { it.text == item.text && it.kind == item.kind }) return
        waiting.addLast(item)
        while (waiting.size > MAX_WAITING) waiting.removeFirst()
        if (showing == null) {
            main.removeCallbacks(nextRunnable)
            next()
            return
        }
        // A newer message is waiting: the visible one stays for its minimum time only.
        val minimum = if (showing.action != null) MIN_VISIBLE_ACTION_MS else MIN_VISIBLE_MS
        val elapsed = SystemClock.elapsedRealtime() - showing.shownAt
        val remaining = (minimum - elapsed).coerceAtLeast(0L)
        val planned = showing.durationMs - elapsed
        if (remaining < planned) {
            main.removeCallbacks(finish)
            main.postDelayed(finish, remaining)
        }
    }

    private fun next() {
        if (current != null) return
        val now = SystemClock.elapsedRealtime()
        while (waiting.isNotEmpty() && now - waiting.first().createdAt > PENDING_LIMIT_MS) waiting.removeFirst()
        val item = waiting.firstOrNull() ?: run {
            _hosted.value = null
            return
        }
        val activity = resumed?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
            ?: return // Shown when an activity of the app comes to the foreground.
        waiting.removeFirst()
        item.shownAt = now
        current = item
        if (!draw(item, activity)) {
            current = null
            main.post(nextRunnable)
            return
        }
        main.postDelayed(finish, item.durationMs)
    }

    /** Draws [item] in the main screen, or in its own window above whatever covers that screen. */
    private fun draw(item: Item, activity: Activity): Boolean {
        item.inHost = hostShows(activity)
        if (item.inHost) {
            _hosted.value = item
            return true
        }
        _hosted.value = null
        val view = NoticeOverlay(activity, item)
        if (!view.show()) return false
        overlay = view
        return true
    }

    /**
     * Whether a pill in the main screen's window is in sight: the one of the front sheet, or the
     * page's own, which the Search overlay covers without taking window focus.
     */
    private fun hostShows(activity: Activity): Boolean {
        val view = host?.get() ?: return false
        return view.isAttachedToWindow && view.hasWindowFocus() && view.context.findActivity() === activity &&
            (InWindowSheets.isOpen || !SearchOverlay.isOpen())
    }

    /**
     * Moves the message on screen when a sheet above Search opens or closes under it, because the
     * sheet draws messages itself and Search does not. Its remaining time stays the same.
     */
    private val sheetsChanged = Runnable {
        val item = current ?: return@Runnable
        val activity = resumed?.get() ?: return@Runnable
        if (item.inHost == hostShows(activity)) return@Runnable
        overlay?.hide()
        overlay = null
        draw(item, activity)
    }

    private fun advance() {
        val item = current ?: return
        main.removeCallbacks(finish)
        main.removeCallbacks(nextRunnable)
        current = null
        if (item.inHost) {
            // Hand off directly to a visible successor. If the app is paused, keep the
            // queue intact but never leave the finished item in the replaying flow.
            next()
            if (_hosted.value === item) _hosted.value = null
        } else {
            overlay?.hide()
            overlay = null
            if (waiting.isNotEmpty()) main.postDelayed(nextRunnable, GAP_MS)
        }
    }

    private object Tracker : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            resumed = WeakReference(activity)
            if (current == null && waiting.isNotEmpty()) {
                main.removeCallbacks(nextRunnable)
                // Lets the window attach before a message window is added above it.
                main.postDelayed(nextRunnable, 350L)
            }
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumed?.get() === activity) resumed = null
            val shown = overlay
            if (shown != null && shown.activity === activity) {
                shown.removeNow()
                overlay = null
                val item = current
                if (item != null && !item.inHost) {
                    current = null
                    main.removeCallbacks(finish)
                    // A message whose activity closed right after posting it (for example a
                    // setup screen that finishes) is shown again on the next screen.
                    if (SystemClock.elapsedRealtime() - item.shownAt < item.durationMs / 2) {
                        waiting.addFirst(item)
                    }
                }
            }
        }

        // Android makes the phone's language the default for dates and numbers again when a window opens.
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Lang.keepLocale()
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (resumed?.get() === activity) resumed = null
        }
    }
}

/** The activity behind [this] context, or null. */
internal fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context != null) {
        if (context is Activity) return context
        context = (context as? ContextWrapper)?.baseContext
    }
    return null
}

/** Maps a notice kind to the pill tone that draws it. */
internal fun AppNoticeKind.tone(): NetworkNoticeTone = when (this) {
    AppNoticeKind.INFO -> NetworkNoticeTone.INFO
    AppNoticeKind.SUCCESS -> NetworkNoticeTone.SUCCESS
    AppNoticeKind.WARNING -> NetworkNoticeTone.WARNING
    AppNoticeKind.ERROR -> NetworkNoticeTone.ERROR
    AppNoticeKind.DELETED -> NetworkNoticeTone.PLAYLIST_DELETED
    AppNoticeKind.LIKED -> NetworkNoticeTone.LIKED
    AppNoticeKind.DOWNLOAD -> NetworkNoticeTone.DOWNLOAD
}

/** The pill content of a brief message. */
internal fun AppNotice.Item.toSpec(): NetworkNoticeSpec = NetworkNoticeSpec(
    title = text,
    tone = kind.tone(),
    noticeId = id,
    actionLabel = actionLabel,
)

/** A toast whose show() posts its text to [AppNotice]. */
private class NoticeToast(
    private val appContext: Context,
    private var text: CharSequence?,
    private var length: Int,
) : Toast(appContext) {

    private var pending: java.util.concurrent.atomic.AtomicBoolean? = null
    private var noticeId: Long? = null

    @Synchronized override fun show() {
        cancel()
        val live = java.util.concurrent.atomic.AtomicBoolean(true)
        pending = live
        val value = text?.toString().orEmpty()
        noticeId = AppNotice.postToast(value, classify(value),
            if (length == LENGTH_LONG) AppNotice.LONG_MS else AppNotice.SHORT_MS, live)
    }

    override fun setText(s: CharSequence?) {
        text = s
    }

    override fun setText(resId: Int) {
        text = runCatching { appContext.getString(resId) }.getOrNull() ?: text
    }

    override fun setDuration(duration: Int) {
        length = duration
    }

    override fun getDuration(): Int = length

    @Synchronized override fun cancel() {
        pending?.set(false)
        pending = null
        noticeId?.let { AppNotice.dismiss(it) }
        noticeId = null
    }

    private fun classify(value: String): AppNoticeKind {
        val lower = value.lowercase()
        return when {
            lower.startsWith("couldn't") || lower.startsWith("could not") || lower.startsWith("can't") ||
                lower.startsWith("cannot") || lower.contains(" failed") || lower.startsWith("failed") ||
                lower.startsWith("error") -> AppNoticeKind.ERROR
            lower.startsWith("removed") || lower.startsWith("deleted") -> AppNoticeKind.DELETED
            lower.startsWith("added to liked") || lower.startsWith("liked") -> AppNoticeKind.LIKED
            lower.startsWith("download") || lower.startsWith("saving") || lower.contains("downloading") ->
                AppNoticeKind.DOWNLOAD
            lower.startsWith("saved") || lower.startsWith("added") || lower.endsWith(" created") ||
                lower.startsWith("copied") || lower.startsWith("imported") -> AppNoticeKind.SUCCESS
            else -> AppNoticeKind.INFO
        }
    }
}

/**
 * A small window placed above whatever window of [activity] is in front, holding one message
 * pill. Touches outside the pill pass to the windows below. It takes the focus only when the pill
 * has a button that a remote has to reach.
 */
private class NoticeOverlay(val activity: Activity, private val item: AppNotice.Item) {
    private val owner = OverlayOwner()
    private val visible = MutableTransitionState(false)
    private var view: ComposeView? = null
    private var removed = false
    private val remote = item.actionLabel != null && TvMode.isTv(activity)

    fun show(): Boolean {
        val compose = ComposeView(activity)
        owner.start()
        compose.setViewTreeLifecycleOwner(owner)
        compose.setViewTreeSavedStateRegistryOwner(owner)
        compose.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        val header = AppNotice.headerInFront()
        val centre = header?.let { it.rootView.width / 2 - headerSpan(it).first }
        compose.setContent { OverlayPill(item, visible, centre, remote) { removeNow() } }
        val density = activity.resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                if (remote) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            // The pill sits where the main screen draws it: above the Now Playing bar, or above
            // the navigation bar when the main screen shows no bottom chrome. The window is laid
            // out over the whole screen so the offset is measured from the screen's bottom edge.
            val navigation = navigationInset(activity)
            val chrome = AppNotice.hostInsetPx
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = 0
                y = if (chrome > 0) chrome else navigation + (12 * density).toInt()
            } else {
                y = if (chrome > 0) (chrome - navigation).coerceAtLeast(0) else (12 * density).toInt()
            }
            header?.let { placeOver(it) }
            title = "Spotishit notice"
            windowAnimations = 0
        }
        return runCatching {
            activity.windowManager.addView(compose, params)
            view = compose
            visible.targetState = true
            true
        }.getOrElse {
            owner.stop()
            false
        }
    }

    /** The part of the window's width beside [title] that holds no Back button, from its left edge. */
    private fun headerSpan(title: View): IntRange {
        val left = IntArray(2).also(title::getLocationInWindow)[0]
        val mirrored = title.layoutDirection == View.LAYOUT_DIRECTION_RTL
        return if (mirrored) 0..left + title.width else left..title.rootView.width
    }

    /** Lays the window over [title], measured from the edges of the screen on every version. */
    private fun WindowManager.LayoutParams.placeOver(title: View) {
        val at = IntArray(2)
        title.rootView.getLocationOnScreen(at)
        val span = headerSpan(title)
        gravity = Gravity.TOP or Gravity.LEFT
        x = at[0] + span.first
        width = span.last - span.first
        title.getLocationOnScreen(at)
        y = at[1]
        height = title.height
        flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun navigationInset(activity: Activity): Int {
        val insets = activity.window?.decorView?.rootWindowInsets ?: return 0
        return if (Build.VERSION.SDK_INT >= 30) {
            insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsetBottom
        }
    }

    /** Plays the exit animation; the window is removed when it ends. */
    fun hide() {
        visible.targetState = false
    }

    fun removeNow() {
        if (removed) return
        removed = true
        val compose = view ?: return
        runCatching { activity.windowManager.removeViewImmediate(compose) }
        owner.stop()
        view = null
    }
}

/**
 * The pill of a message window. In a window laid over a page's title, [centre] is the middle of the
 * screen in that window: the pill sits there, or as near to it as its width allows. With a [remote]
 * its button has the focus, and every key that moves the focus puts the message away.
 */
@Composable
private fun OverlayPill(
    item: AppNotice.Item,
    visible: MutableTransitionState<Boolean>,
    centre: Int?,
    remote: Boolean,
    onGone: () -> Unit,
) {
    val spec = remember(item.id) { item.toSpec() }
    val from = if (centre == null) 1 else -1
    LaunchedEffect(visible.isIdle, visible.currentState, visible.targetState) {
        if (visible.isIdle && !visible.currentState && !visible.targetState) onGone()
    }
    MaterialTheme(typography = com.music.spotui.ui.theme.Typography) {
        ProvideTextStyle(LocalTextStyle.current.copy(fontFamily = Montserrat, letterSpacing = (-0.2).sp)) {
            AnimatedVisibility(
                visibleState = visible,
                enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { from * it / 2 },
                exit = fadeOut(tween(150)) + slideOutVertically(tween(170)) { from * it / 2 },
            ) {
                val button = remember { if (remote) FocusRequester() else null }
                if (button != null) LaunchedEffect(Unit) { button.requestFocus() }
                Box(
                    (if (centre == null) Modifier.padding(horizontal = 16.dp, vertical = 8.dp) else Modifier.aroundCentre(centre))
                        .then(if (remote) Modifier.remoteKeys(item) else Modifier),
                ) {
                    NoticePillBody(
                        state = spec,
                        pillColor = noticeColor(spec.tone),
                        onTap = { AppNotice.dismiss(item.id) },
                        onAction = { AppNotice.runAction(item.id) },
                        button = button,
                    )
                }
            }
        }
    }
}

/** A press of the remote that was meant for the page does not reach the button of a message that just came. */
private const val REMOTE_GUARD_MS = 600L

/** Puts [item] away with the arrows and Back of a remote. */
private fun Modifier.remoteKeys(item: AppNotice.Item): Modifier = onPreviewKeyEvent { event ->
    when (event.key) {
        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Back -> {
            if (event.type == KeyEventType.KeyDown) AppNotice.dismiss(item.id)
            true
        }
        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> SystemClock.elapsedRealtime() - item.shownAt < REMOTE_GUARD_MS
        else -> false
    }
}

/** Fills the window and places the content's middle at [centre], moved aside where it would not fit. */
private fun Modifier.aroundCentre(centre: Int): Modifier = layout { measurable, constraints ->
    val edge = 12.dp.roundToPx()
    val content = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = constraints.maxWidth - edge))
    layout(constraints.maxWidth, constraints.maxHeight) {
        val last = constraints.maxWidth - edge - content.width
        content.place((centre - content.width / 2).coerceIn(0, last), (constraints.maxHeight - content.height) / 2)
    }
}

/** Lifecycle and saved-state owner for a message window, which has no activity owner of its own. */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private var started = false

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    fun start() {
        if (started) return
        started = true
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun stop() {
        if (!started) return
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/** Returns the visible translation of a notice text. */
internal fun noticeText(spec: NetworkNoticeSpec): String =
    spec.titleArgument?.let { Lang.format(spec.title, it) } ?: Lang.t(spec.title)
