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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

final class Mp4Cenc {
    static final int BAD = 2;
    private static final int BUFFERED = 1;
    private static final int ENCA = 1701733217;
    private static final int FREE = 1718773093;
    private static final int FRMA = 1718775137;
    private static final int FTYP = 1718909296;
    static final int GOOD = 1;
    private static final int HEADER = 0;
    private static final int ISO6 = 1769172790;
    private static final int ISO8 = 1769172792;
    private static final int ISOM = 1769172845;
    private static final int MAX_BUFFERED_BOX = 8388608;
    private static final int MDAT = 3;
    private static final int MDAT_TYPE = 1835295092;
    private static final int MDIA = 1835297121;
    private static final int MINF = 1835626086;
    private static final int MOOF = 1836019558;
    private static final int MOOV = 1836019574;
    private static final int PASSTHROUGH = 2;
    private static final int PSSH = 1886614376;
    private static final int SAIO = 1935763823;
    private static final int SAIZ = 1935763834;
    private static final int SBGP = 1935828848;
    private static final int SENC = 1936027235;
    private static final int SGPD = 1936158820;
    private static final int SINF = 1936289382;
    private static final int STBL = 1937007212;
    private static final int STSD = 1937011556;
    private static final int TFHD = 1952868452;
    private static final int TRAF = 1953653094;
    private static final int TRAK = 1953653099;
    private static final int TRUN = 1953658222;
    static final int UNKNOWN = 0;
    private static final int VERIFY_SAMPLES = 8;
    private byte[] boxBuffer;
    private long boxEnd;
    private int boxFill;
    private long boxStart;
    private int boxType;
    private Sample current;
    private long decryptedSamples;
    private final Cipher ecb;
    private int headerLength;
    private int planIndex;
    private long position;
    private int sampleFill;
    private final Sink sink;
    private int verifyGood;
    private int verifySeen;
    private final byte[] header = new byte[16];
    private int mode = 0;
    private List<Sample> plan = new ArrayList();
    private byte[] sampleBuffer = new byte[16384];
    private int verdict = 0;
    private int verifyFirst = -1;
    private boolean verifyConsistent = true;

    interface Sink {
        void write(byte[] bArr, int i, int i2) throws IOException;
    }

    private static final class Sample {
        int[] clear;
        byte[] counter;
        int[] enc;
        int size;
        long start;

        private Sample() {
        }
    }

    Mp4Cenc(byte[] bArr, Sink sink) throws IOException {
        this.sink = sink;
        try {
            this.ecb = Cipher.getInstance("AES/ECB/NoPadding");
            this.ecb.init(1, new SecretKeySpec(bArr, "AES"));
        } catch (Exception e) {
            throw new IOException("aes unavailable: " + e.getMessage());
        }
    }

    int verdict() {
        return this.verdict;
    }

    long position() {
        return this.position;
    }

    long decryptedSamples() {
        return this.decryptedSamples;
    }

