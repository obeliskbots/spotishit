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

/**
 * Which requests of the hidden "Count plays" page ([PlayCountPage]) are declined. The rule list is
 * `assets/playcount/page-filter.txt`.
 *
 * - Interface rules are always declined: the page is never seen, and its player works without them.
 * - Tracker rules are declined while "Leave out advertisements" is on: they take no part in playback.
 * - Ad-server rules are declined with the same setting, and only while no advertisement item is
 *   queued or playing on the page (plus [AD_WINDOW_MS] after that). Requests that belong to an
 *   advertisement the player already scheduled are let through, because refusing them can leave the
 *   page waiting on the advertisement, which would keep the real track, and the play count, from
 *   starting.
 * - The hosts that serve advertisement audio are never listed; such an item is played muted and
 *   ended quickly by the page script instead.
 * - If an advertisement item still holds the page for longer than [STALL_MS], the filter stops
 *   declining ad-server requests for the rest of the page's life ([passThrough]), so play counting
 *   keeps working even if a declined request was the cause.
 *
 * The rule parsing and matching are adapted from Revera's `bridge/AdBlock.kt` (caruno-git/Revera,
 * GPL-3.0). Thread-safe: [declines] is called from the WebView's network thread.
 */
class PageAdFilter(private val rules: Rules) {
    /** One rule: [host] and its subdomains, and only paths starting with [path] when set. */
    data class Rule(val host: String, val path: String?) {
        fun matches(urlHost: String, urlPath: String): Boolean =
            (urlHost == host || urlHost.endsWith(".$host")) && (path == null || urlPath.startsWith(path))
    }

    /** The parsed list, one property for each of its sections. */
    class Rules(val interfaceParts: List<Rule>, val trackers: List<Rule>, val adServers: List<Rule>)

    /** What [classify] found for one address. */
    enum class Kind { NONE, INTERFACE, TRACKER, AD_SERVER }

    @Volatile private var adsQueued = false
    @Volatile private var adPlayingSince = 0L
    @Volatile private var adWindowUntil = 0L

    /** True once an advertisement held the page too long; ad-server requests then go through. */
    @Volatile
    var passThrough: Boolean = false
        private set

    /** The page's queue does ([queued]) or does not contain an advertisement item. */
    fun noteQueue(queued: Boolean, now: Long) {
        adsQueued = queued
        if (queued) adWindowUntil = maxOf(adWindowUntil, now + AD_WINDOW_MS)
    }

    /**
     * The page player shows an advertisement item ([playing]) or a track. Returns true when this
     * call turned on [passThrough] because one advertisement held the page longer than [STALL_MS].
     */
    fun noteItem(playing: Boolean, now: Long): Boolean {
        if (playing) {
            if (adPlayingSince == 0L) adPlayingSince = now
            adWindowUntil = maxOf(adWindowUntil, now + AD_WINDOW_MS)
            if (!passThrough && now - adPlayingSince >= STALL_MS) {
                passThrough = true
                return true
            }
        } else if (adPlayingSince != 0L) {
            adPlayingSince = 0L
            adWindowUntil = maxOf(adWindowUntil, now + AD_WINDOW_MS)
        }
        return false
    }

    /** Whether an advertisement is queued or playing, or was within the last [AD_WINDOW_MS]. */
    fun inAdWindow(now: Long): Boolean = adsQueued || adPlayingSince != 0L || now < adWindowUntil

    /** Whether the page's request for [url] is declined at time [now], with "Leave out advertisements" on or off. */
    fun declines(url: String, now: Long, leaveOutAds: Boolean): Boolean = when (classify(url)) {
        Kind.INTERFACE -> true
        Kind.TRACKER -> leaveOutAds
        Kind.AD_SERVER -> leaveOutAds && !passThrough && !inAdWindow(now)
        Kind.NONE -> false
    }

    /** Which kind of rule, if any, names [url]. */
    fun classify(url: String): Kind {
        val rest = url.substringAfter("://", "")
        if (rest.isEmpty()) return Kind.NONE
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').lowercase()
        val path = rest.drop(authority.length).substringBefore('?').substringBefore('#').ifEmpty { "/" }
        return when {
            rules.interfaceParts.any { it.matches(host, path) } -> Kind.INTERFACE
            rules.trackers.any { it.matches(host, path) } -> Kind.TRACKER
            rules.adServers.any { it.matches(host, path) } -> Kind.AD_SERVER
            else -> Kind.NONE
        }
    }

    companion object {
        /** Ad-server requests go through this long around an advertisement item. */
        const val AD_WINDOW_MS = 20_000L

        /** One advertisement item holding the page this long turns on [passThrough]. */
        const val STALL_MS = 75_000L

        /** Whether [url] is a style sheet, which the page gets empty: nothing of it is drawn. */
        fun isStyle(url: String): Boolean = url.substringBefore('?').substringBefore('#').endsWith(".css")

        /**
         * Reads the list's text: `[interface]`, `[trackers]` and `[ad-servers]` sections, one rule a
         * line (`host` or `host/path`), `#` starting a comment. Lines outside a known section are ignored.
         */
        fun parse(text: String): Rules {
            val interfaceParts = ArrayList<Rule>()
            val trackers = ArrayList<Rule>()
            val adServers = ArrayList<Rule>()
            var into: MutableList<Rule>? = null
            for (raw in text.lineSequence()) {
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) continue
                if (line.startsWith('[') && line.endsWith(']')) {
                    into = when (line) {
                        "[interface]" -> interfaceParts
                        "[trackers]" -> trackers
                        "[ad-servers]" -> adServers
                        else -> null
                    }
                    continue
                }
                val slash = line.indexOf('/')
                val rule = if (slash < 0) Rule(line.lowercase(), null) else Rule(line.substring(0, slash).lowercase(), line.substring(slash))
                into?.add(rule)
            }
            return Rules(interfaceParts, trackers, adServers)
        }
    }
}
