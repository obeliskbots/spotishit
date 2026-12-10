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
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.lang.ref.WeakReference;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;

/** Framework component for desk playlist tools. */
public final class DeskPlaylistTools {
    private static WeakReference<Object> downloadAction=new WeakReference<Object>(null);
    private static WeakReference<Object> likedSort=new WeakReference<Object>(null);
    private static WeakReference<Object> likedDownloaded=new WeakReference<Object>(null);
    public static void download(Object action){downloadAction=new WeakReference<Object>(action);}
    public static void likedStates(Object shown,Object query,Object sort,Object downloaded){likedSort=new WeakReference<Object>(sort);likedDownloaded=new WeakReference<Object>(downloaded);}
    private DeskPlaylistTools() {}

    public static boolean capture(Object sort) {
        if(!Desk.isActive())return false;
        return true;
    }

    /**
     * Draws the playlist tools in the Desk layout. [sortAction] opens the same sort sheet as
     * the phone header, and [sortLabel] is the sort control's current text, so the Desk sort
     * control and the phone control share one per-playlist choice. Returns false when the Desk
     * layout is not active, so the caller draws its own header.
     */
    public static boolean actions(boolean playing,boolean downloaded,final Object play,final Object shuffle,final Object mode,final Object download,final Object sortAction,final String sortLabel,Object composer){
        if(!Desk.isActive())return false;
        compose(composer,play,shuffle,mode,download,playing,downloaded,null,true,sortAction,sortLabel);
        return true;
    }

    static void liked(final Object vm,final java.util.List<?> songs,final Object shuffleState,Object composer){
        Object play=DeskHost.action(() -> {
            Object reference=DeskKit.field(null,"com.music.spotui.stream.PlaybackPlaylistBar","likedAction");
            Object action=DeskKit.call(reference,"get");
            if(!songs.isEmpty())DeskKit.call(action,"invoke");
        });
        Object download=DeskHost.action(() -> {if(!songs.isEmpty())DeskKit.call(downloadAction.get(),"invoke");});
        Object shuffle=new Function1<Object,Object>(){
            public Object invoke(Object mode){
                DeskKit.statik("com.music.spotui.ui.screens.LikedSongsScreenKt","LikedSongsScreen$lambda$36$lambda$35",vm,songs,Desk.activity(),shuffleState,mode);
                return DeskKit.unit();
            }
        };
        boolean playing=DeskKit.yes(DeskKit.statik("com.music.spotui.stream.PlaybackPlaylistBar","likedPlaying"));
        compose(composer,play,shuffle,DeskKit.value(shuffleState),download,playing,DeskKit.yes(DeskKit.value(likedDownloaded.get())),likedSort.get(),!songs.isEmpty(),null,null);
    }

    static void compose(Object composer,final Object play,final Object shuffle,final Object mode,final Object download,final boolean playing,final boolean downloaded,final Object sorting,final boolean enabled,final Object sortAction,final String sortLabel) {
        Object holder=DeskKit.field(null,"com.music.spotui.stream.PlaybackPlaylistUi","CURRENT");
        Object scene=DeskKit.call(holder,"get");
        final Object query=DeskKit.call(DeskKit.field(scene,null,"query"),"get");
        if(query==null)return;
        DeskHost.android(new Function1<Object,Object>() {
            public Object invoke(Object c){return new Tools((Context)c,query);}
        },new Function1<Object,Object>() {
            public Object invoke(Object view){Tools tools=(Tools)view;tools.actions(play,shuffle,mode,download,playing,downloaded,sorting,enabled,sortAction,sortLabel);tools.bind();return DeskKit.unit();}
        },composer);
    }

    static final class Tools extends LinearLayout {
        final Object query;
        final EditText input;
        TextView sort;
        boolean updating;
        ImageView playButton,shuffleButton,downloadButton;
        Object playAction,shuffleAction,downloadCallback,shuffleMode,sorting,playlistSortAction;
        String playlistSortLabel="";

