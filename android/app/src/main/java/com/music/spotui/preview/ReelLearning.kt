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
package com.music.spotui.preview

import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Online logistic regression trained with FTRL-Proximal, as described by McMahan et al. in
 * "Ad Click Prediction: a View from the Trenches" (KDD 2013).
 *
 * Features are strings hashed into a fixed table of [1 shl bits] slots, so memory stays constant
 * however many artists and genres the listener meets. Each slot keeps two floats (the FTRL `z` and
 * `n` accumulators); the weight is derived from them when needed. Labels are soft values from 0
 * to 1 (how much the listener engaged with a song), and a fixed prior [offset] is added to the
 * margin, so the model only has to learn what differs from that prior.
 */
class FtrlModel(
    val bits: Int = 14,
    private val alpha: Double = 0.5,
    private val beta: Double = 1.0,
    private val l1: Double = 0.05,
    private val l2: Double = 0.5,
) {
    private val mask = (1 shl bits) - 1
    private val z = FloatArray(1 shl bits)
    private val n = FloatArray(1 shl bits)

    /** Number of updates since the model was created or loaded. */
    var updates: Int = 0
        private set

    /** A sparse feature vector: the hashed slot of each feature and its value. */
    class Features(capacity: Int = 16) {
        internal var slots = IntArray(capacity)
        internal var values = DoubleArray(capacity)
        internal var size = 0

        /** Adds the feature named [name] with [value]; a value of zero adds nothing. */
        fun add(name: String, value: Double = 1.0): Features {
            if (value == 0.0 || name.isEmpty()) return this
            if (size == slots.size) {
                slots = slots.copyOf(size * 2)
                values = values.copyOf(size * 2)
            }
            slots[size] = hash(name)
            values[size] = value
            size++
            return this
        }

        /** The number of features added. */
        val count: Int get() = size
    }

    /** The current weight of [slot], derived from its accumulators. */
    private fun weight(slot: Int): Double {
        val zi = z[slot].toDouble()
        if (abs(zi) <= l1) return 0.0
        val sign = if (zi < 0) -1.0 else 1.0
        return -(zi - sign * l1) / ((beta + sqrt(n[slot].toDouble())) / alpha + l2)
    }

    /** The learned part of the margin for [features]. */
    fun margin(features: Features): Double {
        var sum = 0.0
        for (i in 0 until features.size) sum += weight(features.slots[i] and mask) * features.values[i]
        return sum
    }

    /** The predicted engagement for [features] given the prior [offset], from 0 to 1. */
    fun predict(features: Features, offset: Double = 0.0): Double = sigmoid(offset + margin(features))

    /** Learns from one outcome: [label] is the observed engagement from 0 to 1. */
    fun update(features: Features, label: Double, offset: Double = 0.0) {
        val p = predict(features, offset)
        val g = p - label.coerceIn(0.0, 1.0)
        for (i in 0 until features.size) {
            val slot = features.slots[i] and mask
            val gi = g * features.values[i]
            val ni = n[slot].toDouble()
            val sigma = (sqrt(ni + gi * gi) - sqrt(ni)) / alpha
            z[slot] = (z[slot] + gi - sigma * weight(slot)).toFloat()
            n[slot] = (ni + gi * gi).toFloat()
        }
        updates++
    }

    /** Writes the accumulators to [out]. */
    fun write(out: DataOutputStream) {
        out.writeInt(MAGIC)
        out.writeInt(bits)
        out.writeInt(updates)
        for (i in z.indices) {
            out.writeFloat(z[i])
            out.writeFloat(n[i])
        }
    }

    /** Reads accumulators written by [write]; returns false and keeps the model empty when they do not fit. */
    fun read(input: DataInputStream): Boolean {
        if (input.readInt() != MAGIC || input.readInt() != bits) return false
        updates = input.readInt()
        for (i in z.indices) {
            z[i] = input.readFloat()
            n[i] = input.readFloat()
        }
        return true
    }

    companion object {
        private const val MAGIC = 0x52454c31

        /** The logistic function, kept away from overflow. */
        fun sigmoid(x: Double): Double = 1.0 / (1.0 + exp(-x.coerceIn(-30.0, 30.0)))

        /** A well mixed hash of [name] (the MurmurHash3 finaliser applied to the string hash). */
        fun hash(name: String): Int {
            var h = name.hashCode()
            h = h xor (h ushr 16)
            h *= -0x7a143595
            h = h xor (h ushr 13)
            h *= -0x3d4d51cb
            h = h xor (h ushr 16)
            return h
        }
    }
}

/**
 * Beta-Bernoulli arms for Thompson sampling with forgetting (discounted Thompson sampling, as in
 * Raj and Kalyani, "Taming Non-stationary Bandits", 2017). Each arm keeps a Beta posterior over
 * how much the listener engages with the songs it proposes. Every reward pulls all arms a little
 * back towards their prior, so the sampler follows a taste that changes within a session.
 *
 * Arms are keyed by strings and kept in least-recently-used order up to [capacity].
 */
class BetaArms(private val capacity: Int = 96, private val discount: Double = 0.98) {
    private class Arm(var a: Double, var b: Double, val priorA: Double, val priorB: Double)

