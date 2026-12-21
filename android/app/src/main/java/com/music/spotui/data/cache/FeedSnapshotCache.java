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

import android.util.Log;
import com.music.spotui.data.entity.AccountModel;
import com.music.spotui.data.entity.AlbumsModel;
import com.music.spotui.data.entity.ArtistsModel;
import com.music.spotui.data.entity.HomeFeedModel;
import com.music.spotui.data.entity.LibraryEntry;
import com.music.spotui.data.entity.SongsModel;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Saves offline library and feed data, in one folder per account.
 *
 * <p>Layout, under the snapshot directory:
 * <ul>
 *   <li>{@code catalog/<sha1 of login>/}: one folder per login, the session cookie's hash
 *   without the language (see {@link #ownerOf}).</li>
 *   <li>{@code catalog/<sha1 of login>/<sha1 of key>/index.json}: one folder per language of the
 *   login (the account key includes the language), holding the account key, the refresh times,
 *   signatures and incomplete marks of Liked Songs and each playlist. Only the index of the
 *   folder in use is kept in memory.</li>
 *   <li>{@code .../parts/c-<name>.json}: one file per category (home, albums, artists, library,
 *   followed artists, account, Liked Songs, playlist headers), and
 *   {@code .../parts/s-<sha1 of id>.json}: one file per saved playlist track list.</li>
 * </ul>
 * Each part records the account and key it was written for and is checked against both when
 * read. Lists are read from disk when asked for, so the catalog is not held in memory as a whole,
 * and a save rewrites only the part that changed.
 *
 * <p>An account change, a sign-in or a language change removes nothing. The folders of at most
 * {@link #MAX_ACCOUNTS} logins are kept: the signed-in login and the logins used most recently.
 * A login counts once, whatever the number of its languages, and its language folders are kept
 * and removed together. Which login folder is removed is decided, and the folder moved aside,
 * while the signed-in account cannot change (see {@link #pruneLogins}); the folder of the
 * signed-in login is never removed. An explicit sign-out removes that login's folders
 * ({@link #removeLogin}).
 *
 * <p>{@code feeds.json}, the single file of older builds (version 3), is imported once into the
 * folder of the account it names, and only when that folder does not exist yet; an existing
 * folder is never merged with it. The import is assembled in a staging folder and put in place
 * in one step. The file itself is kept for an older build installed again, and its size and
 * modification time are recorded once it was looked at, so later starts do not read it again
 * unless it changed. Folders and files that development builds of the per-list layout left
 * behind are removed when the catalog is opened; the catalog is a cache and is loaded again
 * online.
 *
 * <p>Damage is contained: a missing or damaged index is rebuilt from the parts (their refresh
 * times are marked stale), and a read error that may be temporary never removes data; the
 * account's folder is then read-only until it can be read again (see {@link #retryIfReadOnly}).
 * A list stored while it was still loading is recorded as incomplete before it is written, so
 * it is never taken for a complete, fresh list, and it never replaces a complete stored list.
 * When an account key supplier is given, saves for any other key (a request that started before
 * a sign-out, an account switch or a language change) are ignored, and so are all saves while the
 * supplier cannot answer. Track lists of playlists and albums outside the account's library are
 * limited to {@link #MAX_OTHER_PLAYLISTS} per account folder; the list opened least recently is
 * removed first.
 */
public final class FeedSnapshotCache {
    private static final String TAG = "FeedSnapshot";

    /** Version of the per-list part and index files. */
    static final int FORMAT = 4;
    /** Logins whose folders are kept: the signed-in login and the logins used before it most recently. */
    static final int MAX_ACCOUNTS = 3;
    /** Saved track lists per account folder of playlists and albums that are not in its library. */
    static final int MAX_OTHER_PLAYLISTS = 50;
    /** Folder, under the snapshot directory, that holds one folder per login. */
    static final String CATALOG = "catalog";
    /** File recording the size, modification time and account key of the {@code feeds.json} looked at last. */
    static final String SIGNATURE = "legacy-signature.json";

    /**
     * Files and folders of development builds of the per-list layout, under the snapshot
     * directory. They are removed when the catalog is opened.
     */
    private static final String[] LEFTOVERS = {"v4", "v4.tmp", "v4.old", "accounts", "legacy.pending",
            "legacy-imported.json", "index.json.corrupt", FeedSnapshot.FILE_NAME + ".corrupt", FeedSnapshot.TEMP_FILE_NAME};

    private static final String[] CATEGORIES =
            {"home", "albums", "artists", "library", "followedArtists", "account", "likedSongs"};
    private static final String HEADERS = "playlists";
    private static final String LIKED = "likedSongs";
    private static final String LIBRARY = "library";
    /** Index entry naming the lists stored while they were still loading, with their row counts (see {@link #saveSongs}). */
    private static final String INCOMPLETE = "incompleteLists";
    /** Folder of the records written by {@link #markRemoval}. */
    private static final String REMOVALS = "removals";
    private static final String[] PLAYLIST_META =
            {"playlistUpdatedAtMs", "playlistFullyRefreshedAtMs", "playlistSignatures"};
    /** At most this many damaged files, and this many bytes of them, are kept per folder. */
    private static final int QUARANTINE_FILES = 4;
    private static final long QUARANTINE_BYTES = 8L * 1024 * 1024;
    /** Longest wait between attempts to import {@code feeds.json} after an attempt failed. */
    private static final long MAX_IMPORT_WAIT_MS = 30 * 60_000L;

    /** How the index file of the account folder in use looked when it was read. */
    private enum IndexState { MISSING, OK, DAMAGED, UNREADABLE }

    private final File directory;
    private final File legacyFile;
    private final File catalog;
    private final File signatureFile;
    /** Records of sign-outs whose catalog removal has not finished (see {@link #markRemoval}). */
    private final File removals;
    /** Returns the key of the signed-in account, or null when saves are not checked against it. */
    private final Supplier<String> liveAccount;
    /** Runs a short step while the signed-in account cannot change (see {@link #pruneLogins}). */
    private final Consumer<Runnable> underSession;

    /** Key of the account whose folder is in use, or null before the first access. */
    private String selectedKey;
    private File selectedLogin;
    private File selectedDir;
    private File parts;
    private File indexFile;
    /** Whether the use of the folder in use was recorded (see {@link #markUsed}). */
    private boolean usedMarked;

    /**
     * The name of the login folder for which this instance last pruned the logins beyond
     * {@link #MAX_ACCOUNTS} (see {@link #partWritten}). Pruning runs after the first part this
     * instance writes for a login, whether the folder was created now or before a restart, so an
     * empty new login never removes a populated one and an index-only login that stores its first
     * list after a reopen is counted then.
     */
    private String prunedFor;
    /** Whether a read already checked if the folder in use belongs to the signed-in account. */
    private boolean useChecked;
    /** The index of the account in use, or null when nothing is saved for it. */
    private JSONObject index;
    /** Playlist headers of the account in use, loaded from their part on first use. */
    private JSONObject headers;
    /** Keys of lists whose last write failed; their refresh times are kept stale until one succeeds. */
    private final Set<String> unsavedLists = new HashSet<>();
    /**
     * Set when the index or the parts of the account in use could not be read because of a read
     * error that may be temporary. Saves are then skipped, so nothing is replaced or removed on
     * the strength of a failed read, until the folder is read again successfully (see
     * {@link #retryIfReadOnly}).
     */
    private boolean readOnly;
    /** When {@link #readOnly} was last set, from {@link System#nanoTime()}. */
    private long readOnlySinceNs;
    /** How long a read-only folder, or a failed import, waits before it is tried again. Changed only by tests. */
    static volatile long readOnlyRetryMs = 30_000L;
    private IndexState indexState = IndexState.MISSING;
    /** Set when {@code feeds.json} could not be imported and is tried again (see {@link #retryImport}). */
    private boolean importPending;
    private long importRetryAtNs;
    /** The wait before the next import attempt; it doubles after each failed attempt. */
    private long importWaitMs;
    private volatile String lastSaveError;

    public FeedSnapshotCache(File directory) {
        this(directory, null, null);
    }

    /**
     * @param liveAccount returns the snapshot key of the signed-in account. Saves for any other
     *     key are ignored, so a late response for a previous account or language cannot replace
     *     the current account's catalog. Null disables the check (used by tests).
     */
    public FeedSnapshotCache(File directory, Supplier<String> liveAccount) {
        this(directory, liveAccount, null);
    }

    /**
     * @param underSession runs a step while the signed-in account cannot change: the account
     *     session's lock. Folders are created and removed under it, so the folder of an account
     *     that signs in meanwhile is never removed. It must not call back into this catalog.
     *     Null runs the step directly (used by tests).
     */
    public FeedSnapshotCache(File directory, Supplier<String> liveAccount, Consumer<Runnable> underSession) {
        this.directory = Objects.requireNonNull(directory);
        this.liveAccount = liveAccount;
        this.underSession = underSession == null ? Runnable::run : underSession;
        legacyFile = new File(directory, FeedSnapshot.FILE_NAME);
        catalog = new File(directory, CATALOG);
        signatureFile = new File(directory, SIGNATURE);
        removals = new File(directory, REMOVALS);
        synchronized (this) {
            removeLeftovers();
            finishRemovals();
            importLegacy();
            pruneLogins(null);
        }
    }

    public String getLastSaveError() {
        return lastSaveError;
    }

    /**
     * The login an account key belongs to: the key without the language suffix that
     * {@code Lang.scope} adds to the 64-character cookie hash. Any other key is its own login.
     */
    static String ownerOf(String accountKey) {
        if (accountKey.length() > 65 && accountKey.charAt(64) == '-' && isHex(accountKey, 64)) {
            return accountKey.substring(0, 64);
        }
        return accountKey;
    }

    /** The folder that holds the catalog of [accountKey] under the snapshot [directory]. */
    static File folderOf(File directory, String accountKey) {
        return new File(new File(new File(directory, CATALOG), sha1(ownerOf(accountKey))), sha1(accountKey));
    }

    // ------------------------------------------------------------------------------------
    // Reads
    // ------------------------------------------------------------------------------------

    public synchronized HomeFeedModel home(String accountKey) {
        return readPart(accountKey, "home", FeedSnapshotJson.HOME);
    }

    public synchronized List<AlbumsModel> albums(String accountKey) {
        return readPart(accountKey, "albums", FeedSnapshotJson.list(FeedSnapshotJson.ALBUM));
    }

    public synchronized List<ArtistsModel> artists(String accountKey) {
        return readPart(accountKey, "artists", FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    public synchronized List<LibraryEntry> library(String accountKey) {
        return readPart(accountKey, LIBRARY, FeedSnapshotJson.list(FeedSnapshotJson.LIBRARY));
    }

    public synchronized List<ArtistsModel> followedArtists(String accountKey) {
        return readPart(accountKey, "followedArtists", FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    public synchronized AccountModel account(String accountKey) {
        return readPart(accountKey, "account", FeedSnapshotJson.ACCOUNT);
    }

    public synchronized List<SongsModel> likedSongs(String accountKey) {
        List<SongsModel> songs = readSongs(accountKey, LIKED);
        return songs == null || songs.isEmpty() ? null : songs;
    }

    public synchronized List<SongsModel> playlistSongs(String accountKey, String playlistId) {
        if (playlistId == null) return null;
        return readSongs(accountKey, playlistKey(playlistId));
    }

    public synchronized AlbumsModel playlist(String accountKey, String playlistId) {
        if (playlistId == null || !matches(accountKey)) return null;
        JSONObject all = headers();
        return all == null ? null : decode(all.opt(playlistId), FeedSnapshotJson.ALBUM);
    }

    /**
     * A part another screen keeps for the account, such as the rows of a Home filter chip, saved
     * as JSON under [name] (see {@link #saveExtra}). Null when none was saved for this account,
     * the name is not valid, or the part cannot be read now. It lives in the account's folder, so
     * it is removed with the folder when that login signs out.
     */
    public synchronized JSONObject extra(String accountKey, String name) {
        if (!validExtraName(name)) return null;
        return readPart(accountKey, EXTRA_PREFIX + name, RAW_OBJECT);
    }

    /** Saves [value] as the part [name] of the account [key]; see {@link #extra}. Returns whether it was written. */
    public synchronized boolean saveExtra(String key, String name, JSONObject value) {
        if (!validExtraName(name) || value == null) return false;
        return savePart(key, EXTRA_PREFIX + name, value, RAW_OBJECT);
    }

    /** Prefix of the parts saved by {@link #saveExtra}, so they never share a name with a category. */
    private static final String EXTRA_PREFIX = "x-";

    /** Names of extra parts: lower-case letters, digits and hyphens, so each is a plain file name. */
    private static boolean validExtraName(String name) {
        return name != null && name.matches("[a-z0-9-]{1,48}");
    }

    /** A song as JSON, in the form the catalog stores it, for parts saved by {@link #saveExtra}. */
    public static JSONObject songJson(SongsModel song) throws JSONException {
        return (JSONObject) FeedSnapshotJson.SONG.encode(song);
    }

    /** A song read back from {@link #songJson}. */
    public static SongsModel songFromJson(JSONObject json) throws JSONException {
        return FeedSnapshotJson.SONG.decode(json);
    }

    // ------------------------------------------------------------------------------------
    // Saves
    // ------------------------------------------------------------------------------------

    public synchronized void saveHome(String key, HomeFeedModel value) {
        savePart(key, "home", value, FeedSnapshotJson.HOME);
    }

    public synchronized void saveAlbums(String key, List<AlbumsModel> value) {
        savePart(key, "albums", value, FeedSnapshotJson.list(FeedSnapshotJson.ALBUM));
    }

    public synchronized void saveArtists(String key, List<ArtistsModel> value) {
        savePart(key, "artists", value, FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    /** Saves the library; the saved lists outside the new library are then limited (see {@link #prunePlaylists}). */
    public synchronized void saveLibrary(String key, List<LibraryEntry> value) {
        if (savePart(key, LIBRARY, value, FeedSnapshotJson.list(FeedSnapshotJson.LIBRARY))) prunePlaylists(key, null);
    }

    public synchronized void saveFollowedArtists(String key, List<ArtistsModel> value) {
        savePart(key, "followedArtists", value, FeedSnapshotJson.list(FeedSnapshotJson.ARTIST));
    }

    public synchronized void saveAccount(String key, AccountModel value) {
        savePart(key, "account", value, FeedSnapshotJson.ACCOUNT);
    }

    /**
     * Saves the complete liked list, including an empty one. Skipping an empty list would leave
     * an older non-empty snapshot in place, and that snapshot would then be shown again on the
     * next open. Returns true when the list was written; the caller records its refresh time only
     * then.
     */
    public synchronized boolean saveLikedSongs(String key, List<SongsModel> value) {
        return saveSongs(key, LIKED, value, false);
    }

    /**
     * Saves the part of the liked list loaded so far, while loading continues or after it
     * stopped early, when no list is stored or the stored list is itself such a part (see
     * {@link #saveSongs}). The list is stored for offline use, and its refresh time is cleared so
     * it is never taken for a complete, fresh list.
     */
    public synchronized boolean savePartialLikedSongs(String key, List<SongsModel> value) {
        return saveSongs(key, LIKED, value, true);
    }

    /** Saves a complete playlist track list; returns true when it was written. */
    public synchronized boolean savePlaylistSongs(String key, String playlistId, List<SongsModel> value) {
        Objects.requireNonNull(playlistId);
        return saveSongs(key, playlistKey(playlistId), value, false);
    }

    /**
     * Saves the rows of a playlist loaded so far, under the same rule as
     * {@link #savePartialLikedSongs}. The playlist's refresh times are cleared so the stored list
     * is never taken for a complete one.
     */
    public synchronized boolean savePartialPlaylistSongs(String key, String playlistId, List<SongsModel> value) {
        Objects.requireNonNull(playlistId);
        return saveSongs(key, playlistKey(playlistId), value, true);
    }

    public synchronized void savePlaylist(String key, String playlistId, AlbumsModel value) {
        Objects.requireNonNull(playlistId);
        if (!ensureAccount(key)) return;
        try {
            JSONObject current = headersForUpdate();
            JSONObject updated = current == null ? new JSONObject() : shallowCopy(current);
            updated.put(playlistId, FeedSnapshotJson.ALBUM.encode(Objects.requireNonNull(value)));
            if (writeJsonPart(categoryFile(HEADERS), key, HEADERS, updated)) {
                headers = updated;
                partWritten();
            }
        } catch (IOException error) {
            // The stored headers exist but could not be read now; writing would drop the others.
            saveFailed(error);
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    /**
     * A value that changes whenever the stored Liked Songs list of {@code accountKey} is rewritten:
     * the account with the size and modification time of its file, or an empty string when no list
     * is stored. The file is not opened.
     */
    public synchronized String likedSongsStamp(String accountKey) {
        if (!matches(accountKey)) return "";
        File file = songFile(LIKED);
        long length = file.length();
        return length == 0L ? "" : accountKey + "|" + length + "|" + file.lastModified();
    }

    public synchronized long likedSongsUpdatedAtMs(String accountKey) {
        if (!matches(accountKey)) return 0L;
        return index.optLong("likedSongsUpdatedAtMs", 0L);
    }

    public synchronized String likedSongsSignature(String accountKey) {
        if (!matches(accountKey)) return "";
        Object raw = index.opt("likedSongsSignature");
        return raw instanceof String s ? s : "";
    }

    /**
     * Records when Liked Songs was last confirmed and its signature. While the list's last write
     * failed, or the stored list is incomplete, the time is stored as 0 and the signature as
     * empty, so a list that is not on disk in full is never marked fresh.
     */
    public synchronized void saveLikedSongsMeta(String key, long updatedAtMs, String signature) {
        if (!ensureAccount(key)) return;
        boolean unsaved = unsavedLists.contains(LIKED) || isIncomplete(index, LIKED);
        try {
            JSONObject updated = shallowCopy(index);
            updated.put("likedSongsUpdatedAtMs", unsaved ? 0L : updatedAtMs);
            updated.put("likedSongsSignature", unsaved || signature == null ? "" : signature);
            if (writeIndex(updated)) index = updated;
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    /**
     * Removes the songs whose local id is in [songIds] from the stored liked list of [key], as it
     * is stored now, keeping it complete or partial as it was. Returns true when the list was
     * rewritten, held none of them or is not stored; false when it could not be rewritten.
     */
    public synchronized boolean removeLikedSongs(String key, Set<String> songIds) {
        return removeSongs(key, LIKED, song -> songIds.contains(String.valueOf(song.getId())));
    }

    /**
     * Removes the rows whose track id is in [trackIds] from the stored list of [playlistId] for
     * [key], under the same rule as {@link #removeLikedSongs}.
     */
    public synchronized boolean removePlaylistTracks(String key, String playlistId, Set<String> trackIds) {
        Objects.requireNonNull(playlistId);
        return removeSongs(key, playlistKey(playlistId), song -> trackIds.contains(song.getSpotifyTrackId()));
    }

    /**
     * Rewrites the stored list of [playlistId] for [key] with [edit] applied to it as it is stored
     * now (a change made in the app, such as a new order), keeping it complete or partial as it
     * was. Returns true when the list was rewritten, did not change or is not stored; false when
     * it could not be rewritten, in which case it is marked stale.
     */
    public synchronized boolean editPlaylistTracks(String key, String playlistId, java.util.function.UnaryOperator<List<SongsModel>> edit) {
        Objects.requireNonNull(playlistId);
        String partKey = playlistKey(playlistId);
        List<SongsModel> stored = readSongs(key, partKey);
        if (stored == null) return true;
        List<SongsModel> edited = edit.apply(stored);
        if (edited == null || edited.equals(stored)) return true;
        return writeEdited(key, partKey, edited);
    }

    /**
     * Filters the stored list under [partKey] and writes it back with the complete or partial mark
     * it had, so a removal never turns a partial list into a complete one. A failed write marks the
     * list stale, so it is read again from the library.
     */
    private boolean removeSongs(String key, String partKey, java.util.function.Predicate<SongsModel> removed) {
        List<SongsModel> stored = readSongs(key, partKey);
        if (stored == null) return true;
        List<SongsModel> remaining = new ArrayList<>(stored.size());
        for (SongsModel song : stored) {
            if (!removed.test(song)) remaining.add(song);
        }
        if (remaining.size() == stored.size()) return true;
        return writeEdited(key, partKey, remaining);
    }

    /** Writes [remaining] under [partKey] with the complete or partial mark the stored list had. */
    private boolean writeEdited(String key, String partKey, List<SongsModel> remaining) {
        if (!ensureAccount(key)) return false;
        File file = songFile(partKey);
        boolean partial = file.exists() && storedPartialRows(file) != Integer.MAX_VALUE;
        boolean written = writeSongPart(file, key, partKey, remaining, partial);
        if (!written) {
            unsavedLists.add(partKey);
            markStale(partKey);
        }
        return written;
    }

    public synchronized void invalidateLikedSongs(String key) {
        saveLikedSongsMeta(key, 0L, "");
    }

    public synchronized long playlistUpdatedAtMs(String accountKey, String playlistId) {
        if (playlistId == null || !matches(accountKey)) return 0L;
        JSONObject entries = index.optJSONObject("playlistUpdatedAtMs");
        return entries == null ? 0L : entries.optLong(playlistId, 0L);
    }

    public synchronized long playlistFullyRefreshedAtMs(String accountKey, String playlistId) {
        if (playlistId == null || !matches(accountKey)) return 0L;
        JSONObject entries = index.optJSONObject("playlistFullyRefreshedAtMs");
        return entries == null ? 0L : entries.optLong(playlistId, 0L);
    }

    public synchronized String playlistSignature(String accountKey, String playlistId) {
        if (playlistId == null || !matches(accountKey)) return "";
        JSONObject entries = index.optJSONObject("playlistSignatures");
        return entries == null ? "" : entries.optString(playlistId, "");
    }

    /**
     * Records when a playlist was last confirmed and its signature. While the playlist's last
     * list write failed, or the stored list is incomplete, it is recorded as stale instead (time
     * 0, empty signature).
     */
    public synchronized void savePlaylistMeta(String key, String playlistId, long updatedAtMs, String signature, boolean fullRefresh) {
        if (playlistId == null || !ensureAccount(key)) return;
        boolean unsaved = unsavedLists.contains(playlistKey(playlistId)) || isIncomplete(index, playlistKey(playlistId));
        long time = unsaved ? 0L : updatedAtMs;
        try {
            JSONObject updated = shallowCopy(index);
            putNested(updated, "playlistUpdatedAtMs", playlistId, time);
            if (fullRefresh || time == 0L) {
                putNested(updated, "playlistFullyRefreshedAtMs", playlistId, time);
            }
            putNested(updated, "playlistSignatures", playlistId, unsaved || signature == null ? "" : signature);
            if (writeIndex(updated)) index = updated;
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    public synchronized void invalidatePlaylist(String key, String playlistId) {
        savePlaylistMeta(key, playlistId, 0L, "", false);
    }

    /**
     * Records that the catalog of the login [owner] is to be removed after an explicit sign-out,
     * before the removal itself runs on another thread. When the removal does not finish (a step
     * fails, or the process stops first), the next start of the catalog runs it again before
     * {@code feeds.json} is imported. The record is dropped once the removal finishes, or when
     * [owner] is the signed-in login again. Returns false when the record could not be written.
     */
    public static boolean markRemoval(File directory, String owner) {
        if (isBlank(owner)) return false;
        File folder = new File(directory, REMOVALS);
        File record = new File(folder, sha1(owner));
        File staged = new File(folder, record.getName() + ".tmp");
        try {
            Files.createDirectories(folder.toPath());
            Files.write(staged.toPath(), owner.getBytes(StandardCharsets.UTF_8));
            Files.move(staged.toPath(), record.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException | SecurityException error) {
            delete(staged);
            log("record of a pending catalog removal could not be written: " + error.getMessage());
            return false;
        }
    }

    /**
     * Drops the record of a pending removal of the login [owner]'s catalog, for a sign-in of that
     * login (H38). The caller holds the session lock that {@link #removeLogin} uses for its last
     * check, so a removal that starts after this call removes nothing. Returns true when no
     * record is left.
     */
    public static boolean cancelRemoval(File directory, String owner) {
        if (isBlank(owner)) return true;
        File record = new File(new File(directory, REMOVALS), sha1(owner));
        if (!record.exists()) return true;
        delete(record);
        if (record.exists()) {
            log("record of a pending catalog removal could not be dropped for a login that signed in again");
            return false;
        }
        log("pending catalog removal cancelled: the login signed in again");
        return true;
    }

    /**
     * Removes the catalog of the login [owner] in every language, for an explicit sign-out, and
     * {@code feeds.json} when the file itself names that login. Nothing is removed while [owner]
     * is signed in, or while the signed-in account cannot be told; that check, the move of the
     * login's folder aside and the removal of {@code feeds.json} each happen while the signed-in
     * account cannot change. The folder is moved aside under a name no other removal uses and
     * deleted afterwards. Each step that fails is logged and leaves the record written by
     * {@link #markRemoval}, so the removal is tried again at the next start. Returns true when
     * every step finished.
     */
    public synchronized boolean removeLogin(String owner) {
        if (isBlank(owner)) return false;
        // The record is the one authority for a removal: a login that was used again after its
        // sign-out dropped it (see markUsed), so a removal that starts late leaves it alone.
        if (!removalPending(owner)) {
            log("offline catalog removal is no longer requested for this login; nothing was removed");
            return true;
        }
        String name = sha1(owner);
        File login = new File(catalog, name);
        boolean[] allowed = {false};
        File[] detached = {null};
        underSession.accept(() -> {
            if (!mayRemove(owner) || !removalPending(owner)) return;
            allowed[0] = true;
            if (!login.exists()) return;
            File gone = detachedName(name);
            if (rename(login, gone)) detached[0] = gone;
        });
        if (!allowed[0]) {
            if (isLiveLogin(owner)) dropRemoval(owner);
            log("offline catalog of a login that is signed in, or while the signed-in account cannot be told, was kept");
            return false;
        }
        if (selectedLogin != null && selectedLogin.getName().equals(name)) resetSelection();
        if (detached[0] != null) deleteTree(detached[0]);
        boolean finished = true;
        if (login.exists()) {
            finished = false;
            log("offline catalog folder of a login that signed out could not be moved aside; it is tried again at the next start");
        }
        if (!removeLegacyOf(owner)) finished = false;
        if (!finished) return false;
        dropRemoval(owner);
        log("offline catalog of a login that signed out was removed");
        return true;
    }

    /** True when the catalog of [owner] may be removed: someone else, or nobody, is signed in. */
    private boolean mayRemove(String owner) {
        String live = liveAccount == null ? "" : liveAccountNow();
        return live != null && (isBlank(live) || !ownerOf(live).equals(owner));
    }

    private boolean isLiveLogin(String owner) {
        String live = liveAccountNow();
        return !isBlank(live) && ownerOf(live).equals(owner);
    }

    /**
     * Removes {@code feeds.json} when the file itself names the login [owner]. The account key is
     * read from the file, not from the record of its size and time, because a file put back
     * with the same size and time may belong to another login. A file whose owner cannot be
     * told because it is damaged is kept. The file is removed while the signed-in account cannot
     * change, and only if it is unchanged since it was read. Returns false when the file could
     * not be read now or not be removed, so the removal is tried again.
     */
    private boolean removeLegacyOf(String owner) {
        if (!legacyFile.isFile()) return true;
        long size = legacyFile.length();
        long modified = legacyFile.lastModified();
        String account;
        try (Reader reader = reader(legacyFile)) {
            account = SongListJson.topLevelString(reader, "accountKey");
        } catch (SongListJson.Malformed damaged) {
            log("offline catalog file of an older build was kept: its account cannot be read");
            return true;
        } catch (FileNotFoundException missing) {
            if (!legacyFile.exists()) return true;
            log("offline catalog file of an older build could not be read now; its removal is tried again at the next start");
            return false;
        } catch (IOException | RuntimeException readError) {
            log("offline catalog file of an older build could not be read now; its removal is tried again at the next start");
            return false;
        }
        if (isBlank(account) || !ownerOf(account).equals(owner)) return true;
        boolean[] removed = {false};
        underSession.accept(() -> {
            if (!mayRemove(owner)) return;
            if (legacyFile.length() != size || legacyFile.lastModified() != modified) return;
            try {
                removed[0] = legacyFile.delete();
            } catch (SecurityException denied) {
                removed[0] = false;
            }
        });
        if (!removed[0]) {
            log("offline catalog file of an older build of a login that signed out was kept; its removal is tried again at the next start");
            return false;
        }
        delete(signatureFile);
        return true;
    }

    /** Runs the removals recorded by {@link #markRemoval} that did not finish. */
    private void finishRemovals() {
        File[] records = removals.listFiles();
        if (records == null) return;
        for (File record : records) {
            String name = record.getName();
            if (!record.isFile() || !isHex(name, 40) || name.length() != 40) {
                deleteTree(record);
                continue;
            }
            String owner;
            try {
                owner = new String(Files.readAllBytes(record.toPath()), StandardCharsets.UTF_8).trim();
            } catch (IOException | SecurityException readError) {
                log("record of a pending catalog removal could not be read now: " + readError.getMessage());
                continue;
            }
            if (isBlank(owner) || !sha1(owner).equals(name)) {
                delete(record);
                continue;
            }
            log("offline catalog removal of a login that signed out is run again");
            removeLogin(owner);
        }
    }

    /** True while a removal of [owner]'s catalog is recorded (see {@link #markRemoval}). */
    private boolean removalPending(String owner) {
        return !isBlank(owner) && new File(removals, sha1(owner)).isFile();
    }

    /** Drops the record of a pending removal of [owner]'s catalog, if there is one. */
    private void dropRemoval(String owner) {
        delete(new File(removals, sha1(owner)));
    }

    /** A name under the catalog that no other removal uses, for a login folder moved aside. */
    private File detachedName(String name) {
        return new File(catalog, name + "." + System.nanoTime() + ".gone");
    }

    // ------------------------------------------------------------------------------------
    // The account folder in use
    // ------------------------------------------------------------------------------------

    /**
     * True when [accountKey]'s folder holds an index. Selects that folder first; reads never
     * create a folder and never touch another account's folder.
     */
    private boolean matches(String accountKey) {
        if (isBlank(accountKey)) return false;
        retryImport();
        select(accountKey);
        retryIfReadOnly();
        if (index == null) return false;
        // Reading the catalog of the signed-in account counts as using it (see pruneLogins).
        if (!usedMarked && !useChecked) {
            useChecked = true;
            if (isLiveAccount(accountKey)) markUsed();
        }
        return accountKey.equals(index.optString("accountKey"));
    }

    /** Makes [key]'s folder the one in use and reads its index; nothing is created. */
    private void select(String key) {
        if (key.equals(selectedKey)) return;
        selectedKey = key;
        selectedDir = folderOf(directory, key);
        selectedLogin = selectedDir.getParentFile();
        parts = new File(selectedDir, "parts");
        indexFile = new File(selectedDir, "index.json");
        usedMarked = false;
        useChecked = false;
        loadSelected();
    }

    /** Forgets the folder in use, so the next access reads it again. */
    private void resetSelection() {
        selectedKey = null;
        selectedLogin = null;
        selectedDir = null;
        parts = null;
        indexFile = null;
        usedMarked = false;
        useChecked = false;
        index = null;
        headers = null;
        unsavedLists.clear();
        readOnly = false;
        indexState = IndexState.MISSING;
    }

    /** Reads the index of the folder in use, rebuilding it from the parts when it is missing or damaged. */
    private void loadSelected() {
        index = null;
        headers = null;
        unsavedLists.clear();
        readOnly = false;
        indexState = IndexState.MISSING;
        if (!selectedDir.isDirectory()) return;
        removeTemporaryParts(parts);
        delete(new File(selectedDir, "index.json.tmp"));
        JSONObject loaded = readIndexFile();
        if (indexState == IndexState.UNREADABLE) {
            // A read error is not proof that the index is gone, so nothing is rebuilt or removed.
            enterReadOnly("offline catalog index could not be read");
            return;
        }
        if (loaded == null) {
            loaded = rebuildIndex(selectedKey);
            if (indexState == IndexState.UNREADABLE) {
                enterReadOnly("offline catalog parts could not all be read");
                return;
            }
        }
        index = loaded;
    }

    /**
     * Reads the folder in use again when an earlier read failed with an error that may be
     * temporary and {@link #readOnlyRetryMs} has passed since. On success the folder is usable
     * again without a restart; otherwise it stays read-only and the next retry waits again.
     */
    private void retryIfReadOnly() {
        if (!readOnly || System.nanoTime() - readOnlySinceNs < readOnlyRetryMs * 1_000_000L) return;
        log("offline catalog is read again after an earlier read error");
        loadSelected();
    }

    /** Skips every save to the folder in use until it can be read again (see {@link #readOnly}). */
    private void enterReadOnly(String reason) {
        readOnly = true;
        readOnlySinceNs = System.nanoTime();
        log(reason + "; nothing is changed until it can be read again");
    }

    /** Records that the folder in use, and its login, were used now; the logins used most recently are kept. */
    private void markUsed() {
        usedMarked = true;
        // The login is in use again, so a removal recorded at an earlier sign-out no longer applies.
        dropRemoval(ownerOf(selectedKey));
        long now = System.currentTimeMillis();
        try {
            if (selectedDir.isDirectory()) selectedDir.setLastModified(now);
            if (selectedLogin.isDirectory()) selectedLogin.setLastModified(now);
        } catch (SecurityException ignored) {
            // Only the order in which folders are removed depends on it.
        }
    }

    /**
     * The signed-in account's key, an empty string when nobody is signed in, or null when it
     * cannot be told now (the supplier failed) or no supplier was given.
     */
    private String liveAccountNow() {
        Supplier<String> live = liveAccount;
        if (live == null) return null;
        try {
            String current = live.get();
            return current == null ? "" : current;
        } catch (RuntimeException error) {
            log("signed-in account could not be read: " + error.getMessage());
            return null;
        }
    }

    /**
     * True when [key] is the signed-in account's key, or when no supplier was given. When the
     * supplier cannot answer, the save is refused, because its owner cannot be confirmed.
     */
    private boolean isLiveAccount(String key) {
        if (liveAccount == null) return true;
        return key != null && key.equals(liveAccountNow());
    }

    /** True when [owner] records the list under [partKey] as written while it was still loading. */
    private static boolean isIncomplete(JSONObject owner, String partKey) {
        JSONObject flags = owner == null ? null : owner.optJSONObject(INCOMPLETE);
        return flags != null && flags.has(partKey);
    }

    /**
     * Makes [key]'s folder the one in use before a save. Saves for a key that is not the
     * signed-in account's are refused. A folder that holds no index yet gets a new one; a
     * missing folder is created only while [key] is still the signed-in account's key; when its
     * first index cannot be written, the folders created for it are removed again if they hold
     * nothing. When the login's folder is new, the folders of logins used least recently beyond
     * {@link #MAX_ACCOUNTS} are removed once its first part is written (see {@link #partWritten}).
     */
    private boolean ensureAccount(String key) {
        if (isBlank(key)) return false;
        retryImport();
        if (!isLiveAccount(key)) {
            log("offline catalog save for an account or language that is no longer signed in was ignored");
            return false;
        }
        select(key);
        retryIfReadOnly();
        if (readOnly) {
            lastSaveError = "The offline catalog could not be read; saving resumes when it can be read again";
            return false;
        }
        if (index == null) {
            boolean newLogin = !selectedLogin.exists();
            if (!selectedDir.isDirectory() && !createFolder(key)) return false;
            try {
                JSONObject fresh = newIndex(key);
                if (!writeIndex(fresh)) {
                    // An empty folder left behind would count as a stored login (see pruneLogins).
                    removeIfEmpty(selectedDir);
                    removeIfEmpty(selectedLogin);
                    return false;
                }
                index = fresh;
                headers = null;
                unsavedLists.clear();
            } catch (JSONException error) {
                saveFailed(error);
                return false;
            }
            if (newLogin) markUsed();
        }
        if (!usedMarked) markUsed();
        return true;
    }

    /**
     * Called after a part of the account in use was written. After the first such part for a
     * login in this instance, the logins beyond {@link #MAX_ACCOUNTS} are pruned, with that login
     * counted as stored. The decision depends on the stored parts only (see {@link #isPopulated}),
     * not on whether this instance created the folder.
     */
    private void partWritten() {
        if (selectedLogin == null) return;
        String login = selectedLogin.getName();
        if (login.equals(prunedFor)) return;
        prunedFor = login;
        pruneLogins(login);
    }

    /**
     * Creates the folder in use for [key] while the signed-in account cannot change, and only
     * while [key] is still the signed-in account's key, so a save that raced with an account
     * change does not add a folder for the previous account.
     */
    private boolean createFolder(String key) {
        boolean[] created = {false};
        underSession.accept(() -> {
            if (!isLiveAccount(key)) return;
            created[0] = selectedDir.mkdirs() || selectedDir.isDirectory();
        });
        if (!created[0]) lastSaveError = "The offline catalog folder could not be created";
        return created[0];
    }

    /**
     * Keeps the folders of at most {@link #MAX_ACCOUNTS} logins: the signed-in login, the login
     * [created] (just created, or null), and the other logins used most recently. Only folders
     * that hold a stored catalog are counted (see {@link #isPopulated}), and every language of a
     * login counts as one. The signed-in account is read, and each folder to remove is renamed
     * aside under a new name, while the signed-in account cannot change, so a login that signs in
     * meanwhile keeps its folder; the folders moved aside are deleted afterwards. When the
     * signed-in account cannot be told, nothing is removed. A folder that cannot be renamed is
     * kept.
     */
    private void pruneLogins(String created) {
        File[] logins = catalog.listFiles(file -> file.isDirectory() && isHex(file.getName(), 40)
                && file.getName().length() == 40 && isPopulated(file));
        if (logins == null || logins.length <= MAX_ACCOUNTS) return;
        Arrays.sort(logins, Comparator.comparingLong(File::lastModified).reversed());
        List<File> detached = new ArrayList<>();
        underSession.accept(() -> {
            String live = liveAccount == null ? "" : liveAccountNow();
            if (live == null) return;
            String liveLogin = isBlank(live) ? null : sha1(ownerOf(live));
            int slots = MAX_ACCOUNTS;
            for (File login : logins) {
                String name = login.getName();
                if (name.equals(liveLogin) || name.equals(created)) slots--;
            }
            for (File login : logins) {
                String name = login.getName();
                if (name.equals(liveLogin) || name.equals(created)) continue;
                if (slots > 0) {
                    slots--;
                    continue;
                }
                File gone = detachedName(name);
                if (rename(login, gone)) detached.add(gone);
            }
        });
        if (detached.isEmpty()) return;
        for (File gone : detached) {
            if (selectedLogin != null && gone.getName().startsWith(selectedLogin.getName() + ".")) resetSelection();
            deleteTree(gone);
        }
        log("offline catalog of " + detached.size() + " logins that were not used recently was removed");
    }

    /**
     * True when the login folder [login] holds a stored catalog in at least one language: at
     * least one stored list or other part. A folder left empty by a failed first write, or one
     * that holds only the index written before its first part, does not count.
     */
    private static boolean isPopulated(File login) {
        File[] variants = login.listFiles(file -> file.isDirectory() && !isUnfinished(file.getName()));
        if (variants == null) return false;
        for (File variant : variants) {
            if (isPopulatedVariant(variant)) return true;
        }
        return false;
    }

    /** True when the language folder [variant] holds at least one part. */
    private static boolean isPopulatedVariant(File variant) {
        String[] stored = new File(variant, "parts").list((dir, name) ->
                (name.startsWith("c-") || name.startsWith("s-")) && name.endsWith(".json"));
        return stored != null && stored.length > 0;
    }

    /** Deletes [folder] when it, and every folder below it, holds no file. */
    private static void removeIfEmpty(File folder) {
        if (folder != null && folder.isDirectory() && !holdsFiles(folder)) deleteTree(folder);
    }

    private static boolean holdsFiles(File folder) {
        File[] children = folder.listFiles();
        if (children == null) return true;
        for (File child : children) {
            if (!child.isDirectory() || holdsFiles(child)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------------------------
    // Parts
    // ------------------------------------------------------------------------------------

    private <T> T readPart(String accountKey, String category, FeedSnapshotJson.Codec<T> codec) {
        if (!matches(accountKey)) return null;
        return readJsonPart(categoryFile(category), accountKey, category, codec);
    }

    /** A part's value, or null when it is missing, belongs elsewhere, is damaged or cannot be read now. */
    private <T> T readJsonPart(File file, String accountKey, String key, FeedSnapshotJson.Codec<T> codec) {
        try {
            return readJsonPartOrThrow(file, accountKey, key, codec);
        } catch (IOException readError) {
            log("offline catalog part " + file.getName() + " could not be read now: " + readError.getMessage());
            return null;
        }
    }

    /**
     * Like {@link #readJsonPart}, but a read error that may be temporary is thrown instead of
     * answered with null, for callers that would otherwise overwrite the part. A damaged part is
     * set aside and answered with null.
     */
    private <T> T readJsonPartOrThrow(File file, String accountKey, String key, FeedSnapshotJson.Codec<T> codec)
            throws IOException {
        String text;
        try {
            text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (NoSuchFileException missing) {
            return null;
        } catch (SecurityException denied) {
            throw new IOException(denied);
        }
        try {
            JSONObject part = new JSONObject(new JSONTokener(text));
            if (part.optInt("format") != FORMAT) throw new JSONException("Unknown part format");
            if (!accountKey.equals(part.optString("account")) || !key.equals(part.optString("key"))) return null;
            Object value = part.opt("value");
            if (value == null || value == JSONObject.NULL) return null;
            return codec.decode(value);
        } catch (JSONException | ClassCastException damaged) {
            setAside(file, damaged);
            return null;
        }
    }

    /**
     * Reads the track list stored under [key]. Reading a playlist's list records it as opened,
     * so the lists opened least recently are the first to go (see {@link #prunePlaylists}).
     */
    private List<SongsModel> readSongs(String accountKey, String key) {
        if (!matches(accountKey)) return null;
        File file = songFile(key);
        try (Reader reader = reader(file)) {
            SongListJson.Part part = SongListJson.read(reader);
            if (!accountKey.equals(part.account) || !key.equals(part.key)) return null;
            if (!key.equals(LIKED)) touch(file);
            return part.songs;
        } catch (FileNotFoundException missing) {
            // Missing, or not readable now; either way the part is left as it is.
            return null;
        } catch (SecurityException denied) {
            log("offline catalog part " + file.getName() + " could not be read now: " + denied.getMessage());
            return null;
        } catch (SongListJson.Malformed | RuntimeException damaged) {
            setAside(file, damaged);
            return null;
        } catch (IOException readError) {
            // A read error is not proof of damage; the part is kept for the next read.
            log("offline catalog part " + file.getName() + " could not be read now: " + readError.getMessage());
            return null;
        }
    }

    /** Writes a category part; returns true when it was written. */
    private <T> boolean savePart(String key, String category, T value, FeedSnapshotJson.Codec<T> codec) {
        if (!ensureAccount(key)) return false;
        try {
            boolean written = writeJsonPart(categoryFile(category), key, category, codec.encode(Objects.requireNonNull(value)));
            if (written) partWritten();
            return written;
        } catch (JSONException error) {
            saveFailed(error);
            return false;
        }
    }

    /**
     * Writes a track list. A [partial] list (one still loading, or one whose loading stopped) is
     * written only when no list is stored under [partKey] or the stored file itself records that
     * it is partial and not longer than [songs], so the first page of one fetch never replaces the
     * complete list another fetch saved. The partial row count is kept in the same file as the
     * rows, so it cannot disagree with them after an interruption; a file whose count cannot be
     * read is treated as complete and kept. It is first recorded in the index as incomplete and stale, and
     * only then written, so an interruption in between never leaves a partial list under the
     * refresh time of a complete list; when that index write fails, the stored list is kept as it
     * is and false is returned. An incomplete list stays stale for metadata writes until a
     * complete list replaces it. A failed write clears the list's refresh time and signature as
     * well (in memory at once, and in the index when it can be written), so a stale or missing
     * list is never marked fresh. After every playlist list write, the lists outside the library
     * beyond {@link #MAX_OTHER_PLAYLISTS} are removed.
     */
    private boolean saveSongs(String key, String partKey, List<SongsModel> songs, boolean partial) {
        Objects.requireNonNull(songs);
        if (!ensureAccount(key)) return false;
        File file = songFile(partKey);
        if (partial && file.exists() && songs.size() < storedPartialRows(file)) {
            log("offline catalog kept the stored list; a partial list does not replace a longer or complete one");
            return false;
        }
        if (partial && !markIncomplete(partKey, songs.size())) return false;
        boolean written = writeSongPart(file, key, partKey, songs, partial);
        if (written) partWritten();
        if (written) unsavedLists.remove(partKey);
        else unsavedLists.add(partKey);
        if (!written) markStale(partKey);
        else if (!partial) clearIncomplete(partKey);
        if (written && !partKey.equals(LIKED)) prunePlaylists(key, file);
        return written;
    }

    /**
     * The row count that the list stored in [file] recorded as partial, 0 when the file is gone,
     * or {@link Integer#MAX_VALUE} when it holds a complete list or its count cannot be read, so
     * no partial list replaces it.
     */
    private static int storedPartialRows(File file) {
        try (Reader reader = reader(file)) {
            int rows = SongListJson.partialRows(reader);
            return rows < 0 ? Integer.MAX_VALUE : rows;
        } catch (FileNotFoundException missing) {
            return file.exists() ? Integer.MAX_VALUE : 0;
        } catch (IOException | RuntimeException unknown) {
            return Integer.MAX_VALUE;
        }
    }

    /**
     * Records the list under [partKey] as incomplete, with [count] rows, and stale in the index,
     * before a partial list replaces it. Returns false when the index could not be written; the
     * in-memory index is then unchanged, like the index on disk.
     */
    private boolean markIncomplete(String partKey, int count) {
        if (index == null) return false;
        JSONObject flags = index.optJSONObject(INCOMPLETE);
        if (flags != null && flags.optInt(partKey, -1) == count && isStale(partKey)) return true;
        try {
            JSONObject updated = shallowCopy(index);
            clearFreshness(updated, partKey);
            putNested(updated, INCOMPLETE, partKey, count);
            if (!writeIndex(updated)) return false;
            index = updated;
            return true;
        } catch (JSONException error) {
            saveFailed(error);
            return false;
        }
    }

    /**
     * Removes the incomplete mark of [partKey] after a complete list was written. The mark is
     * removed in memory at once; when the index cannot be written now, the next index write stores
     * the change, and until then the list stays stale on disk, which only causes another check.
     */
    private void clearIncomplete(String partKey) {
        if (index == null || !isIncomplete(index, partKey)) return;
        try {
            JSONObject updated = shallowCopy(index);
            removeNested(updated, INCOMPLETE, partKey);
            index = updated;
            String error = lastSaveError;
            writeIndex(updated);
            if (error != null) lastSaveError = error;
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    /** True when the index records no refresh time or signature for the list under [partKey]. */
    private boolean isStale(String partKey) {
        if (partKey.equals(LIKED)) {
            return index.optLong("likedSongsUpdatedAtMs", 0L) == 0L && index.optString("likedSongsSignature").isEmpty();
        }
        String playlistId = partKey.substring("playlist:".length());
        JSONObject times = index.optJSONObject("playlistUpdatedAtMs");
        JSONObject full = index.optJSONObject("playlistFullyRefreshedAtMs");
        JSONObject signatures = index.optJSONObject("playlistSignatures");
        return (times == null || times.optLong(playlistId, 0L) == 0L)
                && (full == null || full.optLong(playlistId, 0L) == 0L)
                && (signatures == null || signatures.optString(playlistId, "").isEmpty());
    }

    /** Sets the refresh time and signature of the list under [partKey] in [updated] to none. */
    private static void clearFreshness(JSONObject updated, String partKey) throws JSONException {
        if (partKey.equals(LIKED)) {
            updated.put("likedSongsUpdatedAtMs", 0L);
            updated.put("likedSongsSignature", "");
        } else {
            String playlistId = partKey.substring("playlist:".length());
            putNested(updated, "playlistUpdatedAtMs", playlistId, 0L);
            putNested(updated, "playlistFullyRefreshedAtMs", playlistId, 0L);
            putNested(updated, "playlistSignatures", playlistId, "");
        }
    }

    /** Clears the refresh time and signature of the list stored under [partKey]. */
    private void markStale(String partKey) {
        if (index == null || isStale(partKey)) return;
        try {
            JSONObject updated = shallowCopy(index);
            clearFreshness(updated, partKey);
            // The stale state applies in this session even if the index cannot be written now;
            // the next index write stores it.
            index = updated;
            String error = lastSaveError;
            writeIndex(updated);
            if (error != null) lastSaveError = error;
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    /**
     * Removes the track lists of playlists and albums outside the account's library beyond
     * {@link #MAX_OTHER_PLAYLISTS}, the ones opened least recently first, together with their
     * refresh times, signatures and headers. Liked Songs, the lists of the library and
     * [justWritten] (the list saved now, or null) are kept. When the library is not stored, its
     * lists cannot be told apart and nothing is removed.
     */
    private void prunePlaylists(String key, File justWritten) {
        List<File> lists = new ArrayList<>();
        try {
            for (File file : jsonFiles(parts)) {
                if (file.getName().startsWith("s-")) lists.add(file);
            }
        } catch (IOException listError) {
            return;
        }
        if (lists.size() <= MAX_OTHER_PLAYLISTS) return;
        List<LibraryEntry> library =
                readJsonPart(categoryFile(LIBRARY), key, LIBRARY, FeedSnapshotJson.list(FeedSnapshotJson.LIBRARY));
        if (library == null) return;
        Set<String> inLibrary = new HashSet<>();
        for (LibraryEntry entry : library) {
            if (!isBlank(entry.getSpotifyId())) inLibrary.add("s-" + sha1(entry.getSpotifyId()) + ".json");
        }
        String kept = justWritten == null ? null : justWritten.getName();
        // The list just written is kept; it counts against the limit when it is not in the library.
        List<File> others = new ArrayList<>();
        for (File file : lists) {
            String name = file.getName();
            if (!inLibrary.contains(name) && !name.equals(kept)) others.add(file);
        }
        int keptOutside = kept != null && !inLibrary.contains(kept) ? 1 : 0;
        int excess = others.size() + keptOutside - MAX_OTHER_PLAYLISTS;
        if (excess <= 0) return;
        others.sort(Comparator.comparingLong(File::lastModified));
        Set<String> removed = new HashSet<>();
        int count = 0;
        for (int i = 0; i < excess; i++) {
            File file = others.get(i);
            String[] header;
            try {
                header = partHeader(file);
            } catch (IOException readError) {
                // Not readable now; it is looked at again at the next list save.
                continue;
            }
            delete(file);
            count++;
            if (header != null && header[1].startsWith("playlist:")) removed.add(header[1].substring("playlist:".length()));
        }
        forgetPlaylists(key, removed);
        log("offline catalog removed " + count + " track lists that were opened least recently");
    }

    /** Removes the refresh times, signatures, incomplete marks and headers of the playlists [ids]. */
    private void forgetPlaylists(String key, Set<String> ids) {
        if (ids.isEmpty() || index == null) return;
        try {
            JSONObject updated = shallowCopy(index);
            for (String id : ids) {
                for (String name : PLAYLIST_META) removeNested(updated, name, id);
                removeNested(updated, INCOMPLETE, playlistKey(id));
                unsavedLists.remove(playlistKey(id));
            }
            if (writeIndex(updated)) index = updated;
            JSONObject current = headersForUpdate();
            if (current == null) return;
            JSONObject trimmed = shallowCopy(current);
            boolean changed = false;
            for (String id : ids) {
                if (trimmed.has(id)) {
                    trimmed.remove(id);
                    changed = true;
                }
            }
            if (changed && writeJsonPart(categoryFile(HEADERS), key, HEADERS, trimmed)) headers = trimmed;
        } catch (IOException | JSONException error) {
            log("offline catalog entries of removed lists were kept: " + error.getMessage());
        }
    }

    private boolean writeSongPart(File file, String account, String key, List<SongsModel> songs) {
        return writeSongPart(file, account, key, songs, false);
    }

    private boolean writeSongPart(File file, String account, String key, List<SongsModel> songs, boolean partial) {
        return writeAtomically(file, out -> SongListJson.write(out, FORMAT, account, key, songs, partial));
    }

    private boolean writeJsonPart(File file, String account, String key, Object value) {
        try {
            String text = new JSONObject()
                    .put("format", FORMAT)
                    .put("account", account)
                    .put("key", key)
                    .put("value", value)
                    .toString();
            return writeAtomically(file, out -> out.write(text));
        } catch (JSONException error) {
            saveFailed(error);
            return false;
        }
    }

    private boolean writeIndex(JSONObject value) {
        String text = value.toString();
        return writeAtomically(indexFile, out -> out.write(text));
    }

    private JSONObject headers() {
        if (headers == null && index != null) {
            headers = readJsonPart(categoryFile(HEADERS), index.optString("accountKey"), HEADERS, RAW_OBJECT);
        }
        return headers;
    }

    /** The stored headers for an update; throws when they exist but cannot be read now. */
    private JSONObject headersForUpdate() throws IOException {
        if (headers == null && index != null) {
            headers = readJsonPartOrThrow(categoryFile(HEADERS), index.optString("accountKey"), HEADERS, RAW_OBJECT);
        }
        return headers;
    }

    private File categoryFile(String category) {
        return new File(parts, "c-" + category + ".json");
    }

    /** The file of the track list stored under [partKey], in the folder in use. */
    private File songFile(String partKey) {
        return new File(parts, partName(partKey));
    }

    /** The file name of the part that holds the list stored under [partKey]. */
    private static String partName(String partKey) {
        if (partKey.startsWith("playlist:")) return "s-" + sha1(partKey.substring("playlist:".length())) + ".json";
        return "c-" + partKey + ".json";
    }

    private static String playlistKey(String playlistId) {
        return "playlist:" + playlistId;
    }

    // ------------------------------------------------------------------------------------
    // Index recovery
    // ------------------------------------------------------------------------------------

    /**
     * Reads the index of the folder in use. A missing file and a damaged one, or one naming
     * another account than the folder's (set aside as {@code index.json.corrupt}), answer null; a
     * read error that may be temporary also answers null but is recorded as
     * {@link IndexState#UNREADABLE}, and the file is left in place. The parts are never removed
     * here.
     */
    private JSONObject readIndexFile() {
        try {
            String text;
            try {
                text = new String(Files.readAllBytes(indexFile.toPath()), StandardCharsets.UTF_8);
            } catch (NoSuchFileException gone) {
                indexState = IndexState.MISSING;
                return null;
            } catch (SecurityException denied) {
                throw new IOException(denied);
            }
            JSONObject loaded = new JSONObject(new JSONTokener(text));
            if (loaded.optInt("format") != FORMAT || !selectedKey.equals(loaded.optString("accountKey"))) {
                throw new JSONException("Index of another format or account");
            }
            indexState = IndexState.OK;
            return loaded;
        } catch (IOException error) {
            log("offline catalog index could not be read now: " + error.getMessage());
            indexState = IndexState.UNREADABLE;
            return null;
        } catch (JSONException error) {
            log("offline catalog index damaged: " + error.getMessage());
            File corrupt = new File(selectedDir, "index.json.corrupt");
            delete(corrupt);
            try {
                indexFile.renameTo(corrupt);
            } catch (SecurityException ignored) { }
            indexState = IndexState.DAMAGED;
            return null;
        }
    }

    /**
     * Builds a new index for the parts in the folder of [key] after its index was lost. Every
     * refresh time of the rebuilt index is stale, so each list is checked again online, and
     * damaged parts are set aside. A part or listing that cannot be read now leaves
     * {@link IndexState#UNREADABLE} and answers null. Returns null when the folder holds no part
     * of [key].
     */
    private JSONObject rebuildIndex(String key) {
        List<File> files;
        try {
            files = jsonFiles(parts);
        } catch (IOException listError) {
            indexState = IndexState.UNREADABLE;
            return null;
        }
        int owned = 0;
        for (File file : files) {
            String[] header;
            try {
                header = partHeader(file);
            } catch (IOException readError) {
                log("offline catalog part " + file.getName() + " could not be read now: " + readError.getMessage());
                indexState = IndexState.UNREADABLE;
                return null;
            }
            if (header == null || !keyMatchesName(file.getName(), header[1])) {
                setAside(file, new JSONException("Not a part of this catalog"));
                continue;
            }
            if (key.equals(header[0])) owned++;
        }
        if (owned == 0) return null;
        try {
            JSONObject rebuilt = newIndex(key);
            if (!writeIndex(rebuilt)) {
                log("offline catalog index rebuilt in memory only: " + lastSaveError);
                return rebuilt;
            }
            log("offline catalog index rebuilt from " + owned + " parts; every list is checked again online");
            return rebuilt;
        } catch (JSONException error) {
            return null;
        }
    }

    /**
     * The account and key a part was written for, or null when the part is damaged. A read error
     * that may be temporary is thrown.
     */
    private static String[] partHeader(File file) throws IOException {
        String name = file.getName();
        try (Reader reader = reader(file)) {
            if (name.startsWith("s-") || name.equals("c-" + LIKED + ".json")) {
                SongListJson.Part part = SongListJson.read(reader);
                return isBlank(part.account) ? null : new String[]{part.account, part.key};
            }
            JSONObject part = new JSONObject(new JSONTokener(readAll(reader)));
            if (part.optInt("format") != FORMAT) return null;
            String account = part.optString("account");
            String key = part.optString("key");
            return isBlank(account) || isBlank(key) ? null : new String[]{account, key};
        } catch (SecurityException denied) {
            // A permission error says nothing about the contents, so the part is not set aside.
            throw new IOException(denied);
        } catch (SongListJson.Malformed | JSONException | RuntimeException damaged) {
            return null;
        }
    }

    /** True when a part named [name] may hold the list stored under [key]. */
    private static boolean keyMatchesName(String name, String key) {
        if (name.startsWith("c-")) return name.equals("c-" + key + ".json");
        if (name.startsWith("s-") && key.startsWith("playlist:")) {
            return name.equals("s-" + sha1(key.substring("playlist:".length())) + ".json");
        }
        return false;
    }

    // ------------------------------------------------------------------------------------
    // Data of earlier builds
    // ------------------------------------------------------------------------------------

    /**
     * Removes what development builds of the per-list layout left under the snapshot directory
     * (see {@link #LEFTOVERS}), the staging and removal folders ({@code .tmp}, {@code .gone})
     * that an import or a removal left when it stopped part-way, and login and language folders
     * that hold no file. {@code feeds.json} is kept.
     */
    private void removeLeftovers() {
        boolean removed = false;
        for (String name : LEFTOVERS) {
            File leftover = new File(directory, name);
            if (!leftover.exists()) continue;
            deleteTree(leftover);
            removed = true;
        }
        File[] logins = catalog.listFiles();
        if (logins != null) {
            for (File login : logins) {
                if (isUnfinished(login.getName())) {
                    deleteTree(login);
                    continue;
                }
                File[] variants = login.listFiles((dir, name) -> isUnfinished(name));
                if (variants != null) {
                    for (File variant : variants) deleteTree(variant);
                }
                // A login folder that a failed first write left empty is not a stored login.
                removeIfEmpty(login);
            }
        }
        if (removed) log("offline catalog files of development builds were removed; the catalog is loaded again online");
    }

    private static boolean isUnfinished(String name) {
        return name.endsWith(".tmp") || name.endsWith(".gone");
    }

    /**
     * Imports {@code feeds.json} into the folder of the account it names when that folder does
     * not exist yet. Nothing is read when the file's size and modification time match the ones
     * recorded after it was last looked at. A file that is damaged, written by a newer build or
     * saved while nobody was signed in, and a file whose account already has a folder, are
     * recorded and otherwise left alone; the file itself is never changed. When the file cannot
     * be read now or its lists cannot be stored, nothing is recorded and the import is tried
     * again later (see {@link #retryImport}).
     */
    private void importLegacy() {
        importPending = false;
        long size = legacyFile.length();
        long modified = legacyFile.lastModified();
        if (!legacyFile.isFile()) {
            delete(signatureFile);
            return;
        }
        JSONObject recorded = readSignature();
        if (recorded != null && recorded.optLong("size", -1L) == size && recorded.optLong("modified", -1L) == modified) {
            return;
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(legacyFile.toPath());
        } catch (NoSuchFileException gone) {
            return;
        } catch (IOException | SecurityException readError) {
            log("offline catalog file of an older build could not be read now; it is imported later");
            importFailed();
            return;
        }
        FeedSnapshot old = parseLegacy(bytes);
        String account = old == null ? "" : old.accountKey();
        // A file of a login whose removal is still recorded is not imported; the removal deletes
        // it when it finishes, and nothing is recorded, so it is looked at again afterwards.
        if (!isBlank(account) && removalPending(ownerOf(account))) {
            log("offline catalog file of an older build was not imported: its login signed out and its removal is pending");
            return;
        }
        if (!isBlank(account)) {
            if (folderOf(directory, account).exists()) {
                log("offline catalog file of an older build was not imported: its account already has a folder");
            } else if (migrate(old, account, modified)) {
                log("offline catalog lists of an older build were imported into the account folder");
            } else {
                log("offline catalog lists of an older build could not be imported; they are imported later");
                importFailed();
                return;
            }
        }
        recordSignature(size, modified, account);
        importWaitMs = 0L;
    }

    /** Schedules another import attempt, waiting twice as long as before, up to {@link #MAX_IMPORT_WAIT_MS}. */
    private void importFailed() {
        importPending = true;
        importWaitMs = importWaitMs == 0L ? readOnlyRetryMs : Math.min(importWaitMs * 2, MAX_IMPORT_WAIT_MS);
        importRetryAtNs = System.nanoTime() + importWaitMs * 1_000_000L;
    }

    /** Imports {@code feeds.json} again when an earlier attempt failed and its wait has passed. */
    private void retryImport() {
        if (!importPending || System.nanoTime() - importRetryAtNs < 0L) return;
        log("offline catalog file of an older build is imported again");
        // The folder in use may be the one the import creates, so it is read again afterwards.
        resetSelection();
        importLegacy();
        pruneLogins(null);
    }

    /** The record written by {@link #recordSignature}, or null when there is none or it cannot be read. */
    private JSONObject readSignature() {
        try {
            return new JSONObject(new JSONTokener(new String(Files.readAllBytes(signatureFile.toPath()), StandardCharsets.UTF_8)));
        } catch (IOException | JSONException | SecurityException none) {
            return null;
        }
    }

    /** Records the size, modification time and account key of the {@code feeds.json} that was looked at. */
    private void recordSignature(long size, long modified, String account) {
        try {
            String text = new JSONObject().put("size", size).put("modified", modified).put("accountKey", account).toString();
            if (!writeAtomically(signatureFile, out -> out.write(text))) {
                log("record of the older build's file was not written; the file is read again at the next start");
            }
        } catch (JSONException error) {
            saveFailed(error);
        }
    }

    /**
     * Reads a version 3 file as the previous build did, checking every value with the codecs
     * the catalog reads it with. Returns null when it is malformed or written by a newer build.
     */
    private static FeedSnapshot parseLegacy(byte[] bytes) {
        try {
            FeedSnapshot loaded = new FeedSnapshot(new JSONObject(new String(bytes, StandardCharsets.UTF_8)));
            if (loaded.version() > FeedSnapshot.VERSION) throw new JSONException("Unsupported snapshot version");
            FeedSnapshotJson.validate(loaded);
            if (loaded.version() < FeedSnapshot.VERSION) {
                Object liked = loaded.get(LIKED);
                if (liked instanceof JSONArray tracks && hasMissingCover(tracks)) loaded.put(LIKED, null);
                JSONObject playlists = loaded.entries("playlistSongs");
                if (playlists != null) {
                    Iterator<String> ids = playlists.keys();
                    while (ids.hasNext()) {
                        if (hasMissingCover(playlists.getJSONArray(ids.next()))) ids.remove();
                    }
                }
                loaded.put("version", FeedSnapshot.VERSION);
            }
            return loaded;
        } catch (JSONException | ClassCastException malformed) {
            log("offline catalog file of an older build cannot be read: " + malformed.getMessage() + "; it is left as it is");
            return null;
        }
    }

    private static boolean hasMissingCover(JSONArray tracks) throws JSONException {
        for (int i = 0; i < tracks.length(); i++) {
            if (isBlank(tracks.getJSONObject(i).getString("coverUri"))) return true;
        }
        return false;
    }

    /**
     * Writes [old] in the per-list layout into a staging folder and renames it into place as the
     * folder of [account], which does not exist. A new login folder takes the file's write time
     * [written] as its use time. Returns false when any step failed; the staging folder is then
     * removed, and a login folder left empty is removed at the next start or not counted (see
     * {@link #pruneLogins}).
     */
    private boolean migrate(FeedSnapshot old, String account, long written) {
        File folder = folderOf(directory, account);
        File login = folder.getParentFile();
        boolean newLogin = !login.exists();
        File staging = new File(login, folder.getName() + ".tmp");
        File stagingParts = new File(staging, "parts");
        deleteTree(staging);
        try {
            for (String category : CATEGORIES) {
                Object raw = old.get(category);
                if (raw == null || raw == JSONObject.NULL) continue;
                File target = new File(stagingParts, partName(category));
                if (category.equals(LIKED)) {
                    List<SongsModel> songs = FeedSnapshotJson.SONGS.decode(raw);
                    if (!writeSongPart(target, account, category, songs)) return failImport(staging);
                } else if (!writeJsonPart(target, account, category, raw)) {
                    return failImport(staging);
                }
            }
            JSONObject playlistSongs = old.entries("playlistSongs");
            if (playlistSongs != null) {
                Iterator<String> ids = playlistSongs.keys();
                while (ids.hasNext()) {
                    String id = ids.next();
                    List<SongsModel> songs = FeedSnapshotJson.SONGS.decode(playlistSongs.get(id));
                    File target = new File(stagingParts, partName(playlistKey(id)));
                    if (!writeSongPart(target, account, playlistKey(id), songs)) return failImport(staging);
                }
            }
            JSONObject playlistHeaders = old.entries("playlists");
            if (playlistHeaders != null && playlistHeaders.length() > 0) {
                File target = new File(stagingParts, partName(HEADERS));
                if (!writeJsonPart(target, account, HEADERS, playlistHeaders)) return failImport(staging);
            }
            JSONObject moved = newIndex(account);
            Object likedAt = old.get("likedSongsUpdatedAtMs");
            moved.put("likedSongsUpdatedAtMs", likedAt instanceof Number n ? n.longValue() : 0L);
            Object likedSig = old.get("likedSongsSignature");
            moved.put("likedSongsSignature", likedSig instanceof String s ? s : "");
            for (String meta : PLAYLIST_META) {
                JSONObject entries = old.entries(meta);
                if (entries != null) moved.put(meta, entries);
            }
            String text = moved.toString();
            if (!writeAtomically(new File(staging, "index.json"), out -> out.write(text))) return failImport(staging);
            Files.move(staging.toPath(), folder.toPath(), StandardCopyOption.ATOMIC_MOVE);
            if (written > 0L) {
                folder.setLastModified(written);
                if (newLogin) login.setLastModified(written);
            }
            return true;
        } catch (IOException | JSONException | ClassCastException | SecurityException error) {
            log("offline catalog import failed: " + error.getMessage());
            return failImport(staging);
        }
    }

    private boolean failImport(File staging) {
        deleteTree(staging);
        return false;
    }

    private static JSONObject newIndex(String accountKey) throws JSONException {
        JSONObject created = new JSONObject();
        created.put("format", FORMAT);
        created.put("accountKey", accountKey);
        created.put("likedSongsUpdatedAtMs", 0L);
        created.put("likedSongsSignature", "");
        created.put("playlistUpdatedAtMs", new JSONObject());
        created.put("playlistFullyRefreshedAtMs", new JSONObject());
        created.put("playlistSignatures", new JSONObject());
        return created;
    }

    // ------------------------------------------------------------------------------------
    // Files
    // ------------------------------------------------------------------------------------

    private interface Body {
        void write(Writer out) throws IOException;
    }

    /** Writes [file] through a temporary file, synced before it replaces the previous copy. */
    private boolean writeAtomically(File file, Body body) {
        lastSaveError = null;
        File temp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            Files.createDirectories(file.getParentFile().toPath());
            try (FileOutputStream output = new FileOutputStream(temp)) {
                Writer writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8), 32 * 1024);
                body.write(writer);
                writer.flush();
                output.getFD().sync();
            }
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException unsupportedMove) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | SecurityException error) {
            saveFailed(error);
            delete(temp);
            return false;
        }
    }

    private static boolean rename(File from, File to) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException | SecurityException error) {
            log("offline catalog folder could not be renamed: " + error.getMessage());
            return false;
        }
    }

    /** Records that a part was opened now; the parts opened least recently are removed first. */
    private static void touch(File file) {
        try {
            file.setLastModified(System.currentTimeMillis());
        } catch (SecurityException ignored) {
            // Only the order in which lists are removed depends on it.
        }
    }

    private static Reader reader(File file) throws IOException {
        return new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8), 32 * 1024);
    }

    private static String readAll(Reader reader) throws IOException {
        StringBuilder text = new StringBuilder();
        char[] buffer = new char[8 * 1024];
        int read;
        while ((read = reader.read(buffer)) > 0) text.append(buffer, 0, read);
        return text.toString();
    }

    /**
     * Moves a damaged part aside so it is not read again; the next save writes it anew. Only the
     * newest few damaged files of a folder are kept (see {@link #QUARANTINE_FILES}).
     */
    private static void setAside(File file, Throwable error) {
        log("offline catalog part " + file.getName() + " damaged: " + error.getMessage());
        File folder = file.getParentFile();
        File corrupt = new File(folder, file.getName() + ".corrupt");
        delete(corrupt);
        try {
            if (file.renameTo(corrupt)) corrupt.setLastModified(System.currentTimeMillis());
            else delete(file);
        } catch (SecurityException ignored) { }
        if (folder != null) pruneQuarantine(folder);
    }

    /** Removes the oldest damaged files of [folder] beyond the count and size budget. */
    private static void pruneQuarantine(File folder) {
        File[] corrupt = folder.listFiles((dir, name) -> name.endsWith(".corrupt"));
        if (corrupt == null || corrupt.length == 0) return;
        Arrays.sort(corrupt, Comparator.comparingLong(File::lastModified).reversed());
        long bytes = 0L;
        for (int i = 0; i < corrupt.length; i++) {
            bytes += corrupt[i].length();
            if (i >= QUARANTINE_FILES || bytes > QUARANTINE_BYTES) delete(corrupt[i]);
        }
    }

    /**
     * The {@code .json} files in [folder], sorted by name; empty when the folder does not exist.
     * Throws when the folder exists but cannot be listed now, so a failed listing is never taken
     * for an empty folder.
     */
    private static List<File> jsonFiles(File folder) throws IOException {
        List<File> found = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder.toPath(), "*.json")) {
            for (Path entry : entries) found.add(entry.toFile());
        } catch (NoSuchFileException absent) {
            return found;
        } catch (DirectoryIteratorException iteration) {
            throw iteration.getCause();
        } catch (SecurityException denied) {
            throw new IOException(denied);
        }
        found.sort(Comparator.comparing(File::getName));
        return found;
    }

    private static void removeTemporaryParts(File folder) {
        File[] files = folder.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.getName().endsWith(".tmp")) delete(file);
        }
    }

    private void saveFailed(Exception error) {
        lastSaveError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private static void delete(File path) {
        try { path.delete(); } catch (SecurityException ignored) { }
    }

    private static void deleteTree(File path) {
        File[] children = path.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        delete(path);
    }

    // ------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------

    private static final FeedSnapshotJson.Codec<JSONObject> RAW_OBJECT = new FeedSnapshotJson.Codec<>() {
        @Override public JSONObject decode(Object value) { return (JSONObject) value; }
        @Override public Object encode(JSONObject value) { return value; }
    };

    private static <T> T decode(Object value, FeedSnapshotJson.Codec<T> codec) {
        if (value == null || value == JSONObject.NULL) return null;
        try {
            return codec.decode(value);
        } catch (JSONException | ClassCastException error) {
            return null;
        }
    }

    /** A new object holding the same top-level values; nested values are shared, never changed. */
    private static JSONObject shallowCopy(JSONObject source) throws JSONException {
        JSONObject copy = new JSONObject();
        Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            copy.put(key, source.get(key));
        }
        return copy;
    }

    private static void putNested(JSONObject owner, String name, String key, Object value) throws JSONException {
        JSONObject current = owner.optJSONObject(name);
        JSONObject updated = current == null ? new JSONObject() : shallowCopy(current);
        updated.put(key, value);
        owner.put(name, updated);
    }

    private static void removeNested(JSONObject owner, String name, String key) throws JSONException {
        JSONObject current = owner.optJSONObject(name);
        if (current == null || !current.has(key)) return;
        JSONObject updated = shallowCopy(current);
        updated.remove(key);
        owner.put(name, updated);
    }

    /** True when the first [length] characters of [value] are hexadecimal digits. */
    private static boolean isHex(String value, int length) {
        if (value.length() < length) return false;
        for (int i = 0; i < length; i++) {
            if (Character.digit(value.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    private static String sha1(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || kotlin.text.StringsKt.isBlank(value);
    }

    private static void log(String message) {
        try {
            Log.i(TAG, message);
        } catch (RuntimeException notOnDevice) {
            // android.util.Log is not available in JVM unit tests.
        }
    }
}
