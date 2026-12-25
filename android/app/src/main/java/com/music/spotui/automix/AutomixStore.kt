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

package com.music.spotui.automix

import android.content.Context
import android.util.Log
import com.music.spotui.threads.Workers
import java.io.File
import java.security.MessageDigest

/**
 * Keeps the song shapes Automix has learned, in memory and as small JSON files under
 * `files/automix`. All file work runs on one low-priority thread. At most [MAX_FILES] songs are
 * kept; the least recently updated ones are removed first.
 */
object AutomixStore {
    private const val TAG = "SpotishitAutomix"
    private const val DIRECTORY = "automix"
    const val MAX_FILES = 600
    private const val MEMORY = 48
    private val LOADING = Any()
    private val MISSING = Any()

    @Volatile private var app: Context? = null
    private val worker = Workers.single("Spotishit-automix", Thread.MIN_PRIORITY)
    private val memory = object : LinkedHashMap<String, Any>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>?) = size > MEMORY
    }
    private var writes = 0

    fun attach(context: Context) {
        if (app == null) app = context.applicationContext
    }

    /** Returns the learned shape of [key] if it is in memory; otherwise starts loading it and returns null. */
    fun get(key: String?): TrackShape? {
        if (key == null) return null
        synchronized(memory) {
            when (val value = memory[key]) {
                is TrackShape -> return value
                LOADING, MISSING -> return null
                else -> memory[key] = LOADING
            }
        }
        worker.execute {
            val shape = read(key)
            synchronized(memory) { if (memory[key] === LOADING) memory[key] = shape ?: MISSING }
        }
        return null
    }

    /** Adds a finished run of measurements to the song's shape. Called from the playback thread. */
    @JvmStatic
    fun offer(run: AutomixMeter.Run) {
        if (app == null) return
        worker.execute {
            try {
                val old = synchronized(memory) { memory[run.track] as? TrackShape } ?: read(run.track)
                val shape = TrackShape.merge(old, run, System.currentTimeMillis()) ?: return@execute
                if (shape === old) return@execute
                write(shape)
                synchronized(memory) { memory[run.track] = shape }
                Log.i(
                    TAG,
                    "learned from=${run.startMs} ms steps=${run.hops} tail=${shape.tail.size}" +
                        (if (shape.tailComplete) " complete" else "") +
                        " head=${shape.head.size} bpm=${"%.1f".format(shape.bpm)} conf=${"%.2f".format(shape.bpmConfidence)}",
                )
            } catch (error: Throwable) {
                Log.w(TAG, "could not keep a measurement: ${error.javaClass.simpleName}")
            }
        }
    }

    /** Removes everything Automix has learned. */
    fun clear(context: Context) {
        worker.execute {
            synchronized(memory) { memory.clear() }
            File(context.filesDir, DIRECTORY).listFiles()?.forEach { it.delete() }
        }
    }

    /** Number of songs Automix has learned. */
    fun count(context: Context): Int = File(context.filesDir, DIRECTORY).list()?.size ?: 0

    private fun file(key: String): File? {
        val context = app ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val name = digest.take(16).joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, DIRECTORY), "$name.json")
    }

    private fun read(key: String): TrackShape? {
        val file = file(key) ?: return null
        if (!file.isFile) return null
        val shape = runCatching { TrackShape.parse(file.readText()) }.getOrNull()
        return shape?.takeIf { it.key == key }
    }

    private fun write(shape: TrackShape) {
        val file = file(shape.key) ?: return
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(shape.json())
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
        if (++writes % 25 == 1) prune(file.parentFile)
    }

    private fun prune(directory: File?) {
        val files = directory?.listFiles { f -> f.name.endsWith(".json") } ?: return
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach { it.delete() }
    }
}
