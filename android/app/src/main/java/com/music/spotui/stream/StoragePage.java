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
import android.widget.LinearLayout;
import com.music.spotui.auto.CarDevice;
import com.music.spotui.downloads.DownloadPatience;

/** The page "Data and storage" of Settings. */
final class StoragePage {
    private final SettingsHome settings;
    private final Context context;
    private final SoundSettings.Host host;
    private final LinearLayout content;

    StoragePage(SettingsHome settings) {
        this.settings = settings;
        context = settings.context;
        host = settings.host;
        content = settings.content;
    }

    void open() {
        host.open("Data and storage", SettingsHome.HOME, this::buildStorage);
    }

    /**
     * Data and storage: the playback cache (a meter, the limit and its switches), then downloads,
     * then the settings backup and Replay.
     */
    private void buildStorage() {
        CacheSettingsUi.append(context, content, host);
        SettingsKit.header(content, "Downloads");
        // A car has no button that keeps a playlist downloaded and no picker for folders and files.
        boolean phone = !CarDevice.isCar(context);
        if (phone) settings.row(
                SoundIcons.DOWNLOAD,
                KeptDownloadsSettings.TITLE,
                KeptDownloadsSettings.summary(context),
                () -> KeptDownloadsSettings.page(context, host, "Data and storage"));
        if (phone) settings.row(
                SoundIcons.FOLDER,
                MusicFolder.TITLE,
                MusicFolder.place(context),
                () -> MusicFolder.page(context, host, "Data and storage"));
        SettingsRows.toggle(
                content,
                context.getSharedPreferences(SettingsHome.PREFERENCES, 0),
                "auto_download_after_play_enabled",
                "Auto-download after play",
                "Save songs after they play",
                false);
        // Off by default. Gives each download source longer to accept and to send a file before the
        // next one is asked, for sources (often lossless ones) that start slowly.
        SettingsKit.switchRow(
                content,
                null,
                "Wait for slow extensions",
                "Longer waits before the next source",
                DownloadPatience.enabled(context),
                (button, checked) -> DownloadPatience.set(context, checked));
        if (!phone) return;
        SettingsKit.header(content, "Your data");
        AccountPage.driveRow(context, content, settings::openDrive);
        settings.row(SoundIcons.BACKUP, TuneUi.BACKUP, "", this::backup);
    }

    void backup() {
        TuneUi.backup(context, host, "Data and storage", settings::openDrive);
    }
}
