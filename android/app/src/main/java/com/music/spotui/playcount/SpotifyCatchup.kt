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

package com.music.spotui.playcount

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.auto.CarDevice
import com.music.spotui.connect.ConnectManager
import com.music.spotui.connect.ConnectSnapshot
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.di.SongPlayer
import com.music.spotui.net.MeteredNetwork
import com.music.spotui.threads.Workers
import com.music.spotui.ui.SpotifyAgain
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.Locale

/**
 * Spotify Catchup: plays that "Count plays on Spotify" ([PlayCountMirror]) could not pass on,
 * because the phone was offline, the connection was too weak for the hidden page, Data Saver held
 * background data or the song played at a speed the page does not follow (outside 0.5x to 2x), are
 * kept and played on the same hidden page later, for exactly as long as they were heard, once the
 * phone is back online.
 *
 * Two parts work together:
 *
 * - [CatchupRecorder] follows every listen in Spotishit (the mirror reports each player tick) and
 *   keeps the ones Spotify did not receive.
 * - [CatchupSender] sends the waiting plays when nothing plays in Spotishit.
 *
 * This object connects them to the phone and to the screens.
 *
 * Duplicate plays are avoided by construction: a listen is queued at most once (its key is kept),
 * a play leaves the list as soon as it was sent, a replay that stopped after Spotify may have
 * recorded it counts as sent ([CatchupRules.afterStop]), and plays are only sent to the account
 * that heard them. Everything runs on the main thread except network calls and file writes.
 */
object SpotifyCatchup {
    private const val TAG = "SpotishitCatchup"
    private const val PREFS = "spotishit_catchup"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_MOBILE_DATA = "mobile_data"
    private const val MAX_LOG = 80
    private const val MAX_EVENTS = 30

    /** The preferences that name the Spotify user of each login the app has had. */
    private const val USERS = "spotishit_catchup_users"

    /** At night Catchup looks this often whether its plays were sent, and waits this long for one to begin. */
    private const val NIGHT_LOOK_MS = 10_000L
    private const val NIGHT_PATIENCE_MS = 3 * 60_000L

    /** Outcomes of finished plays, as stored in [CatchupStore.Done.outcome]. */
    const val SENT = "sent"
    const val PARTIAL = "partial"
    const val UNAVAILABLE = "unavailable"

    private val main = Handler(Looper.getMainLooper())
    private val worker = Workers.single("SpotishitCatchup")
    private val scope = MainScope()
    private val logRing = ArrayDeque<String>()

    private var app: Context? = null
    private var storeOrNull: CatchupStore? = null

    private val sender = CatchupSender(Phone) { PlayCountMirror.lender }
    private val recorder = CatchupRecorder(Phone, sender)

    /** Catchup's side of the mirror, which tells it each listen and lends it the page. */
    internal val borrower = object : PageBorrower {
        override fun onLocal(
            snapshot: ConnectSnapshot,
            trackId: String?,
            skipReason: String?,
            restarted: Boolean,
            pageCounting: Boolean,
            pageStarting: Boolean,
            pagePlay: Int,
            pageRefused: Boolean,
        ) {
            if (app != null) recorder.onLocal(snapshot, trackId, skipReason, restarted, pageCounting, pageStarting, pagePlay, pageRefused)
        }

        override fun isCounted(trackId: String): Boolean = recorder.isCounted(trackId)

        override fun onPageReadyChanged() = sender.onPageReadyChanged()
        override fun onPageState(state: PlayCountPage.PageState) = sender.onPageState(state)
        override fun onPageCommand(dealerText: String) = sender.onPageCommand(dealerText)
        override fun onPageRefused() = sender.onPageRefused()
        override fun onPageGone() = sender.onPageGone()
        override fun onSongPlayed() = sender.onSongPlayed()
    }

    /** See [CatchupRecorder.onLocalUncounted]. */
    internal fun onLocalUncounted(playing: Boolean) {
        if (app != null) recorder.onLocalUncounted(playing)
    }

    // ---- what the screens read ------------------------------------------------------------

    /** The play being sent now. */
    data class Running(
        val entryId: String,
        val title: String,
        val artist: String,
        val cover: String,
        val heardMs: Long,
        val targetMs: Long,
        val number: Int,
        val total: Int,
        /** Whether the page plays it already (false while it starts). */
        val playing: Boolean,
    )

    /** Something that happened: the short line [what], the song it is about or nothing, and when. */
    data class Event(val at: Long, val what: String, val song: String)

