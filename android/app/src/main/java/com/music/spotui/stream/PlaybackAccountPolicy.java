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

import java.util.Map;

/**
 * Validation rules for the playback-account protocol.
 *
 * <p>Bounds the size and shape of tokens, cookies and request identifiers, and defines the
 * hosts that may receive captured credentials.
 */
final class PlaybackAccountPolicy {
    private PlaybackAccountPolicy() { }
    static String token(boolean secondary, String primary, String playback) {
        return secondary ? safe(playback) : safe(primary);
    }
    static String safe(String value) {
        return value != null && value.length() <= 16384 && value.indexOf('\r') < 0 && value.indexOf('\n') < 0 ? value : "";
    }
    static boolean fresh(long observed, long now) { return observed > 0 && now >= observed && now - observed < 540000L; }
    static boolean request(String expected, String actual, long begun, long now) {
        return expected != null && !expected.isEmpty() && expected.length() <= 128 && expected.equals(actual)
                && begun > 0 && now >= begun && now - begun < 900000L;
    }
    static boolean warmAllowed(String setup, long begun, long now) { return !request(setup, setup, begun, now); }
    static boolean confirmed(boolean setup, boolean manual) { return !setup || manual; }
    static String cookie(String cookies, String name) {
        if (cookies == null) { return ""; }
        for (String part : cookies.split(";")) {
            String item = part.trim();
            if (item.startsWith(name + "=")) { return safe(item.substring(name.length() + 1)); }
        }
        return "";
    }
    static String header(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) { return safe(entry.getValue()); }
        }
        return "";
    }
    static boolean origin(String scheme, String host) {
        return "https".equals(scheme) && host != null && (host.equals("api-partner.spotify.com")
                || host.equals("spclient.wg.spotify.com") || host.endsWith("-spclient.spotify.com"));
    }
}
