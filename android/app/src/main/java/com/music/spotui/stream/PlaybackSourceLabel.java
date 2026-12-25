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

import androidx.annotation.OptIn;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import com.music.spotui.di.SongPlayer;
import java.util.Locale;

/**
 * Reads the format the active player decodes, for the quality badge in Now Playing
 * ({@link com.music.spotui.quality.QualityBadges}).
 */
@OptIn(markerClass = UnstableApi.class)
public final class PlaybackSourceLabel {
    private PlaybackSourceLabel() {
    }

    /** The decoded format: sample MIME type, bit depth, sample rate in Hz and bitrate in kbps (0 when unknown). */
    public static final class Facts {
        public final String sample;
        public final int bits;
        public final int rate;
        public final int kbps;

        Facts(String sample, int bits, int rate, int kbps) {
            this.sample = sample;
            this.bits = bits;
            this.rate = rate;
            this.kbps = kbps;
        }
    }

    /** The active player's format, or null while web playback is active or nothing is decoded. */
    public static Facts facts() {
        ExoPlayer player = SongPlayer.INSTANCE.webPlaybackActive() ? null : SongPlayer.INSTANCE.getExoPlayer();
        Format format = player == null ? null : player.getAudioFormat();
        String sample = format == null ? null : format.sampleMimeType;
        if (sample == null || sample.isEmpty()) {
            return null;
        }
        int rate = format.sampleRate;
        boolean alac = "audio/alac".equalsIgnoreCase(sample);
        byte[] info = ("audio/flac".equalsIgnoreCase(sample) || alac) && !format.initializationData.isEmpty()
                ? format.initializationData.get(0) : null;
        int bits;
        if (alac) {
            // The decoder input carries no PCM encoding for ALAC; its configuration names the depth.
            bits = format.pcmEncoding > 0 ? bits(format.pcmEncoding, null) : alacBits(info);
            if (rate <= 0) {
                rate = alacRate(info);
            }
        } else {
            bits = lossless(sample) ? bits(format.pcmEncoding, info) : 0;
            if (rate <= 0) {
                rate = infoRate(info);
            }
        }
        int kbps = (format.averageBitrate > 0 ? format.averageBitrate : format.bitrate) / 1000;
        return new Facts(sample.toLowerCase(Locale.ROOT), bits, Math.max(rate, 0), Math.max(kbps, 0));
    }

    static boolean lossless(String sample) {
        String s = sample == null ? "" : sample.toLowerCase(Locale.ROOT);
        return s.equals("audio/flac") || s.equals("audio/alac") || s.equals("audio/raw");
    }

    static int bits(int pcm, byte[] info) {
        switch (pcm) {
            case 3: return 8;
            case 2: case 268435456: return 16;
            case 21: case 1342177280: return 24;
            case 22: case 1610612736: case 4: return 32;
            default: break;
        }
        int start = streamInfoStart(info);
        if (start < 0) {
            return 0;
        }
        return (((info[start + 12] & 0x01) << 4) | ((info[start + 13] & 0xF0) >> 4)) + 1;
    }

    /**
     * The bit depth from an ALAC decoder configuration (the 24-byte ALACSpecificConfig: frame
     * length, compatible version, then the bit depth), or 0 when [info] is not one.
     */
    static int alacBits(byte[] info) {
        if (info == null || info.length < 24) {
            return 0;
        }
        int depth = info[5] & 0xFF;
        return depth == 16 || depth == 20 || depth == 24 || depth == 32 ? depth : 0;
    }

    /** The sample rate from an ALAC decoder configuration (its last four bytes), or 0. */
    static int alacRate(byte[] info) {
        if (info == null || info.length < 24) {
            return 0;
        }
        return ((info[20] & 0xFF) << 24) | ((info[21] & 0xFF) << 16) | ((info[22] & 0xFF) << 8) | (info[23] & 0xFF);
    }

    static int infoRate(byte[] info) {
        int start = streamInfoStart(info);
        if (start < 0) {
            return 0;
        }
        return ((info[start + 10] & 0xFF) << 12) | ((info[start + 11] & 0xFF) << 4) | ((info[start + 12] & 0xF0) >> 4);
    }

    private static int streamInfoStart(byte[] info) {
        if (info == null) {
            return -1;
        }
        int start = info.length >= 42 && info[0] == 'f' && info[1] == 'L' && info[2] == 'a' && info[3] == 'C' ? 8 : 0;
        return info.length >= start + 18 ? start : -1;
    }
}
