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

import com.music.spotui.connect.ConnectCommand
import com.music.spotui.connect.ConnectPlaybackState
import com.music.spotui.connect.ConnectResult
import com.music.spotui.connect.ConnectSnapshot
import com.music.spotui.connect.protocol.TrackUri
import kotlin.random.Random

/**
 * A phone with Spotishit, its count page and Spotify Catchup, and Spotify on the other side, all in
 * virtual time. [SongMirror], [CatchupRecorder] and [CatchupSender] are the app's own; the rest
 * stands in for Android, for Spotify Connect and for the listener.
 */
internal class SimPhone(val seed: Long, weather: SimWeather, private val traced: Boolean = false) {
    val time = SimTime()
    val random = Random(seed)
    val trace = ArrayList<String>()

    /** Differences found while the session runs, by kind. */
    val faults = ArrayList<Pair<String, String>>()

    private val kinds = Random(seed xor 77L)
    val catalogue: List<SimSong> = List(120) { row ->
        val pageMs = kinds.between(if (kinds.chance(0.1)) 20_000 else 110_000, 290_000)
        val apart = if (kinds.chance(0.75)) kinds.between(-300, 300) else kinds.between(-6_000, 9_000)
        val kind = if (row < 100) SimSong.Kind.TRACK else if (row < 112) SimSong.Kind.FILE else SimSong.Kind.EPISODE
        SimSong(List(22) { LETTERS[kinds.nextInt(LETTERS.length)] }.joinToString(""), pageMs, pageMs + apart, kind)
    }
    val tracks = catalogue.filter { it.counts }
    private val titles = catalogue.associateBy { it.uri }
    fun songOf(uri: String?): SimSong? = titles[uri]

    val spotify = SimSpotify(time, random, weather, tracks.takeLast(20), catalogue.associate { it.uri to it.pageMs }, ::note)
    val player = SimPlayer(time, random, catalogue, ::playerChanged, ::note)

    // ---- the phone's settings ---------------------------------------------------------------

    var counting = true
    var catchup = true
    var batterySaver = false
    var dataSaver = false
    var onScreen = true

    /** Samples only every five seconds although the page plays, as when the phone sleeps. */
    var sleepy = false

    /** What the phone says about its connection: true for up to 15 seconds after it was lost, and in a tunnel for all of it. */
    var seesConnection = true
    private var alive = true

    /** The files of Spotify Catchup, which outlive the process. A process that ends loses the last moment's writes. */
    private val disk = object : CatchupStore.Disk {
        val files = HashMap<String, String>()
        override fun read(name: String): String? = files[name]
        override fun write(name: String, text: String?) {
            val writing = process
            time.after(30L) {
                if (writing != process) return@after
                if (text == null) files.remove(name) else files[name] = text
            }
        }
        override fun flush(timeoutMs: Long) = Unit
    }
    private var process = 0

    fun note(line: String) {
        if (traced) trace += "%8.1f %s".format((time.now - 1_000_000L) / 1000f, line)
    }

    fun fault(kind: String, what: String) {
        note("######## $kind: $what")
        faults += kind to "%.1f s %s".format((time.now - 1_000_000L) / 1000f, what)
    }

    // ---- the app ----------------------------------------------------------------------------

