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
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java reader for embedded audio tags and container headers across FLAC, MP3 (ID3v2),
 * MP4/M4A, Ogg (Opus/Vorbis), and WAV files. Runs without FFmpeg or Android framework classes so
 * recognition scans stay fast and can be tested on the JVM.
 */
public final class AudioTagReader {
    private static final int MAX_MOOV_BYTES = 64 * 1024 * 1024;
    private static final int MAX_VORBIS_COMMENT_BYTES = 8 * 1024 * 1024;
    private static final int FIRST_OGG_SCAN_BYTES = 512 * 1024;

    /** The longest comments with the page headers that lie between their parts. */
    private static final int MAX_OGG_SCAN_BYTES = MAX_VORBIS_COMMENT_BYTES + 128 * 1024;
    private static final int MAX_ID3_BYTES = 16 * 1024 * 1024;
    private static final int ID3_HEADER_BYTES = 10;

    /** The head and the comments of a stream are among its first packets. */
    private static final int MAX_OGG_PACKETS = 4;

    private AudioTagReader() { }

    /** Embedded metadata and stream properties extracted from one audio file. */
    public static final class TagInfo {
        public final String title;
        public final String artist;
        public final String album;
        public final String isrc;
        public final String spotifyTrackId;
        public final long durationMs;
        public final int bitrateBps;
        public final int sampleRateHz;
        public final int bitDepth;
        public final boolean lossless;
        public final boolean hasArtwork;
        public final boolean hasLyrics;

        public TagInfo(
                String title,
                String artist,
                String album,
                String isrc,
                String spotifyTrackId,
                long durationMs,
                int bitrateBps,
                int sampleRateHz,
                int bitDepth,
                boolean lossless,
                boolean hasArtwork,
                boolean hasLyrics) {
            this.title = clean(title);
            this.artist = clean(artist);
            this.album = clean(album);
            this.isrc = DownloadRecognitionRules.normalizeIsrc(isrc);
            this.spotifyTrackId = DownloadRecognitionRules.extractSpotifyTrackId(spotifyTrackId);
            this.durationMs = Math.max(0L, durationMs);
            this.bitrateBps = Math.max(0, bitrateBps);
            this.sampleRateHz = Math.max(0, sampleRateHz);
            this.bitDepth = Math.max(0, bitDepth);
            this.lossless = lossless;
            this.hasArtwork = hasArtwork;
            this.hasLyrics = hasLyrics;
        }

        private static String clean(String value) {
            if (value == null) return "";
            String trimmed = value.replace('\0', ' ').trim();
            if (trimmed.equalsIgnoreCase("<unknown>")
                    || trimmed.equalsIgnoreCase("Unknown title")
                    || trimmed.equalsIgnoreCase("Unknown artist")
                    || trimmed.equalsIgnoreCase("Unknown album")) {
                return "";
            }
            return trimmed;
        }
    }

    private static final class Builder {
        String title = "";
        String artist = "";
        String albumArtist = "";
        String album = "";
        String isrc = "";
        String spotifyTrackId = "";
        long durationMs;
        int bitrateBps;
        int sampleRateHz;
        int bitDepth;
        boolean lossless;
        boolean hasArtwork;
        boolean hasLyrics;

        void acceptTag(String rawKey, String rawValue) {
            if (rawKey == null || rawValue == null) return;
            String key = rawKey.trim().toUpperCase(Locale.ROOT);
            String value = rawValue.replace('\0', ' ').trim();
            if (value.isEmpty()) return;
            switch (key) {
                case "TITLE":
                    if (title.isEmpty()) title = value;
                    break;
                case "ARTIST":
                    if (artist.isEmpty()) artist = value;
                    break;
                case "ALBUMARTIST":
                case "ALBUM ARTIST":
                case "ALBUM_ARTIST":
                    if (albumArtist.isEmpty()) albumArtist = value;
                    break;
                case "ALBUM":
                    if (album.isEmpty()) album = value;
                    break;
                case "ISRC":
                case "TSRC":
                    if (isrc.isEmpty()) {
                        String norm = DownloadRecognitionRules.normalizeIsrc(value);
                        if (!norm.isEmpty()) isrc = norm;
                    }
                    break;
                case "SPOTIFY_TRACK_ID":
                case "SPOTIFYTRACKID":
                case "SOURCE_URI":
                case "URL":
                case "COMMENT":
                case "DESCRIPTION":
                    if (spotifyTrackId.isEmpty()) {
                        String id = DownloadRecognitionRules.extractSpotifyTrackId(value);
                        if (!id.isEmpty()) spotifyTrackId = id;
                    }
                    break;
                case "TLEN":
                    if (durationMs <= 0L) {
                        try {
                            long parsed = Long.parseLong(value.trim());
                            if (parsed > 0L) durationMs = parsed;
                        } catch (NumberFormatException ignored) { }
                    }
                    break;
                case "LYRICS":
                case "UNSYNCEDLYRICS":
                case "TTML":
                    hasLyrics = true;
                    break;
                case "METADATA_BLOCK_PICTURE":
                    hasArtwork = true;
                    break;
                default:
                    break;
            }
        }

