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
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

final class Drmare {
    private static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final int BUFFER_BYTES = 65536;
    static final long CHUNK_BYTES = 4194304;
    static final int DEFAULT_BITRATE = 160;
    static final String[] MANIFESTS = {"file_ids_mp4", "file_ids_mp3", "file_ids_ogg_vorbis", "file_ids_ogg", ""};
    static final String MEDIA_BASE = "https://gue1-spclient.spotify.com/track-playback/v1/media/spotify:track:";
    private static final int MEHD = 1835362404;
    static final String METADATA_BASE = "https://spclient.wg.spotify.com/metadata/4/track/";
    private static final int MOOV = 1836019574;
    private static final int MVEX = 1836475768;
    private static final int MVHD = 1836476516;
    static final long SPLIT_THRESHOLD_BYTES = 12582912;

    interface Sink {
        void length(long j);

        void write(byte[] bArr, int i, int i2) throws IOException;
    }

    private static final class Entry {
        final int bitrate;
        final int depth;
        final String fileId;
        final int order;

        Entry(String str, int i, int i2, int i3) {
            this.fileId = str;
            this.bitrate = i;
            this.depth = i2;
            this.order = i3;
        }
    }

    private static final class Reply {
        long delivered;
        boolean partial;

        private Reply() {
        }
    }

    private Drmare() {
    }

