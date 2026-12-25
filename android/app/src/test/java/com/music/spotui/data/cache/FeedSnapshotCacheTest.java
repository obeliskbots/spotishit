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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.music.spotui.data.entity.AccountModel;
import com.music.spotui.data.entity.AlbumsModel;
import com.music.spotui.data.entity.ArtistsModel;
import com.music.spotui.data.entity.HomeFeedModel;
import com.music.spotui.data.entity.HomeItem;
import com.music.spotui.data.entity.HomeSection;
import com.music.spotui.data.entity.LibraryEntry;
import com.music.spotui.data.entity.SongsModel;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Checks the per-list offline catalog: round trips, importing the version 3 file once, account
 * folders, damaged parts, and (printed, not asserted) time, allocation and size against
 * the previous single-file store for synthetic libraries of 2,000 and 10,000 tracks.
 */
public class FeedSnapshotCacheTest {
    private static final String ACCOUNT = "account-a";

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void songListRoundTripKeepsEveryFieldAndEscapes() throws Exception {
        List<SongsModel> songs = new ArrayList<>();
        songs.add(new SongsModel(1, "Quote \" back\\slash\nline\ttab \u0001  ", "Älbum ✓", "Ärtist 🎵",
                "https://i.example/a.jpg", "spotify:track:aaaaaaaaaaaaaaaaaaaaaa", "aaaaaaaaaaaaaaaaaaaaaa",
                true, 123_456, 1_700_000_000_000L));
        songs.add(new SongsModel(-7, "", "", "", "", "local:file", "", false, 0, null));
        // Playability: stated true, stated false, and unknown must each survive a round trip.
        songs.add(new SongsModel(2, "Playable", "", "", "", "u2", "", false, 0, null, Boolean.TRUE));
        songs.add(new SongsModel(3, "Unavailable", "", "", "", "u3", "", false, 0, null, Boolean.FALSE));
        StringWriter out = new StringWriter();
        SongListJson.write(out, FeedSnapshotCache.FORMAT, ACCOUNT, "likedSongs", songs);
        SongListJson.Part part = SongListJson.read(new StringReader(out.toString()));
        assertEquals(ACCOUNT, part.account);
        assertEquals("likedSongs", part.key);
        assertEquals(songs, part.songs);
        // The same text must be readable by the JSON library the rest of the app uses.
        assertEquals(4, new org.json.JSONObject(out.toString()).getJSONArray("value").length());
        assertEquals(Boolean.FALSE, part.songs.get(3).getSpotifyPlayable());
        assertNull(part.songs.get(1).getSpotifyPlayable());
        // The tree codec used by the migration and the queue file keeps the same field.
        Object tree = FeedSnapshotJson.SONGS.encode(songs);
        assertEquals(songs, FeedSnapshotJson.SONGS.decode(tree));
        assertEquals(songs, FeedSnapshotJson.SONGS.decode(new org.json.JSONObject(out.toString()).getJSONArray("value")));
    }

    @Test
    public void songListReaderRejectsMissingFieldsAndTruncatedText() {
        String missingTitle = "{\"format\":4,\"account\":\"a\",\"key\":\"k\",\"value\":[{\"id\":1,\"album\":\"\","
                + "\"singer\":\"\",\"coverUri\":\"\",\"url\":\"u\"}]}";
        assertThrows(() -> SongListJson.read(new StringReader(missingTitle)));
        assertThrows(() -> SongListJson.read(new StringReader("{\"format\":4,\"account\":\"a\",\"key\":\"k\",\"value\":[")));
    }

    @Test
    public void savesAndReadsEveryCategory() {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir);
        HomeFeedModel home = new HomeFeedModel("Good evening", List.of(new HomeSection("Made for you",
                List.of(new HomeItem.Playlist("Mix", "https://img/1", "Daily", "pl1"),
                        new HomeItem.Album("Album", "https://img/2", "Artist", "Artist", "al1"),
                        new HomeItem.Artist("Artist", "https://img/3", "ar1"),
                        HomeItem.LikedSongs.INSTANCE))));
        List<AlbumsModel> albums = List.of(album(1, "First"), album(2, "Second"));
        List<ArtistsModel> artists = List.of(new ArtistsModel("A", "https://img/a", "id-a"));
        List<LibraryEntry> library = List.of(new LibraryEntry("pl1", "Mix", "Playlist", "https://img/1", true, ""));
        AccountModel account = new AccountModel("Name", "mail@example.invalid", "https://img/me", "premium");
        List<SongsModel> liked = songs(0, 50, false);
        List<SongsModel> playlist = songs(1000, 30, true);