        TagInfo build() {
            String resolvedArtist = artist.isEmpty() ? albumArtist : artist;
            return new TagInfo(
                    title,
                    resolvedArtist,
                    album,
                    isrc,
                    spotifyTrackId,
                    durationMs,
                    bitrateBps,
                    sampleRateHz,
                    bitDepth,
                    lossless,
                    hasArtwork,
                    hasLyrics);
        }
    }

    /** Reads tags and stream info from [file]. Returns an empty [TagInfo] on unreadable files. */
    public static TagInfo read(File file) {
        if (file == null || !file.isFile() || file.length() <= 0L) {
            return new Builder().build();
        }
        String ext = RepairRules.extension(file.getName());
        Builder builder = new Builder();
        try {
            String detected = detectContainer(file, ext);
            if (".flac".equals(detected)) {
                readFlac(file, builder);
            } else if (".mp3".equals(detected)) {
                readMp3(file, builder);
            } else if (".m4a".equals(detected) || ".mp4".equals(detected) || ".aac".equals(detected)) {
                readMp4(file, builder);
            } else if (".ogg".equals(detected) || ".opus".equals(detected)) {
                readOgg(file, builder);
            } else if (".wav".equals(detected)) {
                readWav(file, builder);
            }
        } catch (Throwable ignored) {
            // Return whatever partial tags were parsed before the failure.
        }
        return builder.build();
    }

