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
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

final class DeskKit {
    static float density = 1f;
    static int bg = 0xFF0C1315;
    static int card = 0xFF162023;
    static int raised = com.music.spotui.stream.ThemeStore.map(0xFF202B2F);
    static int soft = 0xFF2B373B;
    static int line = 0xFF3A4A51;
    static int text = 0xFFE4F5FC;
    static int sub = 0xFF8EA5AF;
    static int accent = com.music.spotui.stream.ThemeStore.map(0xFFBEEBFF);
    static int brand = com.music.spotui.stream.ThemeStore.map(0xFFFF5364);
    static int ink = 0xFF0C1315;
    static Typeface regular = Typeface.DEFAULT;
    static Typeface bold = Typeface.DEFAULT_BOLD;
    static Typeface title = Typeface.DEFAULT_BOLD;
    private static boolean styled;

    private static final Map<String, Method> METHODS = new HashMap<String, Method>();
    private static final Map<String, Field> FIELDS = new HashMap<String, Field>();
    private static final Object MISSING = new Object();

    private DeskKit() {
    }

    static void style(Activity a) {
        density = a.getResources().getDisplayMetrics().density;
        if (styled) {
            return;
        }
        styled = true;
        card = theme("getAppBackground", card);
        raised = theme("getZiroSurface", raised);
        soft = theme("getZiroSurfaceSoft", soft);
        text = theme("getZiroTextPrimary", text);
        sub = theme("getZiroTextSecondary", sub);
        accent = theme("getZiroAccent", accent);
        brand = theme("getZiroRed", brand);
        line = theme("getZiroOutline", line);
        bg = blend(card, 0xFF000000, 0.45f);
        ink = blend(card, 0xFF000000, 0.35f);
        regular = font(a, "montserrat_regular", Typeface.DEFAULT);
        bold = font(a, "montserrat_bold", Typeface.DEFAULT_BOLD);
        title = font(a, "montserrat_extrabold", bold);
    }

    private static Object unit;
    private static int lowPower = -1;

    static Object unit() {
        if (unit == null) {
            unit = field(null, "kotlin.Unit", "INSTANCE");
        }
        return unit;
    }

