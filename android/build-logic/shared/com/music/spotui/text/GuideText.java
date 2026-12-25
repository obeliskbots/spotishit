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

import java.util.Arrays;

/** A list with the same entries as the one that is coded. It is read along, entry by entry. */
final class GuideText {
    private final char[] characters;

    /** The bounds of the entry that is coded now. */
    private int start;
    private int end = -1;
    /** Where the words of the entry start, and a number for each word. */
    private int[] wordStarts = new int[64];
    private int[] words = new int[64];
    private int wordCount;
    /** Where the entry goes on if the coded text repeats a part of it, or -1. */
    private int position;

    /** Takes the list, or null for a guide that does not exist. */
    GuideText(String list) {
        characters = list == null ? null : list.toCharArray();
    }

    boolean exists() {
        return characters != null;
    }

    void openNextEntry() {
        start = end + 1;
        end = start;
        wordCount = 0;
        position = -1;
        int word = 0;
        while (end < characters.length && characters[end] != TextCoder.BETWEEN) {
            if (TextCoder.isLetter(characters[end])) {
                if (word == 0) addWord();
                word = TextCoder.mixLetter(word, characters[end]) | 1;
                words[wordCount - 1] = word;
            } else {
                word = 0;
            }
            end++;
        }
    }

    private void addWord() {
        if (wordCount == words.length) {
            words = Arrays.copyOf(words, wordCount * 2);
            wordStarts = Arrays.copyOf(wordStarts, wordCount * 2);
        }
        wordStarts[wordCount++] = end;
    }

    /** The number of the {@code index}th word, or 0. */
    int word(int index) {
        return index >= 0 && index < wordCount ? words[index] : 0;
    }

    int lastWord() {
        return word(wordCount - 1);
    }

    /** The character {@code offset} places behind the start of the {@code index}th word, or 0. */
    int character(int index, int offset) {
        return index < wordCount && offset >= 0 ? characterAt(wordStarts[index] + offset) : 0;
    }

    /** The character that comes next if the coded text goes on repeating the entry, or 0. */
    int following() {
        return position < 0 ? 0 : characterAt(position);
    }

    private int characterAt(int place) {
        return place < end ? characters[place] : 0;
    }

    /** Follows the coded text, of which {@code beforeLast} and {@code last} are the newest characters. */
    void follow(char beforeLast, char last) {
        if (position >= 0 && characterAt(position) == last) {
            position++;
            return;
        }
        position = -1;
        for (int i = start + 1; i < end && position < 0; i++) {
            if (characters[i] == last && characters[i - 1] == beforeLast) position = i + 1;
        }
    }
}
