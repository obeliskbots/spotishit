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

package com.music.spotui.stream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** The numbers, names and copies that the readers and writers of the tag formats share. */
final class TagBytes {
    private static final int COPY_BUFFER = 64 * 1024;

    private TagBytes() {}

    /** Whether there is a text to write. */
    static boolean present(String text) {
        return text != null && !text.isEmpty();
    }

    /** The bytes of [text], which holds one byte per character, such as the name of a box. */
    static byte[] latin1(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    static String latin1(byte[] data, int at, int length) {
        return new String(data, at, length, StandardCharsets.ISO_8859_1);
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static String utf8(byte[] data, int at, int length) {
        return new String(data, at, length, StandardCharsets.UTF_8);
    }

    /** Adds all of [data] to [out]. Unlike {@code out.write(data)}, this declares no exception. */
    static void add(ByteArrayOutputStream out, byte[] data) {
        out.write(data, 0, data.length);
    }

    /** The unsigned 32-bit number at [at], with its highest byte first. */
    static long uint32(byte[] data, int at) {
        return ((long) (data[at] & 0xFF) << 24)
                | ((data[at + 1] & 0xFF) << 16)
                | ((data[at + 2] & 0xFF) << 8)
                | (data[at + 3] & 0xFF);
    }

    static void putUint32(byte[] data, int at, long value) {
        data[at] = (byte) (value >>> 24);
        data[at + 1] = (byte) (value >>> 16);
        data[at + 2] = (byte) (value >>> 8);
        data[at + 3] = (byte) value;
    }

    static void addUint32(ByteArrayOutputStream out, int value) {
        out.write(value >>> 24);
        out.write(value >>> 16);
        out.write(value >>> 8);
        out.write(value);
    }

    /** The 64-bit number at [at], with its highest byte first. */
    static long int64(byte[] data, int at) {
        return (uint32(data, at) << 32) | uint32(data, at + 4);
    }

    static void putInt64(byte[] data, int at, long value) {
        putUint32(data, at, value >>> 32);
        putUint32(data, at + 4, value & 0xFFFFFFFFL);
    }

    static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int read = 0;
        while (read < length) {
            int count = in.read(data, read, length - read);
            if (count < 0) {
                throw new IOException("Truncated audio file");
            }
            read += count;
        }
        return data;
    }

    /** Copies what is left of [in]. */
    static void copyRest(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[COPY_BUFFER];
        int count;
        while ((count = in.read(buffer)) != -1) {
            out.write(buffer, 0, count);
        }
    }

    /** Copies the [length] bytes of [file] that begin at [offset]. */
    static void copyRange(RandomAccessFile file, long offset, long length, OutputStream out)
            throws IOException {
        byte[] buffer = new byte[COPY_BUFFER];
        file.seek(offset);
        long remaining = length;
        while (remaining > 0) {
            int count = file.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (count < 0) {
                throw new IOException("Truncated audio file");
            }
            out.write(buffer, 0, count);
            remaining -= count;
        }
    }
}
