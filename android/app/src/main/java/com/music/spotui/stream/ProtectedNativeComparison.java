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
import android.media.MediaExtractor;
import android.media.MediaFormat;
import androidx.media3.decoder.CryptoInfo;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;

final class ProtectedNativeComparison {
    private static final int LIMIT = 16;
    private static final Semaphore READER = new Semaphore(1);
    private static final long RENDERER_OFFSET_US = 1000000000000L;
    private int captureAttempts;
    private int captureErrors;
    private volatile boolean closed;
    private byte[] codecConfig;
    private int compared;
    private int dataDifferences;
    private boolean formatReported;
    private int idDifferences;
    private int ivDifferences;
    private int matchedByCiphertext;
    private int matchedByIv;
    private int modeDifferences;
    private byte[] nativeConfig;
    private boolean readerDone;
    private final Consumer<String> reporter;
    private boolean retired;
    private int sizeDifferences;
    private final List<Frame> queued = new ArrayList();
    private final List<Frame> nativeFrames = new ArrayList();
    private String state = "not-started";
    private long nativeFirstUs = -1;
    private long nativeDurationMs = -1;
    private int nativeRate = -1;
    private int nativeChannels = -1;
    private int codecRate = -1;
    private int codecChannels = -1;
    private long timestampOffsetUs = Long.MIN_VALUE;
    private long offsetMinimumUs = Long.MAX_VALUE;
    private long offsetMaximumUs = Long.MIN_VALUE;

    ProtectedNativeComparison(Consumer<String> consumer) {
        this.reporter = consumer;
    }

    void start(final String str, final long j, final long j2) {
        if (str == null || !str.startsWith("https://")) {
            report("native extractor comparison unavailable: invalid scheme");
            return;
        }
        Thread thread = new Thread(new Runnable() {
            @Override
            public final void run() {
                m19lambda$start$0$commusicspotuistreamProtectedNativeComparison(str, j, j2);
            }
        }, "SpotifyProtectedNativeCompare");
        thread.setDaemon(true);
        thread.start();
    }

