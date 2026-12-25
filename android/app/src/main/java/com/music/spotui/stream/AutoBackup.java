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

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.text.format.DateUtils;
import android.util.Log;
import android.view.View;
import com.music.spotui.ui.window.ThisDevice;
import com.music.spotui.update.AppNotice;
import com.music.spotui.update.AppNoticeKind;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Keeps a settings backup up to date in a file the listener chose once with the system file
 * picker. The file can live in any document provider that grants lasting access, for example
 * Google Drive, a cloud storage app or the phone's own storage, so no account sign-in is needed
 * here. A daily job writes the backup again when the settings changed, and at least once a week.
 */
public final class AutoBackup {
    private AutoBackup() {}

    private static final String TAG = "SpotishitBackup";
    static final String PREFS = "spotishit_auto_backup";
    static final String FILE_NAME = "spotishit-settings-auto.json";
    private static final int JOB_ID = 0x5E1EA7;
    static final long REFRESH_MS = TimeUnit.DAYS.toMillis(7);

    /** The outcome of one write. */
    public enum Result { SAVED, UNCHANGED, NO_ACCESS, MISSING, FAILED, OFF }

    /** Called on the main thread after the location or the last backup changes. */
    public interface Listener { void changed(); }

    private static volatile Listener listener;
    private static volatile boolean running;

