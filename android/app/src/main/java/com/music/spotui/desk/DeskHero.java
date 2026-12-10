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
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.util.List;
import kotlin.jvm.functions.Function1;

/** Framework component for desk hero. */
public final class DeskHero {
    private static Method actions;

    private DeskHero() {
    }

    public static void liked(final Object vm, final Object shuffle, Object scope, Object composer) {
        if (!Desk.isActive()) {
            return;
        }
        Object response=DeskKit.value(DeskKit.call(vm,"getSongs"));
        Object data=DeskKit.call(response,"getData");
        List<?> songs=data instanceof List?(List<?>)data:java.util.Collections.emptyList();
        final String count = DeskLiked.count(songs, vm, composer);
        final Object cache = DeskKit.field(null, "com.music.spotui.data.api.ProfileCache", "INSTANCE");
        String name = DeskKit.str(DeskKit.call(cache, "getName"));
        final String detail = (name.length() > 0 ? name + " \u00b7 " : "") + count;
        emit("Liked Songs", "", "Playlist", detail, "", true, new Runnable() {
            public void run() {
                DeskKit.call(vm, "refresh");
            }
        }, composer);
        DeskPlaylistTools.liked(vm,songs,shuffle,composer);
    }

    /**
     * Draws the Desk playlist hero and then the playlist action row, by calling the Kotlin
     * {@code PlaylistActions} composable. The arguments follow that composable's parameter
     * order, so the sort label and the sort action reach the Desk tools unchanged.
     */
    public static boolean playlist(final Object model, Object composer, boolean downloaded, boolean playing, Object onDownload, Object onShuffle, Object shuffleMode, Object onPlay, String sortLabel, Object onSort) {
        if (!Desk.isActive()) {
            return false;
        }
        String name = DeskKit.str(DeskKit.call(model, "getName"));
        String image = DeskKit.str(DeskKit.call(model, "getCoverUri"));
        String owner = DeskKit.str(DeskKit.call(model, "getArtists"));
        int count = DeskKit.num(DeskKit.call(model, "getTrackCount"));
        String detail = (owner.length() > 0 ? owner + " \u00b7 " : "") + count + (count == 1 ? " song" : " songs");
        String html = DeskKit.str(DeskKit.call(model, "getDescriptionHtml"));
        String description = android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim();
        emit(name, image, "Playlist", detail, description, false, null, composer);
        if (actions == null) {
            actions = DeskHost.composable("com.music.spotui.ui.screens.PlaylistScreenKt", "PlaylistActions", 10);
        }
        DeskHost.call(actions, null, Boolean.valueOf(downloaded), Boolean.valueOf(playing), onDownload, onShuffle, shuffleMode, onPlay, sortLabel, onSort, composer, Integer.valueOf(0));
        DeskRows.playlistHeader(composer);
        return true;
    }

    private static void emit(final String title, final String image, final String type, final String detail, final String description, final boolean liked, final Runnable refresh, Object composer) {
        DeskHost.android(new Function1<Object, Object>() {
            public Object invoke(Object context) {
                return new Hero((Context) context, liked);
            }
        }, new Function1<Object, Object>() {
            public Object invoke(Object view) {
                ((Hero) view).bind(title, image, type, detail, description, refresh);
                return DeskKit.unit();
            }
        }, composer);
    }

    static final class Hero extends LinearLayout {
        private final ImageView art;
        private final TextView category;
        private final TextView title;
        private final TextView detail;
        private final TextView description;
        private final boolean liked;
        private String image = "";
        private int layoutWidth;
        private int layoutHeight;