        void actions(Object play,Object shuffle,Object mode,Object download,boolean playing,boolean downloaded,Object sortState,boolean enabled,Object sortAction,String sortLabel){
            playAction=play;shuffleAction=shuffle;downloadCallback=download;shuffleMode=mode;sorting=sortState;
            playlistSortAction=sortAction;playlistSortLabel=sortLabel==null?"":sortLabel;
            if(playButton==null){
                LinearLayout left=new LinearLayout(getContext());left.setGravity(Gravity.CENTER_VERTICAL);
                playButton=DeskKit.icon(getContext(),DeskIcons.PLAY,DeskKit.ink,48,21);
                playButton.setBackground(DeskKit.ripple(DeskKit.round(DeskKit.brand,24),24));
                playButton.setOnClickListener(v -> {if(playAction instanceof Function0)((Function0<?>)playAction).invoke();});
                left.addView(playButton,new LayoutParams(DeskKit.dp(48),DeskKit.dp(48)));
                shuffleButton=DeskKit.icon(getContext(),DeskIcons.SHUFFLE,DeskKit.sub,36,21);
                com.music.spotui.stream.Lang.describe(shuffleButton, "Shuffle playlist");
                shuffleButton.setOnClickListener(v -> shuffleMenu());
                LayoutParams sp=new LayoutParams(DeskKit.dp(36),DeskKit.dp(36));sp.leftMargin=DeskKit.dp(12);left.addView(shuffleButton,sp);
                downloadButton=DeskKit.icon(getContext(),DeskIcons.DOWNLOAD,DeskKit.sub,36,21);
                com.music.spotui.stream.Lang.describe(downloadButton, "Download playlist");
                downloadButton.setOnClickListener(v -> {if(downloadCallback instanceof Function0)((Function0<?>)downloadCallback).invoke();});
                LayoutParams dp=new LayoutParams(DeskKit.dp(36),DeskKit.dp(36));dp.leftMargin=DeskKit.dp(8);left.addView(downloadButton,dp);
                addView(left,0,new LayoutParams(LayoutParams.WRAP_CONTENT,DeskKit.dp(64)));
                addView(new View(getContext()),1,new LayoutParams(0,1,1f));
                setGravity(Gravity.CENTER_VERTICAL);setMinimumHeight(DeskKit.dp(64));
            }
            playButton.setEnabled(enabled);downloadButton.setEnabled(enabled);shuffleButton.setEnabled(enabled);
            playButton.setImageDrawable(new DeskIcons(playing?DeskIcons.PAUSE:DeskIcons.PLAY,DeskKit.ink,DeskKit.dp(21)));
            com.music.spotui.stream.Lang.describe(playButton, playing?"Pause playlist":"Play playlist");
            DeskKit.tint(downloadButton,downloaded?DeskIcons.CHECK_CIRCLE:DeskIcons.DOWNLOAD,DeskKit.sub,21);
        }

        void shuffleMenu(){
            if(!(shuffleMode instanceof Enum))return;
            PopupMenu menu=new PopupMenu(getContext(),shuffleButton);
            Object[] values=shuffleMode.getClass().getEnumConstants();
            for(int i=0;i<values.length;i++){
                String value=((Enum<?>)values[i]).name();
                if(value.equals("UNKNOWN"))continue;
                menu.getMenu().add(0,i,i,value.equals("OFF")?"Off":value.equals("SMART_SHUFFLE")?"Smart shuffle":"Shuffle").setCheckable(true).setChecked(values[i]==shuffleMode);
            }
            menu.setOnMenuItemClickListener(item -> {if(shuffleAction instanceof Function1)((Function1)shuffleAction).invoke(values[item.getItemId()]);return true;});
            menu.show();
        }

        boolean sortable(){return playlistSortAction!=null || sorting!=null;}

