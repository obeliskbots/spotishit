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

package com.music.spotui.stream;

import static com.music.spotui.stream.CardStyle.dp;
import static com.music.spotui.stream.CardStyle.round;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestBuilder;
import com.music.spotui.extensions.ExtensionOverlays;
import com.music.spotui.library.FollowedArtists;
import com.music.spotui.stream.PlaybackTrackInfo.Credit;
import com.music.spotui.stream.PlaybackTrackInfo.Holder;
import com.music.spotui.stream.PlaybackTrackInfo.Info;
import com.music.spotui.ui.theme.AppFonts;
import java.util.ArrayList;
import java.util.List;

/** Draws the cards "About the artist" and "Credits" below the lyrics of the song that plays. */
final class TrackInfoCards {
    private static final int SURFACE = 0xff202b2f;
    private static final int TEXT = 0xffc8ecfa;
    private static final int SUBDUED = 0xff829aa5;
    private static final int ACCENT = 0xff1ed760;
    /** What stands in the place of the picture until it is loaded. */
    private static final int PICTURE_SURFACE = 0xff2b363a;

    /** The height of the artist's picture, as a part of its width. */
    private static final float PICTURE_RATIO = 0.62f;

    private static final int COLLAPSED_CREDITS = 3;
    private static final int COLLAPSED_BIO_LINES = 3;

    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;

    private TrackInfoCards() {}

