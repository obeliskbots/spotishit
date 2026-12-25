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

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Matching and ranking for the search field on the Settings home. It holds no Android code so the
 * rules can be tested on the JVM.
 *
 * <p>Text is folded before it is compared: letters are lower-cased, accents are removed, a few
 * letters such as "ß" are spelled out, apostrophes are dropped and every other symbol separates
 * words. British and American spellings are treated as the same word ("colour" and "color").
 *
 * <p>Every query word must match one word of an entry's title, its keywords or its page path. A
 * word matches when it equals the entry word, starts it, appears inside it (three letters or more)
 * or differs from it by one typing mistake (four letters or more). Common filler words such as
 * "the" or "settings" are optional. Entries are ranked by how well each query word matched, with
 * extra weight for matches in the title, for a title whose every word the query names, for a title
 * that equals the query or starts with it as whole words, and for pages over single rows.
 */
public final class SettingsSearch {
    /** One searchable setting or page. All text is the English text the app passes to Lang. */
    public static final class Entry {
        /** The row or page name, exactly as the page shows it in English. */
        public final String title;

        /**
         * The pages that lead to the row, from the Settings home inwards; empty for a top-level
         * page.
         */
        public final String[] path;

        /** The id of the page to open, handled by the Settings screen. */
        public final String target;

        /**
         * The heading to point out on the opened page, or null when the entry is the page itself.
         */
        public final String row;

        /** Other words people use for this setting, separated by spaces. */
        public final String keywords;

        public Entry(String title, String[] path, String target, String row, String keywords) {
            this.title = title;
            this.path = path == null ? new String[0] : path;
            this.target = target;
            this.row = row;
            this.keywords = keywords == null ? "" : keywords;
        }

        /** The first page of the path, or the title for a top-level page. */
        public String root() {
            return path.length > 0 ? path[0] : title;
        }

        /** Whether the entry opens a whole page rather than pointing at one row on it. */
        public boolean page() {
            return row == null;
        }
    }

    /** Turns English text into the text the app shows in the current language. */
    public interface Translator {
        String apply(String english);
    }

    /**
     * One result: the entry, its score and the text to show, with the matched parts of the title.
     */
    public static final class Hit {
        public final Entry entry;
        public final int score;

        /** The title in the current language. */
        public final String title;

        /** The translated page path, joined with " › ", or an empty string for a top-level page. */
        public final String path;

        /** Start and end offsets in [title] of the matched parts, in pairs, sorted and merged. */
        public final int[] ranges;

        private Hit(Found found, int[] ranges) {
            entry = found.item.entry;
            score = found.score;
            title = found.item.title;
            path = found.item.path;
            this.ranges = ranges;
        }
    }

    /** The ranked results of one query and how many entries matched in total. */
    public static final class Results {
        public final List<Hit> hits;
        public final int total;

        Results(List<Hit> hits, int total) {
            this.hits = hits;
            this.total = total;
        }
    }

    /** Separator between the pages of a path. */
    public static final String PATH_SEPARATOR = " › ";

    /** Words that may appear in a query without having to match anything. */
    private static final List<String> OPTIONAL = Arrays.asList(
            "a", "an", "the", "and", "or", "of", "to", "in", "on", "at", "for", "my", "me", "i",
            "how", "do", "can", "where", "is", "it", "with", "setting", "settings", "option",
            "options");

    /**
     * Spelling pairs folded to one form, matched at the start of a word: British first, American
     * second.
     */
    private static final String[][] SPELLINGS = {
        {"colour", "color"},
        {"centre", "center"},
        {"grey", "gray"},
        {"favourite", "favorite"},
        {"behaviour", "behavior"},
        {"equalis", "equaliz"},
        {"levell", "level"},
        {"customis", "customiz"},
        {"personalis", "personaliz"},
        {"organis", "organiz"},
        {"optimis", "optimiz"},
        {"synchronis", "synchroniz"},
        {"normalis", "normaliz"},
        {"visualis", "visualiz"},
        {"recognis", "recogniz"},
        {"minimis", "minimiz"},
        {"maximis", "maximiz"},
        {"romanis", "romaniz"},
        {"catalogue", "catalog"}
    };

    // What a query word scores by the way it matches; see {@link #match}.
    static final int EXACT = 100;
    static final int PREFIX_BASE = 60;
    static final int PREFIX_SPAN = 30;
    static final int INSIDE = 45;
    static final int TYPO = 30;

