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
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

public final class DrmareBrowser {
    private static final Map<String, Pending> PENDING = new ConcurrentHashMap();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<String> FINAL = new HashSet(Arrays.asList("Cancelled", "invalid-request", "invalid-page-request", "page-request-nonce-mismatch", "browser-exact-track-changed", "browser-duration-unavailable", "browser-page-player-not-ready"));

    private static final class Pending {
        volatile long ownerToken = -1;
        JSONObject result;
        final String trackId;

        Pending(String str) {
            this.trackId = str;
        }
    }

    private DrmareBrowser() {
    }

    public static void accept(JSONObject jSONObject) {
        Pending pending;
        PlaybackBrowserDownloads.report(jSONObject);
        if ("drmare-browser-progress".equals(jSONObject.optString("type"))) {
            if (PENDING.containsKey(jSONObject.optString("requestId"))) {
                Log.i("NbStream", "DRmare browser phase=" + jSONObject.optString("phase"));
                if (jSONObject.optJSONObject("diagnostics") != null) {
                    Log.i("NbStream", "DRmare browser inspection " + jSONObject.optJSONObject("diagnostics").toString());
                    return;
                }
                return;
            }
            return;
        }
        if ("drmare-browser-response".equals(jSONObject.optString("type")) && (pending = PENDING.get(jSONObject.optString("requestId"))) != null && pending.trackId.equals(jSONObject.optString("trackId"))) {
            synchronized (pending) {
                pending.result = jSONObject;
                pending.notifyAll();
            }
        }
    }

    static JSONObject prepare(final Context context, Object obj, final String str, final long j) throws Exception {
        String str2;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IOException("browser preparation requires a worker");
        }
        if (!DrmareDownload.epochCurrent(j)) {
            throw new IOException("Cancelled");
        }
        final String strValueOf = String.valueOf(NbStream.call(obj, "getUrl"));
        final String string = UUID.randomUUID().toString();
        final Pending pending = new Pending(str);
        PENDING.put(string, pending);
        try {
            final Runnable runnable = new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!DrmareDownload.epochCurrent(j)) {
                            throw new IOException("Cancelled");
                        }
                        Object obj2 = Class.forName("com.music.spotui.di.SpotifyWebPlayer").getField("bridgePort").get(null);
                        if (obj2 == null) {
                            throw new IOException("Firefox bridge unavailable");
                        }
                        JSONObject jSONObjectPut = new JSONObject().put("type", "drmare-browser-request").put("trackId", str).put("requestId", string);
                        PlaybackBrowserDownloads.decorate(jSONObjectPut);
                        obj2.getClass().getMethod("postMessage", JSONObject.class).invoke(obj2, jSONObjectPut);
                    } catch (Exception e) {
                        DrmareBrowser.failed(pending, e);
                    }
                }
            };
            str2 = string;
            try {
                Runnable runnable2 = new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (!DrmareDownload.epochCurrent(j)) {
                                throw new IOException("Cancelled");
                            }
                            pending.ownerToken = NbStream.requireBrowser(context, strValueOf, str);
                            Field declaredField = Class.forName("com.music.spotui.di.SpotifyWebPlayer").getDeclaredField("geckoSession");
                            declaredField.setAccessible(true);
                            Object obj2 = declaredField.get(null);
                            if (obj2 != null) {
                                obj2.getClass().getMethod("setActive", Boolean.TYPE).invoke(obj2, Boolean.TRUE);
                            }
                            DrmareBrowser.MAIN.postDelayed(runnable, 2500L);
                        } catch (Exception e) {
                            DrmareBrowser.failed(pending, e);
                        }
                    }
                };
                MAIN.post(runnable2);
                long jCurrentTimeMillis = System.currentTimeMillis();
                long j2 = 30000 + jCurrentTimeMillis;
                long j3 = jCurrentTimeMillis + 60000;
                synchronized (pending) {
                    int attempt = 1;
                    while (true) {
                        JSONObject result = pending.result;
                        long now = System.currentTimeMillis();
                        if (result != null && result.optBoolean("ok")) {
                            break;
                        }
                        if (result != null && (now >= j2 || FINAL.contains(result.optString("error")))) {
                            break;
                        }
                        if (now >= j3) {
                            break;
                        }
                        if (!DrmareDownload.epochCurrent(j)) {
                            throw new IOException("Cancelled");
                        }
                        if (pending.ownerToken >= 0
                                && !NbStream.browserRequestCurrent(strValueOf, pending.ownerToken)) {
                            throw new IOException("Firefox preparation superseded by a new selection");
                        }
                        if (result != null) {
                            attempt++;
                            Log.i("NbStream", "DRmare Firefox page not ready for " + str
                                    + " (" + result.optString("error") + "); asking again, attempt " + attempt);
                            pending.result = null;
                            if (pending.ownerToken >= 0) {
                                MAIN.postDelayed(runnable, 1500L);
                            } else {
                                MAIN.postDelayed(runnable2, 1500L);
                            }
                        }
                        pending.wait(250L);
                    }
                }
                JSONObject prepared = pending.result;
                if (prepared != null && prepared.optBoolean("ok")) {
                    if (!str.equals(prepared.optString("trackId"))
                            || !("spotify:track:" + str).equals(prepared.optString("uri"))
                            || !prepared.optString("fileId").matches("(?i)[0-9a-f]{40}")) {
                        throw new IOException("Firefox exact asset identity mismatch");
                    }
                    Log.i("NbStream", "DRmare Firefox prepared track=" + str
                            + " asset=" + prepared.optString("fileId")
                            + " duration=" + prepared.optLong("durationMs"));
                    return prepared;
                }
                if (prepared != null && prepared.optJSONObject("diagnostics") != null) {
                    Log.w("NbStream", "DRmare Firefox preparation diagnostics "
                            + prepared.optJSONObject("diagnostics").toString());
                }
                throw new IOException(prepared == null
                        ? "Firefox preparation timeout"
                        : prepared.optString("error", "Firefox preparation failed"));
            } finally {
                PENDING.remove(string);
            }
        } catch (Exception error) {
            throw error;
        }
    }
    public static void failed(Pending pending, Exception exc) {
        synchronized (pending) {
            try {
                pending.result = new JSONObject().put("ok", false).put("error", String.valueOf(exc.getMessage()));
            } catch (Exception e) {
            }
            pending.notifyAll();
        }
    }
}
