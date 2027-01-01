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
import android.widget.LinearLayout;
import com.music.spotui.audio.PlayAlongside;
import com.music.spotui.auto.CarDevice;
import com.music.spotui.cache.ThermalGuard;
import com.music.spotui.device.PlayOnOpen;
import com.music.spotui.di.PlaybackTransitionGuard;
import com.music.spotui.library.AiArtists;
import com.music.spotui.net.DataMode;
import com.music.spotui.play.ListEnd;
import com.music.spotui.ui.components.SongTapAsk;
import java.util.List;
import kotlin.Pair;

/** The page "Playback" of Settings: quality and data use, what happens between songs, switches. */
final class PlaybackPage {
    /** A step of the volume while other apps play, in percent. */
    private static final int LEVEL_STEP = 5;

    private final SettingsHome settings;
    private final Context context;
    private final SoundSettings.Host host;
    private final LinearLayout content;
    private final QualityPages quality;

    PlaybackPage(SettingsHome settings, QualityPages quality) {
        this.settings = settings;
        context = settings.context;
        host = settings.host;
        content = settings.content;
        this.quality = quality;
    }

    void open() {
        host.open("Playback", SettingsHome.HOME, this::buildPlayback);
    }

    /** Playback: quality and data use, what happens between songs, then the other switches. */
    private void buildPlayback() {
        // Each quality page also holds the source order of the chosen quality.
        SettingsKit.header(content, "Quality");
        // A car is nearly always on its own mobile connection.
        boolean car = CarDevice.isCar(context);
        if (car) qualityRow(SoundIcons.CELL, QualityPages.CELL_KEY, QualityPages.CELL_QUALITY);
        qualityRow(SoundIcons.WIFI, QualityPages.WIFI_KEY, QualityPages.WIFI_QUALITY);
        if (!car) qualityRow(SoundIcons.CELL, QualityPages.CELL_KEY, QualityPages.CELL_QUALITY);
        qualityRow(SoundIcons.DOWNLOAD, QualityPages.DOWNLOAD_KEY, QualityPages.DOWNLOAD_QUALITY);
        String mode = quality.dataSummary(DataMode.name(DataMode.mode()));
        settings.row(
                SoundIcons.CELL, QualityPages.DATA_PAGE, mode, () -> quality.dataMode("Playback"));
        // The two Spotify playback switches ("Stream from Spotify", "Spotify before other
        // sources"). The second one changes the source orders, which the quality rows above name.
        ProtectedSettings.append(context, content, () -> {
            settings.stayInPlace();
            open();
        });
        SettingsKit.header(content, "Between songs");
        SoundSettings.playback(context, content, host);
        settings.row(
                SoundIcons.BLOCK,
                TuneUi.RULES,
                TuneUi.rulesSummary(context),
                () -> TuneUi.rules(context, host, "Playback"));
        SettingsKit.group(content);
        appendPlaybackSwitches();
        if (!car) return;
        SettingsKit.header(content, "Library");
        settings.libraryOrderRow();
    }

    private void qualityRow(int icon, String key, String heading) {
        settings.row(icon, heading, quality.summary(key), () -> quality.choices(key, heading));
    }