        Hero(Context c, boolean liked) {
            super(c);
            this.liked = liked;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.BOTTOM);
            setPadding(DeskKit.dp(20), DeskKit.dp(24), DeskKit.dp(20), DeskKit.dp(24));
            int tone = liked ? 0xff5938a0 : DeskKit.blend(DeskKit.brand, DeskKit.card, 0.65f);
            if (!liked) {
                setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{tone, DeskKit.blend(tone, DeskKit.card, 0.8f)}));
            }
            art = new ImageView(c) {
                public void setImageDrawable(android.graphics.drawable.Drawable drawable) {
                    super.setImageDrawable(drawable);
                    if(!Hero.this.liked && drawable!=null)post(() -> {
                        int color=DeskKit.dominant(art,DeskKit.brand);
                        Hero.this.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{DeskKit.blend(color,DeskKit.card,0.1f),DeskKit.blend(color,DeskKit.card,0.62f)}));
                    });
                }
            };
            art.setScaleType(liked ? ImageView.ScaleType.CENTER : ImageView.ScaleType.CENTER_CROP);
            if (liked) {
                GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xff4d16f5, 0xffb7e5d9});
                gradient.setCornerRadius(DeskKit.dp(4));
                art.setBackground(gradient);
                art.setImageDrawable(new DeskIcons(DeskIcons.HEART_FILL, 0xffffffff, DeskKit.dp(76)));
            }
            DeskKit.clip(art, 4, false);
            addView(art, new LinearLayout.LayoutParams(DeskKit.dp(200), DeskKit.dp(200)));
            LinearLayout words = new LinearLayout(c);
            words.setOrientation(VERTICAL);
            category = DeskKit.label(c, 13, DeskKit.text, DeskKit.bold);
            title = DeskKit.label(c, 64, DeskKit.text, DeskKit.title);
            title.setSingleLine(false);
            title.setMaxLines(2);
            title.setPadding(0, DeskKit.dp(12), 0, DeskKit.dp(14));
            description = DeskKit.label(c, 13, DeskKit.sub, DeskKit.regular);
            description.setMaxLines(2);
            description.setSingleLine(false);
            description.setPadding(0, 0, 0, DeskKit.dp(12));
            detail = DeskKit.label(c, 13, DeskKit.text, DeskKit.bold);
            detail.setSingleLine(false);
            detail.setMaxLines(2);
            detail.setMinHeight(DeskKit.dp(32));
            detail.setGravity(Gravity.CENTER_VERTICAL);
            words.addView(category);
            words.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            words.addView(description);
            words.addView(detail);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.leftMargin = DeskKit.dp(22);
            addView(words, lp);
        }

        void bind(String name, String url, String type, String facts, String text, final Runnable refresh) {
            com.music.spotui.stream.Lang.setText(title, name);
            com.music.spotui.stream.Lang.setText(category, type);
            com.music.spotui.stream.Lang.setText(detail, facts);
            com.music.spotui.stream.Lang.setText(description, text);
            description.setVisibility(text.length() == 0 ? GONE : VISIBLE);
            detail.setOnClickListener(refresh == null ? null : new View.OnClickListener() {
                public void onClick(View v) {
                    refresh.run();
                }
            });
            if (!liked && !image.equals(url)) {
                image = url;
                DeskKit.image(art, url, DeskKit.dp(240));
            }
        }

        protected void onMeasure(int ws, int hs) {
            int width = MeasureSpec.getSize(ws);
            if (width != layoutWidth || layoutHeight != Desk.lastHeight()) {
                layoutWidth = width;
                layoutHeight = Desk.lastHeight();
                float dp = width / DeskKit.density;
                int size = DeskKit.dp(dp >= 900 ? 220 : dp >= 620 ? 184 : 136);
                boolean shortWindow=layoutHeight/DeskKit.density<650f;
                if(shortWindow)size=Math.min(size,DeskKit.dp(128));
                setPadding(DeskKit.dp(20),DeskKit.dp(shortWindow?16:24),DeskKit.dp(20),DeskKit.dp(shortWindow?16:24));
                art.getLayoutParams().width = size;
                art.getLayoutParams().height = size;
                title.setTextSize(shortWindow?(dp>=620?40:28):(dp>=900?68:dp>=620?48:32));
            }
            super.onMeasure(ws, hs);
        }
    }
}
