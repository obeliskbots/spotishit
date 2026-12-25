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
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.music.spotui.lyrics.SpicyData;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public final class DirectSave {
    private static final String TAG = "SpotishitDirect";

    private static final String APP_VERSION = "1.2.59.502.gc8679f9c";
    static final String LICENSE = "https://spclient.wg.spotify.com/widevine-license/v1/audio/license";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean RUNNING = new AtomicBoolean();

    static /* synthetic */ void lambda$decrypt$2(String str) {
    }

    private DirectSave() {
    }

    public static boolean start(Context context, final Object obj, final Object obj2) {
        if (context != null && obj != null && obj2 != null) {
            AtomicBoolean atomicBoolean = RUNNING;
            if (!atomicBoolean.compareAndSet(false, true)) {
                toast(context, "A download is already running");
                return true;
            }
            final Context applicationContext = context.getApplicationContext();
            try {
                Field declaredField = Class.forName("com.music.spotui.recording.nb.NbDownload").getDeclaredField("cancelEpoch");
                declaredField.setAccessible(true);
                final long j = declaredField.getLong(null);
                try {
                    if (!status(obj, true, null)) {
                        atomicBoolean.set(false);
                        return false;
                    }
                    Thread thread = new Thread(new Runnable() {
                        @Override
                        public final void run() {
                            DirectSave.run(applicationContext, obj, obj2, j);
                        }
                    }, "Spotishit-direct-save");
                    thread.setDaemon(true);
                    thread.start();
                    return true;
                } catch (Throwable unused) {
                    RUNNING.set(false);
                    return false;
                }
            } catch (Throwable th) {
                RUNNING.set(false);
                Log.w("SpotishitDirect", "download epoch unavailable " + th.getClass().getSimpleName());
            }
        }
        return false;
    }

    static File decrypt(Context context, Object obj, String str, long j, long j2, File file, long j3) throws Exception {
        if (!str.matches("[A-Za-z0-9]{22}")) {
            throw new IOException("This track has no Spotify identity");
        }
        if (j <= 0) {
            throw new IOException("Track duration is unavailable");
        }
        String strBearer = NbStream.bearer();
        if (strBearer.isEmpty()) {
            throw new IOException("Spotify session unavailable; open Spotishit again");
        }
        if (!epochCurrent(j2)) {
            throw new IOException("Cancelled");
        }
        if (!file.isDirectory() && !file.mkdirs()) {
            throw new IOException("Temporary storage unavailable");
        }
        ProtectedPreparation.Entry entryRequest = ProtectedPreparation.request(context, str, j, strBearer, new Consumer() {
            @Override
            public final void accept(Object obj2) {
                Log.i("SpotishitDirect", (String) obj2);
            }
        }, new Consumer() {
            @Override
            public final void accept(Object obj2) {
                DirectSave.lambda$decrypt$2((String) obj2);
            }
        }, false);
        ProtectedWebAuth.State stateAuth = auth(context, strBearer, j2);
        trace(context, "browser authentication ready; elapsedMs=" + elapsed(j3));
        ProtectedPreparation.Result result = entryRequest.result.get(90L, TimeUnit.SECONDS);
        if (!strBearer.equals(NbStream.bearer())) {
            throw new IOException("Spotify account changed");
        }
        if (!epochCurrent(j2)) {
            throw new IOException("Cancelled");
        }
        trace(context, "encrypted asset resolved; elapsedMs=" + elapsed(j3));
        File file2 = new File(file, str + "-" + result.assetId + ".mp4");
        File file3 = new File(file, str + "-" + System.nanoTime() + ".wav");
        try {
            trace(context, "encrypted audio downloaded bytes=" + fetch(result.cdn, file2, j2) + "; elapsedMs=" + elapsed(j3));
            DirectCdm.decryptToWav(file2.getAbsolutePath(), null, stateAuth.bearer, stateAuth.clientToken, APP_VERSION, LICENSE, file3.getAbsolutePath());
            trace(context, "decrypted audio ready bytes=" + file3.length() + "; elapsedMs=" + elapsed(j3));
            if (!epochCurrent(j2)) {
                throw new IOException("Cancelled");
            }
            file2.delete();
            return file3;
        } catch (Throwable th) {
            try {
                discard(file3);
                throw th;
            } catch (Throwable th2) {
                file2.delete();
                throw th2;
            }
        }
    }

    static void discard(File file) {
        if (file == null) {
            return;
        }
        new File(file.getAbsolutePath() + ".log").delete();
        file.delete();
    }

    /**
     * Downloads, decrypts and stores one track in the music folder, then reports the result to the
     * queue row and the completion callback.
     *
     * @param context  calling context
     * @param track    the queue row
     * @param callback object that receives the completion callback
     * @param epoch    download generation; work stops once it is no longer current
     */
    private static void run(Context context, Object track, Object callback, long epoch) {
        File workspace = new File(context.getCacheDir(), "direct-save");
        long started = System.nanoTime();
        File wav = null;
        boolean saved = false;
        String failure = null;
        try {
            String trackId = DownloadReuse.text(track, "getSpotifyTrackId");
            long durationMs = ((Number) DownloadReuse.call(track, "getDurationMs")).longValue();
            try {
                SpicyData.prefetch(context, track);
            } catch (Throwable ignored) {
                // Cover prefetch is optional.
            }
            if (!PlaybackDownloadAuth.awaitSession(context, epoch)) {
                throw new IOException(epochCurrent(epoch) ? "Spotify session unavailable; open Spotishit again" : "Cancelled");
            }
            wav = decrypt(context, track, trackId, durationMs, epoch, workspace, started);
            File target = new File(workspace, trackId + "-" + System.nanoTime() + ".m4a");
            File encoded = encode(wav, target, durationMs);
            String detail = encoded == null ? "wav" : "m4a bytes=" + encoded.length();
            trace(context, "encoded audio=" + detail + "; elapsedMs=" + elapsed(started));
            File source = encoded != null ? encoded : wav;
            if (!epochCurrent(epoch)) {
                throw new IOException("Cancelled");
            }
            File folder = new File(context.getFilesDir(), "downloads");
            if (!folder.isDirectory() && !folder.mkdirs()) {
                throw new IOException("Cannot create downloads folder");
            }
            File committed = MusicFolder.commit(context, track, source,
                    new File(folder, trackId + (encoded == null ? ".flac" : ".m4a")));
            if (committed == null || !committed.isFile() || committed.length() == 0) {
                throw new IOException("Music folder save failed");
            }
            saved = true;
            Log.i(TAG, "direct save complete bytes=" + committed.length()
                    + " elapsedMs=" + elapsed(started));
        } catch (Throwable error) {
            failure = describe(error);
            trace(context, "direct save failed: " + failure);
            Log.w(TAG, "direct save failed: " + failure);
        }
        discard(wav);
        deleteEmpty(workspace);
        try {
            status(track, false, saved ? null : failure);
        } catch (Throwable error) {
            Log.w(TAG, "download status unavailable " + error.getClass().getSimpleName());
        }
        try {
            NbStream.legacy("complete", new Class[]{Object.class, Boolean.TYPE},
                    new Object[]{callback, Boolean.valueOf(saved)});
        } catch (Throwable error) {
            Log.w(TAG, "download callback unavailable " + error.getClass().getSimpleName());
        }
        RUNNING.set(false);
        if (saved) {
            toast(context, "Saved to Music");
        } else {
            toast(context, failure == null
                    ? "Spotify download failed"
                    : "Spotify download failed: " + failure);
        }
    }

    private static ProtectedWebAuth.State auth(Context context, final String str, final long j) throws Exception {
        ProtectedWebAuth.State stateCurrent = ProtectedWebAuth.current(str);
        if (stateCurrent != null) {
            return stateCurrent;
        }
        final CountDownLatch countDownLatch = new CountDownLatch(1);
        final AtomicBoolean atomicBoolean = new AtomicBoolean();
        ProtectedAuthBootstrap.ensure(context, str, new BooleanSupplier() {
            @Override
            public final boolean getAsBoolean() {
                return DirectSave.lambda$auth$3(j, str);
            }
        }, new Consumer() {
            @Override
            public final void accept(Object obj) {
                DirectSave.lambda$auth$4(atomicBoolean, countDownLatch, (Boolean) obj);
            }
        }, new Consumer() {
            @Override
            public final void accept(Object obj) {
                Log.i("SpotishitDirect", "authentication: " + ((String) obj));
            }
        });
        if (!countDownLatch.await(45L, TimeUnit.SECONDS)) {
            throw new IOException("Spotify browser authentication timed out");
        }
        if (!atomicBoolean.get()) {
            throw new IOException("Spotify browser authentication unavailable");
        }
        ProtectedWebAuth.State stateCurrent2 = ProtectedWebAuth.current(str);
        if (stateCurrent2 != null) {
            return stateCurrent2;
        }
        throw new IOException("Spotify browser authentication unavailable");
    }

    static /* synthetic */ boolean lambda$auth$3(long j, String str) {
        return epochCurrent(j) && str.equals(NbStream.bearer());
    }

    static /* synthetic */ void lambda$auth$4(AtomicBoolean atomicBoolean, CountDownLatch countDownLatch, Boolean bool) {
        atomicBoolean.set(Boolean.TRUE.equals(bool));
        countDownLatch.countDown();
    }

    static long fetch(String str, File file, long j) throws Exception {
        HttpURLConnection httpURLConnection = (HttpURLConnection) new URL(str).openConnection();
        try {
            httpURLConnection.setRequestMethod("GET");
            httpURLConnection.setConnectTimeout(20000);
            httpURLConnection.setReadTimeout(30000);
            httpURLConnection.setInstanceFollowRedirects(true);
            httpURLConnection.setRequestProperty("user-agent", "Spotishit/1.8.410 AndroidXMedia3/1.10.1");
            int responseCode = httpURLConnection.getResponseCode();
            if (responseCode < 200 || responseCode >= 300) {
                throw new IOException("encrypted audio HTTP " + responseCode);
            }
            InputStream inputStream = httpURLConnection.getInputStream();
            try {
                FileOutputStream fileOutputStream = new FileOutputStream(file);
                try {
                    byte[] bArr = new byte[65536];
                    long j2 = 0;
                    long j3 = 0;
                    for (int i = inputStream.read(bArr); i > 0; i = inputStream.read(bArr)) {
                        if (!epochCurrent(j)) {
                            throw new IOException("Cancelled");
                        }
                        fileOutputStream.write(bArr, 0, i);
                        j2 += (long) i;
                        if (j2 - j3 >= 4194304) {
                            Log.i("SpotishitDirect", "encrypted audio progress bytes=" + j2);
                            j3 = j2;
                        }
                    }
                    fileOutputStream.getFD().sync();
                    fileOutputStream.close();
                    if (inputStream != null) {
                        inputStream.close();
                    }
                    if (j2 <= 0 || file.length() != j2) {
                        throw new IOException("encrypted audio was empty");
                    }
                    httpURLConnection.disconnect();
                    return j2;
                } catch (Throwable th) {
                    try {
                        fileOutputStream.close();
                        throw th;
                    } catch (Throwable th2) {
                        th.addSuppressed(th2);
                        throw th;
                    }
                }
            } catch (Throwable th3) {
                if (inputStream == null) {
                    throw th3;
                }
                try {
                    inputStream.close();
                    throw th3;
                } catch (Throwable th4) {
                    th3.addSuppressed(th4);
                    throw th3;
                }
            }
        } catch (Throwable th5) {
            httpURLConnection.disconnect();
            throw th5;
        }
    }

    private static File encode(File file, File file2, long j) {
        try {
            if (Boolean.TRUE.equals(NbStream.legacy("runFfmpeg", new Class[]{String.class}, new Object[]{"-y -v error -i \"" + file.getAbsolutePath() + "\" -map 0:a:0 -c:a aac -b:a 256k -movflags +faststart \"" + file2.getAbsolutePath() + "\""})) && file2.isFile() && file2.length() != 0) {
                long jDuration = duration(file2);
                if (jDuration > 0 && Math.abs(jDuration - j) <= 1500) {
                    return file2;
                }
                file2.delete();
                return null;
            }
            file2.delete();
            return null;
        } catch (Throwable th) {
            file2.delete();
            Log.w("SpotishitDirect", "m4a encode unavailable " + th.getClass().getSimpleName());
            return null;
        }
    }

    private static long duration(File file) {
        MediaMetadataRetriever mediaMetadataRetriever = new MediaMetadataRetriever();
        long j = 0;
        try {
            try {
                mediaMetadataRetriever.setDataSource(file.getAbsolutePath());
                String strExtractMetadata = mediaMetadataRetriever.extractMetadata(9);
                if (strExtractMetadata != null) {
                    j = Long.parseLong(strExtractMetadata);
                }
                try {
                    mediaMetadataRetriever.release();
                } catch (Throwable unused) {
                }
                return j;
            } catch (Throwable unused2) {
                return 0L;
            }
        } catch (Throwable unused3) {
            try {
                mediaMetadataRetriever.release();
            } catch (Throwable ignored) {
                // The retriever was never opened.
            }
            return 0L;
        }
    }

    static boolean epochCurrent(long j) {
        try {
            return Boolean.TRUE.equals(NbStream.legacy("isDownloadEpochCurrent", new Class[]{Long.TYPE}, new Object[]{Long.valueOf(j)}));
        } catch (Throwable unused) {
            return false;
        }
    }

    private static boolean status(Object obj, boolean z, String str) throws Exception {
        Object objLegacy = NbStream.legacy("markDownloading", new Class[]{Object.class, Boolean.TYPE, String.class}, new Object[]{obj, Boolean.valueOf(z), str});
        if (z) {
            return true;
        }
        return Boolean.TRUE.equals(objLegacy);
    }

    static void trace(Context context, String str) {
        try {
            ProtectedDiagnostics.record(context, "direct save: " + str);
        } catch (Throwable unused) {
        }
    }

    static long elapsed(long j) {
        return (System.nanoTime() - j) / 1000000;
    }

    static String describe(Throwable th) {
        if ((th instanceof ExecutionException) && th.getCause() != null) {
            th = th.getCause();
        }
        String message = th.getMessage();
        if (message == null || message.length() == 0) {
            return th.getClass().getSimpleName();
        }
        String strTrim = message.replaceAll("[\r\n]+", " ").trim();
        return strTrim.length() > 160 ? strTrim.substring(0, 160) : strTrim;
    }

    private static void deleteEmpty(File file) {
        try {
            File[] fileArrListFiles = file.listFiles();
            if (fileArrListFiles == null || fileArrListFiles.length != 0) {
                return;
            }
            file.delete();
        } catch (Throwable unused) {
        }
    }

    private static void toast(final Context context, final String str) {
        MAIN.post(new Runnable() {
            @Override
            public final void run() {
                Lang.toast(context, str, 1).show();
            }
        });
    }
}
