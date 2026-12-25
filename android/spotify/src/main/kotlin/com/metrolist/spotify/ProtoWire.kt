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

package com.metrolist.spotify

/** Writes the few Protobuf messages the clients in this module send, without a Protobuf runtime. */
internal class ProtoWriter {
    private val out = java.io.ByteArrayOutputStream()

    fun varint(value: Long): ProtoWriter = apply {
        var v = value
        while (true) {
            val bits = (v and 0x7F).toInt()
            v = v ushr 7
            if (v != 0L) out.write(bits or 0x80) else { out.write(bits); break }
        }
    }

    /** Writes [value] as the number field [field]. */
    fun varint(field: Int, value: Long): ProtoWriter = varint((field shl 3).toLong()).varint(value)

    /** Writes [value] as the length-delimited field [field]. */
    fun bytes(field: Int, value: ByteArray): ProtoWriter = apply {
        varint(((field shl 3) or 2).toLong())
        varint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String): ProtoWriter = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Reads a Protobuf message field by field. Truncated input ends the message instead of failing. */
internal class ProtoReader(private val data: ByteArray) {
    private var pos = 0

    /** The number of the field [next] stopped at. */
    var field = 0
        private set
    private var wire = 0

    /** Moves to the next field; false at the end of the message. Every field must be read or [skip]ped. */
    fun next(): Boolean {
        if (pos >= data.size) return false
        val tag = varint()
        field = (tag ushr 3).toInt()
        wire = (tag and 7).toInt()
        return field > 0
    }

    /** True when the current field holds bytes: a string or a nested message. */
    val isBytes: Boolean get() = wire == 2

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (pos < data.size && shift < 64) {
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
        }
        return result
    }

    fun bytes(): ByteArray {
        val length = varint().coerceIn(0L, (data.size - pos).toLong()).toInt()
        return data.copyOfRange(pos, pos + length).also { pos += length }
    }

    fun string(): String = String(bytes(), Charsets.UTF_8)

    /** Passes over the current field's value. */
    fun skip() {
        when (wire) {
            0 -> varint()
            1 -> pos += 8
            2 -> bytes()
            5 -> pos += 4
            else -> pos = data.size
        }
    }
}
