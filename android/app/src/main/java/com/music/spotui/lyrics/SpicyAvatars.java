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

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/**
 * Loads the profile pictures of the people who made synced lyrics, for the lyrics page.
 *
 * <p>A picture is kept as a small PNG file for 30 days. The 64 newest files stay.
 */
public final class SpicyAvatars {
    private static final int SIZE_PIXELS = 64;
    private static final int LARGEST_SIDE = 8192;
    private static final int LARGEST_DOWNLOAD = 1024 * 1024;
    private static final int LARGEST_FILE = 128 * 1024;
    private static final int KEPT_FILES = 64;
    private static final long KEPT_FOR_MS = 30L * 24 * 60 * 60 * 1000;
    private static final int TIMEOUT_MS = 3000;

    /** Whether {@code address} is a profile picture on one of Discord's two picture servers. */
    public static boolean allowed(String address) {
        try {
            URI uri = new URI(address);
            String host = uri.getHost();
            return "https".equals(uri.getScheme())
                    && uri.getUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443)
                    && ("cdn.discordapp.com".equals(host) || "media.discordapp.net".equals(host))
                    && uri.getPath().startsWith("/avatars/");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** The picture at {@code address} as a PNG file, or no bytes when it cannot be loaded. */
    public static InputStream load(Context context, String address) {
        if (!allowed(address)) return new ByteArrayInputStream(new byte[0]);
        try {
            File directory = new File(context.getFilesDir(), "spicy-lyrics/avatars");
            if (!directory.exists() && !directory.mkdirs()) {
                throw new IOException("Avatar storage unavailable");
            }
            File path = new File(directory, fileName(address));
            AtomicFile file = new AtomicFile(path);
            if (path.isFile()
                    && path.length() <= LARGEST_FILE
                    && isFresh(path.lastModified(), System.currentTimeMillis())) {
                return new ByteArrayInputStream(file.readFully());
            }
            byte[] picture = shrink(download(address));
            if (picture.length > LARGEST_FILE) throw new IOException("Avatar too large");
            save(file, picture);
            deleteOldFiles(directory, path);
            return new ByteArrayInputStream(picture);
        } catch (Throwable ignored) {
            return new ByteArrayInputStream(new byte[0]);
        }
    }

    /** Whether a picture saved at {@code savedAt} is still used. A time ahead of now, noted while the clock was wrong, counts as long ago. */
    static boolean isFresh(long savedAt, long now) {
        long age = now - savedAt;
        return age >= 0 && age < KEPT_FOR_MS;
    }

    private static String fileName(String address) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(address.getBytes(StandardCharsets.UTF_8));
        StringBuilder name = new StringBuilder();
        for (byte value : digest) name.append(String.format(Locale.ROOT, "%02x", value));
        return name + ".png";
    }

    private static byte[] download(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            if (connection.getResponseCode() != 200) throw new IOException("Avatar unavailable");
            try (InputStream input = connection.getInputStream();
                    ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > LARGEST_DOWNLOAD) {
                        throw new IOException("Avatar too large");
                    }
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }

    /** The picture in {@code bytes} as a PNG file of {@link #SIZE_PIXELS} pixels a side. */
    private static byte[] shrink(byte[] bytes) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0
                || options.outHeight <= 0
                || options.outWidth > LARGEST_SIDE
                || options.outHeight > LARGEST_SIDE) {
            throw new IOException("Invalid avatar");
        }
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (options.outWidth / options.inSampleSize > 2 * SIZE_PIXELS
                || options.outHeight / options.inSampleSize > 2 * SIZE_PIXELS) {
            options.inSampleSize *= 2;
        }
        Bitmap decoded = null;
        Bitmap scaled = null;
        try {
            decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (decoded == null) throw new IOException("Invalid avatar");
            scaled = Bitmap.createScaledBitmap(decoded, SIZE_PIXELS, SIZE_PIXELS, true);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.PNG, 100, output);
            return output.toByteArray();
        } finally {
            if (scaled != null && scaled != decoded) scaled.recycle();
            if (decoded != null) decoded.recycle();
        }
    }

    /** Saves the picture for the next time. Without the file it is loaded again then. */
    private static void save(AtomicFile file, byte[] picture) {
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(picture);
            file.finishWrite(output);
        } catch (Throwable error) {
            if (output != null) file.failWrite(output);
        }
    }

    /** Deletes the oldest files beyond {@link #KEPT_FILES}, but never {@code newest}. */
    private static void deleteOldFiles(File directory, File newest) {
        File[] files = directory.listFiles();
        if (files == null || files.length <= KEPT_FILES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - KEPT_FILES; i++) {
            if (!files[i].equals(newest)) files[i].delete();
        }
    }
}
