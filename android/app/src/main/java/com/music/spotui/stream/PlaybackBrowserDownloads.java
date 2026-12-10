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
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Map;
import org.json.JSONObject;

public final class PlaybackBrowserDownloads {
    private PlaybackBrowserDownloads() {
    }

    private static Map<?, ?> pending() throws Exception {
        Field declaredField = Class.forName("com.music.spotui.stream.DrmareBrowser").getDeclaredField("PENDING");
        declaredField.setAccessible(true);
        return (Map) declaredField.get(null);
    }

    private static String track(Object obj) throws Exception {
        if (obj == null) {
            return "";
        }
        Field declaredField = obj.getClass().getDeclaredField("trackId");
        declaredField.setAccessible(true);
        Object obj2 = declaredField.get(obj);
        return obj2 instanceof String ? (String) obj2 : "";
    }

    public static boolean direct(String str) {
        if (PlaybackAccounts.configured() && str != null && str.matches("[A-Za-z0-9]{22}")) {
            try {
                Iterator<?> it = pending().values().iterator();
                while (it.hasNext()) {
                    if (str.equals(track(it.next()))) {
                        return true;
                    }
                }
            } catch (Throwable unused) {
            }
        }
        return false;
    }

    public static void decorate(JSONObject jSONObject) {
        if (PlaybackAccounts.configured() && "drmare-browser-request".equals(jSONObject.optString("type"))) {
            try {
                String strOptString = jSONObject.optString("trackId");
                Object obj = pending().get(jSONObject.optString("requestId"));
                if (strOptString.matches("[A-Za-z0-9]{22}") && strOptString.equals(track(obj))) {
                    jSONObject.put("directTrack", true);
                    jSONObject.put("contextKind", "");
                    jSONObject.put("contextId", "");
                    Context context = PlaybackAccounts.context();
                    if (context != null) {
                        ProtectedDiagnostics.record(context, "Firefox download requests exact secondary-account track=" + strOptString + "; primary library context cleared");
                    }
                }
            } catch (Throwable unused) {
            }
        }
    }

    public static void report(JSONObject jSONObject) {
        if ("bridge-ready".equals(jSONObject.optString("type"))) {
            PlaybackSyncCapture.pushConfiguration();
        }
        if ("playback-report-capture".equals(jSONObject.optString("type"))) {
            PlaybackSyncCapture.browser(jSONObject);
            return;
        }
        String strOptString = jSONObject.optString("type");
        if (strOptString.equals("drmare-browser-progress") || strOptString.equals("drmare-browser-response")) {
            try {
                String strTrack = track(pending().get(jSONObject.optString("requestId")));
                Context context = PlaybackAccounts.context();
                if (context != null && strTrack.matches("[A-Za-z0-9]{22}")) {
                    String strOptString2 = "";
                    if (!strOptString.equals("drmare-browser-progress")) {
                        String strOptString3 = jSONObject.optString("error");
                        if (!Arrays.asList("invalid-request", "invalid-page-request", "page-request-nonce-mismatch", "browser-page-script-blocked", "browser-page-function-unavailable", "browser-page-call-failed", "browser-empty-response", "browser-request-failed", "browser-direct-route-pending", "browser-player-api-unavailable", "browser-player-state-unavailable", "browser-exact-track-changed", "browser-duration-unavailable", "browser-page-player-not-ready").contains(strOptString3)) {
                            strOptString3 = "preparation-failed";
                        }
                        boolean zOptBoolean = jSONObject.optBoolean("ok");
                        if (!jSONObject.optBoolean("ok")) {
                            strOptString2 = " stage=" + strOptString3;
                        }
                        ProtectedDiagnostics.record(context, "Firefox download track=" + strTrack + " prepared=" + zOptBoolean + strOptString2);
                        return;
                    }
                    String strOptString4 = jSONObject.optString("phase");
                    if (strOptString4.matches("content-v[0-9]+\\.[0-9]+\\.[0-9]+") || Arrays.asList("secondary-direct-track-route", "page-inspected", "page-direct-call").contains(strOptString4)) {
                        JSONObject jSONObjectOptJSONObject = jSONObject.optJSONObject("diagnostics");
                        if (jSONObjectOptJSONObject != null) {
                            strOptString2 = jSONObjectOptJSONObject.optString("uri");
                        }
                        ProtectedDiagnostics.record(context, "Firefox download track=" + strTrack + " phase=" + strOptString4 + " observedTrack=" + (strOptString2.matches("spotify:track:[A-Za-z0-9]{22}") ? strOptString2.substring(14) : "unconfirmed"));
                    }
                }
            } catch (Throwable unused) {
            }
        }
    }
}
