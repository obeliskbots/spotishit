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
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import java.lang.reflect.Method;
import kotlin.jvm.functions.Function0;

final class DeskProfile {
    private static FrameLayout scrim;
    private static FrameLayout card;

    private DeskProfile() {
    }

    static boolean isOpen() {
        return scrim != null && scrim.getParent() != null;
    }

    static void show(final Object account, final Object refresh) {
        Desk.MAIN.post(new Runnable() {
            public void run() {
                open(account, refresh);
            }
        });
    }

    private static void open(final Object account, final Object refresh) {
        Activity a = Desk.activity();
        if (a == null || account == null) {
            return;
        }
        dismiss();
        DeskKit.statik("com.music.spotui.play.SearchOverlay", "close", Integer.valueOf(0));
        FrameLayout content = (FrameLayout) a.findViewById(android.R.id.content);
        if (content == null) {
            return;
        }
        scrim = new FrameLayout(a);
        scrim.setBackgroundColor(0x33000000);
        scrim.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                    dismiss();
                }
                return true;
            }
        });
        card = new FrameLayout(a);
        card.setBackground(DeskKit.card(DeskKit.card, 14, true));
        card.setElevation(DeskKit.dp(24));
        card.setClickable(true);
        DeskKit.clip(card, 14, false);
        try {
            final Method panel = DeskHost.composable("com.music.spotui.ui.components.SpotuiProfilePanelKt", "SpotuiProfilePanel", 12);
            final Object onAccount = go("Settings");
            final Object onHistory = go("History");
            final Object onSettings = go("Settings");
            final Object onLiked = go("Liked");
            final Object onDownloads = go("Downloads");
            final Object onSearch = DeskHost.action(new Runnable() {
                public void run() {
                    dismiss();
                    Desk.openSearch();
                }
            });
            final Object onRefresh = DeskHost.action(new Runnable() {
                public void run() {
                    dismiss();
                    if (refresh instanceof Function0) {
                        ((Function0<?>) refresh).invoke();
                    }
                }
            });
            View host = DeskHost.view(a, new DeskHost.Body() {
                public void compose(Object composer) {
                    DeskHost.call(panel, null, account, onAccount, onHistory, onRefresh, onSettings, onLiked, onDownloads, onSearch, null, composer, Integer.valueOf(0), Integer.valueOf(0x100));
                }
            });
            card.addView(host, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable error) {
            Log.w(Desk.TAG, "profile panel failed", error);
            scrim = null;
            card = null;
            return;
        }
        scrim.addView(card, new FrameLayout.LayoutParams(DeskKit.dp(380), DeskKit.dp(600), Gravity.TOP | Gravity.START));
        content.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        relayout();
    }

    private static Object go(final String route) {
        return DeskHost.action(new Runnable() {
            public void run() {
                dismiss();
                Desk.go(Desk.routeOf(route));
            }
        });
    }

    static void relayout() {
        if (card == null || scrim == null || scrim.getParent() == null) {
            return;
        }
        View parent = (View) scrim.getParent();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) card.getLayoutParams();
        int height = Math.min(DeskKit.dp(520), parent.getHeight() - Desk.topH - Desk.playerH - DeskKit.dp(8));
        lp.width = Math.min(DeskKit.dp(320), parent.getWidth() - DeskKit.dp(16));
        lp.height = Math.max(DeskKit.dp(240), height);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        lp.topMargin = Desk.topH + DeskKit.dp(4);
        lp.leftMargin = Math.max(DeskKit.dp(8), parent.getWidth() - lp.width - DeskKit.dp(12));
        if (Desk.top != null) {
            android.graphics.Rect r = Desk.top.avatarRect(parent);
            if (r.width() > 0) {
                lp.leftMargin = Math.max(DeskKit.dp(8), Math.min(parent.getWidth() - lp.width - DeskKit.dp(8), r.right - lp.width));
                lp.topMargin = r.bottom + DeskKit.dp(10);
                lp.height = Math.max(DeskKit.dp(240), Math.min(lp.height, parent.getHeight() - lp.topMargin - Desk.playerH - DeskKit.dp(8)));
            }
        }
        card.setLayoutParams(lp);
    }

    static void dismiss() {
        if (scrim != null && scrim.getParent() instanceof ViewGroup) {
            ((ViewGroup) scrim.getParent()).removeView(scrim);
        }
        scrim = null;
        card = null;
    }
}
