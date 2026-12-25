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
import com.music.spotui.data.AtomicFiles;
import com.music.spotui.threads.Workers;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

final class ProtectedDiagnostics {
    static final String RELEASE = "1.8.410";
    static final String FILE_NAME = "protected_diagnostics.json";
    static final long DEFAULT_FLUSH_DELAY_MS = 10_000L;

    private static final String[] LEGACY_KEYS = {
        "journal",
        "attempt_report",
        "previous_attempt_report",
        "routing_report",
        "attempt_key",
        "previous_attempt_key",
        "report_started",
        "route_started",
        "last_crash",
        "last_crash_build",
        "last_queue_swipe",
        "status",
        "last_seek",
        "last_seek_result",
        "last_crypto_validation",
        "last_native_comparison"
    };

    private static final Object WRITE_LOCK = new Object();
    private static final ScheduledExecutorService WRITER = Workers.timer("spotishit-protected-diag", Thread.MIN_PRIORITY);
    private static final SimpleDateFormat TIMESTAMP_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS'Z'", Locale.US);

    static {
        TIMESTAMP_FORMAT.setTimeZone(TimeZone.getTimeZone("UTC"));
    }

    static volatile long flushDelayMs = DEFAULT_FLUSH_DELAY_MS;
    static final AtomicInteger writeCount = new AtomicInteger();

    private static File loadedFile;
    private static final ProtectedLogText.BoundedLines journal = new ProtectedLogText.BoundedLines(ProtectedLogText.MAX_CHARS, ProtectedLogText.MAX_LINES);
    private static final ProtectedLogText.BoundedLines routingReport = new ProtectedLogText.BoundedLines(ProtectedLogText.MAX_CHARS, ProtectedLogText.MAX_LINES);
    private static boolean hasRoutingReport;
    private static ProtectedLogText.ReportBuffer attemptReport;
    private static ProtectedLogText.ReportBuffer previousAttemptReport;
    private static String attemptKey = "";
    private static String previousAttemptKey = "";
    private static boolean reportStarted;
    private static boolean routeStarted;
    private static String lastCrash;
    private static String lastCrashBuild;
    private static String lastQueueSwipe;
    private static String lastStatus;
    private static String lastSeek;
    private static String lastSeekResult;
    private static String lastCryptoValidation;
    private static String lastNativeComparison;

    private static boolean dirty;
    private static long generation;
    private static ScheduledFuture<?> pendingFlush;

    private ProtectedDiagnostics() {
    }

