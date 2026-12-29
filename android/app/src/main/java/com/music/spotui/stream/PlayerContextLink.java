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
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import androidx.compose.runtime.MutableState;
import androidx.compose.runtime.SnapshotStateKt;
import androidx.navigation.NavBackStackEntry;
import androidx.navigation.NavController;
import com.metrolist.spotify.models.SpotifyAlbum;
import com.metrolist.spotify.models.SpotifyArtist;
import com.metrolist.spotify.models.SpotifyPlaylist;
import com.music.spotui.MyApplication;
import com.music.spotui.data.api.AlbumPageCache;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.PhoneList;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.di.SpotifyPlaybackContext;
import com.music.spotui.local.LocalGroup;
import com.music.spotui.local.LocalLibraryStore;
import com.music.spotui.local.LocalSong;
import com.music.spotui.ui.navigation.Routes;
import com.music.spotui.ui.navigation.RoutesKt;
import com.music.spotui.ui.screens.QueueSheetState;
import java.util.List;
import kotlin.Unit;
import com.music.spotui.update.NetworkNotice;
import kotlin.jvm.functions.Function0;

/** Framework component for player context link. */
public final class PlayerContextLink {
    static final String TAG = "SpotishitContext";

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

    private static final java.util.LinkedHashMap<String, String> NAMES = new java.util.LinkedHashMap<>();
    /** Changes when a name arrives, so the title is drawn again. */
    private static final MutableState<String> LATEST_NAME = SnapshotStateKt.mutableStateOf("", SnapshotStateKt.structuralEqualityPolicy());
    private static volatile String requested;

    static String label(String[] target, String album, String cached) {
        if (target == null || "search".equals(target[0])) return album;
        if ("liked".equals(target[0])) return "Liked Songs";
        return cached == null || cached.isEmpty() ? album : cached;
    }

    /** What the current song plays from; see the method below. */
    public static String title(String album) {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        return title(album, state == null ? -1 : state.getSongId().getValue());
    }

    /**
     * What the song [songId] of the queue plays from: the name of the playlist, album, artist, song
     * radio or DJ, or [album] while it is not known. Songs that Autoplay added after the list are
     * recommended tracks, as in Spotify.
     */
    public static String title(String album, int songId) {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        String radio = state == null ? null : state.getRadio();
        if (radio != null && !radio.isEmpty()) return Lang.format("{} Radio", radio);
        if (com.music.spotui.dj.DjHook.playing()) return "DJ";
        if (state != null && state.isRecommended(songId)) return Lang.t("Recommended tracks");
        PhoneList list = phoneList();
        if (list != null) return list.getName();
        String[] target = parse(context());
        if (target == null || "search".equals(target[0]) || "liked".equals(target[0])) return label(target, album, null);
        String key = target[0] + ":" + target[1];
        LATEST_NAME.getValue();
        String cached;
        synchronized (NAMES) { cached = NAMES.get(key); }
        if (cached == null && !key.equals(requested)) fetch(key, target[0], target[1]);
        return label(target, album, cached);
    }

    /** Asks again for a name that could not be read, once the connection is back. */
    private static final Runnable ASK_AGAIN = new Runnable() {
        @Override public void run() {
            if (NetworkNotice.isOffline(MyApplication.Companion.getInstance())) return;
            NetworkNotice.removeConnectivityListener(this);
            requested = null;
            publish("connected " + System.nanoTime());
        }
    };

    /** Makes the title be read again; [value] only has to differ from the one before. */
    private static void publish(String value) {
        FrameworkTasks.MAIN.post(() -> LATEST_NAME.setValue(value));
    }

    /**
     * Returns [name] and stores it for the next start. When it is empty, returns the stored name if
     * that belongs to [key]: the queue restored at a start is the list played last, and without a
     * connection its name cannot be asked for.
     */
    static String kept(SharedPreferences store, String key, String name) {
        boolean same = key.equals(store.getString("list", ""));
        String stored = store.getString("name", "");
        if (name.isEmpty()) return same ? stored : "";
        if (!same || !name.equals(stored)) store.edit().putString("list", key).putString("name", name).apply();
        return name;
    }

