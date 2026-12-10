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
import java.io.RandomAccessFile;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONObject;

final class DrmareNative {
    private DrmareNative() {
    }

    static File download(final Context context, Object obj, String str, final File file, final long j) throws Exception {
        JSONObject jSONObjectPrepare = DrmareBrowser.prepare(context, obj, str, j);
        final long jLongValue = ((Number) NbStream.call(obj, "getDurationMs")).longValue();
        long jOptLong = jSONObjectPrepare.optLong("durationMs");
        if (jOptLong > 0 && jLongValue > 0 && !Drmare.durationMatches(jOptLong, jLongValue)) {
            YouTubeFallback.markUnavailable(str);
        }
        Drmare.requireDuration(jOptLong, jLongValue);
        if (!file.isDirectory() && !file.mkdirs()) {
            throw new IOException("cannot create backup cache directory");
        }
        final File file2 = new File(file, "browser-asset.mp4");
        final File file3 = new File(file, "browser-decoded.wav");
        final String string = jSONObjectPrepare.getString("fileId");
        try {
            String strOptString = jSONObjectPrepare.optString("cdn");
            if (strOptString.length() == 0) {
                Log.i("NbStream", "DRmare resolving browser-selected asset with native session: " + jSONObjectPrepare.optString("storageError"));
                strOptString = (String) NbStream.legacy("resolveCdn", new Class[]{String.class, String.class, String.class, String.class}, new Object[]{string, NbStream.bearer(), "", "1.2.59.502.gc8679f9c"});
            }
            if (strOptString == null || !strOptString.startsWith("https://")) {
                throw new IOException("no browser-selected asset CDN");
            }
            long jProbe = Drmare.probe(strOptString, "Mozilla/5.0 Gecko/20100101 Firefox/134.0");
            final RandomAccessFile randomAccessFile = new RandomAccessFile(file2, "rw");
            try {
                randomAccessFile.setLength(0L);
                Drmare.transfer(strOptString, "Mozilla/5.0 Gecko/20100101 Firefox/134.0", jProbe, 4194304L, 12582912L, new Drmare.Sink() {
                    @Override
                    public void length(long j2) {
                    }

                    @Override
                    public void write(byte[] bArr, int i, int i2) throws IOException {
                        if (!DrmareDownload.epochCurrent(j)) {
                            throw new IOException("Cancelled");
                        }
                        randomAccessFile.write(bArr, i, i2);
                    }
                });
                if (jProbe > 0 && randomAccessFile.length() != jProbe) {
                    throw new IOException("incomplete browser-selected asset");
                }
                randomAccessFile.getFD().sync();
                randomAccessFile.close();
                FutureTask futureTask = new FutureTask(new Callable<JSONObject>() {
                    @Override
                    public JSONObject call() throws Exception {
                        try {
                            return DrmareGecko.decode(context, file2, file3, string, jLongValue);
                        } finally {
                            if (!DrmareDownload.epochCurrent(j)) {
                                file3.delete();
                                new File(file, "cancel").delete();
                                file.delete();
                            }
                        }
                    }
                });
                Thread thread = new Thread(futureTask, "DrmareFirefoxDecode");
                thread.setDaemon(true);
                thread.start();
                while (DrmareDownload.epochCurrent(j)) {
                    try {
                        JSONObject jSONObject = (JSONObject) futureTask.get(250L, TimeUnit.MILLISECONDS);
                        Log.i("NbStream", "DRmare licensed Firefox decoded track=" + str + " asset=" + string + " duration=" + jSONObject.optLong("durationMs") + " encryptedSamples=" + jSONObject.optLong("encryptedSamples"));
                        file2.delete();
                        return file3;
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof Exception) {
                            throw ((Exception) cause);
                        }
                        throw e;
                    } catch (TimeoutException e2) {
                    }
                }
                new File(file, "cancel").createNewFile();
                throw new IOException("Cancelled");
            } catch (Exception th) {
                try {
                    randomAccessFile.close();
                    throw th;
                } catch (Exception th2) {
                    th.addSuppressed(th2);
                    throw th;
                }
            }
        } catch (Exception th3) {
            file2.delete();
            throw th3;
        }
    }
}
