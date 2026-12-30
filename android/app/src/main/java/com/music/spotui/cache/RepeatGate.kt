package com.music.spotui.cache

/** Lets work for one [claim] key start once within [gapNanos]. */
internal class RepeatGate(private val gapNanos: Long, private val clock: () -> Long = System::nanoTime) {
    private var lastKey = 0L
    private var lastAt: Long? = null

    @Synchronized
    fun claim(key: Long): Boolean {
        val now = clock()
        val at = lastAt
        if (at != null && key == lastKey && now - at < gapNanos) return false
        lastKey = key
        lastAt = now
        return true
    }
}
