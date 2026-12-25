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

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decision rules for the saved-music tag repair and for duplicate recovery. The methods take
 * plain values and use no Android API, so they can be tested on the JVM. The file operations
 * that act on these decisions live in {@link MusicFolder} and {@link DownloadMetadata}.
 */
final class RepairRules {

    /** What the repair pass does with one saved file. */
    enum Action {
        /** The file is not on disk; nothing is done and nothing is recorded. */
        MISSING,
        /** The file was already attempted once; the attempt is not repeated. */
        ATTEMPTED,
        /** The file is a private copy outside the music folder; it is not moved by repair. */
        PRIVATE_COPY,
        /** The file is in the music folder but MediaStore has no row for it. */
        UNREGISTERED,
        /** The file already carries the stamp written after a tagged save. */
        TAGGED,
        /** The file is replaced in place with a tagged copy. */
        RETAG
    }

    /** What the duplicate pass does with a numbered copy such as "Name [id] (1).m4a". */
    enum Duplicate {
        /** The file name has no " (n)" suffix, so it is not a numbered copy. */
        NOT_NUMBERED,
        /** No valid file with the base name exists; the numbered file is the only copy and is kept. */
        ONLY_COPY,
        /** The base-name file exists but its bytes differ; both are kept for review. */
        DIFFERENT_BYTES,
        /** The base-name file has identical bytes; the index is pointed at it and the copy is removed. */
        IDENTICAL
    }

    private static final long MAX_DURATION_DRIFT_MS = 1500L;
    private static final String JOURNAL_SEPARATOR = "\t";
    private static final Pattern NUMBERED = Pattern.compile("^(.+) \\((\\d+)\\)(\\.[A-Za-z0-9]+)$");

    /** Outcome recorded when the tags were written and the file was replaced. */
    static final String TAGGED = "tagged";
    /** Outcome recorded when nothing was added and the file was left as it was. */
    static final String UNCHANGED = "unchanged";
    /**
     * Outcome recorded when FFmpeg did not finish within its time limit or the catalog did not
     * answer. The attempt may be repeated on a later start.
     */
    static final String TIMED_OUT = "timed out";
    /** Outcome recorded when the tag step failed for a reason other than the time limit. */
    static final String FAILED = "failed";
    /** The most times a file whose attempt timed out is tried, one attempt per cold start. */
    static final int MAX_TIMEOUT_TRIES = 3;

    private RepairRules() { }

    /**
     * Whether a file whose previous attempt timed out should be attempted again on this start.
     * Only the timed-out outcome is retried, and only while fewer than {@link #MAX_TIMEOUT_TRIES}
     * attempts have timed out, so a file that keeps timing out stops being retried.
     *
     * @param outcome the outcome recorded by the previous attempt, or null when there was none
     * @param timeouts how many earlier attempts timed out
     */
    static boolean retryAfterTimeout(String outcome, int timeouts) {
        return TIMED_OUT.equals(outcome) && timeouts >= 1 && timeouts < MAX_TIMEOUT_TRIES;
    }

    /**
     * Chooses the repair action for one saved file. An attempted file is never retried, so the
     * repair runs at most once per file.
     */
    static Action repairAction(boolean exists, boolean inFolder, boolean registered, boolean attempted, boolean stampMatches) {
        if (!exists) return Action.MISSING;
        if (attempted) return Action.ATTEMPTED;
        if (!inFolder) return Action.PRIVATE_COPY;
        if (!registered) return Action.UNREGISTERED;
        if (stampMatches) return Action.TAGGED;
        return Action.RETAG;
    }

    /**
     * Whether a replacement may be accepted: the file and its MediaStore row both report the
     * expected size, the bytes match the prepared copy, and the duration of the file is known
     * and within the allowed drift of the original.
     */
    static boolean replacementVerified(long expectedBytes, boolean bytesMatch, long rowBytes, long fileBytes,
                                       long originalDurationMs, long fileDurationMs) {
        if (expectedBytes <= 0 || !bytesMatch) return false;
        if (rowBytes != expectedBytes || fileBytes != expectedBytes) return false;
        return durationMatches(originalDurationMs, fileDurationMs);
    }

    /** Whether two durations are both known and differ by at most the allowed drift. */
    static boolean durationMatches(long expectedMs, long actualMs) {
        if (expectedMs <= 0 || actualMs <= 0) return false;
        return Math.abs(expectedMs - actualMs) <= MAX_DURATION_DRIFT_MS;
    }

    /**
     * Whether a replacement keeps the same container, judged by the file extension. A file is
     * only replaced in place when the new content has the same extension, so the name never
     * describes a different format.
     */
    static boolean sameContainer(String name, String replacementName) {
        String first = extension(name);
        return first != null && first.equals(extension(replacementName));
    }

    /** The lower-case extension including the dot, or null when the name has none. */
    static String extension(String name) {
        if (name == null) return null;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return null;
        return name.substring(dot).toLowerCase(Locale.ROOT);
    }

    /**
     * For a numbered copy such as "Song [id] (1).m4a" returns the base name "Song [id].m4a".
     * Returns null for any other name.
     */
    static String originalName(String name) {
        if (name == null) return null;
        Matcher matcher = NUMBERED.matcher(name);
        return matcher.matches() ? matcher.group(1) + matcher.group(3) : null;
    }

    /**
     * Chooses the duplicate action. A numbered copy is removed only when the base-name file is
     * present, valid and byte-identical, so that the removed file is never the only copy.
     */
    static Duplicate duplicateAction(String name, boolean originalValid, boolean identical) {
        if (originalName(name) == null) return Duplicate.NOT_NUMBERED;
        if (!originalValid) return Duplicate.ONLY_COPY;
        return identical ? Duplicate.IDENTICAL : Duplicate.DIFFERENT_BYTES;
    }

    /**
     * Encodes the journal entry written before an in-place replacement. The entry holds the
     * backup path, the expected digest and size of the new content, and the digest and size of
     * the original, so that an interrupted replacement can be completed or rolled back on the
     * next start.
     */
    static String journal(String backupPath, String expectedDigest, long expectedBytes, String originalDigest, long originalBytes, boolean tagged) {
        requireClean(backupPath);
        requireClean(expectedDigest);
        requireClean(originalDigest);
        return String.join(JOURNAL_SEPARATOR, backupPath, expectedDigest, Long.toString(expectedBytes),
                originalDigest, Long.toString(originalBytes), tagged ? "1" : "0");
    }

    /**
     * Decodes a journal entry into six fields: backup path, expected digest, expected size,
     * original digest, original size and the tagged flag. Entries written before the flag existed
     * have five fields and are read as untagged, so they never complete a stamp. Returns null when
     * the entry is malformed.
     */
    static String[] parseJournal(String value) {
        if (value == null) return null;
        String[] parts = value.split(JOURNAL_SEPARATOR, -1);
        if (parts.length == 5) {
            parts = new String[]{parts[0], parts[1], parts[2], parts[3], parts[4], "0"};
        }
        if (parts.length != 6 || parts[0].isEmpty() || parts[1].isEmpty() || parts[3].isEmpty()) return null;
        if (!"0".equals(parts[5]) && !"1".equals(parts[5])) return null;
        try {
            Long.parseLong(parts[2]);
            Long.parseLong(parts[4]);
        } catch (NumberFormatException error) {
            return null;
        }
        return parts;
    }

    private static void requireClean(String value) {
        if (value == null || value.contains(JOURNAL_SEPARATOR) || value.contains("\n")) {
            throw new IllegalArgumentException("journal field must not contain a tab or newline");
        }
    }
}
