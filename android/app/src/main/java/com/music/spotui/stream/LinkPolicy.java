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

import java.net.URI;
import java.net.URLDecoder;

final class LinkPolicy {
    final String kind, id;
    /** The moment an episode is to start from, in milliseconds, or 0 when the link names none. */
    final long startMs;
    private LinkPolicy(String kind, String id) { this(kind, id, 0L); }
    private LinkPolicy(String kind, String id, long startMs) { this.kind = kind; this.id = id; this.startMs = startMs; }
    static LinkPolicy parse(String value) {
        if (value == null || value.length() > 8192) return null;
        try {
            URI uri = new URI(value);
            if (uri.getUserInfo() != null || uri.getPort() != -1 && uri.getPort() != 443) return null;
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !"open.spotify.com".equals(host)) return null;
            String[] path = uri.getRawPath().split("/"); int at = 1;
            if (path.length > at && path[at].matches("intl-[a-zA-Z-]{2,12}|embed")) at++;
            if (path.length > at && path[at].equals("search")) {
                // The text may be followed by the name of a filter, such as "tracks".
                String text = path.length > at + 1 ? URLDecoder.decode(path[at + 1].replace("+", "%2B"), "UTF-8") : "";
                return new LinkPolicy("search", text.trim());
            }
            // Older playlist links name the playlist's owner first.
            if (path.length == at + 4 && path[at].equals("user") && path[at + 2].equals("playlist")) at += 2;
            if (path.length == at + 2 && path[at].equals("collection") && path[at + 1].equals("tracks")) return new LinkPolicy("liked", "");
            if (path.length != at + 2 || !path[at].matches("track|album|artist|playlist|show|episode") || !path[at + 1].matches("[A-Za-z0-9]{22}")) return null;
            return new LinkPolicy(path[at], path[at + 1], path[at].equals("episode") ? startOf(uri.getRawQuery()) : 0L);
        } catch (Exception ignored) { return null; }
    }
    /** The value of the parameter "t" in {@code query}, which is a number of seconds, in milliseconds. */
    private static long startOf(String query) {
        if (query == null) return 0L;
        for (String part : query.split("&")) if (part.matches("t=[0-9]{1,6}")) return Long.parseLong(part.substring(2)) * 1000L;
        return 0L;
    }
}
