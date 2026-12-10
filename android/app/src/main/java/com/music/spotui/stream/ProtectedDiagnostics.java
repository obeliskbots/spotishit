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
import android.os.Build;
import android.util.Log;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

final class ProtectedDiagnostics {
    static final String RELEASE = "1.8.410";

    private ProtectedDiagnostics() {
    }

    public static synchronized void record(Context context, String str) {
        recordFor(context, str, null);
    }

    static synchronized void recordFor(Context context, String str, String str2) {
        try {
            SimpleDateFormat simpleDateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS'Z'", Locale.US);
            simpleDateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
            String str3 = simpleDateFormat.format(new Date()) + " " + str;
            SharedPreferences sharedPreferencesPreferences = ProtectedSpotify.preferences(context);
            SharedPreferences.Editor editorPutString = sharedPreferencesPreferences.edit().putString("journal", ProtectedLogText.append(sharedPreferencesPreferences.getString("journal", ""), str3));
            int iReportTarget = str2 == null ? 1 : ProtectedLogText.reportTarget(sharedPreferencesPreferences.getString("attempt_key", ""), sharedPreferencesPreferences.getString("previous_attempt_key", ""), str2);
            if (iReportTarget == 1 && sharedPreferencesPreferences.getBoolean("report_started", false)) {
                editorPutString.putString("attempt_report", ProtectedLogText.reportAppend(sharedPreferencesPreferences.getString("attempt_report", ""), str3));
            } else if (iReportTarget == 2) {
                editorPutString.putString("previous_attempt_report", ProtectedLogText.reportAppend(sharedPreferencesPreferences.getString("previous_attempt_report", ""), str3));
            }
            if (str2 == null && sharedPreferencesPreferences.getBoolean("route_started", false)) {
                editorPutString.putString("routing_report", ProtectedLogText.append(sharedPreferencesPreferences.getString("routing_report", ""), str3));
            }
            editorPutString.apply();
            Log.i("SpotifyProtected", str3);
        } catch (Throwable unused) {
        }
    }

    static synchronized void begin(Context context, String str, long j) {
        try {
            SharedPreferences sharedPreferencesPreferences = ProtectedSpotify.preferences(context);
            sharedPreferencesPreferences.edit().putString("previous_attempt_report", sharedPreferencesPreferences.getString("attempt_report", "")).putString("previous_attempt_key", sharedPreferencesPreferences.getString("attempt_key", "")).putString("attempt_key", str + "/" + j).putString("attempt_report", "Attempt track=" + str + " token=" + j + " build=1.8.410\nRouting before native\n" + sharedPreferencesPreferences.getString("routing_report", "Unavailable")).putBoolean("report_started", true).putBoolean("route_started", false).remove("last_native_comparison").apply();
        } catch (Throwable unused) {
        }
    }

    static synchronized void comparison(Context context, String str, String str2, String str3) {
        try {
            recordFor(context, str2, str);
            SharedPreferences sharedPreferencesPreferences = ProtectedSpotify.preferences(context);
            if (str.equals(sharedPreferencesPreferences.getString("attempt_key", ""))) {
                sharedPreferencesPreferences.edit().putString("last_native_comparison", str3).apply();
            }
        } catch (Throwable unused) {
        }
    }

    static synchronized void routing(Context context) {
        try {
            ProtectedSpotify.preferences(context).edit().putString("routing_report", "").putBoolean("route_started", true).apply();
        } catch (Throwable unused) {
        }
    }

    static String caller() {
        try {
            StringBuilder sb = new StringBuilder();
            for (StackTraceElement stackTraceElement : Thread.currentThread().getStackTrace()) {
                if (stackTraceElement.getClassName().startsWith("com.music.spotui.") && !stackTraceElement.getClassName().contains("Protected")) {
                    sb.append(stackTraceElement.getClassName());
                    sb.append('.');
                    sb.append(stackTraceElement.getMethodName());
                    sb.append(':');
                    sb.append(stackTraceElement.getLineNumber());
                    sb.append(' ');
                    if (sb.length() > 320) {
                        break;
                    }
                }
            }
            return sb.length() == 0 ? "no-app-caller-frame" : sb.toString();
        } catch (Throwable unused) {
            return "caller-unavailable";
        }
    }

    static void failure(Context context, String str, Throwable th) {
        record(context, str + "\n" + ProtectedLogText.failure(th));
    }

    static String preview(Context context) {
        String string = ProtectedSpotify.preferences(context).getString("journal", "");
        return string.isEmpty() ? "No detailed logs yet. Replay the failing track after installing this update." : ProtectedLogText.tail(string, 14);
    }

    static synchronized String export(Context context) {
        SharedPreferences sharedPreferencesPreferences;
        sharedPreferencesPreferences = ProtectedSpotify.preferences(context);
        return "Spotishit native protected logs 1.8.410\nAndroid API=" + Build.VERSION.SDK_INT + " manufacturer=" + Build.MANUFACTURER + " model=" + Build.MODEL + "\nNative route enabled=" + sharedPreferencesPreferences.getBoolean("enabled", true) + "\nLast crash=" + sharedPreferencesPreferences.getString("last_crash", "None recorded") + "\nLast queue swipe=" + sharedPreferencesPreferences.getString("last_queue_swipe", "No swipe recorded") + "\nLast status=" + sharedPreferencesPreferences.getString("status", "No attempt") + "\nLast seek=" + sharedPreferencesPreferences.getString("last_seek", "No seek") + "\nLast seek result=" + sharedPreferencesPreferences.getString("last_seek_result", "No seek result") + "\nLast protected validation=" + sharedPreferencesPreferences.getString("last_crypto_validation", "No validation yet") + "\nLast independent comparison=" + sharedPreferencesPreferences.getString("last_native_comparison", "No independent comparison yet") + "\nCoverage: app commands, source stages, DRM status, CENC metadata, encrypted-data comparison, codec formats/metrics/timestamps, player and AudioTrack state.\nUnavailable: secret key material, decoded audio, credential/license bodies, and decoder-process logcat warnings restricted by Android.\n\nCurrent attempt report\n" + sharedPreferencesPreferences.getString("attempt_report", ProtectedLogText.concise(sharedPreferencesPreferences.getString("journal", "No detailed logs yet."))) + "\n\nPrevious attempt report\n" + sharedPreferencesPreferences.getString("previous_attempt_report", "None");
    }

    static synchronized void clear(Context context) {
        ProtectedSpotify.preferences(context).edit().remove("journal").remove("last_crash").remove("last_queue_swipe").remove("last_seek").remove("last_seek_result").remove("attempt_report").remove("previous_attempt_report").remove("last_crypto_validation").remove("last_native_comparison").remove("routing_report").remove("attempt_key").remove("previous_attempt_key").putBoolean("report_started", false).putBoolean("route_started", false).apply();
        record(context, "Diagnostic history cleared by user");
    }
}
