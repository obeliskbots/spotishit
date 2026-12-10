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

/** Framework component for spicy slew clock. */
public final class SpicySlewClock {
    private double anchor,velocity;
    private long anchorAt,sampleAt,duration,sequence=-1,seek=-1,revision;
    private boolean valid,moving;

    public boolean offer(long nextSequence,long nextSeek,double position,long length,long at,long now,boolean playing,double speed){
        if(nextSequence<=sequence||at<sampleAt||at>now||now-at>1500||position<0||length<=0||position>length+1000||!Double.isFinite(position)||!Double.isFinite(speed)||speed<=0||speed>4)return false;
        double target=Math.min(length,position+(playing?(now-at)*speed:0));
        double current=position(now);
        boolean reset=!valid||nextSeek!=seek||now-sampleAt>2000||Math.abs(length-duration)>1500;
        if(reset){anchor=target;revision++;}else if(!playing){anchor=target;}else{anchor=current;}
        anchorAt=now;sampleAt=at;duration=length;sequence=nextSequence;seek=nextSeek;valid=true;moving=playing;
        double error=target-anchor;
        velocity=playing?speed+(Math.abs(error)<=20?0:Math.max(-.2,Math.min(.2,error/1200.0))):0;
        return true;
    }
    public double position(long now){if(!valid)return 0;return Math.max(0,Math.min(duration,anchor+Math.max(0,Math.min(1500,now-anchorAt))*velocity));}
    public double rate(long now){return valid&&moving&&now-anchorAt<1500?velocity:0;}
    public boolean valid(){return valid;}
    public long revision(){return revision;}
    public void reset(){valid=false;moving=false;sequence=-1;seek=-1;sampleAt=0;revision++;}
}
