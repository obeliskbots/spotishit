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
import android.content.SharedPreferences
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.music.spotui.connect.ConnectCommand
import com.music.spotui.connect.ConnectDeviceName
import com.music.spotui.connect.ConnectManager
import com.music.spotui.connect.ConnectPlaybackState
import com.music.spotui.connect.ConnectResult
import com.music.spotui.connect.ConnectSnapshot
import com.music.spotui.connect.protocol.TrackUri
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.power.PowerMode
import com.music.spotui.threads.Workers
import java.util.ArrayDeque
import java.util.Locale

/**
 * "Count plays on Spotify": while Spotishit plays a Spotify track from any of its sources, the
 * Spotify Web Player in a hidden page ([PlayCountPage]) plays the same track at the same position,
 * at an inaudible volume and its lowest streaming quality. Spotify then records the listen as an
 * ordinary Web Player play on the user's account (history, recommendations, artist plays). Nothing
 * is reported besides the page's own playback.
 *
 * Spotify Connect stays consistent with Spotishit's own Connect device
 * ([com.music.spotui.connect.ConnectSessionCoordinator]):
 *
 * - The page's device counts as this phone's own, so the page becoming the active player is never
 *   taken for another device taking over, and it is not offered as an output in Spotishit.
 * - While the page holds the song ([holds]), Spotishit's own device stays registered but does not
 *   claim to be active, so the two devices never take the active slot from each other.
 * - Player commands that other Spotify apps send to the page are run on Spotishit's player through
 *   the same handler as commands sent to Spotishit's own device; the page's state is used only to
 *   see that a start landed, to keep the position in step and to stop the page when it plays on
 *   by itself.
 * - When the page cannot play a track, Spotishit's own device takes over again as before.
 *
 * [SongMirror] decides what the page does. This object is what it knows of the phone: the setting,
 * the account and the connection, the page itself, Spotishit's player and Spotify Connect.
 * Everything runs on the main thread except the start command, which is a network call.
 */
object PlayCountMirror {
    private const val TAG = "SpotishitPlayCount"
    private const val MAX_LOG = 80

    private val main = Handler(Looper.getMainLooper())
    private val worker = Workers.single("SpotishitPlayCount")
    private val logRing = ArrayDeque<String>()

    private var app: Context? = null

    /** The account whose session the Web Player no longer accepts, by its `sp_dc` value. */
    private var signedOutSpDc: String? = null

    /** The `sp_dc` value the page was last loaded with. */
    private var pageSpDc = ""

    private val mirror = SongMirror(Phone, SpotifyCatchup.borrower)

    /** The page's events go to the mirror; the phone notes an account whose session has ended. */
    private val pageEvents = object : PlayCountPage.Listener by mirror {
        override fun onPageGone(reason: String, signedOut: Boolean) {
            if (signedOut) signedOutSpDc = pageSpDc
            mirror.onPageGone(reason, signedOut)
        }
    }

    /** See [SongMirror.holds]. Read by Connect. */
    @JvmStatic
    val holds: Boolean get() = mirror.holds

    /** See [SongMirror.deviceIds]. Read by Connect. */
    @JvmStatic
    val deviceIds: Set<String> get() = mirror.deviceIds

    @JvmStatic
    fun init(context: Context) {
        if (app == null) app = context.applicationContext
        SpotifyCatchup.init(context)
    }

    /** The setting changed: start with the current song, or stop and close the page. */
    @JvmStatic
    fun settingChanged(context: Context) {
        init(context)
        main.post {
            if (PlayCountSettings.enabled(context) && !PowerMode.saving(context)) Phone.sampleLocal() else mirror.switchOff()
        }
    }

    /** "Leave out advertisements" changed: the open page follows it at once. */
    @JvmStatic
    fun adsSettingChanged(context: Context) {
        init(context)
        main.post { mirror.setLeaveOutAds(PlayCountSettings.leaveOutAds(context)) }
    }

    /** A line for the settings page: what the mirror does now. */
    @JvmStatic
    fun statusText(context: Context): String = when {
        !PlayCountSettings.enabled(context) -> "Off"
        signedOutSpDc != null && signedOutSpDc == SpotifySession.spDc(context) -> "The Spotify Web Player asked to sign in again"
        else -> mirror.songStatus()
            ?: mirror.notCounted?.let { "Not counting: $it" }
            ?: if (mirror.isPageReady) "Ready" else "Waiting for playback"
    }