    public void m19lambda$start$0$commusicspotuistreamProtectedNativeComparison(String str, long j, long j2) {
        Throwable th = null;
        boolean z = false;
        MediaExtractor mediaExtractor = null;
        int i = 0;
        try {
            try {
                if (this.closed) {
                    finishedReading();
                    return;
                }
                Semaphore semaphore = READER;
                boolean zTryAcquire = semaphore.tryAcquire();
                try {
                    if (!zTryAcquire) {
                        setState("unavailable-previous-reader-busy");
                        if (zTryAcquire) {
                            semaphore.release();
                        }
                        finishedReading();
                        return;
                    }
                    setState("opening");
                    MediaExtractor mediaExtractor2 = new MediaExtractor();
                    try {
                        mediaExtractor2.setDataSource(str);
                        if (this.closed) {
                            try {
                                mediaExtractor2.release();
                            } catch (Throwable unused) {
                            }
                            if (zTryAcquire) {
                                READER.release();
                            }
                            finishedReading();
                            return;
                        }
                        int i2 = 0;
                        while (true) {
                            if (i2 >= mediaExtractor2.getTrackCount()) {
                                i2 = -1;
                                break;
                            }
                            MediaFormat trackFormat = mediaExtractor2.getTrackFormat(i2);
                            if ("audio/mp4a-latm".equals(trackFormat.getString("mime"))) {
                                synchronized (this) {
                                    this.nativeRate = integer(trackFormat, "sample-rate");
                                    this.nativeChannels = integer(trackFormat, "channel-count");
                                    this.nativeDurationMs = trackFormat.containsKey("durationUs") ? trackFormat.getLong("durationUs") / 1000 : -1L;
                                    this.nativeConfig = config(trackFormat);
                                    compareFormat();
                                }
                                break;
                            }
                            i2++;
                        }
                        if (i2 < 0) {
                            setState("no-aac-track");
                            try {
                                mediaExtractor2.release();
                            } catch (Throwable unused2) {
                            }
                            if (zTryAcquire) {
                                READER.release();
                            }
                            finishedReading();
                            return;
                        }
                        long j3 = this.nativeDurationMs;
                        long j4 = 0;
                        if (j3 > 0 && !ProtectedPolicy.duration(j3, j2)) {
                            setState("duration-mismatch");
                            try {
                                mediaExtractor2.release();
                            } catch (Throwable unused3) {
                            }
                            if (zTryAcquire) {
                                READER.release();
                            }
                            finishedReading();
                            return;
                        }
                        mediaExtractor2.selectTrack(i2);
                        long jMax = Math.max(10000L, j) * 1000;
                        mediaExtractor2.seekTo(jMax, 0);
                        ByteBuffer byteBufferAllocateDirect = ByteBuffer.allocateDirect(65536);
                        MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();
                        setState("reading-encrypted-samples");
                        int i3 = 0;
                        int i4 = 0;
                        while (!this.closed) {
                            int i5 = i3 + 1;
                            if (i3 < 1024 && i4 < LIMIT) {
                                long sampleTime = mediaExtractor2.getSampleTime();
                                if (sampleTime < j4) {
                                    break;
                                }
                                if ((mediaExtractor2.getSampleFlags() & 2) != 0 && sampleTime >= jMax - 50000) {
                                    long sampleSize = mediaExtractor2.getSampleSize();
                                    if (sampleSize > j4 && sampleSize <= byteBufferAllocateDirect.capacity()) {
                                        byteBufferAllocateDirect.clear();
                                        int sampleData = mediaExtractor2.readSampleData(byteBufferAllocateDirect, i);
                                        if (sampleData == sampleSize && mediaExtractor2.getSampleCryptoInfo(cryptoInfo)) {
                                            byteBufferAllocateDirect.position(i);
                                            byteBufferAllocateDirect.limit(sampleData);
                                            Frame frame = frame(sampleTime, byteBufferAllocateDirect, 0, cryptoInfo.key, cryptoInfo.iv, cryptoInfo.mode, cryptoInfo.numSubSamples, cryptoInfo.numBytesOfClearData, cryptoInfo.numBytesOfEncryptedData);
                                            synchronized (this) {
                                                if (this.closed) {
                                                    try {
                                                        mediaExtractor2.release();
                                                    } catch (Throwable unused4) {
                                                    }
                                                    if (zTryAcquire) {
                                                        READER.release();
                                                    }
                                                    finishedReading();
                                                    return;
                                                }
                                                received(frame);
                                                i4++;
                                            }
                                        }
                                        setState("crypto-metadata-unavailable");
                                        try {
                                            mediaExtractor2.release();
                                        } catch (Throwable unused5) {
                                        }
                                        if (zTryAcquire) {
                                            READER.release();
                                        }
                                        finishedReading();
                                        return;
                                    }
                                    setState("sample-size-unavailable");
                                    try {
                                        mediaExtractor2.release();
                                    } catch (Throwable unused6) {
                                    }
                                    if (zTryAcquire) {
                                        READER.release();
                                    }
                                    finishedReading();
                                    return;
                                }
                                if (!mediaExtractor2.advance()) {
                                    break;
                                }
                                i3 = i5;
                                i = 0;
                                j4 = 0;
                            } else {
                                break;
                            }
                        }
                        setState(i4 == 0 ? "no-encrypted-samples" : "complete");
                        try {
                            mediaExtractor2.release();
                        } catch (Throwable unused7) {
                        }
                        // A finished reading gives the reader back, as every other exit does.
                        if (zTryAcquire) {
                            READER.release();
                        }
                    } catch (Throwable thCaught) {
                        z = zTryAcquire;
                        mediaExtractor = mediaExtractor2;
                        setState("unavailable-" + thCaught.getClass().getSimpleName());
                    }
                } catch (Throwable th2) {
                    th = th2;
                    z = zTryAcquire;
                }
                if (th != null) {
                    setState("unavailable-" + th.getClass().getSimpleName());
                }
            } finally {
                if (mediaExtractor != null) {
                    try {
                        mediaExtractor.release();
                    } catch (Throwable unused8) {
                    }
                }
                if (z) {
                    READER.release();
                }
                finishedReading();
            }
        } catch (Throwable th3) {
            th = th3;
            z = false;
        }
    }

