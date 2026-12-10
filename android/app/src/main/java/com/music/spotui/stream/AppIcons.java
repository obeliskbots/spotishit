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

package com.music.spotui.stream;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Settings > Appearance > App icon. The launcher icon is one of several built-in looks, each an
 * activity alias of the main screen; picking one enables its alias and disables the others.
 */
public final class AppIcons {
    private static final String PREFS = "spotishit_app_icon";
    static final String[] IDS = {"Default", "Midnight", "Light", "Violet", "Ocean", "Gold", "Mono"};
    static final String[] NAMES = {"Disco", "Midnight", "Daylight", "Violet", "Ocean", "Gold", "Silver"};
    private static final String ALIAS = "com.music.spotui.icon.";

    private AppIcons() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, 0); }

    static int mipmap(Context c, String id) {
        String name = id.equals("Default") ? "ic_launcher" : "ic_launcher_" + id.toLowerCase(java.util.Locale.ROOT);
        return c.getResources().getIdentifier(name, "mipmap", c.getPackageName());
    }

    /** The icon in use, read from which alias the package manager has enabled. */
    static String current(Context c) {
        PackageManager pm = c.getPackageManager();
        for (String id : IDS) {
            int state = pm.getComponentEnabledSetting(new ComponentName(c, ALIAS + id));
            boolean on = state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    || (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && id.equals("Default"));
            if (on) return id;
        }
        return "Default";
    }

    static String summary(Context c) {
        String id = current(c);
        for (int i = 0; i < IDS.length; i++) if (IDS[i].equals(id)) return NAMES[i];
        return NAMES[0];
    }

    /** Switches the launcher icon. The new alias is enabled before the old one is turned off. */
    static void use(Context c, String id) {
        PackageManager pm = c.getPackageManager();
        pm.setComponentEnabledSetting(new ComponentName(c, ALIAS + id), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        for (String other : IDS) {
            if (other.equals(id)) continue;
            pm.setComponentEnabledSetting(new ComponentName(c, ALIAS + other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        }
        prefs(c).edit().putString("icon", id).apply();
    }

    static void page(Context c, SoundSettings.Host host) {
        host.open("App icon", "Appearance", () -> {
            LinearLayout content = host.content();
            String active = current(c);

            LinearLayout grid = new LinearLayout(c); grid.setOrientation(LinearLayout.VERTICAL);
            grid.setPadding(SoundSettings.dp(c, 16), SoundSettings.dp(c, 12), SoundSettings.dp(c, 16), SoundSettings.dp(c, 8));
            content.addView(grid);
            LinearLayout line = null;
            for (int i = 0; i < IDS.length; i++) {
                if (i % 4 == 0) { line = new LinearLayout(c); grid.addView(line, new LinearLayout.LayoutParams(-1, -2)); }
                final String id = IDS[i];
                line.addView(tile(c, mipmap(c, id), NAMES[i], id.equals(active), () -> {
                    if (id.equals(current(c))) return;
                    use(c, id);
                    SoundSettings.toast(c, "Icon changed. Your launcher can take a few seconds to show it.");
                    page(c, host);
                }), new LinearLayout.LayoutParams(0, -2, 1));
            }
            for (int pad = IDS.length % 4; pad != 0 && pad < 4; pad++) line.addView(new FrameLayout(c), new LinearLayout.LayoutParams(0, 1, 1));
        });
    }

    private static LinearLayout tile(Context c, int icon, String label, boolean on, Runnable pick) {
        LinearLayout tile = new LinearLayout(c); tile.setOrientation(LinearLayout.VERTICAL); tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setPadding(0, SoundSettings.dp(c, 10), 0, SoundSettings.dp(c, 10));
        FrameLayout frame = new FrameLayout(c);
        int pad = SoundSettings.dp(c, 4);
        frame.setPadding(pad, pad, pad, pad);
        if (on) {
            android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
            ring.setCornerRadius(SoundSettings.dp(c, 24)); ring.setStroke(SoundSettings.dp(c, 3), SoundSettings.brand());
            frame.setBackground(ring);
        }
        ImageView image = new ImageView(c); image.setImageResource(icon); image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        frame.addView(image, new FrameLayout.LayoutParams(SoundSettings.dp(c, 60), SoundSettings.dp(c, 60)));
        // The ring hugs the icon instead of stretching across the tile.
        tile.addView(frame, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView name = SoundSettings.label(c, label, 13, on ? 1 : 0, on ? SoundSettings.text() : SoundSettings.muted());
        name.setGravity(Gravity.CENTER); name.setPadding(0, SoundSettings.dp(c, 6), 0, 0);
        tile.addView(name);
        tile.setBackground(SoundSettings.ripple()); tile.setFocusable(true); tile.setClickable(true);
        Lang.describe(tile, label + " icon" + (on ? ", in use" : ""));
        tile.setOnClickListener(v -> pick.run());
        return tile;
    }
}
