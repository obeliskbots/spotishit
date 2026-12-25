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

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Set;

final class ProtectedLogText {
    static final int MAX_CHARS = 48000;
    static final int MAX_LINES = 240;
    static final int REPORT_MAX_CHARS = 96000;
    static final int REPORT_HEAD_CHARS = 16000;
    static final int REPORT_TAIL_CHARS = 79000;
    static final String REPORT_OMITTED_MARKER = "\n[Middle events omitted at report size limit; opening and latest events retained]\n";

    private ProtectedLogText() {
    }

    /**
     * Mutable line ring that appends entries without copying or rescanning the full log text.
     * Enforces the same character and line limits as {@link #append(String, String)}.
     */
    static final class BoundedLines {
        private final int maxChars;
        private final int maxLines;
        private final ArrayDeque<String> lines = new ArrayDeque<>();
        private int totalChars;

        BoundedLines(int maxChars, int maxLines) {
            this.maxChars = maxChars;
            this.maxLines = maxLines;
        }

        void load(String text) {
            clear();
            if (text != null && !text.isEmpty()) {
                append(text);
            }
        }

        void append(String entry) {
            if (entry == null) {
                return;
            }
            if (lines.isEmpty() && entry.isEmpty()) {
                return;
            }
            addSplitLines(lines, entry);
            trimLines();
            trimChars();
        }

        private void addSplitLines(ArrayDeque<String> target, String text) {
            int start = 0;
            int len = text.length();
            while (true) {
                int nl = text.indexOf('\n', start);
                String part = nl < 0 ? text.substring(start) : text.substring(start, nl);
                if (!target.isEmpty()) {
                    totalChars++;
                }
                target.addLast(part);
                totalChars += part.length();
                if (nl < 0) {
                    break;
                }
                start = nl + 1;
                if (start == len) {
                    totalChars++;
                    target.addLast("");
                    break;
                }
            }
        }

        private void trimLines() {
            if (maxLines <= 0) {
                return;
            }
            while (lines.size() > maxLines) {
                String removed = lines.removeFirst();
                totalChars -= removed.length() + 1;
            }
        }

        private void trimChars() {
            while (totalChars > maxChars) {
                if (lines.size() > 1) {
                    String removed = lines.removeFirst();
                    totalChars -= removed.length() + 1;
                } else {
                    String only = lines.removeFirst();
                    String trimmed = only.substring(only.length() - maxChars);
                    lines.addFirst(trimmed);
                    totalChars = trimmed.length();
                    break;
                }
            }
        }

        boolean isEmpty() {
            return lines.isEmpty();
        }

        void clear() {
            lines.clear();
            totalChars = 0;
        }

        String tail(int count) {
            if (lines.isEmpty() || count <= 0) {
                return "";
            }
            int keep = Math.min(count, lines.size());
            String[] slice = new String[keep];
            int chars = keep - 1;
            Iterator<String> it = lines.descendingIterator();
            for (int i = keep - 1; i >= 0; i--) {
                String line = it.next();
                slice[i] = line;
                chars += line.length();
            }
            StringBuilder sb = new StringBuilder(chars);
            for (int i = 0; i < keep; i++) {
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append(slice[i]);
            }
            return sb.toString();
        }

        @Override
        public String toString() {
            if (lines.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder(totalChars);
            boolean first = true;
            for (String line : lines) {
                if (!first) {
                    sb.append('\n');
                }
                sb.append(line);
                first = false;
            }
            return sb.toString();
        }
    }

    /**
     * Mutable attempt-report buffer that keeps the opening and latest events once the report
     * exceeds {@link #REPORT_MAX_CHARS}, matching {@link #reportAppend(String, String)} without
     * copying the full report on every record.
     */
    static final class ReportBuffer {
        private String head;
        private final ArrayDeque<String> lines = new ArrayDeque<>();
        private int linesChars;