    private void appendPlaybackSwitches() {
        SharedPreferences prefs = context.getSharedPreferences(SettingsHome.PREFERENCES, 0);
        // A car starts and stops the music itself, and its own screen shows the songs.
        boolean phone = !CarDevice.isCar(context);
        SettingsRows.toggle(
                content,
                prefs,
                "preload_enabled",
                "Preload upcoming songs",
                "Prepare the next song in the background",
                true);
        // Off by default. When on, what played last goes on when the app is opened (see PlayOnOpen).
        if (phone) SettingsKit.switchRow(
                content,
                null,
                "Play when the app opens",
                "",
                PlayOnOpen.enabled(context),
                (button, checked) -> PlayOnOpen.set(context, checked));
        // On by default: when a list ends with Repeat list off, recommended songs are added and
        // play on (see ListEnd). When off, playback stops with the first song selected.
        SettingsKit.switchRow(
                content,
                null,
                "Autoplay similar songs",
                "When your music ends",
                ListEnd.autoplay(context),
                (button, checked) -> ListEnd.setAutoplay(context, checked));
        appendAiMusic();
        String skip = PlaybackTransitionGuard.PREFERENCE_SKIP_UNAVAILABLE;
        SettingsKit.switchRow(
                content,
                null,
                "Skip unavailable tracks",
                "",
                prefs.getBoolean(skip, true),
                (button, checked) -> {
                    prefs.edit().putBoolean(skip, checked).apply();
                    PlaybackTransitionGuard.refresh(context);
                });
        if (!phone) return;
        appendAlongside();
        SettingsKit.switchRow(
                content,
                null,
                "Ask when tapping a song",
                "Play now, play next or add to queue",
                SongTapAsk.enabled(context),
                (button, checked) -> SongTapAsk.setEnabled(context, checked));
        // On by default. While Android reports that the phone is hot, caching ahead pauses and
        // moving backgrounds stay still; the playing song is not affected.
        SettingsKit.switchRow(
                content,
                null,
                "Cool down when the phone is hot",
                "Pause caching ahead while hot",
                ThermalGuard.enabled(context),
                (button, checked) -> {
                    prefs.edit().putBoolean(ThermalGuard.KEY, checked).apply();
                    ThermalGuard.invalidate();
                });
    }

    /**
     * Off by default. When on, Spotishit plays without asking other apps to pause and does not pause
     * for them; the change applies to the playing song at once. The slider below the switch holds how
     * loud it is while another app is heard.
     */
    private void appendAlongside() {
        boolean on = PlayAlongside.enabled(context);
        SettingsKit.switchRow(
                content,
                null,
                "Play alongside other audio",
                "Don't pause for other apps",
                on,
                (button, checked) -> {
                    PlayAlongside.set(context, checked);
                    button.post(this::redraw);
                });
        if (!on) return;
        SettingsRows.slider(
                context, content, -1, "Volume while other apps play",
                PlayAlongside.NORMAL / LEVEL_STEP, PlayAlongside.level(context) / LEVEL_STEP,
                step -> step == 0 ? "Muted" : step * LEVEL_STEP == PlayAlongside.NORMAL ? "Normal" : step * LEVEL_STEP + "%",
                (step, user) -> {
                    if (user) PlayAlongside.setLevel(context, step * LEVEL_STEP);
                },
                null);
    }

    /**
     * Off by default. When on, songs of artists that a community list names are left out of what the
     * app chooses (see AiArtists). The artists allowed all the same stand below the switch.
     */
    private void appendAiMusic() {
        boolean on = AiArtists.isOn(context);
        List<Pair<String, String>> allowed = AiArtists.allowedArtists(context);
        SettingsKit.switchRow(
                content,
                null,
                SettingsIndex.AI_MUSIC,
                "",
                on,
                (button, checked) -> {
                    AiArtists.set(context, checked);
                    if (!allowed.isEmpty()) button.post(this::redraw);
                });
        if (!on) return;
        for (Pair<String, String> artist : allowed) {
            LinearLayout row = SettingsKit.frame(context, null);
            SettingsKit.labels(row, Lang.name(artist.getSecond()), "")[1].setText(Lang.view("Allowed"));
            int size = SettingsRows.dp(context, 44);
            row.addView(
                    TuneUi.iconButton(
                            context, SoundIcons.CLOSE, Lang.format("Remove {}", artist.getSecond()), true,
                            () -> {
                                AiArtists.allow(context, artist.getFirst(), null);
                                redraw();
                            }),
                    size, size);
            SettingsKit.slot(content).add(row, false);
        }
    }

    private void redraw() {
        settings.stayInPlace();
        open();
    }
}
