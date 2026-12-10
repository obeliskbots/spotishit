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

package com.music.spotui.desk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;

final class DeskBattery {
    private static final String PREFS = "spotishit_desk";
    private static final String NEVER = "battery_never";
    private static final String LATER = "battery_later_at";
    private static final long LATER_MS = 3L * 24L * 60L * 60L * 1000L;
    private static boolean asked;

    private DeskBattery() {
    }

    static void schedule(final Activity a) {
        if (asked) {
            return;
        }
        Desk.MAIN.postDelayed(new Runnable() {
            public void run() {
                maybeAsk(a);
            }
        }, 4000L);
    }

    private static void maybeAsk(final Activity a) {
        // Wait until the whole first start (welcome, sign-in, permissions and setup) is finished,
        // so the battery question never covers those screens. The permissions screen offers the
        // same setting itself.
        if (!asked && a != null && !com.music.spotui.ui.onboarding.OnboardingState.isDone(a)) {
            schedule(a);
            return;
        }
        if (asked || a == null || a.isFinishing() || a.isDestroyed() || !a.hasWindowFocus()) {
            if (!asked && a != null && !a.isFinishing() && !a.isDestroyed()) {
                schedule(a);
            }
            return;
        }
        try {
            PowerManager pm = (PowerManager) a.getSystemService(Context.POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(a.getPackageName())) {
                asked = true;
                return;
            }
            final SharedPreferences prefs = a.getSharedPreferences(PREFS, 0);
            if (prefs.getBoolean(NEVER, false) || System.currentTimeMillis() - prefs.getLong(LATER, 0L) < LATER_MS) {
                asked = true;
                return;
            }
            asked = true;
            AlertDialog dialog = com.music.spotui.stream.Lang.neutral(com.music.spotui.stream.Lang.negative(com.music.spotui.stream.Lang.positive(com.music.spotui.stream.Lang.message(com.music.spotui.stream.Lang.title(new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert), "Keep music playing smoothly"), "Battery optimization can pause or stutter Spotishit while it plays in the background. Allow Spotishit to run without battery restrictions?"), "Allow", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            request(a);
                        }
                    }), "Not now", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            prefs.edit().putLong(LATER, System.currentTimeMillis()).apply();
                        }
                    }), "Don't ask again", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            prefs.edit().putBoolean(NEVER, true).apply();
                        }
                    })
                    .create();
            dialog.show();
        } catch (Throwable error) {
            Log.w(Desk.TAG, "battery prompt failed", error);
        }
    }

    private static void request(Activity a) {
        try {
            Intent direct = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + a.getPackageName()));
            if (direct.resolveActivity(a.getPackageManager()) != null) {
                a.startActivity(direct);
                return;
            }
            Intent list = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            if (list.resolveActivity(a.getPackageManager()) != null) {
                a.startActivity(list);
                return;
            }
            Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName()));
            a.startActivity(details);
        } catch (Throwable error) {
            Log.w(Desk.TAG, "battery request failed", error);
        }
    }
}
