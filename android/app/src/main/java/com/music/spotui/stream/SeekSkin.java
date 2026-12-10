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

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class SeekSkin {
    static final int HEIGHT = 10, TRACK_WIDTH = 248, HANDLE_WIDTH = 29;
    static final int HANDLE = 248, PRESSED = 278, FULL_WIDTH = 307;
    private static final int MAX_ARCHIVE = 16 * 1024 * 1024;
    private static final int MAX_EXPANDED = 32 * 1024 * 1024;
    private static final int MAX_SPRITE = 256 * 1024;
    private static final int MAX_PNG = 32 * 1024;
    final Bitmap bitmap;
    final String encoded;

    private SeekSkin(Bitmap bitmap, String encoded) { this.bitmap = bitmap; this.encoded = encoded; }

    static byte[] extract(InputStream source) throws IOException {
        byte[] archive = bytes(source, MAX_ARCHIVE);
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive), java.nio.charset.StandardCharsets.ISO_8859_1)) {
            byte[] buffer = new byte[8192];
            int expanded = 0, entries = 0;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > 2048) throw new IOException("Skin archive is too large");
                String path = entry.getName().replace('\\', '/');
                String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (!entry.isDirectory() && (name.equals("posbar.bmp") || name.equals("posbar.png"))) {
                    return bytes(zip, Math.min(MAX_SPRITE, MAX_EXPANDED - expanded));
                }
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    expanded += count;
                    if (expanded > MAX_EXPANDED) throw new IOException("Skin archive is too large");
                }
            }
        }
        throw new IOException("This skin has no seek-bar image");
    }

    private static byte[] bytes(InputStream input, int max) throws IOException {
        if (input == null) throw new IOException("Could not open the skin");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (read > max - output.size()) throw new IOException("Skin archive is too large");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    static SeekSkin importArchive(InputStream input) throws IOException {
        Bitmap image = decode(extract(input), false);
        if (image == null) throw new IOException("Unsupported seek-bar image");
        int width = image.getWidth() >= FULL_WIDTH ? FULL_WIDTH : TRACK_WIDTH + HANDLE_WIDTH;
        Bitmap sprite = Bitmap.createBitmap(image, 0, 0, width, HEIGHT);
        if (sprite != image) image.recycle();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        if (!sprite.compress(Bitmap.CompressFormat.PNG, 100, png) || png.size() > MAX_PNG) {
            sprite.recycle();
            throw new IOException("Could not read seek-bar image");
        }
        return new SeekSkin(sprite, Base64.getEncoder().encodeToString(png.toByteArray()));
    }

    static SeekSkin restore(String code) {
        if (code.isEmpty() || code.length() > (MAX_PNG + 2) / 3 * 4) return null;
        try {
            byte[] data = Base64.getDecoder().decode(code);
            if (data.length > MAX_PNG) return null;
            Bitmap sprite = decode(data, true);
            return sprite == null ? null : new SeekSkin(sprite, code);
        } catch (IllegalArgumentException invalid) { return null; }
    }

    private static Bitmap decode(byte[] data, boolean normalized) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (!"image/png".equals(bounds.outMimeType) && (normalized || !"image/bmp".equals(bounds.outMimeType))) return null;
        int w = bounds.outWidth, h = bounds.outHeight;
        if (normalized ? h != HEIGHT || w != FULL_WIDTH && w != TRACK_WIDTH + HANDLE_WIDTH
                : h < HEIGHT || h > 128 || w < TRACK_WIDTH + HANDLE_WIDTH || w > 512) return null;
        return BitmapFactory.decodeByteArray(data, 0, data.length);
    }
}