    synchronized void configured(MediaFormat mediaFormat) {
        if (this.closed || mediaFormat == null) {
            return;
        }
        try {
            this.codecRate = integer(mediaFormat, "sample-rate");
            this.codecChannels = integer(mediaFormat, "channel-count");
            this.codecConfig = config(mediaFormat);
            compareFormat();
        } catch (Throwable unused) {
        }
    }

    synchronized void received(Frame frame) {
        if (!this.closed && this.nativeFrames.size() < LIMIT) {
            if (this.nativeFirstUs < 0) {
                this.nativeFirstUs = frame.timeUs;
            }
            this.nativeFrames.add(frame);
            compare();
        }
    }

    synchronized void capture(CryptoInfo cryptoInfo, ByteBuffer byteBuffer, int i, long j) {
        int i2;
        long j2 = 0L;
        if (!this.closed && !this.retired && (i2 = this.captureAttempts) < LIMIT && cryptoInfo != null && byteBuffer != null) {
            this.captureAttempts = i2 + 1;
            j2 = j >= RENDERER_OFFSET_US ? j % RENDERER_OFFSET_US : j;
            try {
                this.queued.add(frame(j2, byteBuffer, i, cryptoInfo.key, cryptoInfo.iv, cryptoInfo.mode, cryptoInfo.numSubSamples, cryptoInfo.numBytesOfClearData, cryptoInfo.numBytesOfEncryptedData));
            } catch (Exception error) {
                this.captureErrors++;
                report("encrypted sample comparison capture unavailable=" + error.getClass().getSimpleName());
            }
            compare();
        }
    }

    private void compare() {
        String str;
        if (this.queued.size() >= LIMIT || this.captureAttempts >= LIMIT || this.retired) {
            if (this.nativeFrames.size() >= LIMIT || this.readerDone) {
                for (Frame frame : this.queued) {
                    if (!frame.compared) {
                        Frame frameUnique = unique(frame, true);
                        if (frameUnique == null) {
                            frameUnique = unique(frame, false);
                            str = "unique-ciphertext";
                        } else {
                            str = "unique-iv";
                        }
                        if (frameUnique != null) {
                            frame.compared = true;
                            frameUnique.compared = true;
                            if (str.equals("unique-iv")) {
                                this.matchedByIv++;
                            } else {
                                this.matchedByCiphertext++;
                            }
                            this.compared++;
                            long j = frame.timeUs - frameUnique.timeUs;
                            if (this.timestampOffsetUs == Long.MIN_VALUE) {
                                this.timestampOffsetUs = j;
                            }
                            this.offsetMinimumUs = Math.min(this.offsetMinimumUs, j);
                            this.offsetMaximumUs = Math.max(this.offsetMaximumUs, j);
                            boolean zEquals = Arrays.equals(frame.iv, frameUnique.iv);
                            boolean zEquals2 = Arrays.equals(frame.digest, frameUnique.digest);
                            boolean zEquals3 = Arrays.equals(frame.id, frameUnique.id);
                            boolean z = frame.mode == frameUnique.mode;
                            String str2 = str;
                            boolean z2 = frame.encryptedSize == frameUnique.encryptedSize;
                            if (!zEquals) {
                                this.ivDifferences++;
                            }
                            if (!zEquals2) {
                                this.dataDifferences++;
                            }
                            if (!zEquals3) {
                                this.idDifferences++;
                            }
                            if (!z) {
                                this.modeDifferences++;
                            }
                            if (!z2) {
                                this.sizeDifferences++;
                            }
                            if (this.compared == 1 || !zEquals || !zEquals2 || !zEquals3 || !z || !z2) {
                                report("independent encrypted sample comparison; sampleMs=" + (frame.timeUs / 1000) + " matchBasis=" + str2 + " nativeSampleMs=" + (frameUnique.timeUs / 1000) + " timestampOffsetUs=" + j + " ivMatch=" + zEquals + " ciphertextMatch=" + zEquals2 + " kidMatch=" + zEquals3 + " modeMatch=" + z + " encryptedSizeMatch=" + z2 + " " + describe());
                            }
                        }
                    }
                }
            }
        }
    }