    private static void fetch(String key, String kind, String id) {
        requested = key;
        FrameworkTasks.WORK.execute(() -> {
            String name = name(kind, id);
            if (name.isEmpty()) Log.w(TAG, "playing-from name lookup failed " + kind);
            SharedPreferences store = MyApplication.Companion.getInstance().getSharedPreferences("playing_from", Context.MODE_PRIVATE);
            String resolved = kept(store, key, name);
            if (resolved.isEmpty()) {
                if (!NetworkNotice.isOffline(MyApplication.Companion.getInstance())) {
                    // A lookup can fail while the connection is up; let the next title ask again.
                    if (key.equals(requested)) requested = null;
                    return;
                }
                NetworkNotice.addConnectivityListener(ASK_AGAIN);
                return;
            }
            synchronized (NAMES) {
                NAMES.put(key, resolved);
                while (NAMES.size() > 64) NAMES.remove(NAMES.keySet().iterator().next());
            }
            publish(key + "=" + resolved);
        });
    }

    private static String name(String kind, String id) {
        switch (kind) {
            case "playlist": SpotifyPlaylist playlist = CatalogReads.playlist(id); return playlist == null ? "" : playlist.getName();
            case "album": SpotifyAlbum album = CatalogReads.album(id); return album == null ? "" : album.getName();
            case "artist": SpotifyArtist artist = CatalogReads.artist(id); return artist == null ? "" : artist.getName();
            default: return "";
        }
    }

    static String uri(String kind, String id) {
        if (kind == null || kind.isEmpty() || "null".equals(kind)) return null;
        if (kind.equals("collection")) return "spotify:collection:" + (id == null || "null".equals(id) ? "tracks" : id);
        return "spotify:" + kind + ":" + (id == null ? "" : id);
    }

    private static String uri(SpotifyPlaybackContext from) {
        return from == null ? null : uri(from.getKind(), from.getId());
    }

    static String context() {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        return state == null ? null : uri(state.getPlayingFrom());
    }

    /**
     * The album of [song] as a target, when [title] names that album because the queue came from no
     * list, as after a link or a search. The album is known by its name alone.
     */
    static String[] albumNamed(SongsModel song, String title) {
        if (song == null || song.getSpotifyTrackId().isEmpty() || song.getAlbum().trim().isEmpty()) return null;
        return song.getAlbum().equals(title) ? new String[] {"album", "", song.getAlbum()} : null;
    }

    /** The album of [song] on the phone as a target, when [song] is a file of the phone and [title] names its album. */
    public static String[] phoneAlbum(SongsModel song, String title) {
        LocalSong file = song == null ? null : LocalLibraryStore.INSTANCE.find(song.getUrl());
        if (file == null || !song.getAlbum().equals(title)) return null;
        return new String[] {"local", LocalGroup.Companion.albumKey(file.getAlbumId(), file.getAlbum()),
                RoutesKt.localAlbumRoute(file.getAlbumId(), file.getAlbum())};
    }

    /** The list that the queue was started from when it is no playlist of the service, or null. */
    private static PhoneList phoneList() {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        return state == null ? null : state.getPhoneList();
    }

    /** The page [route] of such a list as a target: its kind, and the key or id its route names. */
    static String[] phonePage(String route) {
        Uri page = Uri.parse(route);
        List<String> path = page.getPathSegments();
        boolean album = path.get(0).equals(Routes.Album.INSTANCE.getRoute());
        if (album || path.get(0).equals(Routes.Artist.INSTANCE.getRoute())) {
            String id = page.getQueryParameter("id");
            return new String[] {path.get(0), id == null ? "" : id, path.get(1)};
        }
        String key = page.getQueryParameter(path.get(0).equals(Routes.Servers.INSTANCE.getRoute()) ? "place" : "key");
        return new String[] {path.get(0), key != null ? key : path.size() > 1 ? path.get(1) : ""};
    }

