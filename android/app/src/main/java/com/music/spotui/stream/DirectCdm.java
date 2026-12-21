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

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaCrypto;
import android.media.MediaDrm;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.Log;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;

public final class DirectCdm {
    private static final int CANONICAL_CHANNELS = 2;
    private static final double MIN_COVERAGE = 0.9d;
    public static final UUID WIDEVINE = new UUID(-1301668207276963122L, -6645017420763422227L);

    public static short quantize(float f) {
        float f2 = 1.0f;
        if (f > 1.0f) {
            f = f2;
        } else {
            f2 = -1.0f;
            if (f < -1.0f) {
                f = f2;
            }
        }
        return (short) (f * 32767.0f);
    }

    private DirectCdm() {
    }

    private static final String LOG_TAG = "SpotishitDirect";

    /**
     * Downloads a Widevine licence for the encrypted asset and decrypts it into a WAV file.
     *
     * @param assetPath   downloaded, still-encrypted M4A file
     * @param psshBase64  seektable pssh payload in base64, or null
     * @param bearer      web player bearer token
     * @param clientToken Spotify client token
     * @param appVersion  Spotify app version header
     * @param licenseUrl  licence endpoint
     * @param wavPath     destination WAV file
     * @return wavPath
     */
    public static String decryptToWav(
            String assetPath,
            String psshBase64,
            String bearer,
            String clientToken,
            String appVersion,
            String licenseUrl,
            String wavPath) throws Exception {
        StringBuilder log = new StringBuilder();
        byte[] seektable = (psshBase64 == null || psshBase64.isEmpty())
                ? new byte[0]
                : Base64.getDecoder().decode(psshBase64);
        byte[] payload = stripBox(seektable);
        byte[] assetPssh = assetPssh(assetPath);
        byte[] box;
        if (assetPssh != null && assetPssh.length > BOX_HEADER) {
            line(log, "pssh_asset kid=" + kidsOf(assetPssh));
            box = assetPssh;
            payload = stripBox(assetPssh);
        } else {
            line(log, "pssh_seektable kid=" + kidsOf(seektable));
            box = payload;
        }
        long[] index = scan(assetPath);
        line(log, "asset_bytes=" + new File(assetPath).length()
                + " samples=" + index[0] + " crypto=" + index[1]
                + " sample_bytes=" + index[2] + " last_us=" + index[3]);
        MediaDrm drm = new MediaDrm(WIDEVINE);
        try {
            probeLevel(drm, log);
            byte[] session = openSession(drm, log);
            if (session == null) {
                try {
                    provision(drm);
                    line(log, "provisioned");
                } catch (Throwable error) {
                    line(log, "provision failed (" + message(error) + ")");
                }
                try {
                    session = drm.openSession();
                    line(log, "openSession after provision="
                            + (session == null ? "null" : String.valueOf(session.length)));
                } catch (Throwable error) {
                    line(log, "openSession after provision failed (" + message(error) + ")");
                }
            }
            byte[] challenge = null;
            Throwable last = null;
            String[][] variants = {
                {"session+box", "session", "box"},
                {"null+box", "null", "box"},
                {"session+payload", "session", "payload"},
                {"null+payload", "null", "payload"},
            };
            for (String[] variant : variants) {
                if (challenge != null) {
                    break;
                }
                try {
                    byte[] initData = "box".equals(variant[2]) ? box : payload;
                    byte[] sessionId = "session".equals(variant[1]) ? session : null;
                    MediaDrm.KeyRequest request = drm.getKeyRequest(
                            sessionId, initData, "audio/mp4", MediaDrm.KEY_TYPE_STREAMING, null);
                    byte[] data = request == null ? null : request.getData();
                    if (data != null && data.length > 0) {
                        line(log, "challenge=" + data.length + " via " + variant[0]);
                        challenge = data;
                    } else {
                        line(log, "empty challenge via " + variant[0]);
                    }
                } catch (Throwable error) {
                    last = error;
                    line(log, "getKeyRequest " + variant[0] + " failed (" + message(error) + ")");
                }
            }
            if (challenge == null) {
                throw new IllegalStateException(
                        "no widevine challenge (" + (last == null ? "" : message(last)) + ")");
            }
            line(log, "challenge_bytes=" + challenge.length);
            byte[] licence;
            try {
                licence = post(licenseUrl, challenge, bearer, clientToken, appVersion);
            } catch (Throwable error) {
                line(log, "license failed: " + message(error));
                throw error;
            }
            line(log, "license_bytes=" + licence.length);
            if (session == null) {
                session = drm.openSession();
            }
            describe(drm, log);
            drm.provideKeyResponse(session, licence);
            line(log, "keys accepted");
            probeSecurePath(drm, session, log);
            keyStatus(drm, session, log);
            MediaCrypto crypto = new MediaCrypto(WIDEVINE, session);
            try {
                decode(assetPath, crypto, wavPath, index, log);
            } finally {
                crypto.release();
            }
            drm.release();
            writeLog(wavPath, log);
            return wavPath;
        } catch (Throwable error) {
            try {
                drm.release();
            } catch (Throwable ignored) {
                // The CDM may already be released by the failed step.
            }
            writeLog(wavPath, log);
            throw error;
        }
    }

