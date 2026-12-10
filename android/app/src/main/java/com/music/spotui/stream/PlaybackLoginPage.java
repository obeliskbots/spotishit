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
import android.net.Uri;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * Spotify sign-in page address and the onboarding overlay applied to it.
 *
 * <p>The overlay explains that the second account is used for playback while the primary
 * account keeps the library. Its stylesheet and script ship in
 * {@code assets/spotify_bridge/}.
 */
final class PlaybackLoginPage {
    static final String URL = "https://accounts.spotify.com/en/login?continue=https%3A%2F%2Fopen.spotify.com%2F";
    private static String script;
    private PlaybackLoginPage() { }
    static boolean account(String url) {
        if (url == null) { return false; }
        Uri value = Uri.parse(url); return "https".equals(value.getScheme()) && "accounts.spotify.com".equals(value.getHost());
    }
    static void apply(Context context, WebView view, String url) {
        if (!account(url) || !account(view.getUrl())) { return; }
        try {
            if (script == null) { script = script(read(context, "login-onboarding.css"), read(context, "login-onboarding.js")); }
            view.evaluateJavascript(script, null);
        } catch (Throwable ignored) { }
    }
    static String script(String css, String primary) {
        return "(() => {\"use strict\";if(location.protocol!==\"https:\"||location.hostname!==\"accounts.spotify.com\")return;"
                + "const paint=()=>{let style=document.getElementById(\"spotishit-playback-login-style\");if(!style){style=document.createElement(\"style\");style.id=\"spotishit-playback-login-style\";(document.head||document.documentElement).appendChild(style);}style.textContent="
                + JSONObject.quote(css) + ";};paint();" + primary
                + "const label=()=>{const card=document.getElementById(\"spotishit-onboarding\");if(!card)return;"
                + "card.setAttribute(\"aria-label\",\"Spotishit playback account sign-in\");"
                + "const heading=card.querySelector(\"h1\");if(heading)heading.textContent=\"Connect your playback account\";"
                + "const copy=card.querySelector(\".spotishit-onboarding__copy > p:last-child\");if(copy)copy.textContent=\"Sign in below for playback and downloads. Your primary account keeps your library and playlists. Your password stays on Spotify’s sign-in page.\";};"
                + "if(document.readyState===\"loading\"){document.addEventListener(\"DOMContentLoaded\",()=>{paint();label();},{once:true});}else{label();}})();";
    }
    private static String read(Context context, String file) throws Exception {
        try (InputStream stream = context.getAssets().open("spotify_bridge/" + file); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = stream.read(buffer)) != -1) {
                if (bytes.size() + count > 65536) { throw new IllegalStateException("Login theme too large"); }
                bytes.write(buffer, 0, count);
            }
            return bytes.toString(StandardCharsets.UTF_8.name());
        }
    }
}
