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
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.widget.TextViewCompat;
import com.music.spotui.stream.Lang;

/** The head of the lyrics page: the cover, the title and the artist of the song. */
final class LyricsHeader extends LinearLayout {
    private final boolean inline;
    private final LyricsMeasures measures;
    private final TextView titleView;
    private final TextView artistView;
    final ImageView artView;

    LyricsHeader(Context context, boolean inline, LyricsMeasures measures, LyricsFonts fonts) {
        super(context);
        this.inline = inline;
        this.measures = measures;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x32101018, 0x00101018}));
        if (inline) {
            setPadding(measures.dp(22), measures.dp(22), measures.dp(22), measures.dp(18));
        } else {
            setPadding(measures.dp(25), measures.dp(48), measures.dp(25), measures.dp(24));
        }

        artView = makeArt(context);
        int artSize = measures.dp(inline ? 62 : 96);
        LayoutParams artLp = new LayoutParams(artSize, artSize);
        artLp.setMarginEnd(measures.dp(inline ? 15 : 20));
        addView(artView, artLp);

        LinearLayout identity = new LinearLayout(context);
        identity.setOrientation(VERTICAL);
        titleView = new TextView(context);
        titleView.setTypeface(fonts.bold);
        titleView.setTextColor(0xFFFFFFFF);
        setTextSize(titleView, inline ? 17f : 22f, 1.18f);
        titleView.setMaxLines(inline ? 2 : 3);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setLetterSpacing(-0.015f);
        titleView.setIncludeFontPadding(false);
        identity.addView(titleView, new LayoutParams(-1, -2));

        artistView = new TextView(context);
        artistView.setTypeface(fonts.regular);
        artistView.setTextColor(0xA6FFFFFF);
        setTextSize(artistView, inline ? 12f : 14f, 1.4f);
        artistView.setMaxLines(2);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        artistView.setIncludeFontPadding(false);
        LayoutParams artistLp = new LayoutParams(-1, -2);
        artistLp.topMargin = measures.dp(inline ? 6 : 8);
        identity.addView(artistView, artistLp);
        addView(identity, new LayoutParams(0, -2, 1f));
    }

    @Override
    public void onRtlPropertiesChanged(int layoutDirection) {
        super.onRtlPropertiesChanged(layoutDirection);
        // Android 14 and older cut the end off a title with "…" from right to left when its letters are spaced.
        titleView.setLetterSpacing(layoutDirection == LAYOUT_DIRECTION_RTL ? 0f : -0.015f);
    }

    private ImageView makeArt(Context context) {
        ImageView art = new ImageView(context);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setContentDescription(Lang.t("Track artwork"));
        art.setImageDrawable(new LyricsCoverPlaceholder());
        final int radius = measures.dp(inline ? 13 : 19);
        art.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        art.setClipToOutline(true);
        art.setElevation(measures.dpF(10));
        return art;
    }

    void setSong(String title, String artist) {
        titleView.setText(title == null ? "" : Lang.view(Lang.name(title)));
        artistView.setText(artist == null ? "" : Lang.view(Lang.name(artist)));
    }

    /** The title as it is shown. */
    String title() {
        return titleView.getText().toString();
    }

    /** The artist as shown. */
    String artist() {
        return artistView.getText().toString();
    }

    /** Fits the cover and the title of the full screen to the width of the page. */
    void fitTo(int pageWidth) {
        int artSize = Math.round(LyricsMeasures.clamp(measures.dpF(84), pageWidth * 0.25f, measures.dpF(112)));
        ViewGroup.LayoutParams alp = artView.getLayoutParams();
        if (alp != null && alp.width != artSize) {
            alp.width = artSize;
            alp.height = artSize;
            artView.setLayoutParams(alp);
        }
        float density = getResources().getDisplayMetrics().density;
        setTextSize(titleView, LyricsMeasures.clamp(18f, (pageWidth / density) * 0.055f, 25f), 1.18f);
    }

    /** Sets the text size in dp, and the distance from line to line as a multiple of it. */
    private static void setTextSize(TextView view, float sizeDp, float lineHeight) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        TextViewCompat.setLineHeight(view, Math.round(view.getTextSize() * lineHeight));
    }
}
