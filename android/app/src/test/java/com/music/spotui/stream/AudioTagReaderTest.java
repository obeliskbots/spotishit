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

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Tests embedded tag and container property parsing across FLAC, ID3v2 MP3, M4A, and Ogg Opus in
 * [AudioTagReader].
 */
public final class AudioTagReaderTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void readsFlacVorbisCommentsAndStreamInfo() throws Exception {
        File flac = temp.newFile("sample.flac");
        ByteArrayOutputStream comments = new ByteArrayOutputStream();
        String vendor = "spotishit-test";
        writeLe32(comments, vendor.length());
        comments.write(vendor.getBytes(StandardCharsets.UTF_8));
        String[] entries = {
                "TITLE=Glass Onion",
                "ARTIST=The Beatles",
                "ALBUM=The Beatles",
                "ISRC=GBAYE0900321",
                "SPOTIFY_TRACK_ID=1jPpsFA2tK4G04qA6h7H6j",
                "LYRICS=[00:01.00] I told you"
        };
        writeLe32(comments, entries.length);
        for (String entry : entries) {
            byte[] b = entry.getBytes(StandardCharsets.UTF_8);
            writeLe32(comments, b.length);
            comments.write(b);
        }

        // STREAMINFO: 34 bytes. Sample rate=44100, channels=2 (encoded 1), bps=16 (encoded 15), samples=441000 (10 s)
        byte[] streamInfo = new byte[34];
        int sr = 44100;
        int bpsMinus1 = 15;
        long totalSamples = 441000L;
        streamInfo[10] = (byte) ((sr >> 12) & 0xFF);
        streamInfo[11] = (byte) ((sr >> 4) & 0xFF);
        streamInfo[12] = (byte) (((sr & 0x0F) << 4) | (1 << 1) | ((bpsMinus1 >> 4) & 1));
        streamInfo[13] = (byte) (((bpsMinus1 & 0x0F) << 4) | ((totalSamples >> 32) & 0x0F));
        streamInfo[14] = (byte) ((totalSamples >> 24) & 0xFF);
        streamInfo[15] = (byte) ((totalSamples >> 16) & 0xFF);
        streamInfo[16] = (byte) ((totalSamples >> 8) & 0xFF);
        streamInfo[17] = (byte) (totalSamples & 0xFF);

        try (FileOutputStream out = new FileOutputStream(flac)) {
            out.write("fLaC".getBytes(StandardCharsets.US_ASCII));
            // Block 0: STREAMINFO (not last)
            out.write(0x00);
            writeBe24(out, streamInfo.length);
            out.write(streamInfo);
            // Block 1: VORBIS_COMMENT (type 4, not last)
            byte[] vc = comments.toByteArray();
            out.write(0x04);
            writeBe24(out, vc.length);
            out.write(vc);
            // Block 2: PICTURE (type 6, last)
            out.write(0x80 | 0x06);
            writeBe24(out, 4);
            out.write(new byte[4]);
            out.write(new byte[1024]);
        }