    private static Context appContext(Context context) {
        if (context == null) {
            return null;
        }
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    static File diagnosticsFile(Context context) {
        Context app = appContext(context);
        return app == null ? null : new File(app.getFilesDir(), FILE_NAME);
    }

    private static void clearMemoryState() {
        journal.clear();
        routingReport.clear();
        hasRoutingReport = false;
        attemptReport = null;
        previousAttemptReport = null;
        attemptKey = "";
        previousAttemptKey = "";
        reportStarted = false;
        routeStarted = false;
        lastCrash = null;
        lastCrashBuild = null;
        lastQueueSwipe = null;
        lastStatus = null;
        lastSeek = null;
        lastSeekResult = null;
        lastCryptoValidation = null;
        lastNativeComparison = null;
    }

    private static void ensureLoaded(Context context) {
        Context app = appContext(context);
        if (app == null) {
            return;
        }
        File file = new File(app.getFilesDir(), FILE_NAME);
        if (file.equals(loadedFile)) {
            return;
        }
        cancelPendingFlush();
        clearMemoryState();
        dirty = false;
        loadedFile = file;

        boolean loadedFromFile = false;
        if (file.isFile()) {
            try {
                byte[] bytes = Files.readAllBytes(file.toPath());
                if (bytes.length > 0) {
                    applyJson(new JSONObject(new String(bytes, StandardCharsets.UTF_8)));
                    loadedFromFile = true;
                }
            } catch (Throwable ignored) {
            }
        }

        migrateLegacyPreferences(app, loadedFromFile);
    }

    private static void applyJson(JSONObject json) {
        journal.load(optNullableString(json, "journal"));
        String routing = optNullableString(json, "routing_report");
        if (routing != null) {
            routingReport.load(routing);
            hasRoutingReport = true;
        }
        String attempt = optNullableString(json, "attempt_report");
        if (attempt != null) {
            attemptReport = new ProtectedLogText.ReportBuffer();
            attemptReport.load(attempt);
        }
        String previousAttempt = optNullableString(json, "previous_attempt_report");
        if (previousAttempt != null) {
            previousAttemptReport = new ProtectedLogText.ReportBuffer();
            previousAttemptReport.load(previousAttempt);
        }
        attemptKey = json.optString("attempt_key", "");
        previousAttemptKey = json.optString("previous_attempt_key", "");
        reportStarted = json.optBoolean("report_started", false);
        routeStarted = json.optBoolean("route_started", false);
        lastCrash = optNullableString(json, "last_crash");
        lastCrashBuild = optNullableString(json, "last_crash_build");
        lastQueueSwipe = optNullableString(json, "last_queue_swipe");
        lastStatus = optNullableString(json, "status");
        lastSeek = optNullableString(json, "last_seek");
        lastSeekResult = optNullableString(json, "last_seek_result");
        lastCryptoValidation = optNullableString(json, "last_crypto_validation");
        lastNativeComparison = optNullableString(json, "last_native_comparison");
    }

    private static String optNullableString(JSONObject json, String key) {
        return json.has(key) && !json.isNull(key) ? json.optString(key, null) : null;
    }

    private static void migrateLegacyPreferences(Context app, boolean loadedFromFile) {
        try {
            SharedPreferences prefs = ProtectedSpotify.preferences(app);
            boolean hasLegacy = false;
            for (String key : LEGACY_KEYS) {
                if (prefs.contains(key)) {
                    hasLegacy = true;
                    break;
                }
            }
            if (!hasLegacy) {
                return;
            }
            if (!loadedFromFile) {
                journal.load(prefs.getString("journal", ""));
                if (prefs.contains("routing_report")) {
                    routingReport.load(prefs.getString("routing_report", ""));
                    hasRoutingReport = true;
                }
                if (prefs.contains("attempt_report")) {
                    attemptReport = new ProtectedLogText.ReportBuffer();
                    attemptReport.load(prefs.getString("attempt_report", ""));
                }
                if (prefs.contains("previous_attempt_report")) {
                    previousAttemptReport = new ProtectedLogText.ReportBuffer();
                    previousAttemptReport.load(prefs.getString("previous_attempt_report", ""));
                }
                attemptKey = prefs.getString("attempt_key", "");
                previousAttemptKey = prefs.getString("previous_attempt_key", "");
                reportStarted = prefs.getBoolean("report_started", false);
                routeStarted = prefs.getBoolean("route_started", false);
                if (prefs.contains("last_crash")) {
                    lastCrash = prefs.getString("last_crash", null);
                }
                if (prefs.contains("last_crash_build")) {
                    lastCrashBuild = prefs.getString("last_crash_build", null);
                }
                if (prefs.contains("last_queue_swipe")) {
                    lastQueueSwipe = prefs.getString("last_queue_swipe", null);
                }
                if (prefs.contains("status")) {
                    lastStatus = prefs.getString("status", null);
                }
                if (prefs.contains("last_seek")) {
                    lastSeek = prefs.getString("last_seek", null);
                }
                if (prefs.contains("last_seek_result")) {
                    lastSeekResult = prefs.getString("last_seek_result", null);
                }
                if (prefs.contains("last_crypto_validation")) {
                    lastCryptoValidation = prefs.getString("last_crypto_validation", null);
                }
                if (prefs.contains("last_native_comparison")) {
                    lastNativeComparison = prefs.getString("last_native_comparison", null);
                }
                markDirtyAndSchedule();
            }
            SharedPreferences.Editor editor = prefs.edit();
            for (String key : LEGACY_KEYS) {
                if (prefs.contains(key)) {
                    editor.remove(key);
                }
            }
            editor.apply();
        } catch (Throwable ignored) {
        }
    }

    private static void cancelPendingFlush() {
        ScheduledFuture<?> current = pendingFlush;
        if (current != null) {
            current.cancel(false);
            pendingFlush = null;
        }
    }

    private static void markDirtyAndSchedule() {
        dirty = true;
        generation++;
        final File target = loadedFile;
        if (target == null) {
            return;
        }
        // Records that arrive until the write join it, so steady logging still reaches the file.
        if (pendingFlush != null) {
            return;
        }
        long delay = Math.max(0L, flushDelayMs);
        pendingFlush = WRITER.schedule(new Runnable() {
            @Override
            public void run() {
                writeIfDirty(target);
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    private static JSONObject snapshotJson() throws Exception {
        JSONObject json = new JSONObject();
        if (!journal.isEmpty()) {
            json.put("journal", journal.toString());
        }
        if (hasRoutingReport) {
            json.put("routing_report", routingReport.toString());
        }
        if (attemptReport != null) {
            json.put("attempt_report", attemptReport.toString());
        }
        if (previousAttemptReport != null) {
            json.put("previous_attempt_report", previousAttemptReport.toString());
        }
        if (!attemptKey.isEmpty()) {
            json.put("attempt_key", attemptKey);
        }
        if (!previousAttemptKey.isEmpty()) {
            json.put("previous_attempt_key", previousAttemptKey);
        }
        json.put("report_started", reportStarted);
        json.put("route_started", routeStarted);
        if (lastCrash != null) {
            json.put("last_crash", lastCrash);
        }
        if (lastCrashBuild != null) {
            json.put("last_crash_build", lastCrashBuild);
        }
        if (lastQueueSwipe != null) {
            json.put("last_queue_swipe", lastQueueSwipe);
        }
        if (lastStatus != null) {
            json.put("status", lastStatus);
        }
        if (lastSeek != null) {
            json.put("last_seek", lastSeek);
        }
        if (lastSeekResult != null) {
            json.put("last_seek_result", lastSeekResult);
        }
        if (lastCryptoValidation != null) {
            json.put("last_crypto_validation", lastCryptoValidation);
        }
        if (lastNativeComparison != null) {
            json.put("last_native_comparison", lastNativeComparison);
        }
        return json;
    }

    private static void writeIfDirty(File target) {
        synchronized (WRITE_LOCK) {
            byte[] payload;
            long snapshotGen;
            synchronized (ProtectedDiagnostics.class) {
                pendingFlush = null;
                if (!dirty || !target.equals(loadedFile)) {
                    return;
                }
                snapshotGen = generation;
                try {
                    payload = snapshotJson().toString().getBytes(StandardCharsets.UTF_8);
                } catch (Throwable ignored) {
                    return;
                }
                dirty = false;
            }
            try {
                AtomicFiles.writeBytes(target, payload);
                writeCount.incrementAndGet();
            } catch (Throwable ignored) {
                synchronized (ProtectedDiagnostics.class) {
                    if (target.equals(loadedFile) && generation == snapshotGen) {
                        dirty = true;
                    }
                }
            }
        }
    }

    static void flushNow(Context context) {
        File target;
        synchronized (ProtectedDiagnostics.class) {
            ensureLoaded(context);
            cancelPendingFlush();
            target = loadedFile;
        }
        if (target != null) {
            writeIfDirty(target);
        }
    }

    static synchronized void resetForTest() {
        cancelPendingFlush();
        clearMemoryState();
        loadedFile = null;
        dirty = false;
        generation = 0L;
        flushDelayMs = DEFAULT_FLUSH_DELAY_MS;
        writeCount.set(0);
    }

    private static String formatEntry(String message) {
        return TIMESTAMP_FORMAT.format(new Date()) + " " + message;
    }

    private static void appendRecordLocked(String message, String targetKey) {
        String entry = formatEntry(message);
        journal.append(entry);
        int reportTarget = targetKey == null ? 1 : ProtectedLogText.reportTarget(attemptKey, previousAttemptKey, targetKey);
        if (reportTarget == 1 && reportStarted) {
            if (attemptReport == null) {
                attemptReport = new ProtectedLogText.ReportBuffer();
            }
            attemptReport.append(entry);
        } else if (reportTarget == 2) {
            if (previousAttemptReport == null) {
                previousAttemptReport = new ProtectedLogText.ReportBuffer();
            }
            previousAttemptReport.append(entry);
        }
        if (targetKey == null && routeStarted) {
            routingReport.append(entry);
            hasRoutingReport = true;
        }
        Log.i("SpotifyProtected", entry);
    }

    public static synchronized void record(Context context, String str) {
        recordFor(context, str, null);
    }

    static synchronized void recordFor(Context context, String str, String str2) {
        try {
            ensureLoaded(context);
            appendRecordLocked(str, str2);
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void begin(Context context, String str, long j) {
        try {
            ensureLoaded(context);
            if (attemptReport != null) {
                previousAttemptReport = attemptReport;
            } else {
                previousAttemptReport = new ProtectedLogText.ReportBuffer();
            }
            previousAttemptKey = attemptKey;
            attemptKey = str + "/" + j;
            String routingText = hasRoutingReport ? routingReport.toString() : "Unavailable";
            attemptReport = new ProtectedLogText.ReportBuffer();
            attemptReport.load("Attempt track=" + str + " token=" + j + " build=" + RELEASE + "\nRouting before native\n" + routingText);
            reportStarted = true;
            routeStarted = false;
            lastNativeComparison = null;
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void comparison(Context context, String str, String str2, String str3) {
        try {
            ensureLoaded(context);
            appendRecordLocked(str2, str);
            if (str.equals(attemptKey)) {
                lastNativeComparison = str3;
            }
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void routing(Context context) {
        try {
            ensureLoaded(context);
            routingReport.clear();
            hasRoutingReport = true;
            routeStarted = true;
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void recordStatus(Context context, String status) {
        try {
            ensureLoaded(context);
            appendRecordLocked(status, null);
            lastStatus = status;
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized String lastStatus(Context context) {
        try {
            ensureLoaded(context);
            return lastStatus != null ? lastStatus : "";
        } catch (Throwable unused) {
            return "";
        }
    }

    static synchronized void recordQueueSwipe(Context context, String value) {
        try {
            ensureLoaded(context);
            lastQueueSwipe = value;
            appendRecordLocked("Queue swipe " + value, null);
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void setSeek(Context context, String seek, String result) {
        try {
            ensureLoaded(context);
            lastSeek = seek;
            lastSeekResult = result;
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void setSeekResult(Context context, String result) {
        try {
            ensureLoaded(context);
            lastSeekResult = result;
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void setCryptoValidation(Context context, String validation) {
        try {
            ensureLoaded(context);
            lastCryptoValidation = validation;
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static synchronized void setNativeComparison(Context context, String comparison) {
        try {
            ensureLoaded(context);
            lastNativeComparison = comparison;
            markDirtyAndSchedule();
        } catch (Throwable unused) {
        }
    }

    static void recordCrash(Context context, String header, Throwable th) {
        File target;
        synchronized (ProtectedDiagnostics.class) {
            try {
                ensureLoaded(context);
                String trace = ProtectedLogText.failure(th);
                appendRecordLocked(header + "\n" + trace, null);
                lastCrashBuild = RELEASE;
                lastCrash = trace;
                dirty = true;
                generation++;
                cancelPendingFlush();
                target = loadedFile;
            } catch (Throwable unused) {
                return;
            }
        }
        if (target != null) {
            writeIfDirty(target);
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

    static synchronized String preview(Context context) {
        ensureLoaded(context);
        return journal.isEmpty() ? "No detailed logs yet. Replay the failing track after installing this update." : journal.tail(14);
    }

    static synchronized String export(Context context) {
        ensureLoaded(context);
        boolean enabled = ProtectedSpotify.preferences(context).getBoolean("enabled", true);
        String currentAttempt = attemptReport != null
            ? attemptReport.toString()
            : ProtectedLogText.concise(journal.isEmpty() ? "No detailed logs yet." : journal.toString());
        String previousAttempt = previousAttemptReport != null ? previousAttemptReport.toString() : "None";
        return "Spotishit native protected logs " + RELEASE
            + "\nAndroid API=" + Build.VERSION.SDK_INT + " manufacturer=" + Build.MANUFACTURER + " model=" + Build.MODEL
            + "\nNative route enabled=" + enabled
            + "\nLast crash=" + (lastCrash != null ? lastCrash : "None recorded")
            + "\nLast queue swipe=" + (lastQueueSwipe != null ? lastQueueSwipe : "No swipe recorded")
            + "\nLast status=" + (lastStatus != null ? lastStatus : "No attempt")
            + "\nLast seek=" + (lastSeek != null ? lastSeek : "No seek")
            + "\nLast seek result=" + (lastSeekResult != null ? lastSeekResult : "No seek result")
            + "\nLast protected validation=" + (lastCryptoValidation != null ? lastCryptoValidation : "No validation yet")
            + "\nLast independent comparison=" + (lastNativeComparison != null ? lastNativeComparison : "No independent comparison yet")
            + "\nCoverage: app commands, source stages, DRM status, CENC metadata, encrypted-data comparison, codec formats/metrics/timestamps, player and AudioTrack state."
            + "\nUnavailable: secret key material, decoded audio, credential/license bodies, and decoder-process logcat warnings restricted by Android."
            + "\n\nCurrent attempt report\n" + currentAttempt
            + "\n\nPrevious attempt report\n" + previousAttempt;
    }

    static synchronized void clear(Context context) {
        ensureLoaded(context);
        journal.clear();
        lastCrash = null;
        lastQueueSwipe = null;
        lastSeek = null;
        lastSeekResult = null;
        attemptReport = null;
        previousAttemptReport = null;
        lastCryptoValidation = null;
        lastNativeComparison = null;
        routingReport.clear();
        hasRoutingReport = false;
        attemptKey = "";
        previousAttemptKey = "";
        reportStarted = false;
        routeStarted = false;
        appendRecordLocked("Diagnostic history cleared by user", null);
        markDirtyAndSchedule();
    }
}
