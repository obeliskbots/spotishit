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

import static com.music.spotui.stream.SettingsRows.brand;
import static com.music.spotui.stream.SettingsRows.card;
import static com.music.spotui.stream.SettingsRows.dp;
import static com.music.spotui.stream.SettingsRows.group;
import static com.music.spotui.stream.SettingsRows.label;
import static com.music.spotui.stream.SettingsRows.muted;
import static com.music.spotui.stream.SettingsRows.navRow;
import static com.music.spotui.stream.SettingsRows.style;
import static com.music.spotui.stream.SettingsRows.switchRow;
import static com.music.spotui.stream.SettingsRows.text;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import com.music.spotui.ui.components.Haptics;

/** The page "Balance and mono". */
final class BalancePage {
    private static final String TITLE = "Balance and mono";

    private BalancePage() {}

    static void open(Context context, SoundSettings.Host host) {
        host.open(TITLE, SoundSettings.SOUND, () -> {
            LinearLayout content = host.content();
            SharedPreferences prefs = SoundFx.prefs(context);
            switchRow(
                    context, content, SoundIcons.MONO, "Mono audio",
                    "Hear the whole song in each ear. Great with one earbud.",
                    prefs.getBoolean("mono", false),
                    (button, on) -> {
                        prefs.edit().putBoolean("mono", on).apply();
                        SoundFx.changed();
                    });
            group(context, content, "Left and right balance");
            SeekBar bar = balanceBar(context, card(context, content), prefs);
            navRow(
                    context, content, SoundIcons.RESET, "Center balance", "",
                    () -> bar.setProgress(100));
        });
    }

    /** The balance slider with its value above it and the letters L and R at its ends. */
    private static SeekBar balanceBar(Context context, LinearLayout card, SharedPreferences prefs) {
        int start = Math.round(prefs.getFloat("balance", 0f) * 100);
        TextView readout = label(context, balanceText(start), 20, 1, text());
        readout.setGravity(Gravity.CENTER);
        card.addView(readout);
        TextView left = label(context, "L", 16, 1, start < 0 ? brand() : muted());
        left.setGravity(Gravity.CENTER);
        TextView right = label(context, "R", 16, 1, start > 0 ? brand() : muted());
        right.setGravity(Gravity.CENTER);
        SeekBar bar = new SeekBar(context);
        bar.setMax(200);
        bar.setProgress(start + 100);
        style(bar);
        Lang.describe(bar, "Balance");
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(left, new LinearLayout.LayoutParams(dp(context, 24), -2));
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(context, 48), 1));
        row.addView(right, new LinearLayout.LayoutParams(dp(context, 24), -2));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        place.topMargin = dp(context, 8);
        card.addView(row, place);
        bar.setOnSeekBarChangeListener(new SettingsRows.Moves() {
            private boolean centering;

            @Override
            public void onProgressChanged(SeekBar moved, int step, boolean user) {
                if (centering) return;
                int balance = step - 100;
                if (user && Math.abs(balance) <= 5 && balance != 0) {
                    centering = true;
                    moved.setProgress(100);
                    centering = false;
                    balance = 0;
                    Haptics.play(moved, HapticFeedbackConstants.CLOCK_TICK);
                }
                Lang.setText(readout, balanceText(balance));
                ViewCompat.setStateDescription(moved, balanceText(balance));
                left.setTextColor(balance < 0 ? brand() : muted());
                right.setTextColor(balance > 0 ? brand() : muted());
                prefs.edit().putFloat("balance", balance / 100f).apply();
                SoundFx.changed();
            }
        });
        return bar;
    }

    static String balanceText(int balance) {
        if (balance == 0) return "Centered";
        return Math.abs(balance) + "% " + (balance < 0 ? "left" : "right");
    }
}
