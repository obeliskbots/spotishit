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

import com.music.spotui.connect.ConnectRepeatMode
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.TreeMap
import kotlin.random.Random

/**
 * Random listening sessions in virtual time ([SimPhone]), whose Spotify history is compared with
 * what was heard ([SimHistory]). The sessions have fixed seeds, so a difference comes back with the
 * same seed. A few rare differences are known, so there is a limit for each kind.
 */
class CountSimulatorTest {
    /**
     * What can happen in a session. [known] says how often each kind of difference is left, in
     * 10,000 listens; a kind that is not named must not happen.
     */
    internal class Plan(val name: String, val weather: SimWeather, val otherApp: Boolean, val phone: Boolean, val offline: Boolean, val known: Map<String, Double>)

    private val plain = Plan(
        "plain", SimWeather.CALM, otherApp = false, phone = false, offline = false,
        known = mapOf("BRIEF" to 1.5, "NEARLY" to 0.5, "TWICE" to 0.5),
    )
    private val usual = Plan(
        "usual", SimWeather.USUAL, otherApp = true, phone = true, offline = true,
        known = mapOf("BRIEF" to 28.0, "BUTTON" to 9.0, "MISSING" to 3.5, "NEARLY" to 43.0, "TWICE" to 6.0, "UNASKED" to 0.5),
    )
    private val rough = Plan(
        "rough", SimWeather.ROUGH, otherApp = true, phone = true, offline = true,
        known = mapOf("BRIEF" to 85.0, "BUTTON" to 18.0, "MISSING" to 7.0, "NEARLY" to 68.0, "SHOWN" to 4.5, "TWICE" to 9.5, "UNASKED" to 5.0),
    )

    @Test
    fun theHistoryIsWhatWasHeard() {
        assertSessions(plain, 150)
    }

    @Test
    fun theHistoryIsWhatWasHeardWithOtherAppsAndABadConnection() {
        assertSessions(usual, 50)
        assertSessions(rough, 50)
    }

    /**
     * Thousands of hours, only with SPOTISHIT_BENCHMARKS=1. COUNT_SESSIONS sets the number of
     * sessions, and COUNT_PLAN with COUNT_SEED prints one session step by step.
     */
    @Test
    fun thousandsOfHours() {
        assumeTrue("1" == System.getenv("SPOTISHIT_BENCHMARKS"))
        val plans = listOf(plain, usual, rough).filter { it.name == (System.getenv("COUNT_PLAN") ?: it.name) }
        val seed = System.getenv("COUNT_SEED")?.toLong()
        if (seed != null) {
            val phone = run(plans.first(), seed, traced = true)
            phone.trace.forEach(::println)
            phone.faults.forEach { println("FAULT ${it.first} ${it.second}") }
        } else {
            plans.forEach { println(assertSessions(it, System.getenv("COUNT_SESSIONS")?.toInt() ?: if (it === plain) 1_500 else 300)) }
        }
    }

    /** Runs [sessions] sessions of [plan] and returns what was found, which has to be within the known limits. */
    private fun assertSessions(plan: Plan, sessions: Int): String {
        val byKind = TreeMap<String, MutableList<String>>()
        var hours = 0.0
        var listens = 0
        (1L..sessions).toList().parallelStream().map { it to run(plan, it) }.forEachOrdered { (seed, phone) ->
            hours += phone.player.ledger.plays.sumOf { it.songMs } / 3_600_000.0
            listens += phone.player.ledger.plays.count { it.eligible && it.songMs >= 30_000L }
            phone.faults.forEach { byKind.getOrPut(it.first) { ArrayList() } += "seed $seed: ${it.second}" }
        }
        val report = "PLAN ${plan.name}: $sessions sessions, ${hours.toInt()} hours heard, $listens listens that count\n" +
            byKind.entries.joinToString("") { (kind, lines) -> "$kind ${lines.size}\n" + lines.take(60).joinToString("") { "    $it\n" } }
        // A handful of sessions can have more than its share.
        val tooMany = byKind.filter { (kind, lines) -> lines.size > (plan.known[kind]?.let { 3 + 2 * it * listens / 10_000 } ?: 0.0) }
        assertTrue("too many ${tooMany.keys}\n$report", tooMany.isEmpty())
        return report
    }

    /** One session: about 45 minutes of listening, a quiet night for Spotify Catchup, and the comparison. */
    private fun run(plan: Plan, seed: Long, traced: Boolean = false): SimPhone {
        val phone = SimPhone(seed, plan.weather, traced)
        SimListener(phone, plan).session()
        phone.faults += SimHistory.compare(phone)
        return phone
    }
}

/** The listener: does one thing after the other, chosen at random. */
internal class SimListener(private val phone: SimPhone, private val plan: CountSimulatorTest.Plan) {
    private val random = Random(phone.seed * 31)
    private val player = phone.player
    private val time = phone.time
    private val spotify = phone.spotify

