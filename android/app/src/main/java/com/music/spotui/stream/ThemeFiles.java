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

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import com.music.spotui.update.AppNotice;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Saves a colour theme to a file, or opens a theme file, through the system file picker. The
 * result goes back to the Customize editor that asked for it.
 */
public final class ThemeFiles extends FilePage {
    /** Receives the outcome of a file action, on the main thread. */
    public interface Receiver {
        /** A theme file was opened. */
        void opened(String name, int[] colors);

        /** A short message for the listener. */
        void notice(String text);
    }

    // What the file picker was opened for.
    private static final int SAVE = 1;
    private static final int OPEN = 2;

    private static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_NAME = 40;

    private static WeakReference<Receiver> receiver = new WeakReference<>(null);

    /** The theme that is to be saved: its name and its colours. */
    private static String savedName;
    private static int[] savedColors;

    public static void save(Context context, String name, int[] colors, Receiver to) {
        savedName = name;
        savedColors = colors.clone();
        open(context, true, to);
    }

    public static void open(Context context, Receiver to) {
        open(context, false, to);
    }

    private static void open(Context context, boolean save, Receiver to) {
        receiver = new WeakReference<>(to);
        start(context, new Intent(context, ThemeFiles.class).putExtra("save", save));
    }

    /** A file name made from [name]: letters, digits and dashes only. */
    static String fileName(String name) {
        String base = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        base = base.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (base.isEmpty()) {
            base = "theme";
        }
        if (base.length() > MAX_NAME) {
            base = base.substring(0, MAX_NAME);
        }
        return base + ".spotishit-theme.json";
    }

    @Override
    void openPicker() {
        if (!getIntent().getBooleanExtra("save", true)) {
            String[] types = {"application/json", "text/plain", "application/octet-stream"};
            pick(existingFile().putExtra(Intent.EXTRA_MIME_TYPES, types), OPEN);
        } else if (savedColors == null) {
            finish();
        } else {
            pick(newFile(fileName(savedName)), SAVE);
        }
    }

    @Override
    void noPicker() {
        tell("No file picker available");
    }

    @Override
    void chosen(int request, Uri file, Intent answer) {
        if (request == OPEN) {
            read(file);
        } else if (savedColors == null) {
            // The app was ended while the picker was open, and the theme went with it.
            tell("Couldn't save the file");
            finish();
        } else {
            write(file, ThemeStore.file(savedName, savedColors));
        }
    }

    private void write(Uri file, String theme) {
        Context app = getApplicationContext();
        work(() -> {
            String message;
            try (OutputStream out = app.getContentResolver().openOutputStream(file, "wt")) {
                out.write(theme.getBytes(StandardCharsets.UTF_8));
                message = "Theme saved to a file";
            } catch (Throwable error) {
                message = "Couldn't save the file";
            }
            String shown = message;
            return () -> tell(shown);
        });
    }

    private void read(Uri file) {
        Context app = getApplicationContext();
        work(() -> {
            try (InputStream in = app.getContentResolver().openInputStream(file)) {
                String[] name = new String[1];
                int[] colors = ThemeStore.fromFile(text(in), name);
                return () -> opened(name[0], colors);
            } catch (Throwable error) {
                return () -> tell("Not a Spotishit theme");
            }
        });
    }

    /** The text of a theme file; a file too large to be one is refused. */
    private static String text(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = in.read(buffer)) > 0; ) {
            bytes.write(buffer, 0, count);
            if (bytes.size() > MAX_BYTES) {
                throw new IOException("too large for a theme");
            }
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void opened(String name, int[] colors) {
        Receiver to = receiver.get();
        if (to != null) {
            to.opened(name, colors);
        }
    }

    private static void tell(String text) {
        Receiver to = receiver.get();
        if (to != null) {
            to.notice(text);
        } else {
            AppNotice.show(text);
        }
    }
}
