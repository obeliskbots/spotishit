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
import static com.music.spotui.stream.TagBytes.int64;
import static com.music.spotui.stream.TagBytes.latin1;
import static com.music.spotui.stream.TagBytes.present;
import static com.music.spotui.stream.TagBytes.uint32;
import static com.music.spotui.stream.TagBytes.utf8;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Lyrics in MP4 files. An MP4 file is a row of boxes, each with a size, a name of four letters and
 * a content that may again be a row of boxes. The lyrics are items of the list
 * moov › udta › meta › ilst: "©lyr" holds the text, and a freeform item ("----") named "TTML" the
 * document. Only the movie header ("moov") is written anew; the rest of the file is copied. As the
 * header may change its size, the places of the audio behind it are corrected.
 */
final class Mp4LyricsTags {
    private static final String LYRICS_ITEM = "©lyr";
    private static final String FREEFORM_ITEM = "----";
    private static final String TTML = "TTML";
    private static final String MOVIE = "moov";
    private static final String FRAGMENT = "moof";
    private static final String USER_DATA = "udta";
    private static final String META = "meta";
    private static final String ITEM_LIST = "ilst";
    private static final String HANDLER = "hdlr";

    /** The size and the name in front of every box. */
    private static final int BOX_HEADER = 8;

    private static final int MAX_MOVIE_SIZE = 64 * 1024 * 1024;

    /** The boxes whose content is a row of boxes, as far as this class has to look into them. */
    private static final Set<String> CONTAINERS =
            Set.of(
                    MOVIE, "trak", "mdia", "minf", "stbl", USER_DATA, "edts", "dinf", META,
                    ITEM_LIST, "mvex", FRAGMENT, "traf");

    private Mp4LyricsTags() {}

    /** A box in memory: either [children] or [payload] is set. */
    private static final class Box {
        final String type;
        byte[] payload;
        List<Box> children;
        /** Bytes in front of the children: the version and the flags of a "meta" box. */
        byte[] prefix = new byte[0];

        private Box(String type) {
            this.type = type;
        }

        static Box leaf(String type, byte[] payload) {
            Box box = new Box(type);
            box.payload = payload;
            return box;
        }

        static Box container(String type, List<Box> children) {
            Box box = new Box(type);
            box.children = children;
            return box;
        }

        Box child(String name) {
            if (children != null) {
                for (Box box : children) {
                    if (box.type.equals(name)) {
                        return box;
                    }
                }
            }
            return null;
        }

        int size() {
            long total = BOX_HEADER + prefix.length;
            if (children == null) {
                total += payload.length;
            } else {
                for (Box box : children) {
                    total += box.size();
                }
            }
            if (total > Integer.MAX_VALUE) {
                throw new IllegalStateException("Box too large");
            }
            return (int) total;
        }

        void write(ByteArrayOutputStream out) {
            TagBytes.addUint32(out, size());
            add(out, latin1(type));
            add(out, prefix);
            if (children == null) {
                add(out, payload);
            } else {
                for (Box box : children) {
                    box.write(out);
                }
            }
        }
    }

    /** A box of the outermost row, which stays in the file. */
    private record Section(String type, long offset, long size, int headerSize) {
        long end() {
            return offset + size;
        }
    }