    /** One process of the app. Its later work is dropped when it ends. */
    private inner class App : MirrorHost, CatchupHost {
        val mine = process
        override val store = CatchupStore(disk)
        val sender: CatchupSender = CatchupSender(this) { mirror }
        val recorder = CatchupRecorder(this, sender)
        val mirror: SongMirror = SongMirror(this, object : PageBorrower {
            override fun onLocal(
                snapshot: ConnectSnapshot, trackId: String?, skipReason: String?, restarted: Boolean, pageCounting: Boolean, pageStarting: Boolean, pagePlay: Int,
                pageRefused: Boolean,
            ) = recorder.onLocal(snapshot, trackId, skipReason, restarted, pageCounting, pageStarting, pagePlay, pageRefused)
            override fun isCounted(trackId: String): Boolean = recorder.isCounted(trackId)
            override fun onPageReadyChanged() = sender.onPageReadyChanged()
            override fun onPageState(state: PlayCountPage.PageState) = sender.onPageState(state)
            override fun onPageCommand(dealerText: String) = sender.onPageCommand(dealerText)
            override fun onPageRefused() = sender.onPageRefused()
            override fun onPageGone() = sender.onPageGone()
        })

        private val tasks = HashMap<Runnable, MutableList<Runnable>>()
        override fun elapsed(): Long = time.elapsed()
        override fun clock(): Long = time.clock()
        override fun postDelayed(task: Runnable, delayMs: Long) {
            lateinit var guarded: Runnable
            guarded = Runnable {
                tasks[task]?.let { if (it.remove(guarded) && it.isEmpty()) tasks.remove(task) }
                if (mine == process) task.run()
            }
            tasks.getOrPut(task) { ArrayList(1) } += guarded
            time.postDelayed(guarded, delayMs)
        }
        override fun removeCallbacks(task: Runnable) {
            tasks.remove(task)?.forEach(time::removeCallbacks)
        }

        override fun openPage(held: MirrorPage?): MirrorPage {
            if (!spotify.page.loaded) spotify.load()
            return spotify.page
        }
        override fun pageAllowed(): Boolean = true
        override fun currentSnapshot(): ConnectSnapshot = player.snapshot()
        override fun sampleLocal() = sample()
        override fun localSpeed(): Float = player.speed
        override fun localLoading(): Boolean = player.loading
        override fun resumeLocal() = fault("UNASKED", "resumed after a loss of audio focus")
        override fun inCall(): Boolean = false
        override fun onScreen(): Boolean = this@SimPhone.onScreen
        override fun start(device: String, trackId: String, positionMs: Long, list: MirrorList?, options: PageOptions?, done: (ConnectResult) -> Unit) =
            spotify.start(device, trackId, positionMs, list, options) { result -> if (mine == process) done(result) }
        override fun follow(command: ConnectCommand) = this@SimPhone.follow(command)
        override fun runCommand(dealerText: String, ignoreTrackId: String?) = Unit
        override fun playsElsewhere(): Boolean = elsewhere
        override fun holdsChanged() = claimSoon()

        override fun enabled(): Boolean = catchup
        override fun owner(): String = "owner"
        override fun songDetails(trackId: String): Triple<String, String, String>? = null
        override fun online(): Boolean = seesConnection
        override fun conditions(manual: Boolean, otherDevicePlaying: Boolean, listening: Boolean, backedOff: Boolean, oldestAt: Long) =
            CatchupRules.Conditions(
                enabled = catchup, countingOn = counting, signedIn = true, online = seesConnection, steady = seesConnection,
                metered = false, mobileAllowed = false, dataSaver = false, beforeBedtime = false, batterySaver = batterySaver,
                batteryLow = false, listening = listening, otherDevicePlaying = otherDevicePlaying, backedOff = backedOff,
                manual = manual, pageSupported = { true },
            )
        override fun otherDevicePlaying(done: (Boolean?) -> Unit) {
            val answer = if (!spotify.online || random.chance(0.02)) null else spotify.active == SimSpotify.Device.OTHER && !spotify.shown().paused
            time.after(random.between(80, 900)) { if (mine == process) done(answer) }
        }
        override fun isOwnDevice(deviceId: String): Boolean = false
        override fun showService(on: Boolean) = Unit
        override fun updateService(gapMs: Long) = Unit
        override fun publish(gapMs: Long) {
            val pending = store.state.pending
            if (pending.size > (keptBefore?.size ?: 0)) pending.forEach { if (kept.add(it.id)) queued += it }
            keptBefore = pending
        }
        override fun noticeSaved() = Unit
        override fun log(line: String) = note("  · $line")
    }

    /** Every play Spotify Catchup ever kept, also after it was sent. */
    val queued = ArrayList<CatchupStore.Entry>()
    private val kept = HashSet<String>()
    private var keptBefore: List<CatchupStore.Entry>? = null

