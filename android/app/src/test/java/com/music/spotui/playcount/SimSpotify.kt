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

import com.music.spotui.connect.ConnectResult
import com.music.spotui.connect.protocol.JsonCodec
import com.music.spotui.connect.protocol.JsonValue
import kotlin.random.Random

/**
 * Spotify as a phone sees it: the account's active device, the Web Player on the hidden page with a
 * list, a shuffle order and Autoplay of its own, and another Spotify app. What the page plays is
 * written to [ledger]; a play of 30 seconds would stand in the account's history. The messages to
 * the page have the form of Spotify's, so that [TrackPlaybackCommand] reads them.
 */
internal class SimSpotify(
    private val time: SimTime,
    private val random: Random,
    private val weather: SimWeather,
    private val autoplay: List<SimSong>,
    private val lengths: Map<String, Long>,
    private val log: (String) -> Unit,
) {
    enum class Device { NONE, PAGE, PHONE, OTHER }

    /** What a device plays, as the account shows it. */
    class Shown(val uri: String?, val paused: Boolean, val positionMs: Long)

    private class Row(val uri: String, val provider: String)

    val ledger = SimLedger(time)
    var listener: PlayCountPage.Listener? = null
    var active = Device.NONE
        private set(value) {
            if (field == value) return
            field = value
            onActive()
        }

    /** Runs when another device became the active one. */
    var onActive: () -> Unit = {}
    var online = true
        private set

    /** What the phone's own Connect device shows, and the play Spotify Catchup sends now. */
    var phoneShows: () -> Shown = { Shown(null, true, 0L) }
    var sending: () -> String? = { null }

    /** Runs when the page's song is asked for by the other app, with what was asked. */
    var onOtherApp: (String) -> Unit = {}

    // ---- the page ---------------------------------------------------------------------------

    private var generation = 0
    private var device: String? = null
    private var isReady = false
    private var isLoaded = false
    private var leaveOutAds = true

    private var rows: List<Row> = emptyList()
    private var plain: List<String> = emptyList()
    private var context = ""
    private var at = -1
    private var machine = 0
    var shuffle = false
        private set
    var repeat = 0
        private set
    var paused = true
        private set
    private var loadingUntil = 0L
    private var hung = false
    private var positionMs = 0L
    private var positionAt = 0L
    private var rate = 1f

    /** How many of the next songs the page gets no licence for: it plays about a second of them and goes on. */
    var refusals = 0

    /** Until when the page has the song's sound although the connection is lost. */
    private var soundUntil = Long.MAX_VALUE

    /** What the other app plays while it is the active device. */
    private var other = Shown(null, true, 0L)
    private var otherAt = 0L

    val uri: String? get() = rows.getOrNull(at)?.uri
    val onAd: Boolean get() = uri?.startsWith(AD) == true
    val buffering: Boolean get() = hung || time.now < loadingUntil || time.now >= soundUntil
    val pageReady: Boolean get() = isReady && device != null

    /** Whether the page's own song is stuck, which only a new start ends. */
    val stuck: Boolean get() = hung
    private val length: Long get() = uri?.let { lengths[it] ?: AD_MS } ?: 0L

    fun position(): Long = (positionMs + if (sounding) ((time.now - positionAt) * speed()).toLong() else 0L).coerceAtMost(length)

    /** What the account's active device plays. */
    fun shown(): Shown = when (active) {
        Device.PAGE -> Shown(uri, paused, position())
        Device.PHONE -> phoneShows()
        Device.OTHER -> Shown(other.uri, other.paused, other.positionMs + if (other.paused) 0L else time.now - otherAt)
        Device.NONE -> Shown(null, true, 0L)
    }

    private var sounding = false
    private fun speed(): Float = if (onAd) 1f else rate

    /** The page runs its commands one after the other. */
    private var ranUntil = 0L

    val page = object : MirrorPage {
        override val loaded: Boolean get() = isLoaded
        override val ready: Boolean get() = isReady
        override fun run(command: String, args: Map<String, Any?>) {
            if (!isReady) return
            val mine = generation
            ranUntil = maxOf(ranUntil, time.now + random.between(10, 80))
            time.after(ranUntil - time.now) { if (mine == generation) runOnPage(command, args) }
        }
        override fun setLeaveOutAds(on: Boolean) {
            leaveOutAds = on
        }
        override fun destroy() = close()
    }

    /** Loads the page. Without a connection it fails after a moment. */
    fun load() {
        if (isLoaded) return
        isLoaded = true
        val mine = ++generation
        if (!online) {
            time.after(3_000L) { if (mine == generation) gone("the page did not load") }
            return
        }
        time.after(if (random.chance(weather.slow)) random.between(5_000, 25_000) else random.between(1_800, 4_500)) {
            if (mine != generation) return@after
            isReady = true
            lastSent = null
            rate = 1f
            listener?.onPageReady()
            report(force = true)
            poll(mine)
            time.after(random.between(0, 1_500)) {
                if (mine == generation) {
                    device = "page$mine" + "x".repeat(8)
                    listener?.onPageDevice(device!!)
                }
            }
        }
    }

    private fun close() {
        generation++
        stopPage()
        isLoaded = false
        isReady = false
        device = null
        rows = emptyList()
        at = -1
        ledger.begin(null)
        if (active == Device.PAGE) active = Device.NONE
    }

    /** The page's renderer ends, or its session does. */
    fun gone(reason: String) {
        if (!isLoaded) return
        close()
        log("PAGE GONE: $reason")
        listener?.onPageGone(reason, signedOut = false)
    }

    private fun stopPage() {
        settle()
        paused = true
        refreshSound()
    }

    private fun poll(mine: Int) {
        time.after(2_000L) {
            if (mine == generation) {
                report(force = false)
                poll(mine)
            }
        }
    }

    // ---- what the page reports --------------------------------------------------------------

    private var lastSent: PlayCountPage.PageState? = null
    private var activeRead: Boolean? = null

    private fun report(force: Boolean) {
        if (!isReady) return
        val mine = generation
        val stale = random.chance(weather.staleActive)
        val late = if (random.chance(weather.lateReports)) random.between(200, 1_500) else 0L
        time.after(if (stale) 400L else random.between(10, 60)) {
            if (mine != generation) return@after
            if (!stale) activeRead = active == Device.PAGE
            // While another device is the active one, the Web Player shows what that one plays.
            val foreign = active != Device.PAGE && active != Device.NONE
            val shows = if (foreign) shown() else null
            val state = PlayCountPage.PageState(
                uri = if (foreign) shows?.uri else uri,
                ad = !foreign && onAd,
                paused = if (foreign) shows!!.paused else paused,
                buffering = !foreign && !paused && buffering,
                positionMs = if (foreign) shows!!.positionMs else position(),
                timestampMs = time.clock(),
                durationMs = (if (foreign) shows?.uri else uri)?.let { lengths[it] } ?: 0L,
                active = activeRead,
                options = PageOptions(shuffle, repeat),
            )
            val same = lastSent?.let {
                it.uri == state.uri && it.ad == state.ad && it.paused == state.paused && it.buffering == state.buffering &&
                    it.active == state.active && it.options == state.options &&
                    kotlin.math.abs(it.positionAt(state.timestampMs, rate) - state.positionMs) < 50L
            } == true
            if (same && !force) return@after
            lastSent = state
            log("  report ${state.uri?.takeLast(22)?.take(4)} paused=${state.paused} buffering=${state.buffering} ad=${state.ad} active=${state.active} at ${state.positionMs}")
            post(late + 5L) { listener?.onPageState(state) }
        }
    }

    private var postedUntil = 0L

    /** Hands a message of the page to the app after [delayMs]. Messages can be late, but keep their order. */
    private fun post(delayMs: Long, message: () -> Unit) {
        val mine = generation
        postedUntil = maxOf(postedUntil, time.now + delayMs)
        time.after(postedUntil - time.now) { if (mine == generation) message() }
    }

    // ---- what the page plays ----------------------------------------------------------------

    private var watch = 0

    private fun settle() {
        positionMs = position()
        positionAt = time.now
    }

    /** Brings the sound, the ledger and the next event of the page up to date after a change. */
    private fun refreshSound() {
        settle()
        sounding = isReady && uri != null && !paused && !buffering
        ledger.sound(if (sounding && !onAd) speed() else 0f)
        val mine = ++watch
        val next = when {
            !isReady || uri == null || paused || hung -> return
            time.now < loadingUntil -> loadingUntil - time.now
            !sounding -> return
            else -> minOf(((length - positionMs) / speed()).toLong().coerceAtLeast(0L), (soundUntil - time.now).coerceAtLeast(0L))
        }
        time.after(next) {
            if (mine != watch) return@after
            val done = sounding && position() >= length - 1
            if (done) goOn() else {
                refreshSound()
                report(force = false)
            }
        }
    }

    /** The page goes to row [row] at [position]. */
    private fun play(row: Int, position: Long, isPaused: Boolean, wait: Long) {
        settle()
        sounding = false
        at = row
        ledger.begin(uri?.takeIf { !onAd }, sending())
        positionMs = position
        positionAt = time.now
        paused = isPaused
        loadingUntil = time.now + wait
        soundUntil = if (online) Long.MAX_VALUE else time.now
        hung = !onAd && random.chance(weather.hangs)
        refreshSound()
        report(force = false)
        if (!onAd && !isPaused && refusals > 0) {
            refusals--
            val mine = generation
            val song = ledger.current
            time.after(wait + random.between(600, 1_200)) {
                if (mine != generation || ledger.current !== song) return@after
                post(5L) { listener?.onPageRefused() }
                time.after(random.between(200, 400)) { if (mine == generation && ledger.current === song && !paused) goOn() }
            }
        }
        if (!onAd && random.chance(weather.hiccups)) {
            val mine = generation
            val song = ledger.current
            time.after(random.between(5_000, 120_000)) {
                if (mine != generation || ledger.current !== song || paused || hung) return@after
                settle()
                loadingUntil = time.now + random.between(500, 6_000)
                refreshSound()
                report(force = false)
            }
        }
    }

    private fun loadTime(): Long = if (random.chance(weather.slow)) random.between(1_500, 6_000) else random.between(150, 900)

    /** The page's song is over and nobody asked for the next one. */
    private fun goOn() {
        // Half of the time Spotify answers the page's own report with a new queue.
        if (random.nextBoolean()) machine++
        if (repeat == 2 && !onAd) return play(at, 0L, false, 50L)
        if (at + 1 >= rows.size) {
            if (repeat == 1) return play(0, 0L, false, loadTime())
            rows = rows + Row(autoplay.random(random).uri, "autoplay")
        }
        val adNext = !onAd && !leaveOutAds && random.chance(weather.ads)
        if (adNext) rows = rows.take(at + 1) + Row("$AD${random.nextInt(9999)}", "ad") + rows.drop(at + 1)
        play(at + 1, 0L, false, if (random.chance(0.7)) 40L else loadTime())
    }

    // ---- requests to the server -------------------------------------------------------------

    private fun stateId(row: Int = at): String = "m$machine/s$row"

    /** A start Spotishit asked for reaches Spotify. */
    private fun arrived(target: String, uri: String, position: Long, list: MirrorList?, options: PageOptions?) {
        if (target != device || !online) return
        log("  start of ${uri.takeLast(22).take(4)} at $position arrives")
        options?.let {
            shuffle = it.shuffle
            repeat = it.repeat
        }
        val wrong = list != null && list.tracks.size > 2 && random.chance(weather.hangs / 5)
        begin(list?.tracks ?: listOf(uri), if (wrong) random.nextInt(list!!.tracks.size) else list?.index ?: 0, list?.contextUri ?: uri, position, false)
    }

    /** The page gets a new list and plays its row [index]. */
    private fun begin(tracks: List<String>, index: Int, contextUri: String, position: Long, isPaused: Boolean) {
        val before = stateRef()
        active = Device.PAGE
        machine++
        plain = tracks
        context = contextUri
        val song = tracks[index]
        val order = if (shuffle) listOf(song) + tracks.filterIndexed { i, _ -> i != index }.shuffled(random) else tracks
        rows = order.map { Row(it, "context") }
        var row = if (shuffle) 0 else index
        if (random.chance(weather.ads)) {
            rows = rows.take(row) + Row("$AD${random.nextInt(9999)}", "ad") + rows.drop(row)
            // After an advertisement item the page sometimes comes back on another song.
            if (random.chance(0.1) && rows.size > row + 2) rows = rows.take(row + 1) + rows.drop(row + 2)
        } else {
            row = row.coerceAtMost(rows.lastIndex)
        }
        tell(before, position.takeIf { it > 1_500L }, row, isPaused)
        play(row, if (rows[row].provider == "ad") 0L else position, isPaused, loadTime())
    }

    private fun stateRef(): String? = if (uri == null) null else stateId()

    /** Sends the page the state Spotify has for it now. */
    private fun tell(before: String?, seekTo: Long?, row: Int, isPaused: Boolean) {
        val from = (row - 2).coerceAtLeast(0)
        val part = rows.subList(from, (row + 12).coerceAtMost(rows.size))
        val states = part.indices.map { i ->
            val ways = ArrayList<Pair<String, Any?>>()
            if (i + 1 < part.size) {
                ways += "advance" to JsonCodec.obj("state_index" to (if (repeat == 2) i else i + 1))
                ways += "skip_next" to JsonCodec.obj("state_index" to i + 1)
            }
            if (i > 0) ways += "skip_prev" to JsonCodec.obj("state_index" to i - 1)
            JsonCodec.obj(
                "state_id" to stateId(from + i),
                "track" to i,
                "track_provider" to part[i].provider,
                "transitions" to JsonCodec.obj(*ways.toTypedArray()),
                "options" to JsonCodec.obj(
                    "shuffling_context" to shuffle, "repeating_context" to (repeat == 1), "repeating_track" to (repeat == 2),
                ),
            )
        }
        val tracks = part.map {
            JsonCodec.obj("metadata" to JsonCodec.obj("uri" to it.uri, "context_uri" to if (it.provider == "autoplay") "spotify:station:x" else context))
        }
        val command = arrayListOf<Pair<String, Any?>>(
            "type" to "replace_state",
            "state_machine" to JsonCodec.obj(
                "state_machine_id" to "m$machine",
                "states" to JsonCodec.arr(*states.toTypedArray()),
                "tracks" to JsonCodec.arr(*tracks.toTypedArray()),
            ),
            "state_ref" to JsonCodec.obj("state_index" to row - from, "paused" to isPaused),
        )
        if (before != null) {
            command += "prev_state_ref" to JsonCodec.obj("state_machine_id" to before.substringBefore('/'), "state_id" to before)
        }
        if (seekTo != null) command += "seek_to" to seekTo
        send(JsonCodec.obj(*command.toTypedArray()))
    }

    /** The page passes a message on as it arrives, before its player follows it. */
    private fun send(command: JsonValue.Obj) {
        val text = JsonCodec.stringify(JsonCodec.obj("uri" to "hm://track-playback/v1/command", "payloads" to JsonCodec.arr(command)))
        post(2L) { listener?.onPageCommand(text) }
    }

    /** What becomes of a start: when it reaches Spotify, or null for never, and when Spotishit gets which reply. */
    class Fate(val reachesMs: Long?, val repliesMs: Long, val reply: ConnectResult = ConnectResult.ok())

    /** The fates of the next starts, in place of chance. */
    val fates = ArrayDeque<Fate>()
    private var requestsUntil = 0L

    /** Spotishit asks for a start. Requests go out one after the other, as from the mirror's worker. */
    fun start(target: String, trackId: String, position: Long, list: MirrorList?, options: PageOptions?, done: (ConnectResult) -> Unit) {
        val begins = maxOf(0L, requestsUntil - time.now)
        val uri = "spotify:track:$trackId"
        fun ends(after: Long, result: () -> ConnectResult) {
            requestsUntil = time.now + begins + after
            time.after(begins + after) { done(result()) }
        }
        fates.removeFirstOrNull()?.let { fate ->
            fate.reachesMs?.let { time.after(begins + it) { arrived(target, uri, position, list, options) } }
            return ends(fate.repliesMs) { fate.reply }
        }
        val reach = if (random.chance(weather.slow)) random.between(1_000, 9_000) else random.between(60, 500)
        when {
            !online || random.chance(weather.unanswered) -> {
                // The request can still reach Spotify, long after the phone gave it up.
                if (random.chance(0.4)) time.after(begins + reach + random.between(1_000, 30_000)) { arrived(target, uri, position, list, options) }
                ends(random.between(2_000, 10_000)) { ConnectResult(false, "no answer", retryable = true, unanswered = true) }
            }
            random.chance(weather.refused) -> ends(reach) {
                ConnectResult.failure("HTTP " + listOf(429, 500, 503).random(random), retryable = true, retryAfterMs = if (random.nextBoolean()) 3_000L else 0L)
            }
            else -> {
                time.after(begins + reach) { arrived(target, uri, position, list, options) }
                ends(reach + random.between(30, 200)) {
                    if (target == device) ConnectResult.ok() else ConnectResult.failure("HTTP 404", retryable = true)
                }
            }
        }
    }

    private fun runOnPage(command: String, args: Map<String, Any?>) {
        when (command) {
            "rate" -> {
                settle()
                rate = (args["rate"] as Number).toFloat()
                refreshSound()
            }
            "state" -> report(force = true)
        }
        if (active != Device.PAGE || uri == null) return
        when (command) {
            "pause" -> if (!paused) {
                log("  page paused at ${position()}")
                settle()
                paused = true
            }
            "resume" -> if (paused) {
                log("  page resumed at ${position()}")
                settle()
                paused = false
                loadingUntil = maxOf(loadingUntil, time.now + 60L)
            }
            "seek" -> {
                sounding = false
                positionMs = (args["positionMs"] as Number).toLong().coerceIn(0L, length)
                positionAt = time.now
                loadingUntil = maxOf(loadingUntil, time.now + random.between(60, 500))
                if (!online) soundUntil = time.now
            }
            "shuffle" -> order(args["on"] as Boolean)
            "repeat" -> repeat = (args["mode"] as Number).toInt()
            else -> return
        }
        refreshSound()
        report(force = false)
    }

    private fun order(on: Boolean) {
        val song = uri ?: return
        shuffle = on
        if (onAd || plain.isEmpty()) return
        if (on) {
            rows = listOf(Row(song, "context")) + (plain - song).shuffled(random).map { Row(it, "context") }
            at = 0
        } else {
            val row = plain.indexOf(song)
            rows = (if (row < 0) listOf(song) + plain else plain).map { Row(it, "context") }
            at = row.coerceAtLeast(0)
        }
        machine++
    }

    // ---- the connection ---------------------------------------------------------------------

    fun setOnline(on: Boolean) {
        if (online == on) return
        online = on
        log("NETWORK ${if (on) "back" else "lost"}")
        settle()
        if (on) {
            if (time.now >= soundUntil) loadingUntil = time.now + random.between(300, 3_000)
            soundUntil = Long.MAX_VALUE
        } else {
            soundUntil = time.now + random.between(5_000, 40_000)
        }
        refreshSound()
        report(force = false)
    }

    // ---- the phone's own Connect device and the other app ------------------------------------

    /** The phone's own device says that it plays, and becomes the active one. */
    fun claimedByPhone() {
        if (!online || active == Device.PHONE) return
        if (active == Device.PAGE) stopPage()
        active = Device.PHONE
        report(force = false)
    }

    /** What the listener does in another Spotify app. Returns false when that is not possible now. */
    fun press(button: String, pick: SimSong? = null, list: List<SimSong> = emptyList(), from: String = "", value: Long = 0L): Boolean {
        if (!online || !pageReady || (active != Device.PAGE && button != "give back") || onAd || uri == null && button != "give back") return false
        val before = stateRef()
        log("OTHER APP: $button ${pick ?: ""} $value")
        onOtherApp(button)
        when (button) {
            "pause", "resume" -> {
                tell(before, null, at, button == "pause")
                settle()
                paused = button == "pause"
                if (!paused) loadingUntil = maxOf(loadingUntil, time.now + 60L)
                refreshSound()
                report(force = false)
            }
            "seek", "restart" -> {
                tell(before, value, at, paused)
                sounding = false
                positionMs = value
                positionAt = time.now
                refreshSound()
                report(force = false)
            }
            "next", "previous" -> {
                if (button == "next" && at + 1 >= rows.size) rows = rows + Row(autoplay.random(random).uri, "autoplay")
                machine++
                val row = at + if (button == "next") 1 else -1
                if (row < 0) return false
                // The state before keeps the name it had: the queue it was in is replaced now.
                tell(before, null, row, false)
                play(row, 0L, false, loadTime())
            }
            "shuffle" -> {
                order(!shuffle)
                tell(before, null, at, paused)
                report(force = false)
            }
            "repeat" -> {
                repeat = (repeat + 1) % 3
                tell(before, null, at, paused)
                refreshSound()
                report(force = false)
            }
            "pick" -> {
                begin(list.map { it.uri }, list.indexOf(pick), from, 0L, false)
                ledger.current?.picked = true
            }
            "take over" -> {
                other = Shown(uri, false, position())
                otherAt = time.now
                active = Device.OTHER
                stopPage()
                send(JsonCodec.obj("type" to "replace_state"))
                report(force = false)
            }
            "give back" -> {
                val song = other.uri ?: return false
                if (active != Device.OTHER) return false
                begin(plain.ifEmpty { listOf(song) }.let { if (song in it) it else listOf(song) + it }, plain.indexOf(song).coerceAtLeast(0), context.ifEmpty { song }, shown().positionMs, false)
            }
        }
        return true
    }

    companion object {
        const val AD = "spotify:ad:"
        private const val AD_MS = 4_000L
    }
}