    private Frame unique(Frame frame, boolean z) {
        byte[] bArr = z ? frame.iv : frame.digest;
        int i = 0;
        for (Frame frame2 : this.queued) {
            if (Arrays.equals(bArr, z ? frame2.iv : frame2.digest) && (!z || Arrays.equals(frame.id, frame2.id))) {
                i++;
            }
        }
        if (i != 1) {
            return null;
        }
        Frame frame3 = null;
        for (Frame frame4 : this.nativeFrames) {
            if (Arrays.equals(bArr, z ? frame4.iv : frame4.digest) && (!z || Arrays.equals(frame.id, frame4.id))) {
                if (frame3 != null || frame4.compared) {
                    return null;
                }
                frame3 = frame4;
            }
        }
        return frame3;
    }

    private void compareFormat() {
        int i;
        int i2;
        byte[] bArr;
        if (this.formatReported || (i = this.nativeRate) < 0 || (i2 = this.codecRate) < 0) {
            return;
        }
        this.formatReported = true;
        boolean z = i == i2;
        boolean z2 = this.nativeChannels == this.codecChannels;
        byte[] bArr2 = this.nativeConfig;
        report("independent AAC configuration; rateMatch=" + z + " channelsMatch=" + z2 + " configMatch=" + String.valueOf((bArr2 == null || (bArr = this.codecConfig) == null) ? "unknown" : Boolean.valueOf(Arrays.equals(bArr2, bArr))));
    }

    static Frame frame(long j, ByteBuffer byteBuffer, int i, byte[] bArr, byte[] bArr2, int i2, int i3, int[] iArr, int[] iArr2) throws Exception {
        if (bArr == null || bArr.length != LIMIT || bArr2 == null || ((bArr2.length != 8 && bArr2.length != LIMIT) || i3 <= 0 || i3 > 256 || iArr2 == null || iArr2.length < i3 || (iArr != null && iArr.length < i3))) {
            throw new IllegalArgumentException("invalid encrypted frame metadata");
        }
        ByteBuffer byteBufferDuplicate = byteBuffer.duplicate();
        MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
        int i4 = i;
        int i5 = 0;
        long j2 = 0;
        while (i5 < i3) {
            int i6 = iArr == null ? 0 : iArr[i5];
            int i7 = iArr2[i5];
            if (i6 >= 0 && i7 >= 0 && i4 >= 0) {
                int i8 = i4;
                long j3 = i7;
                MessageDigest messageDigest2 = messageDigest;
                if (((long) i4) + ((long) i6) + j3 <= byteBuffer.limit()) {
                    int i9 = i8 + i6;
                    byteBufferDuplicate.limit(byteBuffer.limit());
                    byteBufferDuplicate.position(i9);
                    int i10 = i9 + i7;
                    byteBufferDuplicate.limit(i10);
                    messageDigest = messageDigest2;
                    messageDigest.update(byteBufferDuplicate);
                    j2 += j3;
                    i5++;
                    i4 = i10;
                }
            }
            throw new IllegalArgumentException("encrypted frame extent mismatch");
        }
        if (j2 <= 0) {
            throw new IllegalArgumentException("no encrypted bytes");
        }
        byte[] bArr3 = new byte[LIMIT];
        System.arraycopy(bArr2, 0, bArr3, 0, bArr2.length);
        return new Frame(j, (byte[]) bArr.clone(), bArr3, i2, j2, messageDigest.digest());
    }

