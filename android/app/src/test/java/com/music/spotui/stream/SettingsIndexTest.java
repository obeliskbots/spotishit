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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.Test;

/**
 * Checks the Settings search catalogue against the app: the words people type find the expected
 * settings, every target is opened by SettingsHome, and every title and page name still appears in
 * the app's sources, so a renamed row fails here instead of silently dropping out of search.
 */
public class SettingsIndexTest {

    private static final SettingsSearch.Index INDEX = new SettingsSearch.Index(SettingsIndex.entries(), english -> english);

    private static List<String> titles(String query, int count) {
        List<String> out = new ArrayList<>();
        for (SettingsSearch.Hit hit : INDEX.search(query, count).hits) out.add(hit.entry.title);
        return out;
    }

    private static void assertFirst(String query, String title) {
        List<String> found = titles(query, 5);
        assertFalse("nothing found for \"" + query + "\"", found.isEmpty());
        assertEquals("first result for \"" + query + "\", got " + found, title, found.get(0));
    }

    private static void assertNear(String query, String title, int within) {
        List<String> found = titles(query, within);
        assertTrue("\"" + title + "\" not in the first " + within + " results for \"" + query + "\", got " + found,
                found.contains(title));
    }

    @Test
    public void commonWordsFindTheirSettings() {
        assertFirst("dark", "Pure black");
        assertFirst("dark mode", "Pure black");
        assertFirst("font", "Font");
        assertFirst("designs", "Designs");
        assertFirst("eq", "Equalizer");
        assertFirst("equaliser", "Equalizer");
        assertFirst("equalizer", "Equalizer");
        assertFirst("snow", "Customize");
        assertFirst("christmas", "Customize");
        assertFirst("language", "Language");
        assertFirst("crossfade", "Crossfade");
        assertNear("lyrics", "Show lyrics", 3);
        assertFirst("widget", "Widgets");
        assertFirst("theme", "Customize");
        assertFirst("colours", "Colours");
        assertFirst("colors", "Colours");
        assertFirst("skip silence", "Skip silence");
        assertFirst("wifi", "Wi-Fi quality");
        assertFirst("lock screen", "Lock screen");
        assertFirst("speed", "Speed and pitch");
        assertFirst("backup", "Backup and restore");
        assertFirst("cache", "Cache songs on this phone");
        assertFirst("background use", "Background use");
        assertNear("permission", "Background use", 3);
        assertNear("permission", "Notifications", 3);
        assertFirst("notifications", "Notifications");
        assertNear("cache", "Storage", 3);
        assertNear("storage", "Storage limit", 3);
        assertNear("bass", "Bass boost", 4);
        assertNear("deutsch", "Language", 1);
    }

    @Test
    public void typosAndSpellingStillFindTheSetting() {
        assertFirst("equalzer", "Equalizer");
        assertFirst("crosfade", "Crossfade");
        assertFirst("normalize", "Volume levelling");
        assertNear("favorites", "Keep favourites whole on Wi-Fi", 3);
    }

    @Test
    public void everyEntryOpensAKnownTarget() {
        Set<String> targets = new HashSet<>(Arrays.asList(SettingsIndex.TARGETS));
        for (SettingsSearch.Entry entry : SettingsIndex.entries()) {
            assertTrue("unknown target " + entry.target + " for " + entry.title, targets.contains(entry.target));
        }
    }

    @Test
    public void everyTargetIsListedAndOpenedBySettingsHome() throws Exception {
        String home = read(new File(sources(), "com/music/spotui/stream/SettingsHome.java"));
        Set<String> listed = new HashSet<>(Arrays.asList(SettingsIndex.TARGETS));
        int constants = 0;
        for (Field field : SettingsIndex.class.getDeclaredFields()) {
            int mods = field.getModifiers();
            if (!Modifier.isPublic(mods) || !Modifier.isStatic(mods) || field.getType() != String.class) continue;
            constants++;
            String value = (String) field.get(null);
            assertTrue("target " + field.getName() + " is missing from TARGETS", listed.contains(value));
            assertTrue("SettingsHome does not open SettingsIndex." + field.getName(),
                    Pattern.compile("case [^:>]*\\bSettingsIndex\\." + field.getName() + "\\b").matcher(home).find());
        }
        assertEquals("TARGETS holds a value that is not a target constant", constants, listed.size());
        assertEquals("TARGETS holds a duplicate", SettingsIndex.TARGETS.length, listed.size());
    }

    @Test
    public void titlesAndPageNamesAppearInTheAppSources() throws IOException {
        StringBuilder all = new StringBuilder();
        collect(sources(), all);
        String text = all.toString();
        Set<String> missing = new java.util.TreeSet<>();
        for (SettingsSearch.Entry entry : SettingsIndex.entries()) {
            if (!text.contains('"' + entry.title + '"')) missing.add(entry.title);
            for (String part : entry.path) if (!text.contains('"' + part + '"')) missing.add(part);
        }
        for (String word : SettingsIndex.SUGGESTIONS) if (titles(word, 1).isEmpty()) missing.add("suggestion " + word);
        if (!missing.isEmpty()) fail("not found as a string in the app sources (renamed?): " + missing);
    }

    @Test
    public void entriesAreUnique() {
        Set<String> seen = new HashSet<>();
        for (SettingsSearch.Entry entry : SettingsIndex.entries()) {
            String key = String.join(SettingsSearch.PATH_SEPARATOR, entry.path) + SettingsSearch.PATH_SEPARATOR + entry.title;
            assertTrue("listed twice: " + key, seen.add(key));
        }
    }

    /** The app's main source folder; tests run from the module folder, but a run from the project root also works. */
    private static File sources() {
        for (String path : new String[] {"src/main/java", "app/src/main/java", "android/app/src/main/java"}) {
            File dir = new File(path);
            if (new File(dir, "com/music/spotui/stream/SettingsHome.java").isFile()) return dir;
        }
        throw new AssertionError("app sources not found from " + new File("").getAbsolutePath());
    }

    private static void collect(File dir, StringBuilder out) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (file.isDirectory()) {
                collect(file, out);
            } else if ((file.getName().endsWith(".java") || file.getName().endsWith(".kt"))
                    && !file.getName().equals("SettingsIndex.java")) {
                out.append(read(file)).append('\n');
            }
        }
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
