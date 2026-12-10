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
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.Log;
import com.music.spotui.LookupLog;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Framework component for spicy data. */
public final class SpicyData {
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(2,2,15,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(24));
    static {WORK.allowCoreThreadTimeOut(true);}
    private static final Map<String, List<Callback>> PENDING = new HashMap<String, List<Callback>>();
    private static final Map<String, Long> MISSES = new HashMap<String, Long>();
    private static volatile long serviceRetry;
    private static volatile long forceAfter;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final android.util.LruCache<String,JSONObject> MEMORY=new android.util.LruCache<String,JSONObject>(2097152){protected int sizeOf(String key,JSONObject value){return Math.max(1,value.toString().length()*2);}};
    private static final Map<Class<?>,Map<String,java.lang.reflect.Method>> METHODS=new HashMap<Class<?>,Map<String,java.lang.reflect.Method>>();
    private static java.lang.reflect.Field playerField,stateField,requestField,sourceField;
    private static java.lang.reflect.Field verifiedClockField;
    private static java.lang.reflect.Method verifiedSnapshotMethod;
    private static final Pattern TRACK_ID=Pattern.compile("(?:spotify:track:|/track/|^)([A-Za-z0-9]{22})(?:[?/:|\\s]|$)");
    public static void trim(){MEMORY.evictAll();}

    /** Receives lyrics, source status, and cache information. */
    public interface Callback { void done(JSONObject data, String status, boolean cached); }