    void feed(byte[] bArr, int i, int i2) throws IOException {
        byte[] bArrProcessFtyp;
        while (i2 > 0) {
            if (this.mode == 0) {
                int iMin = Math.min(i2, ((this.headerLength < VERIFY_SAMPLES || u32(this.header, 0) != 1) ? VERIFY_SAMPLES : 16) - this.headerLength);
                System.arraycopy(bArr, i, this.header, this.headerLength, iMin);
                this.headerLength += iMin;
                this.position += (long) iMin;
                i += iMin;
                i2 -= iMin;
                int i3 = (this.headerLength < VERIFY_SAMPLES || u32(this.header, 0) != 1) ? VERIFY_SAMPLES : 16;
                if (this.headerLength >= i3) {
                    beginBox(i3);
                }
            } else if (this.mode == 1) {
                int iMin2 = Math.min(i2, this.boxBuffer.length - this.boxFill);
                System.arraycopy(bArr, i, this.boxBuffer, this.boxFill, iMin2);
                this.boxFill += iMin2;
                this.position += (long) iMin2;
                i += iMin2;
                i2 -= iMin2;
                if (this.boxFill == this.boxBuffer.length) {
                    if (this.boxType == MOOF) {
                        bArrProcessFtyp = processMoof(this.boxBuffer, this.boxStart);
                    } else {
                        bArrProcessFtyp = this.boxType == FTYP ? processFtyp(this.boxBuffer) : processMoov(this.boxBuffer);
                    }
                    this.sink.write(bArrProcessFtyp, 0, bArrProcessFtyp.length);
                    this.boxBuffer = null;
                    this.mode = 0;
                }
            } else if (this.mode == 2) {
                int iMin3 = (int) Math.min(i2, this.boxEnd == Long.MAX_VALUE ? Long.MAX_VALUE : this.boxEnd - this.position);
                this.sink.write(bArr, i, iMin3);
                this.position += (long) iMin3;
                i += iMin3;
                i2 -= iMin3;
                if (this.boxEnd != Long.MAX_VALUE && this.position >= this.boxEnd) {
                    this.mode = 0;
                }
            } else {
                int iFeedMdat = feedMdat(bArr, i, i2);
                i += iFeedMdat;
                i2 -= iFeedMdat;
            }
        }
    }

    void finish() throws IOException {
        if (this.verdict == 0 && this.verifySeen > 0) {
            decide();
        }
    }

    private void beginBox(int i) throws IOException {
        long jU32 = u32(this.header, 0);
        int iI32 = i32(this.header, 4);
        if (jU32 == 1) {
            jU32 = i64(this.header, VERIFY_SAMPLES);
        }
        long j = i;
        this.boxStart = this.position - j;
        this.boxType = iI32;
        if (jU32 == 0) {
            this.boxEnd = Long.MAX_VALUE;
        } else {
            if (jU32 < j) {
                throw new IOException("bad box size");
            }
            this.boxEnd = this.boxStart + jU32;
        }
        if (iI32 == MOOF || iI32 == MOOV || iI32 == FTYP) {
            if (jU32 == 0 || jU32 > 8388608 || i != VERIFY_SAMPLES) {
                throw new IOException("unsupported box");
            }
            this.boxBuffer = new byte[(int) jU32];
            System.arraycopy(this.header, 0, this.boxBuffer, 0, i);
            this.boxFill = i;
            this.headerLength = 0;
            this.mode = this.boxFill == this.boxBuffer.length ? 0 : 1;
            if (this.mode == 0) {
                byte[] bArr = this.boxBuffer;
                this.boxBuffer = null;
                this.sink.write(bArr, 0, bArr.length);
                return;
            }
            return;
        }
        this.sink.write(this.header, 0, i);
        this.headerLength = 0;
        if (this.boxEnd != Long.MAX_VALUE && this.position >= this.boxEnd) {
            this.mode = 0;
            return;
        }
        if (iI32 == MDAT_TYPE && !this.plan.isEmpty()) {
            this.mode = MDAT;
            this.planIndex = 0;
            this.current = null;
            return;
        }
        this.mode = 2;
    }

