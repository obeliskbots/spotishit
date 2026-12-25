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
package com.music.spotui.extensions

import android.os.SystemClock
import com.music.spotui.plugin.host.debug.ExtensionDebug
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides whether a message that an extension writes itself (an Orpheon script's `notify`, a
 * hosted extension's toast request) is shown in the notice pill.
 *
 * Extensions report their own state on many background requests, for example a verification
 * that is waiting or a server that asks to slow down. Those messages concern the extension, not
 * what the listener is doing, so they are shown only while the listener has that extension's page
 * (or its debug console) open, or within [RECENT_MS] after leaving it, which covers messages
 * that answer a button on the page. Every other message is kept in the extension's debug journal
 * instead, where the debug console shows it.
 *
 * Messages that Spotishit writes about a song the listener chose, such as the reason a pinned
 * source could not play it, do not pass through here.
 */
object ExtensionAttention {
    /** How long after leaving an extension's page its messages are still shown. */
    const val RECENT_MS: Long = 30_000L

    private val openPages = ConcurrentHashMap<String, Int>()
    private val leftAtMs = ConcurrentHashMap<String, Long>()

    /** Monotonic clock in milliseconds; replaced in unit tests. */
    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

    /** Records that a page for [extensionId] became visible. */
    fun pageOpened(extensionId: String) {
        openPages.merge(canonical(extensionId), 1, Int::plus)
    }

    /** Records that a page for [extensionId] closed. */
    fun pageClosed(extensionId: String) {
        val id = canonical(extensionId)
        openPages.computeIfPresent(id) { _, count -> if (count <= 1) null else count - 1 }
        leftAtMs[id] = clock()
    }

    /** True while a page for [extensionId] is visible. */
    fun pageOpen(extensionId: String): Boolean = openPages.containsKey(canonical(extensionId))

    /** True when a message written by [extensionId] may be shown now. */
    fun allowsNotice(extensionId: String): Boolean = allows(canonical(extensionId), clock())

    /**
     * Shows [text] from [extensionId] through [show] when [allowsNotice] permits it, and otherwise
     * records it in the extension's debug journal. Returns true when it was shown.
     */
    fun offer(extensionId: String, text: String, show: () -> Unit): Boolean {
        val id = canonical(extensionId)
        if (allows(id, clock())) {
            show()
            return true
        }
        runCatching {
            ExtensionDebug.record(id, ExtensionDebug.Kind.NOTE, ExtensionDebug.Level.INFO, "notice kept here instead of shown: $text")
        }
        return false
    }

    /**
     * Like [offer] for a message whose extension is not known (the shared host of extensions that
     * run inside the app process): it is shown while any extension page is open or was left
     * within [RECENT_MS], and is otherwise dropped.
     */
    fun offerUnattributed(show: () -> Unit): Boolean {
        val now = clock()
        val engaged = openPages.isNotEmpty() || leftAtMs.values.any { now - it in 0..RECENT_MS }
        if (engaged) show()
        return engaged
    }

    internal fun allows(id: String, nowMs: Long): Boolean {
        if (openPages.containsKey(id)) return true
        val left = leftAtMs[id] ?: return false
        return nowMs - left in 0..RECENT_MS
    }

    /** How long an extension counts as in use after the listener asked it for a song. */
    const val IN_USE_MS: Long = 120_000L

    /** The extension that supplies the song that is playing, or null. */
    @Volatile
    private var playingFrom: String? = null
    private val usedAtMs = ConcurrentHashMap<String, Long>()

    /**
     * Records that the song that is playing comes from [extensionId] (null for none or a built-in
     * source). Another extension asked for the song before no longer counts as in use: the song
     * plays, so a later warning about the one that did not supply it is kept in its journal.
     */
    fun playing(extensionId: String?) {
        val id = extensionId?.let(::canonical)
        playingFrom = id
        if (id != null) usedAtMs.keys.removeIf { it != id }
    }

    /**
     * Records that the listener asked [extensionId] for something directly, for example by
     * playing a song pinned to it.
     */
    fun used(extensionId: String) {
        usedAtMs[canonical(extensionId)] = clock()
    }

    /**
     * True when a warning about [extensionId] (a browser check it waits for, a limit it reached)
     * may be shown: its page is open or was just left, it supplies the song that is playing, or
     * the listener asked it for something within [IN_USE_MS]. Warnings about extensions that only
     * work in the background are kept in their debug journal instead.
     */
    fun allowsWarning(extensionId: String): Boolean {
        val id = canonical(extensionId)
        val now = clock()
        if (allows(id, now) || id == playingFrom) return true
        val used = usedAtMs[id] ?: return false
        return now - used in 0..IN_USE_MS
    }

    /**
     * Shows a warning about [extensionId] through [show] when [allowsWarning] permits it, and
     * otherwise records [text] in the extension's debug journal. Returns true when it was shown.
     */
    fun warn(extensionId: String, text: String, show: () -> Unit): Boolean {
        if (allowsWarning(extensionId)) {
            show()
            return true
        }
        runCatching {
            ExtensionDebug.record(canonical(extensionId), ExtensionDebug.Kind.NOTE, ExtensionDebug.Level.INFO, "warning kept here instead of shown: $text")
        }
        return false
    }

    /** Forgets every page and use; used by unit tests. */
    internal fun resetForTest() {
        openPages.clear()
        leftAtMs.clear()
        usedAtMs.clear()
        playingFrom = null
    }

    /** Page and message IDs are compared without surrounding spaces; Orpheon callers pass `orpheon.<manifest id>`. */
    internal fun canonical(extensionId: String): String = extensionId.trim()
}