        void load(String text) {
            clear();
            if (text == null || text.isEmpty()) {
                return;
            }
            int marker = text.indexOf(REPORT_OMITTED_MARKER);
            if (marker >= 0) {
                head = text.substring(0, marker);
                String tail = text.substring(marker + REPORT_OMITTED_MARKER.length());
                if (!tail.isEmpty()) {
                    addSplitLines(tail);
                }
                compactIfNeeded();
            } else {
                append(text);
            }
        }

        void append(String entry) {
            if (entry == null) {
                return;
            }
            if (head == null && lines.isEmpty() && entry.isEmpty()) {
                return;
            }
            addSplitLines(entry);
            compactIfNeeded();
        }

        private void addSplitLines(String text) {
            int start = 0;
            int len = text.length();
            while (true) {
                int nl = text.indexOf('\n', start);
                String part = nl < 0 ? text.substring(start) : text.substring(start, nl);
                if (!lines.isEmpty()) {
                    linesChars++;
                }
                lines.addLast(part);
                linesChars += part.length();
                if (nl < 0) {
                    break;
                }
                start = nl + 1;
                if (start == len) {
                    linesChars++;
                    lines.addLast("");
                    break;
                }
            }
        }

        private void compactIfNeeded() {
            int total = head == null ? linesChars : head.length() + REPORT_OMITTED_MARKER.length() + linesChars;
            if (total <= REPORT_MAX_CHARS) {
                return;
            }
            if (head == null) {
                String first = lines.peekFirst();
                if (first == null) {
                    head = "";
                } else if (first.length() > REPORT_HEAD_CHARS) {
                    head = first.substring(0, REPORT_HEAD_CHARS);
                } else {
                    StringBuilder sb = new StringBuilder(REPORT_HEAD_CHARS);
                    boolean started = false;
                    for (String line : lines) {
                        if (!started) {
                            sb.append(line);
                            started = true;
                        } else if (sb.length() + 1 + line.length() <= REPORT_HEAD_CHARS) {
                            sb.append('\n').append(line);
                        } else {
                            break;
                        }
                    }
                    head = sb.toString();
                }
            }
            while (linesChars > REPORT_TAIL_CHARS) {
                if (lines.size() > 1) {
                    String removed = lines.removeFirst();
                    linesChars -= removed.length() + 1;
                } else {
                    String only = lines.removeFirst();
                    String trimmed = only.substring(only.length() - REPORT_TAIL_CHARS);
                    lines.addFirst(trimmed);
                    linesChars = trimmed.length();
                    break;
                }
            }
        }

        void clear() {
            head = null;
            lines.clear();
            linesChars = 0;
        }

        @Override
        public String toString() {
            if (head == null && lines.isEmpty()) {
                return "";
            }
            int capacity = head == null ? linesChars : head.length() + REPORT_OMITTED_MARKER.length() + linesChars;
            StringBuilder sb = new StringBuilder(capacity);
            if (head != null) {
                sb.append(head).append(REPORT_OMITTED_MARKER);
            }
            boolean first = true;
            for (String line : lines) {
                if (!first) {
                    sb.append('\n');
                }
                sb.append(line);
                first = false;
            }
            return sb.toString();
        }
    }

    static String message(Throwable th) {
        String message = th.getMessage();
        if (message == null || message.isEmpty()) {
            return "";
        }
        message.hashCode();
        switch (message) {
            case "encrypted CDN unavailable":
            case "token Expired":
            case "no exact protected AAC asset":
            case "native player unavailable":
            case "manifest duration mismatch":
            case "exact metadata identity unavailable":
            case "metadata duration mismatch":
            case "no protected MP4 manifest asset":
            case "getCDNUrls error":
            case "manifest track identity mismatch":
                return message;
            default:
                return message.matches("(?:metadata|manifest|download file error:) HTTP [0-9]{3}") ? message : "message omitted to protect session data";
        }
    }