    private static String detectContainer(File file, String ext) throws IOException {
        byte[] head = new byte[12];
        int count;
        try (InputStream in = new FileInputStream(file)) {
            count = in.read(head);
        }
        if (count >= 4) {
            if (head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') return ".flac";
            if (head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') return ".ogg";
            if (head[0] == 'I' && head[1] == 'D' && head[2] == '3') return isFlacAfterId3(file) ? ".flac" : ".mp3";
            if (count >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                    && head[8] == 'W' && head[9] == 'A' && head[10] == 'V' && head[11] == 'E') return ".wav";
            if (count >= 8 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') return ".m4a";
        }
        return ext == null ? "" : ext;
    }

    /** Some programs write an ID3 tag, which belongs to MP3, in front of a FLAC stream. */
    private static boolean isFlacAfterId3(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            skipFully(in, id3End(file));
            return startsWithAscii(readUpTo(in, 4), "fLaC");
        }
    }

    // ---- FLAC ----

    private static void readFlac(File file, Builder builder) throws IOException {
        builder.lossless = true;
        try (InputStream in = new FileInputStream(file)) {
            skipFully(in, id3End(file));
            byte[] magic = readUpTo(in, 4);
            if (magic.length < 4 || magic[0] != 'f' || magic[1] != 'L' || magic[2] != 'a' || magic[3] != 'C') return;
            boolean last = false;
            int blocks = 0;
            while (!last && blocks++ < 4096) {
                byte[] header = readUpTo(in, 4);
                if (header.length < 4) break;
                last = (header[0] & 0x80) != 0;
                int type = header[0] & 0x7F;
                int length = ((header[1] & 0xFF) << 16) | ((header[2] & 0xFF) << 8) | (header[3] & 0xFF);
                if (type == 0 && length >= 34) {
                    byte[] info = readUpTo(in, length);
                    if (info.length < 18) break;
                    long packed = 0L;
                    for (int i = 10; i < 18; i++) packed = (packed << 8) | (info[i] & 0xFFL);
                    int rate = (int) (packed >>> 44);
                    int channels = (int) ((packed >>> 41) & 7L) + 1;
                    int bits = (int) ((packed >>> 36) & 31L) + 1;
                    long samples = packed & 0xFFFFFFFFFL;
                    builder.sampleRateHz = rate;
                    builder.bitDepth = bits;
                    if (rate > 0 && samples > 0L) {
                        builder.durationMs = (samples * 1000L) / rate;
                        builder.bitrateBps = (int) Math.min(Integer.MAX_VALUE, (file.length() * 8000L) / builder.durationMs);
                    } else if (rate > 0 && channels > 0 && bits > 0) {
                        builder.bitrateBps = rate * channels * bits;
                    }
                } else if (type == 4 && length > 0 && length <= MAX_VORBIS_COMMENT_BYTES) {
                    byte[] data = readUpTo(in, length);
                    parseVorbisComments(data, 0, data.length, builder);
                } else if (type == 6) {
                    builder.hasArtwork = true;
                    skipFully(in, length);
                } else {
                    skipFully(in, length);
                }
            }
        }
    }

    private static void parseVorbisComments(byte[] data, int start, int end, Builder builder) {
        if (start + 4 > end) return;
        int cursor = start;
        int vendorLen = le32(data, cursor);
        cursor += 4;
        if (vendorLen < 0 || cursor + vendorLen + 4 > end) return;
        cursor += vendorLen;
        int count = le32(data, cursor);
        cursor += 4;
        for (int i = 0; i < count && cursor + 4 <= end; i++) {
            int len = le32(data, cursor);
            cursor += 4;
            if (len < 0 || cursor + len > end) break;
            String comment = new String(data, cursor, len, StandardCharsets.UTF_8);
            cursor += len;
            int eq = comment.indexOf('=');
            if (eq > 0) {
                builder.acceptTag(comment.substring(0, eq), comment.substring(eq + 1));
            }
        }
    }

    // ---- Ogg (Opus / Vorbis) ----

    private static void readOgg(File file, Builder builder) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long fileLen = raf.length();
            int preSkip = 0;
            boolean isOpus = false;
            boolean isVorbis = false;
            boolean commented = false;
            // A cover is kept inside the comments and can make them several megabytes long, so more
            // of the file is read when they go on after the part read so far.
            for (int scan = FIRST_OGG_SCAN_BYTES; !commented; scan *= 4) {
                byte[] head = new byte[(int) Math.min(fileLen, Math.min(scan, MAX_OGG_SCAN_BYTES))];
                raf.seek(0L);
                raf.readFully(head);
                List<byte[]> packets = extractOggPackets(head);
                for (byte[] packet : packets) {
                    if (!isOpus && !isVorbis && packet.length >= 19 && startsWithAscii(packet, "OpusHead")) {
                        isOpus = true;
                        preSkip = ((packet[10] & 0xFF)) | ((packet[11] & 0xFF) << 8);
                        builder.sampleRateHz = 48000;
                    } else if (!isOpus && !isVorbis && packet.length >= 16 && packet[0] == 1 && startsWithAsciiOffset(packet, 1, "vorbis")) {
                        isVorbis = true;
                        builder.sampleRateHz = le32(packet, 12);
                    } else if (isOpus && packet.length >= 8 && startsWithAscii(packet, "OpusTags")) {
                        parseVorbisComments(packet, 8, packet.length, builder);
                        commented = true;
                        break;
                    } else if (isVorbis && packet.length >= 7 && packet[0] == 3 && startsWithAsciiOffset(packet, 1, "vorbis")) {
                        parseVorbisComments(packet, 7, packet.length, builder);
                        commented = true;
                        break;
                    }
                }
                if (packets.size() >= MAX_OGG_PACKETS || head.length == fileLen || head.length == MAX_OGG_SCAN_BYTES) break;
            }

            if ((isOpus || isVorbis) && builder.durationMs <= 0L && builder.sampleRateHz > 0) {
                long tailStart = Math.max(0L, fileLen - 65536L);
                byte[] tail = new byte[(int) (fileLen - tailStart)];
                raf.seek(tailStart);
                raf.readFully(tail);
                long lastGranule = findLastOggGranule(tail);
                if (lastGranule > 0L) {
                    long samples = isOpus ? Math.max(0L, lastGranule - preSkip) : lastGranule;
                    builder.durationMs = (samples * 1000L) / builder.sampleRateHz;
                }
            }
            if (builder.durationMs > 0L && builder.bitrateBps <= 0) {
                builder.bitrateBps = (int) Math.min(Integer.MAX_VALUE, (fileLen * 8000L) / builder.durationMs);
            }
        }
    }

    /** The packets that are complete in {@code data}, up to {@link #MAX_OGG_PACKETS}. */
    private static List<byte[]> extractOggPackets(byte[] data) {
        List<byte[]> packets = new ArrayList<>();
        ByteArrayOutputStream current = new ByteArrayOutputStream();
        int cursor = 0;
        while (cursor + 27 <= data.length && packets.size() < MAX_OGG_PACKETS) {
            if (data[cursor] != 'O' || data[cursor + 1] != 'g' || data[cursor + 2] != 'g' || data[cursor + 3] != 'S') {
                cursor++;
                continue;
            }
            int numSegments = data[cursor + 26] & 0xFF;
            if (cursor + 27 + numSegments > data.length) break;
            int bodyOffset = cursor + 27 + numSegments;
            int segCursor = bodyOffset;
            for (int i = 0; i < numSegments; i++) {
                int segLen = data[cursor + 27 + i] & 0xFF;
                if (segCursor + segLen > data.length) return packets;
                if (current.size() + segLen <= MAX_VORBIS_COMMENT_BYTES) {
                    current.write(data, segCursor, segLen);
                }
                segCursor += segLen;
                if (segLen < 255) {
                    packets.add(current.toByteArray());
                    current.reset();
                    if (packets.size() >= MAX_OGG_PACKETS) return packets;
                }
            }
            cursor = segCursor;
        }
        return packets;
    }

