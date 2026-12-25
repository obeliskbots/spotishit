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

import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.hint;
import static com.music.spotui.stream.SettingsRows.navRow;
import static com.music.spotui.stream.SettingsRows.switchRow;
import static com.music.spotui.stream.SettingsRows.toast;

import android.content.Context;
import android.widget.LinearLayout;
import java.util.List;

/**
 * The pages "Equalizer devices" and "Song equalizers": what has an equalizer of its own, each
 * forgotten by a tap.
 */
final class SavedEqualizerPages {
    private static final String DEVICES = "Equalizer devices";
    private static final String SONG_EQS = "Song equalizers";

    private SavedEqualizerPages() {}

    static void devices(Context context, SoundSettings.Host host) {
        host.open(DEVICES, SoundSettings.EQUALIZER, () -> {
            LinearLayout content = host.content();
            switchRow(
                    context, content, SoundIcons.DEVICE, "Separate equalizer for each device",
                    "Headphones, speakers and your car each remember their own sound",
                    SavedEqualizers.perDevice(context),
                    (button, on) -> {
                        SoundFx.prefs(context).edit().putBoolean("per_device", on).apply();
                        SoundFx.changed();
                        devices(context, host);
                    });
            addSavedDevices(context, host, content);
            group(context, content, "Everything else");
            EqualizerProfile shared =
                    EqualizerProfile.parse(SoundFx.prefs(context).getString(SavedEqualizers.EQ_ALL, null));
            navRow(
                    context, content, SoundIcons.ALL, "Default equalizer",
                    (shared.on ? shared.preset : "Off")
                            + " · Used by devices without their own settings",
                    () -> {
                        if (SavedEqualizers.ownProfile(context)) {
                            toast(context, "This device has its own sound");
                        } else {
                            EqualizerPage.open(context, host);
                        }
                    });
        });
    }

    private static void addSavedDevices(
            Context context, SoundSettings.Host host, LinearLayout content) {
        group(context, content, "Saved devices");
        String connected = SoundFx.route().key;
        List<String[]> saved = SavedEqualizers.savedDevices(context);
        if (saved.isEmpty()) {
            hint(
                    context, content,
                    "No device has its own equalizer yet. Change the equalizer while a device is connected and it is saved here automatically.");
        }
        for (String[] device : saved) {
            navRow(
                    context, content, SoundIcons.forRoute(Integer.parseInt(device[2])),
                    device[1] + (device[0].equals(connected) ? " (now)" : ""),
                    "Equalizer: " + device[3] + " · Tap to forget",
                    () -> AppAlert.confirm(
                            context, "Forget " + device[1] + "?",
                            "This device goes back to your default equalizer.", "Forget",
                            () -> {
                                SavedEqualizers.forgetDevice(context, device[0]);
                                devices(context, host);
                            }));
        }
    }

    /** Lists the songs that have an equalizer of their own; tapping one forgets it. */
    static void songs(Context context, SoundSettings.Host host) {
        host.open(SONG_EQS, SoundSettings.EQUALIZER, () -> {
            LinearLayout content = host.content();
            List<String[]> saved = SavedEqualizers.savedSongEqs(context);
            if (saved.isEmpty()) {
                hint(
                        context, content,
                        "No song has its own equalizer yet. Open the equalizer while a song plays and choose This song.");
                return;
            }
            hint(
                    context, content,
                    "These songs play with their own equalizer wherever they come up. Tap one to forget it.");
            for (String[] song : saved) {
                String title = Lang.name(song[1]);
                String artist = song[2].isEmpty() ? "" : Lang.name(song[2]) + " \u00b7 ";
                navRow(
                        context, content, SoundIcons.EQ, title, artist + "Equalizer: " + song[3],
                        () -> AppAlert.confirm(
                                context, "Forget the sound of " + Lang.name(song[1]) + "?",
                                "This song goes back to the shared equalizer.", "Forget",
                                () -> {
                                    SavedEqualizers.forgetSongProfile(context, song[0]);
                                    songs(context, host);
                                }));
            }
        });
    }
}
