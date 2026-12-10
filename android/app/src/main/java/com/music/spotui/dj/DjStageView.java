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

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/** Draws the original DJ ring with a soft, state-aware halo. */
final class DjStageView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private RadialGradient halo;
    private float light = 0.48f;
    private float target = light;
    private ValueAnimator transition;

    DjStageView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void set(boolean live, boolean talking) {
        float next = talking ? 1f : live ? 0.76f : 0.48f;
        if (next == target) {
            return;
        }
        target = next;
        if (transition != null) {
            transition.cancel();
        }
        if (!isShown() || !ValueAnimator.areAnimatorsEnabled()) {
            light = target;
            invalidate();
            return;
        }
        transition = ValueAnimator.ofFloat(light, target);
        transition.setDuration(240);
        transition.setInterpolator(new DecelerateInterpolator());
        transition.addUpdateListener(animation -> {
            light = (float) animation.getAnimatedValue();
            invalidate();
        });
        transition.start();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, (int) Math.min(w * 0.58f, 132 * density));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (w > 0 && h > 0) {
            halo = new RadialGradient(w / 2f, h / 2f, h * 0.63f,
                    new int[] {0xfff23851, 0x80df2241, 0x00df2241},
                    new float[] {0f, 0.44f, 1f}, Shader.TileMode.CLAMP);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(cx, cy) * 0.70f;
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(halo);
        paint.setAlpha(Math.round(light * 255));
        canvas.drawCircle(cx, cy, cy * 1.26f, paint);
        paint.setShader(null);
        DjArt.ring(canvas, paint, cx, cy, r * 0.78f, 1.2f, light, DjArt.RED);
    }
}