    private int feedMdat(byte[] bArr, int i, int i2) throws IOException {
        int i3 = i;
        while (i2 > 0 && this.mode == MDAT) {
            if (this.current == null) {
                if (this.planIndex >= this.plan.size()) {
                    int iMin = (int) Math.min(i2, this.boxEnd == Long.MAX_VALUE ? Long.MAX_VALUE : this.boxEnd - this.position);
                    this.sink.write(bArr, i3, iMin);
                    this.position += (long) iMin;
                    i3 += iMin;
                    i2 -= iMin;
                } else {
                    Sample sample = this.plan.get(this.planIndex);
                    if (this.position < sample.start) {
                        int iMin2 = (int) Math.min(i2, Math.min(sample.start, this.boxEnd) - this.position);
                        this.sink.write(bArr, i3, iMin2);
                        this.position += (long) iMin2;
                        i3 += iMin2;
                        i2 -= iMin2;
                    } else if (this.position == sample.start) {
                        this.current = sample;
                        this.sampleFill = 0;
                        if (this.sampleBuffer.length < sample.size) {
                            this.sampleBuffer = new byte[sample.size];
                        }
                    } else {
                        throw new IOException("overlapping samples");
                    }
                }
            }
            if (this.current != null) {
                int iMin3 = Math.min(i2, this.current.size - this.sampleFill);
                System.arraycopy(bArr, i3, this.sampleBuffer, this.sampleFill, iMin3);
                this.sampleFill += iMin3;
                this.position += (long) iMin3;
                i3 += iMin3;
                i2 -= iMin3;
                if (this.sampleFill == this.current.size) {
                    decryptCurrent();
                    this.sink.write(this.sampleBuffer, 0, this.current.size);
                    this.current = null;
                    this.planIndex++;
                }
            }
            if (this.boxEnd != Long.MAX_VALUE && this.position >= this.boxEnd) {
                if (this.current != null) {
                    throw new IOException("sample past box end");
                }
                if (this.verdict == 0 && this.verifySeen > 0) {
                    decide();
                }
                this.plan = new ArrayList();
                this.planIndex = 0;
                this.mode = 0;
            }
        }
        return i3 - i;
    }

    private void decryptCurrent() throws IOException {
        int i;
        Sample sample = this.current;
        int[] iArr = sample.clear;
        int[] iArr2 = sample.enc;
        if (iArr == null) {
            i = sample.size;
        } else {
            i = 0;
            for (int i2 : iArr2) {
                i += i2;
            }
        }
        byte[] bArrKeystream = keystream(sample.counter, i);
        if (iArr == null) {
            for (int i3 = 0; i3 < sample.size; i3++) {
                byte[] bArr = this.sampleBuffer;
                bArr[i3] = (byte) (bArr[i3] ^ bArrKeystream[i3]);
            }
        } else {
            int i4 = 0;
            int i5 = 0;
            for (int i6 = 0; i6 < iArr.length; i6++) {
                i4 += iArr[i6];
                int i7 = 0;
                while (i7 < iArr2[i6] && i4 < sample.size) {
                    byte[] bArr2 = this.sampleBuffer;
                    bArr2[i4] = (byte) (bArrKeystream[i5] ^ bArr2[i4]);
                    i7++;
                    i4++;
                    i5++;
                }
            }
        }
        this.decryptedSamples++;
        if (this.verdict == 0 && sample.size > 0) {
            int i8 = (this.sampleBuffer[0] >> 5) & 7;
            if (this.verifySeen == 0) {
                this.verifyFirst = i8;
            } else if (i8 != this.verifyFirst) {
                this.verifyConsistent = false;
            }
            this.verifySeen++;
            if (i8 == 1) {
                this.verifyGood++;
            }
            if (this.verifySeen >= VERIFY_SAMPLES) {
                decide();
            }
        }
    }

    private void decide() {
        this.verdict = this.verifyConsistent && (this.verifyFirst == 1 || this.verifyFirst == 0) ? 1 : 2;
    }

    private byte[] keystream(byte[] bArr, int i) throws IOException {
        int i2 = (i + 15) / 16;
        byte[] bArr2 = new byte[Math.max(1, i2) * 16];
        byte[] bArr3 = (byte[]) bArr.clone();
        for (int i3 = 0; i3 < i2; i3++) {
            System.arraycopy(bArr3, 0, bArr2, i3 * 16, 16);
            for (int i4 = 15; i4 >= 0; i4--) {
                bArr3[i4] = (byte) (bArr3[i4] + 1);
                if (bArr3[i4] != 0) {
                    break;
                }
            }
        }
        try {
            return this.ecb.doFinal(bArr2);
        } catch (Exception e) {
            throw new IOException("aes failed: " + e.getMessage());
        }
    }

