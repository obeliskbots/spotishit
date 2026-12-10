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

import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Framework component for spicy catalog. */
public final class SpicyCatalog {
    public static final int LOOKUP_VERSION=3;
    private static volatile String sharedKey;
    public static String clientKey(Context context){
        String own=context.getSharedPreferences("settings_prefs",0).getString("spicy_client_key","").trim();
        if(own.matches("sl_pk_[A-Za-z0-9_-]{8,480}"))return own;
        String key=sharedKey;if(key!=null)return key;
        synchronized(SpicyCatalog.class){
            if(sharedKey==null)try(InputStream input=context.getAssets().open("spicy/provider.json");ByteArrayOutputStream output=new ByteArrayOutputStream()){
                byte[] buffer=new byte[512];int count;while((count=input.read(buffer))!=-1){if(output.size()+count>4096)throw new IOException("Invalid provider configuration");output.write(buffer,0,count);}
                String value=new JSONObject(new String(output.toByteArray(),StandardCharsets.UTF_8)).optString("publishableClientKey");sharedKey=value.matches("sl_pk_[A-Za-z0-9_-]{8,480}")?value:"";
            }catch(Throwable ignored){sharedKey="";}
            return sharedKey;
        }
    }
    public static boolean usesSharedKey(Context context){return !context.getSharedPreferences("settings_prefs",0).getString("spicy_client_key","").trim().matches("sl_pk_[A-Za-z0-9_-]{8,480}");}
    public static int quality(JSONObject data){
        if(data==null)return 0;
        JSONArray lines=data.optJSONArray("lines");if(lines==null||lines.length()==0)return 0;
        boolean words=false,opposite=false,backing=false;
        for(int i=0;i<lines.length();i++){JSONObject line=lines.optJSONObject(i);if(line==null)continue;JSONArray syllables=line.optJSONArray("words");words|=syllables!=null&&syllables.length()>0;opposite|=line.optBoolean("opposite");JSONArray background=line.optJSONArray("background");backing|=background!=null&&background.length()>0;}
        int rank="Syllable".equals(data.optString("mode"))&&words?300:"Static".equals(data.optString("mode"))?100:200;
        return rank+(data.optBoolean("catalog")?10:0)+(opposite?1:0)+(backing?1:0);
    }
    public static boolean needsLookup(JSONObject data,long now,long forceAfter){return quality(data)==0||data.optInt("providerVersion")<LOOKUP_VERSION||now>=data.optLong("lookupAfter",0)||data.optLong("lookupAt",0)<forceAfter;}
    public static void checkIdentity(JSONObject raw,String requested) throws IOException {
        String id=SpicyData.id(raw.optString("id")),uri=SpicyData.id(raw.optString("uri"));
        if(!id.isEmpty()&&!id.equals(requested)||!uri.isEmpty()&&!uri.equals(requested))throw new IOException("Wrong exact lyric track");
    }
    public static JSONObject local(Context context,String track){
        if(!track.matches("[A-Za-z0-9]{22}"))return null;
        try(InputStream input=context.getAssets().open("spicy/catalog/"+track+".json");ByteArrayOutputStream output=new ByteArrayOutputStream()){
            byte[] buffer=new byte[8192];int count;while((count=input.read(buffer))!=-1){if(output.size()+count>4194304)throw new IOException("Lyrics too large");output.write(buffer,0,count);}
            JSONObject raw=new JSONObject(new String(output.toByteArray(),StandardCharsets.UTF_8));checkIdentity(raw,track);JSONObject data=SpicyData.normalize(raw);if(data==null)return null;
            long now=System.currentTimeMillis();return data.put("catalog",true).put("catalogLocal",true).put("providerVersion",LOOKUP_VERSION).put("lookupAt",now).put("lookupAfter",now+(quality(data)>=300?259200000L:900000L));
        }catch(Throwable ignored){return null;}
    }
}
