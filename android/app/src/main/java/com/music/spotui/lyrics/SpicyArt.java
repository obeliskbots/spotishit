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
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.LruCache;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Framework component for spicy art. */
public final class SpicyArt {
    /** Receives the result of artwork preparation. */
    public interface Callback {void ready(Entry entry);}
    /** Holds a cached artwork image and its browser URL. */
    public static final class Entry {
        public final String address,url;
        public final Bitmap blurred;
        final byte[] jpeg;
        Entry(String address,byte[] jpeg,Bitmap blurred){this.address=address;this.url="file:///android_asset/spicy/art/"+key(address)+".jpg";this.jpeg=jpeg;this.blurred=blurred;}
    }
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor WORK=new ThreadPoolExecutor(2,2,15,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(8));
    static {WORK.allowCoreThreadTimeOut(true);}
    private static final LruCache<String,Entry> CACHE=new LruCache<String,Entry>(2097152){protected int sizeOf(String key,Entry entry){return entry.jpeg.length+entry.blurred.getAllocationByteCount();}};
    private static final Map<String,List<Callback>> PENDING=new HashMap<String,List<Callback>>();
    private static final Map<String,Long> FAILED=new HashMap<String,Long>();
    private static Context app;
    private static String offered="";
    private static final Semaphore COPIES=new Semaphore(2);
    public static void attach(Context context){app=context.getApplicationContext();}
    public static String address(){return SpicyData.stateValue("getCoverUri").replace("spotify:image:","https://i.scdn.co/image/");}
    public static Entry cached(String address){return CACHE.get(address);}