    /** See {@link AudioLyricsTags#skipReason}. */
    static String skipReason(File input) {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            return find(sections(file), FRAGMENT) == null ? null : "fragmented MP4";
        } catch (IOException error) {
            return "MP4 layout not readable (" + error.getMessage() + ")";
        }
    }

    static void write(File input, File output, String lyrics, String ttml) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            List<Section> sections = sections(file);
            Section section = find(sections, MOVIE);
            if (section == null) {
                throw new IOException("MP4 file has no movie header");
            }
            if (find(sections, FRAGMENT) != null) {
                throw new IOException("Fragmented MP4 is not supported");
            }
            Box movie = readMovie(file, section);
            Box list = itemListOrNew(movie);
            list.children = withLyrics(list.children, lyrics, ttml);
            moveChunks(movie, section.end(), movie.size() - section.size);
            ByteArrayOutputStream serialized = new ByteArrayOutputStream(movie.size());
            movie.write(serialized);
            try (OutputStream out = new FileOutputStream(output)) {
                TagBytes.copyRange(file, 0, section.offset, out);
                serialized.writeTo(out);
                TagBytes.copyRange(file, section.end(), file.length() - section.end(), out);
            }
        }
    }

    static String[] read(File input) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            String lyrics = null;
            String ttml = null;
            Section section = find(sections(file), MOVIE);
            Box list = section == null ? null : itemList(readMovie(file, section));
            if (list != null) {
                for (Box item : list.children) {
                    if (item.type.equals(LYRICS_ITEM)) {
                        lyrics = textOf(item);
                    } else if (isTtml(item)) {
                        ttml = textOf(item);
                    }
                }
            }
            return new String[] {lyrics, ttml};
        }
    }

    /** The outermost row of boxes. */
    private static List<Section> sections(RandomAccessFile file) throws IOException {
        List<Section> result = new ArrayList<>();
        long length = file.length();
        long cursor = 0;
        byte[] header = new byte[16];
        while (cursor + BOX_HEADER <= length) {
            file.seek(cursor);
            file.readFully(header, 0, BOX_HEADER);
            long size = uint32(header, 0);
            String type = latin1(header, 4, 4);
            int headerSize = BOX_HEADER;
            if (size == 1) {
                // The size does not fit in 32 bits and follows the name.
                file.readFully(header, 8, 8);
                size = int64(header, 8);
                headerSize = 16;
            } else if (size == 0) {
                size = length - cursor;
            }
            if (size < headerSize || size > length - cursor) {
                throw new IOException("Invalid MP4 layout at " + type);
            }
            result.add(new Section(type, cursor, size, headerSize));
            cursor += size;
        }
        if (result.isEmpty() || !result.get(0).type.equals("ftyp")) {
            throw new IOException("Not an MP4 file");
        }
        return result;
    }

    private static Section find(List<Section> sections, String type) {
        for (Section section : sections) {
            if (section.type.equals(type)) {
                return section;
            }
        }
        return null;
    }

    private static Box readMovie(RandomAccessFile file, Section section) throws IOException {
        if (section.size > MAX_MOVIE_SIZE) {
            throw new IOException("MP4 header too large");
        }
        byte[] data = new byte[(int) section.size];
        file.seek(section.offset);
        file.readFully(data);
        return Box.container(MOVIE, parse(data, section.headerSize, data.length, MOVIE));
    }

    /** Reads the boxes between [start] and [end], which are the content of a box [parent]. */
    private static List<Box> parse(byte[] data, int start, int end, String parent)
            throws IOException {
        List<Box> boxes = new ArrayList<>();
        int cursor = start;
        while (cursor + BOX_HEADER <= end) {
            long size = uint32(data, cursor);
            String type = latin1(data, cursor + 4, 4);
            int headerSize = BOX_HEADER;
            if (size == 1) {
                if (cursor + 16 > end) {
                    throw new IOException("Truncated MP4 box");
                }
                size = int64(data, cursor + 8);
                headerSize = 16;
            } else if (size == 0) {
                size = end - cursor;
            }
            if (size < headerSize || size > end - cursor) {
                throw new IOException("Invalid MP4 box " + type);
            }
            int bodyEnd = (int) (cursor + size);
            boxes.add(parseBody(data, cursor + headerSize, bodyEnd, type, parent));
            cursor = bodyEnd;
        }
        return boxes;
    }

    private static Box parseBody(byte[] data, int start, int end, String type, String parent)
            throws IOException {
        // An item of the list may have the name of a container; its content is kept as it is.
        if (parent.equals(ITEM_LIST) || !CONTAINERS.contains(type)) {
            return Box.leaf(type, Arrays.copyOfRange(data, start, end));
        }
        // A "meta" box begins with its version and flags, except in files of the QuickTime kind.
        boolean versioned =
                type.equals(META)
                        && end - start >= BOX_HEADER
                        && !latin1(data, start + 4, 4).equals(HANDLER);
        int first = versioned ? start + 4 : start;
        Box box = Box.container(type, parse(data, first, end, type));
        box.prefix = Arrays.copyOfRange(data, start, first);
        return box;
    }

    /** The list of items inside [movie], or null. */
    private static Box itemList(Box movie) {
        Box userData = movie.child(USER_DATA);
        Box meta = userData == null ? null : userData.child(META);
        return meta == null ? null : meta.child(ITEM_LIST);
    }

    /** The list of items inside [movie]; what is missing on the way to it is added. */
    private static Box itemListOrNew(Box movie) {
        Box userData = childOrNew(movie, USER_DATA);
        Box meta = userData.child(META);
        if (meta == null) {
            byte[] handler = new byte[25];
            System.arraycopy(latin1("mdirappl"), 0, handler, 8, 8);
            meta = childOrNew(userData, META);
            meta.prefix = new byte[4];
            meta.children.add(Box.leaf(HANDLER, handler));
        }
        return childOrNew(meta, ITEM_LIST);
    }

    private static Box childOrNew(Box parent, String type) {
        Box child = parent.child(type);
        if (child == null) {
            child = Box.container(type, new ArrayList<>());
            parent.children.add(child);
        }
        return child;
    }

    private static List<Box> withLyrics(List<Box> items, String lyrics, String ttml)
            throws IOException {
        List<Box> result = new ArrayList<>();
        for (Box item : items) {
            if (!item.type.equals(LYRICS_ITEM) && !isTtml(item)) {
                result.add(item);
            }
        }
        if (present(lyrics)) {
            result.add(item(LYRICS_ITEM, textData(lyrics)));
        }
        if (present(ttml)) {
            result.add(
                    item(
                            FREEFORM_ITEM,
                            Box.leaf("mean", utf8Behind(4, "com.apple.iTunes")),
                            Box.leaf("name", utf8Behind(4, TTML)),
                            textData(ttml)));
        }
        return result;
    }

    private static Box item(String type, Box... content) {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (Box box : content) {
            box.write(payload);
        }
        return Box.leaf(type, payload.toByteArray());
    }

    /** The value of an item. Its first four bytes say that it is a text in UTF-8. */
    private static Box textData(String text) {
        byte[] payload = utf8Behind(8, text);
        payload[3] = 1;
        return Box.leaf("data", payload);
    }

    /** The bytes of [text] behind [zeros] zeros, which stand for the version, flags and language. */
    private static byte[] utf8Behind(int zeros, String text) {
        byte[] value = utf8(text);
        byte[] result = new byte[zeros + value.length];
        System.arraycopy(value, 0, result, zeros, value.length);
        return result;
    }

    private static boolean isTtml(Box item) throws IOException {
        return item.type.equals(FREEFORM_ITEM)
                && TTML.equalsIgnoreCase(textIn(item, "name", 4));
    }

    private static String textOf(Box item) throws IOException {
        return textIn(item, "data", 8);
    }

    /** The text of the first box [type] in [item], which begins after [skip] bytes; else null. */
    private static String textIn(Box item, String type, int skip) throws IOException {
        for (Box box : parse(item.payload, 0, item.payload.length, item.type)) {
            if (box.type.equals(type) && box.payload.length >= skip) {
                return utf8(box.payload, skip, box.payload.length - skip);
            }
        }
        return null;
    }

    /**
     * Adds [delta] to the places of all chunks of audio at or behind [boundary]. The tables "stco"
     * and "co64" hold them in 32 and 64 bits, after the version and the number of entries.
     */
    private static void moveChunks(Box box, long boundary, long delta) throws IOException {
        if (box.children != null) {
            for (Box child : box.children) {
                moveChunks(child, boundary, delta);
            }
            return;
        }
        boolean narrow = box.type.equals("stco");
        if (!narrow && !box.type.equals("co64")) {
            return;
        }
        byte[] table = box.payload;
        int width = narrow ? 4 : 8;
        long count = table.length < 8 ? 0 : uint32(table, 4);
        if (table.length < 8 + count * width) {
            throw new IOException("Invalid MP4 box " + box.type);
        }
        for (int i = 0; i < count; i++) {
            int at = 8 + i * width;
            long place = narrow ? uint32(table, at) : int64(table, at);
            if (place < boundary) {
                continue;
            }
            if (narrow) {
                TagBytes.putUint32(table, at, checked32(place + delta));
            } else {
                TagBytes.putInt64(table, at, place + delta);
            }
        }
    }

    private static long checked32(long place) {
        if (place < 0 || place > 0xFFFFFFFFL) {
            throw new IllegalStateException("Chunk offset overflow");
        }
        return place;
    }
}
