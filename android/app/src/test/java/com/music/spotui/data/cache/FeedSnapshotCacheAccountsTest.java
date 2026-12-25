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

import static com.music.spotui.data.cache.FeedSnapshotCacheRecoveryTest.copyTree;
import static com.music.spotui.data.cache.FeedSnapshotCacheRecoveryTest.deleteTree;
import static com.music.spotui.data.cache.FeedSnapshotCacheReleaseGateTest.playlistPartName;
import static com.music.spotui.data.cache.FeedSnapshotCacheTest.accountDir;
import static com.music.spotui.data.cache.FeedSnapshotCacheTest.songs;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.music.spotui.data.entity.AlbumsModel;
import com.music.spotui.data.entity.HomeFeedModel;
import com.music.spotui.data.entity.HomeItem;
import com.music.spotui.data.entity.HomeSection;
import com.music.spotui.data.entity.LibraryEntry;
import com.music.spotui.data.entity.SongsModel;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Checks the per-account folders of the offline catalog: the removal of what development builds
 * left, the folders kept for the logins used most recently (every language of a login counted
 * once), the removal of a login's folders at an explicit sign-out, and the limit on saved lists
 * outside the library.
 */
public class FeedSnapshotCacheAccountsTest {
    private static final String ACCOUNT = "account-a";
    private static final String OTHER = "account-b";
    private static final String THIRD = "account-c";
    private static final String FOURTH = "account-d";
    /** A cookie hash, as the app's account keys start with. */
    private static final String HASH = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    /** The same login with another language. */
    private static final String HASH_DE = HASH + "-de";

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    /**
     * A catalog of [account] with Home, Liked Songs, two playlists (the second one stored while
     * still loading), a header and refresh times.
     */
    private static FeedSnapshotCache filled(File dir, String account) {
        FeedSnapshotCache cache = new FeedSnapshotCache(dir);
        assertTrue(cache.saveLikedSongs(account, songs(0, 20, false)));
        assertTrue(cache.savePlaylistSongs(account, "pl1", songs(1_000, 30, true)));
        cache.savePlaylist(account, "pl1", album(1, "First"));
        cache.saveHome(account, home("Home of " + account));
        cache.saveLikedSongsMeta(account, 42L, "sig-liked");
        cache.savePlaylistMeta(account, "pl1", 77L, "sig-pl1", true);
        assertTrue(cache.savePartialPlaylistSongs(account, "pl2", songs(2_000, 10, true)));
        assertNull(cache.getLastSaveError());
        return cache;
    }

    // ------------------------------------------------------------------------------------
    // Account folders
    // ------------------------------------------------------------------------------------

    @Test
    public void switchingBackFindsTheListsAsTheyWere() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>(ACCOUNT);
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        assertTrue(cache.saveLikedSongs(ACCOUNT, songs(0, 5, false)));
        cache.saveLikedSongsMeta(ACCOUNT, 42L, "sig");
        assertTrue(cache.savePlaylistSongs(ACCOUNT, "pl1", songs(100, 4, true)));
        cache.savePlaylistMeta(ACCOUNT, "pl1", 77L, "sig-pl1", true);

        signedIn.set(OTHER);
        assertTrue(cache.saveLikedSongs(OTHER, songs(500, 3, false)));
        cache.saveLikedSongsMeta(OTHER, 99L, "sig-b");