    private val arms = object : LinkedHashMap<String, Arm>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Arm>): Boolean = size > capacity
    }

    /** Creates the arm [key] with the prior Beta([a], [b]) unless it exists. */
    fun ensure(key: String, a: Double, b: Double) {
        if (key !in arms) arms[key] = Arm(a, b, a, b)
    }

    /** True when the arm [key] exists. */
    operator fun contains(key: String): Boolean = key in arms

    /** Adds the outcome [reward] (0 to 1) to the arm [key] after discounting every arm. */
    fun reward(key: String, reward: Double) {
        val arm = arms[key] ?: return
        for (other in arms.values) {
            other.a = other.priorA + (other.a - other.priorA) * discount
            other.b = other.priorB + (other.b - other.priorB) * discount
        }
        val r = reward.coerceIn(0.0, 1.0)
        arm.a += r
        arm.b += 1.0 - r
    }

    /** A draw from the posterior of the arm [key]; an unknown arm draws from Beta(1, 1). */
    fun sample(key: String, random: Random): Double {
        val arm = arms[key]
        return betaSample(arm?.a ?: 1.0, arm?.b ?: 1.0, random)
    }

    /** The posterior mean of the arm [key], or 0.5 when it is unknown. */
    fun mean(key: String): Double {
        val arm = arms[key] ?: return 0.5
        return arm.a / (arm.a + arm.b)
    }

    /** The evidence the arm [key] holds beyond its prior. */
    fun evidence(key: String): Double {
        val arm = arms[key] ?: return 0.0
        return max(0.0, arm.a + arm.b - arm.priorA - arm.priorB)
    }

    /** The arms as JSON, oldest first. */
    fun toJson(): JSONArray = JSONArray().also { out ->
        arms.forEach { (key, arm) ->
            out.put(JSONArray().put(key).put(round(arm.a)).put(round(arm.b)).put(round(arm.priorA)).put(round(arm.priorB)))
        }
    }

    /** Restores arms written by [toJson]. */
    fun load(json: JSONArray?) {
        if (json == null) return
        for (i in 0 until json.length()) {
            val row = json.optJSONArray(i) ?: continue
            val key = row.optString(0)
            if (key.isEmpty()) continue
            val pa = row.optDouble(3, 1.0).coerceAtLeast(0.1)
            val pb = row.optDouble(4, 1.0).coerceAtLeast(0.1)
            arms[key] = Arm(row.optDouble(1, pa).coerceAtLeast(0.1), row.optDouble(2, pb).coerceAtLeast(0.1), pa, pb)
        }
    }

    /** Moves every arm part of the way back to its prior, for evidence that has aged by [factor] (0 to 1). */
    fun age(factor: Double) {
        val keep = factor.coerceIn(0.0, 1.0)
        for (arm in arms.values) {
            arm.a = arm.priorA + (arm.a - arm.priorA) * keep
            arm.b = arm.priorB + (arm.b - arm.priorB) * keep
        }
    }

    companion object {
        private fun round(v: Double) = Math.round(v * 1000) / 1000.0

        /** A draw from Beta([a], [b]) through two Gamma draws. */
        fun betaSample(a: Double, b: Double, random: Random): Double {
            val x = gamma(a, random)
            val y = gamma(b, random)
            return if (x + y <= 0.0) 0.5 else x / (x + y)
        }

        /** A draw from Gamma([shape], 1) by the method of Marsaglia and Tsang (2000). */
        fun gamma(shape: Double, random: Random): Double {
            if (shape < 1.0) {
                val u = max(random.nextDouble(), 1e-12)
                return gamma(shape + 1.0, random) * Math.pow(u, 1.0 / shape)
            }
            val d = shape - 1.0 / 3.0
            val c = 1.0 / sqrt(9.0 * d)
            while (true) {
                val x = random.nextGaussian()
                var v = 1.0 + c * x
                if (v <= 0.0) continue
                v = v * v * v
                val u = random.nextDouble()
                if (u < 1.0 - 0.0331 * x * x * x * x) return d * v
                if (ln(max(u, 1e-300)) < 0.5 * x * x + d * (1.0 - v + ln(v))) return d * v
            }
        }
    }
}

/**
 * A slowly forgetting score per key (artist or genre) for the current session: positive after
 * likes and long listens, negative after fast skips. Every new observation shrinks all scores by
 * [decay], so the feed follows what the listener does now.
 */
class SessionAffinity(private val decay: Double = 0.93, private val capacity: Int = 400) {
    private val scores = HashMap<String, Double>()

    /** Adds [delta] to [key] after shrinking every score. */
    fun add(key: String, delta: Double) {
        if (key.isEmpty()) return
        shrink()
        scores[key] = ((scores[key] ?: 0.0) + delta).coerceIn(-1.5, 1.5)
        if (scores.size > capacity) {
            scores.entries.sortedBy { abs(it.value) }.take(scores.size - capacity).forEach { scores.remove(it.key) }
        }
    }

    /** Adds [delta] to [key] without shrinking the others, for a second key of the same observation. */
    fun nudge(key: String, delta: Double) {
        if (key.isEmpty()) return
        scores[key] = ((scores[key] ?: 0.0) + delta).coerceIn(-1.5, 1.5)
    }

    private fun shrink() {
        val it = scores.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val v = e.value * decay
            if (abs(v) < 0.01) it.remove() else e.setValue(v)
        }
    }

    /** The score of [key], from about -1 to 1. */
    operator fun get(key: String): Double = (scores[key] ?: 0.0).let { min(1.0, max(-1.0, it)) }

    /** The scores as JSON. */
    fun toJson(): JSONObject = JSONObject().also { out -> scores.forEach { (k, v) -> out.put(k, Math.round(v * 1000) / 1000.0) } }

    /** Restores scores written by [toJson], shrunk by [keep] for the time that has passed. */
    fun load(json: JSONObject?, keep: Double) {
        if (json == null) return
        for (key in json.keys()) {
            val v = json.optDouble(key, 0.0) * keep
            if (abs(v) >= 0.01) scores[key] = v
        }
    }
}
