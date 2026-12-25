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
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

final class PlaybackArtworkStore {
    /** How many file names of addresses are remembered: more than the covers of a long scroll. */
    private static final int KEPT_NAMES = 384;
    static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern ALBUM_IMAGE = Pattern.compile("/image/ab67616d[0-9a-fA-F]{32}");
    final File directory;

    /**
     * The files of the folder, read from it once. Every cover on screen asks for its saved copy,
     * and most have none, so the answer is found here without reading the storage. Only this
     * class writes to the folder.
     */
    private volatile Set<String> files;

    /** Guards the first reading of {@link #files}; a cover being saved does not hold it. */
    private final Object reading = new Object();

    /** The file names of the addresses asked for last. */
    private final Map<String, String> names = new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) { return size() > KEPT_NAMES; }
    };

    PlaybackArtworkStore(File files) { directory = new File(files, "offline-artwork-v1"); }
    static String key(String url) {
        try {
            try {
                java.net.URI uri = java.net.URI.create(url);
                String host = uri.getHost();
                String path = uri.getPath();
                boolean spotifyCdn = "i.scdn.co".equalsIgnoreCase(host)
                        || "image-cdn-fa.spotifycdn.com".equalsIgnoreCase(host)
                        || "image-cdn-ak.spotifycdn.com".equalsIgnoreCase(host);
                // Spotify album image URLs carry an 8-hex-char size prefix (4851, 1e02, b273)
                // followed by a 24-hex-char content hash. Normalize to the 24-char hash so any
                // cached high-quality copy serves both Now Playing and list/mini-player requests.
                if (spotifyCdn && path != null && ALBUM_IMAGE.matcher(path).matches()) {
                    url = "spotify-album:" + path.substring(path.length() - 24).toLowerCase(java.util.Locale.ROOT);
                }
            } catch (Throwable ignored) { }
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder value = new StringBuilder();
            String hex = "0123456789abcdef";
            for (byte part : digest) { value.append(hex.charAt((part & 255) >>> 4)).append(hex.charAt(part & 15)); }
            return value.toString();
        } catch (Exception error) { throw new IllegalStateException(error); }
    }
    private String name(String url) {
        synchronized (names) {
            String known = names.get(url);
            if (known == null) { known = key(url) + ".jpg"; names.put(url, known); }
            return known;
        }
    }

    private Set<String> files() {
        Set<String> known = files;
        if (known != null) { return known; }
        synchronized (reading) {
            if (files == null) {
                Set<String> found = ConcurrentHashMap.newKeySet();
                String[] listed = directory.list();
                if (listed != null) { Collections.addAll(found, listed); }
                files = found;
            }
            return files;
        }
    }

    File existing(String url) {
        if (url == null || url.isEmpty()) { return null; }
        Set<String> saved = files();
        if (saved.isEmpty()) { return null; }
        String name = name(url);
        if (!saved.contains(name)) { return null; }
        File file = new File(directory, name);
        return file.isFile() && file.length() > 0 && file.length() <= MAX_BYTES ? file : null;
    }

    synchronized boolean save(String url, byte[] jpeg) throws Exception {
        if (url == null || url.isEmpty() || jpeg == null || jpeg.length < 4 || jpeg.length > MAX_BYTES || (jpeg[0] & 255) != 255 || (jpeg[1] & 255) != 216 || (jpeg[jpeg.length - 2] & 255) != 255 || (jpeg[jpeg.length - 1] & 255) != 217) { return false; }
        if (!directory.isDirectory() && !directory.mkdirs()) { return false; }
        String name = name(url); File output = new File(directory, name); File pending = File.createTempFile("art-", ".pending", directory);
        try {
            try (FileOutputStream stream = new FileOutputStream(pending)) { stream.write(jpeg); stream.getFD().sync(); }
            if (!pending.renameTo(output)) { return false; }
            files().add(name);
            return true;
        } finally { pending.delete(); }
    }
}
