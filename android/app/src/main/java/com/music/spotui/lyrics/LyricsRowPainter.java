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

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.StaticLayout;
import android.text.TextPaint;
import androidx.annotation.RequiresApi;
import com.music.spotui.cache.BackgroundBudget;
import java.util.Arrays;

/** Draws the lines of the lyrics, laid out by {@link LyricsRowLayout}, as far as the song has lit them. */
final class LyricsRowPainter {
    /** How many strengths of blur a phone with little memory draws: up to 4 pixels, because a stronger blur takes more work. */
    private static final int LOW_END_BLURS = 5;

    /** The paint of every text on the page; the layouts are made with it, too. */
    final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shimmerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF shimmerRect = new RectF();
    private final Matrix shaderMatrix = new Matrix();
    private final LinearGradient lineSweepShader = new LinearGradient(
            0f, 0f, 0.16f, 0f, 0xFFFFFFFF, 0x80FFFFFF, Shader.TileMode.CLAMP);
    private final LinearGradient leadWordShader = new LinearGradient(
            0f, 0f, 0.20f, 0f, 0xD9FFFFFF, 0x80FFFFFF, Shader.TileMode.CLAMP);
    private final LinearGradient bgWordShader = new LinearGradient(
            0f, 0f, 0.20f, 0f, 0x99FFFFFF, 0x4DFFFFFF, Shader.TileMode.CLAMP);
    /** The filters for lines blurred by 1, 2, 3 ... pixels, made when they are first drawn. */
    private final BlurMaskFilter[] blurFilters;
    private final LyricsMeasures measures;
    private final LyricsFonts fonts;
    private final SpicyNativeMotion.MotionController motion;

    /**
     * True on the wide page of a TV. Its lines have the look of the web page in {@code assets/spicy}:
     * a line that is timed as a whole is half as bright until it is sung, the sung line grows by its
     * own motion only, and the lines far from it are blurred in full on every device.
     */
    private final boolean stage;

    LyricsRowPainter(Context context, LyricsMeasures measures, LyricsFonts fonts, SpicyNativeMotion.MotionController motion, boolean stage) {
        this.measures = measures;
        this.fonts = fonts;
        this.motion = motion;
        this.stage = stage;
        blurFilters = new BlurMaskFilter[!stage && BackgroundBudget.lowEndDevice(context)
                ? LOW_END_BLURS
                : Math.round(measures.dpF(SpicyNativeMotion.MAX_BLUR)) + 1];
    }

    /** Lets go of what the renderer keeps for the shaders and filters. */
    void release() {
        shimmerPaint.setShader(null);
        textPaint.setShader(null);
        textPaint.setMaskFilter(null);
        Arrays.fill(blurFilters, null);
    }

    /** Draws the text that is shown instead of lines. */
    void drawMessage(Canvas canvas, StaticLayout message) {
        canvas.save();
        canvas.translate(measures.side(), measures.top());
        textPaint.setTypeface(fonts.bold);
        textPaint.setTextSize(measures.dpF(25));
        textPaint.setLetterSpacing(-0.016f);
        textPaint.setColor(0xCCFFFFFF);
        textPaint.setShader(null);
        textPaint.setMaskFilter(null);
        textPaint.clearShadowLayer();
        message.draw(canvas);
        canvas.restore();
    }

    /** Draws the bars that stand for the lines; {@code phase} from 0 to 1 is how far the light on them has moved. */
    void drawLoading(Canvas canvas, int width, float phase) {
        float padH = measures.side();
        float padTop = measures.top();
        float availWidth = measures.textWidth(width);
        float[] ratios = {1f, 0.72f, 0.92f, 0.55f};
        float barH = measures.dpF(30);
        float gap = measures.dpF(24);
        float radius = measures.dpF(8);
        float sweepX = (1f - 2f * phase) * availWidth;
        shimmerPaint.setShader(new LinearGradient(
                sweepX, 0f, sweepX + availWidth, 0f,
                new int[] {0x10FFFFFF, 0x25FFFFFF, 0x10FFFFFF},
                new float[] {0.2f, 0.5f, 0.8f},
                Shader.TileMode.CLAMP));
        for (int i = 0; i < ratios.length; i++) {
            float y = padTop + measures.dpF(6) + i * (barH + gap);
            shimmerRect.set(padH, y, padH + availWidth * ratios[i], y + barH);
            canvas.drawRoundRect(shimmerRect, radius, radius, shimmerPaint);
        }
    }