    @JvmStatic
    fun logsSnapshot(): List<String> = synchronized(logRing) { logRing.toList() }

    /** Spotishit's player changed or ticked (main thread, about once a second while playing). */
    @JvmStatic
    fun onLocal(snapshot: ConnectSnapshot) {
        val context = app ?: return
        if (!PlayCountSettings.enabled(context)) {
            // Counting is off. The page was released and closed when the setting changed (see
            // settingChanged), so none of its checks run here: the WebView feature check loads the
            // WebView provider and the network checks call into the system. Spotify Catchup keeps
            // no listen while counting is off and is told only whether Spotishit plays.
            mirror.onLocalUncounted()
            SpotifyCatchup.onLocalUncounted(snapshot.state == ConnectPlaybackState.PLAYING)
            return
        }
        val trackId = snapshot.spotifyTrackId?.takeIf(TrackUri::isValidTrackId)
            ?: TrackUri.extractTrackId(snapshot.trackUri)
        val active = snapshot.state == ConnectPlaybackState.PLAYING || snapshot.state == ConnectPlaybackState.PAUSED
        val spDc = keptSpDc(context)
        // The page is a whole browser renderer that streams the song a second time, so it does
        // not run in the battery saving modes.
        val reason = if (!active) null else if (PowerMode.saving(context)) "battery saver is on" else PlayCountRules.skipReason(
            enabled = true,
            signedIn = spDc.isNotBlank() && spDc != signedOutSpDc,
            trackId = trackId,
            providerLabel = snapshot.providerLabel,
            speed = localSpeed(),
            online = online(context),
            dataSaver = dataSaver(context),
            supported = pageSupported,
        )
        mirror.onLocal(snapshot, trackId, reason)
    }

    /** Spotishit left the screen (see [SongMirror.appHidden]). Any thread. */
    @JvmStatic
    fun appHidden() {
        ConnectManager.onAppHidden()
        main.post(mirror::appHidden)
    }

    /** See [SongMirror.pausedUnloadDelay]. */
    internal fun pausedUnloadDelay(): Long = mirror.pausedUnloadDelay()

    /** The page for Spotify Catchup, which borrows it from the mirror. */
    internal val lender: SongMirror get() = mirror

    /**
     * The speed Spotishit's player plays at, read from the player itself. The speed kept for
     * Spotify Connect follows one watched player and can lag behind a speed set for the song.
     */
    internal fun localSpeed(): Float =
        runCatching { SongPlayer.getPlaybackSpeed() }.getOrNull()?.takeIf { it > 0f } ?: ConnectManager.playbackSpeed

    /** What the mirror asks of the phone, of Spotishit's player and of Spotify Connect. */
    private object Phone : MirrorHost {
        private val context: Context get() = checkNotNull(app)

        override fun elapsed(): Long = SystemClock.elapsedRealtime()
        override fun clock(): Long = System.currentTimeMillis()
        override fun postDelayed(task: Runnable, delayMs: Long) {
            main.postDelayed(task, delayMs)
        }
        override fun removeCallbacks(task: Runnable) = main.removeCallbacks(task)

        override fun openPage(held: MirrorPage?): MirrorPage {
            val page = held as PlayCountPage? ?: PlayCountPage(context, ConnectDeviceName.of(context), pageEvents)
            if (!page.loaded) {
                pageSpDc = keptSpDc(context)
                page.load(pageSpDc, SpotifySession.spKey(context), PlayCountSettings.leaveOutAds(context))
            }
            return page
        }

        override fun pageAllowed(): Boolean {
            val spDc = SpotifySession.spDc(context)
            return spDc.isNotBlank() && spDc != signedOutSpDc && PlayCountPage.supported()
        }

        override fun currentSnapshot(): ConnectSnapshot? = ConnectManager.currentSnapshot()
        override fun sampleLocal() {
            ConnectManager.currentSnapshot()?.let(::onLocal)
        }
        override fun localSpeed(): Float = PlayCountMirror.localSpeed()
        override fun localLoading(): Boolean = SongPlayer.isBufferingOrLoading()
        override fun resumeLocal() {
            main.post { SongPlayer.play() }
        }
        override fun inCall(): Boolean = context.getSystemService(AudioManager::class.java)?.mode != AudioManager.MODE_NORMAL
        override fun onScreen(): Boolean = SpicyPerformance.analyze()