    private var app = App()
    val mirror: SongMirror get() = app.mirror
    val sender: CatchupSender get() = app.sender
    val store: CatchupStore get() = app.store

    init {
        connect()
        spotify.phoneShows = { SimSpotify.Shown(player.song?.uri, !player.playing, player.position()) }
        spotify.sending = { app.sender.replay?.entryId }
        spotify.onOtherApp = ::pressed
        spotify.onActive = ::deviceChanged
        time.after(4_000L) { app.recorder.startUp() }
    }

    private fun connect() {
        spotify.listener = app.mirror
    }

    /** The system ends the process; it starts again when the listener opens the app. */
    fun killProcess() {
        note("PROCESS ENDS")
        alive = false
        process++
        spotify.page.destroy()
        player.stopped()
        expected = null
    }

    fun startProcess() {
        if (alive) return
        note("PROCESS STARTS")
        alive = true
        player.running = true
        app = App()
        connect()
        time.after(4_000L) { app.recorder.startUp() }
    }

    /** Everything works again and nothing plays for hours, so that Spotify Catchup can send what waits. */
    fun night() {
        time.pass(12_000_000L)
        startProcess()
        counting = true
        batterySaver = false
        dataSaver = false
        setOnline(true)
        player.pause()
        note("NIGHT")
        repeat(40) {
            time.pass(20 * 60_000L)
            if (store.state.pending.isEmpty()) return
        }
    }

    // ---- ticks ------------------------------------------------------------------------------

    private var changedAt = 0L
    private var ticking = false

    private fun playerChanged() {
        changedAt = time.now
        val mine = process
        time.after(random.between(2, 40)) { if (alive && mine == process) sample() }
        tickSoon()
    }

    private fun tickSoon() {
        if (ticking) return
        ticking = true
        val nearEnd = player.song?.let { it.pageMs - player.position() < 15_000L } == true
        val fast = !sleepy && (time.now - changedAt < 15_000L || app.mirror.holds || nearEnd || player.speed != 1f)
        time.after(if (fast) 1_000L else 5_000L) {
            ticking = false
            if (alive && (player.playing || time.now - changedAt < 15_000L)) {
                sample()
                tickSoon()
            }
        }
    }

    /** Tells the app about the player, as `PlayCountMirror.onLocal` does. */
    fun sample() {
        if (!alive) return
        val snapshot = player.snapshot()
        val play = player.ledger.current
        if (!counting) {
            play?.eligible = false
            app.mirror.onLocalUncounted()
            app.recorder.onLocalUncounted(snapshot.state == ConnectPlaybackState.PLAYING)
            return
        }
        if (batterySaver || player.song?.counts != true) play?.eligible = false
        val trackId = snapshot.spotifyTrackId?.takeIf { player.song?.counts == true }
        val reason = when {
            snapshot.state == ConnectPlaybackState.IDLE -> null
            batterySaver -> "battery saver is on"
            else -> PlayCountRules.skipReason(true, true, trackId, "Test", player.speed, seesConnection, dataSaver, true)
        }
        app.mirror.onLocal(snapshot, trackId, reason)
        // The phone's own device shows the song while the page does not hold it.
        if (!app.mirror.holds && player.playing && spotify.active != SimSpotify.Device.PHONE) claimSoon()
        checkOtherApps()
        checkRequest()
    }

    // ---- Spotify Connect --------------------------------------------------------------------

    private var elsewhere = false
    private var claiming = false

    private fun claimSoon() {
        if (claiming) return
        claiming = true
        time.after(random.between(300, 1_500)) {
            claiming = false
            if (alive && !app.mirror.holds && player.playing && spotify.active != SimSpotify.Device.PHONE) spotify.claimedByPhone()
        }
    }

    /** Another device took over or gave the song back; the account tells the phone a moment later. */
    private fun deviceChanged() {
        val other = spotify.active == SimSpotify.Device.OTHER
        time.after(random.between(150, 1_200)) {
            elsewhere = spotify.active == SimSpotify.Device.OTHER
            if (other && elsewhere) {
                time.after(random.between(500, 2_500)) {
                    if (spotify.active == SimSpotify.Device.OTHER && player.playing && alive) {
                        note("Spotishit yields to the other device")
                        player.pause()
                    }
                }
            }
        }
    }

