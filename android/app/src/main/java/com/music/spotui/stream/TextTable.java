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

import com.music.spotui.text.LanguageFile;
import com.music.spotui.text.TextCoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The translations of one language.
 *
 * <p>A screen needs a few dozen of the several thousand texts, so they are kept as the bytes they
 * are stored as, and a translation becomes a string when it is looked up. The bytes are numbers of
 * characters in an alphabet of the language's own, which takes one byte for a letter where UTF-8
 * takes two or three. Of the English texts only a 64-bit hash is kept: two of them would need the
 * same hash to be mistaken for each other.
 * Texts with values are the exception, since they are compared piece by piece; see
 * {@link TextTemplate}.
 */
final class TextTable {
    /** A language without translations, which leaves every text in English. */
    static final TextTable EMPTY = new TextTable(new byte[0], new byte[0]);

    /** Stands between two translations: the number of {@link TextCoder#BETWEEN} in every alphabet. */
    private static final int BETWEEN_NUMBER = 0;

    private final char[] alphabet;
    private final byte[] translations;
    /** Where each translation starts; the last entry is the end of the list. */
    private final int[] starts;
    private final long[] hashes;
    /** A hash table with open addressing: the number of a text plus one, or 0 for a free place. */
    private final char[] places;
    private final List<TextTemplate> templates = new ArrayList<>();

    /** Takes the English texts, and the translations in the same order as {@link LanguageFile#inOwnAlphabet} writes them. */
    TextTable(byte[] english, byte[] packed) {
        // The length of the alphabet stands in front of it.
        ByteBuffer input = ByteBuffer.wrap(packed);
        alphabet = new char[packed.length == 0 ? 0 : input.getChar()];
        input.asCharBuffer().get(alphabet);
        translations = Arrays.copyOfRange(packed, input.position() + alphabet.length * Character.BYTES, packed.length);
        int count = english.length == 0 ? 0 : count(english);
        if (count != (packed.length == 0 ? 0 : countTranslations())) throw new IllegalArgumentException("The lists differ in length");
        starts = new int[count + 1];
        hashes = new long[count];
        places = new char[Integer.highestOneBit(Math.max(1, count)) * 4];
        for (int i = 0, from = 0, first = 0; i < count; i++) {
            int to = end(english, from), stop = endOfTranslation(first);
            starts[i] = first;
            hashes[i] = hash(english, from, to);
            if (stop > first) {
                int place = place(hashes[i]);
                places[place] = (char) (i + 1);
                if (hasValue(english, from, to)) addTemplate(new String(english, from, to - from, StandardCharsets.UTF_8), translation(i, stop));
            }
            from = to + 1;
            first = stop + 1;
        }
        starts[count] = translations.length + 1;
        templates.sort((a, b) -> b.letters() - a.letters());
    }

    private void addTemplate(String english, String translation) {
        // The separator of a list has no words of its own, so it would match any text.
        if (!english.equals(Lang.LIST)) templates.add(new TextTemplate(english, translation));
    }

    boolean isEmpty() { return hashes.length == 0; }

    /** The texts with values, those with the most letters of their own first. */
    List<TextTemplate> templates() { return templates; }

    /** The translation of exactly {@code english}, or null. */
    String get(String english) {
        if (isEmpty()) return null;
        byte[] text = english.getBytes(StandardCharsets.UTF_8);
        int number = places[place(hash(text, 0, text.length))] - 1;
        return number < 0 ? null : translation(number, starts[number + 1] - 1);
    }

    private String translation(int number, int stop) {
        StringBuilder text = new StringBuilder(stop - starts[number]);
        for (int i = starts[number]; i < stop; i++) {
            int character = translations[i] & 0xff;
            if (character >= LanguageFile.WIDE) character = LanguageFile.WIDE + (character - LanguageFile.WIDE) * 256 + (translations[++i] & 0xff);
            text.append(alphabet[character]);
        }
        return text.toString();
    }

    private int endOfTranslation(int from) {
        while (from < translations.length && translations[from] != BETWEEN_NUMBER) from += (translations[from] & 0xff) < LanguageFile.WIDE ? 1 : 2;
        return from;
    }

    private int countTranslations() {
        int count = 1;
        for (int end = endOfTranslation(0); end < translations.length; end = endOfTranslation(end + 1)) count++;
        return count;
    }

    /** The place of the text with {@code hash}, or the free place where it belongs. */
    private int place(long hash) {
        int place = (int) hash & places.length - 1;
        while (places[place] != 0 && hashes[places[place] - 1] != hash) place = place + 1 & places.length - 1;
        return place;
    }

    /** The 64-bit FNV-1a hash of a part of {@code bytes}. */
    private static long hash(byte[] bytes, int from, int to) {
        long hash = 0xcbf29ce484222325L;
        for (int i = from; i < to; i++) hash = (hash ^ bytes[i] & 0xff) * 0x100000001b3L;
        return hash;
    }

    private static int count(byte[] list) {
        int count = 1;
        for (byte b : list) if (b == TextCoder.BETWEEN) count++;
        return count;
    }

    private static int end(byte[] list, int from) {
        while (from < list.length && list[from] != TextCoder.BETWEEN) from++;
        return from;
    }

    private static boolean hasValue(byte[] text, int from, int to) {
        for (int i = from; i + 1 < to; i++) if (text[i] == '{' && text[i + 1] == '}') return true;
        return false;
    }
}
