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

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Checks when {@link HiddenPages} compresses memory and releases code pages, with sizes set by the test. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = android.app.Application.class)
public class HiddenPagesTest {
    /** A process whose sizes the test sets. A pass leaves 20 MB resident, a release 25 MB. */
    static final class FakeMemory implements HiddenPages.Memory {
        volatile long own = 80 * 1024;
        volatile long code = 60 * 1024;
        volatile boolean shown;
        volatile long now = 1_000L;
        volatile boolean allowed;
        volatile int passes;
        volatile int releases;
        Runnable duringPass = () -> {};

        @Override
        public long ownKib() {
            return own;
        }

        @Override
        public long codeKib() {
            return code;
        }

        @Override
        public long compress() {
            passes++;
            duringPass.run();
            if (!allowed) return 0;
            long moved = own - 20 * 1024;
            own = 20 * 1024;
            return moved;
        }

        @Override
        public void allowCompress(boolean allow) {
            allowed = allow;
        }

        @Override
        public void releaseCode() {
            releases++;
            code = 25 * 1024;
        }

        @Override
        public boolean appShown() {
            return shown;
        }

        @Override
        public long now() {
            return now;
        }
    }

    private final FakeMemory memory = new FakeMemory();
    private final HiddenPages pages = new HiddenPages(memory);

    @Test
    public void anotherPassWaitsUntilEnoughHasGathered() {
        pages.compressAgain();
        assertEquals("Nothing before the first pass", 0, memory.passes);
        pages.compress();
        assertEquals(1, memory.passes);

        compressAgainAt(20 * 1024 + HiddenPages.WORTH_KIB - 1);
        assertEquals(1, memory.passes);
        compressAgainAt(20 * 1024 + HiddenPages.WORTH_KIB);
        assertEquals(2, memory.passes);
        assertEquals(20 * 1024, memory.own);
    }

    @Test
    public void aPassLeavesTheMemoryAloneForAWhile() {
        pages.compress();
        memory.own = 60 * 1024;
        memory.now += HiddenPages.COMPRESS_EVERY_MS - 1;
        pages.compressAgain();
        assertEquals(1, memory.passes);
        memory.now += 1;
        pages.compressAgain();
        assertEquals(2, memory.passes);
    }

    @Test
    public void memoryInUseIsNotCompressedAgainAndAgain() {
        pages.compress();
        // The player's own memory comes back after each pass.
        compressAgainAt(40 * 1024);
        assertEquals(2, memory.passes);
        for (int i = 0; i < 3; i++) compressAgainAt(40 * 1024);
        assertEquals(2, memory.passes);

        // A change of song leaves more behind, which goes again.
        compressAgainAt(40 * 1024 + HiddenPages.WORTH_KIB);
        assertEquals(3, memory.passes);
        compressAgainAt(40 * 1024);
        assertEquals(3, memory.passes);
    }

    /** Looks at the memory again after the usual time, with the given size. */
    private void compressAgainAt(long ownKib) {
        memory.own = ownKib;
        memory.now += HiddenPages.COMPRESS_EVERY_MS;
        pages.compressAgain();
    }

    @Test
    public void aReturnEndsThePassAndTheHiddenPeriod() {
        memory.duringPass = pages::returned;
        pages.compress();
        assertFalse(memory.allowed);
        assertEquals("The memory stays as it is", 80 * 1024, memory.own);

        memory.own += HiddenPages.WORTH_KIB;
        memory.now += HiddenPages.COMPRESS_EVERY_MS;
        memory.code += HiddenPages.WORTH_KIB;
        pages.compressAgain();
        assertEquals(1, memory.passes);
        assertFalse(pages.codeIsBack());
    }

    @Test
    public void noPassStartsOnceTheAppIsShown() {
        memory.shown = true;
        pages.compress();
        assertEquals(0, memory.passes);
        assertFalse(memory.allowed);
    }

    @Test
    public void theClassesAreOnlyReleasedWhileTheAppStaysHidden() {
        assertEquals("A short trip keeps them", NativeMemory.ALL_FILES, pages.releasableFiles());
        pages.compress();
        assertEquals(NativeMemory.ALL_FILES_AND_CLASSES, pages.releasableFiles());
        pages.returned();
        assertEquals("Shown again", NativeMemory.ALL_FILES, pages.releasableFiles());
    }

    @Test
    public void codePagesThatGatheredGoAgainAfterAWhile() {
        memory.code = 60 * 1024;
        assertFalse("Nothing before the first pass", pages.codeIsBack());
        memory.code = 10 * 1024;
        pages.compress();

        memory.code = 40 * 1024;
        assertFalse("What the player uses is no reason", lookAfter(HiddenPages.LOOK_EVERY_MS));
        assertFalse(lookAfter(HiddenPages.LOOK_EVERY_MS));
        assertTrue("Half a minute after the release", lookAfter(HiddenPages.LOOK_EVERY_MS));
        assertFalse("The next look waits again", pages.codeIsBack());

        pages.releaseCode();
        memory.code += HiddenPages.WORTH_KIB - 1;
        assertFalse("Too little to be worth a release", lookAfter(HiddenPages.RELEASE_EVERY_MS));
    }

    @Test
    public void whatPreparingASongUsedGoesAtTheNextLook() {
        memory.code = 10 * 1024;
        pages.compress();
        memory.code = 30 * 1024;
        assertFalse(lookAfter(HiddenPages.LOOK_EVERY_MS));

        memory.code += 2 * HiddenPages.WORTH_KIB;
        assertFalse(lookAfter(HiddenPages.LOOK_EVERY_MS - 1));
        assertTrue(lookAfter(1));

        // Also when the next song is prepared straight after a release.
        pages.releaseCode();
        memory.code = 40 * 1024;
        assertFalse(lookAfter(HiddenPages.LOOK_EVERY_MS));
        assertTrue("The usual release", lookAfter(HiddenPages.RELEASE_EVERY_MS));
        pages.releaseCode();
        memory.code = 70 * 1024;
        assertTrue(lookAfter(HiddenPages.LOOK_EVERY_MS));
    }

    @Test
    public void aPlayerThatNeedsMoreIsNotTrimmedAtEveryLook() {
        memory.code = 10 * 1024;
        pages.compress();
        memory.code = 30 * 1024;
        assertFalse(lookAfter(HiddenPages.LOOK_EVERY_MS));

        memory.code = 90 * 1024;
        assertTrue("Not known yet", lookAfter(HiddenPages.LOOK_EVERY_MS));
        for (int i = 0; i < 3; i++) {
            pages.releaseCode();
            memory.code = 90 * 1024;
            assertFalse(lookAfter(HiddenPages.LOOK_EVERY_MS));
            assertFalse(lookAfter(HiddenPages.LOOK_EVERY_MS));
            assertTrue("The usual release", lookAfter(HiddenPages.LOOK_EVERY_MS));
        }
    }

    private boolean lookAfter(long ms) {
        memory.now += ms;
        return pages.codeIsBack();
    }
}
