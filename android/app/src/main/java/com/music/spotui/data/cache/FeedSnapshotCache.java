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

package com.music.spotui.data.cache;

import com.music.spotui.data.entity.AccountModel;
import com.music.spotui.data.entity.AlbumsModel;
import com.music.spotui.data.entity.ArtistsModel;
import com.music.spotui.data.entity.HomeFeedModel;
import com.music.spotui.data.entity.LibraryEntry;
import com.music.spotui.data.entity.SongsModel;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Saves offline library and feed data for a single account. */
public final class FeedSnapshotCache {
    private final File directory;
    private final File snapshotFile;
    private final File tempFile;
    private FeedSnapshot snapshot;
    private volatile String lastSaveError;

    public FeedSnapshotCache(File directory) {
        this.directory = Objects.requireNonNull(directory);
        snapshotFile = new File(directory, FeedSnapshot.FILE_NAME);
        tempFile = new File(directory, FeedSnapshot.TEMP_FILE_NAME);
        snapshot = load();
    }

    public String getLastSaveError() { return lastSaveError; }

    public HomeFeedModel home(String accountKey) {
        return read(accountKey, "home", FeedSnapshotJson.HOME);
    }

    public List<AlbumsModel> albums(String accountKey) {
        return read(accountKey, "albums", FeedSnapshotJson.list(FeedSnapshotJson.ALBUM));
    }

