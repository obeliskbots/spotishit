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

package com.music.spotui.lyrics;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Reads and writes synced lyrics as TTML and LRC files.
 *
 * <p>Lyrics are JSON as all sources of the app use it: a "mode" ("Syllable", "Line" or "Static")
 * and "lines", each with its text, its start and end in milliseconds, the times of its words, and
 * its backing vocals as further groups of the same form.
 */
public final class TtmlLyrics {
    public static final int MAX_CHARS = 4 * 1024 * 1024;
    private static final Pattern LRC_TIME =
            Pattern.compile("\\[(\\d{1,3}):(\\d{1,2}(?:[.:]\\d{1,3})?)\\]");

    /** A backing vocal on a row of its own, under the line it answers. */
    private static final Pattern LRC_BACKGROUND =
            Pattern.compile("^\\s*\\[bg:(.*)\\]\\s*$", Pattern.CASE_INSENSITIVE);

    private static final Pattern LRC_WORD =
            Pattern.compile("<(\\d{1,3}):(\\d{1,2}(?:\\.\\d{1,3})?)>");
    private static final Pattern TRACK = Pattern.compile("^[A-Za-z0-9]{22}$");

    private TtmlLyrics() {}

    /** Lyrics from a TTML file, and what the file says about the song they belong to. */
    public static final class Parsed {
        public final JSONObject data;
        public final Set<String> spotifyIds;
        public final long declaredDuration;
        public final long lastEnd;
        public final int lines;

        Parsed(
                JSONObject data, Set<String> spotifyIds, long declaredDuration, long lastEnd,
                int lines) {
            this.data = data;
            this.spotifyIds = spotifyIds;
            this.declaredDuration = declaredDuration;
            this.lastEnd = lastEnd;
            this.lines = lines;
        }
    }

    /**
     * Reads {@code xml} and refuses it when it belongs to another track than {@code id} or to
     * another length.
     */
    public static Parsed verify(String id, long duration, String xml) throws IOException {
        Parsed parsed;
        try {
            parsed = parse(xml);
        } catch (IOException error) {
            throw error;
        } catch (Exception error) {
            throw new IOException("This file isn't valid TTML");
        }
        if (!parsed.spotifyIds.isEmpty() && !parsed.spotifyIds.contains(id)) {
            throw new IOException(
                    "This TTML is tagged for a different Spotify track ("
                            + parsed.spotifyIds.iterator().next()
                            + ").");
        }
        if (duration > 0
                && parsed.declaredDuration > 0
                && Math.abs(parsed.declaredDuration - duration) > 2500) {
            throw new IOException(
                    "This TTML is timed for a "
                            + minutes(parsed.declaredDuration)
                            + " song, but this track is "
                            + minutes(duration)
                            + ".");
        }
        if (duration > 0 && parsed.lastEnd > duration + 2500) {
            throw new IOException(
                    "These lyrics run to "
                            + minutes(parsed.lastEnd)
                            + ", past the end of this "
                            + minutes(duration)
                            + " track.");
        }
        return parsed;
    }

    /** {@code ms} as minutes and seconds, such as 3:05. */
    static String minutes(long ms) {
        return String.format(Locale.ROOT, "%d:%02d", ms / 60000, ms / 1000 % 60);
    }

    /** Reads a TTML file. The message of an exception is shown to the listener. */
    public static Parsed parse(String xml) throws Exception {
        Element root = root(xml);
        Element body = first(root, "body");
        if (body == null) throw new IOException("This TTML has no lyrics body");
        Lines lines = new Lines(root, body);
        for (Element paragraph : descendants(body, "p")) lines.add(paragraph);
        if (lines.json.length() == 0) throw new IOException("This TTML has no lyric lines");

        String timing = attr(root, "timing").toLowerCase(Locale.ROOT);
        String mode = "none".equals(timing) || !lines.anyLine
                ? "Static"
                : lines.anyWords ? "Syllable" : "Line";
        if (!mode.equals("Syllable")) removeTimes(lines.json, mode.equals("Static"));
        JSONObject data = new JSONObject()
                .put("mode", mode)
                .put("source", "Your TTML")
                .put("provider", "ttml")
                .put("lines", lines.json);
        if (!lines.translationLang.isEmpty()) data.put("translationLang", lines.translationLang);
        long declaredDuration = time(attr(body, "dur"));
        long lastEnd = mode.equals("Static") ? 0 : lines.lastEnd;
        return new Parsed(data, spotifyIds(root), declaredDuration, lastEnd, lines.json.length());
    }

