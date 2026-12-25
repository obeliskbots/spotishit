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
package com.music.spotui.lyrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.os.Looper;
import android.os.Message;

import com.music.spotui.plugins.SpotishitPlugins;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/**
 * Checks how {@link BackgroundMemory} counts a pause while the app is hidden, and how it plans
 * the code release after a track change. The player's play intent is replaced by a field of the
 * test, and the main looper is advanced by hand.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class BackgroundMemoryPauseTest {
    private volatile boolean wantsToPlay;
    private boolean wasRunning;

    @Before
    public void setUp() throws Exception {
        BackgroundMemory.playIntentForTest = () -> wantsToPlay;
        BackgroundMemory.cancel();
        // Other memory work counts as running, so no full reclaim starts during a test; the
        // pause reclaim is treated as done for this background period for the same reason.
        AtomicBoolean running = (AtomicBoolean) staticField("RUNNING").get(null);
        wasRunning = running.getAndSet(true);
        staticField("codeDropped").setBoolean(null, true);
    }

    @After
    public void tearDown() throws Exception {
        BackgroundMemory.cancel();
        ((AtomicBoolean) staticField("RUNNING").get(null)).set(wasRunning);
        staticField("application").set(null, null);
        BackgroundMemory.playIntentForTest = null;
    }

    @Test
    public void playPressedJustBeforeTheExtensionWindowEndsEndsThePause() {
        wantsToPlay = false;
        BackgroundMemory.track("pause-a");
        idleFor(SpotishitPlugins.PAUSED_IDLE_AFTER_MS - 100L);
        assertTrue(BackgroundMemory.hiddenPauseMs() > 0L);
        // Play is pressed; the next two-second sample has not run yet when the window ends.
        wantsToPlay = true;
        idleFor(200L);
        assertEquals(0L, BackgroundMemory.hiddenPauseMs());
    }

    @Test
    public void aShortReturnToTheForegroundEndsThePause() {
        wantsToPlay = false;
        BackgroundMemory.track("pause-b");
        idleFor(5_000L);
        assertTrue(BackgroundMemory.hiddenPauseMs() > 0L);
        // The app is shown and hidden again between two samples.
        BackgroundMemory.cancel();
        assertEquals(0L, BackgroundMemory.hiddenPauseMs());
        BackgroundMemory.schedule();
        assertEquals(0L, BackgroundMemory.hiddenPauseMs());
    }

    @Test
    public void samplesWithoutATrackIdStillEndAndStartThePause() {
        wantsToPlay = false;
        BackgroundMemory.track("pause-c");
        assertTrue(BackgroundMemory.hiddenPauseMs() > 0L);
        wantsToPlay = true;
        BackgroundMemory.track(null);
        assertEquals(0L, BackgroundMemory.hiddenPauseMs());
        wantsToPlay = false;
        BackgroundMemory.track("");
        idleFor(10L);
        assertTrue(BackgroundMemory.hiddenPauseMs() > 0L);
    }

    @Test
    public void aPauseANewTrackAndAReturnInvalidateThePendingTrackRelease() throws Exception {
        staticField("application").set(null, RuntimeEnvironment.getApplication());
        // No code release ran recently, so the spacing between releases does not stop one.
        staticField("lastCleanDropAt").setLong(null, android.os.SystemClock.elapsedRealtime() - 60_000L);
        Object tag = staticField("TRACK_RELEASE_TAG").get(null);
        wantsToPlay = true;
        BackgroundMemory.track("release-a");
        // A device profile that keeps code pages while playing plans no release at all.
        assumeTrue(pendingMessages(tag) == 1);
        int firstToken = staticField("trackReleaseToken").getInt(null);

        // The pause removes the release planned for the playing track.
        wantsToPlay = false;
        BackgroundMemory.track("release-a");
        assertEquals(0, pendingMessages(tag));

        // Playing a new track plans one release for that track.
        wantsToPlay = true;
        BackgroundMemory.track("release-b");
        assertEquals(1, pendingMessages(tag));

        // A retry left from the first track does nothing: it neither removes the new release nor
        // plans one of its own.
        Method run = BackgroundMemory.class.getDeclaredMethod("runTrackRelease", int.class, int.class);
        run.setAccessible(true);
        run.invoke(null, firstToken, 1);
        assertEquals(1, pendingMessages(tag));

        // The return to the foreground removes it.
        BackgroundMemory.cancel();
        assertEquals(0, pendingMessages(tag));
    }

    @Test
    public void aFinishedTrackWithPlayIntentDoesNotCountAsPlaying() {
        // A single finished track keeps its play intent but is silent.
        assertFalse(BackgroundMemory.playIntent(true, androidx.media3.common.Player.STATE_ENDED, false));
        assertFalse(BackgroundMemory.playIntent(true, androidx.media3.common.Player.STATE_IDLE, false));
        // Rebuffering while it should play is not a pause.
        assertTrue(BackgroundMemory.playIntent(true, androidx.media3.common.Player.STATE_BUFFERING, false));
        assertTrue(BackgroundMemory.playIntent(true, androidx.media3.common.Player.STATE_READY, false));
        // A start that has not reached the player yet still counts.
        assertTrue(BackgroundMemory.playIntent(true, androidx.media3.common.Player.STATE_IDLE, true));
        assertFalse(BackgroundMemory.playIntent(false, androidx.media3.common.Player.STATE_READY, true));
    }

    @Test
    public void aTouchDuringThePurgeHoldsTheCodeReleaseForTheNextQuietInterval() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        staticField("application").set(null, app);
        assumeTrue(!com.music.spotui.BuildConfig.IS_TV);
        ((AtomicBoolean) staticField("RUNNING").get(null)).set(false);
        staticField("idlePurged").setBoolean(null, false);
        AtomicBoolean quiet = new AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicInteger purges = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger releases = new java.util.concurrent.atomic.AtomicInteger();
        BackgroundMemory.idleNativeForTest = new BackgroundMemory.IdleNative() {
            @Override public int purge() {
                purges.incrementAndGet();
                // The listener touches the screen while the purge runs.
                quiet.set(false);
                return 0;
            }

            @Override public long dropClean(int files) {
                assertEquals("the file with the classes too", NativeMemory.ALL_FILES_AND_CLASSES, files);
                releases.incrementAndGet();
                return 0L;
            }
        };
        try {
            assertFalse(onWorker(() -> BackgroundMemory.releaseWhileShown(quiet::get)));
            assertEquals(1, purges.get());
            assertEquals(0, releases.get());

            // At the next quiet interval only the release runs; the purge is not repeated.
            quiet.set(true);
            assertTrue(onWorker(() -> BackgroundMemory.releaseWhileShown(quiet::get)));
            assertEquals(1, purges.get());
            assertEquals(1, releases.get());

            // A later screen starts again with the purge.
            assertFalse(onWorker(() -> BackgroundMemory.releaseWhileShown(quiet::get)));
            assertEquals(2, purges.get());
        } finally {
            BackgroundMemory.idleNativeForTest = null;
            ((AtomicBoolean) staticField("RUNNING").get(null)).set(true);
        }
    }

    @Test
    public void aSongWithoutATrackIdHasItsCodePagesReleasedAgain() throws Exception {
        staticField("application").set(null, RuntimeEnvironment.getApplication());
        assumeTrue(!com.music.spotui.BuildConfig.IS_TV);
        ((AtomicBoolean) staticField("RUNNING").get(null)).set(false);
        HiddenPagesTest.FakeMemory memory = new HiddenPagesTest.FakeMemory();
        HiddenPages before = HiddenPages.instance;
        HiddenPages.instance = new HiddenPages(memory);
        Field awaitingStart = com.music.spotui.di.SongPlayer.class.getDeclaredField("awaitingStart");
        awaitingStart.setAccessible(true);
        try {
            HiddenPages.instance.compress();
            wantsToPlay = true;
            memory.code += HiddenPages.WORTH_KIB;
            BackgroundMemory.track("");
            Thread.sleep(100L);
            assertEquals("The first look waits", 0, memory.releases);

            memory.now += HiddenPages.RELEASE_EVERY_MS;
            awaitingStart.setBoolean(null, true);
            BackgroundMemory.track("");
            Thread.sleep(100L);
            assertEquals("Nothing while a song starts", 0, memory.releases);

            awaitingStart.setBoolean(null, false);
            BackgroundMemory.track("");
            for (int i = 0; i < 200 && memory.releases == 0; i++) Thread.sleep(10L);
            assertEquals("Then at the next check", 1, memory.releases);
        } finally {
            awaitingStart.setBoolean(null, false);
            HiddenPages.instance = before;
        }
    }

    /** Runs [task] on a worker thread while the main looper answers its posts. */
    private static boolean onWorker(java.util.concurrent.Callable<Boolean> task) throws Exception {
        java.util.concurrent.FutureTask<Boolean> future = new java.util.concurrent.FutureTask<>(task);
        new Thread(future).start();
        long end = System.currentTimeMillis() + 5_000L;
        while (!future.isDone() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(5L);
        }
        return future.get(1, TimeUnit.SECONDS);
    }

    private static Field staticField(String name) throws NoSuchFieldException {
        Field field = BackgroundMemory.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void idleFor(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    /** Messages in the main queue that carry [tag]. */
    private static int pendingMessages(Object tag) {
        int count = 0;
        Message message = ReflectionHelpers.getField(Looper.getMainLooper().getQueue(), "mMessages");
        while (message != null) {
            if (message.obj == tag) count++;
            message = ReflectionHelpers.getField(message, "next");
        }
        return count;
    }
}