    private byte[] processMoof(byte[] bArr, long j) throws IOException {
        int i;
        byte[] bArr2;
        long j2;
        int i2;
        ArrayList arrayList = new ArrayList();
        int i3 = VERIFY_SAMPLES;
        while (true) {
            int i4 = i3 + VERIFY_SAMPLES;
            if (i4 > bArr.length) {
                break;
            }
            int iI32 = i32(bArr, i3);
            int iI33 = i32(bArr, i3 + 4);
            if (iI32 < VERIFY_SAMPLES || (i = i3 + iI32) > bArr.length) {
                break;
            }
            if (iI33 != TRAF) {
                bArr2 = bArr;
                j2 = j;
                i2 = i;
            } else {
                bArr2 = bArr;
                j2 = j;
                i2 = i;
                parseTraf(bArr2, i4, i2, j2, arrayList);
            }
            bArr = bArr2;
            i3 = i2;
            j = j2;
        }
        Collections.sort(arrayList, new Comparator<Sample>() {
            @Override
            public int compare(Sample sample, Sample sample2) {
                if (sample.start < sample2.start) {
                    return -1;
                }
                return sample.start > sample2.start ? 1 : 0;
            }
        });
        this.plan = arrayList;
        this.planIndex = 0;
        return bArr;
    }

    private void parseTraf(byte[] bArr, int i, int i2, long j, List<Sample> list) throws IOException {
        int iI32;
        int i3;
        byte[] bArr2 = bArr;
        ArrayList arrayList = new ArrayList();
        long jI64 = j;
        int iI33 = 0;
        int i4 = 0;
        int i5 = -1;
        int i6 = -1;
        int i7 = i;
        while (i7 + VERIFY_SAMPLES <= i2) {
            int iI34 = i32(bArr2, i7);
            int i8 = i7 + 4;
            int iI35 = i32(bArr2, i8);
            if (iI34 < VERIFY_SAMPLES || (i3 = i7 + iI34) > i2) {
                break;
            }
            if (iI35 == TFHD) {
                int iU24 = u24(bArr2, i7 + 9);
                int i9 = i7 + 16;
                if ((iU24 & 1) != 0) {
                    jI64 = i64(bArr2, i9);
                    i9 += VERIFY_SAMPLES;
                }
                if ((iU24 & 2) != 0) {
                    i9 += 4;
                }
                if ((iU24 & VERIFY_SAMPLES) != 0) {
                    i9 += 4;
                }
                if ((iU24 & 16) != 0) {
                    iI33 = i32(bArr2, i9);
                }
            } else if (iI35 == TRUN) {
                arrayList.add(new int[]{i7, iI34});
            } else if (iI35 == SENC) {
                i6 = i7;
                i5 = i3;
            }
            if (iI35 == SENC || iI35 == SAIZ || iI35 == SAIO || iI35 == SBGP || iI35 == SGPD) {
                bArr2[i8] = 102;
                bArr2[i7 + 5] = 114;
                bArr2[i7 + 6] = 101;
                bArr2[i7 + 7] = 101;
            }
            i7 = i3;
        }
        if (i6 < 0) {
            return;
        }
        ArrayList arrayList2 = new ArrayList();
        Iterator it = arrayList.iterator();
        long jI32 = jI64;
        while (it.hasNext()) {
            int i10 = ((int[]) it.next())[i4];
            int iU25 = u24(bArr2, i10 + 9);
            int iI36 = i32(bArr2, i10 + 12);
            int i11 = i10 + 16;
            if ((iU25 & 1) != 0) {
                jI32 = ((long) i32(bArr2, i11)) + jI64;
                i11 += 4;
            }
            if ((iU25 & 4) != 0) {
                i11 += 4;
            }
            int i12 = i4;
            while (i12 < iI36) {
                if ((iU25 & 256) != 0) {
                    i11 += 4;
                }
                if ((iU25 & 512) == 0) {
                    iI32 = iI33;
                } else {
                    iI32 = i32(bArr2, i11);
                    i11 += 4;
                }
                int i13 = i4;
                if ((iU25 & 1024) != 0) {
                    i11 += 4;
                }
                if ((iU25 & 2048) != 0) {
                    i11 += 4;
                }
                Iterator it2 = it;
                long j2 = iI32;
                long[] jArr = new long[2];
                jArr[i13] = jI32;
                jArr[1] = j2;
                arrayList2.add(jArr);
                jI32 += j2;
                i12++;
                bArr2 = bArr;
                i4 = i13;
                it = it2;
            }
            bArr2 = bArr;
        }
        parseSenc(bArr, i6, i5, arrayList2, list);
    }

