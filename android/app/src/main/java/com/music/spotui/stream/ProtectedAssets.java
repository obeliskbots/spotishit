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
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.function.ToIntFunction;
import org.json.JSONArray;
import org.json.JSONObject;

final class ProtectedAssets {

    static final class Asset {
        final String format;
        final String id;

        Asset(String str, String str2) {
            this.id = str;
            this.format = str2;
        }
    }

    private ProtectedAssets() {
    }

    static JSONArray mp4Inventory(JSONObject jSONObject) {
        JSONArray jSONArrayOptJSONArray = jSONObject.optJSONArray("file_ids_mp4");
        if (jSONArrayOptJSONArray == null) {
            jSONArrayOptJSONArray = jSONObject.optJSONArray("fileIdsMp4");
        }
        if (jSONArrayOptJSONArray == null) {
            JSONObject jSONObjectOptJSONObject = jSONObject.optJSONObject("file_ids_mp4");
            if (jSONObjectOptJSONObject == null) {
                jSONObjectOptJSONObject = jSONObject.optJSONObject("fileIdsMp4");
            }
            if (jSONObjectOptJSONObject != null) {
                JSONArray jSONArrayOptJSONArray2 = jSONObjectOptJSONObject.optJSONArray("audio_file");
                if (jSONArrayOptJSONArray2 == null) {
                    jSONArrayOptJSONArray2 = jSONObjectOptJSONObject.optJSONArray("file");
                }
                return jSONArrayOptJSONArray2 == null ? jSONObjectOptJSONObject.optJSONArray("files") : jSONArrayOptJSONArray2;
            }
        }
        return jSONArrayOptJSONArray;
    }

    static List<Asset> manifest(JSONObject jSONObject, String str, String str2, long j) {
        String str3;
        String str4;
        long j2;
        validateIdentity(jSONObject, str, str2, j);
        ArrayList arrayList = new ArrayList();
        JSONObject jSONObjectOptJSONObject = jSONObject.optJSONObject("media");
        if (jSONObjectOptJSONObject != null) {
            String str5 = "spotify:track:" + str;
            Iterator<String> itKeys = jSONObjectOptJSONObject.keys();
            int i = 0;
            while (itKeys.hasNext()) {
                int i2 = i + 1;
                if (i >= 32) {
                    break;
                }
                String next = itKeys.next();
                JSONObject jSONObjectOptJSONObject2 = jSONObjectOptJSONObject.optJSONObject(next);
                JSONObject jSONObjectOptJSONObject3 = jSONObjectOptJSONObject2 == null ? null : jSONObjectOptJSONObject2.optJSONObject("item");
                JSONObject jSONObjectOptJSONObject4 = jSONObjectOptJSONObject3 != null ? jSONObjectOptJSONObject3.optJSONObject("metadata") : null;
                if (jSONObjectOptJSONObject4 == null) {
                    str3 = str;
                    str4 = str2;
                    j2 = j;
                } else {
                    boolean zEquals = str5.equals(jSONObjectOptJSONObject4.optString("uri"));
                    if (str5.equals(next) && !zEquals) {
                        throw new IllegalStateException("manifest track identity mismatch");
                    }
                    if (zEquals) {
                        validateIdentity(jSONObjectOptJSONObject4, str, str2, j);
                        if (!ProtectedPolicy.duration(jSONObjectOptJSONObject4.optLong("duration"), j)) {
                            throw new IllegalStateException("manifest duration mismatch");
                        }
                        JSONObject jSONObjectOptJSONObject5 = jSONObjectOptJSONObject3.optJSONObject("manifest");
                        if (jSONObjectOptJSONObject5 != null) {
                            str3 = str;
                            str4 = str2;
                            j2 = j;
                            collect(jSONObjectOptJSONObject5, str3, str4, j2, arrayList, 0);
                        } else {
                            str3 = str;
                            str4 = str2;
                            j2 = j;
                        }
                    } else {
                        str3 = str;
                        str4 = str2;
                        j2 = j;
                    }
                }
                str = str3;
                str2 = str4;
                j = j2;
                i = i2;
            }
        }
        collect(jSONObject, str, str2, j, arrayList, 0);
        arrayList.sort(Comparator.comparingInt(new ToIntFunction() {
            @Override
            public final int applyAsInt(Object obj) {
                return ProtectedAssets.preference(((ProtectedAssets.Asset) obj).format);
            }
        }));
        return arrayList;
    }

