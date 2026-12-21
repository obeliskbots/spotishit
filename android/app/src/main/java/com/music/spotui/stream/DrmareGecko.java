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

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.MediaCodec;
import android.media.MediaCrypto;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import android.view.Surface;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

public final class DrmareGecko {
    private static final String DESCRIPTOR = "com.music.spotui.stream.DrmareGecko";
    private static final int TRANSACTION = 10001;

    private DrmareGecko() {
    }

    static JSONObject decode(Context context, File file, File file2, String str, long j) throws Exception {
        final CountDownLatch countDownLatch = new CountDownLatch(1);
        final IBinder[] iBinderArr = new IBinder[1];
        ServiceConnection serviceConnection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName componentName, IBinder iBinder) {
                iBinderArr[0] = iBinder;
                countDownLatch.countDown();
            }

            @Override
            public void onServiceDisconnected(ComponentName componentName) {
                iBinderArr[0] = null;
            }
        };
        if (!context.bindService(new Intent().setClassName(context, "org.mozilla.gecko.media.MediaManager"), serviceConnection, 1)) {
            throw new IOException("Firefox codec service unavailable");
        }
        try {
            if (!countDownLatch.await(10L, TimeUnit.SECONDS) || iBinderArr[0] == null) {
                throw new IOException("Firefox codec service connection timeout");
            }
            Parcel parcelObtain = Parcel.obtain();
            Parcel parcelObtain2 = Parcel.obtain();
            try {
                parcelObtain.writeInterfaceToken(DESCRIPTOR);
                parcelObtain.writeString(new JSONObject().put("source", file.getAbsolutePath()).put("output", file2.getAbsolutePath()).put("kid", str.substring(0, 32)).put("expectedMs", j).toString());
                if (!iBinderArr[0].transact(TRANSACTION, parcelObtain, parcelObtain2, 0)) {
                    throw new IOException("Firefox codec download interface unavailable");
                }
                parcelObtain2.readException();
                JSONObject jSONObject = new JSONObject(parcelObtain2.readString());
                if (!jSONObject.optBoolean("ok")) {
                    throw new IOException(jSONObject.optString("error", "Firefox protected decoding failed"));
                }
                parcelObtain.recycle();
                parcelObtain2.recycle();
                context.unbindService(serviceConnection);
                return jSONObject;
            } catch (Throwable th) {
                parcelObtain.recycle();
                parcelObtain2.recycle();
                throw th;
            }
        } catch (Throwable th2) {
            context.unbindService(serviceConnection);
            throw th2;
        }
    }

    public static boolean handle(int i, Parcel parcel, Parcel parcel2) throws Exception {
        if (i != TRANSACTION) {
            return false;
        }
        if (Binder.getCallingUid() != Process.myUid()) {
            throw new SecurityException("download caller identity mismatch");
        }
        parcel.enforceInterface(DESCRIPTOR);
        JSONObject jSONObject = new JSONObject();
        try {
            JSONObject jSONObject2 = new JSONObject(parcel.readString());
            Exception exc = null;
            Application application = (Application) Class.forName("android.app.ActivityThread").getMethod("currentApplication", new Class[0]).invoke(null, new Object[0]);
            File canonicalFile = new File(jSONObject2.getString("source")).getCanonicalFile();
            File canonicalFile2 = new File(jSONObject2.getString("output")).getCanonicalFile();
            String str = application.getCacheDir().getCanonicalPath() + File.separator;
            if (!canonicalFile.getPath().startsWith(str) || !canonicalFile2.getPath().startsWith(str) || !canonicalFile.getParentFile().equals(canonicalFile2.getParentFile()) || canonicalFile.equals(canonicalFile2)) {
                throw new IOException("download paths outside owned cache");
            }
            String string = jSONObject2.getString("kid");
            if (!string.matches("(?i)[0-9a-f]{32}")) {
                throw new IOException("invalid audio key identifier");
            }
            Iterator<MediaCrypto> it = browserCryptos().iterator();
            Exception e = null;
            while (true) {
                if (!it.hasNext()) {
                    exc = e;
                    break;
                }
                try {
                    jSONObject = decodeFile(canonicalFile, canonicalFile2, it.next(), string, jSONObject2.getLong("expectedMs"));
                    jSONObject.put("ok", true).put("provider", "firefox-licensed-cdm");
                    break;
                } catch (Exception e2) {
                    e = e2;
                    canonicalFile2.delete();
                }
            }
            if (!jSONObject.optBoolean("ok")) {
                if (exc == null) {
                    throw new IOException("Firefox has no live licensed MediaCrypto session");
                }
                throw exc;
            }
        } catch (Exception e3) {
            try {
                jSONObject.put("ok", false).put("error", e3.getClass().getSimpleName() + ": " + String.valueOf(e3.getMessage()));
            } catch (Exception e4) {
            }
        }
        parcel2.writeNoException();
        parcel2.writeString(jSONObject.toString());
        return true;
    }

    private static List<MediaCrypto> browserCryptos() throws Exception {
        MediaCrypto mediaCrypto;
        Class<?> cls = Class.forName("org.mozilla.gecko.media.RemoteMediaDrmBridgeStub");
        ArrayList arrayList = new ArrayList();
        synchronized (cls) {
            List list = (List) cls.getField("mBridgeStubs").get(null);
            Field declaredField = cls.getDeclaredField("mBridge");
            declaredField.setAccessible(true);
            for (int size = list.size() - 1; size >= 0; size--) {
                Object obj = declaredField.get(list.get(size));
                if (obj != null && (mediaCrypto = (MediaCrypto) obj.getClass().getMethod("getMediaCrypto", new Class[0]).invoke(obj, new Object[0])) != null && !arrayList.contains(mediaCrypto)) {
                    arrayList.add(mediaCrypto);
                }
            }
        }
        return arrayList;
    }

    static JSONObject decodeFile(File file, File file2, MediaCrypto mediaCrypto, String str, long j) throws Exception {
        Throwable th = null;
        MediaCodec mediaCodec = null;
        MediaFormat trackFormat;
        MediaCodec mediaCodec2;
        MediaCodec mediaCodec3;
        MediaCodec.BufferInfo bufferInfo;
        long j2;
        int iDequeueOutputBuffer;
        long j3;
        String str2;
        int i;
        int i2;
        long j4;
        int i3;
        ByteBuffer outputBuffer;
        byte[] bArrPcm16;
        int i4;
        MediaFormat outputFormat;
        long j5;
        int integer;
        String str3 = "pcm-encoding";
        String str4 = "channel-count";
        String str5 = "sample-rate";
        MediaExtractor mediaExtractor = new MediaExtractor();
        RandomAccessFile randomAccessFile = null;
        int i5 = 0;
        // Some exits below leave without releasing the decoder or closing the output file (for
        // example an error after the file is opened but before the decoding loop). The outer
        // finally releases all three on every path; releasing or closing twice is harmless.
        MediaCodec openedCodec = null;
        RandomAccessFile openedFile = null;
        try {
        try {
            mediaExtractor.setDataSource(file.getAbsolutePath());
            int i6 = 0;
            while (true) {
                if (i6 >= mediaExtractor.getTrackCount()) {
                    trackFormat = null;
                    break;
                }
                try {
                    trackFormat = mediaExtractor.getTrackFormat(i6);
                    if (trackFormat.getString("mime").startsWith("audio/")) {
                        mediaExtractor.selectTrack(i6);
                        break;
                    }
                    i6++;
                } catch (Throwable th2) {
                    th = th2;
                    th = th;
                    mediaCodec = null;
                    // Moves on to the next track; retrying the same index would never end.
                    i6++;
                }
            }
            if (trackFormat != null) {
                String string = trackFormat.getString("mime");
                if (mediaCrypto != null && mediaCrypto.requiresSecureDecoderComponent(string)) {
                    throw new IOException("Firefox license requires protected decoder output");
                }
                MediaCodec mediaCodecCreateDecoderByType = MediaCodec.createDecoderByType(string);
                openedCodec = mediaCodecCreateDecoderByType;
                try {
                    mediaCodecCreateDecoderByType.configure(trackFormat, (Surface) null, mediaCrypto, 0);
                    mediaCodecCreateDecoderByType.start();
                    try {
                        RandomAccessFile randomAccessFile2 = new RandomAccessFile(file2, "rw");
                        openedFile = randomAccessFile2;
                        long j6 = 0;
                        try {
                            randomAccessFile2.setLength(0L);
                            randomAccessFile2.write(new byte[44]);
                            int integer2 = trackFormat.getInteger("sample-rate");
                            int integer3 = trackFormat.getInteger("channel-count");
                            long jElapsedRealtime = SystemClock.elapsedRealtime();
                            MediaCodec.BufferInfo bufferInfo2 = new MediaCodec.BufferInfo();
                            MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();
                            boolean z = false;
                            boolean z2 = false;
                            long j7 = 0;
                            long j8 = 0;
                            long j9 = 0;
                            long j10 = 0;
                            long j11 = -1;
                            int i7 = 2;
                            long jElapsedRealtime2 = jElapsedRealtime;
                            long length = 0;
                            while (!z) {
                                try {
                                    if (Thread.currentThread().isInterrupted() || new File(file2.getParentFile(), "cancel").exists()) {
                                        throw new IOException("Cancelled");
                                    }
                                    if (SystemClock.elapsedRealtime() - jElapsedRealtime2 > 30000) {
                                        throw new IOException("Firefox protected decoder stalled");
                                    }
                                    if (z2) {
                                        bufferInfo = bufferInfo2;
                                        j2 = 0;
                                    } else {
                                        MediaCodec.BufferInfo bufferInfo3 = bufferInfo2;
                                        int iDequeueInputBuffer = mediaCodecCreateDecoderByType.dequeueInputBuffer(1000L);
                                        if (iDequeueInputBuffer >= 0) {
                                            ByteBuffer inputBuffer = mediaCodecCreateDecoderByType.getInputBuffer(iDequeueInputBuffer);
                                            if (inputBuffer == null) {
                                                throw new IOException("decoder input inaccessible");
                                            }
                                            inputBuffer.clear();
                                            int sampleData = mediaExtractor.readSampleData(inputBuffer, i5);
                                            if (sampleData < 0) {
                                                integer2 = integer2;
                                                str3 = str3;
                                                bufferInfo = bufferInfo3;
                                                length = length;
                                                mediaCodecCreateDecoderByType.queueInputBuffer(iDequeueInputBuffer, 0, 0, 0L, 4);
                                                j2 = 0;
                                                z2 = true;
                                            } else {
                                                integer2 = integer2;
                                                str3 = str3;
                                                bufferInfo = bufferInfo3;
                                                length = length;
                                                j2 = 0;
                                                long sampleTime = mediaExtractor.getSampleTime();
                                                if (!mediaExtractor.getSampleCryptoInfo(cryptoInfo)) {
                                                    mediaCodecCreateDecoderByType.queueInputBuffer(iDequeueInputBuffer, 0, sampleData, sampleTime, 0);
                                                    j10++;
                                                    j7 = j7;
                                                } else {
                                                    if (!str.equalsIgnoreCase(hex(cryptoInfo.key))) {
                                                        throw new IOException("selected asset changed its key identifier");
                                                    }
                                                    if (j11 < 0) {
                                                        j11 = sampleTime;
                                                    }
                                                    mediaCodecCreateDecoderByType.queueSecureInputBuffer(iDequeueInputBuffer, 0, cryptoInfo, sampleTime, 0);
                                                    j7++;
                                                }
                                                mediaExtractor.advance();
                                            }
                                        } else {
                                            bufferInfo = bufferInfo3;
                                            j2 = 0;
                                        }
                                        iDequeueOutputBuffer = mediaCodecCreateDecoderByType.dequeueOutputBuffer(bufferInfo, 1000L);
                                        if (iDequeueOutputBuffer == -2) {
                                            outputFormat = mediaCodecCreateDecoderByType.getOutputFormat();
                                            int integer4 = outputFormat.getInteger(str5);
                                            int integer5 = outputFormat.getInteger(str4);
                                            j5 = j9;
                                            if (j5 > j2 && (integer2 != integer4 || integer3 != integer5)) {
                                                throw new IOException("audio format changed during conversion");
                                            }
                                            str2 = str3;
                                            if (outputFormat.containsKey(str2)) {
                                                integer = outputFormat.getInteger(str2);
                                            } else {
                                                integer = 2;
                                            }
                                            if (integer != 2 && integer != 4) {
                                                throw new IOException("unsupported decoded PCM format");
                                            }
                                            str4 = str4;
                                            str5 = str5;
                                            integer3 = integer5;
                                            j4 = j5;
                                            length = length;
                                            i3 = 0;
                                            i2 = integer;
                                            integer2 = integer4;
                                        } else {
                                            j3 = j9;
                                            str2 = str3;
                                            i = integer2;
                                            if (iDequeueOutputBuffer >= 0) {
                                                try {
                                                    if (bufferInfo.size > 0) {
                                                        outputBuffer = mediaCodecCreateDecoderByType.getOutputBuffer(iDequeueOutputBuffer);
                                                        if (outputBuffer != null) {
                                                            throw new IOException("licensed output is inaccessible");
                                                        }
                                                        ByteBuffer byteBufferOrder = outputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                                                        byteBufferOrder.position(bufferInfo.offset);
                                                        byteBufferOrder.limit(bufferInfo.offset + bufferInfo.size);
                                                        i2 = i7;
                                                        bArrPcm16 = pcm16(byteBufferOrder, i2);
                                                        randomAccessFile2.write(bArrPcm16);
                                                        long length2 = ((long) bArrPcm16.length) + j3;
                                                        length = ((long) (bArrPcm16.length / (integer3 * 2))) + length;
                                                        if (j11 >= j2 && bufferInfo.presentationTimeUs > j11 + 100000) {
                                                            for (byte b : bArrPcm16) {
                                                                if (b != 0) {
                                                                    j8++;
                                                                }
                                                            }
                                                        }
                                                        jElapsedRealtime2 = SystemClock.elapsedRealtime();
                                                        j4 = length2;
                                                    } else {
                                                        i2 = i7;
                                                        length = length;
                                                        j4 = j3;
                                                    }
                                                    if ((bufferInfo.flags & 4) != 0) {
                                                        z = true;
                                                    } else {
                                                        z = false;
                                                    }
                                                    mediaCodecCreateDecoderByType.releaseOutputBuffer(iDequeueOutputBuffer, false);
                                                    integer2 = i;
                                                    i3 = 0;
                                                } catch (Throwable th3) {
                                                    mediaCodecCreateDecoderByType.releaseOutputBuffer(iDequeueOutputBuffer, false);
                                                    throw th3;
                                                }
                                            } else {
                                                str4 = str4;
                                                i2 = i7;
                                                i3 = 0;
                                                str5 = str5;
                                                length = length;
                                                j4 = j3;
                                                integer2 = i;
                                            }
                                        }
                                        long j12 = j4;
                                        str4 = str4;
                                        j9 = j12;
                                        int i8 = i3;
                                        bufferInfo2 = bufferInfo;
                                        i5 = i8;
                                        str3 = str2;
                                        str5 = str5;
                                        j6 = j2;
                                        i7 = i2;
                                    }
                                    j7 = j7;
                                    j10 = j10;
                                    iDequeueOutputBuffer = mediaCodecCreateDecoderByType.dequeueOutputBuffer(bufferInfo, 1000L);
                                    if (iDequeueOutputBuffer == -2) {
                                        outputFormat = mediaCodecCreateDecoderByType.getOutputFormat();
                                        int integer6 = outputFormat.getInteger(str5);
                                        int integer7 = outputFormat.getInteger(str4);
                                        j5 = j9;
                                        if (j5 > j2) {
                                            throw new IOException("audio format changed during conversion");
                                        }
                                        str2 = str3;
                                        if (outputFormat.containsKey(str2)) {
                                            integer = outputFormat.getInteger(str2);
                                        } else {
                                            integer = 2;
                                        }
                                        if (integer != 2) {
                                            throw new IOException("unsupported decoded PCM format");
                                        }
                                        str4 = str4;
                                        str5 = str5;
                                        integer3 = integer7;
                                        j4 = j5;
                                        length = length;
                                        i3 = 0;
                                        i2 = integer;
                                        integer2 = integer6;
                                    } else {
                                        j3 = j9;
                                        str2 = str3;
                                        i = integer2;
                                        if (iDequeueOutputBuffer >= 0) {
                                            if (bufferInfo.size > 0) {
                                                outputBuffer = mediaCodecCreateDecoderByType.getOutputBuffer(iDequeueOutputBuffer);
                                                if (outputBuffer == null) {
                                                    throw new IOException("licensed output is inaccessible");
                                                }
                                                ByteBuffer byteBufferOrder2 = outputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                                                byteBufferOrder2.position(bufferInfo.offset);
                                                byteBufferOrder2.limit(bufferInfo.offset + bufferInfo.size);
                                                i2 = i7;
                                                bArrPcm16 = pcm16(byteBufferOrder2, i2);
                                                randomAccessFile2.write(bArrPcm16);
                                                long length3 = ((long) bArrPcm16.length) + j3;
                                                length = ((long) (bArrPcm16.length / (integer3 * 2))) + length;
                                                if (j11 >= j2) {
                                                    for (byte value : bArrPcm16) {
                                                        if (value != 0) {
                                                            j8++;
                                                        }
                                                    }
                                                }
                                                jElapsedRealtime2 = SystemClock.elapsedRealtime();
                                                j4 = length3;
                                            } else {
                                                i2 = i7;
                                                length = length;
                                                j4 = j3;
                                            }
                                            if ((bufferInfo.flags & 4) != 0) {
                                                z = true;
                                            } else {
                                                z = false;
                                            }
                                            mediaCodecCreateDecoderByType.releaseOutputBuffer(iDequeueOutputBuffer, false);
                                            integer2 = i;
                                            i3 = 0;
                                        } else {
                                            str4 = str4;
                                            i2 = i7;
                                            i3 = 0;
                                            str5 = str5;
                                            length = length;
                                            j4 = j3;
                                            integer2 = i;
                                        }
                                    }
                                    long j13 = j4;
                                    str4 = str4;
                                    j9 = j13;
                                    int i9 = i3;
                                    bufferInfo2 = bufferInfo;
                                    i5 = i9;
                                    str3 = str2;
                                    str5 = str5;
                                    j6 = j2;
                                    i7 = i2;
                                } catch (Throwable th4) {
                                    th = th4;
                                    th = th;
                                    mediaCodec3 = mediaCodecCreateDecoderByType;
                                    randomAccessFile = randomAccessFile2;
                                    mediaCodec2 = mediaCodec3;
                                    i5 = 1;
                                    mediaCodec = mediaCodec2;
                                    if (randomAccessFile != null) {
                                        randomAccessFile.close();
                                    }
                                    if (mediaCodec != null) {
                                        if (i5 != 0) {
                                            try {
                                                mediaCodec.stop();
                                            } catch (Exception e) {
                                            }
                                        }
                                        mediaCodec.release();
                                    }
                                    mediaExtractor.release();
                                    throw th;
                                }
                            }
                            int i10 = integer2;
                            long j14 = j6;
                            long j15 = length;
                            long j16 = j7;
                            long j17 = j9;
                            long j18 = j10;
                            long jRound = Math.round((j15 * 1000.0d) / ((double) i10));
                            Drmare.requireDuration(jRound, j);
                            try {
                                if (j16 != j14) {
                                    long j19 = j8;
                                    if (j19 != j14) {
                                        randomAccessFile2.seek(j14);
                                        randomAccessFile2.write(wavHeader(i10, integer3, j17));
                                        randomAccessFile2.getFD().sync();
                                        JSONObject jSONObjectPut = new JSONObject().put("durationMs", jRound).put("pcmBytes", j17).put("sampleRate", i10).put("channels", integer3).put("clearSamples", j18).put("encryptedSamples", j16).put("encryptedOutputNonzeroBytes", j19);
                                        randomAccessFile2.close();
                                        if (mediaCodecCreateDecoderByType != null) {
                                            try {
                                                mediaCodecCreateDecoderByType.stop();
                                            } catch (Exception e2) {
                                            }
                                            mediaCodecCreateDecoderByType.release();
                                        }
                                        mediaExtractor.release();
                                        return jSONObjectPut;
                                    }
                                }
                                throw new IOException("no decoded audio beyond the encrypted boundary");
                            } catch (Throwable th5) {
                                th = th5;
                                mediaCodec3 = mediaCodecCreateDecoderByType;
                                randomAccessFile = randomAccessFile2;
                                mediaCodec2 = mediaCodec3;
                                i5 = 1;
                                mediaCodec = mediaCodec2;
                                if (randomAccessFile != null) {
                                    randomAccessFile.close();
                                }
                                if (mediaCodec != null) {
                                    if (i5 != 0) {
                                        mediaCodec.stop();
                                    }
                                    mediaCodec.release();
                                }
                                mediaExtractor.release();
                                throw th;
                            }
                        } catch (Throwable th6) {
                            th = th6;
                        }
                    } catch (Throwable th7) {
                        th = th7;
                        mediaCodec2 = mediaCodecCreateDecoderByType;
                    }
                } catch (Throwable th8) {
                    th = th8;
                    mediaCodec = mediaCodecCreateDecoderByType;
                }
            } else {
                try {
                    throw new IOException("no audio track in selected asset");
                } catch (Throwable th9) {
                    th = th9;
                    mediaCodec = null;
                    i5 = 0;
                }
            }
        } catch (Throwable th10) {
            th = th10;
        }
        if (randomAccessFile != null) {
            randomAccessFile.close();
        }
        if (mediaCodec != null) {
            if (i5 != 0) {
                mediaCodec.stop();
            }
            mediaCodec.release();
        }
        mediaExtractor.release();
        if (th instanceof Exception) {
            throw (Exception) th;
        }
        throw new IOException(String.valueOf(th));
        } finally {
            if (openedFile != null) {
                try { openedFile.close(); } catch (IOException ignored) { }
            }
            if (openedCodec != null) {
                try { openedCodec.release(); } catch (Throwable ignored) { }
            }
            try { mediaExtractor.release(); } catch (Throwable ignored) { }
        }
    }

    private static byte[] pcm16(ByteBuffer byteBuffer, int i) {
        if (i != 2) {
            ByteBuffer byteBufferOrder = ByteBuffer.allocate(byteBuffer.remaining() / 2).order(ByteOrder.LITTLE_ENDIAN);
            while (byteBuffer.remaining() >= 4) {
                byteBufferOrder.putShort((short) Math.round(Math.max(-1.0f, Math.min(1.0f, byteBuffer.getFloat())) * 32767.0f));
            }
            return byteBufferOrder.array();
        }
        byte[] bArr = new byte[byteBuffer.remaining()];
        byteBuffer.get(bArr);
        return bArr;
    }

    private static byte[] wavHeader(int i, int i2, long j) throws IOException {
        if (j > 4294967259L) {
            throw new IOException("WAV output exceeds container capacity");
        }
        ByteBuffer byteBufferOrder = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        int i3 = (int) j;
        byteBufferOrder.put(new byte[]{82, 73, 70, 70}).putInt(i3 + 36).put(new byte[]{87, 65, 86, 69, 102, 109, 116, 32}).putInt(16).putShort((short) 1).putShort((short) i2).putInt(i).putInt(i * i2 * 2).putShort((short) (i2 * 2)).putShort((short) 16).put(new byte[]{100, 97, 116, 97}).putInt(i3);
        return byteBufferOrder.array();
    }

    private static String hex(byte[] bArr) {
        StringBuilder sb = new StringBuilder();
        if (bArr != null) {
            for (byte b : bArr) {
                sb.append(String.format("%02x", Integer.valueOf(b & 255)));
            }
        }
        return sb.toString();
    }
}
