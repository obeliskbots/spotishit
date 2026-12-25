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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Lyrics in MP3 files. They are frames of the ID3 tag at the start of the file: "USLT" holds the
 * text, and a "TXXX" frame with the description "TTML" the document. Tags of the versions 2.3 and
 * 2.4 are read; a file without a tag gets one of version 2.3. The audio is copied unchanged.
 */
final class Id3LyricsTags {
    private static final String MAGIC = "ID3";
    private static final String LYRICS_FRAME = "USLT";
    private static final String TEXT_FRAME = "TXXX";
    private static final String TTML = "TTML";
    /** The size of the header of the tag, and of the header of each frame. */
    private static final int HEADER = 10;
    /** Empty space after the frames, so that a small change does not have to move the audio. */
    private static final int PADDING = 1024;
    /** The size of a tag is stored in 28 bits. */
    private static final int MAX_TAG_SIZE = 1 << 28;

    private static final int UTF_16_WITH_ORDER_MARK = 1;
    private static final int UTF_16_BIG_ENDIAN = 2;
    private static final int UTF_8 = 3;

    private Id3LyricsTags() {}

    private record Frame(String id, byte[] flags, byte[] data) {}

    /**
     * The frames of a tag.
     *
     * @param version 3 for ID3v2.3, 4 for ID3v2.4
     * @param audioOffset where the audio begins, behind the tag
     */
    private record Tag(int version, long audioOffset, List<Frame> frames) {}

    /** A described text of a "TXXX" frame. */
    private record DescribedText(String description, String text) {}