    static String failure(Throwable th) {
        StringBuilder sb = new StringBuilder();
        Set setNewSetFromMap = Collections.newSetFromMap(new IdentityHashMap());
        for (int i = 0; th != null && i < 8 && setNewSetFromMap.add(th); i++) {
            if (i > 0) {
                sb.append("\nCaused by ");
            }
            sb.append(th.getClass().getName());
            String strMessage = message(th);
            if (!strMessage.isEmpty()) {
                sb.append(": ");
                sb.append(strMessage);
            }
            StackTraceElement[] stackTrace = th.getStackTrace();
            for (int i2 = 0; i2 < Math.min(stackTrace.length, 6); i2++) {
                StackTraceElement stackTraceElement = stackTrace[i2];
                sb.append("\n  at ");
                sb.append(stackTraceElement.getClassName());
                sb.append('.');
                sb.append(stackTraceElement.getMethodName());
                sb.append('(');
                sb.append(stackTraceElement.getFileName());
                sb.append(':');
                sb.append(stackTraceElement.getLineNumber());
                sb.append(')');
            }
            th = th.getCause();
        }
        return sb.toString();
    }

    static String append(String str, String str2) {
        String strSubstring = ((str == null || str.isEmpty()) ? "" : str + "\n") + str2;
        if (strSubstring.length() > MAX_CHARS) {
            int iIndexOf = strSubstring.indexOf(10, strSubstring.length() - MAX_CHARS);
            strSubstring = strSubstring.substring(iIndexOf < 0 ? strSubstring.length() - MAX_CHARS : iIndexOf + 1);
        }
        int i = 1;
        for (int length = strSubstring.length() - 1; length >= 0; length--) {
            if (strSubstring.charAt(length) == '\n' && (i = i + 1) > MAX_LINES) {
                return strSubstring.substring(length + 1);
            }
        }
        return strSubstring;
    }

    static String tail(String str, int i) {
        int i2 = 1;
        for (int length = str.length() - 1; length >= 0; length--) {
            if (str.charAt(length) == '\n' && (i2 = i2 + 1) > i) {
                return str.substring(length + 1);
            }
        }
        return str;
    }

    static String concise(String str) {
        StringBuilder sb = new StringBuilder();
        boolean z = false;
        for (String str2 : str.split("\n")) {
            if (str2.contains("schema (names/types only)")) {
                z = true;
            } else if (!z || !str2.startsWith("$")) {
                if (str2.matches("[0-9]{4}-[0-9]{2}-[0-9]{2} .*")) {
                    z = false;
                }
                if (!z) {
                    sb.append(str2);
                    sb.append('\n');
                }
            }
        }
        String strTail = tail(sb.toString(), 85);
        if (strTail.length() <= 12000) {
            return strTail;
        }
        int iIndexOf = strTail.indexOf(10, strTail.length() - 12000);
        return strTail.substring(iIndexOf >= 0 ? iIndexOf + 1 : strTail.length() - 12000);
    }

    static String reportAppend(String str, String str2) {
        String str3;
        if (str == null || str.isEmpty()) {
            str3 = "";
        } else {
            str3 = str + "\n";
        }
        String str4 = str3 + str2;
        if (str4.length() <= 96000) {
            return str4;
        }
        int iLastIndexOf = str4.lastIndexOf(10, 16000);
        int iIndexOf = str4.indexOf(10, str4.length() - 79000);
        return str4.substring(0, iLastIndexOf >= 0 ? iLastIndexOf : 16000) + "\n[Middle events omitted at report size limit; opening and latest events retained]\n" + str4.substring(iIndexOf < 0 ? str4.length() - 79000 : iIndexOf + 1);
    }

    static int reportTarget(String str, String str2, String str3) {
        if (str3 == null || !str3.equals(str)) {
            return (str3 == null || !str3.equals(str2)) ? 0 : 2;
        }
        return 1;
    }
}