    private static long findLastOggGranule(byte[] tail) {
        long last = -1L;
        for (int i = 0; i + 27 <= tail.length; i++) {
            if (tail[i] == 'O' && tail[i + 1] == 'g' && tail[i + 2] == 'g' && tail[i + 3] == 'S' && tail[i + 4] == 0) {
                long granule = 0L;
                for (int b = 0; b < 8; b++) {
                    granule |= (tail[i + 6 + b] & 0xFFL) << (8 * b);
                }
                if (granule > 0L) last = granule;
            }
        }
        return last;
    }

    // ---- MP3 (ID3v2 + MPEG frame header) ----

    private static final int[] MP3_BITRATES_V1_L3 = {
            0, 32000, 40000, 48000, 56000, 64000, 80000, 96000,
            112000, 128000, 160000, 192000, 224000, 256000, 320000, 0
    };
    private static final int[] MP3_BITRATES_V2_L3 = {
            0, 8000, 16000, 24000, 32000, 40000, 48000, 56000,
            64000, 80000, 96000, 112000, 128000, 144000, 160000, 0
    };
    private static final int[] MP3_SAMPLE_RATES_V1 = {44100, 48000, 32000, 0};

    /** Where the ID3 tag at the start of [file] ends, or 0 for a file without one. */
    private static long id3End(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] header = readUpTo(in, ID3_HEADER_BYTES);
            if (header.length < ID3_HEADER_BYTES || !startsWithAscii(header, "ID3")) return 0L;
            int size = syncsafe(header, 6);
            boolean footer = (header[3] & 0xFF) == 4 && (header[5] & 0x10) != 0;
            long end = (long) ID3_HEADER_BYTES + size + (footer ? ID3_HEADER_BYTES : 0);
            return size > 0 && size <= MAX_ID3_BYTES && end <= file.length() ? end : 0L;
        }
    }

    private static void readMp3(File file, Builder builder) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long fileLen = raf.length();
            long audioOffset = id3End(file);
            if (audioOffset > 0L) {
                byte[] tag = new byte[(int) audioOffset];
                raf.readFully(tag);
                readId3(tag, builder);
            }
            if (audioOffset < fileLen) {
                int probeLen = (int) Math.min(8192L, fileLen - audioOffset);
                byte[] probe = new byte[probeLen];
                raf.seek(audioOffset);
                raf.readFully(probe);
                parseMpegFrame(probe, fileLen - audioOffset, builder);
            }
        }
    }

    /** Reads the frames of [tag], a whole ID3 tag of version 2.2, 2.3 or 2.4 with its header. */
    private static void readId3(byte[] tag, Builder builder) {
        int major = tag[3] & 0xFF;
        int flags = tag[5] & 0xFF;
        // In version 2.2 the second flag says that the tag is compressed, in a way never defined.
        if (major < 2 || major > 4 || (major == 2 && (flags & 0x40) != 0)) return;
        byte[] body = Arrays.copyOfRange(tag, ID3_HEADER_BYTES, tag.length);
        boolean unsynchronised = (flags & 0x80) != 0;
        if (unsynchronised && major < 4) body = resynchronise(body);
        int cursor = 0;
        if (major > 2 && (flags & 0x40) != 0 && body.length >= 4) {
            // Version 2.3 does not count the four bytes that hold the size.
            int extSize = major == 4 ? syncsafe(body, 0) : (int) u32(body, 0) + 4;
            if (extSize >= 4 && extSize < body.length) cursor = extSize;
        }
        int idLength = major == 2 ? 3 : 4;
        int headerLength = major == 2 ? 6 : 10;
        while (cursor + headerLength <= body.length && body[cursor] != 0) {
            String id = new String(body, cursor, idLength, StandardCharsets.ISO_8859_1);
            int length = switch (major) {
                case 2 -> (int) (u32(body, cursor + 2) & 0xFFFFFF);
                case 3 -> (int) u32(body, cursor + 4);
                default -> syncsafe(body, cursor + 4);
            };
            int start = cursor + headerLength;
            if (length < 0 || length > body.length - start || !id.matches("[A-Z0-9]+")) break;
            byte[] data = Arrays.copyOfRange(body, start, start + length);
            if (major == 4) data = plainFrame(data, body[cursor + 9] & 0xFF, unsynchronised);
            parseId3Frame(id, data, builder);
            cursor = start + length;
        }
    }

    /** The content of a frame of version 2.4, whose [format] flags say what was added to it. */
    private static byte[] plainFrame(byte[] data, int format, boolean unsynchronised) {
        byte[] content = (format & 0x01) != 0 && data.length >= 4 ? Arrays.copyOfRange(data, 4, data.length) : data;
        return unsynchronised || (format & 0x02) != 0 ? resynchronise(content) : content;
    }

    /** Takes out the zeros that keep a tag from looking like the start of an MP3 frame. */
    private static byte[] resynchronise(byte[] data) {
        byte[] out = new byte[data.length];
        int length = 0;
        for (int i = 0; i < data.length; i++) {
            if (data[i] == 0 && i > 0 && (data[i - 1] & 0xFF) == 0xFF) continue;
            out[length++] = data[i];
        }
        return Arrays.copyOf(out, length);
    }

    /** Takes one frame; version 2.2 has names of three letters. */
    private static void parseId3Frame(String id, byte[] data, Builder builder) {
        switch (id) {
            case "TIT2":
            case "TT2":
                builder.acceptTag("TITLE", decodeId3Text(data));
                break;
            case "TPE1":
            case "TP1":
                builder.acceptTag("ARTIST", decodeId3Text(data));
                break;
            case "TALB":
            case "TAL":
                builder.acceptTag("ALBUM", decodeId3Text(data));
                break;
            case "TSRC":
            case "TRC":
                builder.acceptTag("ISRC", decodeId3Text(data));
                break;
            case "TLEN":
            case "TLE":
                builder.acceptTag("TLEN", decodeId3Text(data));
                break;
            case "TXXX":
            case "TXX": {
                String[] pair = decodeId3Txxx(data);
                builder.acceptTag(pair[0], pair[1]);
                break;
            }
            case "COMM":
            case "COM":
                builder.acceptTag("COMMENT", decodeId3Comment(data));
                break;
            case "USLT":
            case "ULT":
                builder.hasLyrics = true;
                break;
            case "APIC":
            case "PIC":
                builder.hasArtwork = true;
                break;
            default:
                break;
        }
    }

    private static String decodeId3Text(byte[] data) {
        if (data.length < 2) return "";
        int encoding = data[0] & 0xFF;
        return decodeBytes(data, 1, data.length, encoding);
    }

    private static String[] decodeId3Txxx(byte[] data) {
        if (data.length < 2) return new String[]{"", ""};
        int encoding = data[0] & 0xFF;
        int end = id3Terminator(data, 1, encoding);
        int width = (encoding == 1 || encoding == 2) ? 2 : 1;
        String desc = decodeBytes(data, 1, end, encoding);
        String val = decodeBytes(data, Math.min(data.length, end + width), data.length, encoding);
        return new String[]{desc, val};
    }

    private static String decodeId3Comment(byte[] data) {
        if (data.length < 5) return "";
        int encoding = data[0] & 0xFF;
        int end = id3Terminator(data, 4, encoding);
        int width = (encoding == 1 || encoding == 2) ? 2 : 1;
        return decodeBytes(data, Math.min(data.length, end + width), data.length, encoding);
    }

    private static int id3Terminator(byte[] data, int start, int encoding) {
        if (encoding == 1 || encoding == 2) {
            for (int i = start; i + 1 < data.length; i += 2) {
                if (data[i] == 0 && data[i + 1] == 0) return i;
            }
            return data.length;
        }
        for (int i = start; i < data.length; i++) {
            if (data[i] == 0) return i;
        }
        return data.length;
    }

    private static String decodeBytes(byte[] data, int start, int end, int encoding) {
        if (end <= start) return "";
        String raw;
        switch (encoding) {
            case 1:
                raw = new String(data, start, end - start, StandardCharsets.UTF_16);
                break;
            case 2:
                raw = new String(data, start, end - start, StandardCharsets.UTF_16BE);
                break;
            case 3:
                raw = new String(data, start, end - start, StandardCharsets.UTF_8);
                break;
            default:
                raw = new String(data, start, end - start, StandardCharsets.ISO_8859_1);
                break;
        }
        return raw.replace("\0", "").trim();
    }

    /** Frames stated by the Xing, Info or VBRI header in the MP3 frame at {@code frame}, or 0. */
    private static long mp3FrameCount(byte[] probe, int frame, boolean version1) {
        boolean mono = ((probe[frame + 3] >>> 6) & 3) == 3;
        int at = frame + 4 + (version1 ? (mono ? 17 : 32) : (mono ? 9 : 17));
        if (at + 12 <= probe.length
                && (startsWithAsciiOffset(probe, at, "Xing") || startsWithAsciiOffset(probe, at, "Info"))) {
            return (probe[at + 7] & 1) != 0 ? u32(probe, at + 8) : 0L;
        }
        int vbri = frame + 36;
        if (vbri + 18 <= probe.length && startsWithAsciiOffset(probe, vbri, "VBRI")) return u32(probe, vbri + 14);
        return 0L;
    }

    private static void parseMpegFrame(byte[] probe, long audioBytes, Builder builder) {
        for (int i = 0; i + 4 <= probe.length; i++) {
            if ((probe[i] & 0xFF) != 0xFF || (probe[i + 1] & 0xE0) != 0xE0) continue;
            int versionBits = (probe[i + 1] >>> 3) & 3;
            int layerBits = (probe[i + 1] >>> 1) & 3;
            int bitrateIdx = (probe[i + 2] >>> 4) & 0xF;
            int rateIdx = (probe[i + 2] >>> 2) & 3;
            if (versionBits == 1 || layerBits == 0 || bitrateIdx == 0 || bitrateIdx == 15 || rateIdx == 3) continue;
            int sampleRate = MP3_SAMPLE_RATES_V1[rateIdx];
            if (versionBits == 2) sampleRate /= 2;
            else if (versionBits == 0) sampleRate /= 4;
            int bitrate = 0;
            if (layerBits == 1) {
                bitrate = versionBits == 3 ? MP3_BITRATES_V1_L3[bitrateIdx] : MP3_BITRATES_V2_L3[bitrateIdx];
            }
            if (sampleRate > 0) builder.sampleRateHz = sampleRate;
            // A file with a changing bitrate states its frame count here; the bitrate of its first
            // frame says nothing about the rest.
            long frames = layerBits == 1 ? mp3FrameCount(probe, i, versionBits == 3) : 0L;
            long exactMs = frames > 0L && sampleRate > 0
                    ? frames * (versionBits == 3 ? 1152L : 576L) * 1000L / sampleRate : 0L;
            if (exactMs > 0L && audioBytes > 0L) {
                builder.bitrateBps = (int) Math.min(Integer.MAX_VALUE, audioBytes * 8000L / exactMs);
                if (builder.durationMs <= 0L) builder.durationMs = exactMs;
            } else if (bitrate > 0) {
                builder.bitrateBps = bitrate;
                if (builder.durationMs <= 0L && audioBytes > 0L) {
                    builder.durationMs = (audioBytes * 8000L) / bitrate;
                }
            }
            break;
        }
    }

    // ---- MP4 / M4A ----

    private static void readMp4(File file, Builder builder) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            long cursor = 0L;
            byte[] hdr = new byte[16];
            while (cursor + 8 <= length) {
                raf.seek(cursor);
                raf.readFully(hdr, 0, 8);
                long size = u32(hdr, 0);
                String type = new String(hdr, 4, 4, StandardCharsets.ISO_8859_1);
                int head = 8;
                if (size == 1) {
                    if (cursor + 16 > length) break;
                    raf.readFully(hdr, 8, 8);
                    size = u64(hdr, 8);
                    head = 16;
                } else if (size == 0) {
                    size = length - cursor;
                }
                if (size < head || cursor + size > length) break;
                if ("moov".equals(type) && size <= MAX_MOOV_BYTES) {
                    byte[] moov = new byte[(int) size];
                    raf.seek(cursor);
                    raf.readFully(moov);
                    parseMoov(moov, head, moov.length, file.length(), builder);
                    break;
                }
                cursor += size;
            }
        }
    }

    private static void parseMoov(byte[] data, int start, int end, long fileLength, Builder builder) {
        int cursor = start;
        while (cursor + 8 <= end) {
            long size = u32(data, cursor);
            String type = new String(data, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            int head = 8;
            if (size == 1 && cursor + 16 <= end) {
                size = u64(data, cursor + 8);
                head = 16;
            } else if (size == 0) {
                size = end - cursor;
            }
            if (size < head || cursor + size > end) break;
            int bodyStart = cursor + head;
            int bodyEnd = (int) (cursor + size);
            switch (type) {
                case "mvhd":
                    parseMvhd(data, bodyStart, bodyEnd, builder);
                    break;
                case "trak":
                case "mdia":
                case "minf":
                case "stbl":
                case "udta":
                    parseMoov(data, bodyStart, bodyEnd, fileLength, builder);
                    break;
                case "meta": {
                    int inner = bodyStart;
                    if (bodyEnd - bodyStart >= 8
                            && !"hdlr".equals(new String(data, bodyStart + 4, 4, StandardCharsets.ISO_8859_1))) {
                        inner += 4;
                    }
                    parseMoov(data, inner, bodyEnd, fileLength, builder);
                    break;
                }
                case "ilst":
                    parseIlst(data, bodyStart, bodyEnd, builder);
                    break;
                case "stsd":
                    parseStsd(data, bodyStart, bodyEnd, builder);
                    break;
                default:
                    break;
            }
            cursor = bodyEnd;
        }
        if (builder.durationMs > 0L && builder.bitrateBps <= 0) {
            builder.bitrateBps = (int) Math.min(Integer.MAX_VALUE, (fileLength * 8000L) / builder.durationMs);
        }
    }

    private static void parseMvhd(byte[] data, int start, int end, Builder builder) {
        if (start + 20 > end) return;
        int version = data[start] & 0xFF;
        long timescale;
        long duration;
        if (version == 1) {
            if (start + 32 > end) return;
            timescale = u32(data, start + 20);
            duration = u64(data, start + 24);
        } else {
            timescale = u32(data, start + 12);
            duration = u32(data, start + 16);
        }
        if (timescale > 0L && duration > 0L) {
            builder.durationMs = (duration * 1000L) / timescale;
        }
    }

    private static void parseStsd(byte[] data, int start, int end, Builder builder) {
        if (start + 16 > end) return;
        int entrySize = (int) u32(data, start + 8);
        if (entrySize < 28 || start + 8 + entrySize > end) return;
        String format = new String(data, start + 12, 4, StandardCharsets.ISO_8859_1);
        if ("alac".equals(format)) {
            builder.lossless = true;
        }
        if (("mp4a".equals(format) || "alac".equals(format)) && start + 8 + 36 <= end) {
            int entryStart = start + 8;
            builder.bitDepth = u16(data, entryStart + 26);
            int rate = u16(data, entryStart + 32);
            if (rate > 0) builder.sampleRateHz = rate;
            if ("mp4a".equals(format)) {
                parseEsdsBitrate(data, entryStart + 36, entryStart + entrySize, builder);
            }
        }
    }

    private static void parseEsdsBitrate(byte[] data, int start, int end, Builder builder) {
        int cursor = start;
        while (cursor + 8 <= end) {
            long size = u32(data, cursor);
            String type = new String(data, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            if (size < 8 || cursor + size > end) break;
            if ("esds".equals(type) && cursor + 12 < cursor + size) {
                // Scan for DecoderConfigDescriptor (tag 0x04) inside esds payload.
                int p = cursor + 12;
                int limit = (int) (cursor + size);
                while (p + 13 <= limit) {
                    if ((data[p] & 0xFF) == 0x04) {
                        int q = p + 1;
                        while (q < limit && (data[q] & 0x80) != 0) q++;
                        q++; // skip last length byte
                        if (q + 13 <= limit) {
                            long avg = u32(data, q + 9);
                            if (avg > 0L && avg < Integer.MAX_VALUE) {
                                builder.bitrateBps = (int) avg;
                            }
                        }
                        break;
                    }
                    p++;
                }
                break;
            }
            cursor += (int) size;
        }
    }

    private static void parseIlst(byte[] data, int start, int end, Builder builder) {
        int cursor = start;
        while (cursor + 8 <= end) {
            long size = u32(data, cursor);
            String type = new String(data, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            if (size < 8 || cursor + size > end) break;
            int bodyStart = cursor + 8;
            int bodyEnd = (int) (cursor + size);
            switch (type) {
                case "\u00A9nam":
                    builder.acceptTag("TITLE", readMp4ItemText(data, bodyStart, bodyEnd));
                    break;
                case "\u00A9ART":
                    builder.acceptTag("ARTIST", readMp4ItemText(data, bodyStart, bodyEnd));
                    break;
                case "aART":
                    builder.acceptTag("ALBUMARTIST", readMp4ItemText(data, bodyStart, bodyEnd));
                    break;
                case "\u00A9alb":
                    builder.acceptTag("ALBUM", readMp4ItemText(data, bodyStart, bodyEnd));
                    break;
                case "\u00A9cmt":
                    builder.acceptTag("COMMENT", readMp4ItemText(data, bodyStart, bodyEnd));
                    break;
                case "\u00A9lyr":
                    builder.hasLyrics = true;
                    break;
                case "covr":
                    builder.hasArtwork = true;
                    break;
                case "----":
                    parseMp4Freeform(data, bodyStart, bodyEnd, builder);
                    break;
                default:
                    break;
            }
            cursor = bodyEnd;
        }
    }

    private static String readMp4ItemText(byte[] data, int start, int end) {
        int cursor = start;
        while (cursor + 8 <= end) {
            long size = u32(data, cursor);
            String type = new String(data, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            if (size < 8 || cursor + size > end) break;
            if ("data".equals(type) && cursor + 16 <= cursor + size) {
                return new String(data, cursor + 16, (int) (size - 16), StandardCharsets.UTF_8);
            }
            cursor += (int) size;
        }
        return "";
    }

    private static void parseMp4Freeform(byte[] data, int start, int end, Builder builder) {
        String name = "";
        String value = "";
        int cursor = start;
        while (cursor + 8 <= end) {
            long size = u32(data, cursor);
            String type = new String(data, cursor + 4, 4, StandardCharsets.ISO_8859_1);
            if (size < 8 || cursor + size > end) break;
            if ("name".equals(type) && cursor + 12 <= cursor + size) {
                name = new String(data, cursor + 12, (int) (size - 12), StandardCharsets.UTF_8);
            } else if ("data".equals(type) && cursor + 16 <= cursor + size) {
                value = new String(data, cursor + 16, (int) (size - 16), StandardCharsets.UTF_8);
            }
            cursor += (int) size;
        }
        if (!name.isEmpty() && !value.isEmpty()) {
            builder.acceptTag(name, value);
        }
    }

    // ---- WAV ----

    private static void readWav(File file, Builder builder) throws IOException {
        builder.lossless = true;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long length = raf.length();
            if (length < 12) return;
            byte[] riff = new byte[12];
            raf.readFully(riff);
            if (!startsWithAscii(riff, "RIFF") || !startsWithAsciiOffset(riff, 8, "WAVE")) return;
            long cursor = 12L;
            int byteRate = 0;
            byte[] hdr = new byte[8];
            while (cursor + 8 <= length) {
                raf.seek(cursor);
                raf.readFully(hdr);
                String id = new String(hdr, 0, 4, StandardCharsets.ISO_8859_1);
                long size = le32Unsigned(hdr, 4);
                if ("fmt ".equals(id) && size >= 16 && cursor + 8 + 16 <= length) {
                    byte[] fmt = new byte[16];
                    raf.readFully(fmt);
                    builder.sampleRateHz = (int) le32Unsigned(fmt, 4);
                    byteRate = (int) le32Unsigned(fmt, 8);
                    builder.bitDepth = ((fmt[14] & 0xFF) | ((fmt[15] & 0xFF) << 8));
                    builder.bitrateBps = byteRate * 8;
                } else if ("data".equals(id) && byteRate > 0) {
                    builder.durationMs = (size * 1000L) / byteRate;
                }
                cursor += 8L + size + (size & 1L);
            }
        }
    }

    // ---- Helpers ----

    private static byte[] readUpTo(InputStream in, int length) throws IOException {
        byte[] out = new byte[length];
        int read = 0;
        while (read < length) {
            int count = in.read(out, read, length - read);
            if (count < 0) return Arrays.copyOf(out, read);
            read += count;
        }
        return out;
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        while (remaining > 0L) {
            long skipped = in.skip(remaining);
            if (skipped <= 0L) {
                if (in.read() < 0) break;
                skipped = 1L;
            }
            remaining -= skipped;
        }
    }

    private static boolean startsWithAscii(byte[] data, String ascii) {
        return startsWithAsciiOffset(data, 0, ascii);
    }

    private static boolean startsWithAsciiOffset(byte[] data, int offset, String ascii) {
        if (offset + ascii.length() > data.length) return false;
        for (int i = 0; i < ascii.length(); i++) {
            if (data[offset + i] != (byte) ascii.charAt(i)) return false;
        }
        return true;
    }

    private static int syncsafe(byte[] data, int at) {
        return ((data[at] & 0x7F) << 21)
                | ((data[at + 1] & 0x7F) << 14)
                | ((data[at + 2] & 0x7F) << 7)
                | (data[at + 3] & 0x7F);
    }

    private static long u32(byte[] data, int at) {
        return ((long) (data[at] & 0xFF) << 24)
                | ((long) (data[at + 1] & 0xFF) << 16)
                | ((long) (data[at + 2] & 0xFF) << 8)
                | (long) (data[at + 3] & 0xFF);
    }

    private static int u16(byte[] data, int at) {
        return ((data[at] & 0xFF) << 8) | (data[at + 1] & 0xFF);
    }

    private static long u64(byte[] data, int at) {
        return (u32(data, at) << 32) | u32(data, at + 4);
    }

    private static int le32(byte[] data, int at) {
        return (data[at] & 0xFF)
                | ((data[at + 1] & 0xFF) << 8)
                | ((data[at + 2] & 0xFF) << 16)
                | ((data[at + 3] & 0xFF) << 24);
    }

    private static long le32Unsigned(byte[] data, int at) {
        return le32(data, at) & 0xFFFFFFFFL;
    }
}
