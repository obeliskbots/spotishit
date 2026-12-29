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

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.threads.Workers;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;

/**
 * Compresses completed PCM WAV playback-cache copies into compact AAC-LC M4A files on a
 * low-priority background thread so the playback cache retains many more tracks within its disk
 * budget. If encoding fails on a device, the original WAV file remains intact and registered.
 */
final class DirectCacheTranscoder {
    private static final String TAG = "SpotishitDirect";
    private static final String DOWNLOAD_CACHE = "com.music.spotui.data.preferences.DownloadCacheKt";
    private static final int AAC_BITRATE = 192_000;
    private static final long MIN_M4A_BYTES = 32L * 1024L;
    private static final long CODEC_TIMEOUT_US = 10_000L;
    private static final long CLOSED_CHECK_MS = 30_000L;

    private static final ExecutorService WORKER = Workers.single("spotishit-direct-encode", Thread.MIN_PRIORITY + 1);

    private DirectCacheTranscoder() {
    }

    /** Schedules asynchronous WAV-to-M4A compression and index update for a committed cache copy. */
    static void compressAsync(Context context, Object songObj, File wavFile) {
        if (context == null || songObj == null || wavFile == null || !wavFile.isFile()) return;
        final Context appContext = context.getApplicationContext();
        final String baseName = wavFile.getName().endsWith(".wav")
                ? wavFile.getName().substring(0, wavFile.getName().length() - 4)
                : wavFile.getName();
        final File m4aFile = new File(wavFile.getParentFile(), baseName + ".m4a");
        WORKER.execute(() -> {
            File tmp = null;
            try {
                if (!wavFile.isFile() || wavFile.length() < 64L * 1024L) return;
                writeThrough(wavFile);
                tmp = PlaybackStart.DirectPcmTap.createCachePart(wavFile.getParentFile(), baseName + "-enc-", ".m4a.part");
                long wavSize = wavFile.length();
                if (!encodeWavToM4a(wavFile, tmp) || !tmp.isFile() || tmp.length() < MIN_M4A_BYTES) {
                    if (tmp.exists()) tmp.delete();
                    return;
                }
                if (m4aFile.exists()) m4aFile.delete();
                if (!tmp.renameTo(m4aFile)) {
                    if (tmp.exists()) tmp.delete();
                    return;
                }
                // The compressed copy replaces the PCM capture only when playback would accept
                // it. Otherwise lookups would reject the compressed file after the verified PCM
                // capture had already been deleted, and the track would need a new licence.
                if (!(songObj instanceof com.music.spotui.data.entity.SongsModel)
                        || !com.music.spotui.data.preferences.DownloadCacheKt.isCompleteDirectCacheCopy(
                                m4aFile, (com.music.spotui.data.entity.SongsModel) songObj)) {
                    m4aFile.delete();
                    Log.w(TAG, "Kept uncompressed Direct playback cache " + wavFile.getName()
                            + ": compressed copy failed the length check");
                    return;
                }
                PlaybackReflect.stat(
                        DOWNLOAD_CACHE,
                        "addSpotifyCachedTrack",
                        appContext,
                        songObj,
                        m4aFile.getAbsolutePath(),
                        m4aFile.length());
                deleteWhenClosed(wavFile);
                Log.i(TAG, "Compressed Direct playback cache " + wavFile.getName() + " (" + (wavSize / 1024)
                        + " KB) -> " + m4aFile.getName() + " (" + (m4aFile.length() / 1024) + " KB)");
                com.music.spotui.cache.PlaybackCache.INSTANCE.scheduleSweep(5_000L);
            } catch (Throwable error) {
                if (tmp != null && tmp.exists()) tmp.delete();
                Log.w(TAG, "Direct playback cache compression skipped for " + wavFile.getName()
                        + ": " + error.getClass().getSimpleName());
            }
        });
    }

    /** Waits until the bytes of [file] are on the storage. */
    private static void writeThrough(File file) throws IOException {
        try (RandomAccessFile copy = new RandomAccessFile(file, "rw")) {
            copy.getFD().sync();
        }
    }

