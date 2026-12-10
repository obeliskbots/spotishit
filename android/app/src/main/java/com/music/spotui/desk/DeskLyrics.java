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

package com.music.spotui.desk;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class DeskLyrics extends FrameLayout {
    private View lyrics;
    private String identity="";
    private int lastTone;

    DeskLyrics(Context c) {
        super(c);
        Object made=DeskKit.statik("com.music.spotui.lyrics.SpicyLyrics","build",c,Boolean.FALSE,new Runnable() {
            public void run() { Desk.toggleFull(); }
        },Desk.now.title,Desk.now.singer,Desk.now.album);
        if (made instanceof View) {
            lyrics=(View)made;
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-1);lp.topMargin=DeskKit.dp(44);
            addView(lyrics,lp);
        }
        LinearLayout header=new LinearLayout(c);header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(DeskKit.dp(14),0,DeskKit.dp(8),0);
        TextView label=DeskKit.label(c,14,DeskKit.text,DeskKit.bold);com.music.spotui.stream.Lang.setText(label, "Lyrics");
        header.addView(label,new LinearLayout.LayoutParams(0,-1,1));label.setGravity(Gravity.CENTER_VERTICAL);
        ImageView expand=DeskKit.icon(c,DeskIcons.FULLSCREEN,DeskKit.sub,32,18);
        com.music.spotui.stream.Lang.describe(expand, "Full-screen lyrics");expand.setTooltipText("Full-screen lyrics");
        expand.setOnClickListener(v -> Desk.toggleFull());
        header.addView(expand,new LinearLayout.LayoutParams(DeskKit.dp(32),DeskKit.dp(36)));
        ImageView close=DeskKit.icon(c,DeskIcons.CLOSE,DeskKit.sub,32,18);
        com.music.spotui.stream.Lang.describe(close, "Close sidebar");close.setOnClickListener(v -> Desk.closeRight());
        header.addView(close,new LinearLayout.LayoutParams(DeskKit.dp(32),DeskKit.dp(36)));
        addView(header,new FrameLayout.LayoutParams(-1,DeskKit.dp(44),Gravity.TOP));
        update();
    }

    void update() {
        String key=Desk.now.title+'\u0000'+Desk.now.singer;
        int tone=Desk.player!=null?Desk.player.coverColor():DeskKit.brand;
        if (identity.equals(key) && tone==lastTone) return;
        lastTone=tone;
        identity=key;
        tone=DeskKit.blend(tone,DeskKit.card,0.35f);
        setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{tone,DeskKit.card}));
        if (lyrics!=null) DeskKit.statik("com.music.spotui.lyrics.SpicyLyrics","bind",lyrics,Desk.now.title,Desk.now.singer,Desk.now.album,new Runnable() {
            public void run() { Desk.toggleFull(); }
        });
    }
}
