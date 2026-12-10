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
import android.os.SystemClock;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Framework component for playback offline search. */
public final class PlaybackOfflineSearch {
    private static final Map<String, Object> CACHE = new LinkedHashMap<String, Object>(32, .75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, Object> entry) { return size() > 32; }
    };
    private static long loaded;
    private PlaybackOfflineSearch() { }
    private static Object make(String name) throws Exception { Constructor<?> constructor = Class.forName("com.music.spotui.play.SearchApi$" + name).getDeclaredConstructor(); constructor.setAccessible(true); return constructor.newInstance(); }
    private static void put(Object target, String name, Object value) throws Exception { Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value); }
    private static String text(Object song, String name) { try { Object value = PlaybackReflect.call(song, name); return value == null ? "" : value.toString(); } catch (Throwable ignored) { return ""; } }
    public static synchronized Object cached(String query, boolean full) {
        if (!PlaybackOfflineNetwork.offline()) { CACHE.clear(); return null; }
        try {
            Context context = PlaybackAccounts.context(); if (context == null) { return null; }
            long now = SystemClock.elapsedRealtime(); if (now - loaded > 5000) { CACHE.clear(); loaded = now; }
            String key = (full ? "full:" : "suggest:") + query;
            if (CACHE.containsKey(key)) { return CACHE.get(key); }
            List<?> songs = (List<?>) PlaybackReflect.stat("com.music.spotui.data.preferences.DownloadCacheKt", "getDownloadedSongs", context);
            List<Object> found = PlaybackOfflineLibrary.search(songs, query); List<Object> hits = new ArrayList<>();
            for (Object song : found) {
                String id = text(song, "getSpotifyTrackId"); if (!id.matches("[A-Za-z0-9]{22}")) { continue; }
                Object hit = make("Hit"); put(hit, "type", 1); put(hit, "id", id); put(hit, "uri", "spotify:track:" + id);
                put(hit, "title", text(song, "getTitle")); put(hit, "artists", text(song, "getSinger")); put(hit, "album", text(song, "getAlbum")); put(hit, "image", text(song, "getCoverUri")); put(hit, "kind", "Downloaded song");
                try { put(hit, "explicit", PlaybackReflect.call(song, "getExplicit")); put(hit, "durationMs", ((Number) PlaybackReflect.call(song, "getDurationMs")).intValue()); } catch (Throwable ignored) { }
                hits.add(hit); if (hits.size() >= (full ? 400 : 30)) { break; }
            }
            Object result = make(full ? "Page" : "Result"); put(result, "query", query == null ? "" : query.toLowerCase(Locale.ROOT)); put(result, "at", now);
            if (full) { put(result, "tracks", hits); put(result, "top", new ArrayList<>(hits.subList(0, Math.min(5, hits.size())))); }
            else { put(result, "hits", hits); }
            CACHE.put(key, result); return result;
        } catch (Throwable ignored) { return null; }
    }
}