    // What an entry gains on top of that: every query word is in the title, the query names every
    // word of the title, the title is the query, the title starts with it, the entry is a page.
    private static final int TITLE_ALL = 10;
    private static final int TITLE_COVER = 30;
    private static final int TITLE_EXACT = 200;
    private static final int TITLE_START = 40;
    private static final int PAGE = 8;

    /** What an entry loses for each page that leads to it. */
    private static final int DEPTH = 2;

    private SettingsSearch() {}

    /** Folded text and, for each folded character, the index of the character it came from. */
    static final class Folded {
        final String text;
        final int[] origin;

        Folded(String text, int[] origin) {
            this.text = text;
            this.origin = origin;
        }
    }

    /** A folded word: its comparison form and where it sits in the folded text. */
    static final class Word {
        final String text;
        final int start;
        final int end;

        Word(String text, int start, int end) {
            this.text = text;
            this.start = start;
            this.end = end;
        }
    }

    /**
     * Folds [value] for comparison. Hyphens separate words when [joinHyphens] is false and are
     * dropped when it is true, so "Wi-Fi" can be found as "wi fi" and as "wifi".
     */
    static Folded fold(String value, boolean joinHyphens) {
        if (value == null) value = "";
        StringBuilder out = new StringBuilder(value.length());
        List<Integer> origin = new ArrayList<>(value.length());
        boolean separated = true;
        int width;
        for (int i = 0; i < value.length(); i += width) {
            int point = value.codePointAt(i);
            width = Character.charCount(point);
            String piece = foldPoint(point, joinHyphens);
            if (piece == null) {
                // At most one space in a row, and none at the start.
                if (separated) continue;
                piece = " ";
                separated = true;
            } else if (!piece.isEmpty()) {
                separated = false;
            }
            out.append(piece);
            for (int k = 0; k < piece.length(); k++) {
                origin.add(i);
            }
        }
        int length = out.length();
        if (length > 0 && out.charAt(length - 1) == ' ') {
            out.setLength(length - 1);
            origin.remove(length - 1);
        }
        int[] places = new int[origin.size()];
        for (int i = 0; i < places.length; i++) {
            places[i] = origin.get(i);
        }
        return new Folded(out.toString(), places);
    }

    /**
     * The folded form of one character: letters and digits, an empty string to drop it, or null for
     * a separator.
     */
    private static String foldPoint(int point, boolean joinHyphens) {
        return switch (point) {
            case '\'', '’', 'ʼ', '‘' -> "";
            case '-', '‐', '‑' -> joinHyphens ? "" : null;
            case 'ß' -> "ss";
            case 'æ', 'Æ' -> "ae";
            case 'œ', 'Œ' -> "oe";
            case 'ø', 'Ø' -> "o";
            case 'đ', 'Đ' -> "d";
            case 'ł', 'Ł' -> "l";
            case 'þ', 'Þ' -> "th";
            case 'ı' -> "i";
            default -> {
                if (Character.isLetterOrDigit(point)) yield withoutMarks(point);
                yield isMark(point) ? "" : null;
            }
        };
    }

    /** A letter in lower case without its accents. */
    private static String withoutMarks(int point) {
        String decomposed =
                Normalizer.normalize(new String(Character.toChars(point)), Normalizer.Form.NFD);
        StringBuilder kept = new StringBuilder(decomposed.length());
        int part;
        for (int i = 0; i < decomposed.length(); i += Character.charCount(part)) {
            part = decomposed.codePointAt(i);
            if (!isMark(part)) kept.appendCodePoint(Character.toLowerCase(part));
        }
        return kept.toString();
    }

    /** Whether a character only changes the letter before it, as an accent does. */
    private static boolean isMark(int point) {
        int type = Character.getType(point);
        return type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }

    /** The folded words of [value] joined by single spaces, for whole-text comparisons. */
    static String key(String value) {
        return key(value, false);
    }

    /** Like {@link #key(String)}; with [joinHyphens], "Wi-Fi" becomes "wifi" instead of "wi fi". */
    static String key(String value, boolean joinHyphens) {
        StringBuilder out = new StringBuilder();
        for (Word word : words(fold(value, joinHyphens))) {
            if (out.length() > 0) out.append(' ');
            out.append(word.text);
        }
        return out.toString();
    }