    /**
     * Decrypts an encrypted asset into a WAV file with the keys of a DRM session that is already
     * open in this process, for example the session of the player that is playing the same
     * asset. No licence request is made.
     *
     * @param assetPath downloaded, still-encrypted M4A file
     * @param sessionId id of an open Widevine session that holds the asset's keys
     * @param wavPath   destination WAV file
     * @return the number of decoded PCM frames
     */
    public static long decryptWithOpenSession(String assetPath, byte[] sessionId, String wavPath) throws Exception {
        StringBuilder log = new StringBuilder();
        long[] index = scan(assetPath);
        line(log, "open-session decode asset_bytes=" + new File(assetPath).length()
                + " samples=" + index[0] + " crypto=" + index[1]
                + " sample_bytes=" + index[2] + " last_us=" + index[3]);
        if (index[0] <= 0) {
            throw new IllegalStateException("the encrypted asset has no readable samples");
        }
        MediaCrypto crypto = new MediaCrypto(WIDEVINE, sessionId);
        try {
            return decode(assetPath, crypto, wavPath, index, log);
        } finally {
            crypto.release();
            writeLog(wavPath, log);
        }
    }

    private static final int BOX_HEADER = 32;

    private static byte[] stripBox(byte[] data) {
        if (data.length > BOX_HEADER
                && data[4] == 'p' && data[5] == 's' && data[6] == 's' && data[7] == 'h') {
            byte[] payload = new byte[data.length - BOX_HEADER];
            System.arraycopy(data, BOX_HEADER, payload, 0, payload.length);
            return payload;
        }
        return data;
    }

    private static byte[] openSession(MediaDrm drm, StringBuilder log) {
        try {
            byte[] session = drm.openSession();
            line(log, "openSession=" + (session == null ? "null" : String.valueOf(session.length)));
            return session;
        } catch (Throwable error) {
            line(log, "openSession failed (" + message(error) + ")");
            return null;
        }
    }

    private static void describe(MediaDrm drm, StringBuilder log) {
        try {
            line(log, "cdm version=" + drm.getPropertyString("version")
                    + " security=" + drm.getPropertyString("securityLevel")
                    + " hdcp=" + drm.getPropertyString("maxHdcpLevel"));
        } catch (Throwable error) {
            line(log, "cdm properties failed: " + message(error));
        }
    }

    private static void keyStatus(MediaDrm drm, byte[] session, StringBuilder log) {
        try {
            Map<String, String> status = drm.queryKeyStatus(session);
            line(log, "key_status size=" + (status == null ? -1 : status.size())
                    + " keys=" + (status == null ? "?" : status.toString()));
        } catch (Throwable error) {
            line(log, "key status failed: " + message(error));
        }
    }

    private static void writeLog(String wavPath, StringBuilder log) {
        try {
            FileOutputStream out = new FileOutputStream(wavPath + ".log");
            out.write(log.toString().getBytes("UTF-8"));
            out.close();
        } catch (Throwable ignored) {
            // The log file is diagnostic only.
        }
        Log.i(LOG_TAG, log.toString().replace("\n", " "));
    }

    private static void probeSecurePath(MediaDrm mediaDrm, byte[] bArr, StringBuilder sb) {
        try {
            MediaCrypto mediaCrypto = new MediaCrypto(WIDEVINE, bArr);
            try {
                line(sb, "secure_required audio=" + mediaCrypto.requiresSecureDecoderComponent("audio/mp4a-latm") + " video=" + mediaCrypto.requiresSecureDecoderComponent("video/avc"));
                mediaCrypto.release();
            } catch (Throwable th) {
                mediaCrypto.release();
                throw th;
            }
        } catch (Throwable th2) {
            line(sb, "secure probe failed: " + message(th2));
        }
        try {
            MediaCodecList mediaCodecList = new MediaCodecList(1);
            StringBuilder sb2 = new StringBuilder();
            MediaCodecInfo[] codecInfos = mediaCodecList.getCodecInfos();
            for (int i = 0; i < codecInfos.length; i++) {
                if (!codecInfos[i].isEncoder()) {
                    for (String str : codecInfos[i].getSupportedTypes()) {
                        if ("audio/mp4a-latm".equalsIgnoreCase(str)) {
                            sb2.append(codecInfos[i].getName());
                            sb2.append(' ');
                        }
                    }
                }
            }
            line(sb, "aac_codecs=" + String.valueOf(sb2));
        } catch (Throwable th3) {
            line(sb, "codec list failed: " + message(th3));
        }
    }