    /** Tells [value] about changes while [row] is on screen. A page that was closed is not held. */
    static void listen(View row, Listener value) {
        if (row.isAttachedToWindow()) listener = value;
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { listener = value; }
            @Override public void onViewDetachedFromWindow(View view) { if (listener == value) listener = null; }
        });
    }

    static SharedPreferences prefs(Context c) { return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    /** The chosen file, or null when automatic backups are off. */
    static Uri target(Context c) {
        String value = prefs(c).getString("uri", null);
        return value == null || value.isEmpty() ? null : Uri.parse(value);
    }

    static boolean enabled(Context c) { return target(c) != null; }

    static boolean running() { return running; }

    /** The file name as the provider shows it, with the provider's name when it is known. */
    static String place(Context c) {
        String name = prefs(c).getString("name", "");
        String where = prefs(c).getString("where", "");
        if (name.isEmpty()) name = FILE_NAME;
        return where.isEmpty() ? name : name + " · " + where;
    }

    /** A short sentence about the last backup, for the settings page. */
    static String status(Context c) {
        SharedPreferences p = prefs(c);
        if (running) return Lang.t("Backing up…");
        String error = p.getString("error", "");
        long last = p.getLong("last", 0L);
        if (!error.isEmpty()) return Lang.t(error);
        if (last <= 0L) return Lang.t("No backup yet");
        return Lang.format("Last saved {}", when(c, last));
    }

    static String when(Context c, long time) {
        int flags = DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH;
        if (DateUtils.isToday(time)) return Lang.format("today at {}", DateUtils.formatDateTime(c, time, DateUtils.FORMAT_SHOW_TIME));
        return DateUtils.formatDateTime(c, time, flags);
    }

    /**
     * Stores the file the listener picked, keeps lasting read and write access to it, schedules
     * the daily job and writes the first backup at once.
     */
    static void chosen(Context c, Uri uri, int grantFlags) {
        Context app = c.getApplicationContext();
        int flags = grantFlags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            app.getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (Throwable error) {
            Log.w(TAG, "lasting access refused: " + error.getClass().getSimpleName());
            AppNotice.show(app, Lang.t("Can't back up to this place"), AppNoticeKind.WARNING);
            return;
        }
        Uri old = target(app);
        if (old != null && !old.equals(uri)) release(app, old);
        String[] names = describe(app, uri);
        prefs(app).edit().putString("uri", uri.toString()).putString("name", names[0]).putString("where", names[1])
                .remove("hash").remove("last").remove("error").apply();
        schedule(app);
        runNow(app, true);
    }

    /** Turns automatic backups off and gives the file access back. The file itself is kept. */
    static void stop(Context c) {
        Context app = c.getApplicationContext();
        Uri uri = target(app);
        if (uri != null) release(app, uri);
        prefs(app).edit().clear().apply();
        schedule(app);
        notifyListener();
    }

    private static void release(Context app, Uri uri) {
        try {
            app.getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Throwable ignored) {
            // The permission may already be gone, for example after the file was removed.
        }
    }

    private static String[] describe(Context app, Uri uri) {
        String name = "";
        try (Cursor cursor = app.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = String.valueOf(cursor.getString(0));
        } catch (Throwable ignored) {
            // Some providers do not answer queries; the default file name is shown instead.
        }
        String where = "";
        String authority = uri.getAuthority() == null ? "" : uri.getAuthority();
        try {
            android.content.pm.ProviderInfo info = app.getPackageManager().resolveContentProvider(authority, 0);
            if (info != null) where = String.valueOf(info.applicationInfo.loadLabel(app.getPackageManager()));
        } catch (Throwable ignored) {
            // The provider's label is optional.
        }
        if (authority.startsWith("com.android.externalstorage") || authority.startsWith("com.android.providers.downloads")) where = ThisDevice.name();
        return new String[]{name == null || "null".equals(name) ? "" : name, where};
    }

    /** Schedules the daily job while a file is chosen, and cancels it otherwise. */
    public static void schedule(Context c) {
        Context app = c.getApplicationContext();
        JobScheduler scheduler = app.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        if (!enabled(app)) { scheduler.cancel(JOB_ID); return; }
        if (scheduler.getPendingJob(JOB_ID) != null) return;
        JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(app, AutoBackupJob.class))
                .setPeriodic(TimeUnit.DAYS.toMillis(1), TimeUnit.HOURS.toMillis(6))
                .setRequiresBatteryNotLow(true)
                .setPersisted(true)
                .build();
        try { scheduler.schedule(job); } catch (Throwable error) { Log.w(TAG, "not scheduled: " + error.getMessage()); }
    }

    /** Writes a backup on a background thread. With {@code announce} a failure is shown in the notice pill. */
    static void runNow(Context c, boolean announce) {
        Context app = c.getApplicationContext();
        if (running) return;
        running = true;
        notifyListener();
        new Thread(() -> {
            Result result;
            try { result = write(app, true); } finally { running = false; }
            Result done = result;
            if (announce) {
                switch (done) {
                    case NO_ACCESS: case MISSING: AppNotice.show(app, Lang.t("Can't reach the backup file"), AppNoticeKind.ERROR, 4_000L); break;
                    case FAILED: AppNotice.show(app, Lang.t("Couldn't back up your settings"), AppNoticeKind.ERROR, 4_000L); break;
                    default: break;
                }
            }
            notifyListener();
        }, "spotishit-backup").start();
    }

    private static void notifyListener() {
        new Handler(Looper.getMainLooper()).post(() -> { Listener l = listener; if (l != null) l.changed(); });
    }

    /**
     * Writes the backup to the chosen file. Unless {@code force} is set, nothing is written when
     * the settings are the same as in the last backup and that backup is less than a week old.
     */
    static synchronized Result write(Context c, boolean force) {
        Context app = c.getApplicationContext();
        Uri uri = target(app);
        if (uri == null) return Result.OFF;
        SharedPreferences p = prefs(app);
        String json;
        String hash;
        try {
            json = Backup.export(app);
            hash = fingerprint(new JSONObject(json).getJSONObject("files"));
        } catch (Throwable error) {
            Log.w(TAG, "export failed: " + error.getClass().getSimpleName());
            p.edit().putString("error", "Couldn't read your settings").apply();
            return Result.FAILED;
        }
        long now = System.currentTimeMillis();
        if (!force && !due(now, p.getLong("last", 0L), p.getString("hash", ""), hash)) return Result.UNCHANGED;
        if (!hasAccess(app, uri)) {
            p.edit().putString("error", "Spotishit can't reach the backup file any more. Choose it again.").apply();
            return Result.NO_ACCESS;
        }
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        try {
            writeFully(app.getContentResolver(), uri, bytes);
        } catch (FileNotFoundException | SecurityException error) {
            Log.w(TAG, "backup file unavailable: " + error.getClass().getSimpleName());
            p.edit().putString("error", "Spotishit can't reach the backup file any more. Choose it again.").apply();
            return Result.MISSING;
        } catch (Throwable error) {
            Log.w(TAG, "backup failed: " + error.getClass().getSimpleName());
            p.edit().putString("error", "The last backup didn't finish. Spotishit tries again tomorrow.").apply();
            return Result.FAILED;
        }
        p.edit().putLong("last", now).putString("hash", hash).remove("error").apply();
        Log.i(TAG, "saved " + bytes.length + " bytes");
        return Result.SAVED;
    }

    private static boolean hasAccess(Context app, Uri uri) {
        try {
            for (UriPermission permission : app.getContentResolver().getPersistedUriPermissions()) {
                if (permission.getUri().equals(uri) && permission.isWritePermission()) return true;
            }
        } catch (Throwable ignored) {
            return true;
        }
        return false;
    }

    /**
     * Replaces the file's content. Providers that do not accept the truncating mode are opened
     * for writing and then cut to the new length when their file descriptor allows it.
     */
    static void writeFully(ContentResolver resolver, Uri uri, byte[] bytes) throws Exception {
        ParcelFileDescriptor descriptor;
        try {
            descriptor = resolver.openFileDescriptor(uri, "wt");
        } catch (IllegalArgumentException | UnsupportedOperationException error) {
            descriptor = resolver.openFileDescriptor(uri, "w");
        }
        if (descriptor == null) throw new FileNotFoundException("no descriptor");
        try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor)) {
            out.write(bytes);
            out.flush();
            try { out.getChannel().truncate(bytes.length); } catch (Throwable ignored) { /* Pipes cannot be cut; they receive the whole content. */ }
            try { out.getFD().sync(); } catch (Throwable ignored) { /* Not every descriptor supports sync. */ }
        }
    }

    /** Whether a scheduled run should write: the settings changed, or the last backup is a week old. */
    static boolean due(long now, long last, String lastHash, String hash) {
        if (last <= 0L || lastHash == null || lastHash.isEmpty()) return true;
        if (!lastHash.equals(hash)) return true;
        return now - last >= REFRESH_MS || now < last;
    }

    /** A digest of the settings that does not depend on the order of keys. */
    static String fingerprint(JSONObject files) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(canonical(files).getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder();
        for (byte b : digest.digest()) out.append(String.format("%02x", b & 0xFF));
        return out.toString();
    }

    static String canonical(Object value) throws Exception {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            List<String> keys = new ArrayList<>();
            for (Iterator<String> it = object.keys(); it.hasNext(); ) keys.add(it.next());
            Collections.sort(keys);
            StringBuilder out = new StringBuilder("{");
            for (String key : keys) {
                if (out.length() > 1) out.append(',');
                out.append(JSONObject.quote(key)).append(':').append(canonical(object.get(key)));
            }
            return out.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            List<String> items = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) items.add(canonical(array.get(i)));
            // String sets come from SharedPreferences in no fixed order.
            Collections.sort(items);
            return "[" + String.join(",", items) + "]";
        }
        if (value instanceof String) return JSONObject.quote((String) value);
        return String.valueOf(value);
    }
}
