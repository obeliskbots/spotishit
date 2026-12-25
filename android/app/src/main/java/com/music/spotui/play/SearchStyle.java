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

package com.music.spotui.play;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.ui.theme.AppFonts;
import com.music.spotui.ui.theme.ColorKt;

/**
 * The colours, fonts and sizes of an opened search, and the small parts that its rows and field are
 * made of. It is made anew for every opening, so it follows the chosen theme and font.
 */
final class SearchStyle {
    static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    /** The light that shows a press on a dark part. */
    private static final int PRESSED = 0x24FFFFFF;

    final int background;
    final int header;
    final int field;
    final int text;
    final int subtext;
    final int accent;
    final int brand;
    final Typeface regular;
    final Typeface bold;
    final Typeface title;
    private final Context context;
    private final float density;

    SearchStyle(Activity activity) {
        context = activity;
        density = activity.getResources().getDisplayMetrics().density;
        background = argb(ColorKt.getAppBackground());
        header = argb(ColorKt.getZiroSurface());
        field = argb(ColorKt.getZiroSurfaceSoft());
        text = argb(ColorKt.getZiroTextPrimary());
        subtext = argb(ColorKt.getZiroTextSecondary());
        accent = argb(ColorKt.getZiroAccent());
        brand = argb(ColorKt.getZiroRed());
        regular = AppFonts.face(activity, 400);
        bold = AppFonts.face(activity, 700);
        title = AppFonts.face(activity, 800, true);
    }

    /** The colour of a theme role, whose packed form holds the ARGB value in its upper half. */
    private static int argb(long role) {
        return (int) (role >>> 32);
    }

    int dp(float value) {
        return Math.round(value * density);
    }

    static GradientDrawable round(int color, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    /** Shows a press inside the bounds of the view. */
    static Drawable rowRipple() {
        return new RippleDrawable(
                ColorStateList.valueOf(PRESSED), null, new ColorDrawable(Color.WHITE));
    }

    /** Shows a press as a circle around the middle of the view. */
    static Drawable iconRipple() {
        return new RippleDrawable(ColorStateList.valueOf(PRESSED), null, null);
    }

    /** [shape] that shows a press inside [mask], or inside itself when that is null. */
    static Drawable pressable(Drawable shape, Drawable mask) {
        return new RippleDrawable(ColorStateList.valueOf(PRESSED), shape, mask);
    }

    /** A text of one line; [size] is in sp. */
    TextView label(float size, int color, Typeface font) {
        TextView label = new TextView(context);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        label.setTextColor(color);
        label.setTypeface(font);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    /** One of {@link SearchIcons}, [size] dp large; [second] is the colour of its inner part. */
    ImageView image(int icon, int color, float size, int second) {
        ImageView view = new ImageView(context);
        view.setImageDrawable(new SearchIcons(icon, color, dp(size), second));
        view.setScaleType(ImageView.ScaleType.CENTER);
        return view;
    }

    /** Like {@link #image}, for an icon that is a button of its own. */
    ImageView button(int icon, int color, float size, int second) {
        ImageView view = image(icon, color, size, second);
        view.setBackground(iconRipple());
        return view;
    }

    /** Parts beside each other. */
    LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    /** Parts below each other. */
    LinearLayout column() {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    /** Layout parameters for the part of a row that takes the width the others leave. */
    LinearLayout.LayoutParams remainingWidth(float startMarginDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, WRAP, 1f);
        params.setMarginStart(dp(startMarginDp));
        return params;
    }

    LinearLayout.LayoutParams size(float widthDp, float heightDp) {
        return new LinearLayout.LayoutParams(dp(widthDp), dp(heightDp));
    }

    /** A picture of [size] dp in one of the shapes of {@link SearchApi.Hit#shape}. */
    ImageView picture(int shape, float size) {
        ImageView picture = new ImageView(context);
        picture.setClipToOutline(true);
        setShape(picture, shape, size);
        return picture;
    }

    /** Gives [picture], which is [size] dp large, a ground of [shape] and cuts it to that. */
    void setShape(ImageView picture, int shape, float size) {
        float radius =
                switch (shape) {
                    // Any radius of half the size or more gives a circle.
                    case SearchApi.ROUND -> dp(size);
                    case SearchApi.SOFT -> dp(8);
                    default -> dp(4);
                };
        picture.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        picture.setBackground(round(field, radius));
    }
}
