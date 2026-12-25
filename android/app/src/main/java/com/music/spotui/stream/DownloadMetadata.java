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
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import com.music.spotui.AppUse;
import com.music.spotui.data.entity.SongsModel;
import com.music.spotui.data.preferences.DownloadCacheKt;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import kotlin.Pair;
import kotlin.Unit;

/** Framework component for download metadata. */
public final class DownloadMetadata {
    private static boolean installed;
    private DownloadMetadata() { }

    /** The file to store after the tag step, and how the tag step ended. */
    static final class Prepared {
        /** How the tag step ended for one file. */
        enum Status {
            /** Tags were written, or the file already carried them. */
            TAGGED,
            /**
             * Tags were written, but the catalog did not answer with the track number, the disc, the
             * album artist and the date. A later start asks again.
             */
            PARTLY,
            /** Nothing could be added (no duration, no artwork source or no tag provider); the original is kept. */
            KEPT,
            /** FFmpeg did not finish within its time limit; the original is kept. */
            TIMED_OUT,
            /** The tag step failed for another reason; the original is kept. */
            FAILED
        }

        /** The file to store: the original when nothing was tagged, otherwise a new temporary file. */
        final File file;
        /** How the tag step ended. */
        final Status status;

        Prepared(File file, Status status) {
            this.file = file;
            this.status = status;
        }

        /** True only when the tags were written, so a stamp may be recorded for the stored file. */
        boolean tagged() {
            return status == Status.TAGGED;
        }
    }

