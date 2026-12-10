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
package com.music.spotui.connect;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** Mini-player Connect output glyph view. */
final class ConnectIconView extends View {
    private static final int GREEN = 0xff1ed760;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final Runnable listener = this::sync;
    private int idle = 0xffecf4f7;
    private int glyph;
    private int color;

    ConnectIconView(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        ConnectState.init(context);
        setClickable(true);
        setFocusable(true);
        setOnClickListener(view -> ConnectSheet.show(view.getContext()));
        sync();
    }

    void bind(int idleColor) {
        if (idleColor != this.idle) {
            this.idle = idleColor;
            sync();
        }
    }

    private void sync() {
        ConnectState.Output output = ConnectState.output();
        // An output chosen in Spotishit (a paired TV or a Connect device) is shown before the
        // account's Connect status, which still names this phone while a Spotishit TV plays.
        Integer remoteGlyph = output.kind == ConnectState.REMOTE ? null : ConnectManager.miniPlayerOutput();
        if (remoteGlyph != null) {
            glyph = remoteGlyph;
            color = GREEN;
        } else {
            glyph = ConnectGlyphs.forOutput(output);
            color = output.external() ? GREEN : idle;
        }
        setContentDescription(output.external() ? "Connect, playing on " + output.name : "Connect to a device");
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int size = Math.round(22 * density);
        setMeasuredDimension(resolveSize(size, widthSpec), resolveSize(size, heightSpec));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        ConnectState.listen(listener);
        sync();
    }

    @Override
    protected void onDetachedFromWindow() {
        ConnectState.unlisten(listener);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float size = Math.min(getWidth(), getHeight());
        ConnectGlyphs.draw(canvas, glyph, (getWidth() - size) / 2f, (getHeight() - size) / 2f, size, color, paint);
    }
}
