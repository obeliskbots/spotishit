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

package com.music.spotui.dj;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import java.io.File;
import java.io.FileOutputStream;

final class DjArt {
    static final int RED = 0xffff3b4a;
    static final int BG = 0xff182225;
    static final int SURFACE = 0xff202b2f;
    static final int RAISED = 0xff2b363a;
    static final int SOFT = 0xff344044;
    static final int ACCENT = 0xffc8ecfa;
    static final int TEXT = 0xffeaf6fb;
    static final int MUTED = 0xff829aa5;
    static final int OUTLINE = 0xff405158;

    private static Typeface title;
    private static Typeface body;
    private static boolean fontsLoaded;

    private DjArt() {
    }

    static int theme(String getter, int fallback) {
        try {
            long packed = ((Number) Class.forName("com.music.spotui.ui.theme.ColorKt").getMethod(getter).invoke(null)).longValue();
            if ((packed & 0x3fL) != 0) {
                return fallback;
            }
            int value = (int) (packed >>> 32);
            return (value >>> 24) == 0 ? fallback : value;
        } catch (Throwable error) {
            return fallback;
        }
    }

    static synchronized void fonts(Context context) {
        if (fontsLoaded) {
            return;
        }
        fontsLoaded = true;
        Resources res = context.getResources();
        title = font(context, res, "montserrat_black");
        body = font(context, res, "montserrat_bold");
    }

    private static Typeface font(Context context, Resources res, String name) {
        try {
            int id = res.getIdentifier(name, "font", context.getPackageName());
            return id == 0 ? null : res.getFont(id);
        } catch (Throwable error) {
            return null;
        }
    }

    static Typeface title(Context context) {
        fonts(context);
        return title != null ? title : Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    }

    static Typeface body(Context context) {
        fonts(context);
        return body != null ? body : Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    }

    static void ring(Canvas canvas, Paint paint, float cx, float cy, float r, float phase, float energy, int color) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        int strands = r > 60 ? 14 : 5;
        float spread = r * 0.028f * (0.7f + 0.6f * energy);
        float base = Math.max(1f, r * 0.012f);
        for (int glow = 3; glow >= 1; glow--) {
            paint.setColor(color);
            paint.setAlpha((int) (30 / glow * (0.6f + 0.4f * energy)));
            paint.setStrokeWidth(base * 9 * glow);
            canvas.drawCircle(cx, cy, r, paint);
            canvas.drawPath(curve(cx, cy, r, phase, 0), paint);
        }
        for (int i = 0; i < strands; i++) {
            float k = strands == 1 ? 0 : (i / (float) (strands - 1)) - 0.5f;
            float wobble = (float) Math.sin(phase * 1.7f + i * 0.9f) * spread * 0.35f;
            float offset = k * spread * 2 + wobble;
            paint.setColor(color);
            paint.setAlpha((int) (110 + 145 * (1 - Math.abs(k) * 1.6f)));
            paint.setStrokeWidth(base * (1.1f - Math.abs(k)));
            canvas.drawCircle(cx, cy, r + offset, paint);
            canvas.drawPath(curve(cx, cy, r + offset * 0.6f, phase, offset), paint);
        }
        paint.setColor(Color.WHITE);
        paint.setAlpha(120);
        paint.setStrokeWidth(base * 0.6f);
        canvas.drawCircle(cx, cy, r, paint);
        paint.setAlpha(255);
    }

    private static Path curve(float cx, float cy, float r, float phase, float offset) {
        Path path = new Path();
        float sway = (float) Math.sin(phase * 0.8f) * r * 0.06f;
        float o = offset * 0.5f;
        path.moveTo(cx - 0.82f * r, cy - 0.57f * r);
        path.cubicTo(cx - 0.50f * r + o, cy - 0.98f * r, cx + 0.80f * r + sway + o, cy - 0.42f * r, cx + 0.12f * r + o, cy + o * 0.4f);
        path.cubicTo(cx - 0.56f * r - sway + o, cy + 0.42f * r, cx + 0.50f * r + o, cy + 0.98f * r, cx + 0.82f * r, cy + 0.57f * r);
        return path;
    }

    static void backdrop(Canvas canvas, Paint paint, float w, float h, float glow, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(0, 0, 0, h, new int[] {0xff1a0507, 0xff0b0203, 0xff120405}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        float r = Math.max(w, h) * 0.55f;
        paint.setShader(new RadialGradient(w / 2, h * 0.45f, r, new int[] {(color & 0x00ffffff) | ((int) (70 * glow) << 24), 0x00000000}, null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(null);
    }

    static Bitmap cover(Context context, int size, String label) {
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        backdrop(canvas, paint, size, size, 1f, RED);
        ring(canvas, paint, size / 2f, size * 0.44f, size * 0.29f, 1.2f, 0.6f, RED);
        if (label != null) {
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(RED);
            paint.setTypeface(title(context));
            paint.setTextSize(size * 0.12f);
            canvas.drawText(label, size * 0.07f, size * 0.92f, paint);
        }
        return bitmap;
    }

    static synchronized String coverFile(Context context) {
        File dir = new File(context.getFilesDir(), "dj");
        dir.mkdirs();
        File file = new File(dir, "dj_cover_v2.png");
        if (!file.isFile() || file.length() < 1000) {
            try (FileOutputStream out = new FileOutputStream(file)) {
                cover(context, 480, "AI DJ").compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (Throwable error) {
                return "";
            }
        }
        return file.getAbsolutePath();
    }
}
