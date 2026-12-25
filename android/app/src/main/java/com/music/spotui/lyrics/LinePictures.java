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

package com.music.spotui.lyrics;

import android.graphics.Canvas;
import android.graphics.RenderNode;
import android.view.View;
import android.view.ViewParent;
import androidx.annotation.RequiresApi;
import com.music.spotui.lyrics.SpicyNativeMotion.RowState;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * The lines of the Classic lyrics as pictures that are recorded one by one.
 *
 * While a line is sung only its own words move. With one recording for all lines, every frame
 * records all visible lines again and draws the whole page. Here only a line whose look changed
 * is recorded again, and the frame draws no more than the strip in which it stands.
 *
 * All methods run on the main thread. The pictures are {@link RenderNode}s, which Android has
 * since version 10.
 */
@RequiresApi(29)
final class LinePictures {
    /** The lines, as their view draws them. */
    interface Lines {
        /** Draws one line on a canvas with the origin of the view. */
        void draw(Canvas canvas, RowState row);

        /** A number that differs whenever {@link #draw} would draw the line differently. */
        long look(RowState row);

        /** How far above and below its place a line may draw, with its glow and blur, in pixels. */
        int margin();
    }

    private static final class Picture {
        final RenderNode node = new RenderNode("lyrics line");
        long look;
        boolean shown;
    }

    private final View view;
    private final Lines lines;
    private final Map<RowState, Picture> pictures = new HashMap<>();

    LinePictures(View view, Lines lines) {
        this.view = view;
        this.lines = lines;
    }

    /** Begins a recording of the view; the lines it shows are then passed to {@link #draw}. */
    void begin() {
        for (Picture picture : pictures.values()) picture.shown = false;
    }

    /** Draws a line, and records it first when it changed. */
    void draw(Canvas canvas, RowState row) {
        Picture picture = pictures.get(row);
        if (picture == null) {
            picture = new Picture();
            pictures.put(row, picture);
        }
        picture.shown = true;
        update(row, picture);
        canvas.drawRenderNode(picture.node);
    }

    /** Ends the recording of the view and lets go of the lines that it no longer shows. */
    void end() {
        for (Iterator<Picture> all = pictures.values().iterator(); all.hasNext(); ) {
            Picture picture = all.next();
            if (picture.shown) continue;
            picture.node.discardDisplayList();
            all.remove();
        }
    }

    /** Lets go of every line. */
    void clear() {
        begin();
        end();
    }

    /**
     * Shows the lines as they are now without another recording of the view. Returns false when
     * the view has not recorded any lines yet and has to do that first.
     */
    boolean showChanges() {
        ViewParent parent = view.getParent();
        if (pictures.isEmpty() || parent == null) return false;
        boolean changed = false;
        for (Map.Entry<RowState, Picture> entry : pictures.entrySet()) {
            changed |= update(entry.getKey(), entry.getValue());
        }
        // Asks for a frame. The recordings of the views stay valid, so only the lines count as changed.
        if (changed) parent.onDescendantInvalidated(view, view);
        return true;
    }

    /** Records the line again if it looks different now. Returns whether it did. */
    private boolean update(RowState row, Picture picture) {
        long look = lines.look(row);
        RenderNode node = picture.node;
        if (look == picture.look && node.hasDisplayList()) return false;
        int margin = lines.margin();
        int top = (int) Math.floor(row.top) - margin;
        int bottom = (int) Math.ceil(row.top + row.height) + margin;
        node.setPosition(0, top, view.getWidth(), bottom);
        Canvas canvas = node.beginRecording();
        try {
            canvas.translate(0f, -top);
            lines.draw(canvas, row);
        } finally {
            node.endRecording();
        }
        picture.look = look;
        return true;
    }

    /** Adds {@code value} to the number that describes a look. */
    static long mix(long look, float value) {
        return mix(look, Float.floatToRawIntBits(value));
    }

    /** Adds {@code value} to the number that describes a look. */
    static long mix(long look, int value) {
        long mixed = (look ^ value) * 0x9E3779B97F4A7C15L;
        return mixed ^ (mixed >>> 32);
    }
}
