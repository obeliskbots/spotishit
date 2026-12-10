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
package com.music.spotui.plugin.host.bundle

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Pure-Kotlin RFC 8032 Ed25519 signature verifier.
 *
 * Android's JCA provider added Ed25519 support in API 33, while Spotishit supports API 29+.
 * Implementing RFC 8032 verification directly guarantees identical cryptographic validation
 * across API 29..36 and JVM unit tests without external native dependencies.
 */
object Ed25519Verifier {

    private val TWO = BigInteger.valueOf(2)
    private val Q = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D = BigInteger.valueOf(-121665)
        .multiply(inv(BigInteger.valueOf(121666)))
        .mod(Q)
    private val I = TWO.modPow(Q.subtract(BigInteger.ONE).shiftRight(2), Q)
    private val BY = BigInteger.valueOf(4).multiply(inv(BigInteger.valueOf(5))).mod(Q)
    private val BX = recoverX(BY, false)!!
    private val B = Point(BX, BY)

    private data class Point(val x: BigInteger, val y: BigInteger)

    /**
     * Verifies a 64-byte Ed25519 [signature] over [message] using a 32-byte [publicKey].
     */
    fun verify(message: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean {
        if (signature.size != 64 || publicKey.size != 32) return false
        val rBytes = signature.copyOfRange(0, 32)
        val sBytes = signature.copyOfRange(32, 64)

        val s = decodeLittleEndian(sBytes)
        if (s >= L) return false

        val rPoint = decodePoint(rBytes) ?: return false
        val aPoint = decodePoint(publicKey) ?: return false

        val digest = MessageDigest.getInstance("SHA-512").apply {
            update(rBytes)
            update(publicKey)
            update(message)
        }.digest()
        val k = decodeLittleEndian(digest).mod(L)

        val left = scalarMult(B, s)
        val right = edwardsAdd(rPoint, scalarMult(aPoint, k))
        return left == right
    }

    /** Decodes a hexadecimal string into raw bytes, or returns `null` if malformed. */
    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length % 2 != 0 || clean.isEmpty()) return null
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun inv(x: BigInteger): BigInteger = x.mod(Q).modPow(Q.subtract(TWO), Q)

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val reversed = ByteArray(bytes.size)
        for (i in bytes.indices) {
            reversed[bytes.size - 1 - i] = bytes[i]
        }
        return BigInteger(1, reversed)
    }

    private fun decodePoint(bytes: ByteArray): Point? {
        if (bytes.size != 32) return null
        val copy = bytes.copyOf()
        val xSign = (copy[31].toInt() and 0x80) != 0
        copy[31] = (copy[31].toInt() and 0x7F).toByte()
        val y = decodeLittleEndian(copy)
        if (y >= Q) return null
        val x = recoverX(y, xSign) ?: return null
        val point = Point(x, y)
        return if (isOnCurve(point)) point else null
    }

    private fun recoverX(y: BigInteger, xSign: Boolean): BigInteger? {
        val y2 = y.multiply(y).mod(Q)
        val u = y2.subtract(BigInteger.ONE).mod(Q)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(Q)
        if (v == BigInteger.ZERO) return null
        val xx = u.multiply(inv(v)).mod(Q)
        var x = xx.modPow(Q.add(BigInteger.valueOf(3)).shiftRight(3), Q)
        if (x.multiply(x).subtract(xx).mod(Q) != BigInteger.ZERO) {
            x = x.multiply(I).mod(Q)
        }
        if (x.multiply(x).subtract(xx).mod(Q) != BigInteger.ZERO) {
            return null
        }
        if (x == BigInteger.ZERO && xSign) return null
        if (x.testBit(0) != xSign) {
            x = Q.subtract(x)
        }
        return x
    }

    private fun isOnCurve(p: Point): Boolean {
        val x2 = p.x.multiply(p.x).mod(Q)
        val y2 = p.y.multiply(p.y).mod(Q)
        val lhs = y2.subtract(x2).mod(Q)
        val rhs = BigInteger.ONE.add(D.multiply(x2).mod(Q).multiply(y2).mod(Q)).mod(Q)
        return lhs == rhs
    }

    private fun edwardsAdd(p: Point, q: Point): Point {
        val x1y2 = p.x.multiply(q.y).mod(Q)
        val y1x2 = p.y.multiply(q.x).mod(Q)
        val y1y2 = p.y.multiply(q.y).mod(Q)
        val x1x2 = p.x.multiply(q.x).mod(Q)
        val dx1x2y1y2 = D.multiply(x1x2).mod(Q).multiply(y1y2).mod(Q)

        val x3 = x1y2.add(y1x2).multiply(inv(BigInteger.ONE.add(dx1x2y1y2))).mod(Q)
        val y3 = y1y2.add(x1x2).multiply(inv(BigInteger.ONE.subtract(dx1x2y1y2))).mod(Q)
        return Point(x3, y3)
    }

    private fun scalarMult(point: Point, scalar: BigInteger): Point {
        var result = Point(BigInteger.ZERO, BigInteger.ONE)
        var addend = point
        var e = scalar
        while (e > BigInteger.ZERO) {
            if (e.testBit(0)) {
                result = edwardsAdd(result, addend)
            }
            addend = edwardsAdd(addend, addend)
            e = e.shiftRight(1)
        }
        return result
    }
}
