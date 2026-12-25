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
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.stream.Lang;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import org.json.JSONObject;

/** Who wrote the song and who made its lyrics, shown below the last line. */
final class LyricsCredits extends LinearLayout {
    private static final int COLOR = 0x8CFFFFFF;

    private final boolean inline;
    private final LyricsMeasures measures;
    private final Typeface font;
    private final SpicyLyrics.Bridge bridge;
    private final Handler main = new Handler(Looper.getMainLooper());

    LyricsCredits(Context context, boolean inline, LyricsMeasures measures, LyricsFonts fonts, SpicyLyrics.Bridge bridge) {
        super(context);
        this.inline = inline;
        this.measures = measures;
        this.font = fonts.bold;
        this.bridge = bridge;
        setOrientation(VERTICAL);
        int side = inline ? measures.dp(25) : measures.side();
        setPadding(side, measures.dp(24), side, measures.dp(14));
        setContentDescription(Lang.t("Lyrics credits"));
        setVisibility(GONE);
    }

    void hide() {
        setVisibility(GONE);
        removeAllViews();
    }

    /** Hides the credits and frees the pictures of the contributors. */
    void release() {
        recyclePictures();
        hide();
    }

    /** Shows the credits of these lyrics. The card names only where they are from and who sent them in. */
    void show(JSONObject lyrics) {
        SpicyNativeMotion.CreditsData credits = SpicyNativeMotion.parseCredits(lyrics);
        removeAllViews();
        setVisibility(VISIBLE);
        if (!inline && !credits.writers.isEmpty()) {
            add(named("Written by: {}", TextUtils.join(", ", credits.writers), 16f), 0, 10);
        }
        if (!credits.provider.isEmpty()) {
            TextView provider = named("Provided by: {}", credits.provider, 13f);
            link(provider, lyrics.optString("sourceUrl"));
            add(provider, 0, 5);
        }
        String submitter = lyrics.optString("submitterName");
        if (!submitter.isEmpty()) {
            TextView sentBy = named("Submitted by: {}", submitter, 13f);
            link(sentBy, lyrics.optString("submitterUrl"));
            add(sentBy, 0, 0);
        }
        if (inline) return;
        if (credits.community) {
            add(text(Lang.t("These lyrics have been provided by our community"), COLOR, 13f), 14, 5);
        }
        for (SpicyNativeMotion.Contributor contributor : credits.contributors) {
            add(contributorRow(contributor), 0, 5);
        }
        if (credits.savedOffline) {
            add(text(Lang.t("Saved for offline listening"), 0x5CFFFFFF, 11f), 12, 5);
        }
        add(named("Lyrics experience: {}", "Spicy Lyrics by Spikerko", 13f), 4, 0);
    }

    private void add(View view, int topDp, int bottomDp) {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = measures.dp(topDp);
        lp.bottomMargin = measures.dp(bottomDp);
        addView(view, lp);
    }

    private TextView text(CharSequence text, int color, float sizeDp) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTypeface(font);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        return view;
    }

    private TextView named(String template, String value, float sizeDp) {
        TextView view = text(Lang.format(template, value), COLOR, sizeDp);
        view.setLineSpacing(0f, 1.45f);
        return view;
    }

    private void link(TextView credit, String address) {
        if (address.isEmpty()) return;
        credit.setPaintFlags(credit.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        credit.setMinHeight(measures.dp(36));
        credit.setGravity(Gravity.CENTER_VERTICAL);
        credit.setOnClickListener(view -> bridge.openProfile(address));
    }

    /** What somebody did for the lyrics, their name and their picture. */
    private View contributorRow(SpicyNativeMotion.Contributor contributor) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(Lang.view(contributor.label) + " ", COLOR, 13f));

        TextView handle = text("@" + contributor.username, COLOR, 13f);
        if (!contributor.id.isEmpty()) {
            link(handle, "https://spicylyrics.org/uid/" + contributor.id);
            handle.setContentDescription(Lang.format("View profile for {}", contributor.username));
        }
        row.addView(handle);

        if (!contributor.avatar.isEmpty() && SpicyAvatars.allowed(contributor.avatar)) {
            ImageView picture = makePicture();
            LayoutParams lp = new LayoutParams(measures.dp(18), measures.dp(18));
            lp.setMarginStart(measures.dp(6));
            row.addView(picture, lp);
            loadPicture(contributor.avatar, picture);
        }
        return row;
    }

    private ImageView makePicture() {
        ImageView picture = new ImageView(getContext());
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        picture.setClipToOutline(true);
        return picture;
    }

    private void loadPicture(String url, ImageView target) {
        final WeakReference<ImageView> ref = new WeakReference<>(target);
        final Handler main = this.main;
        final Context app = getContext().getApplicationContext();
        LyricsCover.MEDIA_WORK.execute(() -> {
            Bitmap bmp = null;
            try (InputStream in = SpicyAvatars.load(app, url)) {
                bmp = BitmapFactory.decodeStream(in);
            } catch (Throwable ignored) { }
            final Bitmap loaded = bmp;
            main.post(() -> {
                ImageView iv = ref.get();
                if (iv != null && iv.isAttachedToWindow() && loaded != null) {
                    iv.setImageBitmap(loaded);
                } else if (loaded != null && !loaded.isRecycled()) {
                    loaded.recycle();
                }
            });
        });
    }

    private void recyclePictures() {
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (!(child instanceof ViewGroup)) continue;
            ViewGroup row = (ViewGroup) child;
            for (int j = 0; j < row.getChildCount(); j++) {
                View item = row.getChildAt(j);
                if (!(item instanceof ImageView)) continue;
                Drawable shown = ((ImageView) item).getDrawable();
                ((ImageView) item).setImageDrawable(null);
                if (!(shown instanceof BitmapDrawable)) continue;
                Bitmap picture = ((BitmapDrawable) shown).getBitmap();
                if (picture != null && !picture.isRecycled()) picture.recycle();
            }
        }
    }
}
