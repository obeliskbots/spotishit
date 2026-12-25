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
import android.content.Context;
import android.widget.LinearLayout;
import com.music.spotui.power.BackgroundUse;
import com.music.spotui.power.PowerMode;

/** The page "Battery" of Settings: the three battery modes ({@link PowerMode}) and two switches. */
final class BatteryPage {
    private final SettingsHome settings;
    private final Context context;
    private final SoundSettings.Host host;
    private final LinearLayout content;

    BatteryPage(SettingsHome settings) {
        this.settings = settings;
        context = settings.context;
        host = settings.host;
        content = settings.content;
    }

    void open() {
        host.open("Battery", SettingsHome.HOME, this::buildBattery);
    }

    private void buildBattery() {
        int mode = PowerMode.mode(context);
        int[] icons = {SoundIcons.SPARK, SoundIcons.SNAIL, SoundIcons.MOON};
        SettingsRows.group(context, content, "Battery mode");
        for (int i = 0; i < PowerMode.NAMES.length; i++) {
            int pick = i;
            SettingsRows.radioRow(
                    context,
                    content,
                    icons[i],
                    PowerMode.NAMES[i],
                    PowerMode.DETAILS[i],
                    mode == i,
                    true,
                    () -> chooseBatteryMode(pick));
        }
        SettingsKit.group(content);
        boolean background = BackgroundUse.INSTANCE.allowed(context);
        settings.row(SoundIcons.PLAY, "Background use", background ? "On" : "Off", () -> {
            if (background) BackgroundUse.INSTANCE.openSettings(context);
            else BackgroundUse.INSTANCE.request(context);
        });
        SettingsRows.group(context, content, "Automatically");
        SettingsRows.switchRow(
                context,
                content,
                SoundIcons.SNAIL,
                "Follow Android's battery saver",
                "Still visuals when the phone saves battery",
                PowerMode.followsSystem(context),
                (button, checked) -> PowerMode.setFollowsSystem(context, checked));
        SettingsRows.switchRow(
                context,
                content,
                SoundIcons.MOON,
                "Let the screen sleep",
                "Lyrics release the screen after 30 min idle",
                PowerMode.idleScreenSleeps(context),
                (button, checked) -> PowerMode.setIdleScreenSleeps(context, checked));
        SettingsRows.hint(
                context, content, "While charging, lyrics keep the screen on as you chose.");
        boolean saverByDefault =
                !PowerMode.chosen(context) && PowerMode.defaultMode(context) == PowerMode.SAVER;
        SettingsRows.hint(
                context,
                content,
                saverByDefault
                        ? "Battery saver is on because this phone has little memory. Sound quality is the same in every mode."
                        : "Sound quality is the same in every mode.");
    }

    /**
     * Applies the battery mode [pick] at once. A change into or out of Extreme creates the activity
     * again, so that every screen picks up the black theme.
     */
    private void chooseBatteryMode(int pick) {
        int before = PowerMode.mode(context);
        if (before == pick && PowerMode.chosen(context)) return;
        PowerMode.set(context, pick);
        if (context instanceof Activity activity) {
            PowerMode.applyWindow(activity);
            if ((before == PowerMode.EXTREME) != (pick == PowerMode.EXTREME)) {
                content.post(activity::recreate);
                return;
            }
        }
        content.post(this::open);
    }
}
