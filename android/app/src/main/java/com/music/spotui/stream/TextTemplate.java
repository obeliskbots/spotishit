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

import java.util.regex.Pattern;

/**
 * A translated text with places for values, such as "Added {} songs to {}". It recognises the
 * English text with its values filled in, and writes the translation with the same values.
 */
final class TextTemplate {
    /** The place of a value in an English text. */
    static final String VALUE = "{}";

    /** Letters around the values from which an English text cannot be mistaken for a name. */
    private static final int DISTINCT_LETTERS = 12;
    /** Two values with fewer letters around them are joined by a word such as "of" or by none at all. */
    private static final int JOINING_LETTERS = 3;
    /** A number as the app writes it: "12", "1,204", "3:20", "80%" or, shortened, "66.7M". */
    private static final Pattern NUMBER = Pattern.compile("[0-9][0-9.,:×%+ -]*[KMB]?");

    /**
     * A plural or a unit after a value, as in "{} songs", "{} min" and "{}h". A sentence such as
     * "Autoplay similar songs" and a word such as "Deutsch" only end like one.
     */
    private static final Pattern COUNTED = Pattern.compile(" [a-z ]+s| ?[A-Za-z]{1,3}");
    private static final Pattern DIGIT = Pattern.compile("[0-9]");

    /** The English text around the values; there is one value between two neighbours. */
    private final String[] fixed;
    private final String translation;
    private final int letters;
    /** True for "{} songs", "{}h" and "{} of {}", which many other texts look like unless the values are numbers. */
    private final boolean numbersOnly;

    TextTemplate(String english, String translation) {
        this.fixed = english.split(Pattern.quote(VALUE), -1);
        this.translation = translation;
        int count = 0;
        for (String part : fixed) {
            for (int i = 0; i < part.length(); i++) if (Character.isLetter(part.charAt(i))) count++;
        }
        this.letters = count;
        boolean counted = fixed.length == 2 && fixed[0].isEmpty() && COUNTED.matcher(fixed[1]).matches();
        this.numbersOnly = counted || fixed.length > 2 && count < JOINING_LETTERS;
    }

    /** The number of letters around the values. Longer templates are tried first. */
    int letters() { return letters; }

    /** The values that turn the English text into {@code text}, or null when it is another text. */
    String[] match(String text) {
        int last = fixed.length - 1;
        if (!text.startsWith(fixed[0]) || !text.endsWith(fixed[last])) return null;
        String[] values = new String[last];
        int from = fixed[0].length(), end = text.length() - fixed[last].length();
        for (int i = 1; i <= last; i++) {
            // Every value has at least one character.
            int to = i == last ? end : text.indexOf(fixed[i], from + 1);
            if (to <= from || to > end) return null;
            values[i - 1] = text.substring(from, to);
            from = to + fixed[i].length();
        }
        if (numbersOnly) for (String value : values) if (!DIGIT.matcher(value).find()) return null;
        return values;
    }

    /**
     * True when a text that matched with {@code values} is certainly the app's own: the values are
     * numbers, or the words around them are too many to be a song title that happens to match.
     */
    boolean certain(String[] values) {
        if (letters >= DISTINCT_LETTERS) return true;
        for (String value : values) if (!NUMBER.matcher(value.trim()).matches()) return false;
        return true;
    }

    /** True when value {@code index} stands in quotation marks, which only names do. */
    boolean quoted(int index) {
        String before = fixed[index];
        return !before.isEmpty() && "“‘\"".indexOf(before.charAt(before.length() - 1)) >= 0;
    }

    /** The translation with {@code values} filled in. */
    String fill(String[] values) { return fill(translation, values); }

    /**
     * Fills {@code values} into {@code text}: "{}" takes the next value, "{0}", "{1}" and so on
     * take the value with that number, for languages that need another order.
     */
    static String fill(String text, String... values) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        int next = 0, from = 0;
        for (int open = text.indexOf('{'); open >= 0; open = text.indexOf('{', from)) {
            int close = open + 1, index = -1;
            if (close < text.length() && Character.isDigit(text.charAt(close))) {
                index = 0;
                while (close < text.length() && Character.isDigit(text.charAt(close))) {
                    index = index * 10 + (text.charAt(close++) - '0');
                }
            }
            boolean place = close < text.length() && text.charAt(close) == '}';
            if (place && index < 0) index = next++;
            if (place && index < values.length) {
                out.append(text, from, open).append(values[index]);
                from = close + 1;
            } else {
                out.append(text, from, open + 1);
                from = open + 1;
            }
        }
        return out.append(text, from, text.length()).toString();
    }
}
