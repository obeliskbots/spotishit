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
import com.music.spotui.stream.Lang;

/** Mini-player Connect output glyph view. */
final class ConnectIconView extends View {
    private int active = 0xff1ed760;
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
        setOnClickListener(view -> ConnectSheet.show());
        sync();
    }

    /** Sets the colours used while the music plays here and while it plays on another output. */
    void bind(int idleColor, int activeColor) {
        if (idleColor != this.idle || activeColor != this.active) {
            this.idle = idleColor;
            this.active = activeColor;
            sync();
        }
    }

    /**
     * Reads the current output. The view is redrawn only when its glyph or colour changed: Connect
     * state notifications arrive often during playback, and each redraw of this view redraws the
     * mini-player around it.
     */
    private void sync() {
        ConnectState.Output output = ConnectState.output();
        // An output chosen in Spotishit (a paired TV or a Connect device) is shown before the
        // account's Connect status, which still names this phone while a Spotishit TV plays.
        Integer remoteGlyph = output.kind == ConnectState.REMOTE ? null : ConnectManager.miniPlayerOutput();
        int nextGlyph;
        int nextColor;
        if (remoteGlyph != null) {
            nextGlyph = remoteGlyph;
            nextColor = active;
        } else {
            nextGlyph = ConnectGlyphs.forOutput(output);
            nextColor = output.external() ? active : idle;
        }
        // View ignores a description equal to the current one.
        setContentDescription(output.external() ? Lang.format("Connect, playing on {}", output.name) : Lang.t("Connect to a device"));
        if (nextGlyph == glyph && nextColor == color) return;
        glyph = nextGlyph;
        color = nextColor;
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