    public static synchronized void install(Context context) {
        if (installed) return;
        installed = true;
        AppUse.INSTANCE.whenUsed(() -> {
            Log.i("SpotishitRepair", "saved music repair scheduled");
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                Thread worker = new Thread(() -> repair(context.getApplicationContext()), "Spotishit-download-tags");
                worker.setDaemon(true); worker.start();
            }, 2500L);
            return Unit.INSTANCE;
        });
    }

    private static String stamp(File file) { return "1:" + file.length() + ":" + file.lastModified(); }

    private static boolean tagged(Context context, File file) {
        return stamp(file).equals(context.getSharedPreferences("spotishit_music_folder", 0).getString("tags:" + file.getAbsolutePath(), ""));
    }

    public static void saved(Context context, File file) {
        context.getSharedPreferences("spotishit_music_folder", 0).edit().putString("tags:" + file.getAbsolutePath(), stamp(file)).apply();
    }

    /** Preference file that holds the stamps and the per-file repair outcomes. */
    private static final String PREFS = "spotishit_music_folder";

    private static String mark(Context context, String key) {
        return context.getSharedPreferences(PREFS, 0).getString(key, "");
    }

    private static void record(Context context, String key, String outcome) {
        context.getSharedPreferences(PREFS, 0).edit().putString(key, outcome).commit();
    }

    /** Parses a stored attempt count, returning zero for a missing or malformed value. */
    private static int count(String stored) {
        try {
            return Math.max(0, Integer.parseInt(stored));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    /** Every saved track with the path of its file; empty when the list cannot be read. */
    static List<Pair<SongsModel, String>> savedEntries(Context context) {
        try {
            return DownloadCacheKt.getDownloadedEntries(context);
        } catch (RuntimeException error) {
            Log.w("SpotishitRepair", "saved music list unavailable " + error.getClass().getSimpleName());
            return java.util.Collections.emptyList();
        }
    }

    /**
     * Runs once per cold start, shortly after launch. It completes or rolls back interrupted
     * in-place replacements, resolves numbered duplicates, and then tags saved files that do not
     * yet carry the stamp. Each file is attempted at most once: the path is recorded before the
     * attempt and the outcome is recorded after it. Changes and skipped files are logged under
     * the SpotishitRepair tag; files already handled are passed over silently.
     */
    private static void repair(Context context) {
        Log.i("SpotishitRepair", "saved music repair pass started");
        try { MusicFolder.recoverRetags(context); }
        catch (Throwable error) { Log.w("SpotishitRepair", "retag recovery deferred " + error.getClass().getSimpleName()); }
        List<Pair<SongsModel, String>> saved = savedEntries(context);
        Log.i("SpotishitRepair", "saved music repair pass entries=" + saved.size());
        for (Pair<SongsModel, String> entry : saved) {
            if (DownloadFolder.isDocument(entry.getSecond())) { continue; }
            File file = new File(entry.getSecond());
            try {
                if (RepairRules.originalName(file.getName()) == null) { continue; }
                String key = "dup:" + file.getCanonicalPath();
                if (!mark(context, key).isEmpty()) { continue; }
                record(context, key, "started");
                String outcome = MusicFolder.resolveDuplicate(context, entry.getFirst(), file);
                record(context, key, outcome);
                Log.i("SpotishitRepair", "saved music duplicate check: " + outcome + " name=" + file.getName());
            } catch (Throwable error) { Log.w("SpotishitRepair", "duplicate check deferred " + error.getClass().getSimpleName()); }
        }
        for (Pair<SongsModel, String> entry : savedEntries(context)) {
            try {
                File file = new File(entry.getSecond());
                if (!file.isFile()) { continue; }
                File canonical = file.getCanonicalFile();
                String key = "repair:" + canonical.getPath();
                String tryKey = "tries:" + canonical.getPath();
                String recorded = mark(context, key);
                int timeouts = count(mark(context, tryKey));
                boolean attempted = !recorded.isEmpty() && !RepairRules.retryAfterTimeout(recorded, timeouts);
                // A file handled in an earlier pass needs nothing more; the MediaStore query and the
                // stamp read below are made only for files that are new to the pass.
                if (attempted) { continue; }
                RepairRules.Action action = RepairRules.repairAction(true, MusicFolder.inFolder(context, canonical),
                        MusicFolder.registeredUri(context, canonical) != null, false, tagged(context, canonical));
                switch (action) {
                    case RETAG: {
                        // A file that is being played is left for the pass of the next start.
                        if (com.music.spotui.di.SongPlayer.isReadingFile(canonical.getPath())) { break; }
                        record(context, key, "started");
                        String outcome = MusicFolder.retag(context, entry.getFirst(), canonical);
                        record(context, key, outcome);
                        if (RepairRules.TIMED_OUT.equals(outcome)) {
                            record(context, tryKey, String.valueOf(timeouts + 1));
                        }
                        Log.i("SpotishitRepair", "saved music repair: " + outcome + " name=" + canonical.getName());
                        break;
                    }
                    case TAGGED:
                        record(context, key, "already tagged");
                        break;
                    case PRIVATE_COPY:
                        record(context, key, "skipped: private copy");
                        Log.i("SpotishitRepair", "saved music repair skipped: private copy name=" + canonical.getName());
                        break;
                    case UNREGISTERED:
                        record(context, key, "skipped: not registered");
                        Log.w("SpotishitRepair", "saved music repair skipped: not registered name=" + canonical.getName());
                        break;
                    default:
                        break;
                }
            } catch (Throwable error) { Log.w("SpotishitRepair", "saved music repair deferred " + error.getClass().getSimpleName()); }
        }
    }

    static String quoted(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("[\\r\\n\\p{Cntrl}]", " ") + "\"";
    }

    private static void tag(List<String> args, String name, String value) {
        if (value != null && !value.isEmpty()) { args.add("-metadata"); args.add(quoted(name + "=" + value)); }
    }

    static String command(SongsModel song, File source, File cover, File output, String picture) throws Exception {
        return command(song, source, cover, output, picture, null);
    }

    /**
     * The FFmpeg arguments that copy [source] into [output] with the song's tags and cover.
     * [release], when known, adds the track and disc position, the album artist and the release
     * date (see {@link DownloadTrackInfo}); FFmpeg writes them as each container expects
     * (TRCK/TPOS/TPE2/TDRC in MP3, trkn/disk/aART/day in M4A, TRACKNUMBER and the like in FLAC and
     * Ogg).
     */
    static String command(SongsModel song, File source, File cover, File output, String picture,
            DownloadTrackInfo.Info release) throws Exception {
        String extension = MusicFolder.extension(output);
        boolean vorbis = ".ogg".equals(extension) || ".opus".equals(extension);
        List<String> args = new ArrayList<>();
        java.util.Collections.addAll(args, "-y", "-v", "error", "-i", quoted(source.getAbsolutePath()));
        if (cover != null && !vorbis) java.util.Collections.addAll(args, "-i", quoted(cover.getAbsolutePath()));
        java.util.Collections.addAll(args, "-map", "0:a:0", "-map_metadata", "0", "-c:a", ".flac".equals(extension) && !".flac".equals(MusicFolder.extension(source)) ? "flac" : "copy");
        if (cover != null && !vorbis) java.util.Collections.addAll(args, "-map", "1:v:0", "-c:v", "copy", "-disposition:v:0", "attached_pic", "-metadata:s:v", "title=\"Album cover\"", "-metadata:s:v", "comment=\"Cover (front)\"");
        if (cover == null) java.util.Collections.addAll(args, "-map", "0:v?", "-c:v", "copy");
        tag(args, "title", song.getTitle());
        tag(args, "artist", song.getSinger());
        tag(args, "album", song.getAlbum());
        String id = song.getSpotifyTrackId();
        if (id.matches("[A-Za-z0-9]{22}")) {
            tag(args, "SPOTIFY_TRACK_ID", id);
            tag(args, "URL", "https://open.spotify.com/track/" + id);
            tag(args, "SOURCE_URI", "spotify:track:" + id);
            tag(args, "comment", "https://open.spotify.com/track/" + id + " | Duration ms: " + song.getDurationMs());
        }
        tag(args, "TLEN", String.valueOf(song.getDurationMs()));
        if (release != null) {
            if (release.trackNumber != null) {
                tag(args, "track", release.trackTotal != null ? release.trackNumber + "/" + release.trackTotal : String.valueOf(release.trackNumber));
            }
            if (release.discNumber != null) tag(args, "disc", String.valueOf(release.discNumber));
            tag(args, "album_artist", release.albumArtist);
            tag(args, "date", release.releaseDate);
        }
        tag(args, "ITUNESADVISORY", song.getExplicit() ? "1" : "2");
        if (picture != null) tag(args, "METADATA_BLOCK_PICTURE", picture);
        if (".mp3".equals(extension)) java.util.Collections.addAll(args, "-id3v2_version", "3", "-write_id3v1", "0");
        if (".m4a".equals(extension) || ".mp4".equals(extension)) java.util.Collections.addAll(args, "-movflags", "+faststart");
        args.add(quoted(output.getAbsolutePath()));
        return String.join(" ", args);
    }

    private static File cover(Context context, SongsModel song) throws Exception {
        PlaybackArtwork.install(context);
        String url = song.getCoverUri();
        if (url.isEmpty()) return null;
        PlaybackArtwork.pin(url, true);
        return PlaybackArtwork.existingArtwork(url);
    }

    private static String picture(File cover) throws Exception {
        byte[] bytes = Files.readAllBytes(cover.toPath());
        if (bytes.length > 4 * 1024 * 1024) throw new IllegalArgumentException("Artwork too large");
        BitmapFactory.Options size = new BitmapFactory.Options(); size.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, size);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(output);
        byte[] mime = "image/jpeg".getBytes(StandardCharsets.US_ASCII);
        data.writeInt(3); data.writeInt(mime.length); data.write(mime); data.writeInt(0);
        data.writeInt(Math.max(0, size.outWidth)); data.writeInt(Math.max(0, size.outHeight)); data.writeInt(24); data.writeInt(0);
        data.writeInt(bytes.length); data.write(bytes);
        return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP);
    }

    static long duration(File file) throws Exception {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try { reader.setDataSource(file.getAbsolutePath()); return Long.parseLong(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)); }
        finally { reader.release(); }
    }

    private static Prepared kept(File source) {
        return new Prepared(source, Prepared.Status.KEPT);
    }

    /**
     * Writes the tags and artwork for one file into a temporary copy. The result says whether the
     * tags were written. When they were not, the original file is returned with a status that
     * tells the caller why: a time-limit hit is {@link Prepared.Status#TIMED_OUT}, so the repair pass
     * can retry the file later; any other failure is {@link Prepared.Status#FAILED}.
     */
    public static Prepared prepare(Context context, SongsModel song, File source, File hint) {
        File output = null;
        try {
            if (tagged(context, source)) return new Prepared(source, Prepared.Status.TAGGED);
            String extension = MusicFolder.extension(source);
            if (extension == null && hint != null) extension = MusicFolder.extension(hint);
            if (extension == null || !source.isFile() || source.length() == 0) return kept(source);
            long before = duration(source);
            if (before <= 0) return kept(source);
            if (extension.equals(".aac")) extension = ".m4a";
            if (extension.equals(".wav")) extension = ".flac";
            File artwork = cover(context, song);
            boolean missingCover = false;
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try { reader.setDataSource(source.getAbsolutePath()); missingCover = artwork == null && reader.getEmbeddedPicture() == null && !song.getCoverUri().isEmpty(); }
            finally { reader.release(); }
            if (missingCover) { Log.w("SpotishitTags", "cover unavailable; original audio retained for retry"); return kept(source); }
            output = File.createTempFile("spotishit-tags-", extension, context.getCacheDir());
            String block = artwork != null && (extension.equals(".ogg") || extension.equals(".opus")) ? picture(artwork) : null;
            DownloadTrackInfo.Info release = DownloadTrackInfo.lookup(song.getSpotifyTrackId());
            String command = command(song, source, artwork, output, block, release);
            Object tagged = NbStream.legacy("runFfmpeg", new Class[]{String.class}, command);
            if (tagged == null) {
                output.delete();
                Log.i("SpotishitTags", "no download provider for tagging; original audio retained");
                return kept(source);
            }
            if (FfmpegRun.timedOutOnThisThread()) {
                output.delete();
                Log.w("SpotishitTags", "metadata tags timed out after " + FfmpegRun.TIMEOUT_MS + " ms; original audio retained for a later start");
                return new Prepared(source, Prepared.Status.TIMED_OUT);
            }
            if (!Boolean.TRUE.equals(tagged) || output.length() == 0
                    || Math.abs(before - duration(output)) > 1500) throw new IllegalStateException("Tagged audio validation failed");
            if (artwork != null) {
                MediaMetadataRetriever check = new MediaMetadataRetriever();
                try { check.setDataSource(output.getAbsolutePath()); if (check.getEmbeddedPicture() == null) throw new IllegalStateException("Cover was not embedded"); }
                finally { check.release(); }
            }
            Log.i("SpotishitTags", "embedded artwork and known track metadata format=" + extension);
            boolean complete = release != null || !DownloadTrackInfo.isCatalogId(song.getSpotifyTrackId());
            return new Prepared(output, complete ? Prepared.Status.TAGGED : Prepared.Status.PARTLY);
        } catch (Throwable error) {
            if (output != null) output.delete();
            Log.w("SpotishitTags", "metadata repair deferred; original audio retained " + error.getClass().getSimpleName());
            return new Prepared(source, Prepared.Status.FAILED);
        }
    }
}