    private void parseSenc(byte[] bArr, int i, int i2, List<long[]> list, List<Sample> list2) throws IOException {
        int i3;
        char c;
        int[] iArr;
        int[] iArr2;
        int iU24 = u24(bArr, i + 9);
        int i4 = i + 12;
        if ((iU24 & 1) != 0) {
            i4 += 20;
        }
        int iI32 = i32(bArr, i4);
        int i5 = i4 + 4;
        int i6 = VERIFY_SAMPLES;
        int i7 = 0;
        while (true) {
            i3 = 16;
            if (i6 > 16 || i7 != 0) {
                break;
            }
            if (fits(bArr, i5, i2, iI32, i6, (iU24 & 2) != 0)) {
                i7 = i6;
            }
            i6 += VERIFY_SAMPLES;
        }
        if (i7 == 0) {
            throw new IOException("unreadable sample encryption table");
        }
        int iMin = Math.min(iI32, list.size());
        int i8 = 0;
        while (i8 < iI32) {
            byte[] bArr2 = new byte[i3];
            System.arraycopy(bArr, i5, bArr2, 0, i7);
            i5 += i7;
            if ((iU24 & 2) == 0) {
                c = 1;
                iArr = null;
                iArr2 = null;
            } else {
                int iU16 = u16(bArr, i5);
                i5 += 2;
                iArr = new int[iU16];
                iArr2 = new int[iU16];
                for (int i9 = 0; i9 < iU16; i9++) {
                    iArr[i9] = u16(bArr, i5);
                    iArr2[i9] = i32(bArr, i5 + 2);
                    i5 += 6;
                }
                c = 1;
            }
            if (i8 < iMin) {
                Sample sample = new Sample();
                sample.start = list.get(i8)[0];
                sample.size = (int) list.get(i8)[c];
                sample.counter = bArr2;
                sample.clear = iArr;
                sample.enc = iArr2;
                list2.add(sample);
            }
            i8++;
            i3 = 16;
        }
    }

    private static boolean fits(byte[] bArr, int i, int i2, int i3, int i4, boolean z) {
        for (int i5 = 0; i5 < i3; i5++) {
            i += i4;
            if (z) {
                if (i + 2 > i2) {
                    return false;
                }
                i += (u16(bArr, i) * 6) + 2;
            }
            if (i > i2) {
                return false;
            }
        }
        return i == i2;
    }

    private byte[] processFtyp(byte[] bArr) {
        int i = 16;
        if (bArr.length >= 16) {
            setInt(bArr, VERIFY_SAMPLES, ISOM);
            while (true) {
                int i2 = i + 4;
                if (i2 > bArr.length) {
                    break;
                }
                if (i32(bArr, i) == ISO8) {
                    setInt(bArr, i, ISO6);
                }
                i = i2;
            }
        }
        return bArr;
    }

    private static void setInt(byte[] bArr, int i, int i2) {
        bArr[i] = (byte) (i2 >>> 24);
        bArr[i + 1] = (byte) (i2 >>> 16);
        bArr[i + 2] = (byte) (i2 >>> VERIFY_SAMPLES);
        bArr[i + MDAT] = (byte) i2;
    }

    private byte[] processMoov(byte[] bArr) {
        patchChildren(bArr, VERIFY_SAMPLES, bArr.length, 0);
        return bArr;
    }

