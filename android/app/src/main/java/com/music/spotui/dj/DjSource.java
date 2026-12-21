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

package com.music.spotui.dj;

import android.content.Context;
import android.util.Log;
import com.music.spotui.data.api.Api;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class DjSource {
    static final String TAG = "SpotishitDJ";
    private static Api api;

    private DjSource() {
    }

    static synchronized Api api(Context context) {
        if (api == null) {
            api = new Api(context.getApplicationContext());
        }
        return api;
    }

    static DjTrack fromModel(Object model) {
        if (model == null) {
            return null;
        }
        String sid = DjReflect.text(model, "getSpotifyTrackId");
        if (!DjTrack.valid(sid)) {
            return null;
        }
        Object explicit = DjReflect.quiet(model, "getExplicit");
        return new DjTrack(sid, DjReflect.text(model, "getTitle"), DjReflect.text(model, "getSinger"), DjReflect.text(model, "getAlbum"),
                DjReflect.text(model, "getCoverUri"), DjReflect.number(model, "getDurationMs"), Boolean.TRUE.equals(explicit));
    }

    static int stableId(String sid) {
        return ("track:" + sid).hashCode() & 0x7fffffff;
    }

    static Object toModel(DjTrack track) throws Exception {
        Object player = DjReflect.owner("com.music.spotui.di.SongPlayer");
        String url = (String) DjReflect.call(player, "buildSpotifyPlayQuery", track.sid, track.title, track.artist);
        String title = track.title.length() > 128 ? track.title.substring(0, 128) : track.title;
        return DjReflect.song(stableId(track.sid), title, track.album, track.artist, track.cover, url, track.sid, track.explicit, track.durMs);
    }

    private static List<DjTrack> tracks(List<Object> models) {
        List<DjTrack> out = new ArrayList<DjTrack>();
        if (models == null) {
            return out;
        }
        for (Object model : models) {
            DjTrack t = fromModel(model);
            if (t != null) {
                out.add(t);
            }
        }
        return out;
    }

    static List<DjTrack> liked(Context context) {
        try {
            Object flow = DjReflect.suspend(api(context), "getLikedSongs", new Object[0], 20000);
            return tracks(DjReflect.collect(flow, 120000, 0));
        } catch (Throwable error) {
            Log.w(TAG, "liked failed " + error);
            return Collections.emptyList();
        }
    }

    @SuppressWarnings("unchecked")
    static List<DjTrack> radio(Context context, String seed) {
        try {
            List<String> one = new ArrayList<String>();
            one.add(seed);
            Object result = DjReflect.suspend(api(context), "getRecommendations", new Object[] {one}, 25000);
            return result instanceof List ? tracks((List<Object>) result) : Collections.<DjTrack>emptyList();
        } catch (Throwable error) {
            Log.w(TAG, "radio failed " + error);
            return Collections.emptyList();
        }
    }

    static List<DjTrack> artistTop(Context context, String artist) {
        try {
            Object flow = DjReflect.suspend(api(context), "getArtistSongs", new Object[] {artist}, 20000);
            return tracks(DjReflect.collect(flow, 25000, 0));
        } catch (Throwable error) {
            Log.w(TAG, "artist failed " + error);
            return Collections.emptyList();
        }
    }

    static List<DjTrack> search(Context context, String query) {
        try {
            Object flow = DjReflect.suspend(api(context), "searchTracks", new Object[] {query}, 20000);
            return tracks(DjReflect.collect(flow, 20000, 0));
        } catch (Throwable error) {
            Log.w(TAG, "search failed " + error);
            return Collections.emptyList();
        }
    }

    static final class Playlist {
        final String id;
        final String name;

        Playlist(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    static List<Playlist> playlists(Context context) {
        List<Playlist> out = new ArrayList<Playlist>();
        try {
            Object flow = DjReflect.suspend(api(context), "getLibrary", new Object[0], 20000);
            for (Object entry : DjReflect.collect(flow, 40000, 0)) {
                Object isPlaylist = DjReflect.quiet(entry, "isPlaylist");
                if (isPlaylist == null) {
                    isPlaylist = DjReflect.quiet(entry, "getIsPlaylist");
                }
                String id = DjReflect.text(entry, "getSpotifyId");
                if (Boolean.TRUE.equals(isPlaylist) && id.length() > 0 && !id.equals("liked-songs") && !id.equals("downloaded-offline") && !id.equals("cached-offline")) {
                    out.add(new Playlist(id, DjReflect.text(entry, "getName")));
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "library failed " + error);
        }
        return out;
    }

    static List<DjTrack> playlist(Context context, String id, int max) {
        try {
            Object flow = DjReflect.suspend(api(context), "getPlaylistSongs", new Object[] {id}, 20000);
            List<DjTrack> all = tracks(DjReflect.collect(flow, 30000, max));
            return all.size() > max ? all.subList(0, max) : all;
        } catch (Throwable error) {
            Log.w(TAG, "playlist failed " + error);
            return Collections.emptyList();
        }
    }
}
