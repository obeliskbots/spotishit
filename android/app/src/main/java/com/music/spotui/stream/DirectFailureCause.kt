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

package com.music.spotui.stream

import android.content.Context
import com.music.spotui.plugin.host.ServerFailures
import java.util.concurrent.ConcurrentHashMap

/**
 * Tells, from the reason a Direct attempt reports, whether the servers failed or the song was
 * refused. The reason of a song is kept until its next attempt ends, because Direct is not asked
 * again for some minutes after a failed license request.
 */
internal object DirectFailureCause {
    /** The requests whose last Direct attempt failed, and whether the servers or the connection were the reason. */
    private val ofServers = ConcurrentHashMap<String, Boolean>()
    private const val MOST_KEPT = 128

    private val CONNECTION = Regex(
        "timeout|timed out|SocketException|ConnectException|UnknownHost|SSL|failed to connect|connection reset|" +
            "unexpected end of stream|authentication unavailable|player 200[12]\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Reads why the attempt for [query], a request for the track [trackId], ended. Returns [wasServers]. */
    fun note(context: Context, query: String, trackId: String): Boolean {
        val status = ProtectedDiagnostics.lastStatus(context)
        val servers = trackId.isNotBlank() && status.contains("track=$trackId ") && namesServers(status)
        if (ofServers.size >= MOST_KEPT) ofServers.clear()
        ofServers[query] = servers
        return servers
    }

    /**
     * Whether Direct, which rests now, may play [query] after it: the last attempt ended because of
     * the servers or the connection, or there was none, because Direct rests after other songs or
     * after a preparation in the background that failed. False once Direct was refused the song.
     */
    fun mayPlayLater(query: String): Boolean = ofServers[query] != false

    /** Whether [status], as an attempt records it, gives a reason that says nothing about the song. */
    internal fun namesServers(status: String): Boolean {
        val reason = status.substringAfter("phase=").substringBefore(" stage=")
        return ServerFailures.named(reason) || CONNECTION.containsMatchIn(reason)
    }
}