    private static Element root(String xml) throws Exception {
        if (xml == null) throw new IOException("Empty TTML file");
        if (xml.length() > MAX_CHARS) throw new IOException("TTML file is too large");
        String text = xml.startsWith("\ufeff") ? xml.substring(1) : xml;
        String upper = text.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) {
            throw new IOException("TTML files with a document type are not supported");
        }
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        try {
            factory.setExpandEntityReferences(false);
        } catch (Throwable ignored) {
        }
        DocumentBuilder builder = factory.newDocumentBuilder();
        Document document;
        try {
            document = builder.parse(new InputSource(new StringReader(text)));
        } catch (Exception error) {
            throw new IOException("This file isn't valid TTML");
        }
        Element root = document.getDocumentElement();
        if (root == null || !"tt".equals(local(root))) {
            throw new IOException("This file isn't TTML");
        }
        return root;
    }

    /** The ids of the tracks that the file says it belongs to. */
    private static Set<String> spotifyIds(Element root) {
        Set<String> ids = new LinkedHashSet<>();
        for (Element meta : descendants(root, "meta")) {
            String key = attr(meta, "key");
            if (key.equalsIgnoreCase("spotifyId") || key.equalsIgnoreCase("spotify_id")) {
                for (String part : attr(meta, "value").split("[,;\\s]+")) {
                    if (TRACK.matcher(part).matches()) ids.add(part);
                }
            }
        }
        return ids;
    }

    /**
     * Takes the times of words out of {@code lines}, and those of the lines as well when {@code
     * all}.
     */
    private static void removeTimes(JSONArray lines, boolean all) throws Exception {
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.getJSONObject(i);
            line.put("words", new JSONArray());
            if (all) line.put("start", -1).put("end", -1);
            JSONArray background = line.optJSONArray("background");
            if (background == null) continue;
            for (int part = 0; part < background.length(); part++) {
                background.getJSONObject(part).put("words", new JSONArray());
            }
        }
    }

    /** The lines of a file while its paragraphs are read. */
    private static final class Lines {
        final JSONArray json = new JSONArray();

        /** Whether any word, and any line, has a time. */
        boolean anyWords;

        boolean anyLine;
        long lastEnd;
        String translationLang = "";

        /** The singers of the file: single ones in their order, and groups. */
        private final List<String> people = new ArrayList<>();

        private final Set<String> groups = new LinkedHashSet<>();

        /** Translations in the head of the file, by the key of the paragraph they belong to. */
        private final Map<String, String> headTranslations = new HashMap<>();

        Lines(Element root, Element body) {
            for (Element agent : descendants(root, "agent")) {
                String id = attr(agent, "id");
                if (id.isEmpty()) continue;
                if ("group".equalsIgnoreCase(attr(agent, "type"))) {
                    groups.add(id);
                } else {
                    people.add(id);
                }
            }
            readHeadTranslations(root, body);
        }

        /**
         * Apple-style files keep translations in the head. The first language with texts is used.
         */
        private void readHeadTranslations(Element root, Element body) {
            for (Element block : descendants(root, "translation")) {
                if (isInside(block, body)) continue;
                for (Element entry : descendants(block, "text")) {
                    String key = attr(entry, "for");
                    String value = plainText(entry).trim();
                    if (!key.isEmpty() && !value.isEmpty()) headTranslations.put(key, value);
                }
                if (!headTranslations.isEmpty()) {
                    translationLang = attr(block, "lang");
                    return;
                }
            }
        }

        void add(Element paragraph) throws Exception {
            Group lead = new Group();
            List<Group> backgrounds = new ArrayList<>();
            collect(paragraph, lead, backgrounds);
            if (lead.text.toString().trim().isEmpty()) return;
            long start = time(attr(paragraph, "begin"));
            long end = time(attr(paragraph, "end"));
            if (start < 0) start = lead.firstStart(start);
            if (end < 0) end = lead.lastEnd(end);
            if (start >= 0) anyLine = true;
            if (lead.words.length() > 0) anyWords = true;

            JSONObject line = lead.json(start, Math.max(start, end));
            line.put("opposite", isOpposite(attr(paragraph, "agent")));
            String translation = lead.translation.toString().trim();
            if (translation.isEmpty()) {
                translation = headTranslations.getOrDefault(attr(paragraph, "key"), "");
            }
            if (!translation.isEmpty()) line.put("translation", translation);
            if (translationLang.isEmpty()) translationLang = lead.translationLang;
            JSONArray background = background(backgrounds, start, end);
            if (background.length() > 0) line.put("background", background);
            lastEnd = Math.max(lastEnd, end);
            json.put(line);
        }

        /** Whether the line stands on the other side, as those of every second singer do. */
        private boolean isOpposite(String agent) {
            int index = people.indexOf(agent);
            return !agent.isEmpty() && !groups.contains(agent) && index > 0 && index % 2 == 1;
        }

        /** The backing vocals of a line, which last as long as the line when they have no times. */
        private JSONArray background(List<Group> parts, long lineStart, long lineEnd)
                throws Exception {
            JSONArray background = new JSONArray();
            for (Group part : parts) {
                if (part.text.toString().trim().isEmpty()) continue;
                long start = part.firstStart(lineStart);
                long end = part.lastEnd(lineEnd);
                background.put(part.json(start, Math.max(start, end)));
                lastEnd = Math.max(lastEnd, end);
            }
            return background;
        }
    }

    /** A line, or a backing vocal of it, while its texts are read. */
    private static final class Group {
        final StringBuilder text = new StringBuilder();
        final JSONArray words = new JSONArray();

        /** The translation of this line carried by the file, if any. */
        final StringBuilder translation = new StringBuilder();

        String translationLang = "";

        /** Whether a space stands before the next text. */
        boolean space;

        /** When the first word starts, or {@code otherwise} without words. */
        long firstStart(long otherwise) throws Exception {
            return words.length() > 0 ? words.getJSONObject(0).optLong("start") : otherwise;
        }

        /** When the last word ends, or {@code otherwise} without words. */
        long lastEnd(long otherwise) throws Exception {
            return words.length() > 0
                    ? words.getJSONObject(words.length() - 1).optLong("end")
                    : otherwise;
        }

        /** Adds a text without times. */
        void plain(String value) {
            if (value.trim().isEmpty()) {
                if (!value.isEmpty() && text.length() > 0) space = true;
                return;
            }
            if ((space || Character.isWhitespace(value.charAt(0))) && text.length() > 0) {
                text.append(' ');
            }
            text.append(value.trim());
            space = Character.isWhitespace(value.charAt(value.length() - 1));
        }

        /** Adds a text that is sung from {@code start} to {@code end}. */
        void word(String value, long start, long end) throws Exception {
            if (value.trim().isEmpty()) {
                if (!value.isEmpty() && text.length() > 0) space = true;
                return;
            }
            if ((space || Character.isWhitespace(value.charAt(0))) && text.length() > 0) {
                text.append(' ');
            }
            int from = text.length();
            text.append(value.trim());
            int to = text.length();
            words.put(
                    new JSONObject()
                            .put("from", from)
                            .put("to", to)
                            .put("romanFrom", from)
                            .put("romanTo", to)
                            .put("start", start)
                            .put("end", Math.max(start, end)));
            space = Character.isWhitespace(value.charAt(value.length() - 1));
        }

        JSONObject json(long start, long end) throws Exception {
            String value = text.toString();
            return new JSONObject()
                    .put("text", value)
                    .put("roman", value)
                    .put("start", start)
                    .put("end", end)
                    .put("words", words);
        }
    }

    /**
     * Reads the texts inside {@code container} into {@code lead}, and backing vocals into {@code
     * backgrounds}. Romanized texts are left out, since the app writes its own.
     */
    private static void collect(Element container, Group lead, List<Group> backgrounds)
            throws Exception {
        NodeList children = container.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.TEXT_NODE
                    || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                lead.plain(node.getNodeValue());
                continue;
            }
            if (node.getNodeType() != Node.ELEMENT_NODE) continue;
            Element element = (Element) node;
            String role = attr(element, "role").toLowerCase(Locale.ROOT);
            if (role.startsWith("x-translation")) {
                String value = plainText(element).trim();
                if (!value.isEmpty() && lead.translation.length() == 0) {
                    lead.translation.append(value);
                    lead.translationLang = attr(element, "lang");
                }
                continue;
            }
            if (role.startsWith("x-roman") || role.startsWith("x-transliteration")) continue;
            if (role.equals("x-bg")) {
                Group group = new Group();
                collect(element, group, backgrounds);
                backgrounds.add(group);
                continue;
            }
            long begin = time(attr(element, "begin"));
            if (begin >= 0 && !hasElementChildren(element)) {
                lead.word(element.getTextContent(), begin, time(attr(element, "end")));
            } else {
                collect(element, lead, backgrounds);
            }
        }
    }

    /** The text of {@code element} without its backing-vocal spans. */
    private static String plainText(Element element) {
        StringBuilder out = new StringBuilder();
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.TEXT_NODE
                    || node.getNodeType() == Node.CDATA_SECTION_NODE) {
                out.append(node.getNodeValue());
            } else if (node instanceof Element
                    && !"x-bg".equalsIgnoreCase(attr((Element) node, "role"))) {
                out.append(plainText((Element) node));
            }
        }
        return out.toString().replaceAll("\\s+", " ");
    }

    private static boolean isInside(Node node, Node ancestor) {
        for (Node parent = node.getParentNode(); parent != null; parent = parent.getParentNode()) {
            if (parent == ancestor) return true;
        }
        return false;
    }

    private static boolean hasElementChildren(Element element) {
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() == Node.ELEMENT_NODE) return true;
        }
        return false;
    }

    /** The name of {@code node} without the prefix of its namespace. */
    static String local(Node node) {
        String name = node.getLocalName();
        if (name == null) name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    /** The attribute {@code name} in any namespace, or an empty string. */
    static String attr(Element element, String name) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node node = attributes.item(i);
            if (name.equals(local(node))) {
                return node.getNodeValue() == null ? "" : node.getNodeValue().trim();
            }
        }
        return "";
    }

    private static Element first(Element root, String name) {
        List<Element> found = descendants(root, name);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<Element> descendants(Element root, String name) {
        List<Element> result = new ArrayList<>();
        NodeList all = root.getElementsByTagNameNS("*", "*");
        if (all.getLength() == 0) all = root.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Node node = all.item(i);
            if (node instanceof Element && name.equals(local(node))) result.add((Element) node);
        }
        return result;
    }

    /** A TTML time such as "1:02.5", "62.5s" or "750ms" in milliseconds, or -1. */
    public static long time(String raw) {
        if (raw == null) return -1;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return -1;
        try {
            if (value.endsWith("ms")) {
                return Math.round(Double.parseDouble(value.substring(0, value.length() - 2)));
            }
            if (value.endsWith("s")) {
                return Math.round(
                        Double.parseDouble(value.substring(0, value.length() - 1)) * 1000);
            }
            if (value.endsWith("m")) {
                return Math.round(
                        Double.parseDouble(value.substring(0, value.length() - 1)) * 60000);
            }
            if (value.endsWith("h")) {
                return Math.round(
                        Double.parseDouble(value.substring(0, value.length() - 1)) * 3600000);
            }
            String[] parts = value.split(":");
            double total = 0;
            for (String part : parts) total = total * 60 + Double.parseDouble(part);
            return parts.length > 3 ? -1 : Math.round(total * 1000);
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    /** {@link #parseLrc(String, String, long)} for lyrics that appear at their timestamps. */
    public static JSONObject parseLrc(String lrc, String source) throws Exception {
        return parseLrc(lrc, source, 0);
    }

    /**
     * Reads LRC lyrics whose lines appear {@code earlierMs} before their timestamps (see {@code
     * LyricsText.offsetMs}). Returns null when there are none.
     */
    public static JSONObject parseLrc(String lrc, String source, long earlierMs) throws Exception {
        if (lrc == null || lrc.trim().isEmpty()) return null;
        List<JSONObject> timed = new ArrayList<>();
        List<String> plain = new ArrayList<>();
        boolean synced = false;
        // The lyric lines of the last row with a timestamp: several when the row is sung more than
        // once.
        List<JSONObject> lead = new ArrayList<>();
        for (String row : lrc.split("\\r?\\n")) {
            Matcher backing = LRC_BACKGROUND.matcher(row);
            if (backing.matches()) {
                addBackground(lead, backing.group(1), earlierMs);
                continue;
            }
            List<Long> starts = new ArrayList<>();
            int textStart = readStarts(row, earlierMs, starts);
            String text = LRC_WORD.matcher(row.substring(textStart)).replaceAll("").trim();
            if (starts.isEmpty()) {
                if (!text.isEmpty() && !text.matches("^\\[[a-zA-Z]+:.*\\]$")) plain.add(text);
                continue;
            }
            synced = true;
            if (text.isEmpty()) continue;
            lead.clear();
            for (long start : starts) lead.add(line(text, start, start + 5000));
            timed.addAll(lead);
        }
        JSONArray lines = synced ? inOrder(timed) : withoutTimes(plain);
        if (lines.length() == 0) return null;
        return new JSONObject()
                .put("mode", synced ? "Line" : "Static")
                .put("source", source)
                .put("provider", source)
                .put("lines", lines);
    }

    /**
     * Adds the timestamps at the start of {@code row} to {@code starts} and returns where they end.
     */
    private static int readStarts(String row, long earlierMs, List<Long> starts) {
        Matcher stamp = LRC_TIME.matcher(row);
        int end = 0;
        while (stamp.find() && stamp.start() == end) {
            long minutes = Long.parseLong(stamp.group(1));
            double seconds = Double.parseDouble(stamp.group(2).replace(':', '.'));
            starts.add(Math.max(0, Math.round((minutes * 60 + seconds) * 1000) - earlierMs));
            end = stamp.end();
        }
        return end;
    }

    /**
     * Sorts {@code timed} and lets each line, with its backing vocals, end where the next one
     * starts.
     */
    private static JSONArray inOrder(List<JSONObject> timed) throws Exception {
        timed.sort((a, b) -> Long.compare(a.optLong("start"), b.optLong("start")));
        List<JSONObject> ordered = pairTranslations(timed);
        JSONArray lines = new JSONArray();
        for (int i = 0; i < ordered.size(); i++) {
            JSONObject line = ordered.get(i);
            if (i + 1 < ordered.size()) {
                line.put(
                        "end",
                        Math.max(line.optLong("start"), ordered.get(i + 1).optLong("start")));
            }
            JSONArray background = line.optJSONArray("background");
            for (int part = 0; background != null && part < background.length(); part++) {
                JSONObject group = background.getJSONObject(part);
                group.put("end", Math.max(group.optLong("start"), line.optLong("end")));
            }
            lines.put(line);
        }
        return lines;
    }

    private static JSONArray withoutTimes(List<String> texts) throws Exception {
        JSONArray lines = new JSONArray();
        for (String text : texts) lines.put(line(text, -1, -1));
        return lines;
    }

    private static JSONObject line(String text, long start, long end) throws Exception {
        return new JSONObject()
                .put("text", text)
                .put("roman", text)
                .put("start", start)
                .put("end", end)
                .put("words", new JSONArray());
    }

    /**
     * Adds the backing vocal {@code body} to the lines it is written under. One with a time of its
     * own belongs to the last of them that started before it, one without to each.
     */
    private static void addBackground(List<JSONObject> lead, String body, long earlierMs)
            throws Exception {
        String text = LRC_WORD.matcher(body).replaceAll("").trim();
        if (text.isEmpty() || lead.isEmpty()) return;
        Matcher stamp = LRC_WORD.matcher(body);
        long at = stamp.find()
                ? Math.max(0, time(stamp.group(1) + ":" + stamp.group(2)) - earlierMs)
                : -1;
        JSONObject owner = null;
        if (at >= 0) {
            for (JSONObject line : lead) {
                if (owner == null
                        || line.optLong("start") <= at
                                && line.optLong("start") > owner.optLong("start")) {
                    owner = line;
                }
            }
        }
        for (JSONObject line : lead) {
            if (owner != null && line != owner) continue;
            JSONArray background = line.optJSONArray("background");
            if (background == null) line.put("background", background = new JSONArray());
            background.put(line(text, Math.max(at, line.optLong("start")), line.optLong("end")));
        }
    }

    /**
     * Bilingual LRC files repeat each timestamp with the translated line right after the original.
     * When most timestamps come in such pairs, the second line of each pair is kept as the
     * translation of the first instead of a separate lyric line.
     */
    static List<JSONObject> pairTranslations(List<JSONObject> ordered) throws Exception {
        int stamps = 0;
        int pairs = 0;
        for (int i = 0; i < ordered.size(); i++) {
            if (!startsWithPrevious(ordered, i)) {
                stamps++;
            } else if (!startsWithPrevious(ordered, i - 1)) {
                pairs++;
            }
        }
        if (pairs < 3 || pairs * 10 < stamps * 6) return ordered;

        List<JSONObject> lines = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            JSONObject line = ordered.get(i);
            // Of three or more lines with one timestamp only the first two are used.
            if (startsWithPrevious(ordered, i)) continue;
            if (i + 1 < ordered.size() && startsWithPrevious(ordered, i + 1)) {
                String translation = ordered.get(i + 1).optString("text").trim();
                if (!translation.isEmpty() && !translation.equals("//")) {
                    line.put("translation", translation);
                }
            }
            lines.add(line);
        }
        return lines;
    }

    private static boolean startsWithPrevious(List<JSONObject> lines, int index) {
        return index > 0
                && lines.get(index).optLong("start") == lines.get(index - 1).optLong("start");
    }

    /** When the last line or backing vocal of {@code data} ends. */
    public static long lastEnd(JSONObject data) {
        JSONArray lines = data == null ? null : data.optJSONArray("lines");
        long last = 0;
        for (int i = 0; lines != null && i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            last = Math.max(last, line.optLong("end", -1));
            JSONArray background = line.optJSONArray("background");
            for (int part = 0; background != null && part < background.length(); part++) {
                JSONObject vocal = background.optJSONObject(part);
                if (vocal != null) last = Math.max(last, vocal.optLong("end", -1));
            }
        }
        return last;
    }

    /** Whether {@code data} has a line with text. */
    public static boolean usable(JSONObject data) {
        if (data == null || "Instrumental".equals(data.optString("mode"))) return false;
        JSONArray lines = data.optJSONArray("lines");
        if (lines == null) return false;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line != null && !line.optString("text").trim().isEmpty()) return true;
        }
        return false;
    }

    /** Writes {@code data} as a TTML file. The id, the title and the artist may be null. */
    public static String toTtml(
            JSONObject data, String spotifyId, String title, String artist, long duration)
            throws Exception {
        String mode = data.optString("mode");
        String timing = mode.equals("Syllable") ? "Word" : mode.equals("Line") ? "Line" : "None";
        boolean timed = !timing.equals("None");
        JSONArray lines = data.getJSONArray("lines");
        StringBuilder out = new StringBuilder();
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        out.append("<tt xmlns=\"http://www.w3.org/ns/ttml\"")
                .append(" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\"")
                .append(" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\"")
                .append(" xmlns:amll=\"http://www.example.com/ns/amll\"")
                .append(" itunes:timing=\"")
                .append(timing)
                .append("\" xml:lang=\"und\">");
        appendHead(out, spotifyId, title, artist, data.optString("source"));

        out.append("<body");
        if (duration > 0) out.append(" dur=\"").append(clock(duration)).append('"');
        out.append("><div");
        if (timed && lines.length() > 0) {
            appendTimes(out, lines.getJSONObject(0).optLong("start"), lastEnd(data));
        }
        out.append('>');
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.getJSONObject(i);
            if (!line.optString("text").trim().isEmpty()) appendLine(out, line, i + 1, mode);
        }
        out.append("</div></body></tt>\n");
        return out.toString();
    }

    private static void appendHead(
            StringBuilder out, String spotifyId, String title, String artist, String source) {
        out.append("<head><metadata>")
                .append("<ttm:agent type=\"person\" xml:id=\"v1\"/>")
                .append("<ttm:agent type=\"person\" xml:id=\"v2\"/>");
        if (spotifyId != null && TRACK.matcher(spotifyId).matches()) {
            appendMeta(out, "spotifyId", spotifyId);
        }
        appendMeta(out, "musicName", title);
        appendMeta(out, "artists", artist);
        appendMeta(out, "source", source);
        out.append("</metadata></head>");
    }

    private static void appendMeta(StringBuilder out, String key, String value) {
        if (value == null || value.isEmpty()) return;
        out.append("<amll:meta key=\"").append(key);
        out.append("\" value=\"").append(escape(value)).append("\"/>");
    }

    private static void appendTimes(StringBuilder out, long begin, long end) {
        out.append(" begin=\"").append(clock(Math.max(0, begin)));
        out.append("\" end=\"").append(clock(Math.max(0, end))).append('"');
    }

    private static void appendLine(StringBuilder out, JSONObject line, int number, String mode) {
        boolean words = mode.equals("Syllable");
        boolean timed = words || mode.equals("Line");
        out.append("<p");
        if (timed) appendTimes(out, line.optLong("start"), line.optLong("end"));
        out.append(" ttm:agent=\"")
                .append(line.optBoolean("opposite") ? "v2" : "v1")
                .append("\" itunes:key=\"L")
                .append(number)
                .append("\">");
        appendText(out, line, words);
        JSONArray background = line.optJSONArray("background");
        for (int i = 0; background != null && i < background.length(); i++) {
            JSONObject part = background.optJSONObject(i);
            if (part == null || part.optString("text").trim().isEmpty()) continue;
            out.append("<span ttm:role=\"x-bg\"");
            if (timed && !words) appendTimes(out, part.optLong("start"), part.optLong("end"));
            out.append('>');
            appendText(out, part, words);
            out.append("</span>");
        }
        out.append("</p>");
    }

    /**
     * The text of a line or a backing vocal, with a span for each word that has times when {@code
     * words}.
     */
    private static void appendText(StringBuilder out, JSONObject group, boolean words) {
        String text = group.optString("text");
        JSONArray timedWords = group.optJSONArray("words");
        if (!words || timedWords == null || timedWords.length() == 0) {
            out.append(escape(text));
            return;
        }
        int written = 0;
        for (int i = 0; i < timedWords.length(); i++) {
            JSONObject word = timedWords.optJSONObject(i);
            if (word == null) continue;
            int from = Math.max(written, Math.min(text.length(), word.optInt("from")));
            int to = Math.max(from, Math.min(text.length(), word.optInt("to")));
            if (from > written) out.append(escape(text.substring(written, from)));
            out.append("<span");
            appendTimes(out, word.optLong("start"), word.optLong("end"));
            out.append('>').append(escape(text.substring(from, to))).append("</span>");
            written = to;
        }
        if (written < text.length()) out.append(escape(text.substring(written)));
    }

    /**
     * Writes {@code data} as an LRC file, or as plain text when it has no times. The names may be
     * null.
     */
    public static String toLrc(
            JSONObject data, String title, String artist, String album, long duration) {
        StringBuilder out = new StringBuilder();
        boolean timed = !"Static".equals(data.optString("mode"));
        if (timed) {
            appendTag(out, "ti", title);
            appendTag(out, "ar", artist);
            appendTag(out, "al", album);
            if (duration > 0) {
                out.append(
                        String.format(
                                Locale.ROOT, "[length:%02d:%02d]\n", duration / 60000,
                                duration / 1000 % 60));
            }
        }
        JSONArray lines = data.optJSONArray("lines");
        for (int i = 0; lines != null && i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            String text = line.optString("text").trim();
            if (text.isEmpty()) continue;
            long start = line.optLong("start", -1);
            if (timed && start >= 0) {
                out.append(
                        String.format(
                                Locale.ROOT, "[%02d:%02d.%02d]", start / 60000, start / 1000 % 60,
                                start % 1000 / 10));
            }
            out.append((text + backingVocals(line)).replace('\n', ' ')).append('\n');
        }
        return out.toString();
    }

    private static void appendTag(StringBuilder out, String tag, String value) {
        if (value == null || value.isEmpty()) return;
        out.append('[').append(tag).append(':').append(value.replace(']', ')')).append("]\n");
    }

    /** The backing vocals of {@code line} in brackets, as they follow its text. */
    private static String backingVocals(JSONObject line) {
        StringBuilder vocals = new StringBuilder();
        JSONArray background = line.optJSONArray("background");
        for (int i = 0; background != null && i < background.length(); i++) {
            JSONObject part = background.optJSONObject(i);
            String text = part == null ? "" : part.optString("text").trim();
            if (text.isEmpty()) continue;
            vocals.append(text.startsWith("(") ? " " + text : " (" + text + ")");
        }
        return vocals.toString();
    }

    /** {@code ms} as a TTML time, such as 1:02.500. */
    static String clock(long ms) {
        long minutes = ms / 60000;
        return String.format(Locale.ROOT, "%d:%02d.%03d", minutes, ms / 1000 % 60, ms % 1000);
    }

    /** {@code value} as text or an attribute of an XML file. */
    static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '&') {
                out.append("&amp;");
            } else if (c == '<') {
                out.append("&lt;");
            } else if (c == '>') {
                out.append("&gt;");
            } else if (c == '"') {
                out.append("&quot;");
            } else if (c < 0x20 && c != '\t') {
                out.append(' ');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
