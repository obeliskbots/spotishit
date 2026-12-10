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

import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import android.widget.ImageView;
import android.view.View;
import java.io.*;
import java.net.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Framework component for resource thumb. */
public final class ResourceThumb {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ThreadPoolExecutor WORK=new ThreadPoolExecutor(2,2,15,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(24));
    private static final LruCache<String,Bitmap> CACHE=new LruCache<String,Bitmap>(4194304){protected int sizeOf(String key,Bitmap bitmap){return bitmap.getAllocationByteCount();}};
    private static final Map<String,List<WeakReference<ImageView>>> PENDING=new HashMap<String,List<WeakReference<ImageView>>>();
    private static final Map<ImageView,String> TRACKED=new WeakHashMap<ImageView,String>();
    private static final Map<String,Long> FAILED=new HashMap<String,Long>();
    private static final Rect RECT=new Rect();
    private static boolean watching;
    static {WORK.allowCoreThreadTimeOut(true);}
    public static void trim(){CACHE.evictAll();}
    public static void load(ImageView view,String address){
        if(address==null||address.isEmpty()){TRACKED.remove(view);view.setTag("");view.setImageDrawable(null);return;}
        int size=Math.max(view.getWidth(),view.getHeight());if(size<=0&&view.getLayoutParams()!=null)size=Math.max(view.getLayoutParams().width,view.getLayoutParams().height);final int target=size>256?512:256;
        final String key=address+"|"+target;boolean changed=!key.equals(view.getTag());view.setTag(key);TRACKED.put(view,address);if(!watching){watching=true;MAIN.postDelayed(WATCH,250);}if(!visible(view)){view.setImageDrawable(null);return;}Bitmap cached=CACHE.get(key);if(cached!=null){view.setImageBitmap(cached);return;}if(changed)view.setImageDrawable(null);
        synchronized(PENDING){Long failed=FAILED.get(key);if(failed!=null&&SystemClock.uptimeMillis()-failed<30000)return;List<WeakReference<ImageView>> waiters=PENDING.get(key);if(waiters!=null){waiters.add(new WeakReference<ImageView>(view));return;}waiters=new ArrayList<WeakReference<ImageView>>();waiters.add(new WeakReference<ImageView>(view));PENDING.put(key,waiters);}
        final String url=address;try{WORK.execute(new Runnable(){public void run(){Bitmap bitmap=fetch(url,target);if(bitmap!=null)CACHE.put(key,bitmap);else synchronized(PENDING){if(FAILED.size()>=64)FAILED.clear();FAILED.put(key,SystemClock.uptimeMillis());}complete(key,bitmap);}});}catch(RejectedExecutionException ignored){complete(key,null);}
    }
    private static boolean visible(ImageView view){return view.isAttachedToWindow()&&view.getWindowVisibility()==View.VISIBLE&&view.isShown()&&view.getGlobalVisibleRect(RECT);}
    private static final Runnable WATCH=new Runnable(){public void run(){if(TRACKED.isEmpty()){watching=false;return;}boolean foreground=SpicyPerformance.analyze();for(Map.Entry<ImageView,String> item:new ArrayList<Map.Entry<ImageView,String>>(TRACKED.entrySet())){ImageView view=item.getKey();if(view==null)continue;if(!foreground||!visible(view)){if(view.getDrawable()!=null)view.setImageDrawable(null);}else if(view.getDrawable()==null){String key=String.valueOf(view.getTag());boolean pending;synchronized(PENDING){pending=PENDING.containsKey(key);}if(!pending)load(view,item.getValue());}}MAIN.postDelayed(this,foreground?500:2000);}};
    private static void complete(final String key,final Bitmap bitmap){final List<WeakReference<ImageView>> waiters;synchronized(PENDING){waiters=PENDING.remove(key);}if(waiters==null)return;MAIN.post(new Runnable(){public void run(){for(WeakReference<ImageView> waiter:waiters){ImageView view=waiter.get();if(view!=null&&key.equals(view.getTag())&&bitmap!=null&&visible(view))view.setImageBitmap(bitmap);}}});}
    private static Bitmap fetch(String address,int target){HttpURLConnection connection=null;try{connection=(HttpURLConnection)new URL(address).openConnection();connection.setConnectTimeout(6000);connection.setReadTimeout(6000);byte[] bytes;try(InputStream input=connection.getInputStream();ByteArrayOutputStream output=new ByteArrayOutputStream()){byte[] chunk=new byte[8192];int count;while((count=input.read(chunk))!=-1){if(output.size()+count>2097152)throw new IOException("Thumbnail too large");output.write(chunk,0,count);}bytes=output.toByteArray();}
        BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(options.outWidth<=0||options.outHeight<=0||options.outWidth>8192||options.outHeight>8192)return null;options.inJustDecodeBounds=false;options.inSampleSize=1;while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>target*2)options.inSampleSize*=2;Bitmap source=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(source==null)return null;float scale=Math.min(1f,(float)target/Math.max(source.getWidth(),source.getHeight()));Bitmap result=Bitmap.createScaledBitmap(source,Math.max(1,Math.round(source.getWidth()*scale)),Math.max(1,Math.round(source.getHeight()*scale)),true);if(result!=source)source.recycle();return result;
    }catch(Throwable ignored){return null;}finally{if(connection!=null)connection.disconnect();}}
}
