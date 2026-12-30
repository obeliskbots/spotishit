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

import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import com.music.spotui.threads.Workers;
import com.music.spotui.ui.components.Haptics;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Arrays;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import kotlin.Pair;

/** Framework component for music folder. */
public final class MusicFolder {
    /** Log tag for in-place replacements, journal recovery and duplicate resolution. */
    static final String REPAIR_LOG = "SpotishitRepair";
    /** Preference key prefix for the journal entry written before an in-place replacement. */
    static final String JOURNAL = "retag:";
    /** Folder under the app's private files directory that holds original-content backups. */
    private static final String BACKUP_DIR = "retag-backup";
    private static volatile Context app;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Workers.single("Spotishit-music-folder");

    private MusicFolder() { }

    public static void init(Context context) { app = context.getApplicationContext(); DownloadMetadata.install(app); DownloadRecognition.ensureStarted(app); }

    public static boolean validStoredFile(File source) {
        Context context = app;
        if (context == null) { return false; }
        try {
            File file = source.getCanonicalFile();
            if (!file.isFile() || file.length() <= 0 || !file.canRead()) { return false; }
            File music = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC).getCanonicalFile();
            if (DownloadRecognition.isAppPrivatePath(context, file)) { return true; }
            if (!file.toPath().startsWith(music.toPath())) { return false; }
            String uri = preferences(context).getString("public:" + file, "");
            if (uri.startsWith("content://media/")) {
                try (Cursor cursor = context.getContentResolver().query(Uri.parse(uri), new String[]{"_data", "_size"}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst() && file.equals(new File(cursor.getString(0)).getCanonicalFile())
                            && cursor.getLong(1) == file.length() && file.canRead()) {
                        return true;
                    }
                }
            }
            return DownloadRecognition.isInManagedPublicFolder(context, file);
        } catch (Exception ignored) { return false; }
    }

    private static SharedPreferences preferences(Context context) { return context.getSharedPreferences("spotishit_music_folder", 0); }

    static boolean validFolder(String name) {
        return name != null && !name.isEmpty() && name.length() <= 80 && !name.equals(".") && !name.equals("..")
                && name.matches("[^/\\\\:*?\"<>|\\p{Cntrl}]+");
    }

    static String folder(Context context) {
        String name = preferences(context).getString("folder", "Spotishit");
        return "Music/" + (validFolder(name) ? name : "Spotishit") + "/";
    }

    static String extension(File source) {
        String name = source.getName().toLowerCase(Locale.ROOT);
        for (String extension : new String[]{".mp3", ".m4a", ".flac", ".ogg", ".opus", ".wav", ".aac", ".mp4"}) {
            if (name.endsWith(extension)) { return extension; }
        }
        return null;
    }

    static String filename(SongsModel song, File source) throws Exception {
        return filename(song, source, null);
    }

    static String filename(SongsModel song, File source, File hint) throws Exception {
        String extension = extension(source);
        if (extension == null && hint != null) { extension = extension(hint); }
        if (extension == null) { throw new IOException("Unsupported audio file"); }
        String title = song.getTitle();
        String artist = song.getSinger();
        String id = String.valueOf(song.getId());
        String stem = (title + (artist.isEmpty() ? "" : " - " + artist)).replaceAll("[/\\\\:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (stem.isEmpty() || stem.equals(".") || stem.equals("..")) { stem = "Track"; }
        // A character of two parts, such as an emoji, is not cut in half: cards refuse such a name.
        if (stem.length() > 70) { stem = stem.substring(0, Character.isHighSurrogate(stem.charAt(69)) ? 69 : 70); }
        return stem + " [" + id.replaceAll("[^A-Za-z0-9_-]", "_") + "]" + extension;
    }

    private static final class Saved {
        final File file;
        final Uri uri;
        final boolean created;
        Saved(File file, Uri uri, boolean created) { this.file = file; this.uri = uri; this.created = created; }
    }

    public static File directory(Context context) throws IOException {
        return new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                folder(context).substring(6)).getCanonicalFile();
    }

    private static byte[] digest(File source) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream input = new FileInputStream(source)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) { digest.update(buffer, 0, count); }
        }
        return digest.digest();
    }

    private static File mediaFile(Context context, Uri uri, long bytes) throws Exception {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{"_data", "_size"}, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst() || cursor.getLong(1) != bytes) { throw new IOException("Saved music is missing"); }
            File file = new File(cursor.getString(0)).getCanonicalFile();
            if (!directory(context).equals(file.getParentFile()) || !file.isFile() || !file.canRead() || file.length() != bytes) {
                throw new IOException("Saved music cannot be opened");
            }
            return file;
        }
    }

    private static Saved store(Context context, SongsModel song, File source, File hint) throws Exception {
        if (!source.isFile() || source.length() <= 0) { throw new IOException("Saved audio is missing"); }
        if (directory(context).equals(source.getCanonicalFile().getParentFile())) { return new Saved(source.getCanonicalFile(), null, false); }
        String name = filename(song, source, hint);
        String path = folder(context);
        long bytes = source.length();
        long modified = source.lastModified();
        String key = "export:" + source.getCanonicalPath();
        SharedPreferences prefs = preferences(context);
        ContentResolver resolver = context.getContentResolver();
        String previous = prefs.getString("saved:" + song.getId(), prefs.getString(key, ""));
        if (!previous.isEmpty()) {
            try {
                Uri uri = Uri.parse(previous);
                File file = mediaFile(context, uri, bytes);
                if (extension(file).equals(extension(new File(name))) && Arrays.equals(digest(source), digest(file))) { return new Saved(file, uri, false); }
            } catch (Exception ignored) { }
        }
        if (PublicFiles.getDirect()) { return storeDirect(context, source, path, name, bytes, modified); }
        ContentValues values = new ContentValues();
        values.put(MediaStore.Audio.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Audio.Media.RELATIVE_PATH, path);
        values.put(MediaStore.Audio.Media.TITLE, song.getTitle());
        values.put(MediaStore.Audio.Media.ARTIST, song.getSinger());
        values.put(MediaStore.Audio.Media.ALBUM, song.getAlbum());
        String extension = extension(new File(name));
        String mime = ".mp3".equals(extension) ? "audio/mpeg" : ".flac".equals(extension) ? "audio/flac"
                : ".wav".equals(extension) ? "audio/wav" : ".aac".equals(extension) ? "audio/aac"
                : ".ogg".equals(extension) || ".opus".equals(extension) ? "audio/ogg" : "audio/mp4";
        values.put(MediaStore.Audio.Media.MIME_TYPE, mime);
        values.put(MediaStore.Audio.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(table(), values);
        if (uri == null) { throw new IOException("Music folder is unavailable"); }
        try {
            long copied = 0;
            try (FileInputStream input = new FileInputStream(source); OutputStream output = resolver.openOutputStream(uri, "w")) {
                if (output == null) { throw new IOException("Music folder is not writable"); }
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) { output.write(buffer, 0, count); copied += count; }
                output.flush();
            }
            if (copied != bytes || source.length() != bytes || source.lastModified() != modified) { throw new IOException("Saved audio changed during export"); }
            values.clear();
            values.put(MediaStore.Audio.Media.IS_PENDING, 0);
            if (resolver.update(uri, values, null, null) != 1) { throw new IOException("Music folder could not publish the file"); }
            File file = mediaFile(context, uri, bytes);
            if (!Arrays.equals(digest(source), digest(file))) { throw new IOException("Saved music bytes do not match"); }
            return new Saved(file, uri, true);
        } catch (Exception error) {
            try { resolver.delete(uri, null, null); }
            catch (Exception cleanup) { Log.w("SpotishitDownloads", "pending export cleanup failed " + cleanup.getClass().getSimpleName()); }
            throw error;
        }
    }

    /** {@link #store} on Android 8 and 9, where the app writes the file into the public folder itself. */
    private static Saved storeDirect(Context context, File source, String path, String name, long bytes, long modified) throws Exception {
        Uri uri = PublicFiles.create(context, path, name, output -> {
            try (FileInputStream input = new FileInputStream(source)) {
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) != -1) { output.write(buffer, 0, count); }
            }
        });
        try {
            if (source.length() != bytes || source.lastModified() != modified) { throw new IOException("Saved audio changed during export"); }
            File file = mediaFile(context, uri, bytes);
            if (!Arrays.equals(digest(source), digest(file))) { throw new IOException("Saved music bytes do not match"); }
            return new Saved(file, uri, true);
        } catch (Exception error) {
            try { PublicFiles.delete(context, uri); }
            catch (Exception cleanup) { Log.w("SpotishitDownloads", "export cleanup failed " + cleanup.getClass().getSimpleName()); }
            throw error;
        }
    }

    /** The library's table of songs in the phone's shared storage, which has another name before Android 10. */
    private static Uri table() {
        return MediaStore.Audio.Media.getContentUri(PublicFiles.getDirect() ? "external" : MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    private static void index(Context context, SongsModel song, File file) throws Exception {
        DownloadCacheKt.addDownload(context, song, file.getAbsolutePath());
        String error = DownloadCacheKt.downloadSaveError(context);
        String path = DownloadCacheKt.downloadedPathForQuery(context, song.getUrl());
        if (error != null && !error.isEmpty() || !file.getAbsolutePath().equals(path)) { throw new IOException("Download index was not saved"); }
    }

    private static void removeOwned(Context context, File source, File saved) {
        if (source == null) { return; }
        try {
            File file = source.getCanonicalFile();
            if (file.equals(saved.getCanonicalFile()) || !file.exists()) { return; }
            String uri = preferences(context).getString("public:" + file, "");
            if (!uri.isEmpty()) { PublicFiles.delete(context, Uri.parse(uri)); return; }
            File[] roots = {context.getFilesDir(), context.getCacheDir(), context.getExternalFilesDir(null)};
            for (File root : roots) {
                if (root != null && file.toPath().startsWith(root.getCanonicalFile().toPath())) {
                    if (!file.delete()) { Log.w("SpotishitDownloads", "saved music retained; private copy cleanup failed"); }
                    return;
                }
            }
        } catch (Exception error) { Log.w("SpotishitDownloads", "saved music retained; old file cleanup failed " + error.getClass().getSimpleName()); }
    }

    /** Removes [previous], a song's earlier file, after its new one was saved in the chosen folder. */
    static void removeReplaced(Context context, File previous) {
        removeOwned(context, previous, new File(""));
        if (previous.exists()) { DownloadRecognition.deleteReplacedFile(context, previous); }
    }

    /** Whether [file] is a file directly inside the managed music folder. */
    static boolean inFolder(Context context, File file) {
        try { return file != null && directory(context).equals(file.getCanonicalFile().getParentFile()); }
        catch (Exception ignored) { return false; }
    }

    /** The path a MediaStore row reports, canonicalized, or null when the row is missing. */
    private static File rowPath(Context context, Uri uri) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{"_data"}, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst() || cursor.getString(0) == null) { return null; }
            return new File(cursor.getString(0)).getCanonicalFile();
        } catch (Exception ignored) { return null; }
    }

    /**
     * The MediaStore row that backs a managed file, or null when there is none. The reference
     * saved under `public:` is used when it still points at the file; otherwise the row is looked
     * up by path and recorded so that later calls use it.
     */
    static Uri registeredUri(Context context, File file) {
        try {
            File canonical = file.getCanonicalFile();
            SharedPreferences prefs = preferences(context);
            String key = "public:" + canonical.getPath();
            String stored = prefs.getString(key, "");
            if (stored.startsWith("content://media/")) {
                Uri uri = Uri.parse(stored);
                if (canonical.equals(rowPath(context, uri))) { return uri; }
            }
            Uri table = table();
            try (Cursor cursor = context.getContentResolver().query(table, new String[]{"_id", "_data"}, "_data = ?", new String[]{canonical.getPath()}, null)) {
                if (cursor == null || !cursor.moveToFirst()) { return null; }
                if (!canonical.equals(new File(cursor.getString(1)).getCanonicalFile())) { return null; }
                Uri uri = ContentUris.withAppendedId(table, cursor.getLong(0));
                return prefs.edit().putString(key, uri.toString()).commit() ? uri : null;
            }
        } catch (Exception ignored) { return null; }
    }

    private static long durationOf(File file) {
        try { return DownloadMetadata.duration(file); }
        catch (Exception ignored) { return -1L; }
    }

    /** Copies [source] to [destination] and syncs the destination to storage. */
    private static void copyTo(File source, File destination) throws Exception {
        try (FileInputStream input = new FileInputStream(source); FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) { output.write(buffer, 0, count); }
            output.flush();
            output.getFD().sync();
        }
    }

    /** Writes the bytes of [source] into [target] through its row [uri], truncating the previous content. */
    private static void writeRow(Context context, Uri uri, File target, File source) throws IOException {
        try (FileInputStream input = new FileInputStream(source); OutputStream output = context.getContentResolver().openOutputStream(uri, "wt")) {
            if (output == null) { throw new IOException("Music folder is not writable"); }
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) { output.write(buffer, 0, count); }
            output.flush();
        }
        // Before Android 10 the library does not notice that a file was written through its row.
        if (PublicFiles.getDirect()) { PublicFiles.scan(context, target); }
    }

    /**
     * Polls the MediaStore row until it reports [target] with [bytes] bytes. Returns the reported
     * size, or -1 when the row does not agree within about five seconds.
     */
    private static long awaitRowSize(Context context, Uri uri, File target, long bytes) throws InterruptedException {
        for (int attempt = 0; attempt < 20; attempt++) {
            try (Cursor cursor = context.getContentResolver().query(uri, new String[]{"_data", "_size"}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst() && target.equals(new File(cursor.getString(0)).getCanonicalFile())
                        && cursor.getLong(1) == bytes) {
                    return bytes;
                }
            } catch (Exception ignored) { }
            Thread.sleep(250L);
        }
        return -1L;
    }

    /** Writes the original bytes back and reports whether the file now matches them. */
    private static boolean restoreOriginal(Context context, Uri uri, File target, File backup, byte[] originalDigest, long originalBytes, String journalKey) {
        try {
            writeRow(context, uri, target, backup);
            if (target.length() == originalBytes && Arrays.equals(digest(target), originalDigest)) {
                preferences(context).edit().remove(journalKey).commit();
                backup.delete();
                Log.w(REPAIR_LOG, "saved music restored after a failed update name=" + target.getName());
                return true;
            }
        } catch (Exception error) {
            Log.w(REPAIR_LOG, "saved music restore failed " + error.getClass().getSimpleName());
        }
        Log.w(REPAIR_LOG, "saved music restore incomplete; backup kept name=" + target.getName() + " backup=" + backup);
        return false;
    }

    /**
     * Replaces the bytes of a managed file with [source] prepared for saving (tags, artwork and
     * lyrics), keeping the same MediaStore row and path. Before the row is written, the original
     * bytes are copied to a backup and a journal entry is stored, so an interrupted replacement can
     * be completed or rolled back on the next start. The new content is accepted only when the
     * row and the file report the expected size, the digest matches and the duration is within
     * tolerance. Otherwise the original is written back and verified. The managed file is never
     * removed by this method.
     *
     * The caller prepares the content before taking the MusicFolder lock, so FFmpeg and lyric work never
     * hold the lock; this method runs with the lock held and only moves bytes and records state.
     *
     * @param source the file whose duration the replacement is compared against
     * @param prepared the content produced by the tag step, with its status
     * @param requireTags when true, content whose tags were not written is not stored
     * @return the status of the tag step: TAGGED when the file was replaced with tagged content,
     *         otherwise the status that explains why nothing was written
     */
    private static DownloadMetadata.Prepared.Status replaceInPlace(Context context, SongsModel song, File target, File source,
                                                                   DownloadMetadata.Prepared prepared, boolean requireTags) throws Exception {
        Uri uri = registeredUri(context, target);
        if (uri == null) { throw new IOException("Saved music is not registered"); }
        File content = prepared.file;
        if (content.getCanonicalFile().equals(target)) {
            Log.i(REPAIR_LOG, "saved music unchanged name=" + target.getName() + " status=" + prepared.status);
            return prepared.status == DownloadMetadata.Prepared.Status.TAGGED ? DownloadMetadata.Prepared.Status.KEPT : prepared.status;
        }
        if (requireTags && !prepared.tagged() && prepared.status != DownloadMetadata.Prepared.Status.PARTLY) {
            Log.i(REPAIR_LOG, "saved music kept as it was; tags not written status=" + prepared.status + " name=" + target.getName());
            return prepared.status;
        }
        if (!content.isFile() || content.length() <= 0) { throw new IOException("Prepared audio is missing"); }
        if (!RepairRules.sameContainer(target.getName(), content.getName())) { throw new IOException("Prepared audio changes format"); }
        long originalDuration = durationOf(source);
        long expectedBytes = content.length();
        byte[] expectedDigest = digest(content);
        byte[] originalDigest = digest(target);
        long originalBytes = target.length();
        String journalKey = JOURNAL + target.getPath();
        File directory = new File(context.getFilesDir(), BACKUP_DIR);
        if (!directory.isDirectory() && !directory.mkdirs()) { throw new IOException("Backup folder is unavailable"); }
        File backup = File.createTempFile("retag-", ".bak", directory);
        try {
            copyTo(target, backup);
            if (backup.length() != originalBytes || !Arrays.equals(digest(backup), originalDigest)) { throw new IOException("Backup did not verify"); }
            String journal = RepairRules.journal(backup.getAbsolutePath(), Base64.encodeToString(expectedDigest, Base64.NO_WRAP),
                    expectedBytes, Base64.encodeToString(originalDigest, Base64.NO_WRAP), originalBytes, prepared.tagged());
            if (!preferences(context).edit().putString(journalKey, journal).commit()) { throw new IOException("Replacement journal was not saved"); }
            try {
                writeRow(context, uri, target, content);
                long rowBytes = awaitRowSize(context, uri, target, expectedBytes);
                boolean bytesMatch = Arrays.equals(expectedDigest, digest(target));
                if (!RepairRules.replacementVerified(expectedBytes, bytesMatch, rowBytes, target.length(), originalDuration, durationOf(target))) {
                    throw new IOException("Replacement did not verify");
                }
            } catch (Exception error) {
                restoreOriginal(context, uri, target, backup, originalDigest, originalBytes, journalKey);
                throw error;
            }
            index(context, song, target);
            if (prepared.tagged()) { DownloadMetadata.saved(context, target); }
            preferences(context).edit().remove(journalKey).commit();
            Log.i(REPAIR_LOG, "saved music replaced in place name=" + target.getName() + " bytes=" + expectedBytes
                    + " previousBytes=" + originalBytes + " tagged=" + prepared.tagged());
            return prepared.status;
        } finally {
            if (!preferences(context).contains(journalKey)) { backup.delete(); }
        }
    }

    /** Maps a tag-step status to the outcome recorded by the repair pass. */
    private static String outcomeLabel(DownloadMetadata.Prepared.Status status) {
        switch (status) {
            case TAGGED: return RepairRules.TAGGED;
            case TIMED_OUT:
            case PARTLY: return RepairRules.TIMED_OUT;
            case FAILED: return RepairRules.FAILED;
            default: return RepairRules.UNCHANGED;
        }
    }

    /**
     * Tags one managed file in place. Returns the outcome label: "tagged" when the file was replaced
     * with tagged content, "timed out" when FFmpeg hit its time limit or the catalog did not answer
     * (the file may be retried on a later start), "failed" when the tag step failed for another reason,
     * and "unchanged" when there was nothing to add. An exception while replacing the file is
     * logged and reported as "failed" with the exception name. FFmpeg runs outside the lock.
     */
    static String retag(Context context, SongsModel song, File file) {
        init(context);
        DownloadMetadata.Prepared prepared = null;
        File canonical = null;
        try {
            canonical = file.getCanonicalFile();
            prepared = LyricsEmbed.prepare(context, song, canonical, null);
            DownloadMetadata.Prepared.Status status;
            synchronized (MusicFolder.class) {
                status = replaceInPlace(context, song, canonical, canonical, prepared, true);
            }
            return outcomeLabel(status);
        } catch (Throwable error) {
            Log.w(REPAIR_LOG, "saved music kept as it was; tag update failed " + error.getClass().getSimpleName());
            return "failed " + error.getClass().getSimpleName();
        } finally {
            discard(prepared, canonical);
        }
    }

    /** Deletes the temporary content produced by the tag step, unless it is the file itself or the source. */
    private static void discard(DownloadMetadata.Prepared prepared, File origin) {
        if (prepared == null || prepared.file == null || prepared.file.equals(origin)) { return; }
        if (prepared.file.exists() && !prepared.file.delete()) {
            Log.w("SpotishitDownloads", "temporary tagged copy could not be deleted");
        }
    }

    /**
     * Completes or rolls back in-place replacements that were interrupted before they finished.
     * Each journal entry is resolved by digest: when the file holds the new content, the index and
     * tag stamp are updated; when it holds the original content, the backup is discarded; when the
     * original can be read from the backup, it is written back and verified. A file that matches
     * neither state keeps its journal entry and backup for inspection. Backups without any
     * journal entry were left by a process that ended before the replacement began, and are deleted.
     */
    static synchronized void recoverRetags(Context context) {
        init(context);
        SharedPreferences prefs = preferences(context);
        List<String> keys = new ArrayList<>();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(JOURNAL)) { keys.add(key); }
        }
        if (keys.isEmpty()) {
            File[] left = new File(context.getFilesDir(), BACKUP_DIR).listFiles();
            if (left != null) { for (File backup : left) { backup.delete(); } }
        }
        for (String key : keys) {
            File target = new File(key.substring(JOURNAL.length()));
            String[] parts = RepairRules.parseJournal(prefs.getString(key, null));
            if (parts == null) {
                Log.w(REPAIR_LOG, "retag journal malformed; kept name=" + target.getName());
                continue;
            }
            try {
                File backup = new File(parts[0]);
                byte[] expected = Base64.decode(parts[1], Base64.NO_WRAP);
                long expectedBytes = Long.parseLong(parts[2]);
                byte[] original = Base64.decode(parts[3], Base64.NO_WRAP);
                long originalBytes = Long.parseLong(parts[4]);
                boolean tagged = "1".equals(parts[5]);
                if (target.isFile() && target.length() == expectedBytes && Arrays.equals(digest(target), expected)) {
                    SongsModel song = songForPath(context, target);
                    if (song != null) {
                        index(context, song, target);
                        if (tagged) { DownloadMetadata.saved(context, target); }
                    }
                    prefs.edit().remove(key).commit();
                    backup.delete();
                    Log.i(REPAIR_LOG, "saved music replacement completed after restart name=" + target.getName());
                } else if (target.isFile() && target.length() == originalBytes && Arrays.equals(digest(target), original)) {
                    prefs.edit().remove(key).commit();
                    backup.delete();
                    Log.i(REPAIR_LOG, "saved music replacement was not applied; original kept name=" + target.getName());
                } else if (target.isFile() && backup.isFile() && backup.length() == originalBytes && Arrays.equals(digest(backup), original)) {
                    Uri uri = registeredUri(context, target);
                    if (uri == null) {
                        Log.w(REPAIR_LOG, "saved music restore deferred; file not registered name=" + target.getName());
                        continue;
                    }
                    restoreOriginal(context, uri, target, backup, original, originalBytes, key);
                } else {
                    Log.w(REPAIR_LOG, "saved music needs attention; journal and backup kept name=" + target.getName());
                }
            } catch (Exception error) {
                Log.w(REPAIR_LOG, "retag recovery deferred " + error.getClass().getSimpleName() + " name=" + target.getName());
            }
        }
    }

    /** The saved track whose index entry points at [file], or null when none does. */
    private static SongsModel songForPath(Context context, File file) throws Exception {
        for (Pair<SongsModel, String> entry
                : DownloadCacheKt.getDownloadedEntries(context)) {
            if (new File(entry.getSecond()).getCanonicalFile().equals(file.getCanonicalFile())) { return entry.getFirst(); }
        }
        return null;
    }

    /**
     * Resolves a numbered copy such as "Song [id] (1).m4a". The copy is removed only when the
     * base-name file is present, valid and byte-identical, and the index has been pointed at the
     * base-name file and no longer refers to the copy. In every other case nothing is deleted: a
     * numbered copy without a valid base-name file is the only copy, and two files whose bytes
     * differ are both kept.
     *
     * @return a short outcome, recorded and logged by the caller
     */
    static synchronized String resolveDuplicate(Context context, SongsModel song, File numbered) {
        init(context);
        try {
            File copy = numbered.getCanonicalFile();
            if (!inFolder(context, copy)) { return "kept: not in the music folder"; }
            String base = RepairRules.originalName(copy.getName());
            File original = new File(copy.getParentFile(), base == null ? "" : base);
            boolean originalPresent = base != null && original.isFile() && original.length() > 0 && original.canRead();
            boolean identical = originalPresent && original.length() == copy.length()
                    && Arrays.equals(digest(original), digest(copy));
            switch (RepairRules.duplicateAction(copy.getName(), originalPresent, identical)) {
                case NOT_NUMBERED: return "not a numbered copy";
                case ONLY_COPY: return "kept: only copy";
                case DIFFERENT_BYTES: return "kept both: bytes differ";
                default: break;
            }
            File canonical = original.getCanonicalFile();
            Uri originalUri = registeredUri(context, canonical);
            Uri copyUri = registeredUri(context, copy);
            if (originalUri == null || copyUri == null) { return "kept both: not registered"; }
            String indexed = DownloadCacheKt.downloadedPathForQuery(context, song.getUrl());
            if (indexed != null && new File(indexed).getCanonicalFile().equals(copy)) { index(context, song, canonical); }
            for (Pair<SongsModel, String> entry
                    : DownloadCacheKt.getDownloadedEntries(context)) {
                if (new File(entry.getSecond()).getCanonicalFile().equals(copy)) { return "kept: still referenced by the index"; }
            }
            int removed = PublicFiles.delete(context, copyUri);
            if (removed < 1 || copy.exists()) { return "kept: removal not confirmed"; }
            SharedPreferences prefs = preferences(context);
            SharedPreferences.Editor edit = prefs.edit().remove("public:" + copy.getPath());
            String savedKey = "saved:" + song.getId();
            if (copyUri.toString().equals(prefs.getString(savedKey, ""))) { edit.putString(savedKey, originalUri.toString()); }
            edit.commit();
            Log.i(REPAIR_LOG, "saved music identical copy removed name=" + copy.getName() + " kept=" + canonical.getName());
            return "removed identical copy";
        } catch (Exception error) {
            Log.w(REPAIR_LOG, "saved music duplicate kept; check failed " + error.getClass().getSimpleName());
            return "kept: check failed";
        }
    }

    /**
     * Stores a finished download in the music folder. FFmpeg and lyric work run before the
     * MusicFolder lock is taken, so a download never waits behind a repair pass that is tagging a
     * file. The lock covers only the MediaStore writes, the index and the stamp.
     *
     * The file is saved with the lyrics already stored on the phone. A lyrics lookup can take many
     * seconds, so it runs afterwards on the lyrics thread ({@link LyricsEmbed#later}), which adds
     * the lyrics to the saved file when it finds them.
     */
    public static File commit(Context context, Object model, File source, File fallback) {
        SongsModel song = (SongsModel) model;
        init(context);
        File saved = inFolder(context, source)
                ? commitManaged(context, song, source, fallback)
                : commitPrivate(context, song, source, fallback);
        if (saved != null) LyricsEmbed.later(context, song);
        return saved;
    }

    /**
     * Tags a file that already lives in the music folder and replaces it in place. A file that a
     * player has open is left as it is and updated after the player closed it.
     */
    private static File commitManaged(Context context, SongsModel song, File source, File fallback) {
        DownloadMetadata.Prepared prepared = null;
        File canonical = null;
        try {
            canonical = source.getCanonicalFile();
            prepared = LyricsEmbed.prepare(context, song, canonical, fallback, false);
            if (com.music.spotui.di.SongPlayer.isReadingFile(canonical.getPath())) {
                LyricsEmbed.whenClosed(context, song, canonical);
                return canonical;
            }
            synchronized (MusicFolder.class) {
                replaceInPlace(context, song, canonical, canonical, prepared, false);
            }
            return canonical;
        } catch (Exception error) {
            Log.w("SpotishitDownloads", "saved music kept as it was; in-place update failed " + error.getClass().getSimpleName());
            return null;
        } finally {
            discard(prepared, canonical);
        }
    }

    /** Stores a private download (outside the music folder) under the music folder's lock. */
    private static File commitPrivate(Context context, SongsModel song, File source, File fallback) {
        DownloadMetadata.Prepared prepared = LyricsEmbed.prepare(context, song, source, fallback, false);
        // The storage permission of Android 8 and 9 may be on screen; its answer is not waited for under the lock.
        PublicFiles.allowed(context, false);
        try {
            synchronized (MusicFolder.class) {
                return storePrivate(context, song, source, prepared, fallback);
            }
        } finally {
            discard(prepared, source);
        }
    }

    private static File storePrivate(Context context, SongsModel song, File source, DownloadMetadata.Prepared prepared, File fallback) {
        Saved saved = null;
        File previous = null;
        try {
            String path = DownloadCacheKt.downloadedPathForQuery(context, song.getUrl());
            if (path == null || path.isEmpty()) {
                path = DownloadRecognition.recognizedPath(context, song, null, true);
            }
            if (path != null && !path.isEmpty()) { previous = new File(path); }
            boolean previousManaged = previous != null && previous.isFile()
                    && (inFolder(context, previous) || DownloadRecognition.isInManagedPublicFolder(context, previous));
            if (previousManaged && RepairRules.sameContainer(previous.getName(), source.getName())) {
                File canonical = previous.getCanonicalFile();
                replaceInPlace(context, song, canonical, source, prepared, false);
                removeOwned(context, source, canonical);
                DownloadRecognition.refresh(context);
                Log.i("SpotishitDownloads", "saved music replaced in place primary path=" + canonical + " bytes=" + canonical.length());
                return canonical;
            }
            // A download again replaces the saved file whatever the two qualities are.
            boolean again = PluginRoutes.INSTANCE.isRedownload(song.getUrl());
            if (previousManaged && !again) {
                DownloadRecognitionRules.AudioCandidate existingCandidate = DownloadRecognition.inspectFile(context, previous);
                DownloadRecognitionRules.AudioCandidate incomingCandidate = DownloadRecognition.inspectFile(context, prepared.file);
                if (!DownloadRecognitionRules.isHigherQuality(incomingCandidate, existingCandidate)
                        && existingCandidate != null && existingCandidate.fileSizeBytes > 0L) {
                    File canonical = previous.getCanonicalFile();
                    index(context, song, canonical);
                    removeOwned(context, source, canonical);
                    DownloadRecognition.refresh(context);
                    Log.i("SpotishitDownloads", "kept existing saved music instead of lower/equal quality duplicate path=" + canonical);
                    return canonical;
                }
            }
            saved = store(context, song, prepared.file, fallback);
            if (saved.uri != null) {
                boolean registered = preferences(context).edit().putString("saved:" + song.getId(), saved.uri.toString())
                        .putString("public:" + saved.file.getCanonicalPath(), saved.uri.toString()).commit();
                if (!registered) { throw new IOException("Saved music registration failed"); }
            }
            index(context, song, saved.file);
            if (prepared.tagged()) DownloadMetadata.saved(context, saved.file);
            if (previous != null && saved.file.isFile() && saved.file.length() > 0L && !previous.getCanonicalFile().equals(saved.file.getCanonicalFile())) {
                removeOwned(context, previous, saved.file);
                if (previous.exists()) {
                    DownloadRecognition.deleteReplacedFile(context, previous);
                }
            }
            removeOwned(context, source, saved.file);
            DownloadRecognition.refresh(context);
            Log.i("SpotishitDownloads", "saved music primary path=" + saved.file + " bytes=" + saved.file.length()
                    + " sourceRemoved=" + !source.exists() + " reused=" + !saved.created + " tagged=" + prepared.tagged());
            return saved.file;
        } catch (Exception error) {
            Log.w("SpotishitDownloads", "music folder save failed; source retained " + error.getClass().getSimpleName(), error);
            if (saved != null && saved.created) {
                try { PublicFiles.delete(context, saved.uri); }
                catch (Exception ignored) { }
            }
            if (previous != null && previous.isFile()) {
                try { index(context, song, previous); }
                catch (Exception ignored) { }
            }
            if (fallback != null) {
                try {
                    File local;
                    if (source.getCanonicalFile().equals(fallback.getCanonicalFile())) { local = source; }
                    else {
                        local = DownloadCacheKt.commitDownloadPrivate(
                                context, song, source, fallback);
                    }
                    if (local == null || !local.isFile()) { return null; }
                    index(context, song, local);
                    removeOwned(context, previous, local);
                    MAIN.post(() -> Lang.toast(context, "Saved in Spotishit instead", Toast.LENGTH_LONG).show());
                    return local;
                } catch (Exception fallbackError) { Log.w("SpotishitDownloads", "private save also failed; source retained " + fallbackError.getClass().getSimpleName()); }
            }
            return null;
        }
    }

    /** Where downloads go, for the row in Settings: the folder inside Music, or the folder that was chosen. */
    static String place(Context context) {
        String chosen = DownloadFolder.name(context);
        if (chosen == null) { return folder(context); }
        return DownloadFolder.unavailable(context) ? Lang.t("Not available") : chosen;
    }

    /**
     * Settings > Data and storage > Storage location: the phone or a folder of the listener's choice, such
     * as one on an SD card, and an action that moves earlier downloads there.
     */
    static void page(Context context, SoundSettings.Host host, String parent) {
        host.open(TITLE, parent, () -> {
            LinearLayout column = host.content();
            Runnable redo = () -> TuneUi.again(host, () -> page(context, host, parent));
            String chosen = DownloadFolder.name(context);
            Context app = context.getApplicationContext();
            if (!com.music.spotui.tvsync.TvMode.isTv(context)) {
                SettingsKit.choice(column, SettingsRows.glyph(context, SoundIcons.DEVICE), "Phone", "", chosen == null, true, () -> {
                    if (DownloadFolder.chosen(app) == null) return;
                    WORK.execute(() -> {
                        DownloadFolder.INSTANCE.choose(app, null);
                        MAIN.post(redo);
                    });
                });
                SettingsKit.choice(column, SettingsRows.glyph(context, SoundIcons.FOLDER), chosen == null ? "Choose folder" : Lang.name(chosen),
                        DownloadFolder.unavailable(context) ? "Not available" : "", chosen != null, true, () -> DownloadFolderPicker.open(context, redo));
            }
            SettingsKit.header(column, "Downloads");
            if (chosen == null) { folderRow(context, column); }
            moveRow(context, column);
            if (chosen == null) { SettingsKit.footer(column, "Files stay on your phone after Spotishit is uninstalled."); }
        });
    }

    /** The name of the folder inside Music, which can be changed. */
    private static void folderRow(Context context, LinearLayout column) {
        TextView[] location = new TextView[1];
        location[0] = SettingsKit.row(column, SettingsRows.glyph(context, SoundIcons.FOLDER), "Folder", folder(context), () -> {
            EditText input = new EditText(context);
            Haptics.follow(input);
            input.setSingleLine(true);
            input.setText(preferences(context).getString("folder", "Spotishit"));
            input.setSelectAllOnFocus(true);
            AlertDialog dialog = Lang.positive(AppAlert.form(context, "Folder inside Music", input), "Save", null).create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String name = input.getText().toString().trim();
                if (!validFolder(name)) { input.setError(Lang.view("Use a folder name without slashes or special characters")); return; }
                preferences(context).edit().putString("folder", name).apply(); DownloadRecognition.rememberFolderName(context, name); DownloadRecognition.scheduleRefresh(context);
                Lang.setText(location[0], folder(context));
                dialog.dismiss();
            }));
            dialog.show();
        });
    }

    /** Moves earlier downloads to where new ones go. Songs of sources that keep them with the app stay there. */
    private static void moveRow(Context context, LinearLayout column) {
        boolean[] moving = new boolean[1];
        TextView[] move = new TextView[1];
        move[0] = SettingsKit.action(column, SettingsRows.glyph(context, SoundIcons.DOWNLOAD), "Move existing downloads here", SettingsKit.TEXT, () -> {
            if (moving[0]) return;
            moving[0] = true;
            Lang.setText(move[0], "Moving…");
            Context app = context.getApplicationContext();
            WORK.execute(() -> {
                if (DownloadFolder.chosen(app) == null) { PublicFiles.allowed(app, true); }
                int moved = 0;
                int failed = 0;
                for (Pair<SongsModel, String> entry : DownloadMetadata.savedEntries(app)) {
                    // Podcast episodes stay with the app; the folder holds music.
                    if (com.music.spotui.podcast.EpisodeDownloads.isEpisode(entry.getFirst().getUrl())) { continue; }
                    DownloadFolder.Moved result;
                    try { result = DownloadFolder.move(app, entry.getFirst(), entry.getSecond()); }
                    catch (Exception error) { result = DownloadFolder.Moved.FAILED; }
                    if (result == DownloadFolder.Moved.YES) { moved++; }
                    else if (result == DownloadFolder.Moved.FAILED) { failed++; }
                }
                DownloadRecognition.refresh(app);
                String message = failed > 0 ? Lang.format("Not moved: {}", failed) : moved == 1 ? Lang.t("Moved 1 song") : Lang.format("Moved {} songs", moved);
                MAIN.post(() -> {
                    moving[0] = false;
                    Lang.setText(move[0], message);
                });
            });
        });
    }

    /** The name of the page in Settings. */
    static final String TITLE = "Storage location";
}