    static void write(File input, File output, String lyrics, String ttml) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            Tag tag = parse(file);
            ByteArrayOutputStream body = serialize(tag.version, withLyrics(tag, lyrics, ttml));
            try (OutputStream out = new FileOutputStream(output)) {
                out.write(latin1(MAGIC));
                out.write(new byte[] {(byte) tag.version, 0, 0});
                out.write(syncsafe(body.size()));
                body.writeTo(out);
                TagBytes.copyRange(file, tag.audioOffset, file.length() - tag.audioOffset, out);
            }
        }
    }

    static String[] read(File input) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            String lyrics = null;
            String ttml = null;
            for (Frame frame : parse(file).frames) {
                if (frame.id.equals(LYRICS_FRAME)) {
                    lyrics = lyricsOf(frame);
                } else if (isTtml(frame)) {
                    ttml = describedText(frame).text;
                }
            }
            return new String[] {lyrics, ttml};
        }
    }

    private static Tag parse(RandomAccessFile file) throws IOException {
        if (file.length() < HEADER) {
            throw new IOException("MP3 file too small");
        }
        byte[] header = new byte[HEADER];
        file.seek(0);
        file.readFully(header);
        if (!latin1(header, 0, 3).equals(MAGIC)) {
            return new Tag(3, 0, List.of());
        }
        int version = header[3];
        if (version != 3 && version != 4) {
            throw new IOException("Unsupported ID3 version 2." + version);
        }
        // Bits for changed bytes ("unsynchronisation"), an extended header and a footer.
        if ((header[5] & (0x80 | 0x40 | 0x10)) != 0) {
            throw new IOException("Unsupported ID3 layout");
        }
        int size = syncsafe(header, 6);
        long audioOffset = (long) HEADER + size;
        if (audioOffset > file.length()) {
            throw new IOException("Truncated ID3 tag");
        }
        byte[] body = new byte[size];
        file.readFully(body);
        return new Tag(version, audioOffset, frames(body, version));
    }

    private static List<Frame> frames(byte[] body, int version) throws IOException {
        List<Frame> frames = new ArrayList<>();
        int cursor = 0;
        // A zero where the next name would stand is the padding at the end of the tag.
        while (cursor + HEADER <= body.length && body[cursor] != 0) {
            String id = latin1(body, cursor, 4);
            int length =
                    version == 4
                            ? syncsafe(body, cursor + 4)
                            : (int) TagBytes.uint32(body, cursor + 4);
            int start = cursor + HEADER;
            if (length < 0 || length > body.length - start || !id.matches("[A-Z0-9]{4}")) {
                throw new IOException("Invalid ID3 frame");
            }
            byte[] flags = Arrays.copyOfRange(body, cursor + 8, start);
            frames.add(new Frame(id, flags, Arrays.copyOfRange(body, start, start + length)));
            cursor = start + length;
        }
        return frames;
    }

    private static List<Frame> withLyrics(Tag tag, String lyrics, String ttml) {
        List<Frame> frames = new ArrayList<>();
        for (Frame frame : tag.frames) {
            if (!frame.id.equals(LYRICS_FRAME) && !isTtml(frame)) {
                frames.add(frame);
            }
        }
        if (present(lyrics)) {
            frames.add(textFrame(LYRICS_FRAME, "eng", "", lyrics, tag.version));
        }
        if (present(ttml)) {
            frames.add(textFrame(TEXT_FRAME, "", TTML, ttml, tag.version));
        }
        return frames;
    }

    /** A frame with a description and a text; [language] is empty where the frame has none. */
    private static Frame textFrame(
            String id, String language, String description, String text, int version) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(version == 4 ? UTF_8 : UTF_16_WITH_ORDER_MARK);
        add(data, latin1(language));
        add(data, encoded(description, version));
        add(data, new byte[version == 4 ? 1 : 2]);
        add(data, encoded(text, version));
        return new Frame(id, new byte[2], data.toByteArray());
    }

    private static ByteArrayOutputStream serialize(int version, List<Frame> frames)
            throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Frame frame : frames) {
            add(body, latin1(frame.id));
            if (version == 4) {
                add(body, syncsafe(frame.data.length));
            } else {
                TagBytes.addUint32(body, frame.data.length);
            }
            add(body, frame.flags);
            add(body, frame.data);
        }
        add(body, new byte[PADDING]);
        if (body.size() >= MAX_TAG_SIZE) {
            throw new IOException("ID3 tag too large");
        }
        return body;
    }

    private static boolean isTtml(Frame frame) {
        return frame.id.equals(TEXT_FRAME)
                && TTML.equalsIgnoreCase(describedText(frame).description);
    }

    /** Reads a frame made of the encoding, a description and the text. */
    private static DescribedText describedText(Frame frame) {
        if (frame.data.length < 1) {
            return new DescribedText("", "");
        }
        int encoding = frame.data[0];
        int end = terminator(frame.data, 1, encoding);
        return new DescribedText(
                decoded(frame.data, 1, end, encoding), textAfter(frame.data, end, encoding));
    }

    /** Reads a frame made of the encoding, a language of three letters, a description and text. */
    private static String lyricsOf(Frame frame) {
        if (frame.data.length < 4) {
            return "";
        }
        int encoding = frame.data[0];
        return textAfter(frame.data, terminator(frame.data, 4, encoding), encoding);
    }

    /** The text behind the terminator at [end], up to the end of the frame. */
    private static String textAfter(byte[] data, int end, int encoding) {
        int start = Math.min(data.length, end + (isWide(encoding) ? 2 : 1));
        return decoded(data, start, data.length, encoding);
    }

    /** Whether a character of [encoding] takes two bytes, and so does the zero after a text. */
    private static boolean isWide(int encoding) {
        return encoding == UTF_16_WITH_ORDER_MARK || encoding == UTF_16_BIG_ENDIAN;
    }

    /** The place of the zero that ends the text beginning at [start]. */
    private static int terminator(byte[] data, int start, int encoding) {
        if (isWide(encoding)) {
            for (int i = start; i + 1 < data.length; i += 2) {
                if (data[i] == 0 && data[i + 1] == 0) {
                    return i;
                }
            }
            return data.length;
        }
        for (int i = start; i < data.length; i++) {
            if (data[i] == 0) {
                return i;
            }
        }
        return data.length;
    }

    private static String decoded(byte[] data, int start, int end, int encoding) {
        if (end <= start) {
            return "";
        }
        Charset charset =
                switch (encoding) {
                    case UTF_16_WITH_ORDER_MARK -> StandardCharsets.UTF_16;
                    case UTF_16_BIG_ENDIAN -> StandardCharsets.UTF_16BE;
                    case UTF_8 -> StandardCharsets.UTF_8;
                    default -> StandardCharsets.ISO_8859_1;
                };
        return new String(data, start, end - start, charset);
    }

    /** The text as version 2.4 stores it (UTF-8) or version 2.3 (UTF-16 with a byte order mark). */
    private static byte[] encoded(String text, int version) {
        if (version == 4) {
            return TagBytes.utf8(text);
        }
        byte[] body = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] result = new byte[body.length + 2];
        result[0] = (byte) 0xFF;
        result[1] = (byte) 0xFE;
        System.arraycopy(body, 0, result, 2, body.length);
        return result;
    }

    /** A size of 28 bits in four bytes of which the highest bit is always zero. */
    private static byte[] syncsafe(int value) {
        return new byte[] {
            (byte) ((value >>> 21) & 0x7F),
            (byte) ((value >>> 14) & 0x7F),
            (byte) ((value >>> 7) & 0x7F),
            (byte) (value & 0x7F)
        };
    }

    private static int syncsafe(byte[] data, int at) {
        return ((data[at] & 0x7F) << 21)
                | ((data[at + 1] & 0x7F) << 14)
                | ((data[at + 2] & 0x7F) << 7)
                | (data[at + 3] & 0x7F);
    }
}