    /**
     * Draws one line on a page of this width. Everything it reads that changes without a new layout
     * is part of {@link #lookOf}.
     */
    void draw(Canvas canvas, SpicyNativeMotion.RowState row, int width) {
        SpicyNativeMotion.Config cfg = motion.config();
        int textWidth = measures.textWidth(width);
        float leadSize = measures.leadSize(width);
        float duetInset = measures.duetInset(textWidth);
        float rowWidth = measures.rowWidth(textWidth);
        int alignCode = measures.alignment(row);
        // The two voices of a duet leave some room on the side they do not stand at.
        float leftEdge = measures.side() + (alignCode == 2 ? duetInset : alignCode == 1 ? duetInset * 0.5f : 0f);

        if (row.kind == SpicyNativeMotion.RowKind.GAP) {
            drawDotsRow(canvas, row, leftEdge, rowWidth, alignCode, leadSize);
            return;
        }

        boolean isBg = row.kind == SpicyNativeMotion.RowKind.BACKGROUND;
        float fontSize = isBg ? leadSize * 0.75f : leadSize;
        textPaint.setTypeface(isBg || !cfg.bold ? fonts.regular : fonts.bold);
        textPaint.setTextSize(fontSize);
        textPaint.setLetterSpacing(isBg ? -0.014f : 0f);
        BlurMaskFilter blurFilter = blurFilter(row.blurPx);

        float scale = row.active && !stage ? row.actualScale * 1.025f : row.actualScale;
        float pivotX = alignCode == 1 ? leftEdge + rowWidth * 0.5f
                : alignCode == 2 ? leftEdge + rowWidth : leftEdge;
        float pivotY = row.top + row.height * 0.5f;

        canvas.save();
        canvas.translate(0f, row.actualY * fontSize);
        if (Math.abs(scale - 1f) > 0.0005f) {
            canvas.scale(scale, scale, pivotX, pivotY);
        }
        if (row.staticLayout instanceof StaticLayout) {
            drawLineOrStaticRow(canvas, row, (StaticLayout) row.staticLayout, leftEdge, blurFilter);
        } else {
            drawSyllableRow(canvas, row, leftEdge, rowWidth, fontSize, isBg, blurFilter, cfg.horizontal);
        }
        if (row.translationLayout instanceof StaticLayout) {
            drawTranslation(canvas, row, (StaticLayout) row.translationLayout, leftEdge, fontSize, blurFilter);
        }
        canvas.restore();
    }

    private void drawTranslation(
            Canvas canvas,
            SpicyNativeMotion.RowState row,
            StaticLayout translation,
            float leftEdge,
            float fontSize,
            BlurMaskFilter blurFilter) {
        textPaint.setTypeface(fonts.regular);
        textPaint.setTextSize(fontSize * 0.5f);
        textPaint.setLetterSpacing(0f);
        textPaint.setShader(null);
        textPaint.setMaskFilter(blurFilter);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setAlpha(Math.round(255 * Math.min(1f, row.opacity) * 0.66f));
        canvas.save();
        canvas.translate(leftEdge, row.top + row.textHeight + fontSize * 0.18f);
        translation.draw(canvas);
        canvas.restore();
        textPaint.setMaskFilter(null);
        textPaint.setAlpha(255);
    }

    /** What {@link #draw} shows of a line, as one number (see {@link LinePictures.Lines#look}). */
    @RequiresApi(29)
    long lookOf(SpicyNativeMotion.RowState row, int width, int layouts) {
        SpicyNativeMotion.Config cfg = motion.config();
        long look = LinePictures.mix(layouts, cfg.sizePercent);
        look = LinePictures.mix(look, width);
        look = LinePictures.mix(look, cfg.align);
        look = LinePictures.mix(look, (cfg.bold ? 1 : 0) | (cfg.horizontal ? 2 : 0)
                | (motion.hasDuet() ? 4 : 0) | (row.active ? 8 : 0));
        look = LinePictures.mix(look, motion.mode().hashCode());
        look = LinePictures.mix(look, row.blurPx);
        look = LinePictures.mix(look, row.opacity);
        look = LinePictures.mix(look, row.actualScale);
        look = LinePictures.mix(look, row.actualY);
        look = LinePictures.mix(look, row.actualFill);
        look = LinePictures.mix(look, row.actualGlow);
        look = LinePictures.mix(look, row.panPosition);
        // The words of a line, with what stands between them, or the three dots of a pause.
        for (int i = 0; i < row.tokens.size(); i++) {
            SpicyNativeMotion.GlyphState glyph = row.tokens.get(i);
            look = lookOf(look, glyph);
            for (int j = 0; j < glyph.letters.size(); j++) look = lookOf(look, glyph.letters.get(j));
        }
        return look;
    }

