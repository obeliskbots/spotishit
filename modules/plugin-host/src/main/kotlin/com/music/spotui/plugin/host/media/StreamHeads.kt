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
package com.music.spotui.plugin.host.media

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The first bytes of recently opened streams, by address. A media file starts with a description
 * of its format and an index of its moments, which a player reads before it can go to a position.
 * With these bytes at hand a player asks the server only for the position itself. At most
 * [MAX_HEADS] openings of [BYTES] each are kept, in memory.
 */
object StreamHeads {
    /** The size of one opening; the description and the index of a song or a video fit in it. */
    const val BYTES = 16 * 1024

    private const val MAX_HEADS = 16

    /** Longest wait for an opening that is being read ahead, after which a reader asks for it itself. */
    private const val ARRIVAL_WAIT_MS = 4_000L

    private val heads = object : LinkedHashMap<String, ByteArray>(MAX_HEADS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > MAX_HEADS
    }

    /** Openings that are being read ahead, by address. Guarded by [heads]. */
    private val arriving = HashMap<String, CompletableFuture<ByteArray?>>()

    /** The opening kept for [address], or null. */
    fun of(address: String): ByteArray? = synchronized(heads) { heads[address] }

    /** The opening of [address], waiting for one that is being read ahead; null when there is none. */
    @Throws(InterruptedException::class)
    fun await(address: String): ByteArray? {
        val pending = synchronized(heads) { heads[address]?.let { return it } ?: arriving[address] } ?: return null
        return try {
            pending.get(ARRIVAL_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            null
        }
    }

    /** Waits until the opening of one of [addresses] is there, or none of them is being read any more. */
    @Throws(InterruptedException::class)
    fun awaitAny(addresses: List<String>) {
        val pending = synchronized(heads) {
            if (addresses.any { it in heads }) return
            addresses.mapNotNull { arriving[it] }
        }
        val first = CompletableFuture<ByteArray?>()
        pending.forEach { one -> one.thenAccept { if (it != null) first.complete(it) } }
        CompletableFuture.allOf(*pending.toTypedArray()).thenRun { first.complete(null) }
        try {
            first.get(ARRIVAL_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // The player asks for an opening itself.
        }
    }

    /**
     * Announces that the caller reads the opening of [address], so a player that opens it now waits
     * for that instead of asking again. The caller ends it with [arrived]. False when the opening
     * is kept or being read already.
     */
    fun announce(address: String): Boolean = synchronized(heads) {
        if (address in heads || address in arriving) return false
        arriving[address] = CompletableFuture()
        true
    }

    /** Ends what [announce] started, with the [bytes] read or null when that failed. */
    fun arrived(address: String, bytes: ByteArray?) {
        if (bytes != null) keep(address, bytes)
        synchronized(heads) { arriving.remove(address) }?.complete(bytes)
    }

    /** Keeps [bytes], the opening of the stream at [address]. */
    fun keep(address: String, bytes: ByteArray) {
        if (bytes.isNotEmpty() && bytes.size <= BYTES) synchronized(heads) { heads[address] = bytes }
    }
}