    static boolean lowPower(Context c) {
        if (lowPower < 0) {
            boolean low = false;
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                int cores = Runtime.getRuntime().availableProcessors();
                low = am.isLowRamDevice() || mi.totalMem < (6L << 30) || cores <= 4;
                if (!Desk.isChromebook(c) && mi.totalMem >= (4L << 30)) {
                    low = am.isLowRamDevice();
                }
            } catch (Throwable ignored) {
            }
            lowPower = low ? 1 : 0;
        }
        return lowPower == 1;
    }

    static GradientDrawable card(int color, float radiusDp, boolean edge) {
        GradientDrawable g = round(color, radiusDp);
        if (edge) {
            g.setStroke(Math.max(1, dp(1)), alpha(brand, 0.22f));
        }
        return g;
    }

    static int dp(float value) {
        return Math.round(value * density);
    }

    static int blend(int from, int to, float amount) {
        float k = Math.max(0f, Math.min(1f, amount));
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * k);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * k);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    static int alpha(int color, float amount) {
        return (Math.round(Math.max(0f, Math.min(1f, amount)) * 255f) << 24) | (color & 0x00FFFFFF);
    }

    private static int theme(String name, int fallback) {
        try {
            Object value = Class.forName("com.music.spotui.ui.theme.ColorKt").getMethod(name).invoke(null);
            Method toArgb = Class.forName("androidx.compose.ui.graphics.ColorKt").getMethod("toArgb-8_81llA", long.class);
            return ((Integer) toArgb.invoke(null, value)).intValue();
        } catch (Throwable error) {
            return fallback;
        }
    }

    private static Typeface font(Context c, String name, Typeface fallback) {
        Resources res = c.getResources();
        int id = 0;
        if ("montserrat_regular".equals(name)) {
            id = com.music.spotui.R.font.montserrat_regular;
        } else if ("montserrat_bold".equals(name)) {
            id = com.music.spotui.R.font.montserrat_bold;
        } else if ("montserrat_extrabold".equals(name)) {
            id = com.music.spotui.R.font.montserrat_extrabold;
        } else if ("montserrat_variable".equals(name)) {
            id = com.music.spotui.R.font.montserrat_regular;
        }
        if (id == 0) {
            id = res.getIdentifier(name, "font", c.getPackageName());
        }
        try {
            if (id != 0) {
                Typeface face = res.getFont(id);
                if (face != null) {
                    return face;
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    static TextView label(Context c, float sp, int color, Typeface face) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(face);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        return t;
    }

    static void text(TextView view, String value) {
        if (!TextUtils.equals(view.getText(), value)) {
            com.music.spotui.stream.Lang.setText(view, value);
        }
    }

    static GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    static Drawable ripple(float radiusDp) {
        GradientDrawable mask = round(Color.WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, mask);
    }

    static Drawable hoverBackground(float radius) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_hovered}, round(alpha(text, 0.065f), radius));
        states.addState(new int[]{android.R.attr.state_focused}, round(alpha(text, 0.09f), radius));
        states.addState(new int[]{}, round(0, radius));
        return ripple(states, radius);
    }

    static Drawable ripple(Drawable content, float radiusDp) {
        GradientDrawable mask = round(Color.WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), content, mask);
    }

    static ImageView icon(Context c, int kind, int color, float boxDp, float glyphDp) {
        ImageView v = new ImageView(c);
        v.setImageDrawable(new DeskIcons(kind, color, dp(glyphDp)));
        v.setScaleType(ImageView.ScaleType.CENTER);
        v.setBackground(hoverBackground(boxDp / 2f));
        v.setMinimumWidth(dp(boxDp));
        v.setMinimumHeight(dp(boxDp));
        v.setPointerIcon(android.view.PointerIcon.getSystemIcon(c, android.view.PointerIcon.TYPE_HAND));
        v.setOnHoverListener(new View.OnHoverListener() {
            public boolean onHover(View target, android.view.MotionEvent event) {
                boolean over = event.getActionMasked() != android.view.MotionEvent.ACTION_HOVER_EXIT;
                target.animate().scaleX(over ? 1.08f : 1f).scaleY(over ? 1.08f : 1f).setDuration(110).start();
                return false;
            }
        });
        return v;
    }

    static void tint(ImageView v, int kind, int color, float glyphDp) {
        Drawable d = v.getDrawable();
        if (d instanceof DeskIcons && ((DeskIcons) d).same(kind, color)) {
            return;
        }
        v.setImageDrawable(new DeskIcons(kind, color, dp(glyphDp)));
    }

    static void clip(View v, final float radiusDp, final boolean circle) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            public void getOutline(View view, Outline outline) {
                if (circle) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                } else {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(radiusDp));
                }
            }
        });
        v.setClipToOutline(true);
    }

    static Method method(Class<?> type, String name, int count) {
        String key = type.getName() + '#' + name + '/' + count;
        synchronized (METHODS) {
            if (METHODS.containsKey(key)) {
                return METHODS.get(key);
            }
        }
        Method found = null;
        for (Class<?> c = type; c != null && found == null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == count) {
                    found = m;
                    break;
                }
            }
        }
        if (found == null) {
            for (Method m : type.getMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == count) {
                    found = m;
                    break;
                }
            }
        }
        if (found != null) {
            try {
                found.setAccessible(true);
            } catch (Throwable ignored) {
            }
        }
        synchronized (METHODS) {
            METHODS.put(key, found);
        }
        return found;
    }

    static Object call(Object target, String name, Object... args) {
        if (target == null) {
            return null;
        }
        try {
            Method m = method(target.getClass(), name, args.length);
            return m == null ? null : m.invoke(target, args);
        } catch (Throwable error) {
            return null;
        }
    }

    static Object statik(String className, String name, Object... args) {
        try {
            Method m = method(Class.forName(className), name, args.length);
            return m == null ? null : m.invoke(null, args);
        } catch (Throwable error) {
            return null;
        }
    }

    static Object field(Object target, String className, String name) {
        try {
            Class<?> type = target != null ? target.getClass() : Class.forName(className);
            String key = type.getName() + '.' + name;
            Field f;
            synchronized (FIELDS) {
                f = FIELDS.get(key);
            }
            if (f == null) {
                for (Class<?> c = type; c != null && f == null; c = c.getSuperclass()) {
                    try {
                        f = c.getDeclaredField(name);
                    } catch (NoSuchFieldException ignored) {
                    }
                }
                if (f == null) {
                    return null;
                }
                f.setAccessible(true);
                synchronized (FIELDS) {
                    FIELDS.put(key, f);
                }
            }
            return f.get(target);
        } catch (Throwable error) {
            return null;
        }
    }

    static Object value(Object state) {
        if (state == null) {
            return null;
        }
        return call(state, "getValue");
    }

    static void set(Object state, Object v) {
        call(state, "setValue", v);
    }

    static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    static int num(Object v) {
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    static long lng(Object v) {
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    static boolean yes(Object v) {
        return Boolean.TRUE.equals(v);
    }

    static String time(long ms) {
        if (ms < 0) {
            ms = 0;
        }
        long s = ms / 1000L;
        long h = s / 3600L;
        long m = (s % 3600L) / 60L;
        long r = s % 60L;
        if (h > 0) {
            return h + ":" + (m < 10 ? "0" : "") + m + ":" + (r < 10 ? "0" : "") + r;
        }
        return m + ":" + (r < 10 ? "0" : "") + r;
    }

    static String firstArtist(String singer) {
        if (singer == null) {
            return "";
        }
        String s = singer;
        int cut = s.length();
        for (String sep : new String[]{",", " & ", " feat", " ft.", " x "}) {
            int at = s.indexOf(sep);
            if (at > 0 && at < cut) {
                cut = at;
            }
        }
        return s.substring(0, cut).trim();
    }

    static void image(ImageView view, String url, int px) {
        try {
            if (com.music.spotui.stream.PlaybackArtwork.image(view, url, px)) {
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (url == null || url.length() == 0) {
                com.bumptech.glide.Glide.with(view).clear(view);
                view.setImageDrawable(null);
                return;
            }
            ((com.bumptech.glide.RequestBuilder) com.bumptech.glide.Glide.with(view).load(url).override(px, px).centerCrop()).into(view);
        } catch (Throwable error) {
            view.setImageDrawable(null);
        }
    }

    static int dominant(ImageView view, int fallback) {
        try {
            Drawable d = view.getDrawable();
            Bitmap source = null;
            if (d instanceof BitmapDrawable) {
                source = ((BitmapDrawable) d).getBitmap();
            } else if (d != null) {
                Object b = call(d, "getFirstFrame");
                if (b instanceof Bitmap) {
                    source = (Bitmap) b;
                }
            }
            if (source == null) {
                return fallback;
            }
            Bitmap soft = source.getConfig() == Bitmap.Config.HARDWARE ? source.copy(Bitmap.Config.ARGB_8888, false) : source;
            Bitmap small = Bitmap.createScaledBitmap(soft, 12, 12, true);
            long r = 0, g = 0, b = 0, w = 0;
            for (int y = 0; y < 12; y++) {
                for (int x = 0; x < 12; x++) {
                    int p = small.getPixel(x, y);
                    float[] hsv = new float[3];
                    Color.colorToHSV(p, hsv);
                    long weight = 1 + Math.round(hsv[1] * 6f) + Math.round((1f - Math.abs(hsv[2] - 0.6f)) * 3f);
                    r += Color.red(p) * weight;
                    g += Color.green(p) * weight;
                    b += Color.blue(p) * weight;
                    w += weight;
                }
            }
            if (small != soft) {
                small.recycle();
            }
            if (soft != source) {
                soft.recycle();
            }
            if (w == 0) {
                return fallback;
            }
            int c = Color.rgb((int) (r / w), (int) (g / w), (int) (b / w));
            float[] hsv = new float[3];
            Color.colorToHSV(c, hsv);
            hsv[1] = Math.min(1f, hsv[1] * 1.25f);
            hsv[2] = Math.max(0.28f, Math.min(0.55f, hsv[2]));
            return Color.HSVToColor(hsv);
        } catch (Throwable error) {
            return fallback;
        }
    }
}
