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

import android.graphics.Paint;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristic;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import java.util.ArrayList;
import java.util.List;

/**
 * Gives every line its place on the page and every word its place in the line. The painter is
 * handed the same {@link TextPaint}, because a laid out text is drawn with the paint it was made with.
 */
final class LyricsRowLayout {
    private final boolean inline;
    private final LyricsMeasures measures;
    private final LyricsFonts fonts;
    private final SpicyNativeMotion.MotionController motion;
    private final TextPaint textPaint;

    LyricsRowLayout(
            boolean inline,
            LyricsMeasures measures,
            LyricsFonts fonts,
            SpicyNativeMotion.MotionController motion,
            TextPaint textPaint) {
        this.inline = inline;
        this.measures = measures;
        this.fonts = fonts;
        this.motion = motion;
        this.textPaint = textPaint;
    }

    /** The height of the bars that stand for the lines while these are looked up. */
    int loadingHeight() {
        return measures.top() + measures.dp(6) + 4 * measures.dp(30) + 3 * measures.dp(24);
    }

    /** The text that is shown instead of lines. */
    StaticLayout message(String text, int width) {
        float size = measures.dpF(25);
        textPaint.setTypeface(fonts.bold);
        textPaint.setTextSize(size);
        textPaint.setLetterSpacing(-0.016f);
        return StaticLayout.Builder
                .obtain(text, 0, text.length(), textPaint, measures.textWidth(width))
                .setAlignment(sideOf(text, SpicyNativeMotion.isRtl(text) ? 2 : 0))
                .setTextDirection(directionOf(text))
                .setLineSpacing(extraSpacing(size * 1.35f), 1.0f)
                .build();
    }

    /** Lays out the lines for a page of this width and returns the height they take. */
    int rows(List<SpicyNativeMotion.RowState> rows, int width) {
        SpicyNativeMotion.Config cfg = motion.config();
        float leadSize = measures.leadSize(width);
        float gapEm = cfg.spacing == 0 ? 0.30f : cfg.spacing == 2 ? 0.90f : 0.55f;
        float leadMargin = (inline && cfg.spacing == 1) ? measures.dpF(18) : leadSize * gapEm;
        float rowWidth = measures.rowWidth(measures.textWidth(width));
        int padTop = measures.top();

        float cursorY = padTop;
        for (int i = 0; i < rows.size(); i++) {
            SpicyNativeMotion.RowState row = rows.get(i);
            boolean isBg = row.kind == SpicyNativeMotion.RowKind.BACKGROUND;
            if (isBg && i > 0 && rows.get(i - 1).kind == SpicyNativeMotion.RowKind.LEAD) {
                cursorY = Math.max(padTop, cursorY - Math.min(measures.dpF(13), leadMargin * 0.65f));
            }
            row.top = cursorY;
            if (row.kind == SpicyNativeMotion.RowKind.GAP) {
                row.height = row.gapHidden ? 0f : leadSize * 1.3f;
                row.bottomMargin = row.gapHidden ? 0f : leadSize * 0.55f;
            } else {
                layOutText(row, isBg ? leadSize * 0.75f : leadSize, rowWidth, cfg);
                row.bottomMargin = isBg ? measures.dpF(25) : leadMargin;
            }
            cursorY += row.height + row.bottomMargin;
        }
        return Math.round(cursorY);
    }

    /** Lays out the words of a line and, under them, its translation. */
    private void layOutText(SpicyNativeMotion.RowState row, float fontSize, float rowWidth, SpicyNativeMotion.Config cfg) {
        boolean isBg = row.kind == SpicyNativeMotion.RowKind.BACKGROUND;
        int alignCode = measures.alignment(row);
        textPaint.setTypeface(isBg || !cfg.bold ? fonts.regular : fonts.bold);
        textPaint.setTextSize(fontSize);
        textPaint.setLetterSpacing(isBg ? -0.014f : 0f);

        if (row.animatedWords.isEmpty()) {
            String text = row.line.text;
            StaticLayout layout = StaticLayout.Builder
                    .obtain(text, 0, text.length(), textPaint, Math.round(rowWidth))
                    .setAlignment(sideOf(text, alignCode))
                    .setTextDirection(directionOf(text))
                    .setLineSpacing(extraSpacing(fontSize * 1.181818f), 1.0f)
                    .setIncludePad(false)
                    .build();
            row.staticLayout = layout;
            row.height = layout.getHeight();
        } else {
            row.staticLayout = null;
            layOutWords(row, fontSize, rowWidth, alignCode, cfg.horizontal);
        }

        row.textHeight = row.height;
        row.translationLayout = null;
        String translated = row.line.translation;
        if (isBg || translated == null || translated.isEmpty()) return;
        textPaint.setTypeface(fonts.regular);
        textPaint.setTextSize(fontSize * 0.5f);
        textPaint.setLetterSpacing(0f);
        StaticLayout translation = StaticLayout.Builder
                .obtain(translated, 0, translated.length(), textPaint, Math.round(rowWidth))
                .setAlignment(sideOf(translated, alignCode))
                .setTextDirection(directionOf(translated))
                .setIncludePad(false)
                .build();
        row.translationLayout = translation;
        row.height += fontSize * 0.18f + translation.getHeight();
    }

