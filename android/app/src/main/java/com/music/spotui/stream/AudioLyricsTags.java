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

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * Reads and writes the lyrics inside an audio file. Each container keeps them in its own way, see
 * {@link Mp4LyricsTags}, {@link FlacLyricsTags} and {@link Id3LyricsTags}. Lyrics come in two
 * forms: a plain or LRC text, and a TTML document with the time of each word.
 */
public final class AudioLyricsTags {
    private AudioLyricsTags() {}

    private enum Container {
        MP4,
        FLAC,
        MP3
    }

    /** The container that files with the ending [extension] have; null for any other ending. */
    private static Container container(String extension) {
        String ending = extension == null ? "" : extension.toLowerCase(Locale.ROOT);
        return switch (ending) {
            case ".m4a", ".mp4" -> Container.MP4;
            case ".flac" -> Container.FLAC;
            case ".mp3" -> Container.MP3;
            default -> null;
        };
    }

    /** Whether lyrics can be kept in files with the ending [extension], such as ".m4a". */
    public static boolean supported(String extension) {
        return container(extension) != null;
    }

    /**
     * Returns a short reason when [input] should be left without lyrics tags, or null when the
     * lyrics step may run. The MP4 writer rewrites only the movie header, so a fragmented MP4 (one
     * with movie fragments) is skipped. An MP4 whose top-level layout cannot be read is skipped as
     * well, and the parser's message is returned as the reason. Other formats return null here and
     * are checked by their writers.
     */
    public static String skipReason(File input, String extension) {
        return container(extension) == Container.MP4 ? Mp4LyricsTags.skipReason(input) : null;
    }

    /**
     * Writes a copy of [input] to [output] that holds [lyrics] and [ttml] instead of the lyrics it
     * had. Either may be null or empty, which leaves that form out. Everything else in the file
     * stays as it is.
     */
    public static void write(File input, File output, String extension, String lyrics, String ttml)
            throws IOException {
        Container container = container(extension);
        if (container == null) {
            throw new IOException("Unsupported audio format " + extension);
        }
        switch (container) {
            case MP4 -> Mp4LyricsTags.write(input, output, lyrics, ttml);
            case FLAC -> FlacLyricsTags.write(input, output, lyrics, ttml);
            case MP3 -> Id3LyricsTags.write(input, output, lyrics, ttml);
        }
    }

    /** The lyrics of [input] and its TTML document, in this order; null for a form it lacks. */
    public static String[] read(File input, String extension) throws IOException {
        Container container = container(extension);
        if (container == null) {
            return new String[] {null, null};
        }
        return switch (container) {
            case MP4 -> Mp4LyricsTags.read(input);
            case FLAC -> FlacLyricsTags.read(input);
            case MP3 -> Id3LyricsTags.read(input);
        };
    }
}