    public static Object call(Object target, String name) {
        if (target == null) return null;
        java.lang.reflect.Method method;
        try {
            synchronized (METHODS) {
                Map<String, java.lang.reflect.Method> methods = METHODS.get(target.getClass());
                if (methods == null) { methods = new HashMap<String, java.lang.reflect.Method>(); METHODS.put(target.getClass(), methods); }
                method = methods.get(name);
                if (method == null) { method = target.getClass().getMethod(name); method.setAccessible(true); methods.put(name, method); }
            }
        } catch (NoSuchMethodException missing) {
            LookupLog.missingMethod(target.getClass(), name, 0);
            return null;
        } catch (Throwable error) {
            return null;
        }
        try { return method.invoke(target); } catch (Throwable error) { return null; }
    }
    public static String string(Object target, String name) {
        Object value = call(target, name);
        return value == null ? "" : String.valueOf(value);
    }
    public static Object player() {
        try {
            if (playerField == null) playerField = Class.forName("com.music.spotui.di.SongPlayer").getField("INSTANCE");
            return playerField.get(null);
        } catch (ClassNotFoundException error) {
            LookupLog.missingClass("com.music.spotui.di.SongPlayer");
            return null;
        } catch (NoSuchFieldException error) {
            LookupLog.missing("field com.music.spotui.di.SongPlayer#INSTANCE");
            return null;
        } catch (Throwable error) { return null; }
    }
    public static Object state() {
        try {
            if (stateField == null) { stateField = Class.forName("com.music.spotui.di.SongPlayer").getDeclaredField("boundState"); stateField.setAccessible(true); }
            return stateField.get(null);
        } catch (ClassNotFoundException error) {
            LookupLog.missingClass("com.music.spotui.di.SongPlayer");
            return null;
        } catch (NoSuchFieldException error) {
            LookupLog.missing("field com.music.spotui.di.SongPlayer#boundState");
            return null;
        } catch (Throwable error) { return null; }
    }
    public static String stateValue(String method) { return string(call(state(), method), "getValue"); }
    public static long position(String method) {
        Object value = call(player(), method);
        return value instanceof Number ? Math.max(0L, ((Number)value).longValue()) : 0L;
    }
    public static long playbackPosition(){
        if(Boolean.TRUE.equals(call(player(),"webPlaybackActive")))try{
            long precise=SpicyStreamClock.position();if(precise>=0)return precise;
            if(verifiedClockField==null){verifiedClockField=Class.forName("com.music.spotui.di.SpotifyWebPlayer").getDeclaredField("verifiedProgressClock");verifiedClockField.setAccessible(true);}
            Object clock=verifiedClockField.get(null);if(clock!=null){if(verifiedSnapshotMethod==null)verifiedSnapshotMethod=clock.getClass().getMethod("snapshot",long.class);Object snapshot=verifiedSnapshotMethod.invoke(clock,android.os.SystemClock.elapsedRealtime());Object value=call(snapshot,"getPositionMs");if(value instanceof Number)return Math.max(0L,((Number)value).longValue());}
        }catch(ClassNotFoundException missing){LookupLog.missingClass("com.music.spotui.di.SpotifyWebPlayer");}
        catch(NoSuchFieldException missing){LookupLog.missing("field com.music.spotui.di.SpotifyWebPlayer#verifiedProgressClock");}
        catch(NoSuchMethodException missing){LookupLog.missing("method "+missing.getMessage());}
        catch(Throwable ignored){}
        return position("getCurrentPosition");
    }
    public static String id(String value) {
        if (value == null) return "";
        Matcher match = TRACK_ID.matcher(value);
        return match.find() ? match.group(1) : "";
    }
    public static String currentId() {
        try {
            if(requestField==null){requestField=Class.forName("com.music.spotui.di.SongPlayer").getDeclaredField("currentRequest");requestField.setAccessible(true);}String result=id(String.valueOf(requestField.get(null)));
            if (!result.isEmpty()) return result;
        } catch (ClassNotFoundException missing) { LookupLog.missingClass("com.music.spotui.di.SongPlayer"); }
        catch (NoSuchFieldException missing) { LookupLog.missing("field com.music.spotui.di.SongPlayer#currentRequest"); }
        catch (Throwable ignored) {}
        Object queue = call(call(state(), "getQueue"), "getValue");
        Object index = call(call(state(), "getSongIndex"), "getValue");
        if (queue instanceof List && index instanceof Number) {
            int i = ((Number)index).intValue();
            if (i >= 0 && i < ((List)queue).size()) return songId(((List)queue).get(i));
        }
        return "";
    }
    public static String currentSource(){
        try{
            if(sourceField==null){sourceField=Class.forName("com.music.spotui.di.SongPlayer").getDeclaredField("currentSource");sourceField.setAccessible(true);}Object value=sourceField.get(null);return value==null?"":String.valueOf(value);
        }catch(ClassNotFoundException missing){LookupLog.missingClass("com.music.spotui.di.SongPlayer");return "";}
        catch(NoSuchFieldException missing){LookupLog.missing("field com.music.spotui.di.SongPlayer#currentSource");return "";}
        catch(Throwable ignored){return "";}
    }
    private static Object selectedSong(){Object queue=call(call(state(),"getQueue"),"getValue"),index=call(call(state(),"getSongIndex"),"getValue");if(queue instanceof List&&index instanceof Number){int position=((Number)index).intValue();if(position>=0&&position<((List)queue).size())return ((List)queue).get(position);}return null;}
    private static String metadata(String value){return value==null?"":value.trim().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);}
    public static boolean displayedReady(String title,String artist){Object song=selectedSong();if(song!=null)return metadata(title).equals(metadata(string(song,"getTitle")))&&metadata(artist).equals(metadata(string(song,"getSinger")));try{if(requestField==null)currentId();String request=String.valueOf(requestField.get(null));int separator=request.indexOf('|');return separator<0||metadata(request.substring(separator+1)).equals(metadata(title+" "+artist));}catch(Throwable ignored){return true;}}
    public static String displayedId(String title,String artist){if(!displayedReady(title,artist))return "";Object song=selectedSong();return song==null?currentId():songId(song);}
    public static long displayedDuration(String title,String artist){if(!displayedReady(title,artist))return 0;Object song=selectedSong();if(song!=null)try{return Math.max(0,Long.parseLong(string(song,"getDurationMs")));}catch(Throwable ignored){}return 0;}
    public static String songId(Object song) {
        for (String field : new String[]{"getSpotifyTrackId", "getId", "getUrl"}) {
            String result = id(string(song, field));
            if (!result.isEmpty()) return result;
        }
        return "";
    }
    public static void prefetch(Object context, Object song) {
        if (!(context instanceof Context) || song == null) return;
        long duration = 0;
        try { duration = Long.parseLong(string(song, "getDurationMs")); } catch (Throwable ignored) {}
        request((Context)context, songId(song), string(song,"getTitle"), string(song,"getSinger"), string(song,"getAlbum"), duration, null);
    }
    public static void awaitDownload(Object context, Object song) {
        if (!(context instanceof Context) || song == null || Looper.myLooper() == Looper.getMainLooper()) { prefetch(context,song); return; }
        final CountDownLatch complete=new CountDownLatch(1);
        request((Context)context,songId(song),string(song,"getTitle"),string(song,"getSinger"),string(song,"getAlbum"),0,new Callback(){public void done(JSONObject data,String status,boolean cached){complete.countDown();}});
        try { complete.await(35,TimeUnit.SECONDS); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    private static String key(String id, String title, String artist, String album, long duration) {
        if (!id.isEmpty()) return id;
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest((title + "|" + artist + "|" + album + "|" + duration / 1000).getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("meta-");
            for (byte b : bytes) out.append(String.format(Locale.ROOT,"%02x", b));
            return out.toString();
        } catch (Throwable e) { throw new IllegalStateException(e); }
    }
    public static void request(Context raw, final String track, final String title, final String artist, final String album, final long duration, Callback callback) {
        if (LyricsImport.begin(raw, track, title, artist, album, duration, callback)) return;
        final Context context=raw.getApplicationContext();
        final String key=key(id(track),title,artist,album,duration);
        if(title.trim().isEmpty()){deliver(callback,null,"Choose a track to see its lyrics",false);return;}
        final JSONObject memory=MEMORY.get(key);
        if(memory!=null&&!SpicyCatalog.needsLookup(memory,System.currentTimeMillis(),forceAfter)){deliver(callback,memory,"",true);return;}
        if(memory!=null)deliver(callback,memory,"",true);
        synchronized(PENDING){
            if(PENDING.containsKey(key)){if(callback!=null)PENDING.get(key).add(callback);return;}
            List<Callback> waiters=new ArrayList<Callback>();if(callback!=null)waiters.add(callback);PENDING.put(key,waiters);
        }
        try{WORK.execute(new Runnable(){public void run(){
            JSONObject data=memory;boolean cached=data!=null,published=memory!=null,updated=false;
            String status="";
            try{
                File directory=new File(context.getFilesDir(),"spicy-lyrics");if(!directory.exists()&&!directory.mkdirs())throw new IOException("Storage unavailable");
                AtomicFile file=new AtomicFile(new File(directory,key+".json"));
                if(data==null)try{
                    JSONObject saved=new JSONObject(new String(file.readFully(),StandardCharsets.UTF_8));
                    JSONObject original=saved.optJSONObject("original");if(original!=null){JSONObject body=original.optJSONObject("Body");if(body!=null&&saved.optJSONObject("attribution")==null)saved.put("attribution",body.has("TTMLUploadMetadata")?body.opt("TTMLUploadMetadata"):body.opt("UploadAttribution"));saved.remove("original");}
                    if(saved.optInt("schema")>=1&&saved.optInt("schema")<=2&&key.equals(saved.optString("key"))&&SpicyCatalog.quality(saved)>0){String savedTrack=saved.optString("trackId");if(savedTrack.isEmpty()||savedTrack.equals(id(track))){data=saved;cached=true;}}
                }catch(Throwable ignored){}
                JSONObject local=SpicyCatalog.local(context,id(track));
                if(local==null){
                    Object currentSong=selectedSong();
                    String songUrl=currentSong!=null?string(currentSong,"getUrl"):"";
                    String lrcText=com.music.spotui.local.LocalLibraryStore.readSiblingLrc(songUrl);
                    if(lrcText!=null&&!lrcText.trim().isEmpty()){
                        local=TtmlLyrics.parseLrc(lrcText,"Local LRC");
                    }
                }
                if(local!=null&&(SpicyCatalog.quality(local)>SpicyCatalog.quality(data)||SpicyCatalog.quality(local)==SpicyCatalog.quality(data)&&data.optInt("providerVersion")<SpicyCatalog.LOOKUP_VERSION)){data=local;cached=true;updated=true;Log.i("SpicyLyrics","Imported desktop sync "+key+" mode="+data.optString("mode"));}
                if(data!=null&&!published){JSONObject preview=new JSONObject(data.toString());MEMORY.put(key,preview);List<Callback> listeners;synchronized(PENDING){listeners=new ArrayList<Callback>(PENDING.get(key));}for(Callback listener:listeners)deliver(listener,preview,"",true);published=true;}
                ConnectivityManager cm=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
                NetworkCapabilities caps=cm==null?null:cm.getNetworkCapabilities(cm.getActiveNetwork());boolean online=caps!=null&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                long now=System.currentTimeMillis();boolean due=SpicyCatalog.needsLookup(data,now,forceAfter),providerFailed=false;
                if(due&&online){
                    Long miss;synchronized(MISSES){miss=MISSES.get(key);}
                    if(miss==null||now-miss>60000L){
                        JSONObject candidate=null;
                        if(!id(track).isEmpty()){
                            if(now>serviceRetry)try{candidate=spicy(context,id(track));}catch(Throwable error){providerFailed=true;status=providerStatus(error);Log.w("SpicyLyrics",status);}
                            else providerFailed=true;
                        }
                        if(candidate!=null&&SpicyCatalog.quality(candidate)>=SpicyCatalog.quality(data)){data=candidate;cached=false;updated=true;}
                        if(data==null&&com.music.spotui.stream.PluginLyricsBridge.hasEnabledLyricsProvider()){try{data=com.music.spotui.stream.PluginLyricsBridge.fetchLyricsJson(id(track),title,artist,album,duration);updated=data!=null;cached=false;}catch(Throwable error){Log.w("SpicyLyrics","Plugin lyrics lookup failed: "+error.getClass().getSimpleName());}}
                        if(data==null&&!id(track).isEmpty())try{data=spotify(context,id(track));updated=data!=null;cached=false;}catch(Throwable error){Log.w("SpicyLyrics","Spotify lookup failed: "+error.getClass().getSimpleName());}
                        if(data==null)try{data=lrclib(title,artist,album,duration);updated=data!=null;cached=false;}catch(Throwable error){status="Couldn’t connect. Tap Retry when you’re online.";}
                        if(data!=null)data.put("providerVersion",SpicyCatalog.LOOKUP_VERSION).put("lookupAt",now).put("lookupAfter",Math.max(serviceRetry,now+(providerFailed?60000L:SpicyCatalog.quality(data)>=300?259200000L:900000L)));
                        else if(!providerFailed)synchronized(MISSES){if(MISSES.size()>=128)MISSES.clear();MISSES.put(key,now);}
                    }
                }else if(data==null&&!online)status="These lyrics haven’t been saved yet. Connect once to download them.";
                if(data!=null&&SpicyCatalog.quality(data)>0){
                    data.put("schema",2).put("key",key).put("trackId",id(track)).put("title",title).put("artist",artist).put("album",album);if(updated||!data.has("savedAt"))data.put("savedAt",now);
                    FileOutputStream output=null;try{output=file.startWrite();output.write(data.toString().getBytes(StandardCharsets.UTF_8));file.finishWrite(output);}catch(Throwable error){if(output!=null)file.failWrite(output);data.put("unsaved",true);status="Lyrics loaded · couldn’t save offline";}
                    data=new JSONObject(data.toString());MEMORY.put(key,data);Log.i("SpicyLyrics","Ready "+key+" "+summary(data));
                }else data=null;
            }catch(Throwable error){status="Couldn’t load lyrics. Tap Retry.";Log.w("SpicyLyrics","Load failed: "+error.getClass().getSimpleName());}
            List<Callback> listeners;synchronized(PENDING){listeners=PENDING.remove(key);}
            if(data==null&&status.isEmpty())status="Lyrics weren’t found in the available sources. You can try again.";
            if(listeners!=null&&(!published||updated||data==null||!status.isEmpty()))for(Callback listener:listeners)deliver(listener,data,status,cached);
        }});}catch(RejectedExecutionException ignored){List<Callback> listeners;synchronized(PENDING){listeners=PENDING.remove(key);}if(listeners!=null&&memory==null)for(Callback listener:listeners)deliver(listener,null,"Lyrics are busy. Tap Retry in a moment.",false);}
    }
    public static String summary(JSONObject data){
        int words=0,backing=0,opposing=0;JSONArray lines=data.optJSONArray("lines");if(lines!=null)for(int i=0;i<lines.length();i++){JSONObject line=lines.optJSONObject(i);if(line==null)continue;JSONArray timed=line.optJSONArray("words");words+=timed==null?0:timed.length();opposing+=line.optBoolean("opposite")?1:0;JSONArray backgrounds=line.optJSONArray("background");backing+=backgrounds==null?0:backgrounds.length();if(backgrounds!=null)for(int b=0;b<backgrounds.length();b++){JSONObject background=backgrounds.optJSONObject(b);JSONArray backgroundWords=background==null?null:background.optJSONArray("words");words+=backgroundWords==null?0:backgroundWords.length();}}
        return "mode="+data.optString("mode")+" source="+data.optString("source")+" leads="+(lines==null?0:lines.length())+" backing="+backing+" opposing="+opposing+" syllables="+words;
    }
    public static void retry(){forceAfter=System.currentTimeMillis();MEMORY.evictAll();synchronized(MISSES){MISSES.clear();}}
    public static boolean needsRefresh(JSONObject data){return data!=null&&SpicyCatalog.needsLookup(data,System.currentTimeMillis(),forceAfter);}
    private static String providerStatus(Throwable error){String message=String.valueOf(error.getMessage());if(message.equals("Spicy catalog connection required"))return "Connect Spicy Lyrics to load uncached community syncs.";Matcher code=Pattern.compile("HTTP ([0-9]{3})").matcher(message);return code.find()?"Spicy Lyrics returned HTTP "+code.group(1)+". Check the client key and native access setting.":"Spicy Lyrics couldn’t be reached. Try again shortly.";}
    private static void deliver(final Callback cb, final JSONObject data, final String status, final boolean cached) {
        if (cb != null) MAIN.post(new Runnable(){ public void run(){ cb.done(data,status,cached); }});
    }
    private static JSONObject spicy(Context context,String track) throws Exception {
        String token=SpicyCatalog.clientKey(context);
        if(!token.startsWith("sl_pk_"))throw new IOException("Spicy catalog connection required");
        return parseDeveloperResponse(new JSONObject(http("https://api.spicylyrics.org/v1/lyrics/"+track,null,token)),track);
    }
    public static JSONObject parseDeveloperResponse(JSONObject response,String track) throws Exception {
        int code=response.optInt("Status");
        if(code==429||code==503)serviceRetry=System.currentTimeMillis()+60000L;
        if(code==404)return null;if(code!=200)throw new IOException("Lyrics catalogue HTTP "+code);
        JSONObject body=response.getJSONObject("Body");SpicyCatalog.checkIdentity(body,track);JSONObject data=normalize(body);
        return data==null?null:data.put("catalog",true).put("catalogRemote",true).put("providerVersion",SpicyCatalog.LOOKUP_VERSION);
    }
    public static JSONObject parseSpicyQuery(JSONObject response,String track) throws Exception {
        JSONArray queries=response.optJSONArray("queries");if(queries==null)throw new IOException("Invalid lyric query response");
        for(int i=0;i<queries.length();i++){
            JSONObject query=queries.getJSONObject(i);if(!"lyrics".equals(query.optString("operation"))&&!"0".equals(query.optString("operationId")))continue;
            JSONObject result=query.getJSONObject("result");int status=result.optInt("httpStatus");if(status==404)return null;
            if(status==429||status==503)serviceRetry=System.currentTimeMillis()+60000L;if(status!=200)throw new IOException("Lyrics catalogue HTTP "+status);
            Object body=result.opt("data");if(body instanceof JSONArray)body=unpack((JSONArray)body);else if(body instanceof String)body=new JSONObject((String)body);
            if(body==null||body==JSONObject.NULL)return null;if(!(body instanceof JSONObject))throw new IOException("Invalid lyric body");
            SpicyCatalog.checkIdentity((JSONObject)body,track);JSONObject data=normalize((JSONObject)body);
            return data==null?null:data.put("catalog",true).put("providerVersion",2);
        }
        throw new IOException("Missing lyric query result");
    }
    private static Object suspend(final Object target,String name,Object... arguments) throws Exception {
        final Class<?> continuation=Class.forName("kotlin.coroutines.Continuation");
        final Object empty=Class.forName("kotlin.coroutines.EmptyCoroutineContext").getField("INSTANCE").get(null);
        final CountDownLatch latch=new CountDownLatch(1);final Object[] result=new Object[1];
        Object callback=java.lang.reflect.Proxy.newProxyInstance(continuation.getClassLoader(),new Class[]{continuation},new java.lang.reflect.InvocationHandler(){public Object invoke(Object proxy,java.lang.reflect.Method method,Object[] args){if(method.getName().equals("getContext"))return empty;if(method.getName().equals("resumeWith")){result[0]=args[0];latch.countDown();}return null;}});
        java.lang.reflect.Method selected=null;for(java.lang.reflect.Method method:target.getClass().getMethods())if(method.getName().equals(name)&&method.getParameterTypes().length==arguments.length+1){selected=method;break;}
        if(selected==null)throw new NoSuchMethodException(name);Object[] args=Arrays.copyOf(arguments,arguments.length+1);args[arguments.length]=callback;
        Object immediate=selected.invoke(target,args);
        if(immediate!=null&&immediate.toString().equals("COROUTINE_SUSPENDED")){if(!latch.await(20,TimeUnit.SECONDS))throw new IOException("Spotify timeout");immediate=result[0];}
        if(immediate!=null&&immediate.getClass().getName().equals("kotlin.Result"))immediate=immediate.getClass().getMethod("unbox-impl").invoke(immediate);
        if(immediate!=null&&immediate.getClass().getName().contains("Result$Failure"))throw new IOException("Spotify lyrics lookup failed");
        return immediate;
    }
    private static JSONObject spotify(Context context,String track) throws Exception {
        Class<?> provider=Class.forName("com.music.spotui.data.api.SpotifyTokenProvider");
        suspend(provider.getField("INSTANCE").get(null),"ensureToken",context);
        Class<?> type=Class.forName("com.metrolist.spotify.Spotify");Object lyric=suspend(type.getField("INSTANCE").get(null),"lyrics-gIAlu-s",track);
        Object raw=call(lyric,"getLines");if(!(raw instanceof List)||((List)raw).isEmpty())return null;boolean synced=Boolean.TRUE.equals(call(lyric,"getSynced"));JSONArray lines=new JSONArray();
        for(Object line:(List)raw){String text=string(line,"getWords");Object start=call(line,"getStartMs");if(!text.trim().isEmpty())lines.put(new JSONObject().put("text",text).put("start",synced&&start instanceof Number?((Number)start).longValue():-1).put("end",synced&&start instanceof Number?((Number)start).longValue()+5000:-1));}
        for(int i=0;i+1<lines.length();i++)if(synced)lines.getJSONObject(i).put("end",lines.getJSONObject(i+1).optLong("start"));
        return lines.length()==0?null:new JSONObject().put("mode",synced?"Line":"Static").put("source","Spotify").put("lines",lines);
    }
    private static String http(String address, String body, String token) throws Exception {
        HttpURLConnection connection=(HttpURLConnection)new URL(address).openConnection();
        connection.setConnectTimeout(10000); connection.setReadTimeout(15000);
        connection.setRequestProperty("User-Agent","Spotishit/1.8.288 (Spicy Player-compatible lyrics client)");
        connection.setRequestProperty("Accept","application/json");
        if(token!=null&&token.startsWith("sl_pk_"))connection.setRequestProperty("Authorization","Bearer "+token);
        try {
            if (body != null) {
                connection.setRequestMethod("POST"); connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type","application/json");
                connection.setRequestProperty("X-mode","2");
                connection.setRequestProperty("SpicyLyrics-Version","6.3.142");
                connection.setRequestProperty("SpicyLyrics-WebAuth","Bearer " + token);
                try(OutputStream output=connection.getOutputStream()) { output.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            int code=connection.getResponseCode();
            if (code == 404) return "{\"Status\":404}";
            if (code != 200) { if(code==429 || code==503) serviceRetry=System.currentTimeMillis()+60000L; throw new IOException("HTTP " + code); }
            try(InputStream input=connection.getInputStream(); ByteArrayOutputStream output=new ByteArrayOutputStream()) {
                byte[] buffer=new byte[8192]; int n;
                while ((n=input.read(buffer))!=-1) { if (output.size()+n > 4194304) throw new IOException("Response too large"); output.write(buffer,0,n); }
                return new String(output.toByteArray(),StandardCharsets.UTF_8);
            }
        } finally { connection.disconnect(); }
    }
    private static JSONObject lrclib(String title,String artist,String album,long duration) throws Exception {
        String clean=title.replaceAll("(?i)\\s*\\((?:feat\\.?|ft\\.?).*?\\)","").trim();
        String primary=artist.split(",| feat\\. | & ",2)[0].trim();
        JSONObject raw=null;
        for(String[] query:new String[][]{{title,artist},{clean,primary}}){
            String address="https://lrclib.net/api/get?track_name="+URLEncoder.encode(query[0],"UTF-8")+"&artist_name="+URLEncoder.encode(query[1],"UTF-8");
            if(duration>0)address+="&duration="+duration/1000;
            JSONObject found=new JSONObject(http(address,null,null));
            if(found.has("id")&&(duration==0||Math.abs(found.optDouble("duration")-duration/1000.0)<4)){raw=found;break;}
        }
        if(raw==null)return null;
        if(raw.optBoolean("instrumental")) return new JSONObject().put("mode","Instrumental").put("source","LRCLIB").put("lines",new JSONArray().put(new JSONObject().put("text","Instrumental").put("start",0).put("end",duration)));
        String synced=raw.optString("syncedLyrics","");
        JSONArray lines=new JSONArray();
        Pattern timing=Pattern.compile("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\]");
        if(!synced.isEmpty()) {
            for(String line:synced.split("\\r?\\n")) {
                Matcher match=timing.matcher(line); List<Long> times=new ArrayList<Long>(); int end=0;
                while(match.find()) { times.add(Math.round((Long.parseLong(match.group(1))*60+Double.parseDouble(match.group(2)))*1000)); end=match.end(); }
                String text=line.substring(end).trim();
                if(!text.isEmpty()) for(Long time:times) lines.put(new JSONObject().put("text",text).put("start",time).put("end",time+5000));
            }
        } else for(String text:raw.optString("plainLyrics","").split("\\r?\\n")) if(!text.trim().isEmpty()) lines.put(new JSONObject().put("text",text).put("start",-1).put("end",-1));
        if(lines.length()==0) return null;
        List<JSONObject> ordered=new ArrayList<JSONObject>(); for(int i=0;i<lines.length();i++) ordered.add(lines.getJSONObject(i));
        Collections.sort(ordered,new Comparator<JSONObject>() { public int compare(JSONObject a,JSONObject b){ return Long.compare(a.optLong("start"),b.optLong("start")); }});
        lines=new JSONArray(); for(int i=0;i<ordered.size();i++) { JSONObject line=ordered.get(i); if(i+1<ordered.size() && !synced.isEmpty()) line.put("end",ordered.get(i+1).optLong("start")); lines.put(line); }
        return new JSONObject().put("mode",synced.isEmpty()?"Static":"Line").put("source","LRCLIB").put("lines",lines);
    }
    public static JSONObject normalize(JSONObject raw) throws Exception {
        JSONArray content=raw.optJSONArray("Content");if(content==null&&"Static".equals(raw.optString("Type")))content=raw.optJSONArray("Lines");if(content==null)return null;
        JSONArray lines=new JSONArray();
        String mode=raw.optString("Type","Static");
        for(int i=0;i<content.length();i++) {
            Object item=content.get(i); JSONObject line=item instanceof JSONObject?(JSONObject)item:new JSONObject().put("Text",String.valueOf(item));
            JSONObject lead=line.optJSONObject("Lead");
            JSONObject normalized=group(lead==null?line:lead,mode);
            if(normalized.optString("text").trim().isEmpty()) continue;
            normalized.put("opposite",line.optBoolean("OppositeAligned"));
            JSONArray background=line.optJSONArray("Background");
            if(background!=null) { JSONArray result=new JSONArray(); for(int b=0;b<background.length();b++) result.put(group(background.getJSONObject(b),mode)); normalized.put("background",result); }
            lines.put(normalized);
        }
        if(lines.length()==0) return null;
        String source=raw.optString("source","");String provider=source.equals("spotify")||source.equals("spt")?"Spotify":source.equals("apple_music")||source.equals("aml")?"Apple Music":source.equals("spicy_lyrics")||source.equals("spl")?"Spicy Lyrics":"Unknown source";
        return new JSONObject().put("mode",mode).put("source",provider).put("provider",source).put("attribution",raw.optJSONObject("TTMLUploadMetadata")!=null?raw.opt("TTMLUploadMetadata"):raw.opt("UploadAttribution")).put("credits",raw.opt("SongWriters")).put("lines",lines);
    }
    private static JSONObject group(JSONObject raw,String mode) throws Exception {
        JSONArray words=raw.optJSONArray("Syllables");
        JSONArray normalized=new JSONArray(); StringBuilder text=new StringBuilder(); StringBuilder roman=new StringBuilder();
        if(words!=null) for(int i=0;i<words.length();i++) {
            JSONObject word=words.getJSONObject(i); String part=word.optString("Text","");
            if(part.isEmpty()) continue;
            int from=text.length(),romanFrom=roman.length(); text.append(part); roman.append(word.optString("TransliteratedText",part));
            normalized.put(new JSONObject().put("from",from).put("to",text.length()).put("romanFrom",romanFrom).put("romanTo",roman.length()).put("start",ms(word,"StartTime")).put("end",ms(word,"EndTime")));
            if(!word.optBoolean("IsPartOfWord") && i+1<words.length()) { text.append(' '); roman.append(' '); }
        }
        if(words==null) { text.append(raw.optString("Text","")); roman.append(raw.optString("TransliteratedText",text.toString())); }
        long start=mode.equals("Static")?-1:ms(raw,"StartTime"); long end=mode.equals("Static")?-1:ms(raw,"EndTime");
        if(normalized.length()>0) { if(!raw.has("StartTime")) start=normalized.getJSONObject(0).optLong("start"); if(!raw.has("EndTime")) end=normalized.getJSONObject(normalized.length()-1).optLong("end"); }
        return new JSONObject().put("text",text.toString()).put("roman",roman.toString()).put("start",start).put("end",Math.max(start,end)).put("words",normalized);
    }
    private static long ms(JSONObject object,String key) { return Math.max(0L,Math.round(object.optDouble(key,0)*1000)); }
    public static Object unpack(JSONArray data) throws Exception {
        if(data.length()!=2 || data.optJSONArray(0)==null || data.optJSONArray(1)==null) throw new IOException("Invalid packed lyrics");
        Decoder decoder=new Decoder(data.getJSONArray(0),data.getJSONArray(1)); Object result=decoder.read(0);
        if(decoder.cursor!=decoder.stream.length()) throw new IOException("Trailing data"); return result;
    }
    private static final class Decoder {
        final JSONArray values,stream; int cursor,operations;
        Decoder(JSONArray a,JSONArray b) throws Exception { values=a;stream=b; if(a.length()>100000 || b.length()>1000000) throw new IOException("Packed lyrics too large"); }
        int next() throws Exception { if(cursor>=stream.length() || ++operations>1000000) throw new IOException("Invalid stream"); Object n=stream.get(cursor++); if(!(n instanceof Number) || ((Number)n).doubleValue()!=((Number)n).intValue()) throw new IOException("Invalid opcode"); return ((Number)n).intValue(); }
        int count() throws Exception { int n=next(); if(n<0 || n>100000 || n>stream.length()-cursor) throw new IOException("Invalid length"); return n; }
        String key() throws Exception { int ptr=next(); Object key=values.get(ptr); if(!(key instanceof String) || key.equals("__proto__") || key.equals("prototype") || key.equals("constructor")) throw new IOException("Invalid key"); return (String)key; }
        Object read(int depth) throws Exception {
            if(depth>128) throw new IOException("Too deep"); int op=next(); if(op>=0) return values.get(op);
            if(op==-4) return new JSONArray(); if(op==-5) return new JSONArray().put(read(depth+1)); if(op==-6) return new JSONObject();
            if(op==-1) { int n=count(); String[] keys=new String[n]; for(int i=0;i<n;i++) keys[i]=key(); JSONObject object=new JSONObject(); for(String k:keys) object.put(k,read(depth+1)); return object; }
            if(op==-2) { int n=count(); JSONArray array=new JSONArray(); for(int i=0;i<n;i++) array.put(read(depth+1)); return array; }
            if(op==-3) { int n=count(),m=count(); if((long)n*m>1000000) throw new IOException("Too many values"); String[] keys=new String[m]; for(int i=0;i<m;i++) keys[i]=key(); JSONArray array=new JSONArray(); for(int i=0;i<n;i++){JSONObject object=new JSONObject(); for(String k:keys)object.put(k,read(depth+1));array.put(object);}return array; }
            throw new IOException("Unknown opcode");
        }
    }
}
