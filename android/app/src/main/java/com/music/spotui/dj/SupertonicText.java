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

package com.music.spotui.dj;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Text handling for the Supertonic 3 speech model: the normalization its reference code applies
 * before synthesis, the split of long text into sentence-sized chunks, and the mapping from
 * characters to the model's input ids.
 *
 * <p>The steps follow the MIT-licensed reference implementation by Supertone Inc.
 * ({@code py/helper.py} in supertone-oss-archive/supertonic): the model reads characters
 * directly, so the text is only cleaned, not converted to phonemes. Characters the model's index
 * does not cover are left out instead of failing the whole announcement.
 */
final class SupertonicText {
    /** Longest chunk, in characters, that is synthesized in one pass (the reference uses 300). */
    static final int MAX_CHUNK = 300;

    private static final String[][] REPLACEMENTS = {
            {"–", "-"}, {"‑", "-"}, {"—", "-"}, {"_", " "},
            {"“", "\""}, {"”", "\""}, {"‘", "'"}, {"’", "'"},
            {"´", "'"}, {"`", "'"}, {"[", " "}, {"]", " "}, {"|", " "}, {"/", " "},
            {"#", " "}, {"→", " "}, {"←", " "},
    };
    private static final Pattern REMOVED = Pattern.compile("[♥☆♡©\\\\]");
    private static final Pattern SPACE_BEFORE = Pattern.compile(" ([,.!?;:'])");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern ENDS_WELL = Pattern.compile("[.!?;:,'\"')\\]}…。」』】〉》›»]$");
    private static final Pattern PARAGRAPHS = Pattern.compile("\\n\\s*\\n+");
    /** A sentence end that is not part of a common abbreviation. */
    private static final Pattern SENTENCE_END = Pattern.compile(
            "(?<!\\b(?:Mr|Mrs|Ms|Dr|Prof|Sr|Jr|St|vs|etc|e\\.g|i\\.e|Inc|Ltd|Co|No|Vol|feat|ft)\\.)(?<=[.!?])\\s+");

    private SupertonicText() {
    }

    /** Cleans [text] the way the model was trained to read it and wraps it in language tags. */
    static String prepare(String text, String language) {
        String out = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKD);
        out = withoutPictographs(out);
        for (String[] pair : REPLACEMENTS) {
            out = out.replace(pair[0], pair[1]);
        }
        out = REMOVED.matcher(out).replaceAll("");
        out = out.replace("@", " at ").replace("e.g.,", "for example, ").replace("i.e.,", "that is, ");
        out = SPACE_BEFORE.matcher(out).replaceAll("$1");
        while (out.contains("\"\"")) out = out.replace("\"\"", "\"");
        while (out.contains("''")) out = out.replace("''", "'");
        out = SPACES.matcher(out).replaceAll(" ").trim();
        if (!out.isEmpty() && !ENDS_WELL.matcher(out).find()) {
            out = out + ".";
        }
        return "<" + language + ">" + out + "</" + language + ">";
    }

    /**
     * Removes emoji and other pictographs (the ranges the reference removes), and every character
     * outside the Basic Multilingual Plane, which the model's index does not cover.
     */
    static String withoutPictographs(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int code = text.codePointAt(i);
            i += Character.charCount(code);
            boolean pictograph = code > 0xFFFF || code >= 0x2600 && code <= 0x27BF;
            if (!pictograph) {
                out.appendCodePoint(code);
            }
        }
        return out.toString();
    }

    /** Splits [text] into chunks of at most [max] characters at sentence, then comma, then word ends. */
    static List<String> chunks(String text, int max) {
        List<String> out = new ArrayList<>();
        for (String paragraph : PARAGRAPHS.split(text == null ? "" : text.trim())) {
            StringBuilder current = new StringBuilder();
            for (String sentence : SENTENCE_END.split(paragraph.trim())) {
                for (String piece : fit(sentence.trim(), max)) {
                    if (piece.isEmpty()) continue;
                    if (current.length() > 0 && current.length() + 1 + piece.length() > max) {
                        out.add(current.toString());
                        current.setLength(0);
                    }
                    if (current.length() > 0) current.append(' ');
                    current.append(piece);
                }
            }
            if (current.length() > 0) out.add(current.toString());
        }
        return out;
    }

    /** Breaks one sentence longer than [max] at commas, and a part still too long at spaces. */
    private static List<String> fit(String sentence, int max) {
        List<String> out = new ArrayList<>();
        if (sentence.length() <= max) {
            out.add(sentence);
            return out;
        }
        StringBuilder current = new StringBuilder();
        for (String part : sentence.split("(?<=,)\\s+")) {
            for (String word : part.length() <= max ? new String[] {part} : part.split("\\s+")) {
                String piece = word.length() <= max ? word : word.substring(0, max);
                if (current.length() > 0 && current.length() + 1 + piece.length() > max) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                if (current.length() > 0) current.append(' ');
                current.append(piece);
            }
        }
        if (current.length() > 0) out.add(current.toString());
        return out;
    }

    /** Maps the characters of [prepared] to model ids with [index], leaving out unknown ones. */
    static long[] ids(String prepared, short[] index) {
        long[] out = new long[prepared.length()];
        int used = 0;
        for (int i = 0; i < prepared.length(); i++) {
            char c = prepared.charAt(i);
            int id = c < index.length ? index[c] : -1;
            if (id >= 0) {
                out[used++] = id;
            }
        }
        return used == out.length ? out : java.util.Arrays.copyOf(out, used);
    }
}