    @RequiresApi(29)
    private long lookOf(long before, SpicyNativeMotion.GlyphState glyph) {
        long look = LinePictures.mix(before, glyph.actualScale);
        look = LinePictures.mix(look, glyph.actualY);
        look = LinePictures.mix(look, glyph.actualFill);
        look = LinePictures.mix(look, glyph.actualGlow);
        return LinePictures.mix(look, glyph.dotOpacity);
    }

    /** The filter that blurs text as {@code filter: blur()} of a web page does, or null for sharp text. */
    private BlurMaskFilter blurFilter(float blurPx) {
        int blur = Math.min(blurFilters.length - 1, Math.round(blurPx));
        if (blur <= 0) return null;
        if (blurFilters[blur] == null) {
            // A page names the deviation of the blur; a mask filter takes a radius, of which it uses 0.577 and a half.
            blurFilters[blur] = new BlurMaskFilter((blur - 0.5f) / 0.57735f, BlurMaskFilter.Blur.NORMAL);
        }
        return blurFilters[blur];
    }

    private void drawDotsRow(
            Canvas canvas,
            SpicyNativeMotion.RowState row,
            float leftEdge,
            float rowWidth,
            int alignCode,
            float fontSize) {
        float dotRadius = fontSize * 0.13f;
        float dotWidth = fontSize * 0.38f;
        float spacing = fontSize * 0.2f;
        float groupWidth = dotWidth * 3f + spacing * 2f;
        float startX = dotWidth * 0.5f + (alignCode == 1
                ? leftEdge + (rowWidth - groupWidth) * 0.5f
                : alignCode == 2
                        ? leftEdge + rowWidth - groupWidth
                        : leftEdge);
        float centerY = row.top + row.height * 0.5f;
        for (int i = 0; i < row.animatedWords.size(); i++) {
            SpicyNativeMotion.GlyphState dot = row.animatedWords.get(i);
            float cx = startX + i * (dotWidth + spacing);
            float cy = centerY + dot.actualY * fontSize;
            int alpha = Math.max(0, Math.min(255, Math.round(dot.dotOpacity * row.opacity * 255f)));
            dotPaint.setColor((alpha << 24) | 0xFFFFFF);
            if (dot.actualGlow > 0.05f) {
                int glowAlpha = Math.max(0, Math.min(230, Math.round(dot.actualGlow * 0.9f * 255f)));
                dotPaint.setShadowLayer(measures.dpF(4) + dot.actualGlow * measures.dpF(6), 0f, 0f, (glowAlpha << 24) | 0xFFFFFF);
            } else {
                dotPaint.clearShadowLayer();
            }
            canvas.drawCircle(cx, cy, dotRadius * dot.actualScale, dotPaint);
        }
        dotPaint.clearShadowLayer();
    }

    private void drawLineOrStaticRow(
            Canvas canvas,
            SpicyNativeMotion.RowState row,
            StaticLayout sl,
            float leftEdge,
            BlurMaskFilter blurFilter) {
        int alpha = Math.max(0, Math.min(255, Math.round(row.opacity * 255f)));
        textPaint.setMaskFilter(blurFilter);
        if ((row.active || stage) && !"Static".equals(motion.mode()) && !"Instrumental".equals(motion.mode())) {
            float fill = row.actualFill;
            float width = Math.max(1f, sl.getWidth());
            float bandStart = (fill - 0.08f) * width;
            shaderMatrix.reset();
            // The light moves the way the line is read.
            shaderMatrix.setScale(row.rightToLeft ? -width : width, 1f);
            shaderMatrix.postTranslate(row.rightToLeft ? width - bandStart : bandStart, 0f);
            lineSweepShader.setLocalMatrix(shaderMatrix);
            textPaint.setShader(lineSweepShader);
            textPaint.setColor(row.active ? 0xFFFFFFFF : (alpha << 24) | 0xFFFFFF);
            if (row.actualGlow > 0.02f) {
                int gAlpha = Math.max(0, Math.min(200, Math.round(row.actualGlow * 0.5f * 255f)));
                textPaint.setShadowLayer(measures.dpF(4) + row.actualGlow * measures.dpF(8), 0f, 0f, (gAlpha << 24) | 0xFFFFFF);
            } else {
                textPaint.clearShadowLayer();
            }
        } else {
            textPaint.setShader(null);
            textPaint.clearShadowLayer();
            textPaint.setColor((alpha << 24) | 0xFFFFFF);
        }
        canvas.save();
        canvas.translate(leftEdge, row.top);
        sl.draw(canvas);
        canvas.restore();
        textPaint.setShader(null);
        textPaint.setMaskFilter(null);
        textPaint.clearShadowLayer();
    }

