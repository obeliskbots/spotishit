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

import android.os.SystemClock;
import android.webkit.WebResourceRequest;
import java.util.Map;

final class ProtectedWebAuth {
    private static volatile State state;

    private ProtectedWebAuth() {
    }

    static void clear() {
        state = null;
    }

    static boolean observe(WebResourceRequest webResourceRequest, String str) {
        if (str.equals(NbStream.bearer())) {
            return observe(webResourceRequest.getUrl().getScheme(), webResourceRequest.getUrl().getHost(), webResourceRequest.getRequestHeaders(), str, SystemClock.elapsedRealtime());
        }
        return false;
    }

    static boolean observe(String str, String str2, Map<String, String> map, String str3, long j) {
        if ("https".equals(str) && str2 != null && (str2.equals("api-partner.spotify.com") || str2.equals("spclient.wg.spotify.com") || str2.endsWith("-spclient.spotify.com"))) {
            String value = null;
            String value2 = null;
            for (Map.Entry<String, String> entry : map.entrySet()) {
                if (entry.getKey().equalsIgnoreCase("authorization")) {
                    value = entry.getValue();
                }
                if (entry.getKey().equalsIgnoreCase("client-token")) {
                    value2 = entry.getValue();
                }
            }
            if (valid(value) && valid(value2) && value.startsWith("Bearer ") && value.length() > 7 && str3 != null && !str3.isEmpty()) {
                State state2 = state;
                state = new State(value.substring(7), value2, str3, j);
                if (state2 == null) {
                    return true;
                }
            }
        }
        return false;
    }

    static State current(String str) {
        return current(str, SystemClock.elapsedRealtime());
    }

    static State current(String str, long j) {
        State state2 = state;
        if (state2 != null && state2.baseline.equals(str) && j >= state2.observed && j - state2.observed <= 3000000) {
            return state2;
        }
        state = null;
        return null;
    }

    static boolean refreshNeeded(String str, long j) {
        State stateCurrent = current(str, j);
        return stateCurrent == null || j - stateCurrent.observed >= 2700000;
    }

    private static boolean valid(String str) {
        return str != null && str.length() > 0 && str.length() < 16384 && str.indexOf(13) < 0 && str.indexOf(10) < 0;
    }

    static final class State {
        final String baseline;
        final String bearer;
        final String clientToken;
        final long observed;

        State(String str, String str2, String str3, long j) {
            this.bearer = str;
            this.clientToken = str2;
            this.baseline = str3;
            this.observed = j;
        }
    }
}
