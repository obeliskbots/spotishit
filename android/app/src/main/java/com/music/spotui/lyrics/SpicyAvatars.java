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
import android.util.AtomicFile;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Framework component for spicy avatars. */
public final class SpicyAvatars {
    public static boolean allowed(String address){
        try{URI uri=new URI(address);String host=uri.getHost();return "https".equals(uri.getScheme())&&uri.getUserInfo()==null&&(uri.getPort()==-1||uri.getPort()==443)&&("cdn.discordapp.com".equals(host)||"media.discordapp.net".equals(host))&&uri.getPath().startsWith("/avatars/");}catch(Throwable ignored){return false;}
    }
    public static InputStream load(Context context,String address){
        if(!allowed(address))return new ByteArrayInputStream(new byte[0]);
        HttpURLConnection connection=null;Bitmap decoded=null,scaled=null;
        try{
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(address.getBytes(StandardCharsets.UTF_8));StringBuilder key=new StringBuilder();for(byte value:digest)key.append(String.format(Locale.ROOT,"%02x",value));
            File directory=new File(context.getFilesDir(),"spicy-lyrics/avatars");if(!directory.exists()&&!directory.mkdirs())throw new IOException("Avatar storage unavailable");
            File path=new File(directory,key.toString()+".png");AtomicFile cache=new AtomicFile(path);
            if(path.isFile()&&path.length()<=131072&&System.currentTimeMillis()-path.lastModified()<2592000000L)return new ByteArrayInputStream(cache.readFully());
            connection=(HttpURLConnection)new URL(address).openConnection();connection.setConnectTimeout(3000);connection.setReadTimeout(3000);connection.setInstanceFollowRedirects(false);
            if(connection.getResponseCode()!=200)throw new IOException("Avatar unavailable");
            byte[] bytes;
            try(InputStream input=connection.getInputStream();ByteArrayOutputStream output=new ByteArrayOutputStream()){
                byte[] buffer=new byte[4096];int count;while((count=input.read(buffer))!=-1){if(output.size()+count>1048576)throw new IOException("Avatar too large");output.write(buffer,0,count);}bytes=output.toByteArray();
            }
            BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(options.outWidth<=0||options.outHeight<=0||options.outWidth>8192||options.outHeight>8192)throw new IOException("Invalid avatar");
            options.inJustDecodeBounds=false;options.inSampleSize=1;while(options.outWidth/options.inSampleSize>128||options.outHeight/options.inSampleSize>128)options.inSampleSize*=2;
            decoded=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);if(decoded==null)throw new IOException("Invalid avatar");scaled=Bitmap.createScaledBitmap(decoded,64,64,true);
            try(ByteArrayOutputStream output=new ByteArrayOutputStream()){scaled.compress(Bitmap.CompressFormat.PNG,100,output);bytes=output.toByteArray();}if(bytes.length>131072)throw new IOException("Avatar too large");
            FileOutputStream saved=null;try{saved=cache.startWrite();saved.write(bytes);cache.finishWrite(saved);}catch(Throwable error){if(saved!=null)cache.failWrite(saved);}
            File[] files=directory.listFiles();if(files!=null&&files.length>64){Arrays.sort(files,new Comparator<File>(){public int compare(File a,File b){return Long.compare(a.lastModified(),b.lastModified());}});for(int i=0;i<files.length-64;i++)if(!files[i].equals(path))files[i].delete();}
            return new ByteArrayInputStream(bytes);
        }catch(Throwable ignored){return new ByteArrayInputStream(new byte[0]);}
        finally{if(connection!=null)connection.disconnect();if(scaled!=null&&scaled!=decoded)scaled.recycle();if(decoded!=null)decoded.recycle();}
    }
}
