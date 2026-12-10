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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Unit tests for the MP4 lyrics step: which layouts are skipped with a reason, and that a lyrics
 * write on a standard MP4 reads back. The files are built in memory with the box layout only.
 */
public class AudioLyricsTagsTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static byte[] box(String type, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int size = 8 + payload.length;
        out.write(size >>> 24);
        out.write(size >>> 16);
        out.write(size >>> 8);
        out.write(size);
        byte[] name = type.getBytes(StandardCharsets.ISO_8859_1);
        out.write(name, 0, 4);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part, 0, part.length);
        }
        return out.toByteArray();
    }

    private static byte[] ftyp() {
        return box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A mp42isom".getBytes(StandardCharsets.ISO_8859_1));
    }

    /** A standard MP4: file type, movie header and media data, with no movie fragments. */
    private static byte[] standard() {
        return concat(ftyp(), box("moov", box("mvhd", new byte[100])), box("mdat", new byte[16]));
    }

    /** A fragmented MP4: a movie header followed by a movie fragment. */
    private static byte[] fragmented() {
        return concat(ftyp(), box("moov", box("mvhd", new byte[100])), box("moof", box("mfhd", new byte[8])), box("mdat", new byte[16]));
    }

    private File write(String name, byte[] bytes) throws IOException {
        File file = new File(folder.getRoot(), name);
        Files.write(file.toPath(), bytes);
        return file;
    }

    @Test
    public void standardMp4HasNoSkipReason() throws IOException {
        assertNull(AudioLyricsTags.skipReason(write("standard.m4a", standard()), ".m4a"));
    }

    @Test
    public void fragmentedMp4IsSkippedWithReason() throws IOException {
        assertEquals("fragmented MP4", AudioLyricsTags.skipReason(write("fragmented.m4a", fragmented()), ".m4a"));
    }

    @Test
    public void unreadableLayoutIsSkippedWithParserMessage() throws IOException {
        String reason = AudioLyricsTags.skipReason(write("raw.m4a", "not an mp4 file, just raw bytes".getBytes(StandardCharsets.ISO_8859_1)), ".m4a");
        assertTrue(reason, reason != null && reason.startsWith("MP4 layout not readable ("));
    }

    @Test
    public void otherFormatsAreNotCheckedHere() throws IOException {
        assertNull(AudioLyricsTags.skipReason(write("track.flac", "fLaC".getBytes(StandardCharsets.ISO_8859_1)), ".flac"));
    }

    @Test
    public void fragmentedWriteIsRefusedByTheWriter() throws IOException {
        File input = write("fragmented-write.m4a", fragmented());
        File output = new File(folder.getRoot(), "fragmented-out.m4a");
        try {
            AudioLyricsTags.write(input, output, ".m4a", "[00:01.00]line\n", null);
            fail("a fragmented MP4 must not be rewritten");
        } catch (IOException expected) {
            assertEquals("Fragmented MP4 is not supported", expected.getMessage());
        }
    }

    @Test
    public void lyricsRoundTripOnStandardMp4() throws IOException {
        File input = write("round-trip.m4a", standard());
        File output = new File(folder.getRoot(), "round-trip-out.m4a");
        String lyrics = "[00:01.00]Probe line\n";
        AudioLyricsTags.write(input, output, ".m4a", lyrics, null);
        String[] read = AudioLyricsTags.read(output, ".m4a");
        assertEquals(lyrics, read[0]);
        assertNull(read[1]);
    }
}
