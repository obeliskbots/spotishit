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

import static com.music.spotui.stream.SettingsRows.glyph;
import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.navRow;
import static com.music.spotui.stream.SettingsRows.status;

import android.content.Context;
import android.os.Build;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import androidx.annotation.RequiresApi;
import com.music.spotui.audio.BitPerfect;

/**
 * The page "Sound" of Settings and the names of the pages it leads to: {@link EqualizerPage},
 * {@link LevellingPage}, {@link SpeedPage}, {@link BalancePage} and {@link TransitionsPage}.
 */
public final class SoundSettings {
    /** Provides the settings navigation and content container. */
    public interface Host {
        /** Shows a page; {@code build} fills {@link #content}. Back leads to {@code parent}. */
        void open(String title, String parent, Runnable build);

        LinearLayout content();
    }

    static final String SOUND = "Sound";
    static final String EQUALIZER = "Equalizer";
    static final String HEADPHONES = "Headphones";
    static final String SPEED = "Speed and pitch";

    private SoundSettings() {}

    /** Asks before {@code action} runs; the page of the playback accounts calls it here. */
    static void confirm(
            Context context, String title, String message, String yes, Runnable action) {
        AppAlert.confirm(context, title, message, yes, action);
    }

    /** The row of the page "Playback" that opens the crossfade settings. */
    public static void playback(Context context, LinearLayout parent, Host host) {
        navRow(
                context, parent, SoundIcons.CROSSFADE, TransitionsPage.TITLE,
                TransitionsPage.summary(context),
                () -> TransitionsPage.open(context, host, "Playback"));
    }

    static void sound(Context context, Host host, String parent) {
        host.open(SOUND, parent, () -> {
            LinearLayout content = host.content();
            SoundFx.reroute();
            addOutput(context, content);
            addSoundPages(context, host, content);
            if (Build.VERSION.SDK_INT >= 34) {
                addBitPerfect(context, content, () -> sound(context, host, parent));
            }
            SettingsKit.group(content);
            SettingsKit.action(
                    content, null, "Reset sound settings", SettingsKit.DANGER,
                    () -> AppAlert.confirm(
                            context, "Reset sound settings?",
                            "Every sound setting goes back to normal. Your saved equalizer presets are kept.",
                            "Reset",
                            () -> {
                                SoundFx.resetAll(context);
                                sound(context, host, parent);
                            }));
        });
    }

    /** The output in use and whether it has its own equalizer, kept up to date while shown. */
    private static void addOutput(Context context, LinearLayout content) {
        SoundRoute route = SoundFx.route();
        TextView[] output = status(
                context, content, SoundIcons.forRoute(route.kind), route.name,
                routeDetail(context));
        View group = (View) output[0].getParent().getParent().getParent();
        live(group, () -> {
            SoundRoute now = SoundFx.route();
            Lang.setText(output[0], now.name);
            Lang.setText(output[1], routeDetail(context));
            Object image = group.getTag();
            if (image instanceof ImageView) {
                ((ImageView) image).setImageDrawable(glyph(context, SoundIcons.forRoute(now.kind)));
            }
        });
    }

    /**
     * Runs {@code update} after every change of the sound, for as long as {@code view} is shown.
     */
    private static void live(View view, Runnable update) {
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            private final Runnable posted = () -> view.post(update);

            @Override
            public void onViewAttachedToWindow(View attached) {
                SoundFx.listen(posted);
            }

            @Override
            public void onViewDetachedFromWindow(View detached) {
                SoundFx.unlisten(posted);
            }
        });
    }

    private static String routeDetail(Context context) {
        if (!SavedEqualizers.perDevice(context)) return "Same sound on every device";
        return SavedEqualizers.ownProfile(context)
                ? "This device has its own equalizer"
                : "Using your default equalizer";
    }

    private static void addSoundPages(Context context, Host host, LinearLayout content) {
        group(context, content, "Sound");
        EqualizerProfile profile = SavedEqualizers.profile(context);
        navRow(
                context, content, SoundIcons.EQ, "Equalizer", profile.on ? profile.preset : "Off",
                () -> EqualizerPage.open(context, host));
        SoundConfig config = SoundFx.config;
        navRow(
                context, content, SoundIcons.LEVEL, "Volume levelling",
                config.level == 0 ? "Off" : config.level == 2 ? "Whole albums" : "Each song",
                () -> LevellingPage.open(context, host));
        String balance = BalancePage.balanceText(Math.round(config.balance * 100));
        navRow(
                context, content, SoundIcons.BALANCE, "Balance and mono",
                (config.mono ? "Mono" : "Stereo") + " · " + balance,
                () -> BalancePage.open(context, host));
        navRow(
                context, content, SoundIcons.CROSSFADE, TransitionsPage.TITLE,
                TransitionsPage.summary(context),
                () -> TransitionsPage.open(context, host, SOUND));
    }

    /** Bit-perfect output to a USB DAC through the platform's bit-perfect mixer. */
    @RequiresApi(34)
    private static void addBitPerfect(Context context, LinearLayout content, Runnable reopen) {
        group(context, content, "Output");
        Switch bitPerfect = SettingsKit.switchRow(
                content, null, "Bit-perfect USB output", BitPerfect.describe(context),
                BitPerfect.isEnabled(context),
                (button, on) -> {
                    BitPerfect.setEnabled(context, on);
                    reopen.run();
                });
        // The line follows the DAC being connected and the song reaching it.
        TextView line = SettingsKit.detail(bitPerfect);
        BitPerfect.follow(line, () -> Lang.setText(line, BitPerfect.describe(context)));
        SettingsKit.footer(
                content,
                SoundFx.isProcessingActive(context, null)
                        ? "Your equalizer and effects still change the sound."
                        : "Other sounds are muted while music plays.");
    }
}
