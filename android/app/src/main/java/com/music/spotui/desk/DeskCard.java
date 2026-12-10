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
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import kotlin.jvm.functions.Function1;

final class DeskCard {
    private DeskCard() {
    }

    static Object wrapFactory(final Object factory) {
        if (!(factory instanceof Function1)) {
            return factory;
        }
        return new Function1<Object, Object>() {
            @SuppressWarnings("unchecked")
            public Object invoke(Object context) {
                Object made = ((Function1<Object, Object>) factory).invoke(context);
                try {
                    if (Desk.active && made instanceof ViewGroup && context instanceof Context) {
                        wrap((Context) context, (ViewGroup) made);
                    }
                } catch (Throwable error) {
                    android.util.Log.w(Desk.TAG, "lyrics card wrap failed", error);
                }
                return made;
            }
        };
    }

    private static void wrap(Context c, ViewGroup holder) {
        Object lyricsField = DeskKit.field(holder, null, "lyrics");
        if (!(lyricsField instanceof View)) {
            return;
        }
        View lyrics = (View) lyricsField;
        if (lyrics.getParent() != holder) {
            return;
        }
        int index = holder.indexOfChild(lyrics);
        holder.addView(new Header(c), index);
    }

    static final class Header extends LinearLayout {
        private final LinearLayout actions;

        Header(Context c) {
            super(c);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(DeskKit.dp(16), DeskKit.dp(4), DeskKit.dp(10), 0);
            setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeskKit.dp(48)));
            android.widget.TextView title = DeskKit.label(c, 15, DeskKit.text, DeskKit.bold);
            com.music.spotui.stream.Lang.setText(title, "Lyrics");
            addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            actions = new LinearLayout(c);
            actions.setOrientation(HORIZONTAL);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            actions.addView(button(c, DeskIcons.EXPAND, "Expand lyrics", new Runnable() {
                public void run() {
                    Desk.expandLyrics();
                }
            }));
            actions.addView(button(c, DeskIcons.FULLSCREEN, "Full screen lyrics", new Runnable() {
                public void run() {
                    Desk.toggleFull();
                }
            }));
            actions.setAlpha(0.6f);
            addView(actions, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            setVisibility(Desk.active ? VISIBLE : GONE);
        }

        private static ImageView button(Context c, int kind, String label, final Runnable r) {
            ImageView v = DeskKit.icon(c, kind, DeskKit.text, 38, 19);
            v.setBackground(DeskKit.ripple(DeskKit.round(0x40000000, 19), 19));
            com.music.spotui.stream.Lang.describe(v, label);
            v.setTooltipText(label);
            v.setOnClickListener(new OnClickListener() {
                public void onClick(View view) {
                    r.run();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(DeskKit.dp(38), DeskKit.dp(38));
            lp.setMargins(DeskKit.dp(4), 0, 0, 0);
            v.setLayoutParams(lp);
            return v;
        }

        public boolean dispatchHoverEvent(MotionEvent e) {
            int a = e.getActionMasked();
            actions.animate().cancel();
            actions.animate().alpha(a == MotionEvent.ACTION_HOVER_EXIT ? 0.6f : 1f).setDuration(140).start();
            return super.dispatchHoverEvent(e);
        }

        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            setVisibility(Desk.active ? VISIBLE : GONE);
        }
    }
}