        override fun start(
            device: String,
            trackId: String,
            positionMs: Long,
            list: MirrorList?,
            options: PageOptions?,
            done: (ConnectResult) -> Unit,
        ) = worker.execute {
            val result = ConnectManager.playOnMirrorDevice(device, trackId, positionMs, list, options)
            main.post { done(result) }
        }

        override fun follow(command: ConnectCommand) = ConnectManager.followMirror(command)
        override fun runCommand(dealerText: String, ignoreTrackId: String?) = ConnectManager.onMirrorCommand(dealerText, ignoreTrackId)
        override fun playsElsewhere(): Boolean = ConnectManager.playsElsewhere()
        override fun holdsChanged() = ConnectManager.onMirrorChanged()
        override fun log(line: String) = PlayCountMirror.log(line)
    }

    /**
     * Whether this WebView can host the page. The answer cannot change while the process runs (a
     * WebView update restarts the app), and [onLocal] needs it about once a second, so it is asked
     * once, when counting first needs it.
     */
    private val pageSupported: Boolean by lazy { PlayCountPage.supported() }

    /**
     * The stored `sp_dc` value as [onLocal] last read it (main thread). A change to the session
     * preferences clears it through [sessionListener], so the next tick reads the new value, and
     * closes a page of another session; the preferences keep listeners weakly, so the listener is
     * held here.
     */
    private var spDcKept: String? = null
    private var sessionListening = false
    private val sessionListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        spDcKept = null
        main.post { app?.let { if (keptSpDc(it) != pageSpDc) mirror.accountChanged() } }
    }

    private fun keptSpDc(context: Context): String {
        spDcKept?.let { return it }
        if (!sessionListening) {
            sessionListening = true
            // The file SpotifySession stores the session cookies in.
            context.getSharedPreferences("spotify_session", Context.MODE_PRIVATE)
                .registerOnSharedPreferenceChangeListener(sessionListener)
        }
        return SpotifySession.spDc(context).also { spDcKept = it }
    }

    /** When [systemOnline] last asked the system; see [NETWORK_RECHECK_MS]. */
    private var networkCheckedAt = -NETWORK_RECHECK_MS
    private var systemOnlineKept = true

    private fun online(context: Context): Boolean =
        !com.music.spotui.net.DataMode.offlineNow() && systemOnline(context)

    /**
     * Whether the active network offers internet access. [onLocal] runs every second during
     * playback, and each answer costs two calls into the system, so the answer is kept for
     * [NETWORK_RECHECK_MS]. A page that starts loading just after the connection dropped fails
     * and is unloaded as before; a song left uncounted meanwhile is sent later by Spotify Catchup.
     */
    internal fun systemOnline(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - networkCheckedAt < NETWORK_RECHECK_MS) return systemOnlineKept
        networkCheckedAt = now
        systemOnlineKept = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching true
            val caps = com.music.spotui.net.ActiveNetwork.capabilities(cm) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
        return systemOnlineKept
    }

    private fun dataSaver(context: Context): Boolean = runCatching {
        // Android's Data Saver, or Spotishit's Data saver on a metered connection. A song left
        // uncounted for this reason is sent later by Spotify Catchup, on Wi-Fi. The metered state
        // is kept between network changes, so on an unmetered network this asks the system nothing.
        if (!com.music.spotui.net.MeteredNetwork.isMetered(context)) return@runCatching false
        com.music.spotui.net.DataMode.mode() == com.music.spotui.net.DataMode.SAVER ||
            context.getSystemService(ConnectivityManager::class.java)?.restrictBackgroundStatus ==
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    }.getOrDefault(false)

    private fun log(line: String) {
        val formatted = String.format(Locale.US, "%tT %s", System.currentTimeMillis(), line)
        synchronized(logRing) {
            logRing.addLast(formatted)
            while (logRing.size > MAX_LOG) logRing.removeFirst()
        }
        runCatching { Log.i(TAG, line) }
    }

    /** How long [systemOnline] keeps its answer. */
    private const val NETWORK_RECHECK_MS = 15_000L
}
