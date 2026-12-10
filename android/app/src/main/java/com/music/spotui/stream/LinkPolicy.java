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

final class LinkPolicy {
    final String kind, id;
    private LinkPolicy(String kind, String id) { this.kind = kind; this.id = id; }
    static LinkPolicy parse(String value) {
        if (value == null || value.length() > 8192) return null;
        try {
            URI uri = new URI(value);
            if (uri.getUserInfo() != null || uri.getPort() != -1 && uri.getPort() != 443) return null;
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !"open.spotify.com".equals(host)) return null;
            String[] path = uri.getPath().split("/"); int at = 1;
            if (path.length > at && path[at].matches("intl-[a-zA-Z-]{2,12}|embed")) at++;
            if (path.length != at + 2 || !path[at].matches("track|album|artist|playlist|show") || !path[at + 1].matches("[A-Za-z0-9]{22}")) return null;
            return new LinkPolicy(path[at], path[at + 1]);
        } catch (Exception ignored) { return null; }
    }
}
