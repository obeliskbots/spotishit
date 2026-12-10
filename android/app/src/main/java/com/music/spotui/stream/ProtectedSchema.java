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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

final class ProtectedSchema {
    private ProtectedSchema() {
    }

    static String describe(JSONObject jSONObject) {
        StringBuilder sb = new StringBuilder();
        describe(jSONObject, "$", 0, new int[]{0}, sb);
        return sb.substring(0, Math.min(sb.length(), 6000));
    }

    private static void describe(Object obj, String str, int i, int[] iArr, StringBuilder sb) {
        String str2;
        if (i <= 5) {
            int i2 = 0;
            int i3 = iArr[0];
            iArr[0] = i3 + 1;
            if (i3 >= 90 || sb.length() >= 6000) {
                return;
            }
            if (obj instanceof JSONObject) {
                JSONObject jSONObject = (JSONObject) obj;
                sb.append(str);
                sb.append("=object fields=");
                sb.append(jSONObject.length());
                sb.append('\n');
                ArrayList arrayList = new ArrayList();
                Iterator<String> itKeys = jSONObject.keys();
                while (itKeys.hasNext()) {
                    arrayList.add(itKeys.next());
                }
                Collections.sort(arrayList);
                while (i2 < Math.min(arrayList.size(), 24)) {
                    String str3 = (String) arrayList.get(i2);
                    String lowerCase = str3.toLowerCase(Locale.US);
                    String str4 = str + "." + ((!str3.matches("[A-Za-z_][A-Za-z0-9_]{0,47}") || str3.matches("[0-9a-fA-F]{24,}")) ? "unknown_field" : str3);
                    if (lowerCase.contains("token") || lowerCase.contains("cookie") || lowerCase.contains("auth") || lowerCase.contains("license") || lowerCase.contains("key") || lowerCase.contains("credential") || lowerCase.contains("password") || lowerCase.contains("secret") || lowerCase.contains("headers") || lowerCase.contains("pssh")) {
                        sb.append(str4);
                        sb.append("=redacted\n");
                    } else {
                        describe(jSONObject.opt(str3), str4, i + 1, iArr, sb);
                    }
                    i2++;
                }
                return;
            }
            if (obj instanceof JSONArray) {
                JSONArray jSONArray = (JSONArray) obj;
                sb.append(str);
                sb.append("=array count=");
                sb.append(jSONArray.length());
                sb.append('\n');
                while (i2 < Math.min(jSONArray.length(), 3)) {
                    describe(jSONArray.opt(i2), str + "[" + i2 + "]", i + 1, iArr, sb);
                    i2++;
                }
                return;
            }
            if (obj == null || obj == JSONObject.NULL) {
                sb.append(str);
                sb.append("=null\n");
                return;
            }
            sb.append(str);
            sb.append('=');
            if (obj instanceof Number) {
                str2 = "number";
            } else {
                str2 = obj instanceof Boolean ? "boolean" : "string";
            }
            sb.append(str2);
            sb.append('\n');
        }
    }
}