        AudioTagReader.TagInfo info = AudioTagReader.read(flac);
        assertTrue(info.lossless);
        assertEquals("Glass Onion", info.title);
        assertEquals("The Beatles", info.artist);
        assertEquals("The Beatles", info.album);
        assertEquals("GBAYE0900321", info.isrc);
        assertEquals("1jPpsFA2tK4G04qA6h7H6j", info.spotifyTrackId);
        assertEquals(10_000L, info.durationMs);
        assertEquals(44100, info.sampleRateHz);
        assertEquals(16, info.bitDepth);
        assertTrue(info.hasArtwork);
        assertTrue(info.hasLyrics);
    }

    @Test
    public void readsMp3Id3v23AndMpegBitrate() throws Exception {
        File mp3 = temp.newFile("sample.mp3");
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        writeId3TextFrame(frames, "TIT2", "Dreams");
        writeId3TextFrame(frames, "TPE1", "Fleetwood Mac");
        writeId3TextFrame(frames, "TALB", "Rumours");
        writeId3TextFrame(frames, "TSRC", "us-re1-01-00234");
        writeId3TextFrame(frames, "TLEN", "257000");

        // TXXX SPOTIFY_TRACK_ID
        ByteArrayOutputStream txxx = new ByteArrayOutputStream();
        txxx.write(0x03); // UTF-8
        txxx.write("SPOTIFY_TRACK_ID".getBytes(StandardCharsets.UTF_8));
        txxx.write(0x00);
        txxx.write("0ofHAoxe9vBkTCp2UQIavz".getBytes(StandardCharsets.UTF_8));
        writeId3RawFrame(frames, "TXXX", txxx.toByteArray());

        byte[] frameBytes = frames.toByteArray();
        try (FileOutputStream out = new FileOutputStream(mp3)) {
            out.write("ID3".getBytes(StandardCharsets.US_ASCII));
            out.write(0x03); // ID3v2.3
            out.write(0x00);
            out.write(0x00);
            writeSyncSafe(out, frameBytes.length);
            out.write(frameBytes);
            // Valid MPEG1 Layer3 320kbps 44.1kHz frame header: FF FB E0 00
            out.write(new byte[] { (byte) 0xFF, (byte) 0xFB, (byte) 0xE0, 0x00 });
            out.write(new byte[1040]);
        }

        AudioTagReader.TagInfo info = AudioTagReader.read(mp3);
        assertFalse(info.lossless);
        assertEquals("Dreams", info.title);
        assertEquals("Fleetwood Mac", info.artist);
        assertEquals("Rumours", info.album);
        assertEquals("USRE10100234", info.isrc);
        assertEquals("0ofHAoxe9vBkTCp2UQIavz", info.spotifyTrackId);
        assertEquals(257_000L, info.durationMs);
        assertEquals(320_000, info.bitrateBps);
        assertEquals(44100, info.sampleRateHz);
    }

    @Test
    public void readsMp4IlstAtoms() throws Exception {
        File m4a = temp.newFile("sample.m4a");
        byte[] ftyp = atom("ftyp", "M4A ".getBytes(StandardCharsets.US_ASCII));

        ByteArrayOutputStream mvhdBody = new ByteArrayOutputStream();
        DataOutputStream mvhdDos = new DataOutputStream(mvhdBody);
        mvhdDos.writeInt(0); // version 0
        mvhdDos.writeInt(0);
        mvhdDos.writeInt(0);
        mvhdDos.writeInt(1000); // timescale = 1000 Hz
        mvhdDos.writeInt(195_000); // 195s
        byte[] mvhd = atom("mvhd", mvhdBody.toByteArray());

        ByteArrayOutputStream ilstItems = new ByteArrayOutputStream();
        ilstItems.write(mp4TextAtom("\u00a9nam", "Time"));
        ilstItems.write(mp4TextAtom("\u00a9ART", "Pink Floyd"));
        ilstItems.write(mp4TextAtom("\u00a9alb", "The Dark Side of the Moon"));
        ilstItems.write(mp4FreeformAtom("ISRC", "GBAYE0301432"));
        ilstItems.write(mp4FreeformAtom("SPOTIFY_TRACK_ID", "6xGruZOHLs39ZbVccQTuPZ"));

        byte[] ilst = atom("ilst", ilstItems.toByteArray());
        ByteArrayOutputStream metaBody = new ByteArrayOutputStream();
        metaBody.write(new byte[4]); // version/flags
        metaBody.write(ilst);
        byte[] meta = atom("meta", metaBody.toByteArray());
        byte[] udta = atom("udta", meta);

        ByteArrayOutputStream moovBody = new ByteArrayOutputStream();
        moovBody.write(mvhd);
        moovBody.write(udta);
        byte[] moov = atom("moov", moovBody.toByteArray());

        try (FileOutputStream out = new FileOutputStream(m4a)) {
            out.write(ftyp);
            out.write(moov);
        }

        AudioTagReader.TagInfo info = AudioTagReader.read(m4a);
        assertFalse(info.lossless);
        assertEquals("Time", info.title);
        assertEquals("Pink Floyd", info.artist);
        assertEquals("The Dark Side of the Moon", info.album);
        assertEquals("GBAYE0301432", info.isrc);
        assertEquals("6xGruZOHLs39ZbVccQTuPZ", info.spotifyTrackId);
        assertEquals(195_000L, info.durationMs);
    }

    @Test
    public void readsOggOpusTags() throws Exception {
        File opus = temp.newFile("sample.opus");
        ByteArrayOutputStream page0Payload = new ByteArrayOutputStream();
        page0Payload.write("OpusHead".getBytes(StandardCharsets.US_ASCII));
        page0Payload.write(1);
        page0Payload.write(2);
        page0Payload.write(new byte[] { 0x38, 0x01 }); // pre-skip 312
        writeLe32(page0Payload, 48000);
        page0Payload.write(new byte[3]);

        ByteArrayOutputStream page1Payload = new ByteArrayOutputStream();
        page1Payload.write("OpusTags".getBytes(StandardCharsets.US_ASCII));
        String vendor = "opus-test";
        writeLe32(page1Payload, vendor.length());
        page1Payload.write(vendor.getBytes(StandardCharsets.UTF_8));
        String[] comments = {
                "TITLE=Teardrop",
                "ARTIST=Massive Attack",
                "ISRC=GBDUW9800041",
                "SPOTIFY_TRACK_ID=67Hna13dNDkZvBpTXRIaOJ"
        };
        writeLe32(page1Payload, comments.length);
        for (String c : comments) {
            byte[] b = c.getBytes(StandardCharsets.UTF_8);
            writeLe32(page1Payload, b.length);
            page1Payload.write(b);
        }

        try (FileOutputStream out = new FileOutputStream(opus)) {
            writeOggPage(out, 0x02, 0L, page0Payload.toByteArray());
            writeOggPage(out, 0x00, 0L, page1Payload.toByteArray());
            // Last page with 48kHz * 120s granule position
            writeOggPage(out, 0x04, 48000L * 120L + 312L, new byte[] { 0x01, 0x02, 0x03 });
        }

        AudioTagReader.TagInfo info = AudioTagReader.read(opus);
        assertFalse(info.lossless);
        assertEquals("Teardrop", info.title);
        assertEquals("Massive Attack", info.artist);
        assertEquals("GBDUW9800041", info.isrc);
        assertEquals("67Hna13dNDkZvBpTXRIaOJ", info.spotifyTrackId);
        assertEquals(120_000L, info.durationMs);
        assertEquals(48000, info.sampleRateHz);
    }

    private static void writeLe32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void writeBe24(FileOutputStream out, int v) throws Exception {
        out.write((v >> 16) & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeSyncSafe(FileOutputStream out, int v) throws Exception {
        out.write((v >> 21) & 0x7F);
        out.write((v >> 14) & 0x7F);
        out.write((v >> 7) & 0x7F);
        out.write(v & 0x7F);
    }

    private static void writeId3TextFrame(ByteArrayOutputStream out, String id, String text) throws Exception {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(0x03); // UTF-8
        payload.write(text.getBytes(StandardCharsets.UTF_8));
        writeId3RawFrame(out, id, payload.toByteArray());
    }

    private static void writeId3RawFrame(ByteArrayOutputStream out, String id, byte[] payload) throws Exception {
        out.write(id.getBytes(StandardCharsets.US_ASCII));
        out.write((payload.length >> 24) & 0xFF);
        out.write((payload.length >> 16) & 0xFF);
        out.write((payload.length >> 8) & 0xFF);
        out.write(payload.length & 0xFF);
        out.write(0);
        out.write(0);
        out.write(payload);
    }

    private static byte[] atom(String type, byte[] body) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int len = 8 + body.length;
        out.write((len >> 24) & 0xFF);
        out.write((len >> 16) & 0xFF);
        out.write((len >> 8) & 0xFF);
        out.write(len & 0xFF);
        out.write(type.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        return out.toByteArray();
    }

    private static byte[] mp4TextAtom(String key, String value) throws Exception {
        byte[] textBytes = value.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream dataBody = new ByteArrayOutputStream();
        dataBody.write(new byte[] { 0, 0, 0, 1, 0, 0, 0, 0 });
        dataBody.write(textBytes);
        return atom(key, atom("data", dataBody.toByteArray()));
    }

    private static byte[] mp4FreeformAtom(String name, String value) throws Exception {
        ByteArrayOutputStream meanBody = new ByteArrayOutputStream();
        meanBody.write(new byte[4]);
        meanBody.write("com.apple.iTunes".getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream nameBody = new ByteArrayOutputStream();
        nameBody.write(new byte[4]);
        nameBody.write(name.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream dataBody = new ByteArrayOutputStream();
        dataBody.write(new byte[] { 0, 0, 0, 1, 0, 0, 0, 0 });
        dataBody.write(value.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream container = new ByteArrayOutputStream();
        container.write(atom("mean", meanBody.toByteArray()));
        container.write(atom("name", nameBody.toByteArray()));
        container.write(atom("data", dataBody.toByteArray()));
        return atom("----", container.toByteArray());
    }

    private static void writeOggPage(FileOutputStream out, int headerType, long granule, byte[] payload) throws Exception {
        out.write("OggS".getBytes(StandardCharsets.US_ASCII));
        out.write(0);
        out.write(headerType);
        for (int i = 0; i < 8; i++) out.write((int) ((granule >> (i * 8)) & 0xFF));
        for (int i = 0; i < 12; i++) out.write(0); // serial + seq + crc
        int segs = (payload.length / 255) + 1;
        out.write(segs);
        int rem = payload.length;
        for (int i = 0; i < segs - 1; i++) {
            out.write(255);
            rem -= 255;
        }
        out.write(rem);
        out.write(payload);
    }
}
