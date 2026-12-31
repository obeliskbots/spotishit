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
package com.music.spotui.plugin.host.dispatch

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.music.spotui.plugin.host.singleWorker
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Measures how each playback source answers on this device: how long it takes to return a
 * playable stream, how often it has the song at all, and whether it is needed next to the others.
 *
 * The dispatcher records one sample for every lookup it asks a source for while choosing what to
 * play. Answers from a cache are not recorded, because they say nothing about the source's own
 * speed. A lookup that another source overtook is recorded as [Outcome.OVERTAKEN] with the time
 * it had taken until then. Samples are kept apart for the lossless tiers and the others, at most
 * [MAX_SAMPLES] per source and tier and for at most [MAX_AGE_MS], and survive restarts in [file].
 */
class SourceTimings(
    private val file: File?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** How one lookup ended. */
    enum class Outcome {
        /** The source returned a playable stream. */
        SERVED,
        /** The source returned a playable stream after the song had started from another one. */
        UNUSED,
        /** The source answered that it does not have the song. */
        MISSING,
        /** The source failed, timed out or needed a sign-in. */
        FAILED,
        /** Another source answered first and the lookup was stopped. */
        OVERTAKEN,
    }

    /** One recorded lookup. */
    data class Sample(val atMs: Long, val ms: Long, val outcome: Outcome)

    /** The measured behaviour of one source at one tier class. */
    data class Summary(
        val providerId: String,
        val lossless: Boolean,
        val samples: Int,
        val served: Int,
        val missing: Int,
        val failed: Int,
        val overtaken: Int,
        /** Median time to a playable stream, or null with no served lookup. */
        val medianServedMs: Long?,
        /** Median time until a lookup ended without a stream, or null with none. */
        val medianUnservedMs: Long?,
    ) {
        /** Share of lookups that returned a stream, 0..1. */
        val servedRate: Float get() = if (samples == 0) 0f else served.toFloat() / samples
    }

    private val lock = Any()
    private var loaded = false
    private val samples = HashMap<String, ArrayDeque<Sample>>()

    /** When a song was last prepared from a source because the ones before it could not serve it. */
    private val neededAt = HashMap<String, Long>()
    private val saveQueued = AtomicBoolean(false)
    private val writer = singleWorker("SourceTimings")
    private val _revision = MutableStateFlow(0)

    /** Increases after every recorded sample, so screens can read the summaries again. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** Records one lookup of [providerId] at a lossless tier ([lossless]) or another tier. */
    fun record(providerId: String, lossless: Boolean, outcome: Outcome, ms: Long) {
        if (providerId.isBlank() || ms < 0) return
        synchronized(lock) {
            load()
            val list = samples.getOrPut(key(providerId, lossless)) { ArrayDeque() }
            list.addLast(Sample(clock(), ms, outcome))
            while (list.size > MAX_SAMPLES) list.removeFirst()
        }
        _revision.value = _revision.value + 1
        scheduleSave()
    }

    /** The summary of [providerId] at the lossless tiers ([lossless]) or the others. */
    fun summary(providerId: String, lossless: Boolean): Summary {
        val list = synchronized(lock) {
            load()
            fresh(samples[key(providerId, lossless)].orEmpty())
        }
        val (served, unserved) = list.partition { it.outcome in STREAMS }
        return Summary(
            providerId = providerId,
            lossless = lossless,
            samples = list.size,
            served = served.size,
            missing = list.count { it.outcome == Outcome.MISSING },
            failed = list.count { it.outcome == Outcome.FAILED },
            overtaken = list.count { it.outcome == Outcome.OVERTAKEN },
            medianServedMs = median(served.map { it.ms }),
            medianUnservedMs = median(unserved.map { it.ms }),
        )
    }

    /**
     * True when [providerId] had none of the songs it was asked for lately: at least
     * [SILENT_LOOKUPS] of its kept lookups ended with "not found" and none with a stream. Failures
     * do not count, because a lost connection says nothing about the songs a source has.
     */
    fun servesNothing(providerId: String, lossless: Boolean): Boolean {
        val outcomes = synchronized(lock) {
            load()
            fresh(samples[key(providerId, lossless)].orEmpty()).map { it.outcome }
        }
        return outcomes.none { it in STREAMS } && outcomes.count { it == Outcome.MISSING } >= SILENT_LOOKUPS
    }

    /**
     * True when the other sources served at least [PASSED_OVER_SONGS] songs since [providerId] last
     * served one or was needed for one ([noteNeeded]). For a source that is not the first in the
     * order this means that it is not needed: what it prepares ahead of time is never played.
     */
    fun isPassedOver(providerId: String, lossless: Boolean): Boolean = synchronized(lock) {
        load()
        val own = key(providerId, lossless)
        val served = samples.filterKeys { it.endsWith(tierSuffix(lossless)) }
            .mapValues { (_, list) -> fresh(list).filter { it.outcome == Outcome.SERVED }.map { it.atMs } }
        val since = maxOf(served[own]?.maxOrNull() ?: 0L, neededAt[own] ?: 0L)
        served.filterKeys { it != own }.values.sumOf { times -> times.count { it > since } } >= PASSED_OVER_SONGS
    }

    /**
     * Notes that a song was prepared from [providerId] because the sources before it could not serve
     * it. Lookups that go through [record] need no such note.
     */
    fun noteNeeded(providerId: String, lossless: Boolean) {
        synchronized(lock) { neededAt[key(providerId, lossless)] = clock() }
    }

    /** Removes the lookups of [providerId] that ended with "not found"; the others stay. */
    fun forgetRefusals(providerId: String) {
        synchronized(lock) {
            load()
            for (lossless in listOf(true, false)) {
                samples[key(providerId, lossless)]?.removeAll { it.outcome == Outcome.MISSING }
            }
        }
        _revision.value = _revision.value + 1
        scheduleSave()
    }

    /** Removes every sample, for example after the listener resets the recommendations. */
    fun clear() {
        synchronized(lock) {
            load()
            samples.clear()
        }
        _revision.value = _revision.value + 1
        scheduleSave()
    }

    private fun fresh(list: Collection<Sample>): List<Sample> {
        val now = clock()
        return list.filter { now - it.atMs in 0..MAX_AGE_MS }
    }

    private fun key(providerId: String, lossless: Boolean) = providerId + tierSuffix(lossless)

    private fun tierSuffix(lossless: Boolean) = if (lossless) "|L" else "|S"

    private fun load() {
        if (loaded) return
        val source = file?.takeIf { it.isFile }
        if (source == null) {
            loaded = true
            return
        }
        val text = runCatching { source.readText() }.getOrNull() ?: return
        loaded = true
        runCatching {
            val root = JSONObject(text)
            for (name in root.keys()) {
                val array = root.optJSONArray(name) ?: continue
                val list = ArrayDeque<Sample>()
                for (i in 0 until array.length()) {
                    val item = array.optJSONArray(i) ?: continue
                    val outcome = runCatching { Outcome.valueOf(item.optString(2)) }.getOrNull() ?: continue
                    list.addLast(Sample(item.optLong(0), item.optLong(1), outcome))
                }
                if (list.isNotEmpty()) samples[name] = list
            }
        }
    }

    private fun scheduleSave() {
        val target = file ?: return
        if (!saveQueued.compareAndSet(false, true)) return
        writer.execute {
            saveQueued.set(false)
            val text = synchronized(lock) {
                val root = JSONObject()
                for ((name, list) in samples) {
                    val kept = fresh(list)
                    if (kept.isEmpty()) continue
                    root.put(name, JSONArray(kept.map { JSONArray(listOf(it.atMs, it.ms, it.outcome.name)) }))
                }
                root.toString()
            }
            runCatching {
                target.parentFile?.mkdirs()
                val next = File.createTempFile(".state-", ".tmp", target.absoluteFile.parentFile)
            try {
                java.io.FileOutputStream(next).use {
                    it.write((text).toByteArray(Charsets.UTF_8))
                    it.fd.sync()
                }
                java.nio.file.Files.move(next.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                next.delete()
            }
            }
        }
    }

    companion object {
        /** The outcomes with a playable stream. */
        private val STREAMS = setOf(Outcome.SERVED, Outcome.UNUSED)

        /** Samples kept per source and tier class. */
        const val MAX_SAMPLES: Int = 40

        /** Songs a source did not have, without one it had, after which it counts as serving nothing. */
        const val SILENT_LOOKUPS: Int = 30

        /** Songs served by other sources, without one of its own, after which a source counts as not needed. */
        const val PASSED_OVER_SONGS: Int = 30

        /** Samples older than this are no longer used: 30 days. */
        const val MAX_AGE_MS: Long = 30L * 24 * 60 * 60 * 1000

        internal fun median(values: List<Long>): Long? {
            if (values.isEmpty()) return null
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }
    }
}
