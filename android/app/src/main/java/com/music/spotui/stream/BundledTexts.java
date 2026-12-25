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
import android.content.res.AssetManager;
import com.music.spotui.text.LanguageFile;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Reads the language tables that the app contains.
 *
 * <p>They are packed ({@link LanguageFile}), and unpacking one takes longer than the start of the app
 * should. A language is therefore unpacked once and kept in the code cache, which the system empties
 * when the app is updated. The checksum in the package tells whether the kept file is whole and belongs
 * to this version of the app.
 */
final class BundledTexts {
    private static final String KEPT = "strings-";

    private BundledTexts() { }

    /** The translations of {@code language}, a name of {@link Lang#LANGS} other than English. */
    static TextTable read(Context context, String language) throws IOException {
        AssetManager assets = context.getAssets();
        return read(name -> assets.open("strings/" + name), context.getCodeCacheDir(), language);
    }

    /** Reads {@code language} from the folder {@code packed} and keeps its texts in {@code cache}. */
    static TextTable read(LanguageFile.Folder packed, File cache, String language) throws IOException {
        File file = new File(cache, KEPT + language);
        byte[] texts = kept(file, LanguageFile.checksum(packed, language));
        if (texts == null) {
            texts = LanguageFile.unpack(packed, language);
            keep(file, texts);
        }
        return table(texts);
    }

    /** The kept texts, or null when there are none with {@code checksum}. */
    private static byte[] kept(File file, int checksum) {
        if (!file.exists()) return null;
        try {
            byte[] texts = Files.readAllBytes(file.toPath());
            return LanguageFile.checksum(texts) == checksum ? texts : null;
        } catch (IOException error) {
            return null;
        }
    }

    /**
     * Writes a file of its own first, because another process of the app may do the same. Without the
     * copy, for example when the storage is full, the next start unpacks the language again.
     */
    private static void keep(File file, byte[] texts) {
        Path partial = null;
        try {
            partial = Files.createTempFile(file.getParentFile().toPath(), file.getName(), null);
            Files.write(partial, texts);
            Files.move(partial, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            // The texts are in memory, so the language works without the copy.
            if (partial != null) partial.toFile().delete();
        }
    }

    private static TextTable table(byte[] texts) {
        ByteBuffer input = ByteBuffer.wrap(texts);
        byte[] english = new byte[input.getInt()];
        input.get(english);
        byte[] translations = new byte[input.remaining()];
        input.get(translations);
        return new TextTable(english, translations);
    }
}
