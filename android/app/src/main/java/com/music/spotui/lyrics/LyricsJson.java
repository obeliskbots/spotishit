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

import java.util.Iterator;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Copies and compares lyrics documents as they are in memory. The lyrics of one song hold about a
 * thousand small objects; writing them out as text and reading that text again took 10 to 15 ms on
 * a small phone, on the main thread and several times whenever lyrics are opened.
 */
final class LyricsJson {
    private LyricsJson() {
    }

    /** A copy of [from] that shares nothing changeable with it. */
    static JSONObject copy(JSONObject from) throws JSONException {
        JSONObject copy = new JSONObject();
        for (Iterator<String> keys = from.keys(); keys.hasNext(); ) {
            String key = keys.next();
            copy.put(key, copyValue(from.get(key)));
        }
        return copy;
    }

    private static JSONArray copy(JSONArray from) throws JSONException {
        JSONArray copy = new JSONArray();
        for (int i = 0; i < from.length(); i++) copy.put(copyValue(from.opt(i)));
        return copy;
    }

    private static Object copyValue(Object value) throws JSONException {
        if (value instanceof JSONObject) return copy((JSONObject) value);
        if (value instanceof JSONArray) return copy((JSONArray) value);
        return value;
    }

    /**
     * A copy of [from] whose own entries and whose lines can be changed. What a line holds, such as
     * its words, is shared with [from].
     */
    static JSONObject copyToLines(JSONObject from) throws JSONException {
        JSONObject copy = copyEntries(from);
        JSONArray lines = from.optJSONArray("lines");
        if (lines == null) return copy;
        JSONArray own = new JSONArray();
        for (int i = 0; i < lines.length(); i++) {
            Object line = lines.opt(i);
            own.put(line instanceof JSONObject ? copyEntries((JSONObject) line) : line);
        }
        return copy.put("lines", own);
    }

    private static JSONObject copyEntries(JSONObject from) throws JSONException {
        JSONObject copy = new JSONObject();
        for (Iterator<String> keys = from.keys(); keys.hasNext(); ) {
            String key = keys.next();
            copy.put(key, from.get(key));
        }
        return copy;
    }

    /** Whether [a] and [b] hold the same content. Two numbers are the same when their values are. */
    static boolean same(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof JSONObject && b instanceof JSONObject) {
            JSONObject one = (JSONObject) a;
            JSONObject other = (JSONObject) b;
            if (one.length() != other.length()) return false;
            for (Iterator<String> keys = one.keys(); keys.hasNext(); ) {
                String key = keys.next();
                if (!same(one.opt(key), other.opt(key))) return false;
            }
            return true;
        }
        if (a instanceof JSONArray && b instanceof JSONArray) {
            JSONArray one = (JSONArray) a;
            JSONArray other = (JSONArray) b;
            if (one.length() != other.length()) return false;
            for (int i = 0; i < one.length(); i++) {
                if (!same(one.opt(i), other.opt(i))) return false;
            }
            return true;
        }
        if (a instanceof Number && b instanceof Number) {
            return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        }
        return a.equals(b);
    }
}
