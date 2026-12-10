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

import android.net.Uri;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import kotlin.jvm.functions.Function0;

/** Framework component for player context link. */
public final class PlayerContextLink {
    static final String TAG = "SpotishitContext";
    private static Method clickable;

    private PlayerContextLink() { }

    static String[] parse(String context) {
        if (context == null) return null;
        String value = context.trim();
        if (value.contains(":collection")) return new String[] {"liked", ""};
        String[] parts = value.split(":");
        if (parts.length == 3 && "spotify".equals(parts[0]) && parts[2].matches("[A-Za-z0-9]{22}")) {
            switch (parts[1]) {
                case "playlist": case "album": case "artist": return new String[] {parts[1], parts[2]};
                case "track": return new String[] {"search", ""};
                default: return null;
            }
        }
        return null;
    }

    public static Object clickable(Object modifier, Object nav, Object back) {
        if (modifier == null || nav == null) return modifier;
        try {
            if (clickable == null) {
                for (Method method : Class.forName("androidx.compose.foundation.ClickableKt").getMethods()) {
                    if (method.getName().equals("clickable-XHw0xAI$default") && method.getParameterTypes().length == 7) { clickable = method; break; }
                }
                if (clickable == null) return modifier;
            }
            Function0<Object> click = new Function0<Object>() {
                @Override public Object invoke() {
                    open(nav, back);
                    return kotlin.Unit.INSTANCE;
                }
            };
            return clickable.invoke(null, modifier, true, null, null, click, 6, null);
        } catch (Throwable error) {
            return modifier;
        }
    }

    private static final java.util.LinkedHashMap<String, String> NAMES = new java.util.LinkedHashMap<>();
    private static Object nameState;
    private static volatile String requested;

    static String label(String[] target, String album, String cached) {
        if (target == null || "search".equals(target[0])) return album;
        if ("liked".equals(target[0])) return "Liked Songs";
        return cached == null || cached.isEmpty() ? album : cached;
    }

    public static String title(Object fallback) {
        String album = fallback == null ? "" : String.valueOf(fallback);
        try {
            String[] target = parse(context());
            if (target == null || "search".equals(target[0]) || "liked".equals(target[0])) return label(target, album, null);
            String key = target[0] + ":" + target[1];
            if (nameState == null) {
                nameState = PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "mutableStateOf", "",
                        PlaybackReflect.stat("androidx.compose.runtime.SnapshotStateKt", "structuralEqualityPolicy"));
            }
            PlaybackReflect.value(nameState);
            String cached;
            synchronized (NAMES) { cached = NAMES.get(key); }
            if (cached == null && !key.equals(requested)) fetch(key, target[0], target[1]);
            return label(target, album, cached);
        } catch (Throwable error) {
            return album;
        }
    }

    private static void fetch(String key, String kind, String id) {
        requested = key;
        FrameworkTasks.WORK.execute(() -> {
            String name = "";
            try {
                Object spotify = PlaybackReflect.owner("com.metrolist.spotify.Spotify");
                Object item = PlaybackArtistsData.suspend(spotify, kind + "-gIAlu-s", id);
                name = item == null ? "" : PlaybackArtistsData.string(item, "getName");
            } catch (Throwable error) {
                Log.w(TAG, "playing-from name lookup failed " + kind + " " + error.getClass().getSimpleName());
            }
            String resolved = name;
            synchronized (NAMES) {
                NAMES.put(key, resolved);
                while (NAMES.size() > 64) NAMES.remove(NAMES.keySet().iterator().next());
            }
            FrameworkTasks.MAIN.post(() -> {
                try { PlaybackReflect.call(nameState, "setValue", key + "=" + resolved); } catch (Throwable ignored) { }
            });
        });
    }

    static String uri(String kind, String id) {
        if (kind == null || kind.isEmpty() || "null".equals(kind)) return null;
        if (kind.equals("collection")) return "spotify:collection:" + (id == null || "null".equals(id) ? "tracks" : id);
        return "spotify:" + kind + ":" + (id == null ? "" : id);
    }

    static String context() {
        try {
            Object state = PlaybackReflect.field(Class.forName("com.music.spotui.di.SongPlayer"), "boundState");
            Object value = state == null ? null : PlaybackReflect.value(PlaybackReflect.call(state, "getSpotifyPlaybackContext"));
            if (value == null) return null;
            if (value instanceof String) return (String) value;
            return uri(String.valueOf(PlaybackReflect.call(value, "getKind")), String.valueOf(PlaybackReflect.call(value, "getId")));
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void open(Object nav, Object back) {
        String context = context();
        String[] target = parse(context);
        Log.i(TAG, "playing-from tap context=" + context + " target=" + (target == null ? "none" : target[0]));
        if (target == null) return;
        try {
            String route;
            switch (target[0]) {
                case "playlist": route = route("playlistRoute", target[1], "Playlist"); break;
                case "artist": route = route("artistRoute", "Artist", target[1]); break;
                case "liked": route = "liked"; break;
                case "search": route = "search"; break;
                case "album": album(nav, back, target[1]); return;
                default: return;
            }
            close(back);
            navigate(nav, route);
        } catch (Throwable error) {
            Log.w(TAG, "playing-from navigation failed " + error.getClass().getSimpleName());
        }
    }

    private static void album(Object nav, Object back, String id) {
        FrameworkTasks.WORK.execute(() -> {
            try {
                Object spotify = PlaybackReflect.owner("com.metrolist.spotify.Spotify");
                Object item = PlaybackArtistsData.suspend(spotify, "album-gIAlu-s", id);
                String name = item == null ? "" : PlaybackArtistsData.string(item, "getName");
                if (name.isEmpty()) throw new IllegalStateException("album");
                Object all = PlaybackReflect.call(item, "getArtists");
                List<String> names = new ArrayList<>();
                if (all instanceof List) for (Object artist : (List<?>) all) {
                    String artistName = PlaybackArtistsData.string(artist, "getName");
                    if (!artistName.isEmpty()) names.add(artistName);
                }
                String route = route("albumRoute", Uri.encode(name), String.join(", ", names));
                FrameworkTasks.MAIN.post(() -> {
                    try { close(back); navigate(nav, route); }
                    catch (Throwable error) { Log.w(TAG, "playing-from album navigation failed " + error.getClass().getSimpleName()); }
                });
            } catch (Throwable error) {
                Log.w(TAG, "playing-from album lookup failed " + error.getClass().getSimpleName());
            }
        });
    }

    private static void close(Object back) {
        try { if (back != null) PlaybackReflect.call(back, "invoke"); } catch (Throwable ignored) { }
    }

    private static String route(String method, String first, String second) throws Exception {
        return String.valueOf(PlaybackReflect.stat("com.music.spotui.ui.navigation.RoutesKt", method, first, second));
    }

    private static void navigate(Object nav, String route) throws Exception {
        for (Method method : Class.forName("androidx.navigation.NavController").getDeclaredMethods()) {
            if (method.getName().equals("navigate$default") && method.getParameterCount() == 6 && method.getParameterTypes()[1] == String.class) {
                method.invoke(null, nav, route, null, null, 6, null);
                return;
            }
        }
        throw new NoSuchMethodException("navigate");
    }
}
