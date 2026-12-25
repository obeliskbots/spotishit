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

package com.music.spotui.text;

import java.io.ByteArrayOutputStream;

/**
 * Writes or reads bits, which take the less room the likelier they are.
 *
 * <p>All bits together are one long binary fraction. Each bit narrows the range in which the fraction
 * lies to the part that belongs to it, and a likely bit keeps most of the range. {@link #low} and
 * {@link #high} are the 32 digits of the range that are not settled yet.
 */
abstract class BitCoder {
    /** The entries of the habits that {@link #number} takes. */
    static final int SIZES = 32;

    /** A probability of one half, of {@code 1 << 16}. */
    private static final int EVEN = 1 << 15;
    private static final long DIGITS = 0xffffffffL;

    long low = 0;
    long high = DIGITS;

    /**
     * Codes a bit that is a 1 with a probability of {@code likely / 65536}. A reader ignores
     * {@code bit} and returns the one it finds.
     */
    abstract int code(int bit, int likely);

    /**
     * Codes a number of up to 31 bits: how many bits it has, and those bits. {@code habits} belongs to
     * numbers of one kind and learns how many bits they mostly have.
     */
    final int number(int value, int[] habits) {
        int size = 0;
        while (code(value >>> size == 0 ? 0 : 1, EVEN + habits[size]) == 1) {
            habits[size] += (EVEN - habits[size]) / 16;
            size++;
        }
        habits[size] += (-EVEN - habits[size]) / 16;

        int number = 0;
        for (int i = size - 1; i >= 0; i--) {
            number = number << 1 | code(value >>> i & 1, EVEN);
        }
        return number;
    }

    /** The end of the part of the range that belongs to a 1; the rest belongs to a 0. */
    final long split(int likely) {
        return low + (high - low) * likely / 65536;
    }

    /** Narrows the range to the part of {@code bit}. */
    final void narrow(int bit, long split) {
        if (bit == 1) {
            high = split;
        } else {
            low = split + 1;
        }
    }

    /** Whether both ends of the range share their first byte, which is settled then. */
    final boolean hasSettledByte() {
        return (low ^ high) < 1 << 24;
    }

    final void dropSettledByte() {
        low = low << 8 & DIGITS;
        high = high << 8 & DIGITS | 0xff;
    }

    static final class Writer extends BitCoder {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        @Override
        int code(int bit, int likely) {
            narrow(bit, split(likely));
            while (hasSettledByte()) {
                bytes.write((int) (high >>> 24));
                dropSettledByte();
            }
            return bit;
        }

        /** The written bytes, with a number from the last range at their end. */
        byte[] finish() {
            for (int shift = 24; shift >= 0; shift -= 8) {
                bytes.write((int) (high >>> shift));
            }
            return bytes.toByteArray();
        }
    }

    static final class Reader extends BitCoder {
        private final byte[] bytes;
        private int next;
        /** The 32 digits of the fraction at the place of {@link #low} and {@link #high}. */
        private long digits;

        Reader(byte[] bytes) {
            this.bytes = bytes;
            for (int i = 0; i < 4; i++) {
                digits = digits << 8 | nextByte();
            }
        }

        @Override
        int code(int ignored, int likely) {
            long split = split(likely);
            int bit = digits <= split ? 1 : 0;
            narrow(bit, split);
            while (hasSettledByte()) {
                dropSettledByte();
                digits = digits << 8 & DIGITS | nextByte();
            }
            return bit;
        }

        private int nextByte() {
            return next < bytes.length ? bytes[next++] & 0xff : 0;
        }
    }
}
