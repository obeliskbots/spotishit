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
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Framework component for audio lyrics tags. */
public final class AudioLyricsTags {
    private static final String LYRIC = "©lyr";
    private static final int MAX_MOOV = 64 * 1024 * 1024;

    private AudioLyricsTags() { }

    public static boolean supported(String extension) {
        String value = normalize(extension);
        return value.equals(".m4a") || value.equals(".mp4") || value.equals(".flac") || value.equals(".mp3");
    }

    /**
     * Returns a short reason when [input] should be left without lyrics tags, or null when the
     * lyrics step may run. The MP4 writer rewrites only the movie header, so a fragmented MP4 (one
     * with movie fragments) is skipped. An MP4 whose top-level layout cannot be read is skipped as
     * well, and the parser's message is returned as the reason. Other formats return null here and
     * are checked by their writers.
     */
    public static String skipReason(File input, String extension) {
        String value = normalize(extension);
        if (!value.equals(".m4a") && !value.equals(".mp4")) return null;
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            for (Top top : topLevel(file)) {
                if (top.type.equals("moof")) return "fragmented MP4";
            }
            return null;
        } catch (IOException error) {
            return "MP4 layout not readable (" + error.getMessage() + ")";
        }
    }

    private static String normalize(String extension) {
        return extension == null ? "" : extension.toLowerCase(Locale.ROOT);
    }

    public static void write(File input, File output, String extension, String lyrics, String ttml) throws IOException {
        String value = normalize(extension);
        if (value.equals(".m4a") || value.equals(".mp4")) mp4Write(input, output, lyrics, ttml);
        else if (value.equals(".flac")) flacWrite(input, output, lyrics, ttml);
        else if (value.equals(".mp3")) id3Write(input, output, lyrics, ttml);
        else throw new IOException("Unsupported audio format " + extension);
    }

    public static String[] read(File input, String extension) throws IOException {
        String value = normalize(extension);
        if (value.equals(".m4a") || value.equals(".mp4")) return mp4Read(input);
        if (value.equals(".flac")) return flacRead(input);
        if (value.equals(".mp3")) return id3Read(input);
        return new String[]{null, null};
    }

    private static final class Box {
        final String type;
        byte[] payload;
        byte[] prefix = new byte[0];
        List<Box> children;

        Box(String type) { this.type = type; }

        static Box leaf(String type, byte[] payload) { Box box = new Box(type); box.payload = payload; return box; }

        static Box container(String type, Box... children) { Box box = new Box(type); box.children = new ArrayList<>(Arrays.asList(children)); return box; }

        Box child(String name) {
            if (children != null) for (Box box : children) if (box.type.equals(name)) return box;
            return null;
        }

        int size() {
            long total = 8 + prefix.length;
            if (children != null) for (Box box : children) total += box.size();
            else total += payload.length;
            if (total > Integer.MAX_VALUE) throw new IllegalStateException("Box too large");
            return (int) total;
        }

        void write(ByteArrayOutputStream out) {
            int size = size();
            out.write(size >>> 24); out.write(size >>> 16); out.write(size >>> 8); out.write(size);
            byte[] name = type.getBytes(StandardCharsets.ISO_8859_1);
            out.write(name, 0, 4);
            out.write(prefix, 0, prefix.length);
            if (children != null) for (Box box : children) box.write(out);
            else out.write(payload, 0, payload.length);
        }
    }

    private static boolean container(String type) {
        switch (type) {
            case "moov": case "trak": case "mdia": case "minf": case "stbl": case "udta": case "edts": case "dinf": case "meta": case "ilst": case "mvex": case "moof": case "traf":
                return true;
            default:
                return false;
        }
    }

    private static List<Box> parseBoxes(byte[] data, int start, int end, String parent) throws IOException {
        List<Box> boxes = new ArrayList<>();
        int cursor = start;
        while (cursor + 8 <= end) {
            long size = u32(data, cursor);
            String type = new String(data, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            int header = 8;
            if (size == 1) {
                if (cursor + 16 > end) throw new IOException("Truncated MP4 box");
                size = u64(data, cursor + 8);
                header = 16;
            } else if (size == 0) {
                size = end - cursor;
            }
            if (size < header || cursor + size > end) throw new IOException("Invalid MP4 box " + type);
            int bodyStart = cursor + header, bodyEnd = (int) (cursor + size);
            Box box = new Box(type);
            if ("ilst".equals(parent)) {
                box.payload = Arrays.copyOfRange(data, bodyStart, bodyEnd);
            } else if (container(type)) {
                int inner = bodyStart;
                if (type.equals("meta") && bodyEnd - bodyStart >= 8 && !new String(data, bodyStart + 4, 4, StandardCharsets.ISO_8859_1).equals("hdlr")) {
                    box.prefix = Arrays.copyOfRange(data, bodyStart, bodyStart + 4);
                    inner += 4;
                }
                box.children = parseBoxes(data, inner, bodyEnd, type);
            } else {
                box.payload = Arrays.copyOfRange(data, bodyStart, bodyEnd);
            }
            boxes.add(box);
            cursor = bodyEnd;
        }
        if (cursor != end && end - cursor >= 8) throw new IOException("Trailing MP4 data");
        return boxes;
    }

    private static final class Top {
        final String type;
        final long offset, size;
        final int header;
        Top(String type, long offset, long size, int header) { this.type = type; this.offset = offset; this.size = size; this.header = header; }
    }

    private static List<Top> topLevel(RandomAccessFile file) throws IOException {
        List<Top> result = new ArrayList<>();
        long length = file.length(), cursor = 0;
        byte[] header = new byte[16];
        while (cursor + 8 <= length) {
            file.seek(cursor);
            file.readFully(header, 0, 8);
            long size = u32(header, 0);
            String type = new String(header, 4, 4, StandardCharsets.ISO_8859_1);
            int head = 8;
            if (size == 1) { file.readFully(header, 8, 8); size = u64(header, 8); head = 16; }
            else if (size == 0) size = length - cursor;
            if (size < head || cursor + size > length) throw new IOException("Invalid MP4 layout at " + type);
            result.add(new Top(type, cursor, size, head));
            cursor += size;
        }
        if (result.isEmpty() || !result.get(0).type.equals("ftyp")) throw new IOException("Not an MP4 file");
        return result;
    }

    private static Top find(List<Top> tops, String type) {
        for (Top top : tops) if (top.type.equals(type)) return top;
        return null;
    }

    private static Box loadMoov(RandomAccessFile file, Top moov) throws IOException {
        if (moov.size > MAX_MOOV) throw new IOException("MP4 header too large");
        byte[] data = new byte[(int) moov.size];
        file.seek(moov.offset);
        file.readFully(data);
        Box box = new Box("moov");
        box.children = parseBoxes(data, moov.header, data.length, "moov");
        return box;
    }

    private static byte[] dataAtom(byte[] value) {
        byte[] payload = new byte[8 + value.length];
        payload[3] = 1;
        System.arraycopy(value, 0, payload, 8, value.length);
        return payload;
    }

    private static byte[] flagged(String text) {
        byte[] value = text.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[4 + value.length];
        System.arraycopy(value, 0, payload, 4, value.length);
        return payload;
    }

    private static String freeformName(Box item) throws IOException {
        if (item.payload == null) return null;
        for (Box child : parseBoxes(item.payload, 0, item.payload.length, "----")) {
            if (child.type.equals("name") && child.payload.length >= 4) return new String(child.payload, 4, child.payload.length - 4, StandardCharsets.UTF_8);
        }
        return null;
    }

    private static String itemText(Box item) throws IOException {
        for (Box child : parseBoxes(item.payload, 0, item.payload.length, "item")) {
            if (child.type.equals("data") && child.payload.length >= 8) return new String(child.payload, 8, child.payload.length - 8, StandardCharsets.UTF_8);
        }
        return null;
    }

    private static Box ilst(Box moov, boolean create) {
        Box udta = moov.child("udta");
        if (udta == null) { if (!create) return null; udta = Box.container("udta"); moov.children.add(udta); }
        Box meta = udta.child("meta");
        if (meta == null) {
            if (!create) return null;
            byte[] handler = new byte[25];
            System.arraycopy("mdirappl".getBytes(StandardCharsets.ISO_8859_1), 0, handler, 8, 8);
            meta = Box.container("meta", Box.leaf("hdlr", handler));
            meta.prefix = new byte[4];
            udta.children.add(meta);
        }
        Box list = meta.child("ilst");
        if (list == null) { if (!create) return null; list = Box.container("ilst"); meta.children.add(list); }
        return list;
    }

    private static void shiftOffsets(Box box, long boundary, long delta) {
        if (box.children != null) { for (Box child : box.children) shiftOffsets(child, boundary, delta); return; }
        if (box.type.equals("stco")) {
            int count = (int) u32(box.payload, 4);
            for (int i = 0; i < count; i++) {
                int at = 8 + i * 4;
                long value = u32(box.payload, at);
                if (value >= boundary) {
                    long next = value + delta;
                    if (next < 0 || next > 0xFFFFFFFFL) throw new IllegalStateException("Chunk offset overflow");
                    put32(box.payload, at, next);
                }
            }
        } else if (box.type.equals("co64")) {
            int count = (int) u32(box.payload, 4);
            for (int i = 0; i < count; i++) {
                int at = 8 + i * 8;
                long value = u64(box.payload, at);
                if (value >= boundary) put64(box.payload, at, value + delta);
            }
        }
    }

    static void mp4Write(File input, File output, String lyrics, String ttml) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            List<Top> tops = topLevel(file);
            Top moovTop = find(tops, "moov");
            if (moovTop == null) throw new IOException("MP4 file has no movie header");
            for (Top top : tops) if (top.type.equals("moof")) throw new IOException("Fragmented MP4 is not supported");
            Box moov = loadMoov(file, moovTop);
            Box list = ilst(moov, true);
            List<Box> kept = new ArrayList<>();
            for (Box item : list.children) {
                if (item.type.equals(LYRIC)) continue;
                if (item.type.equals("----") && "TTML".equalsIgnoreCase(freeformName(item))) continue;
                kept.add(item);
            }
            if (lyrics != null && !lyrics.isEmpty()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                Box.leaf("data", dataAtom(lyrics.getBytes(StandardCharsets.UTF_8))).write(body);
                kept.add(Box.leaf(LYRIC, body.toByteArray()));
            }
            if (ttml != null && !ttml.isEmpty()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                Box.leaf("mean", flagged("com.apple.iTunes")).write(body);
                Box.leaf("name", flagged("TTML")).write(body);
                Box.leaf("data", dataAtom(ttml.getBytes(StandardCharsets.UTF_8))).write(body);
                kept.add(Box.leaf("----", body.toByteArray()));
            }
            list.children = kept;
            long delta = (long) moov.size() - moovTop.size;
            shiftOffsets(moov, moovTop.offset + moovTop.size, delta);
            ByteArrayOutputStream serialized = new ByteArrayOutputStream(moov.size());
            moov.write(serialized);
            try (OutputStream out = new FileOutputStream(output)) {
                copy(file, 0, moovTop.offset, out);
                serialized.writeTo(out);
                copy(file, moovTop.offset + moovTop.size, file.length() - moovTop.offset - moovTop.size, out);
            }
        }
    }

    static String[] mp4Read(File input) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            List<Top> tops = topLevel(file);
            Top moovTop = find(tops, "moov");
            if (moovTop == null) return new String[]{null, null};
            Box list = ilst(loadMoov(file, moovTop), false);
            String lyrics = null, ttml = null;
            if (list != null) for (Box item : list.children) {
                if (item.type.equals(LYRIC)) lyrics = itemText(item);
                else if (item.type.equals("----") && "TTML".equalsIgnoreCase(freeformName(item))) ttml = itemText(item);
            }
            return new String[]{lyrics, ttml};
        }
    }

    private static final class Block {
        final int type;
        final byte[] data;
        Block(int type, byte[] data) { this.type = type; this.data = data; }
    }

    private static List<Block> flacBlocks(InputStream in) throws IOException {
        byte[] magic = readExactly(in, 4);
        if (!new String(magic, StandardCharsets.ISO_8859_1).equals("fLaC")) throw new IOException("Not a FLAC file");
        List<Block> blocks = new ArrayList<>();
        boolean last = false;
        while (!last) {
            byte[] header = readExactly(in, 4);
            last = (header[0] & 0x80) != 0;
            int type = header[0] & 0x7F;
            int length = ((header[1] & 0xFF) << 16) | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
            blocks.add(new Block(type, readExactly(in, length)));
            if (blocks.size() > 4096) throw new IOException("Too many FLAC metadata blocks");
        }
        if (blocks.isEmpty() || blocks.get(0).type != 0) throw new IOException("FLAC stream info missing");
        return blocks;
    }

    private static List<String> vorbis(byte[] data, String[] vendor) throws IOException {
        List<String> comments = new ArrayList<>();
        int cursor = 0;
        int length = le32(data, cursor); cursor += 4;
        if (length < 0 || cursor + length > data.length) throw new IOException("Invalid Vorbis comment");
        vendor[0] = new String(data, cursor, length, StandardCharsets.UTF_8); cursor += length;
        int count = le32(data, cursor); cursor += 4;
        for (int i = 0; i < count; i++) {
            int size = le32(data, cursor); cursor += 4;
            if (size < 0 || cursor + size > data.length) throw new IOException("Invalid Vorbis comment");
            comments.add(new String(data, cursor, size, StandardCharsets.UTF_8));
            cursor += size;
        }
        return comments;
    }

    private static boolean ownComment(String comment) {
        int split = comment.indexOf('=');
        String key = (split < 0 ? comment : comment.substring(0, split)).toUpperCase(Locale.ROOT);
        return key.equals("LYRICS") || key.equals("TTML");
    }

    static void flacWrite(File input, File output, String lyrics, String ttml) throws IOException {
        try (InputStream in = new FileInputStream(input); OutputStream out = new FileOutputStream(output)) {
            List<Block> blocks = flacBlocks(in);
            String[] vendor = {"Spotishit"};
            List<String> comments = new ArrayList<>();
            int position = -1;
            for (int i = 0; i < blocks.size(); i++) {
                if (blocks.get(i).type == 4) { comments = vorbis(blocks.get(i).data, vendor); position = i; break; }
            }
            List<String> kept = new ArrayList<>();
            for (String comment : comments) if (!ownComment(comment)) kept.add(comment);
            if (lyrics != null && !lyrics.isEmpty()) kept.add("LYRICS=" + lyrics);
            if (ttml != null && !ttml.isEmpty()) kept.add("TTML=" + ttml);
            ByteArrayOutputStream comment = new ByteArrayOutputStream();
            byte[] vendorBytes = vendor[0].getBytes(StandardCharsets.UTF_8);
            writeLe32(comment, vendorBytes.length); comment.write(vendorBytes, 0, vendorBytes.length);
            writeLe32(comment, kept.size());
            for (String value : kept) { byte[] bytes = value.getBytes(StandardCharsets.UTF_8); writeLe32(comment, bytes.length); comment.write(bytes, 0, bytes.length); }
            if (comment.size() >= 1 << 24) throw new IOException("Lyrics are too large for a FLAC comment");
            Block replacement = new Block(4, comment.toByteArray());
            if (position >= 0) blocks.set(position, replacement); else blocks.add(1, replacement);
            out.write("fLaC".getBytes(StandardCharsets.ISO_8859_1));
            for (int i = 0; i < blocks.size(); i++) {
                Block block = blocks.get(i);
                int length = block.data.length;
                out.write((i == blocks.size() - 1 ? 0x80 : 0) | (block.type & 0x7F));
                out.write(length >>> 16); out.write(length >>> 8); out.write(length);
                out.write(block.data);
            }
            pipe(in, out);
        }
    }

    static String[] flacRead(File input) throws IOException {
        try (InputStream in = new FileInputStream(input)) {
            String lyrics = null, ttml = null;
            for (Block block : flacBlocks(in)) {
                if (block.type != 4) continue;
                for (String comment : vorbis(block.data, new String[1])) {
                    int split = comment.indexOf('=');
                    if (split < 0) continue;
                    String key = comment.substring(0, split).toUpperCase(Locale.ROOT);
                    if (key.equals("LYRICS")) lyrics = comment.substring(split + 1);
                    else if (key.equals("TTML")) ttml = comment.substring(split + 1);
                }
            }
            return new String[]{lyrics, ttml};
        }
    }

    private static final class Frame {
        final String id;
        final byte[] flags;
        final byte[] data;
        Frame(String id, byte[] flags, byte[] data) { this.id = id; this.flags = flags; this.data = data; }
    }

    private static final class Tag {
        int major = 3;
        long audioOffset;
        List<Frame> frames = new ArrayList<>();
    }

    private static Tag id3Parse(RandomAccessFile file) throws IOException {
        Tag tag = new Tag();
        byte[] header = new byte[10];
        if (file.length() < 10) throw new IOException("MP3 file too small");
        file.seek(0);
        file.readFully(header);
        if (!new String(header, 0, 3, StandardCharsets.ISO_8859_1).equals("ID3")) return tag;
        tag.major = header[3];
        int flags = header[5] & 0xFF;
        if (tag.major != 3 && tag.major != 4) throw new IOException("Unsupported ID3 version 2." + tag.major);
        if ((flags & 0x80) != 0 || (flags & 0x40) != 0 || (flags & 0x10) != 0) throw new IOException("Unsupported ID3 layout");
        int size = syncsafe(header, 6);
        tag.audioOffset = 10L + size;
        if (tag.audioOffset > file.length()) throw new IOException("Truncated ID3 tag");
        byte[] body = new byte[size];
        file.readFully(body);
        int cursor = 0;
        while (cursor + 10 <= size) {
            if (body[cursor] == 0) break;
            String id = new String(body, cursor, 4, StandardCharsets.ISO_8859_1);
            int length = tag.major == 4 ? syncsafe(body, cursor + 4) : (int) u32(body, cursor + 4);
            if (length < 0 || cursor + 10 + length > size || !id.matches("[A-Z0-9]{4}")) throw new IOException("Invalid ID3 frame");
            tag.frames.add(new Frame(id, Arrays.copyOfRange(body, cursor + 8, cursor + 10), Arrays.copyOfRange(body, cursor + 10, cursor + 10 + length)));
            cursor += 10 + length;
        }
        return tag;
    }

    private static int terminator(byte[] data, int start, int encoding) {
        if (encoding == 1 || encoding == 2) {
            for (int i = start; i + 1 < data.length; i += 2) if (data[i] == 0 && data[i + 1] == 0) return i;
            return data.length;
        }
        for (int i = start; i < data.length; i++) if (data[i] == 0) return i;
        return data.length;
    }

    private static String decode(byte[] data, int start, int end, int encoding) {
        if (end <= start) return "";
        switch (encoding) {
            case 1: return new String(data, start, end - start, StandardCharsets.UTF_16);
            case 2: return new String(data, start, end - start, StandardCharsets.UTF_16BE);
            case 3: return new String(data, start, end - start, StandardCharsets.UTF_8);
            default: return new String(data, start, end - start, StandardCharsets.ISO_8859_1);
        }
    }

    private static String[] txxx(Frame frame) {
        if (frame.data.length < 1) return new String[]{"", ""};
        int encoding = frame.data[0];
        int end = terminator(frame.data, 1, encoding);
        int width = encoding == 1 || encoding == 2 ? 2 : 1;
        return new String[]{decode(frame.data, 1, end, encoding), decode(frame.data, Math.min(frame.data.length, end + width), frame.data.length, encoding)};
    }

    private static String uslt(Frame frame) {
        if (frame.data.length < 4) return "";
        int encoding = frame.data[0];
        int end = terminator(frame.data, 4, encoding);
        int width = encoding == 1 || encoding == 2 ? 2 : 1;
        return decode(frame.data, Math.min(frame.data.length, end + width), frame.data.length, encoding);
    }

    private static byte[] encoded(String text, int major) {
        if (major == 4) return text.getBytes(StandardCharsets.UTF_8);
        byte[] body = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] result = new byte[body.length + 2];
        result[0] = (byte) 0xFF; result[1] = (byte) 0xFE;
        System.arraycopy(body, 0, result, 2, body.length);
        return result;
    }

    private static byte[] terminated(String text, int major) {
        byte[] value = encoded(text, major);
        int extra = major == 4 ? 1 : 2;
        return Arrays.copyOf(value, value.length + extra);
    }

    static void id3Write(File input, File output, String lyrics, String ttml) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            Tag tag = id3Parse(file);
            int encoding = tag.major == 4 ? 3 : 1;
            List<Frame> kept = new ArrayList<>();
            for (Frame frame : tag.frames) {
                if (frame.id.equals("USLT")) continue;
                if (frame.id.equals("TXXX") && "TTML".equalsIgnoreCase(txxx(frame)[0])) continue;
                kept.add(frame);
            }
            if (lyrics != null && !lyrics.isEmpty()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                data.write(encoding);
                data.write("eng".getBytes(StandardCharsets.ISO_8859_1), 0, 3);
                byte[] description = terminated("", tag.major);
                data.write(description, 0, description.length);
                byte[] value = encoded(lyrics, tag.major);
                data.write(value, 0, value.length);
                kept.add(new Frame("USLT", new byte[2], data.toByteArray()));
            }
            if (ttml != null && !ttml.isEmpty()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                data.write(encoding);
                byte[] description = terminated("TTML", tag.major);
                data.write(description, 0, description.length);
                byte[] value = encoded(ttml, tag.major);
                data.write(value, 0, value.length);
                kept.add(new Frame("TXXX", new byte[2], data.toByteArray()));
            }
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            for (Frame frame : kept) {
                body.write(frame.id.getBytes(StandardCharsets.ISO_8859_1), 0, 4);
                int length = frame.data.length;
                if (tag.major == 4) { byte[] safe = toSyncsafe(length); body.write(safe, 0, 4); }
                else { body.write(length >>> 24); body.write(length >>> 16); body.write(length >>> 8); body.write(length); }
                body.write(frame.flags, 0, 2);
                body.write(frame.data, 0, frame.data.length);
            }
            byte[] padding = new byte[1024];
            body.write(padding, 0, padding.length);
            if (body.size() >= 1 << 28) throw new IOException("ID3 tag too large");
            try (OutputStream out = new FileOutputStream(output)) {
                out.write(new byte[]{'I', 'D', '3', (byte) tag.major, 0, 0});
                out.write(toSyncsafe(body.size()));
                body.writeTo(out);
                copy(file, tag.audioOffset, file.length() - tag.audioOffset, out);
            }
        }
    }

    static String[] id3Read(File input) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(input, "r")) {
            Tag tag = id3Parse(file);
            String lyrics = null, ttml = null;
            for (Frame frame : tag.frames) {
                if (frame.id.equals("USLT")) lyrics = uslt(frame);
                else if (frame.id.equals("TXXX")) { String[] pair = txxx(frame); if ("TTML".equalsIgnoreCase(pair[0])) ttml = pair[1]; }
            }
            return new String[]{lyrics, ttml};
        }
    }

    private static byte[] toSyncsafe(int value) {
        return new byte[]{(byte) ((value >>> 21) & 0x7F), (byte) ((value >>> 14) & 0x7F), (byte) ((value >>> 7) & 0x7F), (byte) (value & 0x7F)};
    }

    private static int syncsafe(byte[] data, int at) {
        return ((data[at] & 0x7F) << 21) | ((data[at + 1] & 0x7F) << 14) | ((data[at + 2] & 0x7F) << 7) | (data[at + 3] & 0x7F);
    }

    private static long u32(byte[] data, int at) {
        return ((long) (data[at] & 0xFF) << 24) | ((data[at + 1] & 0xFF) << 16) | ((data[at + 2] & 0xFF) << 8) | (data[at + 3] & 0xFF);
    }

    private static long u64(byte[] data, int at) {
        return (u32(data, at) << 32) | u32(data, at + 4);
    }

    private static void put32(byte[] data, int at, long value) {
        data[at] = (byte) (value >>> 24); data[at + 1] = (byte) (value >>> 16); data[at + 2] = (byte) (value >>> 8); data[at + 3] = (byte) value;
    }

    private static void put64(byte[] data, int at, long value) {
        put32(data, at, value >>> 32); put32(data, at + 4, value & 0xFFFFFFFFL);
    }

    private static int le32(byte[] data, int at) throws IOException {
        if (at + 4 > data.length) throw new IOException("Truncated comment");
        return (data[at] & 0xFF) | ((data[at + 1] & 0xFF) << 8) | ((data[at + 2] & 0xFF) << 16) | ((data[at + 3] & 0xFF) << 24);
    }

    private static void writeLe32(ByteArrayOutputStream out, int value) {
        out.write(value); out.write(value >>> 8); out.write(value >>> 16); out.write(value >>> 24);
    }

    private static byte[] readExactly(InputStream in, int length) throws IOException {
        byte[] data = new byte[length];
        int read = 0;
        while (read < length) {
            int count = in.read(data, read, length - read);
            if (count < 0) throw new IOException("Truncated audio file");
            read += count;
        }
        return data;
    }

    private static void pipe(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        int count;
        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
    }

    private static void copy(RandomAccessFile file, long offset, long length, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        file.seek(offset);
        long remaining = length;
        while (remaining > 0) {
            int count = file.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (count < 0) throw new IOException("Truncated audio file");
            out.write(buffer, 0, count);
            remaining -= count;
        }
    }
}
