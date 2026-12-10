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

import java.lang.reflect.Field;
import java.util.List;
import java.util.Locale;

/** Framework component for playback source label. */
public final class PlaybackSourceLabel {
    private PlaybackSourceLabel() {
    }

    public static String quality(String existing) {
        String fallback = existing == null ? "" : existing.trim();
        try {
            Class<?> type = Class.forName("com.music.spotui.di.SongPlayer");
            Object owner = type.getField("INSTANCE").get(null);
            if (Boolean.TRUE.equals(type.getMethod("webPlaybackActive").invoke(owner))) {
                return fallback;
            }
            Field field = type.getDeclaredField("player");
            field.setAccessible(true);
            Object player = field.get(null);
            if (player == null) {
                return fallback;
            }
            Object format = player.getClass().getMethod("getAudioFormat").invoke(player);
            if (format == null) {
                return fallback;
            }
            String detail = describe(string(format, "sampleMimeType"), string(format, "containerMimeType"), string(format, "codecs"),
                    number(format, "averageBitrate"), number(format, "bitrate"), number(format, "sampleRate"),
                    number(format, "pcmEncoding"), streamInfo(format), fallback);
            return detail.isEmpty() ? fallback : detail;
        } catch (Throwable e) {
            return fallback;
        }
    }

    static String describe(String sample, String container, String codecs, int average, int bitrate, int rate, int pcm, byte[] info, String fallback) {
        String codec = codec(sample, codecs);
        if (codec.isEmpty()) {
            return "";
        }
        String box = container(container);
        StringBuilder out = new StringBuilder(codec);
        if (!box.isEmpty() && !box.equalsIgnoreCase(codec)) {
            out.append(" · ").append(box);
        }
        String quality;
        if (lossless(sample)) {
            if (!"audio/flac".equalsIgnoreCase(sample)) {
                info = null;
            }
            int bits = bits(pcm, info);
            String khz = khz(rate > 0 ? rate : infoRate(info));
            quality = bits > 0 && !khz.isEmpty() ? bits + "-bit/" + khz : bits > 0 ? bits + "-bit" : khz;
        } else {
            int kbps = (average > 0 ? average : bitrate) / 1000;
            if (kbps > 0) {
                quality = kbps + " kbps";
            } else if (fallback.toLowerCase(Locale.ROOT).contains("kbps")) {
                quality = fallback;
            } else {
                quality = khz(rate);
            }
        }
        if (!quality.isEmpty()) {
            out.append(" · ").append(quality);
        }
        return out.toString();
    }

    static String codec(String sample, String codecs) {
        String s = sample == null ? "" : sample.toLowerCase(Locale.ROOT);
        switch (s) {
            case "audio/flac": return "FLAC";
            case "audio/alac": return "ALAC";
            case "audio/raw": return "PCM";
            case "audio/opus": return "Opus";
            case "audio/vorbis": return "Vorbis";
            case "audio/mpeg": return "MP3";
            case "audio/ac3": return "Dolby Digital";
            case "audio/eac3": return "Dolby Digital Plus";
            case "audio/eac3-joc": return "Dolby Atmos";
            case "audio/ac4": return "Dolby AC-4";
            case "audio/mp4a-latm":
                String c = codecs == null ? "" : codecs.toLowerCase(Locale.ROOT);
                return c.contains("mp4a.40.5") || c.contains("mp4a.40.29") ? "HE-AAC" : "AAC";
            default:
                return s.startsWith("audio/") ? s.substring(6).toUpperCase(Locale.ROOT) : "";
        }
    }

    static String container(String container) {
        String s = container == null ? "" : container.toLowerCase(Locale.ROOT);
        switch (s) {
            case "audio/ogg": return "OGG";
            case "audio/webm": case "video/webm": return "WebM";
            case "audio/mp4": case "video/mp4": return "M4A";
            case "audio/flac": return "FLAC";
            case "audio/mpeg": return "MP3";
            case "audio/wav": case "audio/x-wav": return "WAV";
            case "audio/x-matroska": case "video/x-matroska": return "MKA";
            default: return "";
        }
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

    static String khz(int rate) {
        if (rate <= 0) {
            return "";
        }
        if (rate % 1000 == 0) {
            return (rate / 1000) + " kHz";
        }
        return String.format(Locale.ROOT, "%.1f kHz", rate / 1000f);
    }

    private static String string(Object format, String name) {
        try {
            Object v = format.getClass().getField(name).get(format);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable e) {
            return null;
        }
    }

    private static int number(Object format, String name) {
        try {
            return format.getClass().getField(name).getInt(format);
        } catch (Throwable e) {
            return -1;
        }
    }

    private static byte[] streamInfo(Object format) {
        try {
            Object data = format.getClass().getField("initializationData").get(format);
            if (data instanceof List && !((List<?>) data).isEmpty() && ((List<?>) data).get(0) instanceof byte[]) {
                return (byte[]) ((List<?>) data).get(0);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
