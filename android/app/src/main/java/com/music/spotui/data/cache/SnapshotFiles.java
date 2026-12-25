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
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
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
import java.util.List;

/**
 * The file work of the offline catalog ({@link FeedSnapshotCache}): writing a file whole, setting a
 * damaged one aside, listing and removing. Nothing here knows what the files hold.
 */
final class SnapshotFiles {
    private static final String TAG = "FeedSnapshot";

    /** At most this many damaged files, and this many bytes of them, are kept per folder. */
    private static final int QUARANTINE_FILES = 4;
    private static final long QUARANTINE_BYTES = 8L * 1024 * 1024;

    interface Body {
        void write(Writer out) throws IOException;
    }

    /**
     * Writes [file] through a temporary file, synced before it replaces the previous copy. When a
     * step fails, the temporary file is removed and the error thrown.
     */
    static void replace(File file, Body body) throws IOException {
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
        } catch (IOException | SecurityException error) {
            delete(temp);
            throw error;
        }
    }

    static boolean rename(File from, File to) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException | SecurityException error) {
            log("offline catalog folder could not be renamed: " + error.getMessage());
            return false;
        }
    }

    /** Records that a part was opened now; the parts opened least recently are removed first. */
    static void touch(File file) {
        try {
            file.setLastModified(System.currentTimeMillis());
        } catch (SecurityException ignored) {
            // Only the order in which lists are removed depends on it.
        }
    }

    static Reader reader(File file) throws IOException {
        return new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8), 32 * 1024);
    }

    static String readAll(Reader reader) throws IOException {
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
    static void setAside(File file, Throwable error) {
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
    static void pruneQuarantine(File folder) {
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
    static List<File> jsonFiles(File folder) throws IOException {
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

    static void removeTemporaryParts(File folder) {
        File[] files = folder.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.getName().endsWith(".tmp")) delete(file);
        }
    }

    static void delete(File path) {
        try { path.delete(); } catch (SecurityException ignored) { }
    }

    static void deleteTree(File path) {
        File[] children = path.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        delete(path);
    }

    /** Deletes [folder] when it, and every folder below it, holds no file. */
    static void removeIfEmpty(File folder) {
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

    /** True when the first [length] characters of [value] are hexadecimal digits. */
    static boolean isHex(String value, int length) {
        if (value.length() < length) return false;
        for (int i = 0; i < length; i++) {
            if (Character.digit(value.charAt(i), 16) < 0) return false;
        }
        return true;
    }

    static String sha1(String value) {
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

    static void log(String message) {
        try {
            Log.i(TAG, message);
        } catch (RuntimeException notOnDevice) {
            // android.util.Log is not available in JVM unit tests.
        }
    }
}
