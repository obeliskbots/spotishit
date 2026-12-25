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

/**
 * Packs the texts of one language into two thirds of what the compression of an APK needs.
 *
 * <p>A list of texts is coded bit by bit. Before each bit, a {@link BitPredictor} says how likely a 1
 * is, and the bit takes the less room the better that was predicted (arithmetic coding, {@link
 * BitCoder}). The prediction learns from the texts coded so far, and it looks at two lists with the
 * same entries that the reader has already: the English texts, and the translations into a related
 * language, each a {@link GuideText}.
 *
 * <p>The build writes the packed lists and the app reads them. Both have to predict exactly the same.
 * The prediction therefore calculates with whole numbers, and {@link #isLetter} is a rule of its own:
 * the character tables of Java and Android differ between their versions.
 */
public final class TextCoder {
    /** Stands between two texts of a list. */
    public static final char BETWEEN = '\u0001';

    private TextCoder() { }

    /** Packs {@code text}, a list with {@link #BETWEEN} between its entries. The guides may be null. */
    public static byte[] pack(String text, String english, String related) {
        BitCoder.Writer bits = new BitCoder.Writer();
        code(bits, text, english, related);
        return bits.finish();
    }

    /** The list that {@link #pack} was given. The guides have to be the same as well. */
    public static String unpack(byte[] packed, String english, String related) {
        return code(new BitCoder.Reader(packed), null, english, related);
    }

    /** Writes {@code text}, or reads it when {@code bits} is a reader and {@code text} is null. */
    private static String code(BitCoder bits, String text, String english, String related) {
        int length = bits.number(text == null ? 0 : text.length(), new int[BitCoder.SIZES]);
        CharacterTree tree = new CharacterTree(bits, text);
        BitPredictor predictor = new BitPredictor(new GuideText(english), new GuideText(related));
        char[] characters = new char[length];
        for (int i = 0; i < length; i++) {
            characters[i] = tree.code(bits, predictor, text == null ? 0 : text.charAt(i));
            predictor.next(characters, i + 1);
        }
        return new String(characters);
    }

    /** Whether {@code c} belongs to a word. The braces are part of the placeholder "{}". */
    static boolean isLetter(char c) {
        if (c < 0xc0) {
            return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '{' || c == '}';
        }
        boolean punctuation = c >= 0x2000 && c < 0x2070 || c >= 0x3000 && c < 0x3040 || c >= 0xff00;
        return !punctuation;
    }

    /** Joins two numbers into one that says little about either, for use as a place in a table. */
    static int mix(int a, int b) {
        int mixed = (a ^ b * 0x2f0b4c47) * 0x6f4f2a1b;
        return mixed ^ mixed >>> 15;
    }

    /** {@link #mix} for the next letter of a word, without regard to capitals of the Latin alphabet. */
    static int mixLetter(int word, char letter) {
        boolean capital = letter >= 'A' && letter <= 'Z';
        return mix(word, capital ? letter + 32 : letter);
    }
}