    static String gid(String str) {
        if (str == null || str.length() == 0) {
            return null;
        }
        BigInteger bigIntegerAdd = BigInteger.ZERO;
        BigInteger bigIntegerValueOf = BigInteger.valueOf(ALPHABET.length());
        for (int i = 0; i < str.length(); i++) {
            int iIndexOf = ALPHABET.indexOf(str.charAt(i));
            if (iIndexOf < 0) {
                return null;
            }
            bigIntegerAdd = bigIntegerAdd.multiply(bigIntegerValueOf).add(BigInteger.valueOf(iIndexOf));
        }
        String string = bigIntegerAdd.toString(16);
        if (string.length() > 32) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int length = string.length(); length < 32; length++) {
            sb.append('0');
        }
        return sb.append(string).toString();
    }

    static String manifest(String str, String str2, String str3) throws IOException {
        HttpURLConnection httpURLConnectionOpen = open(MEDIA_BASE + str + ((str2 == null || str2.length() == 0) ? "" : "?manifestFileFormat=" + str2), null, null);
        httpURLConnectionOpen.setRequestProperty("accept", "application/json");
        if (str3 != null && str3.length() > 0) {
            httpURLConnectionOpen.setRequestProperty("authorization", "Bearer " + str3);
        }
        try {
            int responseCode = httpURLConnectionOpen.getResponseCode();
            if (responseCode < 200 || responseCode >= 300) {
                throw new IOException("manifest HTTP " + responseCode);
            }
            String strBody = body(httpURLConnectionOpen.getInputStream());
            httpURLConnectionOpen.disconnect();
            return strBody;
        } catch (Throwable thCaught) {
            httpURLConnectionOpen.disconnect();
            throw thCaught;
        }
    }

    static String keyForKid(String str, String str2) {
        int iIndexOf;
        if (str == null || str2 == null || str2.length() == 0) {
            return "";
        }
        String[] strArrSplit = str2.split(",");
        int i = 0;
        while (i < str.length() && (iIndexOf = str.indexOf("\"kid\"", i)) >= 0) {
            int i2 = iIndexOf + 5;
            String strSubstring = str.substring(iIndexOf);
            String strField = field(strSubstring, "kid");
            String strField2 = field(strSubstring, "key");
            if (strField != null && strField2 != null) {
                String strTrim = strField.replace("-", "").trim();
                for (String str3 : strArrSplit) {
                    if (str3.trim().equalsIgnoreCase(strTrim)) {
                        return strField2.trim();
                    }
                }
            }
            i = i2;
        }
        return "";
    }

    static String metadata(String str, String str2) throws IOException {
        HttpURLConnection httpURLConnectionOpen = open(METADATA_BASE + str + "?market=from_token", null, null);
        httpURLConnectionOpen.setRequestProperty("accept", "application/json");
        if (str2 != null && str2.length() > 0) {
            httpURLConnectionOpen.setRequestProperty("authorization", "Bearer " + str2);
        }
        try {
            int responseCode = httpURLConnectionOpen.getResponseCode();
            if (responseCode < 200 || responseCode >= 300) {
                throw new IOException("metadata HTTP " + responseCode);
            }
            String strBody = body(httpURLConnectionOpen.getInputStream());
            httpURLConnectionOpen.disconnect();
            return strBody;
        } catch (Throwable thCaught) {
            httpURLConnectionOpen.disconnect();
            throw thCaught;
        }
    }

    /** Reads the whole object with a HEAD request, falling back to a one-byte range request. */
    static long probe(String url, String bearer) throws Exception {
        try {
            HttpURLConnection head = open(url, bearer, null);
            try {
                head.setRequestMethod("HEAD");
                if (head.getResponseCode() < 300) {
                    long length = head.getContentLengthLong();
                    return length > 0 ? length : 0L;
                }
            } finally {
                head.disconnect();
            }
        } catch (IOException ignored) {
            // Servers that refuse HEAD are probed with a range request below.
        }
        HttpURLConnection range = open(url, bearer, "bytes=0-0");
        try {
            int code = range.getResponseCode();
            if (code >= 200 && code < 300) {
                return contentRangeTotal(range.getHeaderField("content-range"));
            }
            return 0L;
        } finally {
            range.disconnect();
        }
    }

    /**
     * Reads a byte range into the sink.
     *
     * @param url    CDN address
     * @param bearer web player bearer token
     * @param start  first byte to keep
     * @param end    last byte to request, or a negative value for "to the end"
     * @param sink   receiver of the bytes
     */
    private static Reply pump(String url, String bearer, long start, long end, Sink sink) throws IOException {
        String range;
        if (end < 0) {
            range = start > 0 ? "bytes=" + start + "-" : null;
        } else {
            range = "bytes=" + start + "-" + end;
        }
        HttpURLConnection connection = open(url, bearer, range);
        try {
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("cdn HTTP " + code);
            }
            Reply reply = new Reply();
            reply.partial = code == 206;
            long total = reply.partial
                    ? contentRangeTotal(connection.getHeaderField("content-range"))
                    : connection.getContentLengthLong();
            if (total > 0) {
                sink.length(total);
            }
            if (!reply.partial || start == 0) {
                start = 0;
            }
            InputStream in = connection.getInputStream();
            byte[] buffer = new byte[BUFFER_BYTES];
            try {
                while (true) {
                    int read = in.read(buffer);
                    if (read < 0) {
                        break;
                    }
                    if (read == 0) {
                        continue;
                    }
                    int skip = 0;
                    if (start > 0) {
                        skip = (int) Math.min(start, read);
                        start -= skip;
                        read -= skip;
                    }
                    if (read <= 0) {
                        continue;
                    }
                    sink.write(buffer, skip, read);
                    reply.delivered += read;
                }
            } finally {
                in.close();
            }
            if (start > 0) {
                throw new IOException("short range response");
            }
            connection.disconnect();
            return reply;
        } catch (Throwable error) {
            connection.disconnect();
            throw error;
        }
    }

    static long transfer(String str, String str2, long j, long j2, long j3, Sink sink) throws IOException {
        if (j <= 0 || j2 <= 0 || j <= j3) {
            return pump(str, str2, 0L, -1L, sink).delivered;
        }
        long j4 = 0;
        long j5 = 0;
        while (j4 < j) {
            long j6 = j4 + j2;
            Reply replyPump = pump(str, str2, j4, j6 >= j ? -1L : j6 - 1, sink);
            j5 += replyPump.delivered;
            if (!replyPump.partial) {
                break;
            }
            if (replyPump.delivered <= 0) {
                throw new IOException("empty range response");
            }
            j4 += replyPump.delivered;
        }
        if (j5 != j) {
            throw new IOException("incomplete transfer " + j5 + "/" + j);
        }
        return j5;
    }

    static long durationMs(File file) throws IOException {
        RandomAccessFile randomAccessFile = new RandomAccessFile(file, "r");
        try {
            return durationMs(randomAccessFile, 0L, randomAccessFile.length());
        } finally {
            randomAccessFile.close();
        }
    }

    static long contentRangeTotal(String str) {
        int iLastIndexOf;
        if (str == null || (iLastIndexOf = str.lastIndexOf(47)) < 0) {
            return 0L;
        }
        String strTrim = str.substring(iLastIndexOf + 1).trim();
        if (strTrim.length() == 0 || strTrim.charAt(0) == '*') {
            return 0L;
        }
        try {
            long j = Long.parseLong(strTrim);
            if (j > 0) {
                return j;
            }
            return 0L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    static List<String> fileIds(String str) {
        List<Entry> listEntries = entries(str);
        int i = Integer.MAX_VALUE;
        for (Entry entry : listEntries) {
            if (entry.depth < i) {
                i = entry.depth;
            }
        }
        ArrayList<Entry> arrayList = new ArrayList();
        ArrayList arrayList2 = new ArrayList();
        for (Entry entry2 : listEntries) {
            if (entry2.depth == i) {
                arrayList.add(entry2);
            } else {
                arrayList2.add(entry2);
            }
        }
        Collections.sort(arrayList2, new Comparator<Entry>() {
            @Override
            public int compare(Entry entry3, Entry entry4) {
                if (entry3.bitrate != entry4.bitrate) {
                    return entry4.bitrate - entry3.bitrate;
                }
                return entry3.order - entry4.order;
            }
        });
        arrayList.addAll(arrayList2);
        ArrayList arrayList3 = new ArrayList();
        for (Entry entry3 : arrayList) {
            if (!arrayList3.contains(entry3.fileId)) {
                arrayList3.add(entry3.fileId);
            }
        }
        return arrayList3;
    }

    static int markers(String str, String str2) {
        int length = 0;
        if (str == null) {
            return 0;
        }
        int i = 0;
        while (true) {
            int iIndexOf = str.indexOf("\"" + str2 + "\"", length);
            if (iIndexOf < 0) {
                return i;
            }
            i++;
            length = iIndexOf + str2.length() + 2;
        }
    }

    static int formatBitrate(String str) {
        if (str == null) {
            return 0;
        }
        int length = str.length();
        while (length > 0 && !Character.isDigit(str.charAt(length - 1))) {
            length--;
        }
        if (length == 0) {
            return 0;
        }
        int i = length;
        while (i > 0 && Character.isDigit(str.charAt(i - 1))) {
            i--;
        }
        try {
            return Integer.parseInt(str.substring(i, length));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static boolean durationMatches(long j, long j2) {
        return Math.abs(j - j2) <= Math.max(2000L, j2 / 100);
    }

    static void requireDuration(long j, long j2) throws IOException {
        if (j <= 0 || j2 <= 0) {
            throw new IOException("track duration unavailable");
        }
        if (!durationMatches(j, j2)) {
            throw new IOException("incomplete or mismatched output " + j + "ms of " + j2 + "ms");
        }
    }

    private static HttpURLConnection open(String str, String str2, String str3) throws IOException {
        HttpURLConnection httpURLConnection = (HttpURLConnection) new URL(str).openConnection();
        httpURLConnection.setInstanceFollowRedirects(true);
        httpURLConnection.setConnectTimeout(8000);
        httpURLConnection.setReadTimeout(20000);
        httpURLConnection.setRequestProperty("accept-encoding", "identity");
        if (str2 != null && str2.length() > 0) {
            httpURLConnection.setRequestProperty("user-agent", str2);
        }
        if (str3 != null) {
            httpURLConnection.setRequestProperty("range", str3);
        }
        return httpURLConnection;
    }

    private static String body(InputStream inputStream) throws IOException {
        try {
            ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            byte[] bArr = new byte[8192];
            while (true) {
                int i = inputStream.read(bArr);
                if (i >= 0) {
                    if (i > 0) {
                        byteArrayOutputStream.write(bArr, 0, i);
                    }
                } else {
                    return new String(byteArrayOutputStream.toByteArray(), StandardCharsets.UTF_8);
                }
            }
        } finally {
            inputStream.close();
        }
    }

    private static List<Entry> entries(String str) {
        int iIndexOf;
        int iIndexOf2;
        int i;
        int iIndexOf3;
        int bitrate;
        ArrayList arrayList = new ArrayList();
        if (str == null) {
            return arrayList;
        }
        int i2 = 0;
        int i3 = 0;
        while (i2 < str.length() && (iIndexOf = str.indexOf("\"file_id\"", i2)) >= 0 && (iIndexOf2 = str.indexOf(34, iIndexOf + 9)) >= 0 && (iIndexOf3 = str.indexOf(34, (i = iIndexOf2 + 1))) >= 0) {
            String strSubstring = str.substring(i, iIndexOf3);
            int iIndexOf4 = str.indexOf(125, iIndexOf3);
            String strSubstring2 = iIndexOf4 < 0 ? str.substring(iIndexOf3 + 1) : str.substring(iIndexOf3 + 1, iIndexOf4);
            int iLastIndexOf = str.lastIndexOf(123, iIndexOf);
            if (iLastIndexOf < 0) {
                iLastIndexOf = 0;
            }
            String strSubstring3 = str.substring(iLastIndexOf, iIndexOf);
            String str2 = strSubstring3 + strSubstring2;
            if (str2.contains("\"width\"") || str2.contains("\"height\"")) {
                i2 = iIndexOf3 + 1;
            } else {
                String strField = field(strSubstring2, "bitrate");
                if (strField == null) {
                    strField = field(strSubstring3, "bitrate");
                }
                if (strField == null) {
                    bitrate = 0;
                } else {
                    try {
                        bitrate = Integer.parseInt(strField.trim());
                    } catch (NumberFormatException e) {
                        bitrate = 0;
                    }
                }
                if (bitrate <= 0) {
                    String strField2 = field(strSubstring2, "format");
                    if (strField2 == null) {
                        strField2 = field(strSubstring3, "format");
                    }
                    bitrate = formatBitrate(strField2);
                }
                if (bitrate <= 0) {
                    bitrate = DEFAULT_BITRATE;
                }
                arrayList.add(new Entry(strSubstring, bitrate, depthAt(str, iIndexOf), i3));
                i2 = iIndexOf3 + 1;
                i3++;
            }
        }
        return arrayList;
    }

    private static String field(String str, String str2) {
        int iIndexOf;
        int iIndexOf2;
        if (str == null || (iIndexOf = str.indexOf("\"" + str2 + "\"")) < 0 || (iIndexOf2 = str.indexOf(58, iIndexOf + str2.length() + 2)) < 0) {
            return null;
        }
        while (true) {
            iIndexOf2++;
            if (iIndexOf2 >= str.length() || (str.charAt(iIndexOf2) != ' ' && str.charAt(iIndexOf2) != '\t')) {
                break;
            }
        }
        if (iIndexOf2 >= str.length()) {
            return null;
        }
        if (str.charAt(iIndexOf2) == '\"') {
            int i = iIndexOf2 + 1;
            int iIndexOf3 = str.indexOf(34, i);
            if (iIndexOf3 < 0) {
                return null;
            }
            return str.substring(i, iIndexOf3);
        }
        int i2 = iIndexOf2;
        while (i2 < str.length() && str.charAt(i2) != ',' && str.charAt(i2) != '}' && str.charAt(i2) != ']') {
            i2++;
        }
        return str.substring(iIndexOf2, i2).trim();
    }

    private static int depthAt(String str, int i) {
        int i2 = 0;
        boolean z = false;
        for (int i3 = 0; i3 < i; i3++) {
            char cCharAt = str.charAt(i3);
            if (cCharAt == '\"') {
                z = !z;
            } else if (!z) {
                if (cCharAt == '{' || cCharAt == '[') {
                    i2++;
                } else if (cCharAt == '}' || cCharAt == ']') {
                    i2--;
                }
            }
        }
        return i2;
    }

    private static long durationMs(RandomAccessFile randomAccessFile, long j, long j2) throws IOException {
        long[] jArrBox;
        while (8 + j <= j2 && (jArrBox = box(randomAccessFile, j, j2)) != null) {
            if (jArrBox[2] == 1836019574) {
                return movie(randomAccessFile, jArrBox[3] + j, j + jArrBox[0]);
            }
            j += jArrBox[0];
        }
        return 0L;
    }

    private static long movie(RandomAccessFile randomAccessFile, long j, long j2) throws IOException {
        long j3;
        long j4 = j;
        long j5 = 0;
        long j6 = 0;
        long jMehd = 0;
        while (true) {
            if (8 + j4 > j2) {
                j3 = 0;
                break;
            }
            long[] jArrBox = box(randomAccessFile, j4, j2);
            if (jArrBox == null) {
                j3 = 0;
                break;
            }
            if (jArrBox[2] == 1836476516) {
                randomAccessFile.seek(jArrBox[3] + j4);
                int unsignedByte = randomAccessFile.readUnsignedByte();
                randomAccessFile.skipBytes(3);
                randomAccessFile.skipBytes(unsignedByte == 1 ? 16 : 8);
                j5 = ((long) randomAccessFile.readInt()) & 4294967295L;
                j6 = unsignedByte == 1 ? randomAccessFile.readLong() : ((long) randomAccessFile.readInt()) & 4294967295L;
            } else if (jArrBox[2] == 1836475768) {
                jMehd = mehd(randomAccessFile, jArrBox[3] + j4, jArrBox[0] + j4);
            }
            j4 += jArrBox[0];
        }
        if (j5 <= j3) {
            return j3;
        }
        if (j6 <= j3) {
            j6 = jMehd;
        }
        return j6 <= j3 ? j3 : Math.round((j6 * 1000.0d) / j5);
    }

    private static long mehd(RandomAccessFile randomAccessFile, long j, long j2) throws IOException {
        long[] jArrBox;
        while (8 + j <= j2 && (jArrBox = box(randomAccessFile, j, j2)) != null) {
            if (jArrBox[2] == 1835362404) {
                randomAccessFile.seek(j + jArrBox[3]);
                int unsignedByte = randomAccessFile.readUnsignedByte();
                randomAccessFile.skipBytes(3);
                return unsignedByte == 1 ? randomAccessFile.readLong() : ((long) randomAccessFile.readInt()) & 4294967295L;
            }
            j += jArrBox[0];
        }
        return 0L;
    }

    private static long[] box(RandomAccessFile randomAccessFile, long j, long j2) throws IOException {
        long j3 = 8;
        if (j + 8 > j2) {
            return null;
        }
        randomAccessFile.seek(j);
        long j4 = ((long) randomAccessFile.readInt()) & 4294967295L;
        long j5 = 4294967295L & ((long) randomAccessFile.readInt());
        if (j4 == 1) {
            j3 = 16;
            if (j + 16 > j2) {
                return null;
            }
            j4 = randomAccessFile.readLong();
        }
        if (j4 == 0) {
            j4 = j2 - j;
        }
        if (j4 < j3 || j + j4 > j2) {
            return null;
        }
        return new long[]{j4, 0, j5, j3};
    }
}
