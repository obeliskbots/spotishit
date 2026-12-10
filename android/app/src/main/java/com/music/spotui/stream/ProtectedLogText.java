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

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

final class ProtectedLogText {
    static final int MAX_CHARS = 48000;
    static final int MAX_LINES = 240;

    private ProtectedLogText() {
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