    private val acts: List<Pair<Int, () -> Unit>> = buildList {
        add(14 to { here { player.skip(true) } })
        add(4 to { here { player.skip(true); time.after(random.between(150, 1_500)) { here { player.skip(true) } } } })
        add(5 to { here { player.skip(false) } })
        add(8 to { here { player.seek(random.between(0, (player.song?.localMs ?: 1L) - 1)) } })
        add(7 to { pauseFor(random.between(500, 25_000)) })
        add(3 to { pauseFor(random.between(35_000, 9_000_000)) })
        add(4 to { tap(if (random.chance(0.8)) 1 else 2) { player.setShuffle(!player.shuffle) } })
        add(4 to { tap(random.nextInt(1, 4)) { player.setRepeat((player.repeat + 2) % 3) } })
        add(4 to { here { player.playNext(phone.catalogue.random(random)) } })
        add(4 to { here { player.moveRow() } })
        add(5 to { here { if (player.queue.isNotEmpty()) player.select(random.nextInt(player.queue.size)) } })
        add(3 to { here { startList() } })
        add(12 to { })
        if (plan.phone) {
            add(2 to { changeSpeed() })
            add(1 to { phone.counting = !phone.counting; if (!phone.counting) phone.mirror.switchOff() else phone.sample(); if (!phone.counting) time.after(random.between(5_000, 120_000)) { phone.counting = true; phone.sample() } })
            add(1 to { phone.batterySaver = true; phone.note("BATTERY SAVER"); time.after(random.between(5_000, 200_000)) { phone.batterySaver = false } })
            add(1 to { phone.dataSaver = true; phone.note("DATA SAVER"); time.after(random.between(5_000, 200_000)) { phone.dataSaver = false } })
            add(3 to { phone.onScreen = !phone.onScreen; if (!phone.onScreen) phone.mirror.appHidden() })
            add(1 to { phone.sleepy = !phone.sleepy })
            add(1 to { spotify.gone("renderer ended") })
            add(1 to { endProcess() })
        }
        if (plan.offline) {
            add(3 to { offlineFor(random.between(1_000, 60_000), seen = random.nextBoolean()) })
            add(1 to { offlineFor(random.between(60_000, 600_000), seen = true) })
        }
        if (plan.otherApp) {
            add(4 to { other("pause"); time.after(random.between(1_500, 60_000)) { if (!other("resume")) player.play() } })
            add(4 to { other("next") })
            add(2 to { if (spotify.position() > 4_000L) other("restart", 0L) else other("previous") })
            add(2 to { other("seek", random.between(0, 100_000)) })
            add(1 to { other("shuffle") })
            add(1 to { other("repeat") })
            add(2 to { pickThere() })
            add(1 to { takeOver() })
        }
    }
    private val weight = acts.sumOf { it.first }

    private fun here(act: () -> Unit) {
        if (!player.running) return
        phone.usedHere()
        act()
    }

    /** Presses a button [times] times, as when stepping through the ways to repeat. */
    private fun tap(times: Int, button: () -> Unit) {
        here(button)
        if (times > 1) time.after(random.between(150, 700)) { tap(times - 1, button) }
    }

    private fun other(button: String, value: Long = 0L): Boolean = spotify.press(button, value = value)

    private fun startList() {
        val songs = phone.catalogue.shuffled(random).take(random.nextInt(1, 25))
        player.startList(songs, random.nextInt(songs.size), "spotify:playlist:" + songs.first().id)
    }

    private fun pickThere() {
        val own = random.nextBoolean()
        val list = if (own) player.queue.filter { it.counts }.distinct() else phone.tracks.shuffled(random).take(12)
        if (list.isEmpty()) return
        val song = list.random(random)
        if (spotify.press("pick", song, list, if (own) player.contextUri else "spotify:playlist:" + list.last().id)) phone.expectSong(song)
    }

    private fun pauseFor(ms: Long) = here {
        player.pause()
        time.after(ms) { here { player.play() } }
    }

    /** Another speed for a few minutes. */
    private fun changeSpeed() = here {
        player.setSpeed(listOf(1f, 1.25f, 1.5f, 0.75f, 3f).random(random))
        time.after(random.between(60_000, 900_000)) { here { player.setSpeed(1f) } }
    }

    private fun offlineFor(ms: Long, seen: Boolean) {
        if (!spotify.online) return
        phone.setOnline(false, seen)
        time.after(ms) { phone.setOnline(true) }
    }

    private fun takeOver() {
        if (!spotify.press("take over")) return
        time.after(random.between(3_000, 200_000)) {
            if (random.nextBoolean() || !spotify.press("give back")) here { player.play() }
        }
    }

    private fun endProcess() {
        phone.killProcess()
        time.after(random.between(2_000, 400_000)) {
            phone.startProcess()
            time.after(random.between(1_000, 8_000)) { here { player.play() } }
        }
    }

    fun session() {
        player.crossfadeMs = if (random.chance(0.3)) random.between(1_000, 12_000) else 0L
        player.autoplay = random.nextBoolean()
        startList()
        val end = time.now + random.between(20, 70) * 60_000L
        while (time.now < end) {
            time.pass(if (random.chance(0.2)) random.between(200, 4_000) else (-Math.log(1 - random.nextDouble()) * 50_000).toLong())
            var pick = random.nextInt(weight)
            acts.first { pick -= it.first; pick < 0 }.second()
            // A listener in front of a player that stopped presses Play.
            if (random.chance(0.3)) here { player.play() }
        }
        phone.night()
    }
}