    /**
     * Removes the large WAV copy once no player has it open. A player that seeks opens its file
     * again, so removing the file under it would end the song there. Package-private for tests.
     */
    static void deleteWhenClosed(File wavFile) {
        if (!wavFile.isFile()) return;
        try {
            java.nio.file.attribute.BasicFileAttributes initial = java.nio.file.Files.readAttributes(
                    wavFile.toPath(), java.nio.file.attribute.BasicFileAttributes.class,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (initial.isRegularFile()) removeClosed(wavFile, initial, 0);
        } catch (IOException unavailable) {
            // Leave an unidentifiable file to the normal cache sweep.
        }
    }

    private static void removeClosed(File file, java.nio.file.attribute.BasicFileAttributes initial, int retries) {
        if (!file.isFile()) return;
        boolean busy = SongPlayer.isReadingFile(file.getPath());
        if (!busy) {
            try {
                java.nio.file.attribute.BasicFileAttributes current = java.nio.file.Files.readAttributes(
                        file.toPath(), java.nio.file.attribute.BasicFileAttributes.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if (!current.isRegularFile() || !java.util.Objects.equals(initial.fileKey(), current.fileKey())
                        || initial.size() != current.size() || !initial.lastModifiedTime().equals(current.lastModifiedTime())
                        || !initial.creationTime().equals(current.creationTime())) return;
                java.nio.file.Files.deleteIfExists(file.toPath());
                return;
            } catch (IOException locked) {
                // ExoPlayer can report IDLE before its loader releases the file handle.
                if (!file.exists() || retries >= 16) return;
            }
        }
        long delay = busy ? CLOSED_CHECK_MS : Math.min(5000L, 250L << Math.min(5, retries));
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> WORKER.execute(() -> removeClosed(file, initial, busy ? retries : retries + 1)), delay);
    }

    /** Encodes a 16-bit PCM WAV file into an AAC-LC MP4 container. Package-private for tests. */
    static boolean encodeWavToM4a(File wavFile, File outFile) throws IOException {
        WavHeader header = readWavHeader(wavFile);
        if (header == null || header.bitsPerSample != 16 || header.channels <= 0 || header.sampleRate <= 0) {
            return false;
        }
        MediaFormat format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, header.sampleRate, header.channels);
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        format.setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE);
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024);

        MediaCodec codec = null;
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try (FileInputStream input = new FileInputStream(wavFile)) {
            long skipped = 0L;
            while (skipped < header.dataOffset) {
                long step = input.skip(header.dataOffset - skipped);
                if (step <= 0L) break;
                skipped += step;
            }
            if (skipped != header.dataOffset) return false;

            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();

            muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int trackIndex = -1;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            byte[] readBuf = new byte[8192];
            int bytesPerFrame = header.channels * 2;
            long remainingData = header.dataBytes;
            long framesFed = 0L;
            boolean inputDone = false;
            boolean outputDone = false;

            while (!outputDone) {
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        if (inBuf == null) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            inBuf.clear();
                            int maxRead = (int) Math.min(Math.min(inBuf.remaining(), readBuf.length), remainingData);
                            maxRead = (maxRead / bytesPerFrame) * bytesPerFrame;
                            int read = maxRead > 0 ? input.read(readBuf, 0, maxRead) : -1;
                            if (read <= 0) {
                                long ptsUs = (framesFed * 1_000_000L) / header.sampleRate;
                                codec.queueInputBuffer(inIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                inBuf.put(readBuf, 0, read);
                                long ptsUs = (framesFed * 1_000_000L) / header.sampleRate;
                                framesFed += read / bytesPerFrame;
                                remainingData -= read;
                                codec.queueInputBuffer(inIndex, 0, read, ptsUs, 0);
                            }
                        }
                    }
                }

                int outIndex = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (muxerStarted) return false;
                    trackIndex = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                } else if (outIndex >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIndex);
                    if (outBuf != null && info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                        outBuf.position(info.offset);
                        outBuf.limit(info.offset + info.size);
                        muxer.writeSampleData(trackIndex, outBuf, info);
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            return muxerStarted;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            if (muxer != null) {
                if (muxerStarted) {
                    try {
                        muxer.stop();
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    muxer.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static final class WavHeader {
        final int channels;
        final int sampleRate;
        final int bitsPerSample;
        final long dataOffset;
        final long dataBytes;

        WavHeader(int channels, int sampleRate, int bitsPerSample, long dataOffset, long dataBytes) {
            this.channels = channels;
            this.sampleRate = sampleRate;
            this.bitsPerSample = bitsPerSample;
            this.dataOffset = dataOffset;
            this.dataBytes = dataBytes;
        }
    }

    static WavHeader readWavHeader(File file) throws IOException {
        byte[] head = new byte[44];
        try (FileInputStream fis = new FileInputStream(file)) {
            int n = fis.read(head);
            if (n < 44) return null;
        }
        if (head[0] != 'R' || head[1] != 'I' || head[2] != 'F' || head[3] != 'F'
                || head[8] != 'W' || head[9] != 'A' || head[10] != 'V' || head[11] != 'E') {
            return null;
        }
        ByteBuffer bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        int audioFormat = bb.getShort(20) & 0xffff;
        if (audioFormat != 1) return null;
        int channels = bb.getShort(22) & 0xffff;
        int sampleRate = bb.getInt(24);
        int bitsPerSample = bb.getShort(34) & 0xffff;
        long dataBytes = bb.getInt(40) & 0xffffffffL;
        long maxData = Math.max(0L, file.length() - 44L);
        if (dataBytes <= 0L || dataBytes > maxData) {
            dataBytes = maxData;
        }
        return new WavHeader(channels, sampleRate, bitsPerSample, 44L, dataBytes);
    }
}