    /**
     * Whether [token] is written in a script that does not put spaces between words, such as
     * Chinese, Japanese, Korean or Thai. Such a token is looked for anywhere inside a word.
     */
    static boolean dense(String token) {
        int point;
        for (int i = 0; i < token.length(); i += Character.charCount(point)) {
            point = token.codePointAt(i);
            if (hasNoSpaces(point)) return true;
        }
        return false;
    }

    private static boolean hasNoSpaces(int point) {
        return switch (Character.UnicodeScript.of(point)) {
            case HAN, HIRAGANA, KATAKANA, HANGUL, THAI, LAO, KHMER, MYANMAR -> true;
            default -> false;
        };
    }

    /**
     * Rewrites a folded word to its American spelling when it starts with a known British spelling.
     */
    static String spelling(String word) {
        for (String[] pair : SPELLINGS) {
            if (word.startsWith(pair[0])) return pair[1] + word.substring(pair[0].length());
        }
        return word;
    }

    /** Splits folded text into its words, with their positions. */
    static List<Word> words(Folded folded) {
        List<Word> out = new ArrayList<>();
        String text = folded.text;
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i < text.length() && text.charAt(i) != ' ') continue;
            if (i > start) out.add(new Word(spelling(text.substring(start, i)), start, i));
            start = i + 1;
        }
        return out;
    }

    /**
     * The words of [value] with hyphens as separators, plus the joined form of hyphenated words.
     */
    static List<Word> searchWords(String value) {
        List<Word> out = words(fold(value, false));
        for (Word joined : words(fold(value, true))) {
            // Joined words carry no position; they are matched but never highlighted.
            if (!contains(out, joined.text)) out.add(new Word(joined.text, -1, -1));
        }
        return out;
    }

    private static boolean contains(List<Word> words, String text) {
        for (Word word : words) {
            if (word.text.equals(text)) return true;
        }
        return false;
    }

    /** Whether [word] is one of the optional filler words. */
    private static boolean optional(String word) {
        return OPTIONAL.contains(word);
    }

    /**
     * How well query word [token] matches the folded word [word]: EXACT for the same word, between
     * PREFIX_BASE and PREFIX_BASE + PREFIX_SPAN when it starts the word (more when it covers more
     * of it), INSIDE when it appears later in the word (three letters or more, or any length in a
     * script without spaces), TYPO for one typing mistake (two for words of eight letters or more),
     * and 0 otherwise.
     */
    static int match(String token, String word) {
        if (token.isEmpty() || word.isEmpty()) return 0;
        if (word.equals(token)) return EXACT;
        if (word.startsWith(token)) {
            return PREFIX_BASE + PREFIX_SPAN * token.length() / word.length();
        }
        if ((token.length() >= 3 || dense(token)) && word.contains(token)) return INSIDE;
        return mistyped(token, word) ? TYPO : 0;
    }

    /** Whether [token] is [word], or its beginning, with a typing mistake. */
    private static boolean mistyped(String token, String word) {
        if (token.length() < 4 || word.length() < 3) return false;
        int allowed = token.length() >= 8 ? 2 : 1;
        if (edits(token, word, allowed) <= allowed) return true;
        return word.length() > token.length()
                && edits(token, word.substring(0, token.length()), allowed) <= allowed;
    }

    /**
     * The number of single-letter insertions, deletions, substitutions and swaps of neighbouring
     * letters that turn [a] into [b], or [limit] + 1 when it is more than [limit].
     */
    static int edits(String a, String b, int limit) {
        int rows = a.length();
        int columns = b.length();
        if (Math.abs(rows - columns) > limit) return limit + 1;
        // The place [i][j] holds the edits between the first i letters of a and j letters of b.
        int[][] edits = new int[rows + 1][columns + 1];
        for (int i = 0; i <= rows; i++) edits[i][0] = i;
        for (int j = 0; j <= columns; j++) edits[0][j] = j;
        for (int i = 1; i <= rows; i++) {
            int best = Integer.MAX_VALUE;
            for (int j = 1; j <= columns; j++) {
                int inserted = Math.min(edits[i - 1][j], edits[i][j - 1]) + 1;
                int replaced = edits[i - 1][j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                int value = Math.min(inserted, replaced);
                if (isSwap(a, i, b, j)) value = Math.min(value, edits[i - 2][j - 2] + 1);
                edits[i][j] = value;
                best = Math.min(best, value);
            }
            if (best > limit) return limit + 1;
        }
        return Math.min(edits[rows][columns], limit + 1);
    }

    /** Whether the two letters before [i] in [a] stand before [j] in [b] the other way round. */
    private static boolean isSwap(String a, int i, String b, int j) {
        return i > 1
                && j > 1
                && a.charAt(i - 1) == b.charAt(j - 2)
                && a.charAt(i - 2) == b.charAt(j - 1);
    }

    /** The query split into folded words, in order, with duplicates removed. */
    private static List<String> tokens(String query) {
        List<String> out = new ArrayList<>();
        for (Word word : words(fold(query, false))) {
            if (!out.contains(word.text)) out.add(word.text);
        }
        return out;
    }

    /** An entry with its folded words, prepared once when the index is built. */
    private static final class Item {
        final Entry entry;

        /** The title and the path as they are shown. */
        final String title;

        final String path;

        /** The title as it is shown, folded, for the places of the matched parts. */
        final Folded foldedTitle;

        final List<Word> shownWords;

        // The words to match, in the language of the app and in English.
        final List<Word> titleWords;
        final List<Word> keywordWords;
        final List<Word> pathWords = new ArrayList<>();

        /** The words of the title for each language, for {@link #TITLE_COVER}. */
        final List<List<Word>> titles = new ArrayList<>();

        /** The title in every form that a query can be equal to. */
        final List<String> titleKeys = new ArrayList<>();

        Item(Entry entry, Translator translator) {
            this.entry = entry;
            title = translate(translator, entry.title);
            foldedTitle = fold(title, false);
            shownWords = words(foldedTitle);
            titles.add(shownWords);
            titleWords = searchWords(title);
            if (!title.equals(entry.title)) {
                titles.add(words(fold(entry.title, false)));
                titleWords.addAll(searchWords(entry.title));
            }
            for (String name : new String[] {title, entry.title}) {
                addTitleKey(key(name, false));
                addTitleKey(key(name, true));
            }
            keywordWords = searchWords(entry.keywords);
            path = addPath(translator);
        }

        private void addTitleKey(String key) {
            if (!titleKeys.contains(key)) titleKeys.add(key);
        }

        private String addPath(Translator translator) {
            List<String> shown = new ArrayList<>();
            for (String step : entry.path) {
                String page = translate(translator, step);
                shown.add(page);
                pathWords.addAll(searchWords(page));
                if (!page.equals(step)) pathWords.addAll(searchWords(step));
            }
            return String.join(PATH_SEPARATOR, shown);
        }

        private static String translate(Translator translator, String english) {
            if (translator == null) return english;
            try {
                String out = translator.apply(english);
                return out == null || out.isEmpty() ? english : out;
            } catch (RuntimeException error) {
                return english;
            }
        }
    }

    /** The words of a query. When it holds nothing but filler words, they are the required ones. */
    private static final class Query {
        final List<String> all;
        final List<String> required = new ArrayList<>();
        final List<String> fillers = new ArrayList<>();

        /** The whole query, for comparisons with a whole title. */
        final String key;

        Query(String text) {
            all = tokens(text);
            key = key(text);
            for (String token : all) {
                (optional(token) ? fillers : required).add(token);
            }
            if (required.isEmpty()) {
                required.addAll(fillers);
                fillers.clear();
            }
        }
    }

    /** An entry that matches the query. */
    private static final class Found {
        final Item item;
        final int score;

        Found(Item item, int score) {
            this.item = item;
            this.score = score;
        }
    }

    /** The searchable entries, folded once, and the query function. */
    public static final class Index {
        private final List<Item> items = new ArrayList<>();

        /** Prepares [entries] for searching; [translator] may be null for English only. */
        public Index(List<Entry> entries, Translator translator) {
            for (Entry entry : entries) {
                items.add(new Item(entry, translator));
            }
        }

        /** The entries that match [query], best first, at most [limit] of them. */
        public Results search(String query, int limit) {
            Query wanted = new Query(query);
            List<Found> found = new ArrayList<>();
            if (!wanted.required.isEmpty()) {
                for (Item item : items) {
                    int score = score(item, wanted);
                    if (score > 0) found.add(new Found(item, score));
                }
            }
            // Entries with the same score keep the order of the index.
            found.sort((a, b) -> Integer.compare(b.score, a.score));
            List<Hit> hits = new ArrayList<>();
            for (int i = 0; i < Math.min(limit, found.size()); i++) {
                hits.add(new Hit(found.get(i), ranges(found.get(i).item, wanted.all)));
            }
            return new Results(hits, found.size());
        }
    }

    /** The score of [item] for the query, or 0 when a required word matches nothing. */
    private static int score(Item item, Query query) {
        int total = 0;
        boolean allInTitle = true;
        for (String token : query.required) {
            int title = best(token, item.titleWords);
            int path = best(token, item.pathWords) / 2;
            int value = Math.max(title, Math.max(best(token, item.keywordWords), path));
            if (value == 0) return 0;
            if (title < PREFIX_BASE) allInTitle = false;
            total += value;
        }
        for (String token : query.fillers) {
            int value = Math.max(best(token, item.titleWords), best(token, item.keywordWords));
            total += value * 3 / 10;
        }
        if (allInTitle) total += TITLE_ALL;
        if (namesWholeTitle(item, query)) total += TITLE_COVER;
        total += wholeTitleBonus(item, query);
        if (item.entry.page()) total += PAGE;
        total -= DEPTH * item.entry.path.length;
        return Math.max(1, total);
    }

    /** The best score of [token] against [words]. */
    private static int best(String token, List<Word> words) {
        int best = 0;
        for (Word word : words) {
            best = Math.max(best, match(token, word.text));
        }
        return best;
    }

    private static int wholeTitleBonus(Item item, Query query) {
        for (String title : item.titleKeys) {
            if (title.equals(query.key)) return TITLE_EXACT;
            // Only whole words count, so "dark" does not lift "Darken the background" above a
            // synonym.
            if (!query.key.isEmpty() && title.startsWith(query.key + " ")) return TITLE_START;
        }
        return 0;
    }

    /**
     * Whether the query names every word of the title, so a short title that the query spells out
     * in full, even with a typo, comes before a longer title that only shares a word with it.
     */
    private static boolean namesWholeTitle(Item item, Query query) {
        for (List<Word> title : item.titles) {
            if (namesAll(title, query.all)) return true;
        }
        return false;
    }

    private static boolean namesAll(List<Word> title, List<String> tokens) {
        boolean any = false;
        for (Word word : title) {
            if (optional(word.text)) continue;
            if (!names(word, tokens)) return false;
            any = true;
        }
        return any;
    }

    private static boolean names(Word word, List<String> tokens) {
        for (String token : tokens) {
            if (match(token, word.text) > 0) return true;
        }
        return false;
    }

    /** The parts of the shown title that the query words matched, as merged offset pairs. */
    private static int[] ranges(Item item, List<String> tokens) {
        List<int[]> found = new ArrayList<>();
        for (String token : tokens) {
            for (Word word : item.shownWords) {
                int[] part = matchedPart(token, word);
                if (part == null) continue;
                int[] origin = item.foldedTitle.origin;
                found.add(new int[] {origin[part[0]], origin[part[1] - 1] + 1});
            }
        }
        found.sort((a, b) -> Integer.compare(a[0], b[0]));
        List<int[]> merged = new ArrayList<>();
        for (int[] range : found) {
            int[] last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last != null && range[0] <= last[1]) {
                last[1] = Math.max(last[1], range[1]);
            } else {
                merged.add(range);
            }
        }
        int[] out = new int[merged.size() * 2];
        for (int i = 0; i < merged.size(); i++) {
            out[2 * i] = merged.get(i)[0];
            out[2 * i + 1] = merged.get(i)[1];
        }
        return out;
    }

    /** Start and end in the folded title of what [token] matches of [word], or null. */
    private static int[] matchedPart(String token, Word word) {
        int how = match(token, word.text);
        if (how == 0 || word.start < 0) return null;
        if (how >= PREFIX_BASE && how < EXACT) {
            return new int[] {word.start, Math.min(word.end, word.start + token.length())};
        }
        // The comparison form can differ in length from the shown word; the whole word is marked
        // then.
        if (how == INSIDE && word.text.length() == word.end - word.start) {
            int start = word.start + word.text.indexOf(token);
            return new int[] {start, start + token.length()};
        }
        return new int[] {word.start, word.end};
    }
}
