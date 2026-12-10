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
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class DeskPlayer {
    final FrameLayout view;
    private final Line line;
    private final ImageView cover;
    private final TextView title;
    private final TextView singer;
    private final ImageView like;
    private final ImageView shuffle;
    private final ImageView prev;
    private final ImageView play;
    private final ImageView next;
    private final ImageView repeat;
    private final TextView position;
    private final TextView duration;
    private final ImageView nowButton;
    private final ImageView lyricsButton;
    private final ImageView queueButton;
    private final ImageView devicesButton;
    private final ImageView fullButton;
    private final ImageView volumeButton;
    private final Volume volume;
    private final View dotShuffle;
    private final View dotRepeat;
    private String coverUrl;
    private int playState = -1;
    private android.graphics.drawable.Drawable lastCover;
    private int coverTone=DeskKit.brand;
    private final LinearLayout controls;
    private final LinearLayout right;
    private final LinearLayout normalRow;
    private final LinearLayout trackBadge;
    private ViewGroup likeParent;
    private int likeIndex;
    private ViewGroup.LayoutParams controlsParams;
    private ViewGroup.LayoutParams rightParams;
    private ViewGroup.LayoutParams likeParams;
    private ViewGroup.LayoutParams lineParams;
    private ViewGroup.LayoutParams positionParams;
    private ViewGroup.LayoutParams durationParams;
    private boolean fullMode;
    private boolean hovering;

    DeskPlayer(Context c) {
        view = new FrameLayout(c);
        view.setBackgroundColor(DeskKit.bg);
        line = new Line(c);
        view.addView(line, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeskKit.dp(18), Gravity.TOP));

        LinearLayout row = new LinearLayout(c);
        normalRow = row;
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(DeskKit.dp(12), 0, DeskKit.dp(16), 0);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeskKit.dp(56), Gravity.TOP);
        rp.topMargin = DeskKit.dp(10);
        view.addView(row, rp);

        LinearLayout left = new LinearLayout(c);
        trackBadge=left;
        left.setOrientation(LinearLayout.HORIZONTAL);
        left.setGravity(Gravity.CENTER_VERTICAL);
        cover = new ImageView(c);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(DeskKit.round(DeskKit.soft, 6));
        DeskKit.clip(cover, 6, false);
        com.music.spotui.stream.Lang.describe(cover, "Now playing view");
        cover.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.toggleRight(Desk.NOW);
            }
        });
        left.addView(cover, new LinearLayout.LayoutParams(DeskKit.dp(54), DeskKit.dp(54)));
        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(DeskKit.dp(12), 0, DeskKit.dp(6), 0);
        title = DeskKit.label(c, 14, DeskKit.text, DeskKit.bold);
        title.setBackground(DeskKit.ripple(4));
        title.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.toggleRight(Desk.NOW);
            }
        });
        singer = DeskKit.label(c, 12, DeskKit.sub, DeskKit.regular);
        singer.setPadding(0, DeskKit.dp(5), 0, 0);
        singer.setBackground(DeskKit.ripple(4));
        singer.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.artist(DeskKit.firstArtist(Desk.now.singer));
            }
        });
        texts.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        texts.addView(singer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        title.setMaxWidth(DeskKit.dp(250));
        singer.setMaxWidth(DeskKit.dp(250));
        left.addView(texts, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        like = DeskKit.icon(c, DeskIcons.ADD_CIRCLE, DeskKit.sub, 34, 19);
        com.music.spotui.stream.Lang.describe(like, "Save to Liked Songs");
        like.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.like();
                update(Desk.now);
            }
        });
        left.addView(like, new LinearLayout.LayoutParams(DeskKit.dp(34), DeskKit.dp(34)));
        LinearLayout leftZone=new LinearLayout(c);
        leftZone.setGravity(Gravity.CENTER_VERTICAL);
        leftZone.addView(left,new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.MATCH_PARENT));
        row.addView(leftZone, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f));

        controls = new LinearLayout(c);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        position = DeskKit.label(c, 12, DeskKit.sub, DeskKit.regular);
        position.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        com.music.spotui.stream.Lang.setText(position, "0:00");
        controls.addView(position, new LinearLayout.LayoutParams(DeskKit.dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout shuffleBox = new FrameLayout(c);
        shuffle = control(c, DeskIcons.SHUFFLE, "Shuffle", 19);
        shuffle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.shuffle();
                update(Desk.now);
            }
        });
        shuffleBox.addView(shuffle, new FrameLayout.LayoutParams(DeskKit.dp(36), DeskKit.dp(36)));
        dotShuffle = dot(c);
        shuffleBox.addView(dotShuffle, dotParams());
        controls.addView(shuffleBox, controlParams(36, 14));
        prev = control(c, DeskIcons.PREV, "Previous", 17);
        prev.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.previous();
            }
        });
        controls.addView(prev, controlParams(36, 6));
        play = new ImageView(c);
        play.setScaleType(ImageView.ScaleType.CENTER);
        play.setBackground(DeskKit.ripple(DeskKit.round(DeskKit.text, 21), 21));
        play.setElevation(DeskKit.dp(2));
        play.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.togglePlay();
            }
        });
        controls.addView(play, controlParams(42, 8));
        next = control(c, DeskIcons.NEXT, "Next", 17);
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.next();
            }
        });
        controls.addView(next, controlParams(36, 6));
        FrameLayout repeatBox = new FrameLayout(c);
        repeat = control(c, DeskIcons.REPEAT, "Repeat", 19);
        repeat.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.repeat();
                update(Desk.now);
            }
        });
        repeatBox.addView(repeat, new FrameLayout.LayoutParams(DeskKit.dp(36), DeskKit.dp(36)));
        dotRepeat = dot(c);
        repeatBox.addView(dotRepeat, dotParams());
        controls.addView(repeatBox, controlParams(36, 14));
        duration = DeskKit.label(c, 12, DeskKit.sub, DeskKit.regular);
        com.music.spotui.stream.Lang.setText(duration, "0:00");
        controls.addView(duration, new LinearLayout.LayoutParams(DeskKit.dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(controls, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 4f));

        right = new LinearLayout(c);
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        nowButton = action(c, right, DeskIcons.NOWPLAY, "Now playing view", new Runnable() {
            public void run() {
                Desk.toggleRight(Desk.NOW);
            }
        });
        lyricsButton = action(c, right, DeskIcons.LYRICS, "Lyrics", new Runnable() {
            public void run() {
                Desk.toggleLyrics();
                Desk.MAIN.postDelayed(new Runnable() {
                    public void run() {
                        panels();
                    }
                }, 400);
            }
        });
        queueButton = action(c, right, DeskIcons.QUEUE, "Queue", new Runnable() {
            public void run() {
                Desk.toggleRight(Desk.QUEUE);
            }
        });
        devicesButton = action(c, right, DeskIcons.DEVICES, "Connect to a device", new Runnable() {
            public void run() {
                Desk.devices();
            }
        });
        volumeButton = action(c, right, DeskIcons.VOLUME, "Mute", new Runnable() {
            public void run() {
                DeskVolume.toggleMute();
                volumeChanged();
            }
        });
        volume = new Volume(c);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(DeskKit.dp(104), DeskKit.dp(36));
        vp.setMargins(0, 0, DeskKit.dp(6), 0);
        right.addView(volume, vp);
        fullButton = action(c, right, DeskIcons.FULLSCREEN, "Full screen", new Runnable() {
            public void run() {
                Desk.toggleFull();
            }
        });
        row.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f));
        view.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (fullMode) {
                    return;
                }
                int textWidth=Math.min(DeskKit.dp(250),Math.max(DeskKit.dp(64),(r-l)*3/10-DeskKit.dp(112)));
                title.setMaxWidth(textWidth);
                singer.setMaxWidth(textWidth);
                int times = (r - l) >= DeskKit.dp(1100) ? View.VISIBLE : View.GONE;
                position.setVisibility(times);
                duration.setVisibility(times);
                int vis = (r - l) >= DeskKit.dp(1060) ? View.VISIBLE : View.GONE;
                if (volume.getVisibility() != vis) {
                    volume.setVisibility(vis);
                }
                int dev = (r - l) >= DeskKit.dp(940) ? View.VISIBLE : View.GONE;
                if (devicesButton.getVisibility() != dev) {
                    devicesButton.setVisibility(dev);
                }
            }
        });
        volumeChanged();
        update(Desk.now);
    }

    private static ImageView control(Context c, int kind, String label, float glyph) {
        ImageView v = DeskKit.icon(c, kind, DeskKit.sub, 36, glyph);
        com.music.spotui.stream.Lang.describe(v, label);
        return v;
    }

    private static ImageView action(Context c, LinearLayout parent, int kind, String label, final Runnable r) {
        ImageView v = DeskKit.icon(c, kind, DeskKit.sub, 36, 19);
        com.music.spotui.stream.Lang.describe(v, label);
        v.setTooltipText(label);
        v.setOnClickListener(new View.OnClickListener() {
            public void onClick(View view) {
                r.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(DeskKit.dp(36), DeskKit.dp(36));
        lp.setMargins(DeskKit.dp(3), 0, DeskKit.dp(3), 0);
        parent.addView(v, lp);
        return v;
    }

    private static LinearLayout.LayoutParams controlParams(float size, float side) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(DeskKit.dp(size), DeskKit.dp(size));
        lp.setMargins(DeskKit.dp(side / 2f), 0, DeskKit.dp(side / 2f), 0);
        return lp;
    }

    private static View dot(Context c) {
        View d = new View(c);
        d.setBackground(DeskKit.round(DeskKit.brand, 2));
        d.setVisibility(View.INVISIBLE);
        return d;
    }

    private static FrameLayout.LayoutParams dotParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(DeskKit.dp(4), DeskKit.dp(4), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.setMargins(0, 0, 0, DeskKit.dp(1));
        return lp;
    }

    void panels() {
        boolean nowOn = Desk.rightShown && Desk.rightMode == Desk.NOW;
        boolean queueOn = Desk.rightShown && Desk.rightMode == Desk.QUEUE;
        boolean fullOn = Desk.full != null && Desk.full.isOpen();
        boolean lyricsOn = fullOn ? Desk.full.lyricsVisible() : Desk.lyricsOpen();
        DeskKit.tint(nowButton, DeskIcons.NOWPLAY, nowOn ? DeskKit.brand : DeskKit.sub, 19);
        DeskKit.tint(queueButton, DeskIcons.QUEUE, queueOn ? DeskKit.brand : DeskKit.sub, 19);
        DeskKit.tint(lyricsButton, DeskIcons.LYRICS, lyricsOn ? DeskKit.brand : DeskKit.sub, 19);
        DeskKit.tint(fullButton, fullOn ? DeskIcons.EXIT_FULL : DeskIcons.FULLSCREEN, fullOn ? DeskKit.brand : DeskKit.sub, 19);
    }

    void volumeChanged() {
        float g = DeskVolume.gain();
        boolean m = DeskVolume.muted() || g <= 0.001f;
        int kind = m ? DeskIcons.VOLUME_MUTE : g < 0.5f ? DeskIcons.VOLUME_LOW : DeskIcons.VOLUME;
        DeskKit.tint(volumeButton, kind, m ? DeskKit.brand : DeskKit.sub, 19);
        com.music.spotui.stream.Lang.describe(volumeButton, m ? "Unmute" : "Mute");
        volumeButton.setTooltipText(m ? "Unmute" : "Mute");
        volume.invalidate();
    }

    final class Volume extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean hover;
        private boolean dragging;

        Volume(Context c) {
            super(c);
            com.music.spotui.stream.Lang.describe(this, "Volume");
            setFocusable(true);
        }

        private float level() {
            return DeskVolume.muted() ? 0f : DeskVolume.gain();
        }

        protected void onDraw(Canvas c) {
            float pad = DeskKit.dp(7);
            float w = getWidth() - pad * 2;
            float y = getHeight() / 2f;
            float h = DeskKit.dp(4);
            paint.setColor(DeskKit.alpha(DeskKit.text, 0.16f));
            c.drawRoundRect(pad, y - h / 2f, pad + w, y + h / 2f, h, h, paint);
            float x = pad + w * level();
            paint.setColor(hover || dragging ? DeskKit.brand : DeskKit.text);
            c.drawRoundRect(pad, y - h / 2f, Math.max(pad + h, x), y + h / 2f, h, h, paint);
            if (hover || dragging) {
                paint.setColor(DeskKit.text);
                c.drawCircle(x, y, DeskKit.dp(6), paint);
            }
        }

        private void setFrom(float x) {
            float pad = DeskKit.dp(7);
            DeskVolume.setGain((x - pad) / Math.max(1f, getWidth() - pad * 2));
            volumeChanged();
        }

        public boolean onHoverEvent(MotionEvent e) {
            boolean h = e.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT;
            if (h != hover) {
                hover = h;
                invalidate();
            }
            return true;
        }

        public boolean onGenericMotionEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (v != 0f) {
                    DeskVolume.setGain(DeskVolume.gain() + (v > 0 ? 0.05f : -0.05f));
                    volumeChanged();
                    return true;
                }
            }
            return super.onGenericMotionEvent(e);
        }

        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragging = true;
                    setFrom(e.getX());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    setFrom(e.getX());
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }
    }

    int coverColor() { return coverTone; }

    void wake() {
        line.invalidate();
        if (fullMode) {
            reveal(true);
        }
    }

    void sleep() {
        Desk.MAIN.removeCallbacks(HIDE);
        controls.animate().cancel();
        right.animate().cancel();
        like.animate().cancel();
    }

    void fullMode(boolean value, FrameLayout artwork, FrameLayout mini) {
        if (value == fullMode) {
            return;
        }
        fullMode = value;
        controls.animate().cancel();
        right.animate().cancel();
        like.animate().cancel();
        if (value) {
            controls.setElevation(DeskKit.dp(28));
            right.setElevation(DeskKit.dp(28));
            like.setElevation(DeskKit.dp(28));
            controls.setBackground(DeskKit.round(0x88000000, 24));
            right.setBackground(DeskKit.round(0x88000000, 24));
            controlsParams = controls.getLayoutParams();
            rightParams = right.getLayoutParams();
            likeParams = like.getLayoutParams();
            lineParams = line.getLayoutParams();
            positionParams = position.getLayoutParams();
            durationParams = duration.getLayoutParams();
            likeParent = (ViewGroup) like.getParent();
            likeIndex = likeParent.indexOfChild(like);
            move(controls, artwork, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, DeskKit.dp(56), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
            FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeskKit.dp(48), Gravity.TOP);
            rp.setMargins(DeskKit.dp(8), DeskKit.dp(8), DeskKit.dp(8), 0);
            move(right, artwork, rp);
            right.setGravity(Gravity.CENTER);
            right.setPadding(0, 0, 0, 0);
            move(like, artwork, new FrameLayout.LayoutParams(DeskKit.dp(64), DeskKit.dp(64), Gravity.CENTER));
            FrameLayout.LayoutParams lineLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeskKit.dp(20), Gravity.CENTER_VERTICAL);
            lineLp.setMargins(DeskKit.dp(48), DeskKit.dp(10), DeskKit.dp(48), 0);
            move(line, mini, lineLp);
            move(position, mini, new FrameLayout.LayoutParams(DeskKit.dp(42), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START));
            move(duration, mini, new FrameLayout.LayoutParams(DeskKit.dp(42), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
            position.setGravity(Gravity.CENTER);
            duration.setGravity(Gravity.CENTER);
            position.setVisibility(View.VISIBLE);
            duration.setVisibility(View.VISIBLE);
            nowButton.setVisibility(View.GONE);
            devicesButton.setVisibility(View.GONE);
            fullButton.setVisibility(View.GONE);
            volume.setVisibility(artwork.getWidth() >= DeskKit.dp(300) ? View.VISIBLE : View.GONE);
            view.setVisibility(View.GONE);
            reveal(true);
        } else {
            hovering = false;
            controls.setElevation(0);
            right.setElevation(0);
            like.setElevation(0);
            controls.setBackground(null);
            right.setBackground(null);
            Desk.MAIN.removeCallbacks(HIDE);
            move(controls, normalRow, controlsParams, 1);
            move(right, normalRow, rightParams);
            move(like, likeParent, likeParams, likeIndex);
            move(line, view, lineParams, 0);
            move(position, controls, positionParams, 0);
            move(duration, controls, durationParams);
            position.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            duration.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            controls.setAlpha(1f);
            right.setAlpha(1f);
            like.setAlpha(1f);
            controls.setVisibility(View.VISIBLE);
            right.setVisibility(View.VISIBLE);
            like.setVisibility(View.VISIBLE);
            nowButton.setVisibility(View.VISIBLE);
            fullButton.setVisibility(View.VISIBLE);
            devicesButton.setVisibility(view.getWidth() >= DeskKit.dp(940) ? View.VISIBLE : View.GONE);
            volume.setVisibility(view.getWidth() >= DeskKit.dp(1060) ? View.VISIBLE : View.GONE);
            position.setVisibility(view.getWidth() >= DeskKit.dp(1100) ? View.VISIBLE : View.GONE);
            duration.setVisibility(position.getVisibility());
            view.setVisibility(View.VISIBLE);
            view.requestLayout();
        }
        like.setImageDrawable(null);
        update(Desk.now);
    }

    private static void move(View child, ViewGroup parent, ViewGroup.LayoutParams params) {
        move(child, parent, params, -1);
    }

    private static void move(View child, ViewGroup parent, ViewGroup.LayoutParams params, int index) {
        if (child.getParent() instanceof ViewGroup) {
            ((ViewGroup) child.getParent()).removeView(child);
        }
        parent.addView(child, index, params);
    }

    private final Runnable HIDE = new Runnable() {
        public void run() {
            reveal(false);
        }
    };

    void reveal(boolean show) {
        if (!fullMode) {
            return;
        }
        Desk.MAIN.removeCallbacks(HIDE);
        float alpha = show || controls.hasFocus() || right.hasFocus() || like.hasFocus() ? 1f : 0f;
        if (alpha > 0f) {
            controls.setVisibility(View.VISIBLE);
            right.setVisibility(View.VISIBLE);
            like.setVisibility(View.VISIBLE);
        }
        if (controls.getAlpha() != alpha) {
            fade(controls, alpha);
            fade(right, alpha);
            fade(like, alpha);
        }
        if (show && !hovering) {
            Desk.MAIN.postDelayed(HIDE, 3000);
        }
    }

    private static void fade(final View view, final float alpha) {
        view.animate().alpha(alpha).setDuration(140).withEndAction(new Runnable() {
            public void run() {
                if (alpha == 0f) {
                    view.setVisibility(View.INVISIBLE);
                }
            }
        }).start();
    }

    void hover(boolean value) {
        hovering = value;
        reveal(value);
    }

    void fullResize(int width) {
        if (fullMode) {
            volume.setVisibility(width >= DeskKit.dp(320) ? View.VISIBLE : View.GONE);
        }
    }

    void update(Desk.Now n) {
        boolean empty = n.empty();
        DeskKit.text(title, empty ? "Nothing playing" : n.title);
        DeskKit.text(singer, empty ? "Pick something from your library" : n.singer);
        if (!TextUtils.equals(coverUrl, n.cover)) {
            coverUrl = n.cover;
            if (n.cover.length() == 0) {
                DeskKit.image(cover, "", DeskKit.dp(54));
                cover.setScaleType(ImageView.ScaleType.CENTER);
                cover.setImageDrawable(new DeskIcons(DeskIcons.NOTE, DeskKit.sub, DeskKit.dp(22)));
            } else {
                cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
                DeskKit.image(cover, n.cover, DeskKit.dp(64));
            }
        }
        if (cover.getDrawable()!=null && cover.getDrawable()!=lastCover) {
            lastCover=cover.getDrawable();
            coverTone=DeskKit.dominant(cover,DeskKit.brand);
            android.graphics.drawable.GradientDrawable tint=new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,new int[]{DeskKit.blend(coverTone,DeskKit.bg,0.2f),DeskKit.blend(coverTone,DeskKit.bg,0.5f),DeskKit.bg});
            tint.setCornerRadius(DeskKit.dp(8));
            trackBadge.setBackground(tint);
        }
        like.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
        DeskKit.tint(like, n.liked ? DeskIcons.HEART_FILL : DeskIcons.ADD_CIRCLE, n.liked ? DeskKit.brand : DeskKit.sub, fullMode ? 48 : 19);
        com.music.spotui.stream.Lang.describe(like, n.liked ? "Remove from Liked Songs" : "Save to Liked Songs");
        int state = n.playing ? 1 : 0;
        if (state != playState) {
            playState = state;
            play.setImageDrawable(new DeskIcons(n.playing ? DeskIcons.PAUSE : DeskIcons.PLAY, DeskKit.ink, DeskKit.dp(19)));
            com.music.spotui.stream.Lang.describe(play, n.playing ? "Pause" : "Play");
        }
        float dim = empty ? 0.45f : 1f;
        play.setAlpha(dim);
        prev.setAlpha(dim);
        next.setAlpha(dim);
        DeskKit.tint(prev, DeskIcons.PREV, DeskKit.text, 17);
        DeskKit.tint(next, DeskIcons.NEXT, DeskKit.text, 17);
        DeskKit.tint(shuffle, DeskIcons.SHUFFLE, n.shuffle ? DeskKit.brand : DeskKit.sub, 19);
        boolean repeating = n.repeat != com.music.spotui.di.TrackRepeat.OFF;
        int repeatIcon = n.repeat == com.music.spotui.di.TrackRepeat.ONCE ? DeskIcons.REPEAT_ONCE : DeskIcons.REPEAT;
        DeskKit.tint(repeat, repeatIcon, repeating ? DeskKit.brand : DeskKit.sub, 19);
        repeat.setContentDescription(n.repeat.getLabel());
        dotShuffle.setVisibility(n.shuffle ? View.VISIBLE : View.INVISIBLE);
        dotRepeat.setVisibility(repeating ? View.VISIBLE : View.INVISIBLE);
        line.set(n.position, n.duration, n.playing);
        if (!line.dragging) {
            DeskKit.text(position, DeskKit.time(n.position));
        }
        DeskKit.text(duration, n.duration > 0 ? DeskKit.time(n.duration) : "0:00");
        panels();
    }

    final class Line extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long pos;
        private long len;
        private long stamp;
        private boolean running;
        private float drag;
        boolean dragging;
        private boolean hover;
        private int glowWidth = -1;

        Line(Context c) {
            super(c);
            com.music.spotui.stream.Lang.describe(this, "Seek");
        }

        void set(long p, long d, boolean playing) {
            if (!playing && !running && pos == p && len == d) {
                return;
            }
            pos = p;
            len = d;
            running = playing && d > 0;
            stamp = SystemClock.uptimeMillis();
            invalidate();
        }

        private long current() {
            long p = pos + (running ? SystemClock.uptimeMillis() - stamp : 0L);
            return len > 0 ? Math.min(p, len) : p;
        }

        private float fraction() {
            if (dragging) {
                return drag;
            }
            return len <= 0 ? 0f : Math.max(0f, Math.min(1f, current() / (float) len));
        }

        protected void onDraw(Canvas c) {
            int w = getWidth();
            float y = DeskKit.dp(4);
            float h = hover || dragging ? DeskKit.dp(4) : DeskKit.dp(3);
            paint.setColor(DeskKit.alpha(DeskKit.text, 0.10f));
            c.drawRect(0, y - h / 2f, w, y + h / 2f, paint);
            float x = w * fraction();
            if (glowWidth != w) {
                glowWidth = w;
                glow.setShader(new LinearGradient(0, y, 0, y + DeskKit.dp(10), DeskKit.alpha(DeskKit.brand, 0.35f), 0x00000000, Shader.TileMode.CLAMP));
            }
            c.drawRect(0, y, x, y + DeskKit.dp(10), glow);
            paint.setColor(DeskKit.brand);
            c.drawRect(0, y - h / 2f, x, y + h / 2f, paint);
            if (hover || dragging) {
                paint.setColor(DeskKit.text);
                c.drawCircle(Math.max(DeskKit.dp(6), Math.min(w - DeskKit.dp(6), x)), y, DeskKit.dp(6), paint);
            }
            if (running && !dragging && isShown() && getWindowVisibility() == View.VISIBLE) {
                boolean focused = hasWindowFocus();
                long gapMs = focused ? Math.max(200L, Math.min(1000L, len / Math.max(1, w))) : 2000L;
                postInvalidateDelayed(gapMs);
            }
        }

        private float at(float x) {
            return Math.max(0f, Math.min(1f, x / Math.max(1f, getWidth())));
        }

        public boolean onHoverEvent(MotionEvent e) {
            boolean h = e.getActionMasked() != MotionEvent.ACTION_HOVER_EXIT;
            if (h != hover) {
                hover = h;
                invalidate();
            }
            return true;
        }

        public boolean onTouchEvent(MotionEvent e) {
            if (len <= 0) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragging = true;
                case MotionEvent.ACTION_MOVE:
                    drag = at(e.getX());
                    com.music.spotui.stream.Lang.setText(position, DeskKit.time((long) (drag * len)));
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    drag = at(e.getX());
                    dragging = false;
                    long target = (long) (drag * len);
                    Desk.seek(target);
                    pos = target;
                    stamp = SystemClock.uptimeMillis();
                    com.music.spotui.stream.Lang.setText(position, DeskKit.time(target));
                    invalidate();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }
    }
}