    /** Counts the samples of the encrypted asset: total, encrypted, bytes and last presentation time. */
    private static long[] scan(String path) {
        MediaExtractor extractor = new MediaExtractor();
        ByteBuffer buffer = ByteBuffer.allocateDirect(16384);
        MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();
        long samples = 0;
        long encrypted = 0;
        long bytes = 0;
        long lastUs = -1;
        try {
            extractor.setDataSource(path);
            int track = audioTrack(extractor);
            if (track < 0) {
                return new long[]{0, 0, 0, -1};
            }
            extractor.selectTrack(track);
            while (true) {
                int size;
                try {
                    size = extractor.readSampleData(buffer, 0);
                } catch (Throwable error) {
                    break;
                }
                if (size < 0) {
                    break;
                }
                bytes += size;
                samples++;
                lastUs = extractor.getSampleTime();
                try {
                    if (extractor.getSampleCryptoInfo(cryptoInfo)) {
                        encrypted++;
                    }
                } catch (Throwable ignored) {
                    // Samples without crypto information are counted as clear.
                }
                if (!extractor.advance()) {
                    break;
                }
            }
        } catch (Throwable ignored) {
            // A truncated asset still reports the samples read so far.
        } finally {
            try {
                extractor.release();
            } catch (Throwable ignored) {
                // Nothing left to release.
            }
        }
        return new long[]{samples, encrypted, bytes, lastUs};
    }

