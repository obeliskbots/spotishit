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

import android.app.Activity;
import android.content.Intent;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.navigation.NavController;
import com.metrolist.spotify.models.SpotifyAlbum;
import com.music.spotui.MainActivity;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.di.CurrentSongState;
import com.music.spotui.di.SongPlayer;
import com.music.spotui.play.SearchOverlay;
import com.music.spotui.ui.AppWindow;
import com.music.spotui.ui.navigation.Routes;
import com.music.spotui.ui.navigation.RoutesKt;
import com.music.spotui.ui.nowplaying.NowPlayingPane;
import java.util.Collections;

/** Framework component for app links. */
public final class AppLinks {
    private static long generation;
    private static android.content.Context app;
    private AppLinks() { }

    static void open(Activity entry, LinkPolicy link) {
        app = entry.getApplicationContext();
        showApp(entry);
        waitForMain(link, ++generation, 0);
    }
    /**
     * Opens {@code address} in the app when it names an item the app has a page for, for a link tapped
     * inside the app. Returns false for every other address.
     */
    public static boolean openInApp(android.content.Context context, String address) {
        LinkPolicy link = LinkPolicy.parse(address);
        if (link == null) return false;
        app = context.getApplicationContext();
        waitForMain(link, ++generation, 0);
        return true;
    }
    /**
     * Brings the app's main window to the front in place of {@code entry}. A window that is on screen already is
     * left alone: Settings hides the page under it, and Android would lay its start screen over a hidden page.
     */
    static void showApp(Activity entry) {
        if (!isOnScreen(AppWindow.activity())) {
            entry.startActivity(new Intent(entry, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
        entry.finish();
    }
    private static boolean isOnScreen(Activity main) {
        return main instanceof LifecycleOwner
                && ((LifecycleOwner) main).getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED);
    }
    private static void waitForMain(LinkPolicy link, long request, int attempt) {
        FrameworkTasks.MAIN.postDelayed(() -> {
            if (request != generation) return;
            try {
                Activity owner = AppWindow.activity();
                NavController nav = AppWindow.nav();
                if (owner == null || owner.isDestroyed() || owner.isFinishing() || nav == null || nav.getCurrentDestination() == null) {
                    if (attempt < 40) waitForMain(link, request, attempt + 1);
                    else FrameworkTasks.message(app, "Sign in to open this link");
                    return;
                }
                switch (link.kind) {
                    case "artist": nav.navigate(RoutesKt.artistRoute("Artist", link.id)); return;
                    case "playlist": nav.navigate(RoutesKt.playlistRoute(link.id, "Playlist")); return;
                    case "liked": nav.navigate(Routes.Liked.INSTANCE.getRoute()); return;
                    case "show": nav.navigate(RoutesKt.showRoute(link.id, "Podcast")); return;
                    case "episode": nav.navigate(RoutesKt.episodeRoute(link.id, "", link.startMs)); return;
                    case "search": SearchOverlay.openResults(nav, link.id); return;
                    default: break;
                }
                FrameworkTasks.WORK.execute(() -> resolve(owner, nav, link, request));
            } catch (Exception error) {
                if (attempt < 40) waitForMain(link, request, attempt + 1);
                else FrameworkTasks.message(app, "Couldn't open this link");
            }
        }, 200);
    }
    private static void resolve(Activity owner, NavController nav, LinkPolicy link, long request) {
        try {
            if (link.kind.equals("album")) {
                SpotifyAlbum album = CatalogReads.album(link.id);
                if (album == null || album.getName().isEmpty()) throw new IllegalStateException();
                String artists = PlaybackArtistsData.names(album.getArtists());
                String route = RoutesKt.albumRoute(album.getName(), artists, "", link.id);
                FrameworkTasks.MAIN.post(() -> { if (request == generation && !owner.isDestroyed()) try { nav.navigate(route); } catch (Exception error) { failed(owner); } });
                return;
            }
            SongsModel song = song(link.id);
            FrameworkTasks.MAIN.post(() -> {
                if (request != generation || owner.isDestroyed()) return;
                if (play(owner, song)) NowPlayingPane.show(nav); else failed(owner);
            });
        } catch (Exception error) { FrameworkTasks.MAIN.post(() -> { if (request == generation && !owner.isDestroyed()) failed(owner); }); }
    }
    private static SongsModel song(String trackId) {
        SongsModel song = CatalogReads.song(trackId);
        if (song == null) throw new IllegalStateException();
        return song;
    }
    /**
     * Plays only {@code song}, or goes on with it when it is the current song already. Returns false while
     * the player has no state yet.
     */
    private static boolean play(Activity owner, SongsModel song) {
        CurrentSongState state = SongPlayer.INSTANCE.currentState();
        if (state == null) return false;
        SongsModel current = state.getQueue().getValue().stream()
                .filter(queued -> queued.getId() == state.getSongId().getValue()).findFirst().orElse(null);
        if (current != null && song.getSpotifyTrackId().equals(current.getSpotifyTrackId())) {
            if (!state.getPlayingState().getValue()) SongPlayer.INSTANCE.play();
            return true;
        }
        state.replaceQueueByUser(Collections.singletonList(song), null);
        state.updateSongState(song.getCoverUri(), song.getTitle(), song.getSinger(), true, song.getId(), 0, song.getAlbum());
        SongPlayer.playChosen(song.getUrl(), owner);
        return true;
    }
    private static void failed(Activity owner) { FrameworkTasks.message(owner, "Couldn't open this link"); }
}
