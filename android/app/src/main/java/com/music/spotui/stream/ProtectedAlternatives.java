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

import android.util.Log;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class ProtectedAlternatives {
    static final String ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    static final int MAX_ALTERNATIVES = 3;
    static final String TAG = "SpotifyProtected";

    private ProtectedAlternatives() {
    }

    static String trackId(String str) {
        if (str == null || !str.matches("[0-9a-fA-F]{32}")) {
            return null;
        }
        BigInteger bigInteger = new BigInteger(str, 16);
        BigInteger bigIntegerValueOf = BigInteger.valueOf(62L);
        StringBuilder sb = new StringBuilder();
        while (bigInteger.signum() > 0) {
            BigInteger[] bigIntegerArrDivideAndRemainder = bigInteger.divideAndRemainder(bigIntegerValueOf);
            sb.append(ALPHABET.charAt(bigIntegerArrDivideAndRemainder[1].intValue()));
            bigInteger = bigIntegerArrDivideAndRemainder[0];
        }
        while (sb.length() < 22) {
            sb.append('0');
        }
        return sb.reverse().toString();
    }

    static String formats(JSONObject jSONObject) {
        JSONArray jSONArrayOptJSONArray = jSONObject == null ? null : jSONObject.optJSONArray("file");
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (jSONArrayOptJSONArray != null && i < jSONArrayOptJSONArray.length() && i < 8) {
            JSONObject jSONObjectOptJSONObject = jSONArrayOptJSONArray.optJSONObject(i);
            String strOptString = jSONObjectOptJSONObject == null ? "" : jSONObjectOptJSONObject.optString("format");
            StringBuilder sbAppend = sb.append(i != 0 ? "," : "");
            if (!strOptString.matches("[A-Z0-9_]{1,48}")) {
                strOptString = "unknown";
            }
            sbAppend.append(strOptString);
            i++;
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    static boolean relinked(JSONObject jSONObject) {
        if (jSONObject == null) {
            return false;
        }
        JSONArray jSONArrayOptJSONArray = jSONObject.optJSONArray("file");
        return (jSONArrayOptJSONArray == null || jSONArrayOptJSONArray.length() == 0) && !gids(jSONObject).isEmpty();
    }

    static List<String> gids(JSONObject jSONObject) {
        ArrayList arrayList = new ArrayList();
        JSONArray jSONArrayOptJSONArray = jSONObject == null ? null : jSONObject.optJSONArray("alternative");
        if (jSONArrayOptJSONArray == null) {
            return arrayList;
        }
        for (int i = 0; i < jSONArrayOptJSONArray.length() && arrayList.size() < MAX_ALTERNATIVES; i++) {
            JSONObject jSONObjectOptJSONObject = jSONArrayOptJSONArray.optJSONObject(i);
            String strOptString = jSONObjectOptJSONObject == null ? "" : jSONObjectOptJSONObject.optString("gid");
            if (strOptString.matches("[0-9a-fA-F]{32}") && !arrayList.contains(strOptString.toLowerCase())) {
                arrayList.add(strOptString.toLowerCase());
            }
        }
        return arrayList;
    }

    static List<String> supported(JSONObject jSONObject, long j) {
        ArrayList arrayList = new ArrayList();
        if (jSONObject == null) {
            return arrayList;
        }
        long jOptLong = jSONObject.optLong("duration");
        if (jOptLong > 0 && j > 0 && !ProtectedPolicy.duration(jOptLong, j)) {
            return arrayList;
        }
        JSONArray jSONArrayOptJSONArray = jSONObject.optJSONArray("file");
        int i = Integer.MAX_VALUE;
        for (int i2 = 0; jSONArrayOptJSONArray != null && i2 < jSONArrayOptJSONArray.length(); i2++) {
            JSONObject jSONObjectOptJSONObject = jSONArrayOptJSONArray.optJSONObject(i2);
            if (jSONObjectOptJSONObject != null && ProtectedPolicy.asset(jSONObjectOptJSONObject.optString("file_id"), jSONObjectOptJSONObject.optString("format"))) {
                String strOptString = jSONObjectOptJSONObject.optString("file_id");
                if (!arrayList.contains(strOptString)) {
                    int bitrate = Drmare.formatBitrate(jSONObjectOptJSONObject.optString("format"));
                    if (bitrate > 0 && bitrate < i) {
                        arrayList.add(0, strOptString);
                        i = bitrate;
                    } else {
                        arrayList.add(strOptString);
                    }
                }
            }
        }
        return arrayList;
    }

    static void protectedAssets(List<String> list, String str, String str2, long j) {
        if (list == null || !list.isEmpty() || str == null || str2 == null || str2.isEmpty()) {
            return;
        }
        try {
            String strGid = Drmare.gid(str);
            if (strGid == null) {
                return;
            }
            JSONObject jSONObject = new JSONObject(Drmare.metadata(strGid, str2));
            if (relinked(jSONObject)) {
                for (String str3 : gids(jSONObject)) {
                    JSONObject jSONObject2 = new JSONObject(Drmare.metadata(str3, str2));
                    List<String> listSupported = supported(jSONObject2, j);
                    String str4 = "metadata";
                    String strTrackId = trackId(str3);
                    if (listSupported.isEmpty() && strTrackId != null) {
                        str4 = "manifest";
                        try {
                            for (ProtectedAssets.Asset asset : ProtectedAssets.manifest(new JSONObject(Drmare.manifest(strTrackId, "file_ids_mp4", str2)), strTrackId, str3, j)) {
                                if (asset.id != null && !listSupported.contains(asset.id)) {
                                    listSupported.add(asset.id);
                                }
                            }
                        } catch (Throwable th) {
                            Log.w(TAG, "relinked track=" + str + " alternative manifest unavailable " + th.getClass().getSimpleName());
                        }
                    }
                    for (String str5 : listSupported) {
                        if (!list.contains(str5)) {
                            list.add(str5);
                        }
                    }
                    Log.i(TAG, "relinked track=" + str + " alternative=" + strTrackId + " formats=" + formats(jSONObject2) + " route=" + str4 + " assets=" + listSupported.size());
                    if (!list.isEmpty()) {
                        return;
                    }
                }
            }
        } catch (Throwable th2) {
            Log.w(TAG, "relinked alternative lookup failed track=" + str + " " + th2.getClass().getSimpleName());
        }
    }

    static void streamAssets(List<String> list, String str, String str2) {
        if (list == null || str == null || str2 == null || str2.isEmpty()) {
            return;
        }
        try {
            JSONObject jSONObject = new JSONObject(str);
            if (relinked(jSONObject)) {
                long jOptLong = jSONObject.optLong("duration");
                int i = 0;
                for (String str3 : gids(jSONObject)) {
                    String strMetadata = Drmare.metadata(str3, str2);
                    long jOptLong2 = new JSONObject(strMetadata).optLong("duration");
                    if (jOptLong2 <= 0 || jOptLong <= 0 || ProtectedPolicy.duration(jOptLong2, jOptLong)) {
                        ArrayList<String> arrayList = new ArrayList(Drmare.fileIds(strMetadata));
                        String strTrackId = trackId(str3);
                        if (arrayList.isEmpty() && strTrackId != null) {
                            String[] strArr = {"file_ids_mp4", ""};
                            for (int i2 = 0; i2 < 2; i2++) {
                                try {
                                    arrayList.addAll(Drmare.fileIds(Drmare.manifest(strTrackId, strArr[i2], str2)));
                                } catch (Throwable th) {
                                }
                            }
                        }
                        for (String str4 : arrayList) {
                            if (str4 != null && str4.matches("[0-9a-fA-F]{40}") && !list.contains(str4)) {
                                list.add(str4);
                                i++;
                            }
                        }
                    }
                }
                Log.i("NbStream", "backup relinked alternatives assets=" + i);
            }
        } catch (Throwable th2) {
            Log.w("NbStream", "backup relinked alternatives unavailable " + th2.getClass().getSimpleName());
        }
    }
}