    /** What has to be added to the font's own distance between two rows to get {@code wanted}. */
    private float extraSpacing(float wanted) {
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float natural = fm.descent - fm.ascent;
        return Math.max(0f, wanted - natural);
    }

    /** Places words that light up one after the other. */
    private void layOutWords(
            SpicyNativeMotion.RowState row, float fontSize, float availWidth, int alignCode, boolean horizontal) {
        row.visualSegments.clear();
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float lineHeight = Math.max(fm.descent - fm.ascent, fontSize * 1.181818f);
        float baselineOffset = -fm.ascent + (lineHeight - (fm.descent - fm.ascent)) * 0.5f;
        measureWords(row);
        row.windowWidth = availWidth;
        if (horizontal) {
            SpicyNativeMotion.VisualSegment seg = onOneRow(row);
            seg.baselineOffsetY = baselineOffset;
            seg.xOffset = offsetOf(seg.width, availWidth, alignCode);
            row.visualSegments.add(seg);
            row.panLimit = Math.max(0f, seg.width - availWidth);
            row.height = lineHeight;
            return;
        }

        row.panLimit = 0f;
        wrap(row, availWidth, lineHeight, baselineOffset);
        for (SpicyNativeMotion.VisualSegment seg : row.visualSegments) {
            trimEnd(seg);
            if (row.rightToLeft) mirror(seg);
            seg.xOffset = offsetOf(seg.width, availWidth, alignCode);
        }
        row.height = row.visualSegments.size() * lineHeight;
    }

    /** Measures the words of a line, and the letters of those that light up letter by letter. */
    private void measureWords(SpicyNativeMotion.RowState row) {
        for (SpicyNativeMotion.GlyphState token : row.tokens) {
            token.layoutWidth = textPaint.measureText(token.text);
            if (token.letters.isEmpty()) continue;
            float lx = 0f;
            for (SpicyNativeMotion.GlyphState letter : token.letters) {
                letter.layoutWidth = textPaint.measureText(letter.text);
                letter.layoutX = lx;
                lx += letter.layoutWidth;
            }
            token.layoutWidth = lx;
        }
    }

    /** All words of a line beside each other; the line moves sideways while it is sung. */
    private static SpicyNativeMotion.VisualSegment onOneRow(SpicyNativeMotion.RowState row) {
        SpicyNativeMotion.VisualSegment seg = new SpicyNativeMotion.VisualSegment();
        int count = row.tokens.size();
        float x = 0f;
        for (int i = 0; i < count; i++) {
            SpicyNativeMotion.GlyphState token = row.tokens.get(row.rightToLeft ? count - 1 - i : i);
            placeTokenInSegment(seg, token, x, 0);
            x += token.layoutWidth;
        }
        seg.width = x;
        return seg;
    }

    /** Where a row of this width begins so that it stands at the left, in the middle or at the right. */
    private static float offsetOf(float width, float availWidth, int alignCode) {
        if (alignCode == 1) return Math.max(0f, (availWidth - width) * 0.5f);
        if (alignCode == 2) return Math.max(0f, availWidth - width);
        return 0f;
    }