        cache.saveHome(ACCOUNT, home);
        cache.saveAlbums(ACCOUNT, albums);
        cache.saveArtists(ACCOUNT, artists);
        cache.saveFollowedArtists(ACCOUNT, artists);
        cache.saveLibrary(ACCOUNT, library);
        cache.saveAccount(ACCOUNT, account);
        cache.saveLikedSongs(ACCOUNT, liked);
        cache.savePlaylistSongs(ACCOUNT, "pl1", playlist);
        cache.savePlaylist(ACCOUNT, "pl1", album(9, "Header"));
        cache.saveLikedSongsMeta(ACCOUNT, 42L, "sig-liked");
        cache.savePlaylistMeta(ACCOUNT, "pl1", 77L, "sig-pl", true);
        assertNull(cache.getLastSaveError());

        FeedSnapshotCache reopened = new FeedSnapshotCache(dir);
        for (FeedSnapshotCache c : new FeedSnapshotCache[]{cache, reopened}) {
            assertEquals(home, c.home(ACCOUNT));
            assertEquals(albums, c.albums(ACCOUNT));
            assertEquals(artists, c.artists(ACCOUNT));
            assertEquals(artists, c.followedArtists(ACCOUNT));
            assertEquals(library, c.library(ACCOUNT));
            assertEquals(account, c.account(ACCOUNT));
            assertEquals(liked, c.likedSongs(ACCOUNT));
            assertEquals(playlist, c.playlistSongs(ACCOUNT, "pl1"));
            assertEquals(album(9, "Header"), c.playlist(ACCOUNT, "pl1"));
            assertEquals(42L, c.likedSongsUpdatedAtMs(ACCOUNT));
            assertEquals("sig-liked", c.likedSongsSignature(ACCOUNT));
            assertEquals(77L, c.playlistUpdatedAtMs(ACCOUNT, "pl1"));
            assertEquals(77L, c.playlistFullyRefreshedAtMs(ACCOUNT, "pl1"));
            assertEquals("sig-pl", c.playlistSignature(ACCOUNT, "pl1"));
            assertNull(c.playlistSongs(ACCOUNT, "unknown"));
            assertNull(c.likedSongs("other-account"));
        }
        // An empty liked list replaces an older non-empty one.
        reopened.saveLikedSongs(ACCOUNT, List.of());
        assertNull(new FeedSnapshotCache(dir).likedSongs(ACCOUNT));
        // A probe that does not fully refresh keeps the earlier full-refresh time.
        reopened.savePlaylistMeta(ACCOUNT, "pl1", 99L, "sig-2", false);
        assertEquals(77L, reopened.playlistFullyRefreshedAtMs(ACCOUNT, "pl1"));
        reopened.invalidatePlaylist(ACCOUNT, "pl1");
        assertEquals(0L, reopened.playlistFullyRefreshedAtMs(ACCOUNT, "pl1"));
    }

    @Test
    public void anotherAccountKeepsItsOwnFolder() {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir);
        cache.saveLikedSongs(ACCOUNT, songs(0, 10, false));
        cache.savePlaylistSongs(ACCOUNT, "pl1", songs(100, 10, true));
        cache.saveAccount("account-b", new AccountModel("B", "", "", ""));
        assertNull(cache.likedSongs("account-b"));
        assertNull(cache.playlistSongs("account-b", "pl1"));
        // The first account's lists are kept in their own folder and read back unchanged.
        assertEquals(songs(0, 10, false), cache.likedSongs(ACCOUNT));
        FeedSnapshotCache reopened = new FeedSnapshotCache(dir);
        assertEquals(songs(100, 10, true), reopened.playlistSongs(ACCOUNT, "pl1"));
        assertEquals("B", reopened.account("account-b").getName());
        assertTrue(accountDir(dir, ACCOUNT).isDirectory());
        assertTrue(accountDir(dir, "account-b").isDirectory());
    }

    @Test
    public void damagedPartIsSetAsideWithoutLosingTheOthers() throws IOException {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir);
        cache.saveLikedSongs(ACCOUNT, songs(0, 10, false));
        cache.savePlaylistSongs(ACCOUNT, "pl1", songs(100, 10, true));
        File liked = new File(accountDir(dir, ACCOUNT), "parts/c-likedSongs.json");
        Files.write(liked.toPath(), "{\"format\":4,\"acc".getBytes(StandardCharsets.UTF_8));
        FeedSnapshotCache reopened = new FeedSnapshotCache(dir);
        assertNull(reopened.likedSongs(ACCOUNT));
        assertTrue(new File(accountDir(dir, ACCOUNT), "parts/c-likedSongs.json.corrupt").isFile());
        assertEquals(songs(100, 10, true), reopened.playlistSongs(ACCOUNT, "pl1"));
    }

    @Test
    public void movesVersion3SnapshotOnceAndKeepsEverything() throws IOException {
        File dir = folder.getRoot();
        FeedSnapshotCacheV3 old = new FeedSnapshotCacheV3(dir);
        List<SongsModel> liked = songs(0, 300, false);
        old.saveLikedSongs(ACCOUNT, liked);
        old.saveLikedSongsMeta(ACCOUNT, 5L, "sig");
        for (int p = 0; p < 5; p++) {
            old.savePlaylistSongs(ACCOUNT, "pl" + p, songs(10_000 * (p + 1), 40, true));
            old.savePlaylist(ACCOUNT, "pl" + p, album(p, "Playlist " + p));
            old.savePlaylistMeta(ACCOUNT, "pl" + p, 100L + p, "s" + p, true);
        }
        old.saveAccount(ACCOUNT, new AccountModel("N", "e", "i", "p"));
        assertTrue(new File(dir, "feeds.json").isFile());

        byte[] oldBytes = Files.readAllBytes(new File(dir, "feeds.json").toPath());
        FeedSnapshotCache moved = new FeedSnapshotCache(dir);
        // The older build's file is never changed or removed; its size and time are recorded.
        assertTrue(java.util.Arrays.equals(oldBytes, Files.readAllBytes(new File(dir, "feeds.json").toPath())));
        assertTrue(new File(dir, FeedSnapshotCache.SIGNATURE).isFile());
        assertTrue(new File(accountDir(dir, ACCOUNT), "index.json").isFile());
        assertEquals(liked, moved.likedSongs(ACCOUNT));
        assertEquals(5L, moved.likedSongsUpdatedAtMs(ACCOUNT));
        assertEquals("sig", moved.likedSongsSignature(ACCOUNT));
        for (int p = 0; p < 5; p++) {
            assertEquals(songs(10_000 * (p + 1), 40, true), moved.playlistSongs(ACCOUNT, "pl" + p));
            assertEquals(album(p, "Playlist " + p), moved.playlist(ACCOUNT, "pl" + p));
            assertEquals(100L + p, moved.playlistUpdatedAtMs(ACCOUNT, "pl" + p));
            assertEquals(100L + p, moved.playlistFullyRefreshedAtMs(ACCOUNT, "pl" + p));
            assertEquals("s" + p, moved.playlistSignature(ACCOUNT, "pl" + p));
        }
        assertEquals("N", moved.account(ACCOUNT).getName());
        assertEquals(liked, new FeedSnapshotCache(dir).likedSongs(ACCOUNT));

        // The file is imported once: a later list is not replaced by it at the next start, even
        // when the file looks newer than the stored list.
        moved.saveLikedSongs(ACCOUNT, songs(5_000, 3, false));
        assertTrue(new File(dir, "feeds.json").setLastModified(System.currentTimeMillis() + 60_000L));
        assertEquals(songs(5_000, 3, false), new FeedSnapshotCache(dir).likedSongs(ACCOUNT));
    }

    @Test
    public void interruptedMoveIsRepeatedFromTheOldFile() throws IOException {
        File dir = folder.getRoot();
        FeedSnapshotCacheV3 old = new FeedSnapshotCacheV3(dir);
        old.saveLikedSongs(ACCOUNT, songs(0, 20, false));
        // A staging folder left by an import that stopped, and a folder of a development build.
        File target = FeedSnapshotCache.folderOf(dir, ACCOUNT);
        File staging = new File(target.getParentFile(), target.getName() + ".tmp/parts");
        assertTrue(staging.mkdirs());
        Files.write(new File(staging, "c-likedSongs.json").toPath(), "partial".getBytes(StandardCharsets.UTF_8));
        File parts = new File(dir, "v4/parts");
        assertTrue(parts.mkdirs());
        Files.write(new File(parts, "c-home.json").toPath(), "stale".getBytes(StandardCharsets.UTF_8));

        FeedSnapshotCache moved = new FeedSnapshotCache(dir);
        assertEquals(songs(0, 20, false), moved.likedSongs(ACCOUNT));
        assertFalse(staging.getParentFile().exists());
        assertFalse("folders of development builds are removed", new File(dir, "v4").exists());
        assertTrue(new File(dir, "feeds.json").isFile());
        assertNull(moved.home(ACCOUNT));
    }

    @Test
    public void importBlockedBeforeItsFolderIsCreatedIsTriedAgainOnTheSameInstance() throws IOException {
        File dir = folder.getRoot();
        new FeedSnapshotCacheV3(dir).saveLikedSongs(ACCOUNT, songs(0, 8, false));
        // A file where the login folder belongs makes the import fail.
        File login = FeedSnapshotCache.folderOf(dir, ACCOUNT).getParentFile();
        assertTrue(login.getParentFile().mkdirs());
        Files.write(login.toPath(), new byte[]{1});
        long retry = FeedSnapshotCache.readOnlyRetryMs;
        FeedSnapshotCache.readOnlyRetryMs = 0L;
        try {
            FeedSnapshotCache cache = new FeedSnapshotCache(dir);
            assertNull(cache.likedSongs(ACCOUNT));
            assertTrue(new File(dir, "feeds.json").isFile());
            assertFalse("a failed import is not recorded", new File(dir, FeedSnapshotCache.SIGNATURE).exists());

            assertTrue(login.delete());
            assertEquals("the same instance imports the file once it can", songs(0, 8, false), cache.likedSongs(ACCOUNT));
            assertTrue(new File(dir, FeedSnapshotCache.SIGNATURE).isFile());
        } finally {
            FeedSnapshotCache.readOnlyRetryMs = retry;
        }
    }

    @Test
    public void olderFileIsNotMergedIntoAnExistingFolderAndIsNotReadAgain() throws IOException {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir);
        cache.saveLikedSongs(ACCOUNT, songs(0, 5, false));
        cache.savePlaylistSongs(ACCOUNT, "kept", songs(900, 3, false));
        // An older build installed in between writes its own single-file snapshot.
        FeedSnapshotCacheV3 old = new FeedSnapshotCacheV3(dir);
        old.saveLikedSongs(ACCOUNT, songs(500, 5, false));
        old.savePlaylistSongs(ACCOUNT, "fresh", songs(700, 4, true));
        File legacy = new File(dir, "feeds.json");

        FeedSnapshotCache reopened = new FeedSnapshotCache(dir);
        assertTrue(legacy.isFile());
        assertTrue("the file was looked at and recorded", new File(dir, FeedSnapshotCache.SIGNATURE).isFile());
        assertEquals("the account's folder exists, so the file is not merged into it",
                songs(0, 5, false), reopened.likedSongs(ACCOUNT));
        assertNull(reopened.playlistSongs(ACCOUNT, "fresh"));
        assertEquals(songs(900, 3, false), reopened.playlistSongs(ACCOUNT, "kept"));

        // Once looked at, the unchanged file is not read again: after the folder is removed (as
        // the limit on logins does), the file is not imported back. A changed file is looked at.
        long modified = legacy.lastModified();
        assertTrue(FeedSnapshotCache.folderOf(dir, ACCOUNT).renameTo(new File(dir, "moved-away")));
        File signature = new File(dir, FeedSnapshotCache.SIGNATURE);
        assertTrue(signature.setLastModified(1_000_000L));
        assertNull("an unchanged file is not imported again", new FeedSnapshotCache(dir).likedSongs(ACCOUNT));
        assertEquals("the file was not read again (reading it records it again)", 1_000_000L, signature.lastModified());
        assertTrue(legacy.delete());
        new FeedSnapshotCacheV3(dir).saveLikedSongs(ACCOUNT, songs(600, 6, false));
        assertTrue(legacy.setLastModified(modified + 60_000L));
        assertEquals("a changed file is imported into the missing folder",
                songs(600, 6, false), new FeedSnapshotCache(dir).likedSongs(ACCOUNT));
    }

    // ------------------------------------------------------------------------------------
    // Measurements (printed for the optimisation notes)
    // ------------------------------------------------------------------------------------

    /**
     * Prints size and timing figures for the old and the current store. It is a measurement rather
     * than a check and takes about 20 seconds, so it runs only when SPOTISHIT_BENCHMARKS=1 is set.
     */
    @Test
    public void measuresLargeLibraries() throws Exception {
        assumeTrue("1".equals(System.getenv("SPOTISHIT_BENCHMARKS")));
        measure(2_000, 20, 100);
        measure(10_000, 50, 200);
    }

    private void measure(int likedCount, int playlistCount, int playlistSize) throws Exception {
        List<SongsModel> liked = songs(0, likedCount, false);
        File oldDir = folder.newFolder("old-" + likedCount);
        File newDir = folder.newFolder("new-" + likedCount);

        // Fill both stores the same way.
        FeedSnapshotCacheV3 old = new FeedSnapshotCacheV3(oldDir);
        FeedSnapshotCache fresh = new FeedSnapshotCache(newDir);
        old.saveLikedSongs(ACCOUNT, liked);
        fresh.saveLikedSongs(ACCOUNT, liked);
        for (int p = 0; p < playlistCount; p++) {
            List<SongsModel> list = songs(100_000 + p * playlistSize, playlistSize, true);
            old.savePlaylistSongs(ACCOUNT, "pl" + p, list);
            fresh.savePlaylistSongs(ACCOUNT, "pl" + p, list);
        }
        long oldBytes = new File(oldDir, "feeds.json").length();
        long newBytes = folderSize(new File(newDir, FeedSnapshotCache.CATALOG));

        Sample oldOpen = sample(() -> new FeedSnapshotCacheV3(oldDir).likedSongs(ACCOUNT));
        Sample newOpen = sample(() -> new FeedSnapshotCache(newDir).likedSongs(ACCOUNT));
        FeedSnapshotCacheV3 oldWarm = new FeedSnapshotCacheV3(oldDir);
        FeedSnapshotCache newWarm = new FeedSnapshotCache(newDir);
        Sample oldMeta = sample(() -> { oldWarm.savePlaylistMeta(ACCOUNT, "pl0", 1L, "x", false); return null; });
        Sample newMeta = sample(() -> { newWarm.savePlaylistMeta(ACCOUNT, "pl0", 1L, "x", false); return null; });
        List<SongsModel> page = songs(900_000, 100, true);
        Sample oldPage = sample(() -> { oldWarm.savePlaylistSongs(ACCOUNT, "pl1", page); return null; });
        Sample newPage = sample(() -> { newWarm.savePlaylistSongs(ACCOUNT, "pl1", page); return null; });
        Sample oldLiked = sample(() -> { oldWarm.saveLikedSongs(ACCOUNT, liked); return null; });
        Sample newLiked = sample(() -> { newWarm.saveLikedSongs(ACCOUNT, liked); return null; });
        long oldRetained = retained(() -> new FeedSnapshotCacheV3(oldDir));
        long newRetained = retained(() -> new FeedSnapshotCache(newDir));

        int total = likedCount + playlistCount * playlistSize;
        System.out.printf("catalog %d liked + %d playlists x %d = %d tracks%n", likedCount, playlistCount, playlistSize, total);
        System.out.printf("  on disk: old %d KB in one file, new %d KB in %d parts%n", oldBytes / 1024, newBytes / 1024, playlistCount + 2);
        System.out.printf("  retained by the store after opening: old %d KB, new %d KB%n", oldRetained / 1024, newRetained / 1024);
        report("open and read Liked Songs", oldOpen, newOpen);
        report("save one playlist probe time", oldMeta, newMeta);
        report("save a 100-row playlist page", oldPage, newPage);
        report("save Liked Songs", oldLiked, newLiked);
        assertNotNull(newWarm.likedSongs(ACCOUNT));
    }

    private interface Action { Object run() throws Exception; }

    private static final class Sample {
        final double ms;
        final long allocated;
        Sample(double ms, long allocated) { this.ms = ms; this.allocated = allocated; }
    }

    private static Sample sample(Action action) throws Exception {
        for (int i = 0; i < 2; i++) action.run();
        int runs = 5;
        long allocatedBefore = allocatedBytes();
        long started = System.nanoTime();
        for (int i = 0; i < runs; i++) action.run();
        long elapsed = System.nanoTime() - started;
        long allocated = allocatedBytes() - allocatedBefore;
        return new Sample(elapsed / 1e6 / runs, allocated / runs);
    }

    private static void report(String label, Sample before, Sample after) {
        System.out.printf("  %s: old %.1f ms / %d KB allocated, new %.1f ms / %d KB allocated%n",
                label, before.ms, before.allocated / 1024, after.ms, after.allocated / 1024);
    }

    // The unit test classpath is compiled against android.jar, which has no java.lang.management,
    // so the JVM's per-thread allocation counter is reached by reflection.
    private static long allocatedBytes() {
        try {
            Object bean = Class.forName("java.lang.management.ManagementFactory")
                    .getMethod("getThreadMXBean").invoke(null);
            Class<?> sun = Class.forName("com.sun.management.ThreadMXBean");
            if (!sun.isInstance(bean)) return 0L;
            return (Long) sun.getMethod("getThreadAllocatedBytes", long.class)
                    .invoke(bean, Thread.currentThread().getId());
        } catch (ReflectiveOperationException e) {
            return 0L;
        }
    }

    private static long retained(Action open) throws Exception {
        long before = usedAfterGc();
        Object held = open.run();
        long after = usedAfterGc();
        if (held.hashCode() == 42) System.out.print("");
        return Math.max(0L, after - before);
    }

    private static long usedAfterGc() throws InterruptedException {
        Runtime runtime = Runtime.getRuntime();
        for (int i = 0; i < 4; i++) {
            System.gc();
            Thread.sleep(40);
        }
        return runtime.totalMemory() - runtime.freeMemory();
    }

    /** The folder that holds the catalog of [accountKey] under [dir]. */
    static File accountDir(File dir, String accountKey) {
        return FeedSnapshotCache.folderOf(dir, accountKey);
    }

    private static long folderSize(File path) {
        if (path.isFile()) return path.length();
        long total = 0;
        File[] children = path.listFiles();
        if (children != null) for (File child : children) total += folderSize(child);
        return total;
    }

    // ------------------------------------------------------------------------------------
    // Synthetic data
    // ------------------------------------------------------------------------------------

    static List<SongsModel> songs(int first, int count, boolean withDates) {
        List<SongsModel> list = new ArrayList<>(count);
        for (int i = first; i < first + count; i++) {
            String id = trackId(i);
            list.add(new SongsModel(i, "Song title number " + i + (i % 50 == 0 ? " (feat. Ünïcødé ★)" : ""),
                    "Album " + (i / 10), "Artist " + (i % 300) + ", Guest " + (i % 17),
                    "https://i.scdn.co/image/ab67616d0000b273" + String.format("%024x", (long) i * 2654435761L),
                    "spotify:track:" + id, id, i % 7 == 0, 180_000 + i,
                    withDates ? Long.valueOf(1_600_000_000_000L + i * 1000L) : null));
        }
        return list;
    }

    private static String trackId(int i) {
        String alphabet = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
        StringBuilder id = new StringBuilder(22);
        long value = (i + 1L) * 0x9E3779B97F4A7C15L;
        for (int k = 0; k < 22; k++) {
            id.append(alphabet.charAt((int) Long.remainderUnsigned(value, 62)));
            value = Long.divideUnsigned(value, 62) + k * 31L;
        }
        return id.toString();
    }

    private static AlbumsModel album(int id, String name) {
        return new AlbumsModel(id, "Artist", "https://img/" + id, name, "", "playlist", "", 10, false, "<b>about</b>");
    }

    private interface Throwing { void run() throws Exception; }

    private static void assertThrows(Throwing action) {
        try {
            action.run();
        } catch (Exception expected) {
            return;
        }
        throw new AssertionError("Expected an exception");
    }
}