    static LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(MATCH, WRAP);
    }

    /** Replaces the cards in [holder] by the ones for [info]. */
    static void show(Holder holder, Info info) {
        Context context = holder.getContext();
        holder.cards.removeAllViews();
        if (!info.artistId.isEmpty()) {
            holder.cards.addView(about(holder, info), cardPlace(context));
        }
        List<Credit> credits = new ArrayList<>(info.credits);
        String extensionLine = ExtensionOverlays.creditLineFor(holder.trackId);
        if (extensionLine != null && !extensionLine.isEmpty()) {
            credits.add(new Credit(Lang.t("Extension"), extensionLine, ""));
        }
        if (!credits.isEmpty()) {
            holder.cards.addView(credits(holder, credits, info.sources), cardPlace(context));
        }
        List<String> artists = new ArrayList<>();
        artists.add(info.artistId);
        for (Credit credit : info.credits) {
            artists.add(credit.artistId);
        }
        FollowedArtists.look(context, artists);
    }

    private static LinearLayout.LayoutParams cardPlace(Context context) {
        LinearLayout.LayoutParams params = fullWidth();
        params.setMargins(dp(context, 16), 0, dp(context, 16), dp(context, 24));
        return params;
    }

    private static LinearLayout card(Context context) {
        LinearLayout card = column(context);
        card.setBackground(round(ThemeStore.map(SURFACE), dp(context, 25)));
        card.setClipToOutline(true);
        return card;
    }

    private static LinearLayout column(Context context) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private static LinearLayout row(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    /** Layout parameters for the part of a row that takes the width the others leave. */
    private static LinearLayout.LayoutParams remainingWidth() {
        return new LinearLayout.LayoutParams(0, WRAP, 1);
    }

    private static TextView text(
            Context context, String value, float size, int color, boolean bold) {
        TextView view = new TextView(context);
        Lang.setText(view, value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(AppFonts.face(context, bold ? 800 : 400, bold));
        view.setIncludeFontPadding(false);
        return view;
    }

    private static TextView title(Context context, String value, float size) {
        return text(context, value, size, ThemeStore.map(TEXT), true);
    }

    private static TextView subdued(Context context, String value, float size) {
        return text(context, value, size, ThemeStore.map(SUBDUED), false);
    }

    private static View about(Holder holder, Info info) {
        Context context = holder.getContext();
        View.OnClickListener open =
                view -> PlaybackArtists.openArtist(info.artistId, info.artistName);
        LinearLayout card = card(context);
        if (info.image.isEmpty()) {
            TextView heading = title(context, "About the artist", 16);
            heading.setPadding(dp(context, 16), dp(context, 16), dp(context, 16), 0);
            card.addView(heading);
        } else {
            View picture = picture(context, info);
            picture.setOnClickListener(open);
            card.addView(picture, fullWidth());
        }
        LinearLayout body = column(context);
        body.setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 20));
        LinearLayout row = row(context);
        LinearLayout words = nameAndListeners(context, info);
        words.setOnClickListener(open);
        row.addView(words, remainingWidth());
        row.addView(followButton(context, info.artistId, info.artistName), followPlace(context));
        body.addView(row);
        if (!info.biography.isEmpty()) {
            addBiography(holder, body, info.biography);
        }
        card.addView(body);
        return card;
    }

    /** The artist's picture with the heading of the card on a shade at its top. */
    private static View picture(Context context, Info info) {
        PictureFrame frame = new PictureFrame(context);
        ImageView image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(ThemeStore.map(PICTURE_SURFACE));
        image.setContentDescription(info.artistName);
        frame.addView(image, new FrameLayout.LayoutParams(MATCH, MATCH));
        View shade = new View(context);
        shade.setBackground(
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x99000000, 0x00000000}));
        frame.addView(shade, new FrameLayout.LayoutParams(MATCH, dp(context, 72), Gravity.TOP));
        TextView heading = text(context, "About the artist", 16, Color.WHITE, true);
        heading.setShadowLayer(dp(context, 4), 0, 0, 0x80000000);
        FrameLayout.LayoutParams place =
                new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP | Gravity.START);
        place.setMargins(dp(context, 16), dp(context, 16), dp(context, 16), 0);
        frame.addView(heading, place);
        // The size to load is known once the picture has its place on the page.
        int widest = context.getResources().getDisplayMetrics().widthPixels - dp(context, 32);
        image.post(() -> {
            int width = image.getWidth() > 0 ? image.getWidth() : widest;
            int height =
                    image.getHeight() > 0 ? image.getHeight() : Math.round(widest * PICTURE_RATIO);
            load(image, info.image, width, height);
        });
        return frame;
    }

    /** Takes its height from its width. */
    private static final class PictureFrame extends FrameLayout {
        PictureFrame(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int height = Math.round(MeasureSpec.getSize(widthSpec) * PICTURE_RATIO);
            super.onMeasure(
                    widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }

    private static void load(ImageView view, String url, int width, int height) {
        try {
            ((RequestBuilder)
                            Glide.with(view)
                                    .load(url)
                                    .override(Math.max(1, width), Math.max(1, height))
                                    .centerCrop())
                    .into(view);
        } catch (Throwable ignored) {
            // Glide refuses a page that has just been closed.
        }
    }

    private static LinearLayout nameAndListeners(Context context, Info info) {
        LinearLayout words = column(context);
        TextView name = title(context, Lang.name(info.artistName), 20);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        String count = PlaybackTrackInfo.listeners(info.listeners);
        if (!count.isEmpty()) {
            TextView listeners = subdued(context, count, 14);
            listeners.setPadding(0, dp(context, 6), 0, 0);
            words.addView(listeners);
        }
        return words;
    }

    /** Adds the biography, of which a tap shows the first lines or all. */
    private static void addBiography(Holder holder, LinearLayout body, String biography) {
        Context context = holder.getContext();
        TextView bio = subdued(context, Lang.name(biography), 14);
        bio.setLineSpacing(dp(context, 3), 1f);
        bio.setPadding(0, dp(context, 14), 0, 0);
        TextView more = title(context, "see more", 14);
        more.setPadding(0, dp(context, 6), 0, 0);
        Runnable apply = () -> {
            bio.setMaxLines(holder.bioExpanded ? Integer.MAX_VALUE : COLLAPSED_BIO_LINES);
            bio.setEllipsize(holder.bioExpanded ? null : TextUtils.TruncateAt.END);
            Lang.setText(more, holder.bioExpanded ? "see less" : "see more");
        };
        apply.run();
        View.OnClickListener toggle = view -> {
            holder.bioExpanded = !holder.bioExpanded;
            apply.run();
        };
        bio.setOnClickListener(toggle);
        more.setOnClickListener(toggle);
        body.addView(bio);
        body.addView(more);
        // A biography that fits in the first lines needs no "see more".
        bio.post(() -> {
            if (holder.bioExpanded || bio.getLayout() == null) {
                return;
            }
            int lines = bio.getLayout().getLineCount();
            boolean clipped = lines > 0 && bio.getLayout().getEllipsisCount(lines - 1) > 0;
            more.setVisibility(clipped ? View.VISIBLE : View.GONE);
        });
    }

    private static View credits(Holder holder, List<Credit> credits, List<String> sources) {
        Context context = holder.getContext();
        LinearLayout card = card(context);
        card.setPadding(dp(context, 16), dp(context, 18), dp(context, 16), dp(context, 12));
        LinearLayout header = row(context);
        header.addView(title(context, "Credits", 18), remainingWidth());
        TextView all = text(context, "Show all", 14, ACCENT, true);
        all.setPaddingRelative(dp(context, 8), dp(context, 8), 0, dp(context, 8));
        all.setVisibility(credits.size() > COLLAPSED_CREDITS ? View.VISIBLE : View.GONE);
        header.addView(all);
        card.addView(header);
        LinearLayout rows = column(context);
        card.addView(rows);
        Runnable fill = () -> {
            fillCredits(rows, credits, sources, holder.creditsExpanded);
            Lang.setText(all, holder.creditsExpanded ? "Show less" : "Show all");
        };
        fill.run();
        all.setOnClickListener(view -> {
            holder.creditsExpanded = !holder.creditsExpanded;
            fill.run();
        });
        return card;
    }

    private static void fillCredits(
            LinearLayout rows, List<Credit> credits, List<String> sources, boolean expanded) {
        Context context = rows.getContext();
        rows.removeAllViews();
        int shown = expanded ? credits.size() : Math.min(COLLAPSED_CREDITS, credits.size());
        for (Credit credit : credits.subList(0, shown)) {
            rows.addView(credit(context, credit));
        }
        if (expanded && !sources.isEmpty()) {
            String names = Lang.format("Source: {}", String.join(", ", sources));
            TextView source = subdued(context, Lang.name(names), 13);
            source.setPadding(0, dp(context, 10), 0, dp(context, 6));
            rows.addView(source);
        }
    }

    private static View credit(Context context, Credit credit) {
        LinearLayout row = row(context);
        row.setPadding(0, dp(context, 12), 0, dp(context, 12));
        row.setMinimumHeight(dp(context, 64));
        LinearLayout words = column(context);
        TextView name = text(context, Lang.name(credit.name), 16, ThemeStore.map(TEXT), false);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(name);
        if (!credit.role.isEmpty()) {
            TextView role = subdued(context, credit.role, 14);
            role.setMaxLines(2);
            role.setEllipsize(TextUtils.TruncateAt.END);
            role.setPadding(0, dp(context, 5), 0, 0);
            words.addView(role);
        }
        row.addView(words, remainingWidth());
        if (!credit.artistId.isEmpty()) {
            words.setOnClickListener(
                    view -> PlaybackArtists.openArtist(credit.artistId, credit.name));
            row.addView(
                    followButton(context, credit.artistId, credit.name), followPlace(context));
        }
        return row;
    }

    private static LinearLayout.LayoutParams followPlace(Context context) {
        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(WRAP, dp(context, 36));
        params.setMarginStart(dp(context, 12));
        return params;
    }

    /**
     * The Follow button of an artist. It always shows the shared state of {@link FollowedArtists}.
     */
    private static TextView followButton(Context context, String artistId, String artistName) {
        TextView button = title(context, "Follow", 14);
        button.setGravity(Gravity.CENTER);
        button.setMaxLines(1);
        button.setPadding(dp(context, 16), 0, dp(context, 16), 0);
        GradientDrawable outline = round(Color.TRANSPARENT, dp(context, 18));
        outline.setStroke(Math.max(1, dp(context, 1)), ThemeStore.map(SUBDUED));
        button.setBackground(outline);
        button.setMinWidth(dp(context, 88));
        FollowedArtists.watch(
                button,
                artistId,
                following -> {
                    Lang.setText(button, following ? "Following" : "Follow");
                    button.setContentDescription(
                            Lang.format(following ? "Unfollow {}" : "Follow {}", artistName));
                });
        button.setOnClickListener(
                view -> {
                    boolean follow = !FollowedArtists.follows(artistId);
                    FollowedArtists.set(context, artistId, artistName, follow);
                });
        return button;
    }
}
