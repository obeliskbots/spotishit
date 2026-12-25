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

import static com.music.spotui.stream.TagBytes.add;
import static com.music.spotui.stream.TagBytes.latin1;
import static com.music.spotui.stream.TagBytes.present;
import static com.music.spotui.stream.TagBytes.utf8;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lyrics in FLAC files. They are entries of the Vorbis comment, a metadata block with lines such as
 * "LYRICS=…" and "TTML=…". The metadata blocks stand before the audio, which is copied unchanged.
 */
final class FlacLyricsTags {
    private static final String MAGIC = "fLaC";
    private static final String LYRICS = "LYRICS";
    private static final String TTML = "TTML";
    private static final int STREAM_INFO = 0;
    private static final int VORBIS_COMMENT = 4;
    private static final int LAST_BLOCK = 0x80;
    private static final int MAX_BLOCKS = 4096;
    /** The length of a block is stored in 24 bits. */
    private static final int MAX_BLOCK_SIZE = 1 << 24;

    private FlacLyricsTags() {}

    /** A metadata block; [type] is its number in the format. */
    private record Block(int type, byte[] data) {}

    /** What a Vorbis comment holds: the program that wrote the file, and lines "KEY=value". */
    private record Comment(String vendor, List<String> lines) {}

    static void write(File input, File output, String lyrics, String ttml) throws IOException {
        try (InputStream in = new FileInputStream(input);
                OutputStream out = new FileOutputStream(output)) {
            List<Block> blocks = readBlocks(in);
            int position = commentPosition(blocks);
            Comment old =
                    position < 0
                            ? new Comment("Spotishit", List.of())
                            : parse(blocks.get(position).data);
            Block comment = new Block(VORBIS_COMMENT, serialize(withLyrics(old, lyrics, ttml)));
            if (position >= 0) {
                blocks.set(position, comment);
            } else {
                blocks.add(1, comment);
            }
            writeBlocks(blocks, out);
            TagBytes.copyRest(in, out);
        }
    }

    static String[] read(File input) throws IOException {
        try (InputStream in = new FileInputStream(input)) {
            String lyrics = null;
            String ttml = null;
            for (Block block : readBlocks(in)) {
                if (block.type != VORBIS_COMMENT) {
                    continue;
                }
                for (String line : parse(block.data).lines) {
                    int split = line.indexOf('=');
                    if (split < 0) {
                        continue;
                    }
                    switch (key(line)) {
                        case LYRICS -> lyrics = line.substring(split + 1);
                        case TTML -> ttml = line.substring(split + 1);
                        default -> {}
                    }
                }
            }
            return new String[] {lyrics, ttml};
        }
    }

    private static List<Block> readBlocks(InputStream in) throws IOException {
        byte[] magic = TagBytes.readExactly(in, 4);
        if (!latin1(magic, 0, 4).equals(MAGIC)) {
            throw new IOException("Not a FLAC file");
        }
        List<Block> blocks = new ArrayList<>();
        boolean last = false;
        while (!last) {
            byte[] header = TagBytes.readExactly(in, 4);
            last = (header[0] & LAST_BLOCK) != 0;
            int type = header[0] & 0x7F;
            int length =
                    ((header[1] & 0xFF) << 16) | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
            blocks.add(new Block(type, TagBytes.readExactly(in, length)));
            if (blocks.size() > MAX_BLOCKS) {
                throw new IOException("Too many FLAC metadata blocks");
            }
        }
        if (blocks.get(0).type != STREAM_INFO) {
            throw new IOException("FLAC stream info missing");
        }
        return blocks;
    }

    private static void writeBlocks(List<Block> blocks, OutputStream out) throws IOException {
        out.write(latin1(MAGIC));
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            int length = block.data.length;
            boolean last = i == blocks.size() - 1;
            out.write((last ? LAST_BLOCK : 0) | (block.type & 0x7F));
            out.write(length >>> 16);
            out.write(length >>> 8);
            out.write(length);
            out.write(block.data);
        }
    }

    /** The place of the first Vorbis comment, or -1. */
    private static int commentPosition(List<Block> blocks) {
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i).type == VORBIS_COMMENT) {
                return i;
            }
        }
        return -1;
    }

    /** The part of [line] before "=", in upper case. */
    private static String key(String line) {
        int split = line.indexOf('=');
        return (split < 0 ? line : line.substring(0, split)).toUpperCase(Locale.ROOT);
    }

    private static Comment withLyrics(Comment old, String lyrics, String ttml) {
        List<String> lines = new ArrayList<>();
        for (String line : old.lines) {
            String key = key(line);
            if (!key.equals(LYRICS) && !key.equals(TTML)) {
                lines.add(line);
            }
        }
        if (present(lyrics)) {
            lines.add(LYRICS + "=" + lyrics);
        }
        if (present(ttml)) {
            lines.add(TTML + "=" + ttml);
        }
        return new Comment(old.vendor, lines);
    }

    /** Reads a Vorbis comment: the vendor, the number of lines and the lines, each with its size. */
    private static Comment parse(byte[] data) throws IOException {
        int cursor = 0;
        String vendor = text(data, cursor);
        cursor += 4 + int32(data, cursor);
        int count = int32(data, cursor);
        cursor += 4;
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            lines.add(text(data, cursor));
            cursor += 4 + int32(data, cursor);
        }
        return new Comment(vendor, lines);
    }

    private static byte[] serialize(Comment comment) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        addText(out, comment.vendor);
        addInt32(out, comment.lines.size());
        for (String line : comment.lines) {
            addText(out, line);
        }
        if (out.size() >= MAX_BLOCK_SIZE) {
            throw new IOException("Lyrics are too large for a FLAC comment");
        }
        return out.toByteArray();
    }

    /** The text at [at], which is stored as its size and its UTF-8 bytes. */
    private static String text(byte[] data, int at) throws IOException {
        int size = int32(data, at);
        int start = at + 4;
        if (size < 0 || size > data.length - start) {
            throw new IOException("Invalid Vorbis comment");
        }
        return utf8(data, start, size);
    }

    private static void addText(ByteArrayOutputStream out, String text) {
        byte[] bytes = utf8(text);
        addInt32(out, bytes.length);
        add(out, bytes);
    }

    /** The 32-bit number at [at]. Vorbis comments store the lowest byte first. */
    private static int int32(byte[] data, int at) throws IOException {
        if (at + 4 > data.length) {
            throw new IOException("Truncated comment");
        }
        return (data[at] & 0xFF)
                | ((data[at + 1] & 0xFF) << 8)
                | ((data[at + 2] & 0xFF) << 16)
                | ((data[at + 3] & 0xFF) << 24);
    }

    private static void addInt32(ByteArrayOutputStream out, int value) {
        out.write(value);
        out.write(value >>> 8);
        out.write(value >>> 16);
        out.write(value >>> 24);
    }
}