    private void patchChildren(byte[] bArr, int i, int i2, int i3) {
        int i4;
        int i5;
        while (true) {
            int i6 = i + VERIFY_SAMPLES;
            if (i6 <= i2) {
                int iI32 = i32(bArr, i);
                int iI33 = i32(bArr, i + 4);
                if (iI32 < VERIFY_SAMPLES || (i4 = iI32 + i) > i2) {
                    return;
                }
                if (iI33 == PSSH) {
                    setType(bArr, i, FREE);
                } else if (iI33 == TRAK || iI33 == MDIA || iI33 == MINF || iI33 == STBL) {
                    patchChildren(bArr, i6, i4, i3 + 1);
                } else if (iI33 == STSD) {
                    int i7 = i + 16;
                    while (i7 + VERIFY_SAMPLES <= i4) {
                        int iI34 = i32(bArr, i7);
                        int iI35 = i32(bArr, i7 + 4);
                        if (iI34 < VERIFY_SAMPLES || (i5 = iI34 + i7) > i4) {
                            break;
                        }
                        if (iI35 == ENCA) {
                            patchProtectedEntry(bArr, i7, i5);
                        }
                        i7 = i5;
                    }
                }
                i = i4;
            } else {
                return;
            }
        }
    }

    private void patchProtectedEntry(byte[] bArr, int i, int i2) {
        int i3;
        int iU16 = u16(bArr, i + 16);
        int i4 = i + 36;
        if (iU16 == 1) {
            i4 += 16;
        } else if (iU16 == 2) {
            i4 += 36;
        }
        int iI32 = 0;
        int i5 = -1;
        while (true) {
            int i6 = i4 + VERIFY_SAMPLES;
            if (i6 > i2) {
                break;
            }
            int iI33 = i32(bArr, i4);
            int iI34 = i32(bArr, i4 + 4);
            if (iI33 < VERIFY_SAMPLES || (i3 = iI33 + i4) > i2) {
                break;
            }
            if (iI34 == SINF) {
                while (true) {
                    int i7 = i6 + VERIFY_SAMPLES;
                    if (i7 > i3) {
                        break;
                    }
                    int iI35 = i32(bArr, i6);
                    int iI36 = i32(bArr, i6 + 4);
                    if (iI35 < VERIFY_SAMPLES || (i6 = i6 + iI35) > i3) {
                        break;
                    } else if (iI36 == FRMA && iI35 >= 12) {
                        iI32 = i32(bArr, i7);
                    }
                }
                i5 = i4;
            }
            i4 = i3;
        }
        if (i5 >= 0 && iI32 != 0) {
            setType(bArr, i, iI32);
            setType(bArr, i5, FREE);
        }
    }

    private static void setType(byte[] bArr, int i, int i2) {
        bArr[i + 4] = (byte) (i2 >>> 24);
        bArr[i + 5] = (byte) (i2 >>> 16);
        bArr[i + 6] = (byte) (i2 >>> VERIFY_SAMPLES);
        bArr[i + 7] = (byte) i2;
    }

    private static long u32(byte[] bArr, int i) {
        return ((long) (bArr[i + MDAT] & 255)) | (((long) (bArr[i] & 255)) << 24) | ((long) ((bArr[i + 1] & 255) << 16)) | ((long) ((bArr[i + 2] & 255) << VERIFY_SAMPLES));
    }

    private static int i32(byte[] bArr, int i) {
        return (bArr[i + MDAT] & 255) | ((bArr[i] & 255) << 24) | ((bArr[i + 1] & 255) << 16) | ((bArr[i + 2] & 255) << VERIFY_SAMPLES);
    }

    private static long i64(byte[] bArr, int i) {
        return u32(bArr, i + 4) | (u32(bArr, i) << 32);
    }

    private static int u24(byte[] bArr, int i) {
        return (bArr[i + 2] & 255) | ((bArr[i] & 255) << 16) | ((bArr[i + 1] & 255) << VERIFY_SAMPLES);
    }

    private static int u16(byte[] bArr, int i) {
        return (bArr[i + 1] & 255) | ((bArr[i] & 255) << VERIFY_SAMPLES);
    }
}