    /** Whether [nav] shows the page of [target] already, so that it is not opened a second time. */
    static boolean isShown(NavController nav, String[] target) {
        NavBackStackEntry page = nav.getCurrentBackStackEntry();
        String route = page == null ? null : page.getDestination().getRoute();
        if (route == null) return false;
        String id = target[1];
        Bundle values = page.getArguments() == null ? Bundle.EMPTY : page.getArguments();
        switch (target[0]) {
            case "playlist": return route.startsWith(Routes.Playlist.INSTANCE.getRoute() + "/") && id.equals(values.getString("pId"));
            case "album":
                boolean same = id.isEmpty() ? target[2].equals(values.getString("alString")) : id.equals(values.getString("id"));
                return route.startsWith(Routes.Album.INSTANCE.getRoute() + "/") && same;
            case "artist": return route.startsWith(Routes.Artist.INSTANCE.getRoute() + "/") && id.equals(values.getString("artistId"));
            case "local": return route.startsWith(Routes.LocalMusic.INSTANCE.getRoute() + "/") && id.equals(values.getString("key"));
            case "folder": return route.startsWith(Routes.Folder.INSTANCE.getRoute() + "/") && id.equals(values.getString("folderId"));
            case "servers": return route.startsWith(Routes.Servers.INSTANCE.getRoute() + "?") && id.equals(page.getSavedStateHandle().get("place"));
            default: return route.equals(target[0]) || route.startsWith(target[0] + "?");
        }
    }

    /**
     * Opens what the title of Now Playing names, after [close] has uncovered the page beneath: the
     * page the queue came from, also for the songs that Autoplay added after it, or the album of
     * [song] when [album] is all that is known. A radio, the DJ and songs without a page of their
     * own open the queue, so a tap always leads somewhere.
     */
    public static void open(NavController nav, Function0<Unit> close, String album, SongsModel song) {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        String[] target = hasList(state) ? parse(uri(state.getStartedFrom())) : null;
        Log.i(TAG, "playing-from tap target=" + (target == null ? "none" : target[0]));
        if (target != null && "album".equals(target[0])) {
            openAlbum(nav, close, target, context() == null || song == null ? "" : song.getAlbum(), song);
        } else if (target != null && !"search".equals(target[0])) {
            openAfter(close, nav, target, listRoute(target));
        } else if (!openNamed(nav, close, song, title(album))) {
            QueueSheetState.INSTANCE.open();
        }
    }

    /** Whether the queue was started from a list, which a song radio and the DJ are not. */
    private static boolean hasList(CurrentSongState state) {
        if (state == null || com.music.spotui.dj.DjHook.playing()) return false;
        return state.getRadio() == null || state.getRadio().isEmpty();
    }

    private static String listRoute(String[] target) {
        switch (target[0]) {
            case "playlist": return RoutesKt.playlistRoute(target[1], "Playlist");
            case "artist": return RoutesKt.artistRoute("Artist", target[1]);
            default: return target[0];
        }
    }

    /**
     * Opens the page of a queue that [SpotifyPlaybackContext] does not name: the list it was started
     * from, or the album that [title] names. False when there is no such page.
     */
    private static boolean openNamed(NavController nav, Function0<Unit> close, SongsModel song, String title) {
        PhoneList list = phoneList();
        if (list != null) {
            openAfter(close, nav, phonePage(list.getRoute()), list.getRoute());
            return true;
        }
        String[] named = albumNamed(song, title);
        if (named != null) {
            openAfter(close, nav, named, RoutesKt.albumRoute(
                    song.getAlbum(), song.getSinger(), "", AlbumPageCache.ofSong(song.getSpotifyTrackId())));
            return true;
        }
        String[] onPhone = phoneAlbum(song, title);
        if (onPhone != null) openAfter(close, nav, onPhone, onPhone[2]);
        return onPhone != null;
    }

    static void openAfter(Function0<Unit> close, NavController nav, String[] target, String route) {
        close.invoke();
        if (!isShown(nav, target)) nav.navigate(route);
    }

    /**
     * Opens the album [target], called [name] and played with [song]. The page needs the name, so it
     * is asked for when the song does not tell it; the queue opens when there is no answer.
     */
    private static void openAlbum(NavController nav, Function0<Unit> close, String[] target, String name, SongsModel song) {
        String id = target[1];
        if (!name.trim().isEmpty()) {
            openAfter(close, nav, target, RoutesKt.albumRoute(name, song.getSinger(), "", id));
            return;
        }
        FrameworkTasks.WORK.execute(() -> {
            SpotifyAlbum album = CatalogReads.album(id);
            if (album == null || album.getName().isEmpty()) {
                Log.w(TAG, "playing-from album lookup failed");
                FrameworkTasks.MAIN.post(QueueSheetState.INSTANCE::open);
                return;
            }
            String route = RoutesKt.albumRoute(album.getName(), PlaybackArtistsData.names(album.getArtists()), "", id);
            FrameworkTasks.MAIN.post(() -> openAfter(close, nav, target, route));
        });
    }
}
