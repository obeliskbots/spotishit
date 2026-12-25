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

import android.os.Build;

/** The memory calls of {@code libspotmemory.so}. They may run on any thread and in any process of the app. */
public final class NativeMemory {
    /** Libraries, app code (APK, dex, compiled code) and other files. */
    public static final int ALL_FILES = 7;

    /**
     * The same and the file with the app's classes, about 16 MB. The app reads much of it back on
     * every return, so a short trip to another app leaves it alone. It is released from an app that
     * stays hidden, once a shown screen has settled, and from the process of an extension, which
     * uses little of it.
     */
    public static final int ALL_FILES_AND_CLASSES = ALL_FILES | 8;

    /** The libraries and other files of the system's WebView alone. */
    public static final int WEB_ENGINE = 16;

    private static boolean loaded;

    private NativeMemory() { }

    /**
     * Asks the native allocator to give the pages it holds without using them back to the system.
     * Returns 1 when it did, or 0 when this system's allocator does not offer it.
     */
    public static int purge() {
        load();
        return nativePurge(Build.VERSION.SDK_INT >= 34);
    }

    /**
     * Releases the resident pages of read-only file mappings that hold no changes, for the kinds
     * of files in {@code mask}. The files stay in the system's page cache, so a page that is needed
     * again comes back without reading storage. Returns the released size in KiB.
     */
    public static long dropClean(int mask) {
        load();
        return nativeDropClean(mask, false);
    }

    /** What {@link #dropClean} would release, in KiB, without releasing it. */
    static long cleanSize(int mask) {
        load();
        return nativeDropClean(mask, true);
    }

    /**
     * Replaces this process's private copy of the file behind {@code fd} with the pages of the
     * file, which every process that maps it shares and the system may drop and read again. Only
     * a copy with exactly the same bytes in read-only memory is replaced, so its readers notice
     * nothing. The caller makes sure that the copy is not freed meanwhile. Returns the size of
     * the replaced memory in bytes, or 0 when the process holds no such copy.
     */
    public static long shareFile(int fd) {
        load();
        return nativeShareFile(fd);
    }

    /**
     * Compresses the memory that this process wrote itself into the system's swap, as Android does
     * with the memory of cached apps. A page that is used again comes back by itself; until the
     * system needs the room, that takes a few microseconds. Returns by how much the resident size
     * went down, in KiB; 0 on systems without swap, on kernels before 5.4 and until
     * {@link #allowPageOut}.
     */
    static long pageOut() {
        load();
        return nativePageOut();
    }

    /** Whether {@link #pageOut} may work. With {@code false} a pass on another thread ends at once. */
    static void allowPageOut(boolean allowed) {
        load();
        nativeAllowPageOut(allowed);
    }

    private static synchronized void load() {
        if (loaded) return;
        System.loadLibrary("spotmemory");
        loaded = true;
    }

    private static native int nativePurge(boolean all);
    private static native long nativeDropClean(int mask, boolean dry);
    private static native long nativeShareFile(int fd);
    private static native void nativeAllowPageOut(boolean allowed);
    private static native long nativePageOut();
}
