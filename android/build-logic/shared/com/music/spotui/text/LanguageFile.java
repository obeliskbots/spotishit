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

package com.music.spotui.text;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import java.util.zip.CRC32;

/**
 * The texts of one language, packed in the APK and unpacked in the app's cache.
 *
 * <p>The packed form starts with a checksum of the unpacked one and the name of the related language
 * that is needed for reading; the translations follow as {@link TextCoder} writes them. The unpacked
 * form is what the app's {@code TextTable} reads without further work: the length of the English
 * list, that list in UTF-8, and the translations in an alphabet of their own.
 */
public final class LanguageFile {
    /** The packed list of the English texts, which every language needs for reading. */
    public static final String ENGLISH = "keys";
    /** Characters of an alphabet from this number on take two bytes. */
    public static final int WIDE = 224;

    /** The packed files. */
    public interface Folder {
        InputStream open(String name) throws IOException;
    }

    private LanguageFile() { }

    /**
     * Packs {@code translations}, a list with an entry for each of {@code english}. {@code relatedName}
     * is the language of {@code related}, a third list that helps to predict; both may be null.
     */
    public static byte[] pack(String english, String translations, String relatedName, String related) throws IOException {
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(file);
        out.writeInt(checksum(unpacked(english, translations)));
        out.writeUTF(relatedName == null ? "" : relatedName);
        out.write(TextCoder.pack(translations, english, related));
        return file.toByteArray();
    }

    /** The checksum that the unpacked form of {@code language} has to have. */
    public static int checksum(Folder folder, String language) throws IOException {
        try (DataInputStream in = new DataInputStream(folder.open(language))) {
            return in.readInt();
        }
    }

    public static int checksum(byte[] unpacked) {
        CRC32 checksum = new CRC32();
        checksum.update(unpacked, 0, unpacked.length);
        return (int) checksum.getValue();
    }

    /** Reads {@code language} into its unpacked form. */
    public static byte[] unpack(Folder folder, String language) throws IOException {
        String english;
        try (InputStream in = folder.open(ENGLISH)) {
            english = TextCoder.unpack(rest(in), null, null);
        }
        byte[] unpacked = unpacked(english, translations(folder, language, english));
        if (checksum(unpacked) != checksum(folder, language)) throw new IOException("Not the texts of " + language);
        return unpacked;
    }

    private static String translations(Folder folder, String language, String english) throws IOException {
        try (DataInputStream in = new DataInputStream(folder.open(language))) {
            in.readInt();
            String relatedName = in.readUTF();
            String related = relatedName.isEmpty() ? null : translations(folder, relatedName, english);
            return TextCoder.unpack(rest(in), english, related);
        }
    }

    private static byte[] rest(InputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read = in.read(buffer); read > 0; read = in.read(buffer)) {
            bytes.write(buffer, 0, read);
        }
        return bytes.toByteArray();
    }

    private static byte[] unpacked(String english, String translations) {
        byte[] englishBytes = english.getBytes(StandardCharsets.UTF_8);
        byte[] translationBytes = inOwnAlphabet(translations);
        return ByteBuffer.allocate(Integer.BYTES + englishBytes.length + translationBytes.length)
                .putInt(englishBytes.length)
                .put(englishBytes)
                .put(translationBytes)
                .array();
    }

    /**
     * The number of characters that {@code list} uses, these characters, and the list itself as numbers
     * of them. The {@link #WIDE} most frequent characters take one byte each and the others two, which
     * is shorter in memory than UTF-8 for every script but Latin.
     */
    public static byte[] inOwnAlphabet(String list) {
        List<Character> alphabet = alphabet(list);
        if (alphabet.size() > WIDE + (256 - WIDE) * 256) throw new IllegalArgumentException("Too many different characters");

        ByteBuffer bytes = ByteBuffer.allocate((1 + alphabet.size() + list.length()) * Character.BYTES);
        bytes.putChar((char) alphabet.size());
        int[] numbers = new int[1 << 16];
        for (int i = 0; i < alphabet.size(); i++) {
            bytes.putChar(alphabet.get(i));
            numbers[alphabet.get(i)] = i;
        }
        for (int i = 0; i < list.length(); i++) {
            int number = numbers[list.charAt(i)];
            if (number < WIDE) {
                bytes.put((byte) number);
            } else {
                bytes.put((byte) (WIDE + (number - WIDE) / 256));
                bytes.put((byte) (number - WIDE));
            }
        }
        return Arrays.copyOf(bytes.array(), bytes.position());
    }

    /** The characters of {@code list}: the {@link #WIDE} most frequent ones, then the others, each part in order. */
    private static List<Character> alphabet(String list) {
        TreeMap<Character, Integer> counts = new TreeMap<>();
        // The separator is always there, so that it is the character with the number 0.
        counts.put(TextCoder.BETWEEN, Integer.MAX_VALUE);
        for (int i = 0; i < list.length(); i++) {
            char c = list.charAt(i);
            if (c != TextCoder.BETWEEN) counts.merge(c, 1, Integer::sum);
        }
        List<Character> alphabet = new ArrayList<>(counts.keySet());
        alphabet.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
        int frequent = Math.min(WIDE, alphabet.size());
        Collections.sort(alphabet.subList(0, frequent));
        Collections.sort(alphabet.subList(frequent, alphabet.size()));
        return alphabet;
    }
}