    private static void validateIdentity(JSONObject jSONObject, String str, String str2, long j) {
        String str3 = "spotify:track:" + str;
        String[] strArr = {"uri", "track_uri", "trackUri"};
        for (int i = 0; i < 3; i++) {
            String str4 = strArr[i];
            if (jSONObject.has(str4) && !str3.equals(jSONObject.optString(str4))) {
                throw new IllegalStateException("manifest track identity mismatch");
            }
        }
        if (jSONObject.has("track_id") && !str.equals(jSONObject.optString("track_id"))) {
            throw new IllegalStateException("manifest track identity mismatch");
        }
        if (jSONObject.has("trackId") && !str.equals(jSONObject.optString("trackId"))) {
            throw new IllegalStateException("manifest track identity mismatch");
        }
        if (jSONObject.has("gid") && !ProtectedPolicy.gid(jSONObject.optString("gid"), str2)) {
            throw new IllegalStateException("manifest track identity mismatch");
        }
        long jOptLong = jSONObject.optLong("duration_ms", jSONObject.optLong("durationMs", jSONObject.optLong("duration")));
        if (jOptLong > 0 && !ProtectedPolicy.duration(jOptLong, j)) {
            throw new IllegalStateException("manifest duration mismatch");
        }
    }

    private static void collect(Object obj, String str, String str2, long j, List<Asset> list, int i) {
        List<Asset> list2;
        if (i > 6 || list.size() >= 32) {
            return;
        }
        int i2 = 0;
        if (obj instanceof JSONArray) {
            JSONArray jSONArray = (JSONArray) obj;
            while (i2 < Math.min(jSONArray.length(), 64)) {
                collect(jSONArray.opt(i2), str, str2, j, list, i + 1);
                i2++;
            }
            return;
        }
        if (obj instanceof JSONObject) {
            JSONObject jSONObject = (JSONObject) obj;
            String str3 = str;
            String str4 = str2;
            long j2 = j;
            validateIdentity(jSONObject, str3, str4, j2);
            if (jSONObject.has("width") || jSONObject.has("height")) {
                list2 = list;
            } else {
                list2 = list;
                add(list2, jSONObject.optString("file_id", jSONObject.optString("fileId")), jSONObject.optString("format"));
            }
            String[] strArr = {"file_ids_mp4", "fileIdsMp4", "audio_file", "audioFile", "audio_files", "audioFiles", "file", "files", "media_manifest", "mediaManifest", "manifest", "data", "audio"};
            while (i2 < 13) {
                Object objOpt = jSONObject.opt(strArr[i2]);
                if (objOpt != null) {
                    collect(objOpt, str3, str4, j2, list2, i + 1);
                }
                i2++;
                str3 = str;
                str4 = str2;
                j2 = j;
                list2 = list;
            }
        }
    }

    private static void add(List<Asset> list, String str, String str2) {
        if (!ProtectedPolicy.asset(str, str2)) {
            if (!str.matches("[0-9a-fA-F]{40}")) {
                return;
            }
            if (!"10".equals(str2) && !"11".equals(str2)) {
                return;
            }
        }
        Iterator<Asset> it = list.iterator();
        while (it.hasNext()) {
            if (it.next().id.equalsIgnoreCase(str)) {
                return;
            }
        }
        list.add(new Asset(str, str2));
    }

    static String formatLabel(String str) {
        return (str == null || !str.matches("[A-Z0-9_]{1,48}")) ? "unknown" : str;
    }

    public static int preference(String str) {
        if ("10".equals(str) || "MP4_128".equals(str)) {
            return 0;
        }
        return ("11".equals(str) || "MP4_256".equals(str)) ? 1 : 2;
    }
}
