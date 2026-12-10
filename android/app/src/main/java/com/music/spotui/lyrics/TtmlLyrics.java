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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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

/** Framework component for ttml lyrics. */
public final class TtmlLyrics {
    public static final int MAX_CHARS = 4 * 1024 * 1024;
    private static final Pattern LRC_TIME = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2}(?:[.:]\\d{1,3})?)\\]");
    private static final Pattern TRACK = Pattern.compile("^[A-Za-z0-9]{22}$");

    private TtmlLyrics() { }

    /** Holds the parsed lines and metadata of timestamped lyrics. */
    public static final class Parsed {
        public final JSONObject data;
        public final Set<String> spotifyIds;
        public final long declaredDuration;
        public final long lastEnd;
        public final int lines;

        Parsed(JSONObject data, Set<String> spotifyIds, long declaredDuration, long lastEnd, int lines) {
            this.data = data;
            this.spotifyIds = spotifyIds;
            this.declaredDuration = declaredDuration;
            this.lastEnd = lastEnd;
            this.lines = lines;
        }
    }

    public static Parsed verify(String id, long duration, String xml) throws IOException {
        Parsed parsed;
        try { parsed = parse(xml); }
        catch (IOException error) { throw error; }
        catch (Exception error) { throw new IOException("This file isn't valid TTML"); }
        if (!parsed.spotifyIds.isEmpty() && !parsed.spotifyIds.contains(id)) {
            throw new IOException("This TTML is tagged for a different Spotify track (" + parsed.spotifyIds.iterator().next() + ").");
        }
        if (duration > 0 && parsed.declaredDuration > 0 && Math.abs(parsed.declaredDuration - duration) > 2500) {
            throw new IOException("This TTML is timed for a " + minutes(parsed.declaredDuration) + " song, but this track is " + minutes(duration) + ".");
        }
        if (duration > 0 && parsed.lastEnd > duration + 2500) {
            throw new IOException("These lyrics run to " + minutes(parsed.lastEnd) + ", past the end of this " + minutes(duration) + " track.");
        }
        return parsed;
    }

    static String minutes(long ms) {
        return String.format(Locale.ROOT, "%d:%02d", ms / 60000, ms / 1000 % 60);
    }

    public static Parsed parse(String xml) throws Exception {
        if (xml == null) throw new IOException("Empty TTML file");
        if (xml.length() > MAX_CHARS) throw new IOException("TTML file is too large");
        String text = xml.startsWith("﻿") ? xml.substring(1) : xml;
        String upper = text.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) throw new IOException("TTML files with a document type are not supported");
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        try { factory.setExpandEntityReferences(false); } catch (Throwable ignored) { }
        DocumentBuilder builder = factory.newDocumentBuilder();
        Document document;
        try { document = builder.parse(new InputSource(new StringReader(text))); }
        catch (Exception error) { throw new IOException("This file isn't valid TTML"); }
        Element root = document.getDocumentElement();
        if (root == null || !"tt".equals(local(root))) throw new IOException("This file isn't TTML");
        Set<String> ids = new LinkedHashSet<>();
        List<String> people = new ArrayList<>();
        Set<String> groups = new LinkedHashSet<>();
        for (Element meta : descendants(root, "meta")) {
            String key = attr(meta, "key");
            if (key.equalsIgnoreCase("spotifyId") || key.equalsIgnoreCase("spotify_id")) {
                for (String part : attr(meta, "value").split("[,;\\s]+")) if (TRACK.matcher(part).matches()) ids.add(part);
            }
        }
        for (Element agent : descendants(root, "agent")) {
            String id = attr(agent, "id");
            if (id.isEmpty()) continue;
            if ("group".equalsIgnoreCase(attr(agent, "type"))) groups.add(id); else people.add(id);
        }
        Element body = first(root, "body");
        if (body == null) throw new IOException("This TTML has no lyrics body");
        long declared = time(attr(body, "dur"));
        String timing = attr(root, "timing").toLowerCase(Locale.ROOT);
        JSONArray lines = new JSONArray();
        boolean anyWords = false, anyLine = false;
        long lastEnd = 0;
        for (Element p : descendants(body, "p")) {
            Group lead = new Group();
            List<Group> backgrounds = new ArrayList<>();
            collect(p, lead, backgrounds);
            String lineText = lead.text.toString().trim();
            if (lineText.isEmpty()) continue;
            long start = time(attr(p, "begin")), end = time(attr(p, "end"));
            if (start < 0 && lead.words.length() > 0) start = lead.words.getJSONObject(0).optLong("start");
            if (end < 0 && lead.words.length() > 0) end = lead.words.getJSONObject(lead.words.length() - 1).optLong("end");
            if (start >= 0) anyLine = true;
            if (lead.words.length() > 0) anyWords = true;
            String agent = attr(p, "agent");
            int index = people.indexOf(agent);
            boolean opposite = !agent.isEmpty() && !groups.contains(agent) && index > 0 && index % 2 == 1;
            JSONObject line = lead.json(start, Math.max(start, end)).put("opposite", opposite);
            JSONArray background = new JSONArray();
            for (Group group : backgrounds) {
                if (group.text.toString().trim().isEmpty()) continue;
                long bs = group.words.length() > 0 ? group.words.getJSONObject(0).optLong("start") : start;
                long be = group.words.length() > 0 ? group.words.getJSONObject(group.words.length() - 1).optLong("end") : end;
                background.put(group.json(bs, Math.max(bs, be)));
                lastEnd = Math.max(lastEnd, be);
            }
            if (background.length() > 0) line.put("background", background);
            lastEnd = Math.max(lastEnd, end);
            lines.put(line);
        }
        if (lines.length() == 0) throw new IOException("This TTML has no lyric lines");
        String mode = "none".equals(timing) || !anyLine ? "Static" : anyWords ? "Syllable" : "Line";
        if (!mode.equals("Syllable")) {
            for (int i = 0; i < lines.length(); i++) {
                JSONObject line = lines.getJSONObject(i);
                line.put("words", new JSONArray());
                if (mode.equals("Static")) line.put("start", -1).put("end", -1);
                JSONArray background = line.optJSONArray("background");
                if (background != null) for (int b = 0; b < background.length(); b++) background.getJSONObject(b).put("words", new JSONArray());
            }
        }
        JSONObject data = new JSONObject().put("mode", mode).put("source", "Your TTML").put("provider", "ttml").put("lines", lines);
        return new Parsed(data, ids, declared, mode.equals("Static") ? 0 : lastEnd, lines.length());
    }

    private static final class Group {
        final StringBuilder text = new StringBuilder();
        final JSONArray words = new JSONArray();
        boolean space;

        void plain(String value) throws Exception {
            if (value.trim().isEmpty()) { if (!value.isEmpty() && text.length() > 0) space = true; return; }
            if ((space || Character.isWhitespace(value.charAt(0))) && text.length() > 0) text.append(' ');
            text.append(value.trim());
            space = Character.isWhitespace(value.charAt(value.length() - 1));
        }

        void word(String value, long start, long end) throws Exception {
            if (value.trim().isEmpty()) { if (!value.isEmpty() && text.length() > 0) space = true; return; }
            if ((space || Character.isWhitespace(value.charAt(0))) && text.length() > 0) text.append(' ');
            int from = text.length();
            text.append(value.trim());
            int to = text.length();
            words.put(new JSONObject().put("from", from).put("to", to).put("romanFrom", from).put("romanTo", to).put("start", start).put("end", Math.max(start, end)));
            space = Character.isWhitespace(value.charAt(value.length() - 1));
        }

        JSONObject json(long start, long end) throws Exception {
            String value = text.toString();
            return new JSONObject().put("text", value).put("roman", value).put("start", start).put("end", end).put("words", words);
        }
    }

    private static void collect(Element container, Group lead, List<Group> backgrounds) throws Exception {
        NodeList children = container.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.TEXT_NODE || node.getNodeType() == Node.CDATA_SECTION_NODE) { lead.plain(node.getNodeValue()); continue; }
            if (node.getNodeType() != Node.ELEMENT_NODE) continue;
            Element element = (Element) node;
            String role = attr(element, "role").toLowerCase(Locale.ROOT);
            if (role.startsWith("x-translation") || role.startsWith("x-roman") || role.startsWith("x-transliteration")) continue;
            if (role.equals("x-bg")) {
                Group group = new Group();
                collect(element, group, backgrounds);
                backgrounds.add(group);
                continue;
            }
            long begin = time(attr(element, "begin"));
            if (begin >= 0 && !hasElementChildren(element)) lead.word(element.getTextContent(), begin, time(attr(element, "end")));
            else collect(element, lead, backgrounds);
        }
    }

    private static boolean hasElementChildren(Element element) {
        NodeList children = element.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) if (children.item(i).getNodeType() == Node.ELEMENT_NODE) return true;
        return false;
    }

    static String local(Node node) {
        String name = node.getLocalName();
        if (name == null) name = node.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    static String attr(Element element, String name) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node node = attributes.item(i);
            if (name.equals(local(node))) return node.getNodeValue() == null ? "" : node.getNodeValue().trim();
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

    public static long time(String raw) {
        if (raw == null) return -1;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return -1;
        try {
            if (value.endsWith("ms")) return Math.round(Double.parseDouble(value.substring(0, value.length() - 2)));
            if (value.endsWith("s")) return Math.round(Double.parseDouble(value.substring(0, value.length() - 1)) * 1000);
            if (value.endsWith("m")) return Math.round(Double.parseDouble(value.substring(0, value.length() - 1)) * 60000);
            if (value.endsWith("h")) return Math.round(Double.parseDouble(value.substring(0, value.length() - 1)) * 3600000);
            String[] parts = value.split(":");
            double total = 0;
            for (String part : parts) total = total * 60 + Double.parseDouble(part);
            return parts.length > 3 ? -1 : Math.round(total * 1000);
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    public static JSONObject parseLrc(String lrc, String source) throws Exception {
        if (lrc == null || lrc.trim().isEmpty()) return null;
        List<JSONObject> ordered = new ArrayList<>();
        boolean synced = false;
        List<String> plain = new ArrayList<>();
        for (String line : lrc.split("\\r?\\n")) {
            Matcher match = LRC_TIME.matcher(line);
            List<Long> times = new ArrayList<>();
            int end = 0;
            while (match.find() && match.start() == end) {
                String seconds = match.group(2).replace(':', '.');
                times.add(Math.round((Long.parseLong(match.group(1)) * 60 + Double.parseDouble(seconds)) * 1000));
                end = match.end();
            }
            String text = line.substring(end).replaceAll("<\\d{1,3}:\\d{1,2}(?:\\.\\d{1,3})?>", "").trim();
            if (times.isEmpty()) {
                if (!text.isEmpty() && !text.matches("^\\[[a-zA-Z]+:.*\\]$")) plain.add(text);
                continue;
            }
            synced = true;
            if (text.isEmpty()) continue;
            for (Long time : times) ordered.add(new JSONObject().put("text", text).put("roman", text).put("start", time).put("end", time + 5000).put("words", new JSONArray()));
        }
        JSONArray lines = new JSONArray();
        if (synced) {
            ordered.sort((a, b) -> Long.compare(a.optLong("start"), b.optLong("start")));
            for (int i = 0; i < ordered.size(); i++) {
                JSONObject line = ordered.get(i);
                if (i + 1 < ordered.size()) line.put("end", Math.max(line.optLong("start"), ordered.get(i + 1).optLong("start")));
                lines.put(line);
            }
        } else {
            for (String text : plain) lines.put(new JSONObject().put("text", text).put("roman", text).put("start", -1).put("end", -1).put("words", new JSONArray()));
        }
        if (lines.length() == 0) return null;
        return new JSONObject().put("mode", synced ? "Line" : "Static").put("source", source).put("provider", source).put("lines", lines);
    }

    public static long lastEnd(JSONObject data) {
        long last = 0;
        JSONArray lines = data == null ? null : data.optJSONArray("lines");
        if (lines == null) return 0;
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            last = Math.max(last, line.optLong("end", -1));
            JSONArray background = line.optJSONArray("background");
            if (background != null) for (int b = 0; b < background.length(); b++) last = Math.max(last, background.optJSONObject(b) == null ? 0 : background.optJSONObject(b).optLong("end", -1));
        }
        return last;
    }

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

    public static String toTtml(JSONObject data, String spotifyId, String title, String artist, long duration) throws Exception {
        String mode = data.optString("mode");
        String timing = mode.equals("Syllable") ? "Word" : mode.equals("Line") ? "Line" : "None";
        boolean timed = !timing.equals("None");
        JSONArray lines = data.getJSONArray("lines");
        StringBuilder out = new StringBuilder();
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        out.append("<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" xmlns:amll=\"http://www.example.com/ns/amll\" itunes:timing=\"")
                .append(timing).append("\" xml:lang=\"und\">");
        out.append("<head><metadata><ttm:agent type=\"person\" xml:id=\"v1\"/><ttm:agent type=\"person\" xml:id=\"v2\"/>");
        if (spotifyId != null && TRACK.matcher(spotifyId).matches()) out.append("<amll:meta key=\"spotifyId\" value=\"").append(spotifyId).append("\"/>");
        if (title != null && !title.isEmpty()) out.append("<amll:meta key=\"musicName\" value=\"").append(escape(title)).append("\"/>");
        if (artist != null && !artist.isEmpty()) out.append("<amll:meta key=\"artists\" value=\"").append(escape(artist)).append("\"/>");
        String source = data.optString("source");
        if (!source.isEmpty()) out.append("<amll:meta key=\"source\" value=\"").append(escape(source)).append("\"/>");
        out.append("</metadata></head>");
        long last = timed ? Math.max(lastEnd(data), 0) : 0;
        out.append("<body");
        if (duration > 0) out.append(" dur=\"").append(clock(duration)).append('"');
        out.append("><div");
        if (timed && lines.length() > 0) out.append(" begin=\"").append(clock(Math.max(0, lines.getJSONObject(0).optLong("start")))).append("\" end=\"").append(clock(last)).append('"');
        out.append('>');
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.getJSONObject(i);
            if (line.optString("text").trim().isEmpty()) continue;
            out.append("<p");
            if (timed) out.append(" begin=\"").append(clock(Math.max(0, line.optLong("start")))).append("\" end=\"").append(clock(Math.max(0, line.optLong("end")))).append('"');
            out.append(" ttm:agent=\"").append(line.optBoolean("opposite") ? "v2" : "v1").append("\" itunes:key=\"L").append(i + 1).append("\">");
            group(out, line, mode.equals("Syllable"));
            JSONArray background = line.optJSONArray("background");
            if (background != null) for (int b = 0; b < background.length(); b++) {
                JSONObject bg = background.optJSONObject(b);
                if (bg == null || bg.optString("text").trim().isEmpty()) continue;
                out.append("<span ttm:role=\"x-bg\"");
                if (timed && !mode.equals("Syllable")) out.append(" begin=\"").append(clock(Math.max(0, bg.optLong("start")))).append("\" end=\"").append(clock(Math.max(0, bg.optLong("end")))).append('"');
                out.append('>');
                group(out, bg, mode.equals("Syllable"));
                out.append("</span>");
            }
            out.append("</p>");
        }
        out.append("</div></body></tt>\n");
        return out.toString();
    }

    private static void group(StringBuilder out, JSONObject group, boolean words) {
        String text = group.optString("text");
        JSONArray timed = group.optJSONArray("words");
        if (!words || timed == null || timed.length() == 0) { out.append(escape(text)); return; }
        int cursor = 0;
        for (int w = 0; w < timed.length(); w++) {
            JSONObject word = timed.optJSONObject(w);
            if (word == null) continue;
            int from = Math.max(cursor, Math.min(text.length(), word.optInt("from")));
            int to = Math.max(from, Math.min(text.length(), word.optInt("to")));
            if (from > cursor) out.append(escape(text.substring(cursor, from)));
            out.append("<span begin=\"").append(clock(Math.max(0, word.optLong("start")))).append("\" end=\"").append(clock(Math.max(0, word.optLong("end")))).append("\">")
                    .append(escape(text.substring(from, to))).append("</span>");
            cursor = to;
        }
        if (cursor < text.length()) out.append(escape(text.substring(cursor)));
    }

    public static String toLrc(JSONObject data, String title, String artist, String album, long duration) {
        StringBuilder out = new StringBuilder();
        boolean timed = !"Static".equals(data.optString("mode"));
        if (timed) {
            if (title != null && !title.isEmpty()) out.append("[ti:").append(title.replace(']', ')')).append("]\n");
            if (artist != null && !artist.isEmpty()) out.append("[ar:").append(artist.replace(']', ')')).append("]\n");
            if (album != null && !album.isEmpty()) out.append("[al:").append(album.replace(']', ')')).append("]\n");
            if (duration > 0) out.append("[length:").append(String.format(Locale.ROOT, "%02d:%02d", duration / 60000, duration / 1000 % 60)).append("]\n");
        }
        JSONArray lines = data.optJSONArray("lines");
        if (lines == null) return out.toString();
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            String text = line.optString("text").trim();
            if (text.isEmpty()) continue;
            JSONArray background = line.optJSONArray("background");
            if (background != null) for (int b = 0; b < background.length(); b++) {
                JSONObject bg = background.optJSONObject(b);
                String extra = bg == null ? "" : bg.optString("text").trim();
                if (extra.isEmpty()) continue;
                text += extra.startsWith("(") ? " " + extra : " (" + extra + ")";
            }
            if (timed && line.optLong("start", -1) >= 0) {
                long start = line.optLong("start");
                out.append(String.format(Locale.ROOT, "[%02d:%02d.%02d]", start / 60000, start / 1000 % 60, start % 1000 / 10));
            }
            out.append(text.replace('\n', ' ')).append('\n');
        }
        return out.toString();
    }

    static String clock(long ms) {
        long minutes = ms / 60000;
        return String.format(Locale.ROOT, "%d:%02d.%03d", minutes, ms / 1000 % 60, ms % 1000);
    }

    static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '&') out.append("&amp;");
            else if (c == '<') out.append("&lt;");
            else if (c == '>') out.append("&gt;");
            else if (c == '"') out.append("&quot;");
            else if (c < 0x20 && c != '\t') out.append(' ');
            else out.append(c);
        }
        return out.toString();
    }
}