    /** Returns a copy of the original encoded cover already available to the lyrics screen. */
    public static byte[] cachedCover(Context context, String address) {
        Entry memory = cached(address);
        if (memory != null) return memory.jpeg.clone();
        File file = new File(new File(context.getCacheDir(), "spicy-art-v2"), key(address) + ".jpg");
        try {
            if (file.length() > 0 && file.length() <= 2 * 1024 * 1024) {
                return new AtomicFile(file).readFully();
            }
        } catch (IOException ignored) { }
        return null;
    }
    public static void trim(){CACHE.evictAll();offered="";}
    private static String key(String address){try{byte[] digest=MessageDigest.getInstance("SHA-256").digest(address.getBytes(StandardCharsets.UTF_8));StringBuilder key=new StringBuilder();for(byte value:digest){key.append(Character.forDigit((value>>>4)&15,16));key.append(Character.forDigit(value&15,16));}return key.toString();}catch(Exception error){throw new IllegalStateException(error);}}
    public static void offer(final String raw,Bitmap source){
        final String address=raw==null?"":raw.replace("spotify:image:","https://i.scdn.co/image/");
        if(app==null||source==null||source.isRecycled()||!address.startsWith("https://")||address.equals(offered)||cached(address)!=null)return;
        if(!COPIES.tryAcquire())return;
        offered=address;
        int width=source.getWidth(),height=source.getHeight();
        float scale=Math.min(1f,512f/Math.max(width,height));
        final Bitmap copy;try{Bitmap scaled=Bitmap.createScaledBitmap(source,Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)),true);copy=scaled.copy(Bitmap.Config.ARGB_8888,false);if(scaled!=source)scaled.recycle();if(copy==null)throw new IllegalStateException("Artwork copy unavailable");}catch(Throwable ignored){COPIES.release();offered="";return;}
        try{WORK.execute(new Runnable(){public void run(){try{ByteArrayOutputStream bytes=new ByteArrayOutputStream();copy.compress(Bitmap.CompressFormat.JPEG,90,bytes);Entry entry=make(address,bytes.toByteArray());CACHE.put(address,entry);complete(address,entry);}catch(Throwable ignored){}finally{copy.recycle();COPIES.release();}}});}catch(RejectedExecutionException ignored){copy.recycle();COPIES.release();offered="";}
    }
    public static void request(Context context,final String address,Callback callback){
        attach(context);
        Entry saved=cached(address);if(saved!=null){if(callback!=null)callback.ready(saved);return;}
        if(!address.startsWith("https://"))return;
        synchronized(PENDING){
            Long failed=FAILED.get(address);if(failed!=null&&android.os.SystemClock.uptimeMillis()-failed<30000)return;
            List<Callback> waiters=PENDING.get(address);
            if(waiters!=null){if(callback!=null)waiters.add(callback);return;}
            waiters=new ArrayList<Callback>();if(callback!=null)waiters.add(callback);PENDING.put(address,waiters);
        }
        try{WORK.execute(new Runnable(){public void run(){Entry entry=null;HttpURLConnection connection=null;try{
            entry=cached(address);
            if(entry==null){File directory=new File(app.getCacheDir(),"spicy-art-v2");directory.mkdirs();AtomicFile file=new AtomicFile(new File(directory,key(address)+".jpg"));byte[] bytes=null;
                try{bytes=file.readFully();}catch(IOException ignored){}
                if(bytes==null){connection=(HttpURLConnection)new URL(address).openConnection();connection.setConnectTimeout(5000);connection.setReadTimeout(5000);try(InputStream input=connection.getInputStream()){bytes=read(input);}
                    BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(options.outWidth<=0||options.outHeight<=0)throw new IOException("Invalid artwork");
                    options.inJustDecodeBounds=false;options.inSampleSize=Math.max(1,Integer.highestOneBit(Math.max(options.outWidth,options.outHeight)/512));Bitmap bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(bitmap==null)throw new IOException("Invalid artwork");ByteArrayOutputStream output=new ByteArrayOutputStream();bitmap.compress(Bitmap.CompressFormat.JPEG,90,output);bitmap.recycle();bytes=output.toByteArray();
                    FileOutputStream outputFile=null;try{outputFile=file.startWrite();outputFile.write(bytes);file.finishWrite(outputFile);}catch(IOException error){if(outputFile!=null)file.failWrite(outputFile);}prune(directory);
                }
                entry=make(address,bytes);CACHE.put(address,entry);
            }
        }catch(Throwable ignored){synchronized(PENDING){if(FAILED.size()>32)FAILED.clear();FAILED.put(address,android.os.SystemClock.uptimeMillis());}}finally{if(connection!=null)connection.disconnect();complete(address,entry);}}});}catch(RejectedExecutionException ignored){complete(address,null);}
    }
    private static Entry make(String address,byte[] bytes)throws IOException{
        BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(options.outWidth<=0||options.outHeight<=0||options.outWidth>8192||options.outHeight>8192)throw new IOException("Invalid artwork dimensions");options.inJustDecodeBounds=false;options.inSampleSize=Math.max(1,Integer.highestOneBit(Math.max(options.outWidth,options.outHeight)/128));
        Bitmap source=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(source==null)throw new IOException("Invalid artwork");Bitmap small=Bitmap.createScaledBitmap(source,128,128,true);if(source!=small)source.recycle();
        int[] pixels=new int[16384],next=new int[16384];small.getPixels(pixels,0,128,0,0,128,128);small.recycle();
        for(int pass=0;pass<8;pass++){int offset=pass+1;for(int y=0;y<128;y++)for(int x=0;x<128;x++){int a=pixels[Math.max(0,y-offset)*128+Math.max(0,x-offset)],b=pixels[Math.max(0,y-offset)*128+Math.min(127,x+offset)],c=pixels[Math.min(127,y+offset)*128+Math.max(0,x-offset)],d=pixels[Math.min(127,y+offset)*128+Math.min(127,x+offset)];next[y*128+x]=0xFF000000|((((a>>>16)&255)+((b>>>16)&255)+((c>>>16)&255)+((d>>>16)&255))/4<<16)|((((a>>>8)&255)+((b>>>8)&255)+((c>>>8)&255)+((d>>>8)&255))/4<<8)|((a&255)+(b&255)+(c&255)+(d&255))/4;}int[] swap=pixels;pixels=next;next=swap;}
        return new Entry(address,bytes,Bitmap.createBitmap(pixels,128,128,Bitmap.Config.ARGB_8888));
    }
    private static void complete(final String address,final Entry entry){final List<Callback> callbacks;synchronized(PENDING){callbacks=PENDING.remove(address);}if(callbacks!=null)MAIN.post(new Runnable(){public void run(){for(Callback callback:callbacks)callback.ready(entry);}});}
    public static WebResourceResponse response(String url){for(Entry entry:CACHE.snapshot().values())if(entry.url.equals(url))return new WebResourceResponse("image/jpeg","UTF-8",new ByteArrayInputStream(entry.jpeg));return null;}
    private static byte[] read(InputStream input)throws IOException{ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int count;while((count=input.read(buffer))!=-1){if(output.size()+count>2097152)throw new IOException("Artwork too large");output.write(buffer,0,count);}return output.toByteArray();}
    private static void prune(File directory){File[] files=directory.listFiles();if(files==null||files.length<=40)return;Arrays.sort(files,new Comparator<File>(){public int compare(File a,File b){return Long.compare(b.lastModified(),a.lastModified());}});for(int i=40;i<files.length;i++)files[i].delete();}
}
