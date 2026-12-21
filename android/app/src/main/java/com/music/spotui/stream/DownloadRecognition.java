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

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import kotlin.Pair;

/**
 * Unified index of saved downloads across all Spotishit music folders, builds, containers, and
 * provider paths. Combines MediaStore rows, direct file tag inspection, and DownloadIndex entries so
 * previously saved tracks are recognized before saving new files and duplicate copies can be
 * grouped for user-confirmed cleanup.
 */
public final class DownloadRecognition {
    private static final String TAG = "SpotishitRecognition";
    private static final String MUSIC_PREFS = "spotishit_music_folder";
    private static final String ISRC_PREFS = "spotishit_download_isrc_cache";
    private static final String KEY_KNOWN_FOLDERS = "known_folders";
    private static final Pattern NUMBERED_AUDIO_FILE = Pattern.compile(
            "(?i)^.+\\.(flac|mp3|m4a|mp4|aac|ogg|opus|wav)$");
    // Saves and removals made in the app rescan at once (MusicFolder, removeDownload); this age only
    // limits how late a file copied in from outside the app is noticed by a background check.
    private static final long STALE_SCAN_MS = 30_000L;

    private static final ExecutorService SCAN_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "spotishit-download-scan");
        thread.setDaemon(true);
        return thread;
    });

    private static final Object LOCK = new Object();
    private static final ConcurrentHashMap<String, CachedFileTags> TAG_CACHE = new ConcurrentHashMap<>();
    // ISRCs looked up this run, by Spotify track id. Each is also saved in ISRC_PREFS, so only the
    // most recent are kept in memory; without a limit this gained one entry per song checked.
    private static final java.util.Map<String, String> ISRC_MEMORY_CACHE = com.music.spotui.cache.RecentMap.threadSafe(1_000);

    private static final Object SCAN_LOCK = new Object();
    private static volatile DownloadRecognitionRules.CandidateIndex cachedIndex =
            new DownloadRecognitionRules.CandidateIndex(Collections.emptyList());
    private static volatile long lastScanAtMs = 0L;
    private static volatile boolean lastScanAudioPermission;
    private static volatile boolean scanScheduled = false;

    private DownloadRecognition() { }

    private static final class CachedFileTags {
        final long length;
        final long lastModified;
        final AudioTagReader.TagInfo info;

        CachedFileTags(long length, long lastModified, AudioTagReader.TagInfo info) {
            this.length = length;
            this.lastModified = lastModified;
            this.info = info;
        }
    }

    private static final class MediaRow {
        final long id;
        final String uri;
        final String path;
        final String displayName;
        final String title;
        final String artist;
        final String album;
        final long size;
        final long durationMs;
        final int bitrateBps;
        final long timestampMs;

        MediaRow(
                long id,
                String uri,
                String path,
                String displayName,
                String title,
                String artist,
                String album,
                long size,
                long durationMs,
                int bitrateBps,
                long timestampMs) {
            this.id = id;
            this.uri = uri;
            this.path = path;
            this.displayName = displayName;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.size = size;
            this.durationMs = durationMs;
            this.bitrateBps = bitrateBps;
            this.timestampMs = timestampMs;
        }
    }

    /** Records a music subfolder name used by Spotishit so future builds scan it as well. */
    public static void rememberFolderName(Context context, String folderName) {
        if (context == null || folderName == null) return;
        String clean = folderName.trim();
        if (clean.isEmpty()) return;
        try {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(MUSIC_PREFS, Context.MODE_PRIVATE);
            Set<String> existing = prefs.getStringSet(KEY_KNOWN_FOLDERS, null);
            if (existing != null && existing.contains(clean)) return;
            Set<String> updated = existing == null ? new HashSet<>() : new HashSet<>(existing);
            updated.add(clean);
            prefs.edit().putStringSet(KEY_KNOWN_FOLDERS, updated).apply();
        } catch (Throwable ignored) { }
    }

    /** Records a known Spotify track id -> ISRC mapping for fast offline recognition checks. */
    public static void recordTrackIsrc(Context context, String spotifyTrackId, String isrc) {
        String id = DownloadRecognitionRules.extractSpotifyTrackId(spotifyTrackId);
        String cleanIsrc = DownloadRecognitionRules.normalizeIsrc(isrc);
        if (id.isEmpty() || cleanIsrc.isEmpty()) return;
        ISRC_MEMORY_CACHE.put(id, cleanIsrc);
        if (context == null) return;
        try {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(ISRC_PREFS, Context.MODE_PRIVATE);
            if (!cleanIsrc.equals(prefs.getString(id, ""))) {
                prefs.edit().putString(id, cleanIsrc).apply();
            }
        } catch (Throwable ignored) { }
    }

    /** Returns any locally known ISRC for [spotifyTrackId] without making network calls. */
    public static String cachedIsrc(Context context, String spotifyTrackId) {
        String id = DownloadRecognitionRules.extractSpotifyTrackId(spotifyTrackId);
        if (id.isEmpty()) return "";
        String inMemory = ISRC_MEMORY_CACHE.get(id);
        if (inMemory != null && !inMemory.isEmpty()) return inMemory;
        String fromLyrics = LyricsProviders.cachedIsrc(id);
        if (!fromLyrics.isEmpty()) {
            ISRC_MEMORY_CACHE.put(id, fromLyrics);
            return fromLyrics;
        }
        if (context != null) {
            try {
                String saved = context.getApplicationContext()
                        .getSharedPreferences(ISRC_PREFS, Context.MODE_PRIVATE)
                        .getString(id, "");
                String norm = DownloadRecognitionRules.normalizeIsrc(saved);
                if (!norm.isEmpty()) {
                    ISRC_MEMORY_CACHE.put(id, norm);
                    return norm;
                }
            } catch (Throwable ignored) { }
        }
        return "";
    }

    /** Schedules an initial background scan if no scan has completed yet. */
    public static void ensureStarted(Context context) {
        if (context == null) return;
        if (lastScanAtMs > 0L && lastScanAudioPermission ==
                com.music.spotui.local.LocalLibraryStore.hasAudioPermission(context)) return;
        scheduleRefresh(context);
    }

    /** Queues an asynchronous index refresh and notifies UI observers once finished. */
    public static void scheduleRefresh(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            if (scanScheduled) return;
            scanScheduled = true;
        }
        SCAN_EXECUTOR.execute(() -> {
            try {
                refresh(app);
            } finally {
                synchronized (LOCK) {
                    scanScheduled = false;
                }
            }
            ensureStarted(app);
        });
    }

    /** Rescans all managed and legacy download folders synchronously and bumps the UI revision. */
    public static List<DownloadRecognitionRules.AudioCandidate> refresh(Context context) {
        if (context == null) return Collections.emptyList();
        Context app = context.getApplicationContext();
        List<DownloadRecognitionRules.AudioCandidate> scanned;
        synchronized (SCAN_LOCK) {
            boolean granted = com.music.spotui.local.LocalLibraryStore.hasAudioPermission(app);
            scanned = scanInternal(app);
            cachedIndex = new DownloadRecognitionRules.CandidateIndex(scanned);
            lastScanAudioPermission = granted;
            lastScanAtMs = System.currentTimeMillis();
        }
        try {
            DownloadCacheKt.bumpRecognitionRevision();
        } catch (Throwable ignored) { }
        return scanned;
    }

    /** Returns the current candidate list, refreshing if stale on background threads. */
    public static List<DownloadRecognitionRules.AudioCandidate> snapshot(Context context, boolean allowSyncScan) {
        if (context == null) return Collections.emptyList();
        long age = System.currentTimeMillis() - lastScanAtMs;
        if (lastScanAtMs == 0L || lastScanAudioPermission !=
                com.music.spotui.local.LocalLibraryStore.hasAudioPermission(context) ||
                (allowSyncScan && age > STALE_SCAN_MS)) {
            if (allowSyncScan && Looper.myLooper() != Looper.getMainLooper()) {
                // Several background checks often ask at once, as when a list of songs opens. Only
                // the first rescans the folders; the others wait for that scan and use its result
                // instead of each scanning again in turn.
                long seen = lastScanAtMs;
                synchronized (SCAN_LOCK) {
                    if (lastScanAtMs != seen && !needsScan(context)) return cachedIndex.candidates;
                    return refresh(context);
                }
            }
            scheduleRefresh(context);
        }
        return cachedIndex.candidates;
    }

    /**
     * Drops files that were just removed from the lookup index at once, so screens that check
     * which songs are saved stop counting them before the next folder scan finishes. Paths whose
     * file still exists are kept.
     */
    public static void forgetFiles(Context context, java.util.Collection<String> paths) {
        if (context == null || paths == null || paths.isEmpty()) return;
        Set<String> gone = new HashSet<>();
        for (String path : paths) {
            if (path == null || path.isEmpty()) continue;
            File file = new File(path);
            if (file.exists()) continue;
            String canonical = safeCanonicalPath(file);
            gone.add(canonical);
            gone.add(file.getAbsolutePath());
            TAG_CACHE.remove(canonical);
        }
        if (gone.isEmpty()) return;
        SharedPreferences.Editor editor = context.getApplicationContext()
                .getSharedPreferences(MUSIC_PREFS, Context.MODE_PRIVATE).edit();
        for (String path : gone) editor.remove("public:" + path);
        editor.apply();
        synchronized (SCAN_LOCK) {
            List<DownloadRecognitionRules.AudioCandidate> kept = new ArrayList<>();
            for (DownloadRecognitionRules.AudioCandidate candidate : cachedIndex.candidates) {
                if (candidate.path != null && gone.contains(candidate.path)) continue;
                if (candidate.path != null && gone.contains(safeCanonicalPath(new File(candidate.path)))) continue;
                kept.add(candidate);
            }
            if (kept.size() != cachedIndex.candidates.size()) {
                cachedIndex = new DownloadRecognitionRules.CandidateIndex(kept);
            }
        }
    }

    /** Removes a previously saved duplicate file after verifying its higher-quality replacement. */
    public static void deleteReplacedFile(Context context, File previous) {
        if (context == null || previous == null) return;
        String canonical = safeCanonicalPath(previous);
        TAG_CACHE.remove(canonical);
        try {
            if (previous.exists() && !previous.delete()) {
                Log.w(TAG, "Could not directly delete previous file: " + canonical);
            }
        } catch (Throwable ignored) { }
        try {
            if (!previous.exists()) {
                MediaScannerConnection.scanFile(context.getApplicationContext(), new String[] { canonical }, null, null);
            }
        } catch (Throwable ignored) { }
    }

    /**
     * Finds a saved audio file matching [song] with an optional explicit [explicitIsrc].
     * UI callers pass allowSyncScan=false so main-thread composition never stalls on I/O.
     */
    public static DownloadRecognitionRules.MatchResult findMatchWithIsrc(
            Context context,
            Object song,
            String explicitIsrc,
            boolean allowSyncScan) {
        if (context == null || song == null) return null;
        DownloadRecognitionRules.TrackQuery query = toQuery(context, song, explicitIsrc);
        return lookupIndex(context, allowSyncScan).find(query);
    }

    /** Matches a track against a snapshot already acquired by a background library check. */
    public static boolean matches(Context context, SongsModel song,
            DownloadRecognitionRules.CandidateIndex index) {
        return index.find(toQuery(context, song, null)) != null;
    }

    /** Reuses the current lookup index and waits only for the initial scan or a permission change. */
    public static DownloadRecognitionRules.CandidateIndex lookupIndex(Context context, boolean waitForInitialScan) {
        if (waitForInitialScan && Looper.myLooper() != Looper.getMainLooper() && needsScan(context)) {
            synchronized (SCAN_LOCK) {
                if (needsScan(context)) refresh(context);
            }
        } else if (needsScan(context)) {
            scheduleRefresh(context);
        }
        return cachedIndex;
    }

    private static boolean needsScan(Context context) {
        return lastScanAtMs == 0L || lastScanAudioPermission !=
                com.music.spotui.local.LocalLibraryStore.hasAudioPermission(context);
    }

    /** Resolves a playback request from the current library snapshot without refreshing it on each tap. */
    public static String playbackPath(Context context, SongsModel song, String query) {
        DownloadRecognitionRules.TrackQuery key = song == null
                ? new DownloadRecognitionRules.TrackQuery(0, query, "", "", "", "", 0)
                : toQuery(context, song, null);
        DownloadRecognitionRules.MatchResult match = lookupIndex(context, true).find(key);
        if (match == null) return null;
        File file = new File(match.candidate.path);
        return file.isFile() && file.length() > 0 && file.canRead() ? match.candidate.path : null;
    }

    /** Looks up a matching saved audio file when only the app song/entry id is supplied. */
    public static DownloadRecognitionRules.MatchResult findMatchForId(Context context, String songId) {
        if (context == null || songId == null || songId.trim().isEmpty()) return null;
        boolean onMain = Looper.myLooper() == Looper.getMainLooper();
        List<DownloadRecognitionRules.AudioCandidate> candidates = snapshot(context, !onMain);
        String cleanId = songId.trim();

        // Check DownloadIndex entry metadata first if present.
        try {
            Object index = PlaybackReflect.stat("com.music.spotui.data.preferences.DownloadCacheKt", "index", context);
            Object entry = PlaybackReflect.call(index, "get", cleanId);
            if (entry != null) {
                String path = String.valueOf(PlaybackReflect.call(entry, "getPath"));
                File file = new File(path);
                if (file.isFile() && file.length() > 0L) {
                    DownloadRecognitionRules.AudioCandidate byPath = candidateForFile(candidates, file);
                    if (byPath != null) {
                        return new DownloadRecognitionRules.MatchResult(byPath, DownloadRecognitionRules.MatchKind.INDEX_URL);
                    }
                    DownloadRecognitionRules.AudioCandidate adHoc = new DownloadRecognitionRules.AudioCandidate(
                            file.getAbsolutePath(),
                            "",
                            file.getName(),
                            file.getParentFile() == null ? "" : file.getParentFile().getName(),
                            "",
                            "",
                            "",
                            file.getName(),
                            "",
                            "",
                            0L,
                            file.length(),
                            0,
                            0,
                            0,
                            ".flac".equalsIgnoreCase(RepairRules.extension(file.getName())),
                            false,
                            false,
                            file.lastModified(),
                            isAppPrivatePath(context, file));
                    return new DownloadRecognitionRules.MatchResult(adHoc, DownloadRecognitionRules.MatchKind.INDEX_URL);
                }
                Object savedSong = PlaybackReflect.call(entry, "getSong");
                if (savedSong != null) {
                    DownloadRecognitionRules.MatchResult byEntrySong = findMatchWithIsrc(context, savedSong, null, !onMain);
                    if (byEntrySong != null) return byEntrySong;
                }
            }
        } catch (Throwable ignored) { }

        String spotifyId = DownloadRecognitionRules.extractSpotifyTrackId(cleanId);
        if (!spotifyId.isEmpty()) {
            DownloadRecognitionRules.TrackQuery q = new DownloadRecognitionRules.TrackQuery(
                    0, "", spotifyId, cachedIsrc(context, spotifyId), "", "", 0L);
            return DownloadRecognitionRules.findBestMatch(q, candidates);
        }
        return null;
    }

    /** Finds a saved audio file matching a song's playback/source [query] URL. */
    public static DownloadRecognitionRules.MatchResult findMatchForQuery(Context context, String query) {
        if (context == null || query == null || query.trim().isEmpty()) return null;
        boolean onMain = Looper.myLooper() == Looper.getMainLooper();
        List<DownloadRecognitionRules.AudioCandidate> candidates = snapshot(context, !onMain);
        String trimmed = query.trim();
        for (DownloadRecognitionRules.AudioCandidate candidate : candidates) {
            if (trimmed.equals(candidate.indexUrl)) {
                return new DownloadRecognitionRules.MatchResult(candidate, DownloadRecognitionRules.MatchKind.INDEX_URL);
            }
        }
        String spotifyId = DownloadRecognitionRules.extractSpotifyTrackId(trimmed);
        if (!spotifyId.isEmpty()) {
            DownloadRecognitionRules.TrackQuery q = new DownloadRecognitionRules.TrackQuery(
                    0, trimmed, spotifyId, cachedIsrc(context, spotifyId), "", "", 0L);
            return DownloadRecognitionRules.findBestMatch(q, candidates);
        }
        return null;
    }

    /** Returns an existing readable path matching [song], or null when absent. */
    public static String recognizedPath(Context context, Object song, String explicitIsrc, boolean allowSyncScan) {
        DownloadRecognitionRules.MatchResult match = findMatchWithIsrc(context, song, explicitIsrc, allowSyncScan);
        return match == null ? null : match.candidate.path;
    }

    /** Converts a file currently on disk into an [AudioCandidate] using cached tags when unchanged. */
    public static DownloadRecognitionRules.AudioCandidate inspectFile(Context context, File file) {
        if (file == null || !file.isFile() || file.length() <= 0L) return null;
        AudioTagReader.TagInfo tags = readTagsCached(file);
        DownloadRecognitionRules.ParsedFilename parsed = DownloadRecognitionRules.parseFilename(file.getName());
        String title = !tags.title.isEmpty() ? tags.title : parsed.title;
        String artist = !tags.artist.isEmpty() ? tags.artist : parsed.artist;
        String spotifyId = !tags.spotifyTrackId.isEmpty() ? tags.spotifyTrackId : parsed.spotifyTrackId;
        return new DownloadRecognitionRules.AudioCandidate(
                safeCanonicalPath(file),
                "",
                file.getName(),
                file.getParentFile() == null ? "" : file.getParentFile().getName(),
                "",
                spotifyId,
                tags.isrc,
                title,
                artist,
                tags.album,
                tags.durationMs,
                file.length(),
                tags.bitrateBps,
                tags.sampleRateHz,
                tags.bitDepth,
                tags.lossless,
                tags.hasArtwork,
                tags.hasLyrics,
                file.lastModified(),
                isAppPrivatePath(context, file));
    }

    /** Returns all current recognized audio files as [AudioCandidate] entries. */
    public static List<DownloadRecognitionRules.AudioCandidate> allRecognized(Context context) {
        boolean onMain = Looper.myLooper() == Looper.getMainLooper();
        return snapshot(context, !onMain);
    }

    /** Forces a fresh disk/MediaStore scan and returns every duplicate group found. */
    public static List<DownloadRecognitionRules.DuplicateGroup> scanDuplicates(Context context) {
        if (context == null) return Collections.emptyList();
        Context app = context.getApplicationContext();
        List<DownloadRecognitionRules.AudioCandidate> all = refresh(app);
        ensureMediaUrisForDuplicates(app, all);
        all = refresh(app);
        return DownloadRecognitionRules.groupDuplicates(all);
    }

    /**
     * Ensures external files in duplicate groups have MediaStore content URIs so API 30+
     * createDeleteRequest can ask the user to delete every confirmed duplicate.
     */
    private static void ensureMediaUrisForDuplicates(
            Context context,
            List<DownloadRecognitionRules.AudioCandidate> candidates) {
        List<DownloadRecognitionRules.DuplicateGroup> preliminary = DownloadRecognitionRules.groupDuplicates(candidates);
        if (preliminary.isEmpty()) return;
        List<String> needsScan = new ArrayList<>();
        for (DownloadRecognitionRules.DuplicateGroup group : preliminary) {
            for (DownloadRecognitionRules.AudioCandidate item : group.remove) {
                if (item.contentUri.isEmpty() && !item.isPrivateCopy && !item.path.isEmpty()) {
                    needsScan.add(item.path);
                }
            }
        }
        if (needsScan.isEmpty()) return;
        CountDownLatch latch = new CountDownLatch(needsScan.size());
        MediaScannerConnection.scanFile(
                context,
                needsScan.toArray(new String[0]),
                null,
                (path, uri) -> latch.countDown());
        try {
            latch.await(6L, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /** Extracts MediaStore [Uri] values for external candidates that require system approval. */
    public static List<Uri> externalDeleteUris(List<DownloadRecognitionRules.AudioCandidate> remove) {
        List<Uri> uris = new ArrayList<>();
        if (remove == null) return uris;
        for (DownloadRecognitionRules.AudioCandidate item : remove) {
            if (!item.isPrivateCopy && item.contentUri.startsWith("content://")) {
                uris.add(Uri.parse(item.contentUri));
            }
        }
        return uris;
    }

    /** Deletes confirmed app-private duplicates (never external files handled via MediaStore). */
    public static int deleteConfirmedPrivateDuplicates(List<DownloadRecognitionRules.AudioCandidate> remove) {
        int deleted = 0;
        if (remove == null) return 0;
        for (DownloadRecognitionRules.AudioCandidate item : remove) {
            if (!item.isPrivateCopy || item.path.isEmpty()) continue;
            File file = new File(item.path);
            if (file.isFile() && file.delete()) {
                TAG_CACHE.remove(safeCanonicalPath(file));
                deleted++;
            }
        }
        return deleted;
    }

    /**
     * Reconciles the local DownloadIndex and MusicFolder prefs after the user confirmed removal of
     * duplicate copies, remapping removed index entries to their surviving kept copy.
     */
    public static void onDuplicatesDeleted(
            Context context,
            List<DownloadRecognitionRules.DuplicateGroup> groups) {
        if (context == null || groups == null || groups.isEmpty()) return;
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(MUSIC_PREFS, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        Map<String, String> replacementByRemovedPath = new LinkedHashMap<>();

        for (DownloadRecognitionRules.DuplicateGroup group : groups) {
            String keepPath = group.keep.path;
            for (DownloadRecognitionRules.AudioCandidate removed : group.remove) {
                File removedFile = new File(removed.path);
                if (removedFile.exists()) continue;
                TAG_CACHE.remove(safeCanonicalPath(removedFile));
                editor.remove("public:" + safeCanonicalPath(removedFile));
                replacementByRemovedPath.put(safeCanonicalPath(removedFile), keepPath);
            }
        }
        editor.apply();

        try {
            List<?> entries = (List<?>) PlaybackReflect.stat(
                    "com.music.spotui.data.preferences.DownloadCacheKt", "getDownloadedEntries", app);
            if (entries != null) {
                for (Object pair : entries) {
                    Object songObj = PlaybackReflect.call(pair, "getFirst");
                    String entryPath = String.valueOf(PlaybackReflect.call(pair, "getSecond"));
                    String canonical = safeCanonicalPath(new File(entryPath));
                    String replacement = replacementByRemovedPath.get(canonical);
                    if (replacement != null && new File(replacement).isFile() && songObj instanceof SongsModel) {
                        // Point the index entry at the copy the user kept, so the download stays
                        // marked as saved after the duplicate is gone.
                        DownloadCacheKt.addDownload(app, (SongsModel) songObj, replacement);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "onDuplicatesDeleted index reconcile skipped: " + t.getMessage());
        }

        refresh(app);
    }

    private static List<DownloadRecognitionRules.AudioCandidate> scanInternal(Context context) {
        Set<File> targetDirs = managedDirectories(context);
        Map<String, Pair<SongsModel, String>> indexByPath = loadIndexByPath(context);
        Map<String, MediaRow> mediaByPath = queryMediaStore(context, targetDirs, indexByPath.keySet());

        Map<String, DownloadRecognitionRules.AudioCandidate> byPath = new LinkedHashMap<>();

        // 1. Direct filesystem enumeration inside every folder Spotishit has ever used.
        for (File dir : targetDirs) {
            collectDirectoryFiles(context, dir, indexByPath, mediaByPath, byPath, 0);
        }

        // 2. Any MediaStore rows inside Spotishit folders (even if Java File enumeration was restricted).
        for (Map.Entry<String, MediaRow> entry : mediaByPath.entrySet()) {
            String canonical = entry.getKey();
            if (byPath.containsKey(canonical)) continue;
            MediaRow row = entry.getValue();
            File file = new File(row.path);
            if (!file.isFile() || file.length() <= 0L) continue;
            DownloadRecognitionRules.AudioCandidate candidate = buildCandidate(
                    context, file, row, indexByPath.get(canonical));
            if (candidate != null) {
                byPath.put(canonical, candidate);
            }
        }

        // 3. Any valid paths registered directly in DownloadIndex.
        for (Map.Entry<String, Pair<SongsModel, String>> entry : indexByPath.entrySet()) {
            String canonical = entry.getKey();
            if (byPath.containsKey(canonical)) continue;
            File file = new File(canonical);
            if (!file.isFile() || file.length() <= 0L) continue;
            DownloadRecognitionRules.AudioCandidate candidate = buildCandidate(
                    context, file, mediaByPath.get(canonical), entry.getValue());
            if (candidate != null) {
                byPath.put(canonical, candidate);
            }
        }

        return Collections.unmodifiableList(new ArrayList<>(byPath.values()));
    }

    private static void collectDirectoryFiles(
            Context context,
            File dir,
            Map<String, Pair<SongsModel, String>> indexByPath,
            Map<String, MediaRow> mediaByPath,
            Map<String, DownloadRecognitionRules.AudioCandidate> out,
            int depth) {
        if (dir == null || depth > 2 || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                collectDirectoryFiles(context, child, indexByPath, mediaByPath, out, depth + 1);
                continue;
            }
            if (!child.isFile() || child.length() <= 0L) continue;
            if (!NUMBERED_AUDIO_FILE.matcher(child.getName()).matches()) continue;
            if (child.getName().endsWith(".part") || child.getName().endsWith(".tmp")) continue;
            String canonical = safeCanonicalPath(child);
            if (out.containsKey(canonical)) continue;
            DownloadRecognitionRules.AudioCandidate candidate = buildCandidate(
                    context, child, mediaByPath.get(canonical), indexByPath.get(canonical));
            if (candidate != null) {
                out.put(canonical, candidate);
            }
        }
    }

    private static DownloadRecognitionRules.AudioCandidate buildCandidate(
            Context context,
            File file,
            MediaRow mediaRow,
            Pair<SongsModel, String> indexEntry) {
        AudioTagReader.TagInfo tags = file.canRead() ? readTagsCached(file) : emptyTags();
        DownloadRecognitionRules.ParsedFilename parsed = DownloadRecognitionRules.parseFilename(file.getName());

        SongsModel indexedSong = indexEntry == null ? null : indexEntry.getFirst();
        String indexUrl = indexedSong == null ? "" : nullToEmpty(indexedSong.getUrl());

        String spotifyId = firstNonEmpty(
                tags.spotifyTrackId,
                indexedSong == null ? "" : DownloadRecognitionRules.extractSpotifyTrackId(indexedSong.getSpotifyTrackId()),
                indexedSong == null ? "" : DownloadRecognitionRules.extractSpotifyTrackId(indexedSong.getUrl()),
                parsed.spotifyTrackId);

        String isrc = tags.isrc;
        if (!spotifyId.isEmpty() && !isrc.isEmpty()) {
            recordTrackIsrc(context, spotifyId, isrc);
        }

        String mediaTitle = mediaRow == null ? "" : cleanMediaText(mediaRow.title);
        int extension = file.getName().lastIndexOf('.');
        if (extension > 0 && mediaTitle.equals(file.getName().substring(0, extension))) mediaTitle = "";
        String title = firstNonEmpty(
                tags.title,
                mediaTitle,
                indexedSong == null ? "" : cleanMediaText(indexedSong.getTitle()),
                parsed.title);

        String artist = firstNonEmpty(
                tags.artist,
                mediaRow == null ? "" : cleanMediaText(mediaRow.artist),
                indexedSong == null ? "" : cleanMediaText(indexedSong.getSinger()),
                parsed.artist);

        String album = firstNonEmpty(
                tags.album,
                mediaRow == null ? "" : cleanMediaText(mediaRow.album),
                indexedSong == null ? "" : cleanMediaText(indexedSong.getAlbum()));

        long durationMs = tags.durationMs;
        if (durationMs <= 0L && mediaRow != null && mediaRow.durationMs > 0L) {
            durationMs = mediaRow.durationMs;
        }
        if (durationMs <= 0L && indexedSong != null && indexedSong.getDurationMs() > 0L) {
            durationMs = indexedSong.getDurationMs();
        }
        int bitrateBps = tags.bitrateBps > 0 ? tags.bitrateBps : (mediaRow == null ? 0 : mediaRow.bitrateBps);

        // If header and MediaStore both lacked duration or tags, inspect once via MediaMetadataRetriever.
        if (durationMs <= 0L || title.isEmpty() || artist.isEmpty()) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                if (file.canRead()) {
                    retriever.setDataSource(file.getAbsolutePath());
                } else if (mediaRow != null && mediaRow.uri.startsWith("content://")) {
                    retriever.setDataSource(context, Uri.parse(mediaRow.uri));
                }
                if (durationMs <= 0L) {
                    durationMs = parseLongSafe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                }
                if (bitrateBps <= 0) {
                    bitrateBps = (int) parseLongSafe(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE));
                }
                if (title.isEmpty()) {
                    title = cleanMediaText(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
                }
                if (artist.isEmpty()) {
                    artist = cleanMediaText(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
                }
                if (album.isEmpty()) {
                    album = cleanMediaText(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    retriever.release();
                } catch (Throwable ignored) { }
            }
        }

        boolean lossless = tags.lossless
                || ".flac".equalsIgnoreCase(RepairRules.extension(file.getName()))
                || ".wav".equalsIgnoreCase(RepairRules.extension(file.getName()));
        long sizeBytes = Math.max(file.length(), mediaRow == null ? 0L : mediaRow.size);
        long timestampMs = mediaRow != null && mediaRow.timestampMs > 0L
                ? mediaRow.timestampMs
                : file.lastModified();
        String folderName = file.getParentFile() == null ? "" : file.getParentFile().getName();

        return new DownloadRecognitionRules.AudioCandidate(
                safeCanonicalPath(file),
                mediaRow == null ? "" : mediaRow.uri,
                file.getName(),
                folderName,
                indexUrl,
                spotifyId,
                isrc,
                title,
                artist,
                album,
                durationMs,
                sizeBytes,
                bitrateBps,
                tags.sampleRateHz,
                tags.bitDepth,
                lossless,
                tags.hasArtwork,
                tags.hasLyrics,
                timestampMs,
                isAppPrivatePath(context, file));
    }

    private static Set<File> managedDirectories(Context context) {
        Set<File> dirs = new LinkedHashSet<>();
        File musicRoot = safeCanonicalFile(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC));
        if (musicRoot != null) {
            dirs.add(safeCanonicalFile(new File(musicRoot, "Spotishit")));
            dirs.add(safeCanonicalFile(new File(musicRoot, "spotui")));
            try {
                SharedPreferences prefs = context.getSharedPreferences(MUSIC_PREFS, Context.MODE_PRIVATE);
                String currentFolder = prefs.getString("folder", "");
                addMusicSubdir(dirs, musicRoot, currentFolder);
                Set<String> known = prefs.getStringSet(KEY_KNOWN_FOLDERS, null);
                if (known != null) {
                    for (String name : known) addMusicSubdir(dirs, musicRoot, name);
                }
                for (String key : prefs.getAll().keySet()) {
                    if (key != null && key.startsWith("public:")) {
                        File parent = new File(key.substring("public:".length())).getParentFile();
                        if (parent != null) dirs.add(safeCanonicalFile(parent));
                    }
                }
            } catch (Throwable ignored) { }
        }
        File extMusic = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
        if (extMusic != null) {
            dirs.add(safeCanonicalFile(extMusic));
            dirs.add(safeCanonicalFile(new File(extMusic, "Spotishit")));
        }
        dirs.add(safeCanonicalFile(new File(context.getFilesDir(), "downloads")));
        dirs.add(safeCanonicalFile(new File(context.getFilesDir(), "music")));
        return dirs;
    }

    private static void addMusicSubdir(Set<File> dirs, File musicRoot, String folderName) {
        if (folderName == null) return;
        String clean = folderName.trim();
        if (clean.isEmpty()) return;
        File candidate = clean.startsWith("/") ? new File(clean) : new File(musicRoot, clean);
        dirs.add(safeCanonicalFile(candidate));
    }

    private static Map<String, Pair<SongsModel, String>> loadIndexByPath(Context context) {
        Map<String, Pair<SongsModel, String>> map = new LinkedHashMap<>();
        try {
            @SuppressWarnings("unchecked")
            List<Pair<SongsModel, String>> entries = (List<Pair<SongsModel, String>>) PlaybackReflect.stat(
                    "com.music.spotui.data.preferences.DownloadCacheKt", "getIndexedDownloadEntries", context);
            if (entries == null) return map;
            for (Pair<SongsModel, String> pair : entries) {
                String path = pair.getSecond();
                if (path == null || path.isEmpty()) continue;
                map.put(safeCanonicalPath(new File(path)), pair);
            }
        } catch (Throwable ignored) { }
        return map;
    }

    @SuppressWarnings("deprecation")
    private static Map<String, MediaRow> queryMediaStore(
            Context context,
            Set<File> managedDirs,
            Set<String> indexedPaths) {
        Map<String, MediaRow> rows = new LinkedHashMap<>();
        List<String> managedPrefixes = new ArrayList<>();
        for (File dir : managedDirs) {
            if (dir == null) continue;
            managedPrefixes.add(safeCanonicalPath(dir).toLowerCase(Locale.ROOT) + File.separator);
        }

        List<String> columns = new ArrayList<>();
        columns.add(MediaStore.Audio.Media._ID);
        columns.add(MediaStore.Audio.Media.DATA);
        columns.add(MediaStore.Audio.Media.DISPLAY_NAME);
        columns.add(MediaStore.Audio.Media.TITLE);
        columns.add(MediaStore.Audio.Media.ARTIST);
        columns.add(MediaStore.Audio.Media.ALBUM);
        columns.add(MediaStore.Audio.Media.SIZE);
        columns.add(MediaStore.Audio.Media.DURATION);
        columns.add(MediaStore.Audio.Media.DATE_ADDED);
        columns.add(MediaStore.Audio.Media.DATE_MODIFIED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            columns.add("bitrate");
        }

        try (Cursor cursor = context.getContentResolver().query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                columns.toArray(new String[0]),
                MediaStore.Audio.Media.SIZE + " > 0",
                null,
                null)) {
            if (cursor == null) return rows;
            int idIdx = cursor.getColumnIndex(MediaStore.Audio.Media._ID);
            int dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA);
            int nameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME);
            int titleIdx = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE);
            int artistIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST);
            int albumIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM);
            int sizeIdx = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE);
            int durationIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION);
            int addedIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED);
            int modIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED);
            int bitrateIdx = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? cursor.getColumnIndex("bitrate") : -1;

            while (cursor.moveToNext()) {
                if (idIdx < 0 || dataIdx < 0) continue;
                String rawPath = cursor.getString(dataIdx);
                if (rawPath == null || rawPath.isEmpty()) continue;
                String canonical = safeCanonicalPath(new File(rawPath));
                if (!isInManagedPaths(canonical, managedPrefixes, indexedPaths)) continue;

                long id = cursor.getLong(idIdx);
                Uri contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                long addedSec = addedIdx >= 0 ? cursor.getLong(addedIdx) : 0L;
                long modSec = modIdx >= 0 ? cursor.getLong(modIdx) : 0L;
                long timestampMs = addedSec > 0L ? addedSec * 1000L : (modSec > 0L ? modSec * 1000L : 0L);

                rows.put(canonical, new MediaRow(
                        id,
                        contentUri.toString(),
                        canonical,
                        nameIdx >= 0 ? nullToEmpty(cursor.getString(nameIdx)) : "",
                        titleIdx >= 0 ? nullToEmpty(cursor.getString(titleIdx)) : "",
                        artistIdx >= 0 ? nullToEmpty(cursor.getString(artistIdx)) : "",
                        albumIdx >= 0 ? nullToEmpty(cursor.getString(albumIdx)) : "",
                        sizeIdx >= 0 ? cursor.getLong(sizeIdx) : 0L,
                        durationIdx >= 0 ? cursor.getLong(durationIdx) : 0L,
                        bitrateIdx >= 0 ? cursor.getInt(bitrateIdx) : 0,
                        timestampMs));
            }
        } catch (Throwable t) {
            Log.w(TAG, "MediaStore query failed: " + t.getMessage());
        }
        return rows;
    }

    private static boolean isInManagedPaths(
            String canonical,
            List<String> managedPrefixes,
            Set<String> indexedPaths) {
        if (indexedPaths.contains(canonical)) return true;
        String lower = canonical.toLowerCase(Locale.ROOT);
        for (String prefix : managedPrefixes) {
            if (lower.startsWith(prefix)) return true;
        }
        return false;
    }

    private static AudioTagReader.TagInfo readTagsCached(File file) {
        String key = safeCanonicalPath(file);
        long len = file.length();
        long mod = file.lastModified();
        CachedFileTags cached = TAG_CACHE.get(key);
        if (cached != null && cached.length == len && cached.lastModified == mod) {
            return cached.info;
        }
        AudioTagReader.TagInfo fresh = AudioTagReader.read(file);
        TAG_CACHE.put(key, new CachedFileTags(len, mod, fresh));
        return fresh;
    }

    private static DownloadRecognitionRules.TrackQuery toQuery(
            Context context,
            Object song,
            String explicitIsrc) {
        int songId = 0;
        String url = "";
        String spotifyId = "";
        String title = "";
        String artist = "";
        long durationMs = 0L;

        if (song instanceof SongsModel) {
            SongsModel model = (SongsModel) song;
            songId = model.getId();
            url = nullToEmpty(model.getUrl());
            spotifyId = DownloadRecognitionRules.extractSpotifyTrackId(model.getSpotifyTrackId());
            if (spotifyId.isEmpty()) {
                spotifyId = DownloadRecognitionRules.extractSpotifyTrackId(url);
            }
            title = nullToEmpty(model.getTitle());
            artist = nullToEmpty(model.getSinger());
            durationMs = model.getDurationMs();
        } else {
            url = textOf(song, "getUrl");
            spotifyId = DownloadRecognitionRules.extractSpotifyTrackId(textOf(song, "getSpotifyTrackId"));
            if (spotifyId.isEmpty()) spotifyId = DownloadRecognitionRules.extractSpotifyTrackId(url);
            title = textOf(song, "getTitle");
            artist = textOf(song, "getSinger");
            try {
                Object dur = PlaybackReflect.call(song, "getDurationMs");
                if (dur instanceof Number) durationMs = ((Number) dur).longValue();
            } catch (Throwable ignored) { }
            try {
                Object id = PlaybackReflect.call(song, "getId");
                if (id instanceof Number) songId = ((Number) id).intValue();
            } catch (Throwable ignored) { }
        }

        String resolvedIsrc = DownloadRecognitionRules.normalizeIsrc(explicitIsrc);
        if (resolvedIsrc.isEmpty() && !spotifyId.isEmpty()) {
            resolvedIsrc = cachedIsrc(context, spotifyId);
        } else if (!spotifyId.isEmpty() && !resolvedIsrc.isEmpty()) {
            recordTrackIsrc(context, spotifyId, resolvedIsrc);
        }

        return new DownloadRecognitionRules.TrackQuery(
                songId, url, spotifyId, resolvedIsrc, title, artist, durationMs);
    }

    private static DownloadRecognitionRules.AudioCandidate candidateForFile(
            List<DownloadRecognitionRules.AudioCandidate> candidates,
            File target) {
        String canonical = safeCanonicalPath(target);
        for (DownloadRecognitionRules.AudioCandidate item : candidates) {
            if (canonical.equals(safeCanonicalPath(new File(item.path)))) return item;
        }
        return null;
    }

    /** Whether [file] resides inside Spotishit's app-private storage rather than shared Music/. */
    public static boolean isAppPrivatePath(Context context, File file) {
        if (context == null || file == null) return false;
        String canonical = safeCanonicalPath(file);
        String files = safeCanonicalPath(context.getFilesDir());
        if (!files.isEmpty() && canonical.startsWith(files)) return true;
        File ext = context.getExternalFilesDir(null);
        if (ext != null) {
            String extPath = safeCanonicalPath(ext);
            if (!extPath.isEmpty() && canonical.startsWith(extPath)) return true;
        }
        return false;
    }

    /** Whether [file] resides inside any folder Spotishit has managed in shared Music/. */
    public static boolean isInManagedPublicFolder(Context context, File file) {
        if (context == null || file == null) return false;
        String canonical = safeCanonicalPath(file).toLowerCase(Locale.ROOT);
        for (File dir : managedDirectories(context)) {
            if (dir == null || isAppPrivatePath(context, dir)) continue;
            String prefix = safeCanonicalPath(dir).toLowerCase(Locale.ROOT) + File.separator;
            if (canonical.startsWith(prefix)) return true;
        }
        return false;
    }

    private static AudioTagReader.TagInfo emptyTags() {
        return new AudioTagReader.TagInfo("", "", "", "", "", 0L, 0, 0, 0, false, false, false);
    }

    private static String safeCanonicalPath(File file) {
        if (file == null) return "";
        try {
            return file.getCanonicalPath();
        } catch (IOException ignored) {
            return file.getAbsolutePath();
        }
    }

    private static File safeCanonicalFile(File file) {
        if (file == null) return null;
        try {
            return file.getCanonicalFile();
        } catch (IOException ignored) {
            return file;
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** Reads one text getter from a song object of any shape, or "" when it is unavailable. */
    private static String textOf(Object song, String getter) {
        try {
            return nullToEmpty(DownloadReuse.text(song, getter));
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String cleanMediaText(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        if (trimmed.equalsIgnoreCase("<unknown>")) return "";
        return trimmed;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value.trim();
        }
        return "";
    }

    private static long parseLongSafe(String raw) {
        if (raw == null || raw.trim().isEmpty()) return 0L;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