    private static int audioTrack(MediaExtractor mediaExtractor) {
        for (int i = 0; i < mediaExtractor.getTrackCount(); i++) {
            String string = mediaExtractor.getTrackFormat(i).getString("mime");
            if (string != null && string.startsWith("audio/")) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Decodes the encrypted asset through a Widevine-secured MediaCodec and writes 16-bit PCM into
     * a WAV file at the requested sample rate.
     *
     * @param assetPath encrypted M4A file
     * @param crypto    crypto session holding the licence keys
     * @param wavPath   destination WAV file
     * @param index     sample counts from {@link #scan(String)}
     * @param log       diagnostic log
     * @return number of decoded frames
     */
    private static int decode(
            String assetPath,
            MediaCrypto crypto,
            String wavPath,
            long[] index,
            StringBuilder log) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        PcmSink sink = null;
        long secureSamples = 0;
        long clearSamples = 0;
        int rate = 44100;
        try {
            extractor.setDataSource(assetPath);
            int track = audioTrack(extractor);
            if (track < 0) {
                throw new IllegalStateException("no audio track");
            }
            MediaFormat format = extractor.getTrackFormat(track);
            extractor.selectTrack(track);
            String mime = format.getString("mime");
            if (format.containsKey("sample-rate")) {
                rate = format.getInteger("sample-rate");
            }
            int channels = format.containsKey("channel-count") ? format.getInteger("channel-count") : 0;
            line(log, "input=" + mime + "/" + rate + "/" + channels);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, crypto, 0);
            codec.start();
            line(log, "decoder=" + codec.getName()
                    + " secure_required=" + crypto.requiresSecureDecoderComponent(mime));
            sink = new PcmSink(wavPath, rate);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            try {
                while (!outputDone) {
                    if (!inputDone) {
                        int inputIndex = codec.dequeueInputBuffer(10000L);
                        if (inputIndex >= 0) {
                            ByteBuffer input = codec.getInputBuffer(inputIndex);
                            int size = input == null ? -1 : extractor.readSampleData(input, 0);
                            if (size < 0) {
                                codec.queueInputBuffer(inputIndex, 0, 0, 0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                long time = extractor.getSampleTime();
                                if (extractor.getSampleCryptoInfo(cryptoInfo)) {
                                    if (secureSamples == 0) {
                                        line(log, "first_secure_sample bytes=" + size
                                                + " time_us=" + time
                                                + " subsamples=" + cryptoInfo.numSubSamples
                                                + " mode=" + cryptoInfo.mode
                                                + " clear=" + firstOf(cryptoInfo.numBytesOfClearData)
                                                + " encrypted=" + firstOf(cryptoInfo.numBytesOfEncryptedData));
                                    }
                                    codec.queueSecureInputBuffer(inputIndex, 0, cryptoInfo, time, 0);
                                    secureSamples++;
                                } else {
                                    codec.queueInputBuffer(inputIndex, 0, size, time, 0);
                                    clearSamples++;
                                }
                                extractor.advance();
                            }
                        }
                    }
                    int outputIndex = codec.dequeueOutputBuffer(info, 10000L);
                    if (outputIndex >= 0) {
                        // Codec configuration buffers carry no audio and are not written.
                        if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            ByteBuffer output = codec.getOutputBuffer(outputIndex);
                            if (output != null) {
                                output.limit(Math.min(output.capacity(), info.offset + info.size));
                                sink.write(output, info.offset, info.size);
                            }
                        }
                        outputDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        codec.releaseOutputBuffer(outputIndex, false);
                    } else if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat outputFormat = codec.getOutputFormat();
                        int outRate = outputFormat.containsKey("sample-rate")
                                ? outputFormat.getInteger("sample-rate") : sink.rate;
                        int outChannels = outputFormat.containsKey("channel-count")
                                ? outputFormat.getInteger("channel-count") : sink.channels;
                        // A decoder may deliver 32-bit float PCM (AudioFormat.ENCODING_PCM_FLOAT,
                        // value 4); the sink converts it to 16-bit samples.
                        boolean floats = outputFormat.containsKey("pcm-encoding")
                                && outputFormat.getInteger("pcm-encoding") == 4;
                        sink.format(outRate, outChannels, floats);
                        line(log, "pcm_format=" + outRate + "/" + outChannels + (floats ? " float" : " s16"));
                    }
                }
            } catch (Throwable error) {
                line(log, "decode_error=" + error.getClass().getSimpleName() + ": " + message(error)
                        + " buffers=" + sink.buffers + " secure=" + secureSamples + " clear=" + clearSamples);
                throw error;
            }
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                    // The decoder may already be stopped by a failed configuration.
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                    // Nothing left to release.
                }
            }
            extractor.release();
            if (sink != null) {
                sink.close();
            }
        }
        line(log, "secure=" + secureSamples + " clear=" + clearSamples + " " + sink.describe());
        if (sink.frames <= 0) {
            throw new IllegalStateException("the decrypted stream produced no audio");
        }
        if (sink.peak < 256) {
            throw new IllegalStateException("the decrypted stream is silent");
        }
        long samples = index[0] > 0 ? index[0] : secureSamples + clearSamples;
        // Each AAC access unit holds 1024 frames at the input rate; the sink's rate converts the
        // count to output frames.
        long expected = ((1024 * samples) * ((long) sink.rate)) / ((long) Math.max(1, rate));
        if (expected > 0 && sink.frames < (expected * MIN_COVERAGE)) {
            throw new IllegalStateException("only " + seconds(sink.frames, sink.rate)
                    + " of " + seconds(expected, sink.rate) + " decoded (samples=" + samples
                    + " secure=" + secureSamples + " clear=" + clearSamples + ")");
        }
        if (sink.silentFrames * 4 > Math.max(1L, sink.frames)) {
            throw new IllegalStateException("the decode is "
                    + ((sink.silentFrames * 100) / Math.max(1L, sink.frames))
                    + "% silence (longest run " + seconds(sink.longestSilent, sink.rate) + "s)");
        }
        return (int) sink.frames;
    }

    /** Returns the first entry of a subsample size array, or 0 when there is none. */
    private static int firstOf(int[] values) {
        return values == null || values.length == 0 ? 0 : values[0];
    }

    public static String seconds(long j, int i) {
        return String.valueOf(Math.round((j * 10.0d) / ((double) Math.max(1, i))) / 10.0d);
    }

    private static void line(StringBuilder sb, String str) {
        sb.append(str);
        sb.append('\n');
    }

    private static byte[] assetPssh(String str) {
        char c;
        char c2;
        long j;
        try {
            RandomAccessFile randomAccessFile = new RandomAccessFile(str, "r");
            try {
                long length = randomAccessFile.length();
                long j2 = 0;
                while (j2 + 8 < length) {
                    randomAccessFile.seek(j2);
                    char c3 = 16;
                    byte[] bArr = new byte[16];
                    int i = 0;
                    int i2 = 8;
                    randomAccessFile.readFully(bArr, 0, 8);
                    char c4 = 2;
                    long j3 = ((((long) bArr[1]) & 255) << 16) | ((((long) bArr[0]) & 255) << 24) | ((((long) bArr[CANONICAL_CHANNELS]) & 255) << 8) | (((long) bArr[3]) & 255);
                    int i3 = 4;
                    String str2 = new String(bArr, 4, 4, "ISO-8859-1");
                    if (j3 == 1) {
                        randomAccessFile.readFully(bArr, 8, 8);
                        int i4 = 0;
                        j3 = 0;
                        while (i4 < 8) {
                            j3 = (j3 << 8) | (((long) bArr[i4 + 8]) & 255);
                            i4++;
                            c4 = c4;
                            c3 = c3;
                        }
                        c = c3;
                        c2 = c4;
                        j = 16;
                    } else {
                        c = 16;
                        c2 = CANONICAL_CHANNELS;
                        j = 8;
                    }
                    if (j3 <= 0) {
                        break;
                    }
                    long j4 = j3 + j2;
                    if (j4 > length) {
                        break;
                    }
                    if ("moov".equals(str2)) {
                        long j5 = j2 + j;
                        while (true) {
                            long j6 = j5 + 8;
                            if (j6 >= j4) {
                                break;
                            }
                            randomAccessFile.seek(j5);
                            byte[] bArr2 = new byte[i2];
                            randomAccessFile.readFully(bArr2, i, i2);
                            int i5 = i2;
                            long j7 = ((((long) bArr2[i]) & 255) << 24) | ((((long) bArr2[1]) & 255) << c) | ((((long) bArr2[c2]) & 255) << i5) | (((long) bArr2[3]) & 255);
                            String str3 = new String(bArr2, i3, i3, "ISO-8859-1");
                            if (j7 == 1) {
                                randomAccessFile.seek(j6);
                                int i6 = i5;
                                byte[] bArr3 = new byte[i6];
                                randomAccessFile.readFully(bArr3, 0, i6);
                                j7 = 0;
                                int i7 = 0;
                                while (i7 < i6) {
                                    j7 = (j7 << i6) | (((long) bArr3[i7]) & 255);
                                    i7++;
                                    i6 = 8;
                                }
                            }
                            if (j7 <= 0) {
                                break;
                            }
                            long j8 = j5 + j7;
                            if (j8 > j4) {
                                break;
                            }
                            if ("pssh".equals(str3)) {
                                int i8 = (int) j7;
                                byte[] bArr4 = new byte[i8];
                                randomAccessFile.seek(j5);
                                randomAccessFile.readFully(bArr4, 0, i8);
                                return bArr4;
                            }
                            j5 = j8;
                            i3 = 4;
                            i = 0;
                            i2 = 8;
                        }
                    }
                    j2 = j4;
                }
                return null;
            } finally {
                randomAccessFile.close();
            }
        } catch (Throwable unused) {
            return null;
        }
    }

    private static String kidsOf(byte[] bArr) {
        try {
            int i = 32;
            if (bArr.length <= 32 || bArr[4] != 112 || bArr[5] != 115 || bArr[6] != 115 || bArr[7] != 104) {
                i = 0;
            }
            StringBuilder sb = new StringBuilder();
            while (i < bArr.length) {
                long j = 0;
                int i2 = 0;
                long j2 = 0;
                while (i < bArr.length && i2 < 64) {
                    byte b = bArr[i];
                    i++;
                    j2 |= ((long) (b & 127)) << i2;
                    i2 += 7;
                    if ((b & 128) == 0) {
                        break;
                    }
                }
                int i3 = (int) (j2 >>> 3);
                int i4 = (int) (j2 & 7);
                if (i4 == 0) {
                    while (i < bArr.length) {
                        byte b2 = bArr[i];
                        i++;
                        if ((b2 & 128) == 0) {
                            break;
                        }
                    }
                } else if (i4 == CANONICAL_CHANNELS) {
                    int i5 = 0;
                    while (i < bArr.length && i5 < 64) {
                        byte b3 = bArr[i];
                        i++;
                        j |= ((long) (b3 & 127)) << i5;
                        i5 += 7;
                        if ((b3 & 128) == 0) {
                            break;
                        }
                    }
                    int i6 = (int) j;
                    if (i3 == CANONICAL_CHANNELS && i6 == 16 && i + i6 <= bArr.length) {
                        if (sb.length() > 0) {
                            sb.append(',');
                        }
                        for (int i7 = 0; i7 < i6; i7++) {
                            String hexString = Integer.toHexString(bArr[i + i7] & 255);
                            if (hexString.length() == 1) {
                                sb.append('0');
                            }
                            sb.append(hexString);
                        }
                    }
                    i += i6;
                } else if (i4 != 5) {
                    if (i4 != 1) {
                        break;
                    }
                    i += 8;
                } else {
                    i += 4;
                }
            }
            return sb.toString();
        } catch (Throwable unused) {
            return "?";
        }
    }

    private static long total(int[] iArr) {
        long j = 0;
        if (iArr != null) {
            for (int i : iArr) {
                j += (long) i;
            }
        }
        return j;
    }

    private static final class PcmSink {
        long buffers;
        long bytes;
        long carryEvents;
        boolean floats;
        long frames;
        long longestSilent;
        private final FileOutputStream output;
        private final String path;
        long peak;
        int rate;
        private long secondFrames;
        private long secondPeak;
        long silentFrames;
        long silentRun;
        long unaligned;
        private final TreeMap<Integer, Integer> sizes = new TreeMap<>();
        private final StringBuilder peaks = new StringBuilder();
        private byte[] carry = new byte[0];
        int channels = DirectCdm.CANONICAL_CHANNELS;

        PcmSink(String str, int i) throws Exception {
            this.path = str;
            this.rate = Math.max(1, i);
            FileOutputStream fileOutputStream = new FileOutputStream(str);
            this.output = fileOutputStream;
            DirectCdm.writeWavHeader(fileOutputStream, this.rate, DirectCdm.CANONICAL_CHANNELS);
        }

        void format(int i, int i2, boolean z) {
            this.rate = Math.max(1, i);
            this.channels = Math.max(1, i2);
            this.floats = z;
            this.carry = new byte[0];
        }

        void write(ByteBuffer byteBuffer, int i, int i2) throws Exception {
            this.buffers++;
            this.sizes.merge(Integer.valueOf(i2), 1, new BiFunction() {
                @Override
                public final Object apply(Object obj, Object obj2) {
                    return Integer.valueOf(Integer.sum(((Integer) obj).intValue(), ((Integer) obj2).intValue()));
                }
            });
            boolean z = this.floats;
            int i3 = DirectCdm.CANONICAL_CHANNELS;
            int i4 = (z ? 4 : DirectCdm.CANONICAL_CHANNELS) * this.channels;
            byte[] bArr = this.carry;
            int length = bArr.length + i2;
            byte[] bArr2 = new byte[length];
            int i5 = 0;
            System.arraycopy(bArr, 0, bArr2, 0, bArr.length);
            for (int i6 = 0; i6 < i2; i6++) {
                bArr2[this.carry.length + i6] = byteBuffer.get(i + i6);
            }
            int i7 = length / i4;
            if (length % i4 != 0) {
                this.unaligned++;
            }
            if (i7 <= 0) {
                this.carry = bArr2;
                return;
            }
            byte[] bArrCopyOfRange = Arrays.copyOfRange(bArr2, i4 * i7, length);
            this.carry = bArrCopyOfRange;
            if (bArrCopyOfRange.length > 0) {
                this.carryEvents++;
            }
            int i8 = i7 * 4;
            byte[] bArr3 = new byte[i8];
            long j = 0;
            int i9 = 0;
            int i10 = 0;
            while (i9 < i7) {
                int i11 = i5;
                while (i11 < i3) {
                    int i12 = this.channels;
                    int iMin = (i9 * i12) + Math.min(i11, i12 - 1);
                    short sQuantize = this.floats ? DirectCdm.quantize(DirectCdm.readFloat(bArr2, iMin * 4)) : DirectCdm.readShort(bArr2, iMin * DirectCdm.CANONICAL_CHANNELS);
                    long j2 = j;
                    long j3 = sQuantize < 0 ? -sQuantize : sQuantize;
                    j = j3 > j2 ? j3 : j2;
                    bArr3[i10] = (byte) (sQuantize & 255);
                    bArr3[i10 + 1] = (byte) ((sQuantize >> 8) & 255);
                    i10 += DirectCdm.CANONICAL_CHANNELS;
                    i11++;
                    i3 = DirectCdm.CANONICAL_CHANNELS;
                }
                i9++;
                i3 = DirectCdm.CANONICAL_CHANNELS;
                i5 = 0;
            }
            this.output.write(bArr3);
            long j4 = i7;
            this.frames += j4;
            this.bytes += (long) i8;
            if (j > this.peak) {
                this.peak = j;
            }
            if (j < 8) {
                this.silentFrames += j4;
                long j5 = this.silentRun + j4;
                this.silentRun = j5;
                if (j5 > this.longestSilent) {
                    this.longestSilent = j5;
                }
            } else {
                this.silentRun = 0L;
            }
            if (j > this.secondPeak) {
                this.secondPeak = j;
            }
            this.secondFrames += j4;
            while (true) {
                long j6 = this.secondFrames;
                int i13 = this.rate;
                if (j6 < i13) {
                    return;
                }
                this.secondFrames = j6 - ((long) i13);
                this.peaks.append(Character.forDigit((int) Math.min(15L, this.secondPeak >> 11), 16));
                this.secondPeak = 0L;
                if (this.peaks.length() > 120) {
                    this.peaks.delete(0, 60);
                }
            }
        }

        void close() throws Exception {
            this.output.close();
            DirectCdm.patchWavHeader(this.path, this.rate, DirectCdm.CANONICAL_CHANNELS, this.bytes);
        }

        String describe() {
            long j = this.frames;
            String strSeconds = DirectCdm.seconds(j, this.rate);
            int i = this.rate;
            return "frames=" + j + " seconds=" + strSeconds + " rate=" + i + " channels=" + this.channels + (this.floats ? " float" : " s16") + " buffers=" + this.buffers + " output_bytes=" + this.bytes + " peak=" + this.peak + " silent_frames=" + this.silentFrames + " longest_silent=" + DirectCdm.seconds(this.longestSilent, i) + "s carry_events=" + this.carryEvents + " unaligned_buffers=" + this.unaligned + " sizes=" + String.valueOf(this.sizes) + " peak_map=" + String.valueOf(this.peaks);
        }
    }

    public static short readShort(byte[] bArr, int i) {
        return (short) ((bArr[i + 1] << 8) | (bArr[i] & 255));
    }

    public static float readFloat(byte[] bArr, int i) {
        return Float.intBitsToFloat(((bArr[i + 3] & 255) << 24) | (bArr[i] & 255) | ((bArr[i + 1] & 255) << 8) | ((bArr[i + CANONICAL_CHANNELS] & 255) << 16));
    }

    private static void probeLevel(MediaDrm mediaDrm, StringBuilder sb) {
        try {
            line(sb, "level_before=" + mediaDrm.getPropertyString("securityLevel"));
        } catch (Throwable th) {
            line(sb, "level_before failed (" + message(th) + ")");
        }
        try {
            mediaDrm.setPropertyString("securityLevel", "L3");
            line(sb, "set L3 accepted");
        } catch (Throwable th2) {
            line(sb, "set L3 rejected (" + message(th2) + ")");
        }
        try {
            line(sb, "level_after=" + mediaDrm.getPropertyString("securityLevel"));
        } catch (Throwable th3) {
            line(sb, "level_after failed (" + message(th3) + ")");
        }
        try {
            line(sb, "vendor=" + mediaDrm.getPropertyString("vendor") + " version=" + mediaDrm.getPropertyString("version"));
        } catch (Throwable th4) {
            line(sb, "vendor failed (" + message(th4) + ")");
        }
    }

    private static void provision(MediaDrm mediaDrm) throws Exception {
        byte[] bArrRequest;
        MediaDrm.ProvisionRequest provisionRequest = mediaDrm.getProvisionRequest();
        if (provisionRequest == null) {
            throw new IllegalStateException("no provision request");
        }
        byte[] data = provisionRequest.getData();
        try {
            bArrRequest = request(provisionRequest.getDefaultUrl() + "&signedRequest=" + URLEncoder.encode(new String(data, "UTF-8"), "UTF-8"), new byte[0]);
        } catch (Throwable unused) {
            bArrRequest = request(provisionRequest.getDefaultUrl(), data);
        }
        mediaDrm.provideProvisionResponse(bArrRequest);
    }

    private static byte[] request(String str, byte[] bArr) throws Exception {
        InputStream errorStream;
        HttpURLConnection httpURLConnection = (HttpURLConnection) new URL(str).openConnection();
        httpURLConnection.setRequestMethod("POST");
        httpURLConnection.setConnectTimeout(15000);
        httpURLConnection.setReadTimeout(30000);
        httpURLConnection.setInstanceFollowRedirects(true);
        httpURLConnection.setRequestProperty("content-type", "application/octet-stream");
        httpURLConnection.setRequestProperty("accept", "*/*");
        httpURLConnection.setDoOutput(true);
        OutputStream outputStream = httpURLConnection.getOutputStream();
        try {
            outputStream.write(bArr);
            outputStream.close();
            int responseCode = httpURLConnection.getResponseCode();
            if (responseCode >= 200 && responseCode < 300) {
                errorStream = httpURLConnection.getInputStream();
            } else {
                errorStream = httpURLConnection.getErrorStream();
            }
            ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            if (errorStream != null) {
                byte[] bArr2 = new byte[16384];
                for (int i = errorStream.read(bArr2); i > 0; i = errorStream.read(bArr2)) {
                    byteArrayOutputStream.write(bArr2, 0, i);
                }
                errorStream.close();
            }
            httpURLConnection.disconnect();
            if (responseCode < 200 || responseCode >= 300) {
                throw new IllegalStateException("provisioning HTTP " + responseCode);
            }
            return byteArrayOutputStream.toByteArray();
        } catch (Throwable th) {
            outputStream.close();
            throw th;
        }
    }

    private static String message(Throwable th) {
        if (th == null) {
            return "none";
        }
        String message = th.getMessage();
        return (message == null || message.length() == 0) ? th.getClass().getSimpleName() : message;
    }

    private static byte[] post(String str, byte[] bArr, String str2, String str3, String str4) throws Exception {
        InputStream errorStream;
        HttpURLConnection httpURLConnection = (HttpURLConnection) new URL(str).openConnection();
        httpURLConnection.setRequestMethod("POST");
        httpURLConnection.setConnectTimeout(15000);
        httpURLConnection.setReadTimeout(30000);
        httpURLConnection.setDoOutput(true);
        httpURLConnection.setInstanceFollowRedirects(true);
        httpURLConnection.setRequestProperty("Content-Type", "application/octet-stream");
        httpURLConnection.setRequestProperty("user-agent", "Spotishit/1.8.410 AndroidXMedia3/1.10.1");
        if (str2 != null && str2.length() > 0) {
            httpURLConnection.setRequestProperty("Authorization", "Bearer " + str2);
        }
        if (str3 != null && str3.length() > 0) {
            httpURLConnection.setRequestProperty("client-token", str3);
        }
        if (str4 != null && str4.length() > 0) {
            httpURLConnection.setRequestProperty("spotify-app-version", str4);
        }
        OutputStream outputStream = httpURLConnection.getOutputStream();
        try {
            outputStream.write(bArr);
            outputStream.close();
            int responseCode = httpURLConnection.getResponseCode();
            if (responseCode >= 200 && responseCode < 300) {
                errorStream = httpURLConnection.getInputStream();
            } else {
                errorStream = httpURLConnection.getErrorStream();
            }
            ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            if (errorStream != null) {
                byte[] bArr2 = new byte[16384];
                for (int i = errorStream.read(bArr2); i > 0; i = errorStream.read(bArr2)) {
                    byteArrayOutputStream.write(bArr2, 0, i);
                }
                errorStream.close();
            }
            String strHeadersOf = headersOf(httpURLConnection);
            httpURLConnection.disconnect();
            if (responseCode < 200 || responseCode >= 300) {
                throw new IllegalStateException("licence server HTTP " + responseCode + " " + shorten(byteArrayOutputStream.toByteArray()) + strHeadersOf);
            }
            return byteArrayOutputStream.toByteArray();
        } catch (Throwable th) {
            outputStream.close();
            throw th;
        }
    }

    private static String headersOf(HttpURLConnection httpURLConnection) {
        try {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, List<String>> entry : httpURLConnection.getHeaderFields().entrySet()) {
                String lowerCase = entry.getKey() == null ? "" : entry.getKey().toLowerCase(Locale.US);
                if (lowerCase.indexOf("rate") >= 0 || lowerCase.indexOf("retry") >= 0 || lowerCase.indexOf("limit") >= 0) {
                    sb.append(' ');
                    sb.append(lowerCase);
                    sb.append('=');
                    sb.append(entry.getValue());
                }
            }
            return sb.toString();
        } catch (Throwable unused) {
            return "";
        }
    }

    private static String shorten(byte[] bArr) {
        try {
            String strTrim = new String(bArr, "UTF-8").replace("\n", " ").trim();
            return strTrim.length() > 300 ? strTrim.substring(0, 300) : strTrim;
        } catch (Exception unused) {
            return "";
        }
    }

    private static byte[] wavHeader(int i, int i2, long j) {
        byte[] bArr = new byte[44];
        bArr[0] = 82;
        bArr[1] = 73;
        bArr[CANONICAL_CHANNELS] = 70;
        bArr[3] = 70;
        putInt(bArr, 4, (int) (36 + j));
        bArr[8] = 87;
        bArr[9] = 65;
        bArr[10] = 86;
        bArr[11] = 69;
        bArr[12] = 102;
        bArr[13] = 109;
        bArr[14] = 116;
        bArr[15] = 32;
        putInt(bArr, 16, 16);
        bArr[20] = 1;
        bArr[22] = (byte) i2;
        putInt(bArr, 24, i);
        putInt(bArr, 28, i * i2 * CANONICAL_CHANNELS);
        bArr[32] = (byte) (i2 * CANONICAL_CHANNELS);
        bArr[34] = 16;
        bArr[36] = 100;
        bArr[37] = 97;
        bArr[38] = 116;
        bArr[39] = 97;
        putInt(bArr, 40, (int) j);
        return bArr;
    }

    public static void writeWavHeader(FileOutputStream fileOutputStream, int i, int i2) throws Exception {
        fileOutputStream.write(wavHeader(i, i2, 0L));
    }

    public static void patchWavHeader(String str, int i, int i2, long j) {
        try {
            RandomAccessFile randomAccessFile = new RandomAccessFile(str, "rw");
            randomAccessFile.seek(0L);
            randomAccessFile.write(wavHeader(i, i2, j));
            randomAccessFile.close();
        } catch (Exception unused) {
        }
    }

    private static void putInt(byte[] bArr, int i, int i2) {
        bArr[i] = (byte) (i2 & 255);
        bArr[i + 1] = (byte) ((i2 >>> 8) & 255);
        bArr[i + CANONICAL_CHANNELS] = (byte) ((i2 >>> 16) & 255);
        bArr[i + 3] = (byte) ((i2 >>> 24) & 255);
    }
}
