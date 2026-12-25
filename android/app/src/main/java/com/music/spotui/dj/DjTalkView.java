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
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import com.music.spotui.stream.Lang;

final class DjTalkView extends View implements DjEngine.Listener {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path clip = new Path();
    private final float density;
    private boolean showing;
    private long shownAt;
    /** The two words drawn on the DJ, in the language of the app. */
    private final String name, skip;
    private String caption = "";
    private StaticLayout captionLayout;
    private int captionWidth;

    DjTalkView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        name = Lang.t("AI DJ");
        skip = Lang.t("TAP TO SKIP");
        Lang.describe(this, "Spotishit DJ is talking. Tap to skip.");
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        DjEngine engine = DjEngine.peek();
        if (engine != null) {
            engine.listen(this, true);
        }
        sync();
    }

    @Override
    protected void onDetachedFromWindow() {
        DjEngine engine = DjEngine.peek();
        if (engine != null) {
            engine.listen(this, false);
        }
        super.onDetachedFromWindow();
    }

    @Override
    public void changed() {
        sync();
    }

    private void sync() {
        DjEngine engine = DjEngine.peek();
        boolean now = engine != null && engine.talking;
        String line = engine == null ? "" : engine.caption;
        if (now != showing) {
            showing = now;
            shownAt = SystemClock.uptimeMillis();
            requestLayout();
        }
        if (!line.equals(caption)) {
            caption = line;
            captionLayout = null;
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (!showing) {
            setMeasuredDimension(0, 0);
            return;
        }
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = MeasureSpec.getSize(heightMeasureSpec);
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            h = w;
        }
        int side = (int) Math.min(Math.min(w, h), 385 * density) - (int) (40 * density);
        side = Math.max(side, (int) (160 * density));
        setMeasuredDimension(side, side);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!showing) {
            return false;
        }
        if (event.getAction() == MotionEvent.ACTION_UP) {
            DjEngine engine = DjEngine.peek();
            if (engine != null) {
                engine.skipTalk();
            }
            performClick();
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!showing) {
            return;
        }
        float w = getWidth();
        float h = getHeight();
        float radius = 10 * density;
        clip.reset();
        rect.set(0, 0, w, h);
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(clip);
        float t = (SystemClock.uptimeMillis() - shownAt) / 1000f;
        float voice = 0.55f + 0.25f * (float) Math.sin(t * 7.3f) * (float) Math.sin(t * 2.1f + 1) + 0.2f * (float) Math.sin(t * 13.7f);
        DjArt.backdrop(canvas, paint, w, h, 0.7f + 0.3f * voice, DjArt.RED);
        DjArt.ring(canvas, paint, w / 2f, h * 0.42f, w * 0.27f * (0.97f + 0.05f * voice), t * 1.4f, voice, DjArt.RED);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        float pad = w * 0.07f;
        text.setColor(DjArt.RED);
        text.setTypeface(DjArt.title(getContext()));
        text.setTextSize(w * 0.11f);
        canvas.drawText(name, pad, h - pad - (captionHeight(w - pad * 2)), text);
        if (captionLayout != null) {
            canvas.save();
            canvas.translate(pad, h - pad - captionLayout.getHeight() + w * 0.02f);
            captionLayout.draw(canvas);
            canvas.restore();
        }
        text.setTypeface(DjArt.body(getContext()));
        text.setTextSize(11 * density);
        text.setColor(0x99ffffff);
        canvas.drawText(skip, w - pad - text.measureText(skip), pad + 11 * density, text);
        canvas.restore();
        // The picture rests while the line waits for the paused music; the engine draws it again.
        if (!DjVoice.waits()) {
            postInvalidateDelayed(33);
        }
    }

    private float captionHeight(float width) {
        if (caption.length() == 0) {
            captionLayout = null;
            return 0;
        }
        if (captionLayout == null || captionWidth != (int) width) {
            TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0xffffe3e5);
            p.setTypeface(DjArt.body(getContext()));
            p.setTextSize(Math.max(12 * density, width * 0.045f));
            captionWidth = (int) width;
            captionLayout = StaticLayout.Builder.obtain(caption, 0, caption.length(), p, captionWidth)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(4)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END).setLineSpacing(0, 1.05f).build();
        }
        return captionLayout.getHeight() + 8 * density;
    }
}