    /** Breaks a line into rows. A word is divided only when it is wider than a whole row. */
    private static void wrap(SpicyNativeMotion.RowState row, float availWidth, float lineHeight, float baselineOffset) {
        SpicyNativeMotion.VisualSegment seg = rowAt(row, lineHeight, baselineOffset);
        float lineX = 0f;
        for (List<SpicyNativeMotion.GlyphState> group : wordGroups(row.tokens)) {
            float groupWidth = 0f;
            for (SpicyNativeMotion.GlyphState token : group) groupWidth += token.layoutWidth;
            boolean spaceOnly = isSpace(group.get(0));
            if (spaceOnly && lineX == 0f) continue;
            if (!spaceOnly && lineX > 0f && lineX + groupWidth > availWidth + 1f) {
                seg.width = lineX;
                row.visualSegments.add(seg);
                seg = rowAt(row, lineHeight, baselineOffset);
                lineX = 0f;
            }
            boolean divided = !spaceOnly && groupWidth > availWidth + 1f;
            for (SpicyNativeMotion.GlyphState token : group) {
                if (divided && lineX > 0f && lineX + token.layoutWidth > availWidth + 1f) {
                    seg.width = lineX;
                    row.visualSegments.add(seg);
                    seg = rowAt(row, lineHeight, baselineOffset);
                    lineX = 0f;
                }
                placeTokenInSegment(seg, token, lineX, row.visualSegments.size());
                lineX += token.layoutWidth;
            }
        }
        if (!seg.tokens.isEmpty() || row.visualSegments.isEmpty()) {
            seg.width = lineX;
            row.visualSegments.add(seg);
        }
    }

    /** An empty row below those the line has already. */
    private static SpicyNativeMotion.VisualSegment rowAt(
            SpicyNativeMotion.RowState row, float lineHeight, float baselineOffset) {
        SpicyNativeMotion.VisualSegment seg = new SpicyNativeMotion.VisualSegment();
        seg.baselineOffsetY = row.visualSegments.size() * lineHeight + baselineOffset;
        return seg;
    }

    /** The parts of a line between which it may be broken: words with their marks, and the spaces between them. */
    private static List<List<SpicyNativeMotion.GlyphState>> wordGroups(List<SpicyNativeMotion.GlyphState> tokens) {
        List<List<SpicyNativeMotion.GlyphState>> groups = new ArrayList<>();
        List<SpicyNativeMotion.GlyphState> word = null;
        for (SpicyNativeMotion.GlyphState token : tokens) {
            if (isSpace(token)) {
                word = null;
                List<SpicyNativeMotion.GlyphState> space = new ArrayList<>(1);
                space.add(token);
                groups.add(space);
            } else {
                if (word == null) {
                    word = new ArrayList<>();
                    groups.add(word);
                }
                word.add(token);
            }
        }
        return groups;
    }

    private static boolean isSpace(SpicyNativeMotion.GlyphState token) {
        return token.isSeparator && token.isSpace;
    }

    private static void placeTokenInSegment(
            SpicyNativeMotion.VisualSegment seg,
            SpicyNativeMotion.GlyphState token,
            float x,
            int lineIdx) {
        token.layoutX = x;
        token.trackLeft = x;
        token.visualLine = lineIdx;
        if (!token.letters.isEmpty()) {
            float lx = x;
            for (SpicyNativeMotion.GlyphState l : token.letters) {
                l.layoutX = lx;
                l.trackLeft = lx;
                l.visualLine = lineIdx;
                lx += l.layoutWidth;
            }
        }
        seg.tokens.add(token);
    }

    /** Leaves the spaces at the end of [seg] out of its width, so they do not move it away from the edge. */
    private static void trimEnd(SpicyNativeMotion.VisualSegment seg) {
        for (int i = seg.tokens.size() - 1; i >= 0; i--) {
            SpicyNativeMotion.GlyphState token = seg.tokens.get(i);
            if (!token.isSeparator || !token.isSpace) return;
            seg.width -= token.layoutWidth;
        }
    }

    /** Turns the order of the words of [seg] around, so a right-to-left line begins at the right. */
    private static void mirror(SpicyNativeMotion.VisualSegment seg) {
        for (SpicyNativeMotion.GlyphState token : seg.tokens) {
            float moved = seg.width - token.layoutX * 2f - token.layoutWidth;
            token.layoutX += moved;
            token.trackLeft += moved;
            for (SpicyNativeMotion.GlyphState letter : token.letters) {
                letter.layoutX += moved;
                letter.trackLeft += moved;
            }
        }
    }

    /** The alignment that puts [text] at the left (0), in the middle (1) or at the right (2). */
    private static Layout.Alignment sideOf(String text, int side) {
        if (side == 1) return Layout.Alignment.ALIGN_CENTER;
        // A layout counts from the side its text begins at, which is the right one for Arabic and Hebrew.
        return (side == 2) == SpicyNativeMotion.isRtl(text)
                ? Layout.Alignment.ALIGN_NORMAL
                : Layout.Alignment.ALIGN_OPPOSITE;
    }

    private static TextDirectionHeuristic directionOf(String text) {
        return SpicyNativeMotion.isRtl(text) ? TextDirectionHeuristics.RTL : TextDirectionHeuristics.LTR;
    }
}