    public List<ArtistsModel> artists(String accountKey) {
        return read(accountKey, "artists", FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    public List<LibraryEntry> library(String accountKey) {
        return read(accountKey, "library", FeedSnapshotJson.list(FeedSnapshotJson.LIBRARY));
    }

    public List<ArtistsModel> followedArtists(String accountKey) {
        return read(accountKey, "followedArtists", FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    public AccountModel account(String accountKey) {
        return read(accountKey, "account", FeedSnapshotJson.ACCOUNT);
    }

    public List<SongsModel> likedSongs(String accountKey) {
        List<SongsModel> songs = read(accountKey, "likedSongs", FeedSnapshotJson.SONGS);
        return songs == null || songs.isEmpty() ? null : songs;
    }

    public synchronized List<SongsModel> playlistSongs(String accountKey, String playlistId) {
        return readEntry(accountKey, "playlistSongs", playlistId, FeedSnapshotJson.SONGS);
    }

    public synchronized AlbumsModel playlist(String accountKey, String playlistId) {
        return readEntry(accountKey, "playlists", playlistId, FeedSnapshotJson.ALBUM);
    }

    public void saveHome(String key, HomeFeedModel value) {
        save(key, "home", null, value, FeedSnapshotJson.HOME);
    }

    public void saveAlbums(String key, List<AlbumsModel> value) {
        save(key, "albums", null, value, FeedSnapshotJson.list(FeedSnapshotJson.ALBUM));
    }

    public void saveArtists(String key, List<ArtistsModel> value) {
        save(key, "artists", null, value, FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    public void saveLibrary(String key, List<LibraryEntry> value) {
        save(key, "library", null, value, FeedSnapshotJson.list(FeedSnapshotJson.LIBRARY));
    }

    public void saveFollowedArtists(String key, List<ArtistsModel> value) {
        save(key, "followedArtists", null, value, FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    public void saveAccount(String key, AccountModel value) {
        save(key, "account", null, value, FeedSnapshotJson.ACCOUNT);
    }

    /**
     * Saves the liked list, including an empty one. Skipping an empty list would
     * leave an older non-empty snapshot in place, and that snapshot would then be
     * shown again on the next open.
     */
    public void saveLikedSongs(String key, List<SongsModel> value) {
        save(key, "likedSongs", null, value, FeedSnapshotJson.SONGS);
    }

    public void savePlaylistSongs(String key, String playlistId, List<SongsModel> value) {
        save(key, "playlistSongs", Objects.requireNonNull(playlistId), value, FeedSnapshotJson.SONGS);
    }

    public void savePlaylist(String key, String playlistId, AlbumsModel value) {
        save(key, "playlists", Objects.requireNonNull(playlistId), value, FeedSnapshotJson.ALBUM);
    }

    public synchronized long likedSongsUpdatedAtMs(String accountKey) {
        if (!matches(accountKey)) return 0L;
        Object raw = snapshot.get("likedSongsUpdatedAtMs");
        return raw instanceof Number n ? n.longValue() : 0L;
    }

    public synchronized String likedSongsSignature(String accountKey) {
        if (!matches(accountKey)) return "";
        Object raw = snapshot.get("likedSongsSignature");
        return raw instanceof String s ? s : "";
    }

    public synchronized void saveLikedSongsMeta(String key, long updatedAtMs, String signature) {
        if (kotlin.text.StringsKt.isBlank(key)) return;
        try {
            FeedSnapshot updated = matches(key) ? snapshot.copy() : new FeedSnapshot(key);
            updated.put("likedSongsUpdatedAtMs", updatedAtMs);
            updated.put("likedSongsSignature", signature == null ? "" : signature);
            if (persist(updated)) snapshot = updated;
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    public synchronized void invalidateLikedSongs(String key) {
        saveLikedSongsMeta(key, 0L, "");
    }

    public synchronized long playlistUpdatedAtMs(String accountKey, String playlistId) {
        if (!matches(accountKey) || playlistId == null) return 0L;
        JSONObject entries = snapshot.entries("playlistUpdatedAtMs");
        return entries == null ? 0L : entries.optLong(playlistId, 0L);
    }

    public synchronized long playlistFullyRefreshedAtMs(String accountKey, String playlistId) {
        if (!matches(accountKey) || playlistId == null) return 0L;
        JSONObject entries = snapshot.entries("playlistFullyRefreshedAtMs");
        return entries == null ? 0L : entries.optLong(playlistId, 0L);
    }

    public synchronized String playlistSignature(String accountKey, String playlistId) {
        if (!matches(accountKey) || playlistId == null) return "";
        JSONObject entries = snapshot.entries("playlistSignatures");
        return entries == null ? "" : entries.optString(playlistId, "");
    }

    public synchronized void savePlaylistMeta(String key, String playlistId, long updatedAtMs, String signature, boolean fullRefresh) {
        if (kotlin.text.StringsKt.isBlank(key) || playlistId == null) return;
        try {
            FeedSnapshot updated = matches(key) ? snapshot.copy() : new FeedSnapshot(key);
            JSONObject times = updated.entries("playlistUpdatedAtMs");
            if (times == null) {
                times = new JSONObject();
                updated.put("playlistUpdatedAtMs", times);
            }
            times.put(playlistId, updatedAtMs);
            if (fullRefresh || updatedAtMs == 0L) {
                JSONObject fullTimes = updated.entries("playlistFullyRefreshedAtMs");
                if (fullTimes == null) {
                    fullTimes = new JSONObject();
                    updated.put("playlistFullyRefreshedAtMs", fullTimes);
                }
                fullTimes.put(playlistId, updatedAtMs);
            }
            JSONObject sigs = updated.entries("playlistSignatures");
            if (sigs == null) {
                sigs = new JSONObject();
                updated.put("playlistSignatures", sigs);
            }
            sigs.put(playlistId, signature == null ? "" : signature);
            if (persist(updated)) snapshot = updated;
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    public synchronized void invalidatePlaylist(String key, String playlistId) {
        savePlaylistMeta(key, playlistId, 0L, "", false);
    }

    public synchronized void clear() {
        snapshot = null;
        lastSaveError = null;
        delete(tempFile);
        delete(snapshotFile);
    }

    private boolean matches(String accountKey) {
        return !kotlin.text.StringsKt.isBlank(accountKey)
                && snapshot != null && snapshot.accountKey().equals(accountKey);
    }

    private synchronized <T> T read(String key, String category, FeedSnapshotJson.Codec<T> codec) {
        return matches(key) ? decode(snapshot.get(category), codec) : null;
    }

    private <T> T readEntry(String key, String category, String id, FeedSnapshotJson.Codec<T> codec) {
        if (!matches(key)) return null;
        JSONObject entries = snapshot.entries(category);
        return entries == null ? null : decode(entries.opt(id), codec);
    }

    private static <T> T decode(Object value, FeedSnapshotJson.Codec<T> codec) {
        if (value == null || value == JSONObject.NULL) return null;
        try {
            return codec.decode(value);
        } catch (JSONException | ClassCastException error) {
            return null;
        }
    }

    private synchronized <T> void save(String key, String category, String id, T value,
                                       FeedSnapshotJson.Codec<T> codec) {
        if (kotlin.text.StringsKt.isBlank(key)) return;
        try {
            FeedSnapshot updated = matches(key) ? snapshot.copy() : new FeedSnapshot(key);
            Object encoded = codec.encode(Objects.requireNonNull(value));
            if (id == null) {
                updated.put(category, encoded);
            } else {
                JSONObject entries = updated.entries(category);
                if (entries == null) {
                    entries = new JSONObject();
                    updated.put(category, entries);
                }
                entries.put(id, encoded);
            }
            if (persist(updated)) snapshot = updated;
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    private FeedSnapshot load() {
        delete(tempFile);
        if (!snapshotFile.isFile()) return null;
        try {
            String contents = new String(Files.readAllBytes(snapshotFile.toPath()), StandardCharsets.UTF_8);
            FeedSnapshot loaded = new FeedSnapshot(new JSONObject(contents));
            if (loaded.version() > FeedSnapshot.VERSION) throw new JSONException("Unsupported snapshot version");
            FeedSnapshotJson.validate(loaded);
            if (loaded.version() < FeedSnapshot.VERSION) {
                Object liked = loaded.get("likedSongs");
                if (liked instanceof JSONArray tracks && hasMissingCover(tracks)) loaded.put("likedSongs", null);
                JSONObject playlists = loaded.entries("playlistSongs");
                if (playlists != null) {
                    Iterator<String> ids = playlists.keys();
                    while (ids.hasNext()) {
                        if (hasMissingCover(playlists.getJSONArray(ids.next()))) ids.remove();
                    }
                }
                loaded.put("version", FeedSnapshot.VERSION);
                persist(loaded);
            }
            return loaded;
        } catch (IOException | JSONException | ClassCastException error) {
            File corrupt = new File(directory, FeedSnapshot.FILE_NAME + ".corrupt");
            delete(corrupt);
            try {
                snapshotFile.renameTo(corrupt);
            } catch (SecurityException ignored) { }
            return null;
        }
    }

    private static boolean hasMissingCover(JSONArray tracks) throws JSONException {
        for (int i = 0; i < tracks.length(); i++) {
            if (kotlin.text.StringsKt.isBlank(tracks.getJSONObject(i).getString("coverUri"))) return true;
        }
        return false;
    }

    private boolean persist(FeedSnapshot value) {
        lastSaveError = null;
        try {
            Files.createDirectories(directory.toPath());
            try (FileOutputStream output = new FileOutputStream(tempFile)) {
                output.write(value.encode().getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            try {
                Files.move(tempFile.toPath(), snapshotFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException unsupportedMove) {
                Files.move(tempFile.toPath(), snapshotFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | SecurityException error) {
            saveFailed(error);
            return false;
        }
    }

    private void saveFailed(Exception error) {
        lastSaveError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        delete(tempFile);
    }

    private static void delete(File path) {
        try { path.delete(); } catch (SecurityException ignored) { }
    }
}