        signedIn.set(ACCOUNT);
        for (FeedSnapshotCache c : new FeedSnapshotCache[]{cache, new FeedSnapshotCache(dir, signedIn::get)}) {
            assertEquals(songs(0, 5, false), c.likedSongs(ACCOUNT));
            assertEquals("nothing is marked stale by the switch", 42L, c.likedSongsUpdatedAtMs(ACCOUNT));
            assertEquals(77L, c.playlistFullyRefreshedAtMs(ACCOUNT, "pl1"));
            assertEquals(songs(500, 3, false), c.likedSongs(OTHER));
            assertEquals(99L, c.likedSongsUpdatedAtMs(OTHER));
        }
    }

    @Test
    public void onlyTheThreeAccountsUsedMostRecentlyAreKept() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        long now = System.currentTimeMillis();
        String[] accounts = {ACCOUNT, OTHER, THIRD};
        for (int i = 0; i < accounts.length; i++) {
            signedIn.set(accounts[i]);
            assertTrue(cache.saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            used(dir, accounts[i], now - (4 - i) * 1_000_000L);
        }

        signedIn.set(FOURTH);
        assertTrue(cache.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertFalse("the account used least recently is removed", accountDir(dir, ACCOUNT).exists());
        assertNull(cache.likedSongs(ACCOUNT));
        assertEquals(songs(100, 3, false), cache.likedSongs(OTHER));
        assertEquals(songs(200, 3, false), cache.likedSongs(THIRD));
        assertEquals(songs(900, 3, false), cache.likedSongs(FOURTH));
        assertEquals(FeedSnapshotCache.MAX_ACCOUNTS, loginFolders(dir));
    }

    @Test
    public void readingTheSignedInAccountCountsAsUse() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        long now = System.currentTimeMillis();
        String[] accounts = {ACCOUNT, OTHER, THIRD};
        for (int i = 0; i < accounts.length; i++) {
            signedIn.set(accounts[i]);
            assertTrue(cache.saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            used(dir, accounts[i], now - (4 - i) * 1_000_000L);
        }

        // Account A, used least recently, signs in again and opens its lists.
        signedIn.set(ACCOUNT);
        FeedSnapshotCache reopened = new FeedSnapshotCache(dir, signedIn::get);
        assertEquals(songs(0, 3, false), reopened.likedSongs(ACCOUNT));
        signedIn.set(FOURTH);
        assertTrue(reopened.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertTrue(accountDir(dir, ACCOUNT).isDirectory());
        assertFalse("now account B was used least recently", accountDir(dir, OTHER).exists());
        assertTrue(accountDir(dir, THIRD).isDirectory());
    }

    @Test
    public void signedInAccountIsKeptAtStartEvenWhenItWasUsedLeastRecently() throws IOException {
        File dir = folder.newFolder("catalog");
        String[] accounts = {ACCOUNT, OTHER, THIRD, FOURTH};
        long now = System.currentTimeMillis();
        for (int i = 0; i < accounts.length; i++) {
            File own = folder.newFolder("own-" + i);
            assertTrue(new FeedSnapshotCache(own).saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            copyTree(accountDir(own, accounts[i]), accountDir(dir, accounts[i]));
            used(dir, accounts[i], now - (5 - i) * 1_000_000L);
        }

        // The supplier cannot answer: no folder is removed.
        new FeedSnapshotCache(dir, () -> { throw new IllegalStateException("not ready"); });
        assertEquals(4, loginFolders(dir));

        FeedSnapshotCache cache = new FeedSnapshotCache(dir, () -> ACCOUNT);
        assertEquals(songs(0, 3, false), cache.likedSongs(ACCOUNT));
        assertFalse("the oldest of the other accounts is removed", accountDir(dir, OTHER).exists());
        assertTrue(accountDir(dir, THIRD).isDirectory());
        assertTrue(accountDir(dir, FOURTH).isDirectory());
    }

    @Test
    public void foldersOfDevelopmentBuildsAndUnfinishedStepsAreRemoved() throws IOException {
        File dir = folder.getRoot();
        filled(dir, ACCOUNT);
        File login = accountDir(dir, ACCOUNT).getParentFile();
        String[] leftovers = {"v4/parts", "v4.tmp/parts", "v4.old", "accounts/abc/parts", "legacy.pending"};
        for (String path : leftovers) assertTrue(new File(dir, path).mkdirs());
        Files.write(new File(dir, "legacy-imported.json").toPath(), new byte[]{1});
        File staged = new File(login, "staged.tmp");
        File removing = new File(login.getParentFile(), "abc.gone");
        assertTrue(staged.mkdirs());
        assertTrue(removing.mkdirs());

        FeedSnapshotCache reopened = new FeedSnapshotCache(dir, () -> ACCOUNT);
        for (String path : new String[]{"v4", "v4.tmp", "v4.old", "accounts", "legacy.pending", "legacy-imported.json"}) {
            assertFalse(path + " is removed", new File(dir, path).exists());
        }
        assertFalse(staged.exists());
        assertFalse(removing.exists());
        assertEquals("the account's folder is kept", songs(0, 20, false), reopened.likedSongs(ACCOUNT));
    }

    @Test
    public void signedInAccountWithoutAFolderDoesNotTakeASlot() throws IOException {
        File dir = folder.getRoot();
        long now = System.currentTimeMillis();
        String[] accounts = {ACCOUNT, OTHER, THIRD, FOURTH};
        // Four folders exist at start, as copied from a phone; the signed-in account has none.
        for (int i = 0; i < accounts.length; i++) {
            File own = folder.newFolder("own-" + i);
            assertTrue(new FeedSnapshotCache(own).saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            copyTree(accountDir(own, accounts[i]).getParentFile(), accountDir(dir, accounts[i]).getParentFile());
            used(dir, accounts[i], now - (5 - i) * 1_000_000L);
        }

        new FeedSnapshotCache(dir, () -> "account-e");
        assertEquals("three logins are kept", FeedSnapshotCache.MAX_ACCOUNTS, loginFolders(dir));
        assertFalse(accountDir(dir, ACCOUNT).exists());
        assertTrue(accountDir(dir, OTHER).isDirectory());
    }

    @Test
    public void everyLanguageOfALoginCountsOnceAndGoesTogether() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        long now = System.currentTimeMillis();
        String[] keys = {HASH, HASH_DE, OTHER, THIRD};
        for (int i = 0; i < keys.length; i++) {
            signedIn.set(keys[i]);
            assertTrue(cache.saveLikedSongs(keys[i], songs(i * 100, 3, false)));
            used(dir, keys[i], now - (5 - i) * 1_000_000L);
        }
        // The two languages share one login folder, so three logins exist and none is removed.
        assertTrue(accountDir(dir, HASH).isDirectory());
        assertTrue(accountDir(dir, HASH_DE).isDirectory());
        assertEquals(accountDir(dir, HASH).getParentFile(), accountDir(dir, HASH_DE).getParentFile());
        assertEquals(3, loginFolders(dir));

        // A fourth login: the login used least recently goes, in every language.
        signedIn.set(FOURTH);
        assertTrue(cache.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertFalse(accountDir(dir, HASH).getParentFile().exists());
        assertEquals(songs(200, 3, false), cache.likedSongs(OTHER));
        assertEquals(FeedSnapshotCache.MAX_ACCOUNTS, loginFolders(dir));
    }

    @Test
    public void loginThatSignsInDuringTheRemovalKeepsItsFolder() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>();
        AtomicInteger steps = new AtomicInteger();
        AtomicReference<String> switchTo = new AtomicReference<>();
        // The session hook stands for the app's session lock. At the step chosen by the test,
        // another account signs in just before the step runs, as a switch on another thread would.
        java.util.function.Consumer<Runnable> session = step -> {
            String next = switchTo.getAndSet(null);
            if (next != null) signedIn.set(next);
            steps.incrementAndGet();
            step.run();
        };
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get, session);
        long now = System.currentTimeMillis();
        String[] accounts = {ACCOUNT, OTHER, THIRD};
        for (int i = 0; i < accounts.length; i++) {
            signedIn.set(accounts[i]);
            assertTrue(cache.saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            used(dir, accounts[i], now - (4 - i) * 1_000_000L);
        }

        // A save of the previous account races with a switch: its folder is not created.
        signedIn.set(FOURTH);
        switchTo.set("account-e");
        assertFalse(cache.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertFalse(accountDir(dir, FOURTH).exists());

        // Account D creates its folder, and account A, used least recently, signs in while the
        // folders to remove are chosen: A keeps its folder and B, the next oldest, goes.
        signedIn.set(FOURTH);
        int before = steps.get();
        cache = new FeedSnapshotCache(dir, signedIn::get, step -> {
            if (steps.incrementAndGet() == before + 2) signedIn.set(ACCOUNT);
            step.run();
        });
        assertTrue(cache.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertTrue(accountDir(dir, ACCOUNT).isDirectory());
        assertFalse(accountDir(dir, OTHER).exists());
        assertTrue(accountDir(dir, THIRD).isDirectory());
        assertTrue(accountDir(dir, FOURTH).isDirectory());
    }

    @Test
    public void signOutRemovesEveryLanguageOfTheLoginAndItsOlderBuildFile() {
        File dir = folder.getRoot();
        new FeedSnapshotCacheV3(dir).saveLikedSongs(HASH, songs(0, 4, false));
        AtomicReference<String> signedIn = new AtomicReference<>(HASH);
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        assertEquals("the older build's file was imported", songs(0, 4, false), cache.likedSongs(HASH));
        signedIn.set(HASH_DE);
        assertTrue(cache.saveLikedSongs(HASH_DE, songs(0, 5, false)));
        signedIn.set(OTHER);
        assertTrue(cache.saveLikedSongs(OTHER, songs(500, 3, false)));
        File legacy = new File(dir, "feeds.json");

        // Nothing is removed while the login is signed in, in any language, or while the
        // signed-in account cannot be told.
        signedIn.set(HASH_DE);
        assertTrue(FeedSnapshotCache.markRemoval(dir, HASH));
        assertFalse(cache.removeLogin(HASH));
        assertTrue(accountDir(dir, HASH).isDirectory());
        assertTrue(FeedSnapshotCache.markRemoval(dir, HASH));
        assertFalse(new FeedSnapshotCache(dir, () -> { throw new IllegalStateException("not ready"); }).removeLogin(HASH));
        assertTrue(accountDir(dir, HASH_DE).isDirectory());

        signedIn.set("");
        assertTrue(FeedSnapshotCache.markRemoval(dir, HASH));
        assertTrue(cache.removeLogin(HASH));
        assertFalse(accountDir(dir, HASH).getParentFile().exists());
        assertFalse("the older build's file of that login is removed", legacy.exists());
        assertFalse(new File(dir, FeedSnapshotCache.SIGNATURE).exists());
        assertNull(cache.likedSongs(HASH_DE));
        assertEquals("other logins keep their folders", songs(500, 3, false), cache.likedSongs(OTHER));
    }

    @Test
    public void signOutKeepsAnOlderBuildFileOfAnotherLogin() {
        File dir = folder.getRoot();
        new FeedSnapshotCacheV3(dir).saveLikedSongs(OTHER, songs(0, 4, false));
        AtomicReference<String> signedIn = new AtomicReference<>(ACCOUNT);
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        assertTrue(cache.saveLikedSongs(ACCOUNT, songs(100, 3, false)));
        signedIn.set("");
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        assertTrue(cache.removeLogin(ACCOUNT));
        assertTrue(new File(dir, "feeds.json").isFile());
        assertEquals(songs(0, 4, false), cache.likedSongs(OTHER));
    }

    // ------------------------------------------------------------------------------------
    // H22: a folder left empty by a failed first write is not a stored login
    // ------------------------------------------------------------------------------------

    /**
     * A session hook that, when armed with an account key, makes the next first index write of
     * that account fail after its folder was created: an empty folder takes the place of the
     * index's temporary file, as a full disk would refuse the write.
     */
    private static java.util.function.Consumer<Runnable> failingFirstIndex(File dir, AtomicReference<String> armed) {
        return step -> {
            step.run();
            String key = armed.getAndSet(null);
            if (key != null && accountDir(dir, key).isDirectory()) {
                assertTrue(new File(accountDir(dir, key), "index.json.tmp").mkdirs());
            }
        };
    }

    @Test
    public void failedFirstWriteLeavesNoFolderAndRemovesNoLogin() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>();
        AtomicReference<String> armed = new AtomicReference<>();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get, failingFirstIndex(dir, armed));
        long now = System.currentTimeMillis();
        String[] accounts = {ACCOUNT, OTHER, THIRD};
        for (int i = 0; i < accounts.length; i++) {
            signedIn.set(accounts[i]);
            assertTrue(cache.saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            used(dir, accounts[i], now - (4 - i) * 1_000_000L);
        }

        signedIn.set(FOURTH);
        armed.set(FOURTH);
        assertFalse(cache.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertFalse("the folders created for the failed write are removed", accountDir(dir, FOURTH).getParentFile().exists());

        // Another login opens the catalog: the three stored logins keep their lists.
        FeedSnapshotCache reopened = new FeedSnapshotCache(dir, () -> "account-e");
        for (int i = 0; i < accounts.length; i++) {
            assertEquals(songs(i * 100, 3, false), reopened.likedSongs(accounts[i]));
        }

        // The first write that succeeds counts the login as new and keeps three logins.
        assertTrue(cache.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertFalse(accountDir(dir, ACCOUNT).exists());
        assertEquals(songs(900, 3, false), cache.likedSongs(FOURTH));
        assertEquals(FeedSnapshotCache.MAX_ACCOUNTS, loginFolders(dir));
    }

    @Test
    public void newLoginRemovesNoLoginBeforeItsFirstListIsStored() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        long now = System.currentTimeMillis();
        String[] accounts = {ACCOUNT, OTHER, THIRD};
        for (int i = 0; i < accounts.length; i++) {
            signedIn.set(accounts[i]);
            assertTrue(cache.saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            used(dir, accounts[i], now - (4 - i) * 1_000_000L);
        }

        // A refresh time written for a new login creates its folder and index, but no list.
        signedIn.set(FOURTH);
        cache.saveLikedSongsMeta(FOURTH, 42L, "sig");
        assertTrue("the new login's index is written", new File(accountDir(dir, FOURTH), "index.json").isFile());
        assertTrue("no login is removed for an index alone", accountDir(dir, ACCOUNT).exists());

        // An open in this state does not count the index-only login either.
        FeedSnapshotCache reopened = new FeedSnapshotCache(dir, signedIn::get);
        for (int i = 0; i < accounts.length; i++) {
            assertEquals(songs(i * 100, 3, false), reopened.likedSongs(accounts[i]));
        }

        // Its first stored list counts it, and the login used least recently goes. The list is
        // stored through the reopened instance, which did not create the folder (L8).
        assertTrue(reopened.saveLikedSongs(FOURTH, songs(900, 3, false)));
        assertFalse(accountDir(dir, ACCOUNT).exists());
        assertEquals(songs(100, 3, false), reopened.likedSongs(OTHER));
        assertEquals(songs(900, 3, false), reopened.likedSongs(FOURTH));
        assertEquals(FeedSnapshotCache.MAX_ACCOUNTS, loginFolders(dir));
    }

    @Test
    public void emptyFolderOfAnEarlierFailedWriteDoesNotTakeASlot() throws IOException {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        long now = System.currentTimeMillis();
        String[] accounts = {ACCOUNT, OTHER, THIRD};
        for (int i = 0; i < accounts.length; i++) {
            signedIn.set(accounts[i]);
            assertTrue(cache.saveLikedSongs(accounts[i], songs(i * 100, 3, false)));
            used(dir, accounts[i], now - (4 - i) * 1_000_000L);
        }
        // An earlier build left the empty folders of a write that failed, used most recently,
        // and a login whose only file is a damaged part that was set aside.
        assertTrue(new File(accountDir(dir, FOURTH), "parts").mkdirs());
        used(dir, FOURTH, now);
        File damaged = new File(new File(accountDir(dir, "account-e"), "parts"), "c-home.json.corrupt");
        assertTrue(damaged.getParentFile().mkdirs());
        Files.write(damaged.toPath(), new byte[]{1});
        used(dir, "account-e", now);

        FeedSnapshotCache reopened = new FeedSnapshotCache(dir, () -> "account-x");
        assertFalse(accountDir(dir, FOURTH).getParentFile().exists());
        for (int i = 0; i < accounts.length; i++) {
            assertEquals(songs(i * 100, 3, false), reopened.likedSongs(accounts[i]));
        }
    }

    @Test
    public void failedFirstWriteBetweenAFailedImportAndItsRetryDoesNotStopTheImport() throws IOException {
        File dir = folder.getRoot();
        new FeedSnapshotCacheV3(dir).saveLikedSongs(ACCOUNT, songs(0, 8, false));
        File login = accountDir(dir, ACCOUNT).getParentFile();
        assertTrue(login.getParentFile().mkdirs());
        Files.write(login.toPath(), new byte[]{1});
        long retry = FeedSnapshotCache.readOnlyRetryMs;
        FeedSnapshotCache.readOnlyRetryMs = 3_600_000L;
        try {
            AtomicReference<String> armed = new AtomicReference<>();
            FeedSnapshotCache cache = new FeedSnapshotCache(dir, () -> ACCOUNT, failingFirstIndex(dir, armed));
            assertNull("the import failed and waits for its retry", cache.likedSongs(ACCOUNT));
            assertTrue(login.delete());
            armed.set(ACCOUNT);
            assertFalse(cache.saveLikedSongs(ACCOUNT, songs(500, 2, false)));

            assertEquals("the next start imports the file", songs(0, 8, false),
                    new FeedSnapshotCache(dir, () -> ACCOUNT).likedSongs(ACCOUNT));
        } finally {
            FeedSnapshotCache.readOnlyRetryMs = retry;
        }
    }

    // ------------------------------------------------------------------------------------
    // M29, M30: the older build's file and removals that do not finish
    // ------------------------------------------------------------------------------------

    @Test
    public void signOutReadsTheOwnerFromTheOlderBuildFileItself() throws IOException {
        // Two files of the same size: a restore puts B's file in place of A's with A's time.
        File dir = folder.getRoot();
        File other = folder.newFolder("other");
        new FeedSnapshotCacheV3(dir).saveLikedSongs(ACCOUNT, songs(0, 4, false));
        new FeedSnapshotCacheV3(other).saveLikedSongs(OTHER, songs(0, 4, false));
        File legacy = new File(dir, "feeds.json");
        File replacement = new File(other, "feeds.json");
        assertEquals(legacy.length(), replacement.length());
        new FeedSnapshotCache(dir, () -> ACCOUNT);
        assertTrue("A's file was looked at and recorded", new File(dir, FeedSnapshotCache.SIGNATURE).isFile());
        long time = legacy.lastModified();
        Files.copy(replacement.toPath(), legacy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertTrue(legacy.setLastModified(time));

        AtomicReference<String> signedIn = new AtomicReference<>("");
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        assertTrue(new FeedSnapshotCache(dir, signedIn::get).removeLogin(ACCOUNT));
        assertArrayEquals("B's file is kept", Files.readAllBytes(replacement.toPath()), Files.readAllBytes(legacy.toPath()));

        // The other way round: the record names B, the file is A's, and A signs out.
        File own = folder.newFolder("own");
        new FeedSnapshotCacheV3(own).saveLikedSongs(ACCOUNT, songs(0, 4, false));
        time = legacy.lastModified();
        Files.copy(new File(own, "feeds.json").toPath(), legacy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertTrue(legacy.setLastModified(time));
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        assertTrue(new FeedSnapshotCache(dir, signedIn::get).removeLogin(ACCOUNT));
        assertFalse("A's file is removed", legacy.exists());
    }

    @Test
    public void signOutThatStoppedBeforeTheRemovalIsFinishedAtTheNextStart() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>(ACCOUNT);
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        assertTrue(cache.saveLikedSongs(ACCOUNT, songs(0, 3, false)));
        signedIn.set(OTHER);
        assertTrue(cache.saveLikedSongs(OTHER, songs(100, 3, false)));

        // A signs out, and the process stops after the removal was recorded.
        signedIn.set("");
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        assertEquals(1, pendingRemovals(dir));

        signedIn.set(OTHER);
        FeedSnapshotCache reopened = new FeedSnapshotCache(dir, signedIn::get);
        assertFalse(accountDir(dir, ACCOUNT).getParentFile().exists());
        assertEquals(0, pendingRemovals(dir));
        assertEquals(songs(100, 3, false), reopened.likedSongs(OTHER));
    }

    @Test
    public void pendingRemovalWaitsForTheSignedInAccountAndIsDroppedWhenTheLoginReturns() {
        File dir = folder.getRoot();
        assertTrue(new FeedSnapshotCache(dir, () -> ACCOUNT).saveLikedSongs(ACCOUNT, songs(0, 3, false)));
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));

        new FeedSnapshotCache(dir, () -> { throw new IllegalStateException("not ready"); });
        assertTrue("nothing is removed while the signed-in account cannot be told", accountDir(dir, ACCOUNT).isDirectory());
        assertEquals(1, pendingRemovals(dir));

        new FeedSnapshotCache(dir, () -> ACCOUNT);
        assertTrue(accountDir(dir, ACCOUNT).isDirectory());
        assertEquals("the login signed in again, so the record is dropped", 0, pendingRemovals(dir));
        new FeedSnapshotCache(dir, () -> "");
        assertTrue(accountDir(dir, ACCOUNT).isDirectory());
    }

    @Test
    public void usingTheLoginAgainDropsItsPendingRemoval() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>(ACCOUNT);
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        assertTrue(cache.saveLikedSongs(ACCOUNT, songs(0, 3, false)));
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        // The next start cannot tell the signed-in account yet, so the removal waits; then A
        // turns out to be signed in again and its catalog is read.
        java.util.concurrent.atomic.AtomicBoolean known = new java.util.concurrent.atomic.AtomicBoolean();
        FeedSnapshotCache next = new FeedSnapshotCache(dir, () -> {
            if (!known.get()) throw new IllegalStateException("not ready");
            return signedIn.get();
        });
        assertEquals(1, pendingRemovals(dir));
        known.set(true);
        assertEquals(songs(0, 3, false), next.likedSongs(ACCOUNT));
        assertEquals(0, pendingRemovals(dir));
        assertTrue(new FeedSnapshotCache(dir, () -> "").likedSongs(ACCOUNT) != null);
    }

    @Test
    public void olderBuildFileThatCouldNotBeRemovedIsRemovedAtTheNextStart() {
        File dir = folder.getRoot();
        new FeedSnapshotCacheV3(dir).saveLikedSongs(ACCOUNT, songs(0, 4, false));
        AtomicReference<String> signedIn = new AtomicReference<>(ACCOUNT);
        File legacy = new File(dir, "feeds.json");
        AtomicInteger steps = new AtomicInteger(-1);
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get, step -> {
            // The second step of the armed removal is the removal of the file. The file changes
            // just before it, so it is not removed, as a failed unlink leaves it.
            if (steps.get() >= 0 && steps.incrementAndGet() == 2) {
                assertTrue(legacy.setLastModified(legacy.lastModified() - 10_000L));
            }
            step.run();
        });
        assertEquals(songs(0, 4, false), cache.likedSongs(ACCOUNT));

        signedIn.set("");
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        steps.set(0);
        assertFalse("a step failed", cache.removeLogin(ACCOUNT));
        assertFalse(accountDir(dir, ACCOUNT).getParentFile().exists());
        assertTrue(legacy.isFile());
        assertEquals(1, pendingRemovals(dir));

        FeedSnapshotCache reopened = new FeedSnapshotCache(dir, signedIn::get);
        assertFalse("the file is removed before it could be imported again", legacy.exists());
        assertEquals(0, pendingRemovals(dir));
        assertNull(reopened.likedSongs(ACCOUNT));
    }

    // ------------------------------------------------------------------------------------
    // M15: saved lists outside the library are limited
    // ------------------------------------------------------------------------------------

    @Test
    public void listsOutsideTheLibraryAreLimitedOpenedLeastRecentlyFirst() {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir);
        int limit = FeedSnapshotCache.MAX_OTHER_PLAYLISTS;
        cache.saveLibrary(ACCOUNT, List.of(
                new LibraryEntry("lib0", "Library 0", "Playlist", "", true, ""),
                new LibraryEntry("lib1", "Library 1", "Playlist", "", true, "")));
        assertTrue(cache.saveLikedSongs(ACCOUNT, songs(0, 5, false)));
        long base = System.currentTimeMillis() - 10_000_000L;
        File parts = new File(accountDir(dir, ACCOUNT), "parts");
        for (int i = 0; i < 2; i++) {
            assertTrue(cache.savePlaylistSongs(ACCOUNT, "lib" + i, songs(100 + i, 1, true)));
            assertTrue(new File(parts, playlistPartName("lib" + i)).setLastModified(base - 1_000_000L));
        }
        for (int i = 0; i < limit; i++) {
            assertTrue(cache.savePlaylistSongs(ACCOUNT, "o" + i, songs(1_000 + i, 1, true)));
            cache.savePlaylistMeta(ACCOUNT, "o" + i, 10L + i, "sig" + i, true);
            assertTrue(new File(parts, playlistPartName("o" + i)).setLastModified(base + i * 1_000L));
        }
        cache.savePlaylist(ACCOUNT, "o1", album(1, "Header of o1"));
        assertTrue(new File(parts, playlistPartName("o1")).setLastModified(base + 1_000L));
        // Opening o0 makes it the list opened most recently.
        assertNotNull(cache.playlistSongs(ACCOUNT, "o0"));

        assertTrue(cache.savePlaylistSongs(ACCOUNT, "o" + limit, songs(9_000, 1, true)));
        assertNull("the list opened least recently is removed", cache.playlistSongs(ACCOUNT, "o1"));
        assertEquals(0L, cache.playlistUpdatedAtMs(ACCOUNT, "o1"));
        assertEquals("", cache.playlistSignature(ACCOUNT, "o1"));
        assertNull(cache.playlist(ACCOUNT, "o1"));
        assertNotNull(cache.playlistSongs(ACCOUNT, "o0"));
        assertNotNull(cache.playlistSongs(ACCOUNT, "o2"));
        assertEquals(12L, cache.playlistUpdatedAtMs(ACCOUNT, "o2"));
        assertNotNull(cache.playlistSongs(ACCOUNT, "o" + limit));
        assertNotNull("library lists stay", cache.playlistSongs(ACCOUNT, "lib0"));
        assertNotNull(cache.playlistSongs(ACCOUNT, "lib1"));
        assertEquals(songs(0, 5, false), cache.likedSongs(ACCOUNT));
        assertEquals(limit + 2, playlistParts(parts));
        assertNull(new FeedSnapshotCache(dir).playlistSongs(ACCOUNT, "o1"));
    }

    @Test
    public void withoutAStoredLibraryNoListIsRemoved() {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir);
        int count = FeedSnapshotCache.MAX_OTHER_PLAYLISTS + 3;
        for (int i = 0; i < count; i++) assertTrue(cache.savePlaylistSongs(ACCOUNT, "o" + i, songs(i, 1, true)));
        assertEquals(count, playlistParts(new File(accountDir(dir, ACCOUNT), "parts")));

        // Saving the library applies the limit at once.
        cache.saveLibrary(ACCOUNT, List.of(new LibraryEntry("lib0", "Library 0", "Playlist", "", true, "")));
        assertEquals(FeedSnapshotCache.MAX_OTHER_PLAYLISTS, playlistParts(new File(accountDir(dir, ACCOUNT), "parts")));
    }

    // ------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------

    private static int pendingRemovals(File dir) {
        String[] records = new File(dir, "removals").list();
        return records == null ? 0 : records.length;
    }

    private static int loginFolders(File dir) {
        File[] folders = new File(dir, FeedSnapshotCache.CATALOG).listFiles(File::isDirectory);
        return folders == null ? 0 : folders.length;
    }

    /** Dates the folder of [account] and its login folder to [time], the time it was last used. */
    // ------------------------------------------------------------------------------------
    // Round 8: removals from stored lists (H33), the removal record (M39)
    // ------------------------------------------------------------------------------------

    @Test
    public void removalFromAPartialListKeepsItPartial() {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, () -> ACCOUNT);
        List<SongsModel> loaded = songs(0, 5, false);
        assertTrue(cache.savePartialLikedSongs(ACCOUNT, loaded));
        String removed = String.valueOf(loaded.get(2).getId());

        assertTrue(cache.editLikedSongs(ACCOUNT, without(song -> String.valueOf(song.getId()).equals(removed))));
        List<SongsModel> expected = new ArrayList<>(loaded);
        expected.remove(2);
        assertEquals(expected, cache.likedSongs(ACCOUNT));
        // Still partial: a later page of the same loading may replace it.
        assertTrue("the list is still marked partial", cache.savePartialLikedSongs(ACCOUNT, songs(0, 4, false)));
    }

    @Test
    public void removalFromACompleteListKeepsItComplete() {
        File dir = folder.getRoot();
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, () -> ACCOUNT);
        List<SongsModel> full = songs(0, 5, false);
        assertTrue(cache.saveLikedSongs(ACCOUNT, full));
        assertTrue(cache.editLikedSongs(ACCOUNT, without(song -> String.valueOf(song.getId()).equals(String.valueOf(full.get(0).getId())))));
        assertEquals(full.subList(1, 5), cache.likedSongs(ACCOUNT));
        assertFalse("a first page never replaces the complete list", cache.savePartialLikedSongs(ACCOUNT, songs(0, 2, false)));

        // Playlists follow the same rule, by track id.
        assertTrue(cache.savePartialPlaylistSongs(ACCOUNT, "pl1", songs(100, 4, false)));
        List<SongsModel> rows = cache.playlistSongs(ACCOUNT, "pl1");
        assertTrue(cache.editPlaylistTracks(ACCOUNT, "pl1", without(song -> song.getSpotifyTrackId().equals(rows.get(1).getSpotifyTrackId()))));
        assertEquals(3, cache.playlistSongs(ACCOUNT, "pl1").size());
        assertTrue(cache.savePartialPlaylistSongs(ACCOUNT, "pl1", songs(100, 3, false)));
        // A list that is not stored, or holds none of the ids, is left as it is.
        assertTrue(cache.editPlaylistTracks(ACCOUNT, "missing", without(song -> song.getSpotifyTrackId().equals("x"))));
        assertTrue(cache.editLikedSongs(ACCOUNT, without(song -> String.valueOf(song.getId()).equals("not-there"))));
        assertEquals(4, cache.likedSongs(ACCOUNT).size());
    }

    @Test
    public void removalNoLongerRecordedRemovesNothing() {
        File dir = folder.getRoot();
        AtomicReference<String> signedIn = new AtomicReference<>(ACCOUNT);
        FeedSnapshotCache cache = new FeedSnapshotCache(dir, signedIn::get);
        assertTrue(cache.saveLikedSongs(ACCOUNT, songs(0, 3, false)));
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        // The login is signed in again when the catalog is next opened: the removal is not
        // allowed then, and the record is dropped.
        assertEquals(songs(0, 3, false), new FeedSnapshotCache(dir, signedIn::get).likedSongs(ACCOUNT));
        signedIn.set("");
        assertTrue(cache.removeLogin(ACCOUNT));
        assertTrue("a late removal leaves the login alone", accountDir(dir, ACCOUNT).isDirectory());
    }

    @Test
    public void olderBuildFileOfALoginWithAPendingRemovalIsNotImported() {
        File dir = folder.getRoot();
        new FeedSnapshotCacheV3(dir).saveLikedSongs(ACCOUNT, songs(0, 4, false));
        assertTrue(FeedSnapshotCache.markRemoval(dir, ACCOUNT));
        // The removal cannot run while the signed-in account cannot be told.
        new FeedSnapshotCache(dir, () -> { throw new IllegalStateException("not ready"); });
        assertFalse("nothing was imported", accountDir(dir, ACCOUNT).exists());
        assertTrue(new File(dir, "feeds.json").isFile());

        FeedSnapshotCache later = new FeedSnapshotCache(dir, () -> OTHER);
        assertFalse("the removal finished", new File(dir, "feeds.json").exists());
        assertNull(later.likedSongs(ACCOUNT));
    }

    private static void used(File dir, String account, long time) {
        assertTrue(accountDir(dir, account).setLastModified(time));
        assertTrue(accountDir(dir, account).getParentFile().setLastModified(time));
    }

    private static int playlistParts(File parts) {
        List<String> found = new ArrayList<>();
        String[] names = parts.list();
        if (names != null) {
            for (String name : names) if (name.startsWith("s-") && name.endsWith(".json")) found.add(name);
        }
        return found.size();
    }

    /** Replaces [file] with a non-empty folder, so it exists but cannot be read. */
    private static void block(File file) throws IOException {
        if (file.isFile()) assertTrue(file.delete());
        assertTrue(file.mkdirs());
        Files.write(new File(file, "blocker").toPath(), new byte[]{1});
    }

    private static HomeFeedModel home(String greeting) {
        return new HomeFeedModel(greeting, List.of(new HomeSection("Made for you",
                List.of(new HomeItem.Playlist("Mix", "https://img/1", "Daily", "pl1")))));
    }

    private static AlbumsModel album(int id, String name) {
        return new AlbumsModel(id, "Artist", "https://img/" + id, name, "", "playlist", "", 10, false, "");
    }

    private static UnaryOperator<List<SongsModel>> without(Predicate<SongsModel> removed) {
        return songs -> songs.stream().filter(removed.negate()).toList();
    }
}
