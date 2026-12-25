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
import com.music.spotui.cache.ThermalGuard;
import com.music.spotui.di.PlaybackTransitionGuard;
import com.music.spotui.net.DataMode;
import com.music.spotui.play.ListEnd;

/** The page "Playback" of Settings: quality and data use, what happens between songs, switches. */
final class PlaybackPage {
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
        qualityRow(SoundIcons.WIFI, QualityPages.WIFI_KEY, QualityPages.WIFI_QUALITY);
        qualityRow(SoundIcons.CELL, QualityPages.CELL_KEY, QualityPages.CELL_QUALITY);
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
    }

    private void qualityRow(int icon, String key, String heading) {
        settings.row(icon, heading, quality.summary(key), () -> quality.choices(key, heading));
    }

    private void appendPlaybackSwitches() {
        SharedPreferences prefs = context.getSharedPreferences(SettingsHome.PREFERENCES, 0);
        SettingsRows.toggle(
                content,
                prefs,
                "preload_enabled",
                "Preload upcoming songs",
                "Prepare the next song in the background",
                true);
        // On by default: when a list ends with Repeat list off, recommended songs are added and
        // play on (see ListEnd). When off, playback stops with the first song selected.
        SettingsKit.switchRow(
                content,
                null,
                "Autoplay similar songs",
                "When your music ends",
                ListEnd.autoplay(context),
                (button, checked) -> ListEnd.setAutoplay(context, checked));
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
        // Off by default. When on, Spotishit plays without asking other apps to pause and does not
        // pause or lower its volume for them; the change applies to the playing song at once.
        SettingsKit.switchRow(
                content,
                null,
                "Play alongside other audio",
                "Don't pause for other apps",
                PlayAlongside.enabled(context),
                (button, checked) -> PlayAlongside.set(context, checked));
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
}