    private void drawSyllableRow(
            Canvas canvas,
            SpicyNativeMotion.RowState row,
            float leftEdge,
            float rowWidth,
            float fontSize,
            boolean isBg,
            BlurMaskFilter blurFilter,
            boolean horizontal) {
        textPaint.setMaskFilter(blurFilter);
        if (horizontal) {
            canvas.save();
            canvas.clipRect(leftEdge, row.top - fontSize * 0.3f, leftEdge + rowWidth, row.top + row.height + fontSize * 0.3f);
            canvas.translate(-row.panPosition, 0f);
        }
        float activeAlpha = isBg ? 0.60f : 0.85f;
        float endAlpha = isBg ? 0.30f : 0.50f;
        LinearGradient wordShader = isBg ? bgWordShader : leadWordShader;

        for (SpicyNativeMotion.VisualSegment seg : row.visualSegments) {
            float segBaseX = leftEdge + seg.xOffset;
            float segBaseY = row.top + seg.baselineOffsetY;
            for (SpicyNativeMotion.GlyphState token : seg.tokens) {
                if (token.isSeparator) {
                    float light = token.actualFill >= 0.999f ? activeAlpha : endAlpha;
                    int sepAlpha = Math.max(0, Math.min(255, Math.round(light * row.opacity * 255f)));
                    textPaint.setShader(null);
                    textPaint.clearShadowLayer();
                    textPaint.setColor((sepAlpha << 24) | 0xFFFFFF);
                    canvas.drawText(token.text, segBaseX + token.layoutX, segBaseY, textPaint);
                    continue;
                }
                if (!token.letters.isEmpty()) {
                    for (SpicyNativeMotion.GlyphState letter : token.letters) {
                        drawGlyph(canvas, row, letter, segBaseX, segBaseY, fontSize, activeAlpha, endAlpha, wordShader);
                    }
                } else {
                    drawGlyph(canvas, row, token, segBaseX, segBaseY, fontSize, activeAlpha, endAlpha, wordShader);
                }
            }
        }
        textPaint.setShader(null);
        textPaint.setMaskFilter(null);
        textPaint.clearShadowLayer();
        if (horizontal) {
            canvas.restore();
        }
    }

    private void drawGlyph(
            Canvas canvas,
            SpicyNativeMotion.RowState row,
            SpicyNativeMotion.GlyphState glyph,
            float segBaseX,
            float segBaseY,
            float fontSize,
            float activeAlpha,
            float endAlpha,
            LinearGradient wordShader) {
        float x = segBaseX + glyph.layoutX;
        float y = segBaseY + glyph.actualY * fontSize;
        float s = glyph.actualScale;
        boolean useTransform = Math.abs(s - 1f) > 0.0005f;
        if (useTransform) {
            canvas.save();
            canvas.scale(s, s, x + glyph.layoutWidth * 0.5f, segBaseY);
        }

        if (glyph.actualFill <= 0.001f || glyph.actualFill >= 0.999f) {
            float a = glyph.actualFill >= 0.999f ? activeAlpha : endAlpha;
            int finalAlpha = Math.max(0, Math.min(255, Math.round(a * row.opacity * 255f)));
            textPaint.setShader(null);
            textPaint.setColor((finalAlpha << 24) | 0xFFFFFF);
        } else {
            float w = Math.max(1f, glyph.layoutWidth);
            shaderMatrix.reset();
            if (row.rightToLeft) {
                shaderMatrix.setScale(-w, 1f);
                shaderMatrix.postTranslate(x + w - (glyph.actualFill * 1.2f - 0.2f) * w, 0f);
            } else {
                shaderMatrix.setScale(w, 1f);
                shaderMatrix.postTranslate(x + (glyph.actualFill * 1.2f - 0.2f) * w, 0f);
            }
            wordShader.setLocalMatrix(shaderMatrix);
            textPaint.setShader(wordShader);
            int rowA = Math.max(0, Math.min(255, Math.round(row.opacity * 255f)));
            textPaint.setColor((rowA << 24) | 0xFFFFFF);
        }

        if (glyph.actualGlow > 0.02f) {
            int glowAlpha = Math.max(0, Math.min(220, Math.round(glyph.actualGlow * 0.75f * row.opacity * 255f)));
            textPaint.setShadowLayer(measures.dpF(3) + glyph.actualGlow * measures.dpF(6), 0f, 0f, (glowAlpha << 24) | 0xFFFFFF);
        } else {
            textPaint.clearShadowLayer();
        }

        canvas.drawText(glyph.text, x, y, textPaint);
        if (useTransform) {
            canvas.restore();
        }
    }
}
