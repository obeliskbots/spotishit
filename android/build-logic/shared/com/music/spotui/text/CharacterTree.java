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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;

/**
 * The characters of a text as the leaves of a binary tree, in which frequent characters have short
 * ways (Huffman's code). A character is coded as the turns on the way to it, 4 to 5 for most.
 */
final class CharacterTree {
    private static final int LONGEST_WAY = 31;

    private final char[] characters;
    /** How many turns lead to each of {@link #characters}. */
    private final int[] lengths;
    /** For each character of Unicode's first plane the turns to it as a number, and how many they are. */
    private final int[] ways = new int[1 << 16];
    private final int[] wayLengths = new int[1 << 16];
    /** The two nodes behind each node. A leaf is -1 minus its character. */
    private final int[] behind;

    /** Codes the tree of {@code text}: the distance of each character to the one before, and its way's length. */
    CharacterTree(BitCoder bits, String text) {
        TreeMap<Character, Integer> known = text == null ? new TreeMap<>() : wayLengths(text);
        characters = new char[bits.number(known.size(), new int[BitCoder.SIZES])];
        lengths = new int[characters.length];
        int[] distanceHabits = new int[BitCoder.SIZES];
        int[] lengthHabits = new int[BitCoder.SIZES];
        int last = 0;
        for (int i = 0; i < characters.length; i++) {
            Map.Entry<Character, Integer> entry = known.pollFirstEntry();
            last += bits.number(entry == null ? 0 : entry.getKey() - last, distanceHabits);
            characters[i] = (char) last;
            lengths[i] = bits.number(entry == null ? 0 : entry.getValue(), lengthHabits);
        }
        behind = new int[characters.length * 2 + 2];
        layWays();
    }

    /** Codes {@code character}, or reads one when {@code bits} is a reader. */
    char code(BitCoder bits, BitPredictor predictor, int character) {
        int way = ways[character];
        int turnsLeft = wayLengths[character];
        int node = 0;
        do {
            turnsLeft--;
            int bit = bits.code(way >>> turnsLeft & 1, predictor.predict(node));
            predictor.learn(bit);
            node = behind[node * 2 + bit];
        } while (node > 0);
        return (char) (-1 - node);
    }

    /** Gives the ways out in the order of their length, so that the lengths alone describe the tree. */
    private void layWays() {
        int nodes = 1;
        int way = 0;
        int lengthBefore = 0;
        for (int length = 1; length <= LONGEST_WAY; length++) {
            for (int i = 0; i < characters.length; i++) {
                if (lengths[i] != length) continue;
                way <<= length - lengthBefore;
                lengthBefore = length;
                nodes = layWay(characters[i], way, length, nodes);
                way++;
            }
        }
    }

    /** Lays the way to {@code character} and returns the new number of nodes. */
    private int layWay(char character, int way, int length, int nodes) {
        ways[character] = way;
        wayLengths[character] = length;
        int node = 0;
        for (int turn = length - 1; turn > 0; turn--) {
            int side = node * 2 + (way >>> turn & 1);
            if (behind[side] == 0) behind[side] = nodes++;
            node = behind[side];
        }
        behind[node * 2 + (way & 1)] = -1 - character;
        return nodes;
    }

    /** The characters of {@code text} with the length of the way to each in the shortest tree. */
    private static TreeMap<Character, Integer> wayLengths(String text) {
        TreeMap<Character, Integer> counts = new TreeMap<>();
        for (char c : text.toCharArray()) {
            counts.merge(c, 1, Integer::sum);
        }
        PriorityQueue<Group> groups = new PriorityQueue<>(Comparator
                .comparingInt((Group group) -> group.count)
                .thenComparing(group -> group.members.get(0)));
        TreeMap<Character, Integer> lengths = new TreeMap<>();
        for (Map.Entry<Character, Integer> entry : counts.entrySet()) {
            groups.add(new Group(new ArrayList<>(Collections.singletonList(entry.getKey())), entry.getValue()));
            // The only character of a text needs a way as well, or it could not be told from nothing.
            lengths.put(entry.getKey(), counts.size() == 1 ? 1 : 0);
        }
        // Joins the two rarest groups again and again. Every join makes the ways into both one longer.
        while (groups.size() > 1) {
            Group joined = groups.remove().with(groups.remove());
            for (char member : joined.members) {
                lengths.merge(member, 1, Integer::sum);
            }
            groups.add(joined);
        }
        return lengths;
    }

    /** Characters that share the beginning of their ways, and how often the text uses them. */
    private static final class Group {
        final List<Character> members;
        final int count;

        Group(List<Character> members, int count) {
            this.members = members;
            this.count = count;
        }

        Group with(Group other) {
            members.addAll(other.members);
            return new Group(members, count + other.count);
        }
    }
}