    /** Everything the Catchup page, the sidebar and Settings show. */
    data class Snapshot(
        /** This account's waiting plays, oldest first. */
        val pending: List<CatchupStore.Entry> = emptyList(),
        /** Waiting plays that another sign-in heard. */
        val otherAccount: Int = 0,
        /** Finished plays, newest first. */
        val recent: List<CatchupStore.Done> = emptyList(),
        val running: Running? = null,
        /** A short line on what Catchup does or waits for; empty when there is nothing to say. */
        val status: String = "",
        val sentCount: Int = 0,
        val sentMs: Long = 0L,
        val enabled: Boolean = true,
        val mobileData: Boolean = false,
        /** True while the song playing now is being kept for later. */
        val savingNow: Boolean = false,
        /** True while Spotishit plays a song. */
        val listening: Boolean = false,
        /** True while the listener paused Catchup. */
        val paused: Boolean = false,
        /**
         * True while a catch-up session holds Spotify's page: it opens, starts or plays a waiting
         * play. The mini player's place shows Catchup's bar then.
         */
        val active: Boolean = false,
        /** The step of a catch-up, from 1 (looking at the other devices) to 4 (playing the song), or 0. */
        val step: Int = 0,
        /** When Catchup begins again by itself after a pause or a failed try (wall time), or 0. */
        val nextTryAt: Long = 0L,
        /** What happened since the app started, newest first. */
        val events: List<Event> = emptyList(),
        /** The play number and the session's total while [active], also before [running] exists. */
        val sessionNumber: Int = 0,
        val sessionTotal: Int = 0,
    ) {
        val pendingMs: Long get() = pending.sumOf { it.listenedMs }
    }

    private val _state = MutableStateFlow(Snapshot())

    /** The current [Snapshot]; updated on the main thread. */
    @JvmStatic
    val state: StateFlow<Snapshot> get() = _state.asStateFlow()

    // ---- set-up and settings --------------------------------------------------------------

