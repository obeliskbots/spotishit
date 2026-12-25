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

/**
 * Predicts the next bit of a text.
 *
 * <p>The prediction asks several contexts, for example "the last three characters" or "the word so
 * far and the English word at its place". Each has seen some bits before and says from them how likely
 * a 1 is. The answers are weighed, and the weights move towards the contexts that were right.
 */
final class BitPredictor {
    /** Each context has {@code 1 << CELL_BITS} cells. Fewer make the packed texts larger. */
    private static final int CELL_BITS = 18;
    /** The most bits a cell counts; more would make it slower to follow a change. */
    private static final int MOST_SEEN = 255;
    /** Places in a word from this one on share their weights. */
    private static final int LAST_PLACE = 31;
    /** All opinions together start with a weight of a fifth each, of 65536. */
    private static final int FIRST_WEIGHT = 13107;

    private final GuideText english;
    private final GuideText related;
    private final int[] contexts;
    /**
     * What the contexts remember. A cell holds how likely a 1 is (16 bits), a check that tells
     * contexts at the same place apart (8) and how many bits it has seen (8).
     */
    private final int[] cells;
    /** The cell that each context uses for the next bit. */
    private final int[] places;
    /** What each context says, as in {@link Odds}, and a constant at the end. */
    private final int[] opinions;
    /** A set of weights for each number of contexts that know something and each place in a word. */
    private final int[] weights;
    private int weightSet;
    private int prediction;

    /** The turns taken in the tree of the character, and the node at which the current three began. */
    private int turns;
    private int groupNode;
    /** The turns since {@link #groupNode} as a number that starts with a 1. */
    private int member;

    /** The word that is coded now, 0 between words, with its place in the text and its length so far. */
    private int word;
    private int wordIndex;
    private int wordLength;

    BitPredictor(GuideText english, GuideText related) {
        this.english = english;
        this.related = related;
        contexts = new int[4 + (english.exists() ? 4 : 0) + (related.exists() ? 3 : 0)];
        cells = new int[contexts.length << CELL_BITS];
        places = new int[contexts.length];
        opinions = new int[contexts.length + 1];
        opinions[contexts.length] = Odds.ONE;
        weights = new int[(contexts.length + 1) * (LAST_PLACE + 1) * opinions.length];
        Arrays.fill(weights, FIRST_WEIGHT);
        next(new char[0], 0);
    }

    /** Sets the contexts for the character behind the first {@code length} ones of {@code text}. */
    void next(char[] text, int length) {
        char last = characterBefore(text, length, 1);
        if (last == TextCoder.BETWEEN) {
            startEntry();
        } else {
            continueEntry(characterBefore(text, length, 2), last);
        }

        int lastThree = last;
        for (int i = 2; i <= 3; i++) {
            lastThree = TextCoder.mix(lastThree, characterBefore(text, length, i));
        }
        int lastSix = lastThree;
        for (int i = 4; i <= 6; i++) {
            lastSix = TextCoder.mix(lastSix, characterBefore(text, length, i));
        }
        int wordSoFar = TextCoder.mix(word, last);

        int count = 0;
        contexts[count++] = last;
        contexts[count++] = lastThree;
        contexts[count++] = lastSix;
        contexts[count++] = wordSoFar;
        if (english.exists()) {
            contexts[count++] = TextCoder.mix(wordSoFar, english.word(wordIndex));
            contexts[count++] = TextCoder.mix(wordSoFar, english.lastWord());
            contexts[count++] = samePlace(english, last);
            contexts[count++] = TextCoder.mix(last, english.following());
        }
        if (related.exists()) {
            contexts[count++] = TextCoder.mix(wordSoFar, related.word(wordIndex));
            contexts[count++] = samePlace(related, last);
            contexts[count++] = TextCoder.mix(last, related.following());
        }
        for (int i = 0; i < count; i++) {
            contexts[i] = TextCoder.mix(contexts[i], i);
        }
        turns = 0;
    }

    /** The character {@code distance} places before the end of the first {@code length} ones. */
    private static char characterBefore(char[] text, int length, int distance) {
        return length >= distance ? text[length - distance] : TextCoder.BETWEEN;
    }

    /** The last character, and the two that the guide has at this place in its word. */
    private int samePlace(GuideText guide, char last) {
        int here = guide.character(wordIndex, wordLength);
        int before = guide.character(wordIndex, wordLength - 1);
        return TextCoder.mix(TextCoder.mix(last, here), before);
    }

    private void startEntry() {
        if (english.exists()) english.openNextEntry();
        if (related.exists()) related.openNextEntry();
        word = 0;
        wordIndex = 0;
        wordLength = 0;
    }

    private void continueEntry(char beforeLast, char last) {
        if (english.exists()) english.follow(beforeLast, last);
        if (related.exists()) related.follow(beforeLast, last);
        if (TextCoder.isLetter(last)) {
            word = TextCoder.mixLetter(word, last) | 1;
            wordLength++;
        } else if (word != 0) {
            word = 0;
            wordIndex++;
            wordLength = 0;
        }
    }

    /** How likely the next bit is a 1, of 65536, at {@code node} of the {@link CharacterTree}. */
    int predict(int node) {
        // The cells of three turns in a row lie next to each other, where the processor finds them faster.
        if (turns % 3 == 0) {
            groupNode = node;
            member = 1;
        }
        turns++;

        int known = 0;
        for (int i = 0; i < contexts.length; i++) {
            int number = (contexts[i] + groupNode * 0x3d4d51cb) * 0x9e3779b1;
            int cellGroup = i << CELL_BITS | number >>> 32 - CELL_BITS & -8;
            int place = place(cellGroup | member, number & 0xff);
            places[i] = place;
            int cell = cells[place];
            if ((cell & 0xff) == 0) {
                opinions[i] = 0;
            } else {
                opinions[i] = Odds.opinion(cell >>> 16);
                known++;
            }
        }

        weightSet = (known * (LAST_PLACE + 1) + Math.min(wordLength, LAST_PLACE)) * opinions.length;
        long sum = 0;
        for (int i = 0; i < opinions.length; i++) {
            sum += (long) weights[weightSet + i] * opinions[i];
        }
        prediction = Odds.likely((int) (sum >> 16));
        return prediction;
    }

    /** The cell with {@code check} at one of two places. If neither has it, the one that has seen less is taken over. */
    private int place(int first, int check) {
        int second = first ^ 8;
        if (isCell(first, check)) return first;
        if (isCell(second, check)) return second;
        int place = (cells[first] & 0xff) <= (cells[second] & 0xff) ? first : second;
        cells[place] = 1 << 31 | check << 8;
        return place;
    }

    private boolean isCell(int place, int check) {
        int cell = cells[place];
        return (cell >>> 8 & 0xff) == check && (cell & 0xff) != 0;
    }

    /** Learns that the predicted bit was {@code bit}. */
    void learn(int bit) {
        int error = (bit << 16) - prediction;
        for (int i = 0; i < opinions.length; i++) {
            weights[weightSet + i] += error * opinions[i] >> 14;
        }
        int target = bit == 1 ? 0xffff : 0;
        for (int place : places) {
            int cell = cells[place];
            int seen = cell & 0xff;
            int likely = cell >>> 16;
            // The first bits count much and later ones little, as in an average.
            likely += (target - likely) * 2 / (seen * 2 + 3);
            cells[place] = likely << 16 | cell & 0xff00 | Math.min(seen + 1, MOST_SEEN);
        }
        member = member * 2 + bit;
    }
}
