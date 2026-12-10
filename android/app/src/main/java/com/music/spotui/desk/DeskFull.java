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

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Method;

final class DeskFull {
    final FrameLayout view;
    private final GradientDrawable backdrop;
    private final View glow;
    private final LinearLayout row;
    private final LinearLayout left;
    private final ImageView cover;
    private final ArtBox artBox;
    private final FrameLayout mini;
    private final TextView title;
    private final TextView singer;
    private final FrameLayout lyricsBox;
    private final ImageView exit;
    private View lyricsHost;
    private Object songState;
    private boolean open;
    private boolean lyricsWanted = true;
    private boolean lyricsAvailable;
    private String key = "";
    private String coverUrl;
    private Drawable lastDrawable;
    private int tone;
    private int savedFlags;
    private int savedCutout;

    DeskFull(Context c) {
        view = new FrameLayout(c) {
            public boolean dispatchHoverEvent(android.view.MotionEvent event){chrome();return super.dispatchHoverEvent(event);}
            public boolean dispatchTouchEvent(android.view.MotionEvent event){chrome();return super.dispatchTouchEvent(event);}
        };
        view.setVisibility(View.GONE);
        view.setClickable(true);
        tone = DeskKit.blend(DeskKit.brand, 0xFF000000, 0.55f);
        backdrop = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{tone, DeskKit.blend(tone, DeskKit.bg, 0.55f), DeskKit.bg});
        view.setBackground(backdrop);
        glow = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setColors(new int[]{DeskKit.alpha(DeskKit.brand, 0.28f), 0x00000000});
        g.setGradientRadius(DeskKit.dp(520));
        glow.setBackground(g);
        view.addView(glow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(DeskKit.dp(56), DeskKit.dp(40), DeskKit.dp(40), DeskKit.dp(24));
        view.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER);
        cover = new ImageView(c);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(DeskKit.round(DeskKit.soft, 12));
        cover.setElevation(DeskKit.dp(24));
        DeskKit.clip(cover, 12, false);
        artBox = new ArtBox(c);
        artBox.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        left.addView(artBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        mini = new FrameLayout(c);
        left.addView(mini, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeskKit.dp(32)));
        title = DeskKit.label(c, 30, DeskKit.text, DeskKit.title);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, DeskKit.dp(26), 0, 0);
        left.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        singer = DeskKit.label(c, 18, DeskKit.alpha(DeskKit.text, 0.75f), DeskKit.regular);
        singer.setGravity(Gravity.CENTER);
        singer.setPadding(0, DeskKit.dp(8), 0, 0);
        singer.setBackground(DeskKit.ripple(6));
        singer.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                close();
                Desk.artist(DeskKit.firstArtist(Desk.now.singer));
            }
        });
        left.addView(singer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(left, new LinearLayout.LayoutParams(DeskKit.dp(500), ViewGroup.LayoutParams.WRAP_CONTENT));

        lyricsBox = new FrameLayout(c);
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lb.setMargins(DeskKit.dp(56), 0, 0, 0);
        row.addView(lyricsBox, lb);
        lyricsBox.setVisibility(View.GONE);

        exit = DeskKit.icon(c, DeskIcons.CLOSE, DeskKit.text, 44, 22);
        com.music.spotui.stream.Lang.describe(exit, "Exit full screen");
        exit.setTooltipText("Exit full screen (Esc)");
        exit.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                close();
            }
        });
        FrameLayout.LayoutParams ep = new FrameLayout.LayoutParams(DeskKit.dp(44), DeskKit.dp(44), Gravity.TOP | Gravity.END);
        ep.setMargins(0, DeskKit.dp(16), DeskKit.dp(16), 0);
        view.addView(exit, ep);
    }

    private final Runnable HIDE_CHROME=new Runnable(){public void run(){
        if(open && !exit.hasFocus())exit.animate().alpha(0f).setDuration(160).withEndAction(() -> exit.setVisibility(View.INVISIBLE)).start();
    }};

    private void chrome(){
        if(!open || exit==null)return;
        exit.animate().cancel();exit.setVisibility(View.VISIBLE);exit.setAlpha(1f);
        Desk.MAIN.removeCallbacks(HIDE_CHROME);Desk.MAIN.postDelayed(HIDE_CHROME,3000);
    }

    boolean isOpen() {
        return open;
    }

    boolean lyricsVisible() {
        return open && lyricsHost != null && lyricsBox.getVisibility() == View.VISIBLE;
    }

    void open() {
        open = true;
        Desk.player.fullMode(true, artBox, mini);
        view.setVisibility(View.VISIBLE);
        immersive(true);
        key = "";
        update(Desk.now);
        chrome();
        Desk.relayout();
    }

    void close() {
        if (!open) {
            return;
        }
        open = false;
        Desk.MAIN.removeCallbacks(HIDE_CHROME);
        exit.animate().cancel();
        Desk.player.fullMode(false, artBox, mini);
        dropLyrics();
        view.setVisibility(View.GONE);
        immersive(false);
        Desk.fullClosed();
    }

    void toggleLyrics() {
        lyricsWanted = !lyricsWanted;
        layout();
    }

    void update(Desk.Now n) {
        if (!open) {
            return;
        }
        DeskKit.text(title, n.title);
        DeskKit.text(singer, n.singer);
        if (!TextUtils.equals(coverUrl, n.cover)) {
            coverUrl = n.cover;
            DeskKit.image(cover, n.cover, DeskKit.dp(640));
        }
        Drawable d = cover.getDrawable();
        if (d != null && d != lastDrawable) {
            lastDrawable = d;
            int c = DeskKit.dominant(cover, tone);
            if (c != tone) {
                tone = c;
                backdrop.setColors(new int[]{DeskKit.blend(tone, 0xFF000000, 0.15f), DeskKit.blend(tone, DeskKit.bg, 0.6f), DeskKit.bg});
            }
        }
        String k = n.title + '\u0000' + n.singer;
        if (!k.equals(key)) {
            key = k;
            lyricsAvailable = true;
            if (songState == null) {
                songState = Desk.newState(k);
            } else {
                DeskKit.set(songState, k);
            }
            layout();
        }
    }

    private void layout() {
        boolean show = lyricsWanted && lyricsAvailable;
        if (show && lyricsHost == null) {
            createLyrics();
        } else if (!show && lyricsHost != null) {
            dropLyrics();
        }
        boolean lyricsOn = show && lyricsHost != null;
        lyricsBox.setVisibility(lyricsOn ? View.VISIBLE : View.GONE);
        left.setVisibility(View.VISIBLE);
        glow.setVisibility(lyricsOn ? View.GONE : View.VISIBLE);
        row.setGravity(Gravity.CENTER);
        int pad = DeskKit.dp(Desk.lastHeight() / DeskKit.density < 620f ? 20 : 48);
        row.setPadding(pad, pad, pad, pad);
        float height = Desk.lastHeight() / DeskKit.density;
        float width = Desk.lastWidth() / DeskKit.density;
        int coverWidth = DeskKit.dp(Math.max(180f, Math.min(500f, Math.min(width * (lyricsOn ? 0.4f : 0.65f), height - 190f))));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) left.getLayoutParams();
        if (lp.width != coverWidth) {
            lp.width = coverWidth;
            left.setLayoutParams(lp);
        }
        title.setTextSize(coverWidth < DeskKit.dp(320) ? 23 : 30);
        Desk.player.fullResize(coverWidth);
        LinearLayout.LayoutParams lb = (LinearLayout.LayoutParams) lyricsBox.getLayoutParams();
        int margin = lyricsOn ? DeskKit.dp(width < 1100 ? 24 : 56) : 0;
        if (lb.leftMargin != margin) {
            lb.setMargins(margin, 0, 0, 0);
            lyricsBox.setLayoutParams(lb);
        }
        exit.bringToFront();
        if (Desk.player != null) {
            Desk.player.panels();
        }
    }

    void resize() {
        if (open) {
            layout();
        }
    }

    private void createLyrics() {
        Activity a = Desk.activity();
        if (a == null) {
            return;
        }
        try {
            final Method screen = DeskHost.composable("com.music.spotui.ui.screens.LyricsScreenKt", "LyricsScreen-ww6aTOc", 7);
            final Object close = DeskHost.action(new Runnable() {
                public void run() {
                    lyricsWanted = false;
                    Desk.MAIN.post(new Runnable() {
                        public void run() {
                            layout();
                        }
                    });
                }
            });
            lyricsHost = DeskHost.view(a, new DeskHost.Body() {
                public void compose(Object composer) {
                    DeskKit.value(songState);
                    Desk.Now n = Desk.now;
                    long color = ((long) DeskKit.blend(tone, 0xFF000000, 0.35f) & 0xFFFFFFFFL) << 32;
                    DeskHost.call(screen, null, n.title, n.singer, n.album, Long.valueOf(color), close, composer, Integer.valueOf(0));
                }
            });
            lyricsBox.addView(lyricsHost, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            lyricsHost.setBackground(null);
        } catch (Throwable error) {
            Log.w(Desk.TAG, "lyrics host failed", error);
            lyricsHost = null;
        }
    }

    private void dropLyrics() {
        if (lyricsHost != null) {
            lyricsBox.removeView(lyricsHost);
            lyricsHost = null;
        }
        lyricsBox.setVisibility(View.GONE);
    }

    private void immersive(boolean on) {
        Activity a = Desk.activity();
        if (a == null || Build.VERSION.SDK_INT < 30) {
            return;
        }
        try {
            int flags = android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            android.view.WindowManager.LayoutParams attrs = a.getWindow().getAttributes();
            if (on) {
                savedFlags = a.getWindow().getAttributes().flags;
                savedCutout = attrs.layoutInDisplayCutoutMode;
                attrs.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                a.getWindow().setAttributes(attrs);
                a.getWindow().addFlags(flags);
            } else {
                a.getWindow().setFlags(savedFlags, flags);
                attrs = a.getWindow().getAttributes();
                attrs.layoutInDisplayCutoutMode = savedCutout;
                a.getWindow().setAttributes(attrs);
            }
            WindowInsetsController c = a.getWindow().getInsetsController();
            if (c == null) {
                return;
            }
            if (on) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        } catch (Throwable error) {
            Log.w(Desk.TAG, "immersive failed", error);
        }
    }

    static final class ArtBox extends FrameLayout {
        ArtBox(Context c) {
            super(c);
            setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Desk.player.reveal(true);
                }
            });
            setFocusable(true);
            setOnFocusChangeListener(new View.OnFocusChangeListener() {
                public void onFocusChange(View v, boolean focused) {
                    if (focused) {
                        Desk.player.reveal(true);
                    }
                }
            });
        }

        protected void onMeasure(int ws, int hs) {
            int side = MeasureSpec.getSize(ws);
            super.onMeasure(MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY));
        }

        public boolean dispatchHoverEvent(android.view.MotionEvent e) {
            Desk.player.hover(e.getActionMasked() != android.view.MotionEvent.ACTION_HOVER_EXIT);
            return super.dispatchHoverEvent(e);
        }
    }
}