        void sortingMenu(){
            if(playlistSortAction instanceof Function0){((Function0<?>)playlistSortAction).invoke();return;}
            final Object state=sorting;
            if(DeskKit.value(state) instanceof Boolean){
                PopupMenu menu=new PopupMenu(getContext(),sort);
                menu.getMenu().add(0,0,0,sorting!=null?"Recently added":"Custom order");menu.getMenu().add(0,1,1,"Title");
                menu.setOnMenuItemClickListener(item -> {DeskKit.set(state,Boolean.valueOf(item.getItemId()==1));return true;});menu.show();return;
            }
        }
        Tools(Context c,Object query) {
            super(c);this.query=query;
            setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            setPadding(DeskKit.dp(16),0,DeskKit.dp(16),0);
            setMinimumHeight(DeskKit.dp(36));
            ImageView search=DeskKit.icon(c,DeskIcons.SEARCH,DeskKit.sub,32,18);
            com.music.spotui.stream.Lang.describe(search, "Search in playlist");search.setTooltipText("Search in playlist");
            addView(search,new LayoutParams(DeskKit.dp(32),DeskKit.dp(32)));
            input=new EditText(c);input.setSingleLine(true);input.setTextSize(12);
            input.setTextColor(DeskKit.text);input.setHintTextColor(DeskKit.sub);
            com.music.spotui.stream.Lang.setHint(input, "Search in playlist");input.setPadding(DeskKit.dp(8),0,DeskKit.dp(8),0);
            input.setBackground(DeskKit.round(DeskKit.raised,4));input.setVisibility(GONE);
            addView(input,new LayoutParams(DeskKit.dp(180),DeskKit.dp(30)));
            input.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void onTextChanged(CharSequence s,int start,int before,int count){if(!updating)DeskKit.set(query,s.toString());}
                public void afterTextChanged(Editable value){}
            });
            search.setOnClickListener(v -> {
                boolean show=input.getVisibility()!=VISIBLE;input.setVisibility(show?VISIBLE:GONE);
                ViewGroup.LayoutParams field=input.getLayoutParams();field.width=Math.min(DeskKit.dp(180),Math.max(DeskKit.dp(100),getWidth()-DeskKit.dp(280)));input.setLayoutParams(field);
                sort.setVisibility(sortable() && !(show && getWidth()<DeskKit.dp(560))?VISIBLE:GONE);
                if(show){input.setAlpha(0f);input.animate().alpha(1f).setDuration(120).start();input.requestFocus();}
                else input.setText("");
            });
            sort=DeskKit.label(c,12,DeskKit.sub,DeskKit.regular);com.music.spotui.stream.Lang.setText(sort, "Sort  \u2630");
            sort.setPadding(DeskKit.dp(12),0,DeskKit.dp(4),0);sort.setGravity(Gravity.CENTER_VERTICAL);
            sort.setBackground(DeskKit.hoverBackground(4));sort.setFocusable(true);com.music.spotui.stream.Lang.describe(sort, "Playlist sort");
            sort.setOnClickListener(v -> sortingMenu());
            addView(sort,new LayoutParams(LayoutParams.WRAP_CONTENT,DeskKit.dp(32)));
        }
        void bind(){
            String value=DeskKit.str(DeskKit.value(query));
            if(!value.equals(input.getText().toString())){updating=true;input.setText(value);updating=false;}
            if(!value.isEmpty())input.setVisibility(VISIBLE);
            if(playlistSortAction!=null)com.music.spotui.stream.Lang.setText(sort, playlistSortLabel+"  \u2630");
            else if(DeskKit.value(sorting) instanceof Boolean)com.music.spotui.stream.Lang.setText(sort, DeskKit.yes(DeskKit.value(sorting))?"Title  \u2630":sorting!=null?"Recently added  \u2630":"Custom order  \u2630");
            sort.setVisibility(sortable() && !(input.getVisibility()==VISIBLE && getWidth()<DeskKit.dp(560))?VISIBLE:GONE);
        }
    }
}
