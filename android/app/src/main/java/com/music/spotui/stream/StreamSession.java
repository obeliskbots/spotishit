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
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;

final class StreamSession implements Runnable {
    private static final String AGENT = "Mozilla/5.0 (Linux; Android 14) Gecko/20100101 Firefox/134.0";
    private static final String APP_VERSION = "1.2.59.502.gc8679f9c";
    private static final int BACKUP_ATTEMPTS = 3;
    static final int DONE = 2;
    static final int FAILED = 3;
    private static final String LICENSE_URL = "https://gew1-spclient.spotify.com/widevine-license/v1/audio/license";
    private static final long LONG_TRACK_MS = 45000;
    private static final int MAX_CANDIDATES = 3;
    private static final int MIN_READY_BYTES = 80000;
    private static final ExecutorService POOL = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "NbStreamIo");
            thread.setDaemon(true);
            return thread;
        }
    });
    static final int READY = 1;
    static final int RESOLVING = 0;
    private static final long STALL_MS = 30000;
    private static final String TAG = "NbStream";
    private static final long TRUNCATED_MS = 31500;
    private static final String VENDOR_URL = "https://k.audiokit.cn/total/sa.php";
    private static final String WEBSITE = "tp-spotify";
    private volatile boolean anotherRecording;
    volatile boolean cancelled;
    final Context context;
    private final File directory;
    private long downloadEpoch;
    private boolean downloadOnly;
    private boolean exactOnly;
    private File file;
    private boolean identityChecked;
    volatile boolean keyProblem;
    private int outFill;
    private RandomAccessFile output;
    volatile boolean play;
    volatile boolean probe;
    private boolean promoteRequested;
    final String query;
    private boolean readyFired;
    private long skipOutput;
    final Object song;
    final String songId;
    volatile long startedToken;
    volatile long token;
    final String trackId;
    volatile boolean unavailable;
    private long written;
    volatile int state = RESOLVING;
    volatile String error = "";
    private final Object gate = new Object();
    private final List<Object> callbacks = new ArrayList();
    private long total = -1;
    private final byte[] outBuffer = new byte[131072];

    private static final class BadKey extends IOException {
        BadKey(String str) {
            super(str);
        }
    }

    static final class WrongTrack extends IOException {
        WrongTrack(String str) {
            super(str);
        }
    }

    private static final class Resolved {
        String cdn;
        String fileId;
        byte[] key;

        private Resolved() {
        }
    }

    StreamSession(Context context, String str, String str2, Object obj, String str3, long j, boolean z, File file) {
        this.context = context;
        this.query = str;
        this.trackId = str2;
        this.song = obj;
        this.songId = str3;
        this.token = j;
        this.play = z;
        this.directory = file;
        this.file = new File(file, str3 + "-" + str2 + ".m4a.part");
    }

    File currentFile() {
        File file;
        synchronized (this.gate) {
            file = this.file;
        }
        return file;
    }

    void setFile(File file) {
        synchronized (this.gate) {
            this.file = file;
        }
    }

    long total() {
        return this.total;
    }

    long written() {
        return this.written;
    }

    boolean terminal() {
        return this.state == DONE || this.state == 3;
    }

    void cancel() {
        this.cancelled = true;
        synchronized (this.gate) {
            this.gate.notifyAll();
        }
    }

    void promoteWhenDone(Object obj) {
        synchronized (this.gate) {
            this.promoteRequested = true;
            if (obj != null) {
                this.callbacks.add(obj);
            }
        }
    }

    void markPromoteHandled() {
        synchronized (this.gate) {
            this.promoteRequested = false;
        }
    }

    boolean promoteIsRequested() {
        boolean z;
        synchronized (this.gate) {
            z = this.promoteRequested;
        }
        return z;
    }

    List<Object> takeCallbacks() {
        ArrayList arrayList;
        synchronized (this.gate) {
            arrayList = new ArrayList(this.callbacks);
            this.callbacks.clear();
        }
        return arrayList;
    }

    int await(long j, long j2) throws IOException {
        NativePrefetch.consume(this);
        long jCurrentTimeMillis = System.currentTimeMillis() + j2;
        synchronized (this.gate) {
            while (true) {
                if (this.state == 3 && this.written <= j) {
                    throw new IOException("stream failed: " + this.error);
                }
                if (this.written > j) {
                    return (int) Math.min(2147483647L, this.written - j);
                }
                if (this.state != DONE && (this.total < 0 || j < this.total)) {
                    if (this.cancelled) {
                        throw new IOException("stream cancelled");
                    }
                    long jCurrentTimeMillis2 = jCurrentTimeMillis - System.currentTimeMillis();
                    if (jCurrentTimeMillis2 <= 0) {
                        throw new IOException("stream stalled");
                    }
                    try {
                        this.gate.wait(Math.min(jCurrentTimeMillis2, 500L));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("interrupted");
                    }
                }
                return -1;
            }
        }
    }

    @Override
    public void run() {
        try {
            attempt();
        } catch (Throwable th) {
            if (!NativePrefetch.parked(this, th)) {
                fail(th);
            }
        }
    }

    private void attempt() throws Exception {
        String strBearer = NbStream.bearer();
        if (strBearer.length() == 0) {
            throw new IOException("no spotify authorization");
        }
        try {
            primary(strBearer);
        } catch (Exception e) {
            if (this.cancelled || this.readyFired || Thread.currentThread().isInterrupted()) {
                throw e;
            }
            resetOutput();
            boolean z = e instanceof WrongTrack;
            this.exactOnly = z;
            if ((this.play || z) && !this.probe && !this.cancelled && backup(strBearer)) {
                finish();
                Log.i(TAG, "track " + this.trackId + " completed by provider=drmare-backup");
                return;
            }
            boolean z2 = true;
            if ((z || this.anotherRecording) && !this.cancelled) {
                this.unavailable = true;
                YouTubeFallback.markUnavailable(this.trackId);
            }
            if (!z && !this.anotherRecording && !(e instanceof BadKey) && !"no usable key".equals(e.getMessage())) {
                z2 = false;
            }
            this.keyProblem = z2;
            throw e;
        }
    }

    private void primary(final String str) throws Exception {
        Iterator it;
        String[] strArr = (String[]) NbStream.legacy("candidateFileIds", new Class[]{String.class, String.class, String.class, String.class}, new Object[]{this.trackId, str, "", APP_VERSION});
        int iMin = Math.min(strArr.length, 3);
        ArrayList arrayList = new ArrayList();
        for (int i = RESOLVING; i < iMin; i += READY) {
            final String str2 = strArr[i];
            arrayList.add(POOL.submit(new Callable<Resolved>() {
                @Override
                public Resolved call() throws Exception {
                    return StreamSession.this.resolve(str2, str);
                }
            }));
        }
        Exception e = null;
        for (int i2 = RESOLVING; i2 < iMin; i2 += READY) {
            try {
                if (this.cancelled) {
                    break;
                }
                try {
                    try {
                        Resolved resolved = (Resolved) ((Future) arrayList.get(i2)).get();
                        if (resolved != null) {
                            if (this.probe) {
                                Iterator it2 = arrayList.iterator();
                                while (it2.hasNext()) {
                                    ((Future) it2.next()).cancel(true);
                                }
                                this.state = DONE;
                                Iterator it3 = arrayList.iterator();
                                while (it3.hasNext()) {
                                    ((Future) it3.next()).cancel(true);
                                }
                                return;
                            }
                            Log.i(TAG, "track " + this.trackId + " asset " + (i2 + READY) + "/" + iMin + " key=cache cdn=" + hostOf(resolved.cdn));
                            transferAll(resolved);
                            finish();
                            Iterator it4 = arrayList.iterator();
                            while (it4.hasNext()) {
                                ((Future) it4.next()).cancel(true);
                            }
                            return;
                        }
                        e = new IOException("no usable key");
                    } catch (Exception e2) {
                        e = e2;
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                            this.cancelled = true;
                        }
                        Log.w(TAG, "track " + this.trackId + " asset " + (i2 + READY) + " rejected: " + e.getMessage());
                        resetOutput();
                        if (this.readyFired || (e instanceof WrongTrack)) {
                            it = arrayList.iterator();
                            while (it.hasNext()) {
                                ((Future) it.next()).cancel(true);
                            }
                            if (!this.cancelled) {
                                throw new IOException("cancelled");
                            }
                            if (e == null) {
                                throw e;
                            }
                            throw new IOException("no usable key");
                        }
                    }
                } catch (ExecutionException e3) {
                    Throwable cause = e3.getCause();
                    if (!(cause instanceof Exception)) {
                        throw e3;
                    }
                    throw ((Exception) cause);
                }
            } catch (Throwable th) {
                Iterator it5 = arrayList.iterator();
                while (it5.hasNext()) {
                    ((Future) it5.next()).cancel(true);
                }
                throw th;
            }
        }
        it = arrayList.iterator();
        while (it.hasNext()) {
            ((Future) it.next()).cancel(true);
        }
        if (!this.cancelled) {
            throw new IOException("cancelled");
        }
        if (e == null) {
            throw e;
        }
        throw new IOException("no usable key");
    }

    File downloadBackup(String str, long j) throws Exception {
        this.downloadOnly = true;
        this.downloadEpoch = j;
        checkCancelled();
        if (str == null || str.length() == 0 || !backup(str)) {
            throw new IOException(this.cancelled ? "Cancelled" : "DRmare assets exhausted");
        }
        checkCancelled();
        synchronized (this.gate) {
            this.output.getFD().sync();
            this.output.close();
            this.output = null;
        }
        return this.file;
    }

    public void checkCancelled() throws IOException {
        if (this.downloadOnly && !DrmareDownload.epochCurrent(this.downloadEpoch)) {
            this.cancelled = true;
        }
        if (this.cancelled || Thread.currentThread().isInterrupted()) {
            throw new IOException("Cancelled");
        }
    }

    private boolean backup(String str) {
        try {
            checkCancelled();
            ArrayList arrayList = new ArrayList();
            String strGid = Drmare.gid(this.trackId);
            if (strGid != null) {
                try {
                    String strMetadata = Drmare.metadata(strGid, str);
                    Log.i(TAG, "backup metadata ids=" + Drmare.markers(strMetadata, "file_id") + " files=" + Drmare.markers(strMetadata, "file") + " images=" + Drmare.markers(strMetadata, "image") + " bytes=" + strMetadata.length());
                    ProtectedAlternatives.streamAssets(arrayList, strMetadata, str);
                    arrayList.addAll(Drmare.fileIds(strMetadata));
                    Log.i(TAG, "backup metadata assets=" + arrayList.size());
                } catch (Exception e) {
                    Log.w(TAG, "backup metadata unavailable: " + e.getMessage());
                }
            }
            for (int i = READY; i < Drmare.MANIFESTS.length && !this.exactOnly; i += READY) {
                checkCancelled();
                String str2 = Drmare.MANIFESTS[i];
                try {
                    List<String> listFileIds = Drmare.fileIds(Drmare.manifest(this.trackId, str2, str));
                    Log.i(TAG, "backup manifest " + (str2.length() == 0 ? "default" : str2) + " ids=" + listFileIds.size());
                    for (String str3 : listFileIds) {
                        if (str3 != null && str3.length() > 0 && !arrayList.contains(str3)) {
                            arrayList.add(str3);
                        }
                    }
                } catch (Exception e2) {
                    if (str2.length() == 0) {
                        str2 = "default";
                    }
                    Log.w(TAG, "backup manifest " + str2 + " unavailable: " + e2.getMessage());
                }
            }
            try {
                if (this.exactOnly) {
                    throw new IOException("primary manifest belongs to another recording");
                }
                String[] strArr = (String[]) NbStream.legacy("candidateFileIds", new Class[]{String.class, String.class, String.class, String.class}, new Object[]{this.trackId, str, "", APP_VERSION});
                int length = strArr.length;
                for (int i2 = RESOLVING; i2 < length; i2 += READY) {
                    String str4 = strArr[i2];
                    if (str4 != null && str4.length() > 0 && !arrayList.contains(str4)) {
                        arrayList.add(str4);
                    }
                }
                if (arrayList.isEmpty()) {
                    return false;
                }
                Log.i(TAG, "backup provider started for " + this.trackId + " with " + arrayList.size() + " assets");
                for (int i3 = RESOLVING; i3 < arrayList.size(); i3 += READY) {
                    checkCancelled();
                    if (this.cancelled) {
                        return false;
                    }
                    String str5 = (String) arrayList.get(i3);
                    try {
                        try {
                            if (backupAsset(str5, str)) {
                                return true;
                            }
                        } catch (BadKey e3) {
                            Log.w(TAG, "backup asset " + str5 + " rejected: " + e3.getMessage());
                        }
                    } catch (Exception e4) {
                        Log.w(TAG, "backup asset " + str5 + " failed: " + e4.getMessage());
                    }
                    if (this.readyFired) {
                        return false;
                    }
                    resetOutput();
                }
                return false;
            } catch (Throwable error) {
                Log.w(TAG, "backup provider failed: " + String.valueOf(error));
                return false;
            }
        } catch (Throwable th2) {
            Log.w(TAG, "backup provider failed: " + String.valueOf(th2));
            return false;
        }
    }

    private Resolved backupResolve(String str, String str2) throws Exception {
        checkCancelled();
        String str3 = (String) NbStream.legacy("fetchPssh", new Class[]{String.class}, new Object[]{str});
        if (str3 == null || str3.length() == 0) {
            throw new IOException("no seektable pssh");
        }
        String str4 = (String) NbStream.legacy("keyIds", new Class[]{String.class}, new Object[]{str3});
        String str5 = (String) NbStream.legacy("vendorCall", new Class[]{String.class, String.class}, new Object[]{VENDOR_URL, (String) NbStream.legacy("getKeysEnvelope", new Class[]{String.class, String.class, String.class, String.class, String.class, String.class}, new Object[]{str4, NbStream.legacy("deviceValue", new Class[]{Object.class, String.class, String.class}, new Object[]{this.context, "android_id", "nb-uid"}), NbStream.legacy("persistentId", new Class[]{Object.class, String.class}, new Object[]{this.context, "nb-guid"}), this.context.getPackageName(), NbStream.versionName(this.context), WEBSITE})});
        String strKeyForKid = Drmare.keyForKid(str5, str4);
        Log.i(TAG, "backup keys " + str + " pairs=" + Drmare.markers(str5, "kid") + " matched=" + (strKeyForKid.length() >= 32));
        if (strKeyForKid.length() < 32) {
            strKeyForKid = (String) NbStream.legacy("firstKey", new Class[]{String.class}, new Object[]{str5});
        }
        if (strKeyForKid == null || strKeyForKid.length() < 32) {
            return null;
        }
        String str6 = (String) NbStream.legacy("resolveCdn", new Class[]{String.class, String.class, String.class, String.class}, new Object[]{str, str2, "", APP_VERSION});
        if (str6 == null || str6.length() == 0) {
            throw new IOException("no cdn url");
        }
        Resolved resolved = new Resolved();
        resolved.fileId = str;
        resolved.key = keyBytes(strKeyForKid);
        resolved.cdn = str6;
        if (resolved.key == null) {
            return null;
        }
        return resolved;
    }

    private boolean backupAsset(String str, String str2) throws Exception {
        checkCancelled();
        Resolved resolvedBackupResolve = backupResolve(str, str2);
        if (resolvedBackupResolve == null) {
            throw new IOException("no usable key");
        }
        long jProbe = Drmare.probe(resolvedBackupResolve.cdn, AGENT);
        if (jProbe > 0 && jProbe <= 80000) {
            throw new IOException("unusable length " + jProbe);
        }
        try {
            return transferWithRetry(resolvedBackupResolve, jProbe);
        } catch (BadKey e) {
            if (this.cancelled || this.readyFired) {
                throw e;
            }
            Log.w(TAG, "backup asset " + str + " cached key rejected: " + e.getMessage());
            String strLicenseKey = licenseKey(str, str2);
            if (strLicenseKey == null) {
                throw e;
            }
            Resolved resolved = new Resolved();
            resolved.fileId = str;
            resolved.cdn = resolvedBackupResolve.cdn;
            resolved.key = keyBytes(strLicenseKey);
            if (resolved.key == null) {
                throw e;
            }
            Log.i(TAG, "backup asset " + str + " retrying with key=licence");
            return transferWithRetry(resolved, jProbe);
        }
    }

    private boolean transferWithRetry(Resolved resolved, long j) throws Exception {
        int i = READY;
        while (true) {
            try {
                return backupTransfer(resolved, j);
            } catch (BadKey e) {
                throw e;
            } catch (WrongTrack e2) {
                throw e2;
            } catch (Exception e3) {
                if (this.cancelled || this.readyFired || i >= 3) {
                    throw e3;
                }
                Log.w(TAG, "backup transfer retry " + i + " for " + this.trackId + ": " + e3.getMessage());
                resetOutput();
                Thread.sleep(((long) i) * 250);
                i += READY;
            }
        }
    }

    private String licenseKey(String str, String str2) {
        try {
            String str3 = (String) NbStream.legacy("fetchPssh", new Class[]{String.class}, new Object[]{str});
            if (str3 != null && str3.length() != 0) {
                Object objLegacy = NbStream.legacy("obtainKey", new Class[]{String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, String.class, Boolean.TYPE}, new Object[]{str3, str2, "", APP_VERSION, LICENSE_URL, VENDOR_URL, NbStream.legacy("deviceValue", new Class[]{Object.class, String.class, String.class}, new Object[]{this.context, "android_id", "nb-uid"}), NbStream.legacy("persistentId", new Class[]{Object.class, String.class}, new Object[]{this.context, "nb-guid"}), this.context.getPackageName(), NbStream.versionName(this.context), WEBSITE, Boolean.TRUE});
                String strValueOf = objLegacy == null ? "" : String.valueOf(objLegacy);
                if (strValueOf.length() < 32) {
                    Log.w(TAG, "backup licence leg returned no key for " + str);
                    return null;
                }
                Log.i(TAG, "backup licence key acquired for " + str);
                return strValueOf;
            }
            return null;
        } catch (Throwable th) {
            Log.w(TAG, "backup licence leg failed for " + str + ": " + String.valueOf(th));
            return null;
        }
    }

    private static byte[] keyBytes(String str) {
        if (str == null || str.length() < 32) {
            return null;
        }
        byte[] bArr = new byte[16];
        for (int i = RESOLVING; i < 16; i += READY) {
            int i2 = i * DONE;
            try {
                bArr[i] = (byte) Integer.parseInt(str.substring(i2, i2 + DONE), 16);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return bArr;
    }

    private boolean backupTransfer(Resolved resolved, long j) throws Exception {
        NativePrefetch.rememberBackup(this, resolved);
        checkCancelled();
        synchronized (this.gate) {
            this.total = j > 0 ? j : -1L;
            this.directory.mkdirs();
            if (this.output == null) {
                this.output = new RandomAccessFile(this.file, "rw");
            }
            this.output.setLength(0L);
            this.output.seek(0L);
            this.written = 0L;
            this.outFill = RESOLVING;
            this.skipOutput = 0L;
            this.gate.notifyAll();
        }
        final Mp4Cenc mp4Cenc = new Mp4Cenc(resolved.key, new Mp4Cenc.Sink() {
            @Override
            public void write(byte[] bArr, int i, int i2) throws IOException {
                StreamSession.this.emit(bArr, i, i2);
            }
        });
        Drmare.transfer(resolved.cdn, AGENT, j, 4194304L, 12582912L, new Drmare.Sink() {
            @Override
            public void length(long j2) {
                if (j2 <= 0) {
                    return;
                }
                synchronized (StreamSession.this.gate) {
                    if (StreamSession.this.total <= 0) {
                        StreamSession.this.total = j2;
                        StreamSession.this.gate.notifyAll();
                    }
                }
            }

            @Override
            public void write(byte[] bArr, int i, int i2) throws IOException {
                StreamSession.this.checkCancelled();
                mp4Cenc.feed(bArr, i, i2);
                StreamSession.this.flush();
                if (mp4Cenc.verdict() == StreamSession.DONE) {
                    throw new BadKey("key does not decrypt this asset");
                }
                if (mp4Cenc.verdict() == StreamSession.READY && StreamSession.this.written >= 80000) {
                    StreamSession.this.checkIdentity();
                    if (!StreamSession.this.downloadOnly && !StreamSession.this.readyFired) {
                        StreamSession.this.fireReady();
                    }
                }
            }
        });
        mp4Cenc.finish();
        flush();
        if (mp4Cenc.verdict() == DONE) {
            throw new BadKey("key does not decrypt this asset");
        }
        if (this.downloadOnly && mp4Cenc.verdict() != READY) {
            throw new IOException("backup audio validation unavailable");
        }
        synchronized (this.gate) {
            if (this.total <= 0) {
                this.total = this.written;
            }
        }
        if (mp4Cenc.position() != this.total) {
            throw new IOException("truncated asset " + mp4Cenc.position() + "/" + this.total);
        }
        checkIdentity();
        verifyDuration();
        if (!this.downloadOnly && !this.readyFired) {
            fireReady();
        }
        Log.i(TAG, "track " + this.trackId + " backup complete key=cache cdn=" + hostOf(resolved.cdn) + " asset=" + resolved.fileId + " bytes=" + this.written);
        return true;
    }

    private long expectedMs() {
        try {
            Object objCall = NbStream.call(this.song, "getDurationMs");
            if (objCall instanceof Number) {
                return ((Number) objCall).longValue();
            }
            return 0L;
        } catch (Throwable th) {
            return 0L;
        }
    }

    public void checkIdentity() throws IOException {
        long jDurationMs;
        if (this.identityChecked) {
            return;
        }
        long jExpectedMs = expectedMs();
        synchronized (this.gate) {
            jDurationMs = Drmare.durationMs(this.file);
        }
        if (jExpectedMs > 0 && jDurationMs > 0 && !Drmare.durationMatches(jDurationMs, jExpectedMs)) {
            Log.w(TAG, "track " + this.trackId + " asset is " + jDurationMs + "ms but the track is " + jExpectedMs + "ms; another recording");
            this.anotherRecording = true;
            throw new WrongTrack("asset belongs to another recording " + jDurationMs + "ms of " + jExpectedMs + "ms");
        }
        Log.i(TAG, "track " + this.trackId + " identity " + ((jDurationMs <= 0 || jExpectedMs <= 0) ? new StringBuilder().append("unverified asset=").append(jDurationMs).append("ms track=").append(jExpectedMs) : new StringBuilder().append("matched ").append(jDurationMs)).append("ms").toString());
        this.identityChecked = true;
    }

    private void verifyDuration() throws IOException {
        long jExpectedMs = expectedMs();
        long jDurationMs = Drmare.durationMs(this.file);
        if (this.downloadOnly) {
            Drmare.requireDuration(jDurationMs, jExpectedMs);
            return;
        }
        if (jDurationMs <= 0) {
            Log.w(TAG, "track " + this.trackId + " duration unreadable");
        } else {
            if (jExpectedMs > LONG_TRACK_MS && jDurationMs < TRUNCATED_MS) {
                throw new IOException("truncated output " + jDurationMs + "ms of " + jExpectedMs + "ms");
            }
            Log.i(TAG, "track " + this.trackId + " duration " + jDurationMs + "ms expected " + jExpectedMs + "ms");
        }
    }

    public Resolved resolve(final String str, final String str2) throws Exception {
        Future futureSubmit = POOL.submit(new Callable<String>() {
            @Override
            public String call() throws Exception {
                return (String) NbStream.legacy("resolveCdn", new Class[]{String.class, String.class, String.class, String.class}, new Object[]{str, str2, "", StreamSession.APP_VERSION});
            }
        });
        String str3 = (String) NbStream.legacy("keyIds", new Class[]{String.class}, new Object[]{(String) NbStream.legacy("fetchPssh", new Class[]{String.class}, new Object[]{str})});
        String str4 = (String) NbStream.legacy("vendorCall", new Class[]{String.class, String.class}, new Object[]{VENDOR_URL, (String) NbStream.legacy("getKeysEnvelope", new Class[]{String.class, String.class, String.class, String.class, String.class, String.class}, new Object[]{str3, NbStream.legacy("deviceValue", new Class[]{Object.class, String.class, String.class}, new Object[]{this.context, "android_id", "nb-uid"}), NbStream.legacy("persistentId", new Class[]{Object.class, String.class}, new Object[]{this.context, "nb-guid"}), this.context.getPackageName(), NbStream.versionName(this.context), WEBSITE})});
        String strKeyForKid = Drmare.keyForKid(str4, str3);
        Log.i(TAG, "keys " + this.trackId + " pairs=" + Drmare.markers(str4, "kid") + " matched=" + (strKeyForKid.length() >= 32 ? READY : false));
        if (strKeyForKid.length() < 32) {
            strKeyForKid = (String) NbStream.legacy("firstKey", new Class[]{String.class}, new Object[]{str4});
        }
        if (strKeyForKid == null || strKeyForKid.length() < 32) {
            futureSubmit.cancel(true);
            return null;
        }
        Resolved resolved = new Resolved();
        resolved.fileId = str;
        resolved.key = keyBytes(strKeyForKid);
        if (resolved.key == null) {
            futureSubmit.cancel(true);
            return null;
        }
        resolved.cdn = (String) futureSubmit.get();
        if (resolved.cdn == null || resolved.cdn.length() == 0) {
            throw new IOException("no cdn url");
        }
        return resolved;
    }

    private void transferAll(Resolved resolved) throws Exception {
        NativePrefetch.remember(this, resolved);
        int i = RESOLVING;
        while (true) {
            i += READY;
            try {
                transfer(resolved);
                return;
            } catch (BadKey e) {
                throw e;
            } catch (WrongTrack e2) {
                throw e2;
            } catch (IOException e3) {
                if (this.cancelled || i >= 4) {
                    throw e3;
                }
                Log.w(TAG, "track " + this.trackId + " transfer interrupted at " + this.written + ": " + e3.getMessage());
                Thread.sleep(((long) i) * 250);
            }
        }
    }

    private void transfer(Resolved resolved) throws Exception {
        HttpURLConnection httpURLConnection = (HttpURLConnection) new URL(resolved.cdn).openConnection();
        httpURLConnection.setInstanceFollowRedirects(true);
        httpURLConnection.setConnectTimeout(8000);
        httpURLConnection.setReadTimeout(20000);
        httpURLConnection.setRequestProperty("user-agent", AGENT);
        httpURLConnection.setRequestProperty("accept-encoding", "identity");
        int responseCode = httpURLConnection.getResponseCode();
        if (responseCode < 200 || responseCode >= 300) {
            throw new IOException("cdn HTTP " + responseCode);
        }
        long contentLengthLong = httpURLConnection.getContentLengthLong();
        if (contentLengthLong <= 80000) {
            throw new IOException("unusable length " + contentLengthLong);
        }
        synchronized (this.gate) {
            if (this.total >= 0 && this.total != contentLengthLong) {
                throw new BadKey("asset length changed");
            }
            this.total = contentLengthLong;
            if (this.output == null) {
                this.directory.mkdirs();
                this.output = new RandomAccessFile(this.file, "rw");
                this.output.setLength(0L);
            }
            this.gate.notifyAll();
        }
        this.skipOutput = this.written;
        this.outFill = RESOLVING;
        Mp4Cenc mp4Cenc = new Mp4Cenc(resolved.key, new Mp4Cenc.Sink() {
            @Override
            public void write(byte[] bArr, int i, int i2) throws IOException {
                StreamSession.this.emit(bArr, i, i2);
            }
        });
        InputStream inputStream = httpURLConnection.getInputStream();
        byte[] bArr = new byte[32768];
        System.currentTimeMillis();
        while (true) {
            try {
                int i = inputStream.read(bArr);
                if (i >= 0) {
                    if (this.cancelled) {
                        throw new IOException("cancelled");
                    }
                    if (i != 0) {
                        mp4Cenc.feed(bArr, RESOLVING, i);
                        flush();
                        if (mp4Cenc.verdict() == DONE) {
                            throw new BadKey("key does not decrypt this asset");
                        }
                        if (!this.readyFired && mp4Cenc.verdict() == READY && this.written >= 80000) {
                            checkIdentity();
                            fireReady();
                        }
                        System.currentTimeMillis();
                    }
                } else {
                    mp4Cenc.finish();
                    flush();
                    if (mp4Cenc.verdict() == DONE) {
                        throw new BadKey("key does not decrypt this asset");
                    }
                    if (mp4Cenc.position() != this.total) {
                        throw new IOException("truncated asset " + mp4Cenc.position() + "/" + this.total);
                    }
                    try {
                        inputStream.close();
                    } catch (IOException e) {
                    }
                    httpURLConnection.disconnect();
                    checkIdentity();
                    if (!this.readyFired) {
                        fireReady();
                        return;
                    }
                    return;
                }
            } catch (Throwable th) {
                try {
                    inputStream.close();
                } catch (IOException e2) {
                }
                httpURLConnection.disconnect();
                throw th;
            }
        }
    }

    public void emit(byte[] bArr, int i, int i2) throws IOException {
        checkCancelled();
        if (this.skipOutput > 0) {
            int iMin = (int) Math.min(this.skipOutput, i2);
            this.skipOutput -= (long) iMin;
            i += iMin;
            i2 -= iMin;
        }
        while (i2 > 0) {
            int length = this.outBuffer.length - this.outFill;
            if (length == 0) {
                flush();
                length = this.outBuffer.length;
            }
            int iMin2 = Math.min(length, i2);
            System.arraycopy(bArr, i, this.outBuffer, this.outFill, iMin2);
            this.outFill += iMin2;
            i += iMin2;
            i2 -= iMin2;
        }
    }

    public void flush() throws IOException {
        NativePrefetch.checkpoint(this);
        if (this.outFill == 0) {
            return;
        }
        synchronized (this.gate) {
            this.output.write(this.outBuffer, RESOLVING, this.outFill);
            this.written += (long) this.outFill;
            this.outFill = RESOLVING;
            this.gate.notifyAll();
        }
    }

    private void resetOutput() {
        synchronized (this.gate) {
            this.identityChecked = false;
            this.written = 0L;
            this.total = -1L;
            this.outFill = RESOLVING;
            this.skipOutput = 0L;
            try {
                if (this.output != null) {
                    this.output.setLength(0L);
                    this.output.seek(0L);
                }
            } catch (IOException e) {
            }
        }
    }

    public void fireReady() {
        this.readyFired = true;
        this.state = READY;
        Log.i(TAG, "track " + this.trackId + " ready after " + this.written + " of " + this.total + " bytes");
        NbStream.onReady(this);
    }

    private void finish() {
        NativePrefetch.flush(this);
        synchronized (this.gate) {
            try {
                if (this.output != null) {
                    RandomAccessFile randomAccessFile = this.output;
                    this.output.close();
                }
            } catch (IOException e) {
            }
            this.output = null;
            File file = new File(this.directory, this.songId + "-" + this.trackId + ".m4a");
            if (file.exists()) {
                file.delete();
            }
            if (this.file.renameTo(file)) {
                this.file = file;
            }
            this.state = DONE;
            this.gate.notifyAll();
        }
        try {
            RandomAccessFile randomAccessFile2 = new RandomAccessFile(this.file, "r");
            byte[] bArr = new byte[48];
            int i = randomAccessFile2.read(bArr);
            randomAccessFile2.close();
            StringBuilder sb = new StringBuilder();
            for (int i2 = RESOLVING; i2 < i; i2 += READY) {
                sb.append(String.format("%02x", Integer.valueOf(bArr[i2] & 255)));
            }
            Log.i(TAG, "track " + this.trackId + " head " + String.valueOf(sb) + " size " + this.file.length());
        } catch (IOException e2) {
        }
        Log.i(TAG, "track " + this.trackId + " complete " + this.written + " bytes");
        NbStream.onDone(this);
    }

    private void fail(Throwable th) {
        String message = th.getMessage();
        if (message == null) {
            message = th.getClass().getSimpleName();
        }
        this.error = message;
        boolean z = this.readyFired;
        synchronized (this.gate) {
            this.state = 3;
            try {
                if (this.output != null) {
                    this.output.close();
                }
            } catch (IOException e) {
            }
            this.output = null;
            this.gate.notifyAll();
        }
        Log.w(TAG, "track " + this.trackId + " failed (" + (z ? "after" : "before") + " ready): " + this.error);
        NbStream.onFailed(this, z);
    }

    void discard() {
        synchronized (this.gate) {
            try {
                if (this.output != null) {
                    this.output.close();
                }
            } catch (IOException e) {
            }
            this.output = null;
            this.file.delete();
        }
    }

    private static String hostOf(String str) {
        try {
            return new URL(str).getHost();
        } catch (Exception e) {
            return "?";
        }
    }
}
