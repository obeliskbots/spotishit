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
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.core.view.accessibility.AccessibilityViewCommand;
import com.music.spotui.stream.Lang;
import com.music.spotui.ui.components.Haptics;

final class DjPillView extends View implements DjEngine.Listener {
    static final int NONE = -1;
    static final int DOWN = 0;
    static final int RING = 1;
    static final int UP = 2;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private boolean showing;
    private int pressed = NONE;
    private int flash = NONE;
    private long flashAt;

    DjPillView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        Lang.describe(this, "DJ controls: thumbs down, switch it up, thumbs up");
        setHapticFeedbackEnabled(true);
        // The three buttons are drawn into one view, so a screen reader is offered them as its actions.
        ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_CLICK, Lang.t("Switch it up"), actionOf(RING));
        ViewCompat.addAccessibilityAction(this, Lang.t("More like this"), actionOf(UP));
        ViewCompat.addAccessibilityAction(this, Lang.t("Less like this"), actionOf(DOWN));
    }

    private AccessibilityViewCommand actionOf(int which) {
        return (view, arguments) -> {
            act(which);
            return true;
        };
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
        boolean now = engine != null && engine.active && !engine.talking;
        if (now != showing) {
            showing = now;
            requestLayout();
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (!showing) {
            setMeasuredDimension(0, 0);
            return;
        }
        setMeasuredDimension((int) (196 * density), (int) (66 * density));
    }

    private int zone(float x) {
        float w = getWidth();
        if (x < w * 0.33f) {
            return DOWN;
        }
        if (x > w * 0.67f) {
            return UP;
        }
        return RING;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!showing) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = zone(event.getX());
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                int which = zone(event.getX());
                if (which == pressed) {
                    act(which);
                }
                pressed = NONE;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = NONE;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private void act(int which) {
        DjEngine engine = DjEngine.get(getContext());
        Haptics.play(this, which == RING
                ? HapticFeedbackConstants.LONG_PRESS
                : android.os.Build.VERSION.SDK_INT >= 30
                        ? HapticFeedbackConstants.CONFIRM
                        : HapticFeedbackConstants.VIRTUAL_KEY);
        flash = which;
        flashAt = SystemClock.uptimeMillis();
        if (which == DOWN) {
            engine.thumb(false);
        } else if (which == UP) {
            engine.thumb(true);
        } else {
            engine.switchItUp();
        }
        performClick();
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
        float h = getHeight() - 10 * density;
        rect.set(0, 0, w, h);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xd9182225);
        canvas.drawRoundRect(rect, h / 2, h / 2, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density);
        paint.setColor(0x55ff3b4a);
        canvas.drawRoundRect(rect, h / 2, h / 2, paint);
        long now = SystemClock.uptimeMillis();
        boolean flashing = now - flashAt < 450;
        DjEngine engine = DjEngine.peek();
        int mark = engine == null ? 0 : engine.currentThumb();
        drawThumb(canvas, w * 0.165f, h / 2, h * 0.36f, false, pressed == DOWN || (flashing && flash == DOWN) || mark < 0);
        drawThumb(canvas, w * 0.835f, h / 2, h * 0.36f, true, pressed == UP || (flashing && flash == UP) || mark > 0);
        float pulse = flashing && flash == RING ? 1.15f : pressed == RING ? 0.92f : 1f;
        DjArt.ring(canvas, paint, w / 2, h / 2, h * 0.3f * pulse, now / 1000f, 0.5f, DjArt.RED);
        if (flashing) {
            postInvalidateDelayed(16);
        }
    }

    private void drawThumb(Canvas canvas, float cx, float cy, float size, boolean up, boolean on) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(on ? (up ? com.music.spotui.stream.ThemeStore.map(DjArt.ACCENT) : DjArt.RED) : 0xffd7e6ec);
        canvas.save();
        canvas.translate(cx, cy);
        if (!up) {
            canvas.rotate(180);
        }
        float s = size / 12f;
        Path p = new Path();
        p.addRoundRect(new RectF(-11 * s, -1 * s, -7 * s, 10 * s), 1.2f * s, 1.2f * s, Path.Direction.CW);
        canvas.drawPath(p, paint);
        Path hand = new Path();
        hand.moveTo(-5.5f * s, 10 * s);
        hand.lineTo(-5.5f * s, -1 * s);
        hand.lineTo(-1.5f * s, -6 * s);
        hand.quadTo(-0.5f * s, -11 * s, 1.5f * s, -10.5f * s);
        hand.quadTo(3.5f * s, -9.5f * s, 2.5f * s, -5 * s);
        hand.lineTo(1.5f * s, -1.5f * s);
        hand.lineTo(8.5f * s, -1.5f * s);
        hand.quadTo(11 * s, -1.2f * s, 10.6f * s, 1.5f * s);
        hand.lineTo(9.2f * s, 8 * s);
        hand.quadTo(8.6f * s, 10 * s, 6.5f * s, 10 * s);
        hand.close();
        if (on) {
            canvas.drawPath(hand, paint);
        } else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.6f * s);
            paint.setStrokeJoin(Paint.Join.ROUND);
            canvas.drawPath(hand, paint);
        }
        canvas.restore();
    }
}