    synchronized String describe() {
        String str;
        int size;
        int size2;
        int i;
        String str2;
        int i2;
        int i3;
        int i4;
        int i5;
        int i6;
        int i7;
        int i8;
        int i9;
        int i10;
        String strValueOf;
        String strValueOf2;
        long j;
        str = this.state;
        size = this.nativeFrames.size();
        size2 = this.queued.size();
        i = this.compared;
        if (i == 0) {
            str2 = "unknown-no-pairs";
        } else if (this.ivDifferences + this.dataDifferences + this.idDifferences + this.modeDifferences + this.sizeDifferences > 0) {
            str2 = "difference-observed";
        } else {
            str2 = i < 3 ? "insufficient-pairs" : "sampled-match";
        }
        i2 = this.ivDifferences;
        i3 = this.dataDifferences;
        i4 = this.idDifferences;
        i5 = this.modeDifferences;
        i6 = this.sizeDifferences;
        i7 = this.captureAttempts;
        i8 = this.captureErrors;
        i9 = this.matchedByIv;
        i10 = this.matchedByCiphertext;
        long j2 = this.timestampOffsetUs;
        strValueOf = String.valueOf(j2 == Long.MIN_VALUE ? "unknown" : Long.valueOf(j2));
        strValueOf2 = String.valueOf(this.compared == 0 ? "unknown" : Long.valueOf(this.offsetMaximumUs - this.offsetMinimumUs));
        j = this.nativeFirstUs;
        return "nativeComparison=" + str + " nativeFrames=" + size + " queuedFrames=" + size2 + " comparisonVerdict=" + str2 + " compared=" + i + " ivDifferences=" + i2 + " ciphertextDifferences=" + i3 + " kidDifferences=" + i4 + " modeDifferences=" + i5 + " sizeDifferences=" + i6 + " captureAttempts=" + i7 + " captureErrors=" + i8 + " matchedByIv=" + i9 + " matchedByCiphertext=" + i10 + " timestampOffsetUs=" + strValueOf + " offsetRangeUs=" + strValueOf2 + " nativeFirstMs=" + (j < 0 ? -1L : j / 1000) + " nativeDurationMs=" + this.nativeDurationMs;
    }

    synchronized void close() {
        this.closed = true;
        this.queued.clear();
        this.nativeFrames.clear();
        this.codecConfig = null;
        this.nativeConfig = null;
    }

    synchronized void retire() {
        this.retired = true;
        compare();
        if (this.readerDone) {
            close();
        }
    }

    synchronized void finishedReading() {
        this.readerDone = true;
        if (!this.closed) {
            compare();
            report("independent window finished: " + describe());
        }
        if (this.retired) {
            close();
        }
    }

    private synchronized void setState(String str) {
        if (this.closed) {
            return;
        }
        this.state = str;
        report("native extractor comparison: " + describe());
    }

    private void report(String str) {
        try {
            this.reporter.accept(str);
        } catch (Throwable unused) {
        }
    }

    private static int integer(MediaFormat mediaFormat, String str) {
        if (mediaFormat.containsKey(str)) {
            return mediaFormat.getInteger(str);
        }
        return -1;
    }

    private static byte[] config(MediaFormat mediaFormat) throws Exception {
        ByteBuffer byteBuffer;
        if (!mediaFormat.containsKey("csd-0") || (byteBuffer = mediaFormat.getByteBuffer("csd-0")) == null || byteBuffer.remaining() > 4096) {
            return null;
        }
        MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
        messageDigest.update(byteBuffer.duplicate());
        return messageDigest.digest();
    }

    static final class Frame {
        boolean compared;
        final byte[] digest;
        final long encryptedSize;
        final byte[] id;
        final byte[] iv;
        final int mode;
        final long timeUs;

        Frame(long j, byte[] bArr, byte[] bArr2, int i, long j2, byte[] bArr3) {
            this.timeUs = j;
            this.id = bArr;
            this.iv = bArr2;
            this.mode = i;
            this.encryptedSize = j2;
            this.digest = bArr3;
        }
    }
}
