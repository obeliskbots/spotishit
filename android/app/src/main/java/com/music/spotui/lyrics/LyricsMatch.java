/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * The list of version words follows the matching rules of BitChord
 * (https://github.com/kushagrasinghx/BitChord, GPLv3, see NOTICE.md).
 */

package com.music.spotui.lyrics;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether a lyrics result found by title belongs to the same recording as the playing
 * track. A title such as "Song - Slowed" or "Song (Live)" names a recording whose timing differs
 * from "Song", so a name-based match must carry the same version words and a length within a
 * few seconds of the track. Words that only appear in the main title (for example "Funk" in a
 * song called "Flower Dance Funk") are not version words: only bracketed parts and parts after
 * " - " are read.
 */
public final class LyricsMatch {
    private LyricsMatch() { }

    /** Longest length difference, in milliseconds, accepted for a name-based match. */
    public static final long DURATION_TOLERANCE_MS = 3000;

    private static final Pattern VERSION = Pattern.compile(
            "\\b(live|remix(?:ed)?|mix|acoustic|unplugged|instrumental|karaoke|a ?cappella|acapella|demo|edit"
                    + "|version|cover|sped(?: up)?|speed(?: up)?|spedup|slowed|reverb|nightcore|lo ?fi|orchestral"
                    + "|extended|8d|bass ?boosted|phonk|hardtekk|hardstyle|daycore|chopped|screwed|piano|"
                    + "super slowed|ultra slowed|super sped|clean|intro|outro|session|vip|bootleg|flip|rework)\\b");
    private static final Pattern DECORATION = Pattern.compile("[(\\[]([^)\\]]*)[)\\]]");
    private static final Pattern FEATURING = Pattern.compile("(?:feat|ft|with)\\.?\\s.*?(?=$|[-,;])");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

    /**
     * The version words of a title, lower case and sorted. Featured artist credits and the
     * words "radio" and "original" do not count.
     */
    public static Set<String> versionTags(String title) {
        Set<String> tags = new TreeSet<>();
        if (title == null) return tags;
        String text = ACCENTS.matcher(Normalizer.normalize(title, Normalizer.Form.NFKD)).replaceAll("").toLowerCase(Locale.ROOT);
        StringBuilder decoration = new StringBuilder();
        Matcher brackets = DECORATION.matcher(text);
        while (brackets.find()) decoration.append(' ').append(brackets.group(1));
        String outside = DECORATION.matcher(text).replaceAll(" ");
        int dash = outside.indexOf(" - ");
        if (dash >= 0) decoration.append(' ').append(outside.substring(dash + 3));
        String words = NON_WORD.matcher(FEATURING.matcher(decoration).replaceAll(" ")).replaceAll(" ").trim();
        Matcher found = VERSION.matcher(words);
        while (found.find()) {
            String tag = found.group(1).replace(" ", "");
            if (tag.startsWith("speed") || tag.startsWith("sped")) tag = "sped";
            if (tag.equals("remixed")) tag = "remix";
            if (tag.equals("acappella") || tag.equals("acapella")) tag = "acappella";
            tags.add(tag);
        }
        return tags;
    }

    /** True when both titles carry the same version words. */
    public static boolean sameVersion(String theirs, String ours) {
        return versionTags(theirs).equals(versionTags(ours));
    }

    /**
     * True when a result of {@code theirsMs} can be the recording of {@code oursMs}. An unknown
     * length on either side is not accepted, because the name alone cannot tell the versions of
     * a song apart.
     */
    public static boolean sameLength(long theirsMs, long oursMs) {
        return theirsMs > 0 && oursMs > 0 && Math.abs(theirsMs - oursMs) <= DURATION_TOLERANCE_MS;
    }

    /** True when the title names a version with a changed tempo. */
    public static boolean tempoVersion(String title) {
        Set<String> tags = versionTags(title);
        return tags.contains("sped") || tags.contains("slowed") || tags.contains("nightcore") || tags.contains("daycore")
                || tags.contains("superslowed") || tags.contains("ultraslowed") || tags.contains("supersped");
    }
}