    /** Called once from [PlayCountMirror.init] in the main process. */
    @JvmStatic
    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        // Reading the saved state waits until the app has started; nothing needs it before.
        main.postDelayed({ recorder.startUp() }, 4_000L)
        com.music.spotui.update.NetworkNotice.addConnectivityListener { main.post { sender.onConnectivity() } }
        // A login that Spotify refuses stops the plays, and a new one lets them go on.
        scope.launch { SpotifyTokenProvider.sessionRefused.drop(1).collect { sender.refresh() } }
    }

    /**
     * Spotify says that the login [owner] (see [CatchupStore.Entry.owner]) belongs to the user
     * [userId]. Waiting plays of an earlier login of the same user are given to this one, so that
     * nobody has to do it after logging in again.
     */
    internal fun onUser(context: Context, owner: String, userId: String) {
        if (owner.isBlank() || userId.isBlank()) return
        val users = context.applicationContext.getSharedPreferences(USERS, Context.MODE_PRIVATE)
        if (users.getString(owner, null) != userId) users.edit().putString(owner, userId).apply()
        whenSetUp {
            if (Phone.owner() != owner) return@whenSetUp
            val given = CatchupRules.givenTo(store.state.pending, owner) { users.getString(it, null) == userId }
            if (given == store.state.pending) return@whenSetUp
            store.update { it.copy(pending = given) }
            log("plays of an earlier login of this user given to this login")
            sender.evaluateNow()
            publish()
        }
    }

    /** The saved plays, read when they are first needed. Only after [init]. */
    private val store: CatchupStore
        get() = storeOrNull ?: CatchupStore(checkNotNull(app)).also { storeOrNull = it }

    @JvmStatic
    fun enabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    /** Turns Catchup on or off. Off stops a replay and stops keeping new listens; waiting plays stay. */
    @JvmStatic
    fun setEnabled(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, value).apply()
        whenSetUp {
            if (!value) {
                recorder.forget()
                sender.switchOff()
            }
            sender.evaluateNow()
            publish()
        }
    }

    /** Off until the listener turns it on. Always on in a car, where waiting plays would seldom meet Wi-Fi. */
    @JvmStatic
    fun mobileData(context: Context): Boolean =
        CarDevice.isCar(context) ||
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MOBILE_DATA, false)

    /** Whether Catchup may send plays over mobile data, not only Wi-Fi. */
    @JvmStatic
    fun setMobileData(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_MOBILE_DATA, value).apply()
        whenSetUp {
            sender.evaluateNow()
            publish()
        }
    }

    /** One line for Settings rows and the sidebar. */
    @JvmStatic
    fun summary(): String {
        val s = _state.value
        return when {
            !s.enabled -> "Off"
            s.status == SpotifyAgain.SIGNED_OUT -> SpotifyAgain.SIGNED_OUT
            s.running != null -> "Sending ${s.running.number} of ${s.running.total}"
            s.pending.isNotEmpty() -> plays(s.pending.size) + " waiting"
            s.sentCount > 0 -> "All caught up"
            else -> "On"
        }
    }

    @JvmStatic
    fun logsSnapshot(): List<String> = synchronized(logRing) { logRing.toList() }

    // ---- actions from the screens ---------------------------------------------------------

    /** Starts sending now, also on mobile data and in battery saver. Conditions that protect playback still apply. */
    @JvmStatic
    fun catchUpNow() = whenSetUp { sender.catchUpNow() }

    /**
     * Sends the waiting plays while nobody uses the app and returns whether none is left. It gives up
     * when nothing could be sent for a while, for example because Spotify plays on another device. On
     * a phone that can send none at all there is nothing to wait for.
     */
    internal suspend fun sendAll(context: Context): Boolean {
        val app = context.applicationContext
        if (!enabled(app) || withContext(Dispatchers.IO) { (storeOrNull ?: CatchupStore(app)).state.pending.isEmpty() }) return true
        if (!withContext(Dispatchers.Main) { PlayCountPage.supported() }) return true
        // A process that the system started for this has not prepared the page's connection yet.
        withContext(Dispatchers.Main) { ConnectManager.init(app) }
        refresh()
        var activeAt = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - activeAt < NIGHT_PATIENCE_MS) {
            delay(NIGHT_LOOK_MS)
            val now = _state.value
            if (!now.enabled || now.pending.isEmpty()) return true
            if (now.active) activeAt = SystemClock.elapsedRealtime()
        }
        return false
    }

    /** Pauses Catchup until [catchUpNow] or for a few hours. */
    @JvmStatic
    fun pause() = whenSetUp { sender.pause() }

    /** Removes the waiting play [id]; it will not be sent. A play that is being sent stays. */
    @JvmStatic
    fun remove(id: String) {
        whenSetUp {
            if (sender.replay?.entryId == id) return@whenSetUp
            store.update { it.copy(pending = it.pending.filterNot { entry -> entry.id == id }) }
            publish()
        }
    }

    /** Removes every waiting play of this account except one being sent. */
    @JvmStatic
    fun removeAll() {
        whenSetUp {
            val owner = Phone.owner()
            val keep = sender.replay?.entryId
            store.update { st -> st.copy(pending = st.pending.filter { it.owner != owner || it.id == keep }) }
            publish()
        }
    }

    /**
     * Gives the waiting plays of an earlier sign-in to the account signed in now, for a listener who
     * signed in again to the same account. They are then sent like the others.
     */
    @JvmStatic
    fun adoptOtherSignIn() {
        whenSetUp {
            val owner = Phone.owner()
            if (owner.isEmpty()) return@whenSetUp
            store.update { st -> st.copy(pending = st.pending.map { if (it.owner == owner) it else it.copy(owner = owner) }) }
            log("plays of an earlier sign-in given to this account")
            sender.evaluateNow()
            publish()
        }
    }

    /** Asks Catchup to look at its conditions now, for example when its page opens. */
    @JvmStatic
    fun refresh() = whenSetUp { sender.refresh() }

    /** Runs [action] on the main thread, unless Catchup is not set up in this process. */
    private fun whenSetUp(action: () -> Unit) {
        main.post { if (app != null) action() }
    }

    // ---- the notification while plays are sent ---------------------------------------------

    private var serviceOn = false

    private var lastServiceAt = 0L

    /** The notification's lines: the song being sent with its progress, or the opening step. */
    private fun notificationLine(): CatchupService.Companion.Line {
        lastServiceAt = SystemClock.elapsedRealtime()
        val r = sender.replay
        val entry = r?.let { rr -> storeOrNull?.state?.pending?.firstOrNull { it.id == rr.entryId } }
        if (r == null || entry == null) {
            return CatchupService.Companion.Line("Spotify Catchup", "Opening Spotify to send plays it missed", -1)
        }
        val count = if (r.total > 1) " · ${r.number} of ${r.total}" else ""
        val progress = ((r.heardMs * 100L) / r.targetMs.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
        val who = entry.artist.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
        return CatchupService.Companion.Line(entry.title.ifBlank { "Spotify Catchup" }, "${who}Catching up on Spotify$count", progress)
    }

    // ---- helpers ------------------------------------------------------------------------------

    private var lastPublishAt = 0L

    private fun publish() {
        val context = app ?: return
        val s = storeOrNull
        lastPublishAt = SystemClock.elapsedRealtime()
        noteEvent()
        if (s == null) {
            _state.value = Snapshot(enabled = enabled(context), mobileData = mobileData(context), status = sender.status)
            return
        }
        val owner = Phone.owner()
        val all = s.state.pending
        val mine = shownOf(all, owner)
        val running = sender.replay?.let { rr ->
            mine.firstOrNull { it.id == rr.entryId }?.let {
                Running(it.id, it.title, it.artist, it.cover, rr.heardMs, rr.targetMs, rr.number, rr.total.coerceAtLeast(rr.number), rr.landed)
            }
        }
        _state.value = Snapshot(
            pending = mine,
            otherAccount = all.size - mine.size,
            recent = s.state.recent.asReversed(),
            running = running,
            status = sender.status,
            sentCount = s.state.sentCount,
            sentMs = s.state.sentMs,
            enabled = enabled(context),
            mobileData = mobileData(context),
            savingNow = recorder.savingNow,
            listening = sender.localPlaying,
            paused = sender.paused,
            active = sender.active,
            step = sender.step,
            nextTryAt = sender.nextTryAt,
            events = events,
            sessionNumber = sender.sessionNumber,
            sessionTotal = sender.sessionTotal,
        )
    }

    private var events: List<Event> = emptyList()

    /** Adds what the sender says now to [events], once for each change. */
    private fun noteEvent() {
        val what = sender.status
        if (what.isEmpty() || what == CatchupRules.GETTING_READY) return
        val song = sender.replay?.let { r -> storeOrNull?.state?.pending?.firstOrNull { it.id == r.entryId }?.title }.orEmpty()
        val last = events.firstOrNull()
        if (last?.what == what && last.song == song) return
        events = (listOf(Event(System.currentTimeMillis(), what, song)) + events).take(MAX_EVENTS)
    }

    private var shownFrom: List<CatchupStore.Entry>? = null
    private var shownOwner = ""
    private var shown: List<CatchupStore.Entry> = emptyList()

    /**
     * The plays of [owner] in [all], oldest first. [publish] asks every two seconds while music
     * plays, and the list of the store is a new one after every change, so the last answer is kept
     * until then.
     */
    private fun shownOf(all: List<CatchupStore.Entry>, owner: String): List<CatchupStore.Entry> {
        if (all !== shownFrom || owner != shownOwner) {
            shown = all.filter { it.owner == owner }.sortedBy { it.startedAt }
            shownFrom = all
            shownOwner = owner
        }
        return shown
    }

    /** What the recorder and the sender ask of the phone. */
    private object Phone : CatchupHost {
        private val context: Context get() = checkNotNull(app)
        override val store: CatchupStore get() = SpotifyCatchup.store

        override fun elapsed(): Long = SystemClock.elapsedRealtime()
        override fun clock(): Long = System.currentTimeMillis()
        override fun postDelayed(task: Runnable, delayMs: Long) {
            main.postDelayed(task, delayMs)
        }
        override fun removeCallbacks(task: Runnable) = main.removeCallbacks(task)
        override fun enabled(): Boolean = enabled(context)

        private var ownerSpDc: String? = null
        private var ownerHash = ""

        /** The hash of the account's session that the app's caches also use. */
        override fun owner(): String {
            val spDc = SpotifySession.spDc(context)
            if (spDc == ownerSpDc) return ownerHash
            ownerSpDc = spDc
            ownerHash = runCatching { com.music.spotui.data.api.HomeCache.accountOwner(context) }.getOrDefault("")
            return ownerHash
        }

        override fun localSpeed(): Float = PlayCountMirror.localSpeed()

        override fun songDetails(trackId: String): Triple<String, String, String>? {
            val state = SongPlayer.currentState() ?: return null
            val song = state.queue.value.getOrNull(state.songIndex.value) ?: return null
            if (song.spotifyTrackId != trackId && !song.url.contains(trackId)) return null
            return Triple(state.title.value, state.singer.value, state.coverUri.value)
        }

        override fun albumOf(trackId: String, done: (String?) -> Unit) = worker.execute {
            val id = runCatching { com.music.spotui.stream.CatalogReads.track(trackId)?.album?.id }.getOrNull()
            main.post { done(id?.takeIf { it.isNotBlank() }?.let { "spotify:album:$it" }) }
        }

        override fun online(): Boolean = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
            val caps = com.music.spotui.net.ActiveNetwork.capabilities(cm) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)

        override fun conditions(
            manual: Boolean,
            otherDevicePlaying: Boolean,
            listening: Boolean,
            backedOff: Boolean,
            oldestAt: Long,
        ): CatchupRules.Conditions {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = runCatching { cm?.let(com.music.spotui.net.ActiveNetwork::capabilities) }.getOrNull()
            val online = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && !com.music.spotui.net.DataMode.offlineNow()
            val metered = runCatching { cm?.isActiveNetworkMetered }.getOrNull() ?: true || MeteredNetwork.isBuiltIn(context)
            // Android's Data Saver, or Spotishit's Data saver: on mobile data the page waits for Wi-Fi.
            val dataSaver = metered && (runCatching { cm?.restrictBackgroundStatus }.getOrNull() ==
                ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED ||
                com.music.spotui.net.DataMode.mode() == com.music.spotui.net.DataMode.SAVER)
            val battery = context.getSystemService(BatteryManager::class.java)
            val level = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull() ?: 100
            val charging = runCatching { battery?.isCharging }.getOrNull() ?: false
            return CatchupRules.Conditions(
                enabled = enabled(),
                countingOn = PlayCountSettings.enabled(context),
                signedIn = SpotifySession.spDc(context).isNotBlank() && owner().isNotEmpty(),
                loginRefused = SpotifyTokenProvider.sessionRefused.value,
                online = online,
                steady = !runCatching { com.music.spotui.update.NetworkNotice.isPoorOrOffline(context) }.getOrDefault(false),
                metered = metered,
                mobileAllowed = mobileData(context),
                dataSaver = dataSaver,
                beforeBedtime = com.music.spotui.bedtime.Bedtime.holdsPlaysBack(context, oldestAt),
                batterySaver = com.music.spotui.power.PowerMode.saving(context),
                batteryLow = level in 0..14 && !charging,
                listening = listening,
                otherDevicePlaying = otherDevicePlaying,
                backedOff = backedOff,
                manual = manual,
                pageSupported = PlayCountPage::supported,
            )
        }

        override fun otherDevicePlaying(done: (Boolean?) -> Unit) = worker.execute {
            val playing = runCatching { ConnectManager.otherDevicePlaying() }.getOrNull()
            main.post { done(playing) }
        }

        override fun isOwnDevice(deviceId: String): Boolean = ConnectManager.isOwnDevice(deviceId)

        override fun showService(on: Boolean) {
            if (on == serviceOn) return
            serviceOn = on
            if (on) CatchupService.start(context, notificationLine()) else CatchupService.stop(context)
        }

        override fun updateService(gapMs: Long) {
            if (serviceOn && elapsed() - lastServiceAt >= gapMs) CatchupService.update(context, notificationLine())
        }

        override fun publish(gapMs: Long) {
            if (elapsed() - lastPublishAt >= gapMs) SpotifyCatchup.publish()
        }

        override fun noticeSaved() = AppNotice.show(
            "✨ Play saved for Spotify", AppNoticeKind.INFO, 7_000L, "How", Runnable { open() },
        )

        override fun log(line: String) = SpotifyCatchup.log(line)
    }

    /** Opens the Spotify Catchup page; while the app's navigation is still starting it tries again for a few seconds. */
    @JvmStatic
    fun open() = open(0)

    private fun open(tries: Int) {
        val nav = com.music.spotui.ui.AppWindow.nav()
        if (nav == null) {
            if (tries < 10) main.postDelayed({ open(tries + 1) }, 400L)
            return
        }
        runCatching { nav.navigate(CATCHUP_ROUTE) { launchSingleTop = true } }
    }

    /** The navigation route of the Catchup page. */
    const val CATCHUP_ROUTE = "catchup"

    /** "1 play" or "N plays". */
    @JvmStatic
    fun plays(count: Int): String = CatchupRules.plays(count)

    private fun log(line: String) {
        val formatted = String.format(Locale.US, "%tT %s", System.currentTimeMillis(), line)
        synchronized(logRing) {
            logRing.addLast(formatted)
            while (logRing.size > MAX_LOG) logRing.removeFirst()
        }
        runCatching { Log.i(TAG, line) }
    }
}
