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

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.HashMap;
import java.util.Map;

/** Colours, type, and button styling for the download panel. */
final class DownloadPanelStyle {
    public static final int AMBER = -28773;
    public static final int BG = -15195611;
    public static final int CARD = -14669009;
    public static final int CARD_HI = -13945286;
    private static final Map<String, Typeface> FONTS = new HashMap<>();
    public static final int LINE = -13352892;
    public static final int MAROON = -8842200;
    public static final int MUTED = -8217947;
    public static final int RED = -44188;
    public static final int RED_DEEP = -2741179;
    public static final int TEXT = -3609350;

    public static Typeface font(Context context, String str, boolean z) {
        Typeface typeface = FONTS.get(str);
        if (typeface != null) {
            return typeface;
        }
        Typeface typefaceCreate = null;
        try {
            int identifier = context.getResources().getIdentifier(str, "font", context.getPackageName());
            if (identifier != 0) {
                typefaceCreate = context.getResources().getFont(identifier);
            }
        } catch (RuntimeException unavailable) {
        }
        if (typefaceCreate == null) {
            typefaceCreate = Typeface.create("sans-serif", z ? 1 : 0);
        }
        FONTS.put(str, typefaceCreate);
        return typefaceCreate;
    }

    public static TextView title(Context context, String str, float f, int i) {
        TextView textView = new TextView(context);
        Lang.setText(textView, str);
        textView.setTextSize(f);
        textView.setTextColor(i);
        textView.setTypeface(font(context, "montserrat_black", true));
        textView.setIncludeFontPadding(false);
        return textView;
    }

    private DownloadPanelStyle() {
    }

    public static int dp(Context context, float f) {
        return Math.round(f * context.getResources().getDisplayMetrics().density);
    }

    public static int alpha(int i, int i2) {
        return (i & 16777215) | (i2 << 24);
    }

    public static TextView text(Context context, String str, float f, int i, boolean z) {
        TextView textView = new TextView(context);
        Lang.setText(textView, str);
        textView.setTextSize(f);
        textView.setTextColor(i);
        textView.setTypeface(font(context, z ? "montserrat_bold" : "montserrat_regular", z));
        textView.setIncludeFontPadding(false);
        return textView;
    }

    public static void glowText(TextView textView, int i, float f) {
        textView.setShadowLayer(f, 0.0f, 0.0f, alpha(i, 200));
    }

    public static GradientDrawable pill(int i, float f, int i2, int i3) {
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setColor(i);
        gradientDrawable.setCornerRadius(f);
        if (i3 > 0) {
            gradientDrawable.setStroke(i3, i2);
        }
        return gradientDrawable;
    }

    public static void glow(Canvas canvas, RectF rectF, float f, int i, float f2, int i2) {
        Paint paint = new Paint(1);
        paint.setStyle(Paint.Style.STROKE);
        float fMax = Math.max(1.0f, f2 / 14.0f);
        paint.setStrokeWidth(1.6f * fMax);
        RectF rectF2 = new RectF();
        for (int i3 = 14; i3 >= 1; i3--) {
            float f3 = 1.0f - ((i3 - 1) / 14.0f);
            paint.setColor(alpha(i, Math.round(i2 * f3 * f3 * f3)));
            float f4 = i3 * fMax * 0.62f;
            rectF2.set(rectF.left - f4, rectF.top - f4, rectF.right + f4, rectF.bottom + f4);
            float f5 = f + f4;
            canvas.drawRoundRect(rectF2, f5, f5, paint);
        }
    }

    public static final class GlowButton extends FrameLayout {
        private final RectF box;
        private final int color;
        private final Paint edge;
        private final Paint fill;
        private final TextView label;
        private final float pad;
        private final boolean solid;

        public GlowButton(Context context, String str, int i, boolean z) {
            super(context);
            this.fill = new Paint(1);
            this.edge = new Paint(1);
            this.box = new RectF();
            this.color = i;
            this.solid = z;
            setWillNotDraw(false);
            setClickable(true);
            setClipChildren(false);
            this.pad = DownloadPanelStyle.dp(context, 9.0f);
            this.label = DownloadPanelStyle.text(context, str, 15.0f, z ? -1 : i, true);
            this.label.setGravity(17);
            addView(this.label, new FrameLayout.LayoutParams(-1, -2, 17));
            int iRound = Math.round(this.pad) + DownloadPanelStyle.dp(context, 14.0f);
            int iRound2 = Math.round(this.pad) + DownloadPanelStyle.dp(context, 13.0f);
            setPadding(iRound, iRound2, iRound, iRound2);
            this.fill.setColor(z ? i : DownloadPanelStyle.alpha(i, 30));
            this.edge.setStyle(Paint.Style.STROKE);
            this.edge.setStrokeWidth(DownloadPanelStyle.dp(context, 1.2f));
            this.edge.setColor(DownloadPanelStyle.alpha(i, z ? 255 : 170));
        }

        public void setTitle(String str) {
            Lang.setText(this.label, str);
        }

        public void setSolid(boolean z) {
            Paint paint = this.fill;
            int iAlpha = this.color;
            if (!z) {
                iAlpha = DownloadPanelStyle.alpha(iAlpha, 30);
            }
            paint.setColor(iAlpha);
            this.label.setTextColor(z ? -1 : this.color);
            this.edge.setColor(DownloadPanelStyle.alpha(this.color, z ? 255 : 170));
            invalidate();
        }

        public int baseColor() {
            return this.color;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            this.box.set(this.pad, this.pad, getWidth() - this.pad, getHeight() - this.pad);
            float fHeight = this.box.height() / 2.0f;
            DownloadPanelStyle.glow(canvas, this.box, fHeight, this.color, this.pad, this.solid ? 130 : 70);
            canvas.drawRoundRect(this.box, fHeight, fHeight, this.fill);
            canvas.drawRoundRect(this.box, fHeight, fHeight, this.edge);
            super.onDraw(canvas);
        }

        @Override
        public boolean onTouchEvent(MotionEvent motionEvent) {
            int actionMasked = motionEvent.getActionMasked();
            if (actionMasked == 0) {
                animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start();
            } else if (actionMasked == 1 || actionMasked == 3) {
                animate().scaleX(1.0f).scaleY(1.0f).setDuration(160L).start();
            }
            return super.onTouchEvent(motionEvent);
        }
    }
}