    fun setOnline(on: Boolean, seen: Boolean = true) {
        spotify.setOnline(on)
        time.after(if (on) random.between(50, 2_000) else random.between(0, 15_000)) {
            if (spotify.online != on || (!seen && !on)) return@after
            if (seesConnection == on) return@after
            seesConnection = on
            if (alive) app.sender.onConnectivity()
        }
    }

    // ---- what is checked while the session runs -----------------------------------------------

    private class Expected(val button: String, val since: Long, val met: () -> Boolean)

    private var expected: Expected? = null
    private var askedAt = -100_000L

    /** The listener used Spotishit itself: a request of the other app that is still open is not judged. */
    fun usedHere() {
        expected = null
    }

    private fun pressed(button: String) {
        askedAt = time.now
        val before = player.song
        val row = player.index
        val shuffled = player.shuffle
        val mode = player.repeat
        val wasPlaying = player.playing || player.loading
        val at = player.position()
        val pressedAt = time.now
        expected = when (button) {
            "pause" -> Expected(button, time.now) { !player.playing && !player.loading }
            "resume" -> Expected(button, time.now) { player.playing || player.loading }
            "next" -> if (player.next == null) null else Expected(button, time.now) { player.index != row || player.song !== before }
            "previous", "restart" -> if (at < 6_000L) null else Expected(button, time.now) { player.song !== before || player.position() <= time.now - pressedAt + 1_500L }
            "shuffle" -> Expected(button, time.now) { player.shuffle != shuffled }
            "repeat" -> Expected(button, time.now) { player.repeat != mode }
            else -> null
        }.takeIf { wasPlaying || button == "resume" }
    }

    /** The other app picked [song]: Spotishit plays it within a few seconds. */
    fun expectSong(song: SimSong) {
        expected = Expected("pick", time.now) { player.song === song }
    }

    private fun checkRequest() {
        val open = expected ?: return
        if (open.met()) {
            expected = null
        } else if (time.now - open.since > 6_000L) {
            expected = null
            if (spotify.online) fault("BUTTON", "${open.button} in the other app did nothing in Spotishit")
        }
    }

    private fun follow(command: ConnectCommand) {
        val mine = process
        if (time.now - askedAt > 10_000L) fault("UNASKED", "command ${command.commandType} for ${TrackUri.extractTrackId(command.trackUri)?.take(4)} to ${command.positionMs}")
        time.after(random.between(3, 40)) { if (alive && mine == process) player.follow(command) }
    }

    private var wrongSince = 0L
    private var wrongTold = false

    /** Compares what other Spotify apps show with what Spotishit plays; a difference counts once it lasted. */
    private fun checkOtherApps() {
        val wrong = when {
            !player.playing || !spotify.online || !seesConnection || player.song?.counts != true || spotify.onAd -> null
            !app.mirror.holds -> null
            spotify.active == SimSpotify.Device.OTHER -> null
            spotify.active == SimSpotify.Device.NONE -> "no device plays"
            spotify.uri != player.song?.uri -> "the song ${spotify.uri?.takeLast(22)?.take(4)}"
            spotify.paused -> "a pause".takeIf { player.position() < (player.song!!.pageMs - 3_000L) }
            kotlin.math.abs(spotify.position() - player.position()) > 6_000L -> "another place (${spotify.position() - player.position()} ms)"
            spotify.shuffle != player.shuffle || spotify.repeat != PageOptions.of(false, player.repeat).repeat -> "other shuffle or repeat"
            else -> null
        }
        if (wrong == null) {
            wrongSince = 0L
            wrongTold = false
            return
        }
        if (wrongSince == 0L) wrongSince = time.now
        if (time.now - wrongSince > 30_000L && !wrongTold) {
            wrongTold = true
            fault("SHOWN", "other apps show $wrong while ${player.song} plays")
        }
    }

    private companion object {
        const val LETTERS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    }
}
