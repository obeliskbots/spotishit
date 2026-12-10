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
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayDeque;

final class DeskTop {
    static final ArrayDeque<String> forward = new ArrayDeque<String>();

    final FrameLayout view;
    final FrameLayout slot;
    private final ImageView backButton;
    private final ImageView forwardButton;
    private final ImageView home;
    private final LinearLayout pill;
    private final TextView hint;
    private final GradientDrawable pillBg;
    private final LinearLayout middle;
    private final TextView brand;
    private int lastWidth;
    private String lastRoute = "";
    private boolean adopted;

    DeskTop(Context c) {
        view = new FrameLayout(c);
        view.setBackgroundColor(DeskKit.bg);

        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.HORIZONTAL);
        left.setGravity(Gravity.CENTER_VERTICAL);
        left.setPadding(DeskKit.dp(16), 0, 0, 0);
        ImageView logo = new ImageView(c);
        try {
            Drawable icon = c.getPackageManager().getApplicationIcon(c.getPackageName());
            logo.setImageDrawable(icon);
        } catch (Throwable ignored) {
        }
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        DeskKit.clip(logo, 0, true);
        com.music.spotui.stream.Lang.describe(logo, "Spotishit home");
        logo.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.root("Home");
            }
        });
        left.addView(logo, new LinearLayout.LayoutParams(DeskKit.dp(30), DeskKit.dp(30)));
        brand = DeskKit.label(c, 17, DeskKit.text, DeskKit.title);
        com.music.spotui.stream.Lang.setText(brand, "Spotishit");
        brand.setPadding(DeskKit.dp(10), 0, DeskKit.dp(14), 0);
        left.addView(brand);
        backButton = DeskKit.icon(c, DeskIcons.BACK, DeskKit.text, 34, 20);
        com.music.spotui.stream.Lang.describe(backButton, "Go back");
        backButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.back();
            }
        });
        left.addView(backButton, new LinearLayout.LayoutParams(DeskKit.dp(28), DeskKit.dp(28)));
        forwardButton = DeskKit.icon(c, DeskIcons.FORWARD, DeskKit.sub, 34, 20);
        com.music.spotui.stream.Lang.describe(forwardButton, "Go forward");
        forwardButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                goForward();
            }
        });
        left.addView(forwardButton, new LinearLayout.LayoutParams(DeskKit.dp(28), DeskKit.dp(28)));
        view.addView(left, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, DeskKit.dp(52), Gravity.START | Gravity.BOTTOM));

        middle = new LinearLayout(c);
        middle.setOrientation(LinearLayout.HORIZONTAL);
        middle.setGravity(Gravity.CENTER_VERTICAL);
        home = new ImageView(c);
        home.setScaleType(ImageView.ScaleType.CENTER);
        home.setBackground(DeskKit.ripple(DeskKit.round(DeskKit.raised, 22), 22));
        com.music.spotui.stream.Lang.describe(home, "Home");
        home.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.root("Home");
            }
        });
        middle.addView(home, new LinearLayout.LayoutParams(DeskKit.dp(36), DeskKit.dp(36)));

        pill = new LinearLayout(c);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(DeskKit.dp(14), 0, DeskKit.dp(4), 0);
        pillBg = DeskKit.round(DeskKit.raised, 22);
        pill.setBackground(DeskKit.ripple(pillBg, 22));
        pill.setClickable(true);
        com.music.spotui.stream.Lang.describe(pill, "Search");
        pill.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.openSearch();
            }
        });
        ImageView glass = new ImageView(c);
        glass.setImageDrawable(new DeskIcons(DeskIcons.SEARCH, DeskKit.sub, DeskKit.dp(20)));
        glass.setScaleType(ImageView.ScaleType.CENTER);
        pill.addView(glass, new LinearLayout.LayoutParams(DeskKit.dp(26), DeskKit.dp(26)));
        slot = new FrameLayout(c);
        hint = DeskKit.label(c, 13, DeskKit.sub, DeskKit.regular);
        com.music.spotui.stream.Lang.setText(hint, "What do you want to play?");
        hint.setGravity(Gravity.CENTER_VERTICAL);
        hint.setPadding(DeskKit.dp(10), 0, DeskKit.dp(10), 0);
        slot.addView(hint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pill.addView(slot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        View divider = new View(c);
        divider.setBackgroundColor(DeskKit.line);
        LinearLayout.LayoutParams dv = new LinearLayout.LayoutParams(DeskKit.dp(1), DeskKit.dp(22));
        dv.setMargins(DeskKit.dp(4), 0, DeskKit.dp(2), 0);
        pill.addView(divider, dv);
        ImageView browse = DeskKit.icon(c, DeskIcons.BROWSE, DeskKit.sub, 38, 20);
        com.music.spotui.stream.Lang.describe(browse, "Browse all");
        browse.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.root("Search");
            }
        });
        pill.addView(browse, new LinearLayout.LayoutParams(DeskKit.dp(38), DeskKit.dp(38)));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(DeskKit.dp(440), DeskKit.dp(36));
        pp.setMargins(DeskKit.dp(8), 0, 0, 0);
        middle.addView(pill, pp);
        view.addView(middle, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, DeskKit.dp(52), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM));

        right = new LinearLayout(c);
        right.setOrientation(LinearLayout.HORIZONTAL);
        right.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        right.setPadding(0, 0, DeskKit.dp(16), 0);
        ImageView history=DeskKit.icon(c,DeskIcons.HISTORY,DeskKit.sub,36,19);
        com.music.spotui.stream.Lang.describe(history, "Listening history");
        history.setTooltipText("Listening history");
        history.setOnClickListener(v -> Desk.go(Desk.routeOf("History")));
        right.addView(history,new LinearLayout.LayoutParams(DeskKit.dp(36),DeskKit.dp(36)));
        avatar = new ImageView(c);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatar.setBackground(DeskKit.round(DeskKit.soft, 18));
        avatar.setImageDrawable(new DeskIcons(DeskIcons.ARTIST, DeskKit.sub, DeskKit.dp(18)));
        DeskKit.clip(avatar, 0, true);
        com.music.spotui.stream.Lang.describe(avatar, "Account and settings");
        avatar.setTooltipText("Account and settings");
        avatar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Desk.showAccount();
            }
        });
        FrameLayout ring = new FrameLayout(c);
        ring.setBackground(DeskKit.ripple(DeskKit.round(DeskKit.raised, 22), 22));
        ring.setPadding(DeskKit.dp(4), DeskKit.dp(4), DeskKit.dp(4), DeskKit.dp(4));
        ring.addView(avatar, new FrameLayout.LayoutParams(DeskKit.dp(28), DeskKit.dp(28)));
        right.addView(ring, new LinearLayout.LayoutParams(DeskKit.dp(36), DeskKit.dp(36)));
        view.addView(right, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, DeskKit.dp(52), Gravity.END | Gravity.BOTTOM));
        update();
    }

    private LinearLayout right;
    private ImageView avatar;
    private String avatarUrl = "";
    private int reserve = -1;

    void captionReserve(int px, int height) {
        if (px == reserve) {
            return;
        }
        reserve = px;
        right.setPadding(0, 0, DeskKit.dp(16) + px, 0);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) right.getLayoutParams();
        lp.gravity = px > 0 ? (Gravity.END | Gravity.TOP) : (Gravity.END | Gravity.BOTTOM);
        lp.height = px > 0 ? Math.max(DeskKit.dp(36), height) : DeskKit.dp(52);
        right.setLayoutParams(lp);
    }

    Rect avatarRect(View relativeTo) {
        int[] a = new int[2];
        int[] b = new int[2];
        avatar.getLocationInWindow(a);
        relativeTo.getLocationInWindow(b);
        return new Rect(a[0] - b[0], a[1] - b[1], a[0] - b[0] + avatar.getWidth(), a[1] - b[1] + avatar.getHeight());
    }

    void adopt(View fieldView, EditText input) {
        fieldView.setBackground(null);
        fieldView.setPadding(0, 0, 0, 0);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        input.setTextColor(DeskKit.text);
        input.setHintTextColor(DeskKit.sub);
        input.setBackground(null);
        com.music.spotui.stream.Lang.setHint(input, "What do you want to play?");
        input.setPadding(DeskKit.dp(10), 0, DeskKit.dp(36), 0);
        slot.addView(fieldView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        hint.setVisibility(View.GONE);
        pillBg.setStroke(DeskKit.dp(1), DeskKit.alpha(DeskKit.brand, 0.55f));
        adopted = true;
    }

    void resize(int width) {
        int key = width + reserve;
        if (key == lastWidth) {
            return;
        }
        lastWidth = key;
        boolean compact = width < DeskKit.dp(1100);
        brand.setVisibility(compact ? View.GONE : View.VISIBLE);
        int left = DeskKit.dp(compact ? 140 : 256);
        int right = DeskKit.dp(108) + Math.max(0, reserve);
        int available = Math.max(DeskKit.dp(300), Math.min(DeskKit.dp(480), width - left - right - DeskKit.dp(16)));
        FrameLayout.LayoutParams mp = (FrameLayout.LayoutParams) middle.getLayoutParams();
        mp.gravity = Gravity.START | Gravity.BOTTOM;
        mp.leftMargin = Math.max(left, Math.min((width - available) / 2, width - available - right));
        mp.width = available;
        middle.setLayoutParams(mp);
        LinearLayout.LayoutParams pp = (LinearLayout.LayoutParams) pill.getLayoutParams();
        pp.width = available - DeskKit.dp(44);
        pill.setLayoutParams(pp);
    }

    void release() {
        if (!adopted) {
            return;
        }
        adopted = false;
        for (int i = slot.getChildCount() - 1; i >= 0; i--) {
            if (slot.getChildAt(i) != hint) {
                slot.removeViewAt(i);
            }
        }
        hint.setVisibility(View.VISIBLE);
        pillBg.setStroke(0, 0);
    }

    Rect pillRect(View relativeTo) {
        int[] a = new int[2];
        int[] b = new int[2];
        pill.getLocationInWindow(a);
        relativeTo.getLocationInWindow(b);
        int x = a[0] - b[0];
        int y = a[1] - b[1];
        return new Rect(x, y, x + pill.getWidth(), y + pill.getHeight());
    }

    static void goForward() {
        String route = forward.poll();
        Object nav = Desk.nav();
        if (route == null || nav == null || route.indexOf('{') >= 0) {
            return;
        }
        try {
            ((androidx.navigation.NavController) nav).navigate(route);
        } catch (Throwable ignored) {
        }
    }

    void update() {
        String route = Desk.currentRoute();
        boolean atHome = route.equals(Desk.routeOf("Home"));
        if (!route.equals(lastRoute) || home.getDrawable() == null) {
            lastRoute = route;
            home.setImageDrawable(new DeskIcons(atHome ? DeskIcons.HOME_FILL : DeskIcons.HOME, atHome ? DeskKit.text : DeskKit.sub, DeskKit.dp(22)));
        }
        Object nav = Desk.nav();
        boolean canBack = nav != null && DeskKit.call(nav, "getPreviousBackStackEntry") != null;
        DeskKit.tint(backButton, DeskIcons.BACK, canBack ? DeskKit.text : DeskKit.alpha(DeskKit.sub, 0.45f), 20);
        if (avatar != null) {
            Object cache = DeskKit.field(null, "com.music.spotui.data.api.ProfileCache", "INSTANCE");
            String url = DeskKit.str(DeskKit.call(cache, "getImageUrl"));
            if (url.length() > 0 && !url.equals(avatarUrl)) {
                avatarUrl = url;
                DeskKit.image(avatar, url, DeskKit.dp(28));
            }
        }
        boolean canForward = !forward.isEmpty();
        DeskKit.tint(forwardButton, DeskIcons.FORWARD, canForward ? DeskKit.text : DeskKit.alpha(DeskKit.sub, 0.45f), 20);
    }
}
