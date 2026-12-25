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

import static com.music.spotui.play.SearchStyle.MATCH;
import static com.music.spotui.play.SearchStyle.WRAP;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.stream.Lang;
import com.music.spotui.stream.ProviderBridge;
import java.util.List;

/** Shows the rows of an opened search in its list. */
final class SearchRowAdapter extends BaseAdapter {
    private final Context context;
    private final SearchPage page;
    private final SearchStyle style;
    private List<SearchRow> rows = List.of();

    SearchRowAdapter(Context context, SearchPage page, SearchStyle style) {
        this.context = context;
        this.page = page;
        this.style = style;
    }

    void show(List<SearchRow> rows) {
        this.rows = rows;
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return rows.size();
    }

    @Override
    public Object getItem(int position) {
        return rows.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public int getViewTypeCount() {
        return SearchRow.Kind.values().length;
    }

    @Override
    public int getItemViewType(int position) {
        return rows.get(position).kind.ordinal();
    }

    /** The rows take their taps themselves, not through the list. */
    @Override
    public boolean isEnabled(int position) {
        return false;
    }

    @Override
    public View getView(int position, View recycled, ViewGroup parent) {
        SearchRow row = rows.get(position);
        RowView rowView = recycled == null ? create(row.kind) : (RowView) recycled.getTag();
        rowView.show(row);
        if (row.hit != null && parent != null) {
            SearchApi.Hit hit = row.hit;
            ProviderBridge.current()
                    .searchRow(
                            parent.getContext(),
                            hit.uri,
                            hit.id,
                            hit.title,
                            hit.artists,
                            hit.album,
                            hit.durationMs);
        }
        return rowView.view;
    }

    private RowView create(SearchRow.Kind kind) {
        return switch (kind) {
            case TITLE -> new TitleRow();
            case QUERY -> new QueryRow();
            case ENTRY -> new SearchEntryRow(context, page, style);
            case CLEAR_RECENTS -> new ClearRecentsRow();
            case ALL_RESULTS -> new AllResultsRow();
            case MESSAGE -> new MessageRow();
            case PLACEHOLDER -> new PlaceholderRow();
        };
    }

    /** The view of one kind of row. The list gives it another row whenever it is used again. */
    abstract static class RowView {
        final View view;

        RowView(View view) {
            this.view = view;
            view.setTag(this);
        }

        abstract void show(SearchRow row);
    }

    private final class TitleRow extends RowView {
        TitleRow() {
            super(style.label(20, style.text, style.title));
            view.setPadding(style.dp(16), style.dp(18), style.dp(16), style.dp(8));
        }

        @Override
        void show(SearchRow row) {
            Lang.setText((TextView) view, row.title);
        }
    }

    /** A suggested search, with a button that puts it into the field to go on typing. */
    private final class QueryRow extends RowView {
        private final TextView query = style.label(16, style.text, style.regular);

        QueryRow() {
            super(style.row());
            LinearLayout row = (LinearLayout) view;
            row.setPaddingRelative(style.dp(16), 0, 0, 0);
            row.setMinimumHeight(style.dp(52));
            row.setBackground(SearchStyle.rowRipple());
            row.addView(
                    style.image(SearchIcons.SEARCH, style.text, 24, 0), style.size(30, 30));
            row.addView(query, style.remainingWidth(14));
            ImageView fill = style.button(SearchIcons.FILL, style.subtext, 22, 0);
            Lang.describe(fill, "Use this search");
            row.addView(fill, style.size(52, 52));
            row.setOnClickListener(v -> page.submit(query.getText().toString()));
            fill.setOnClickListener(v -> page.continueTyping(query.getText().toString()));
        }

        @Override
        void show(SearchRow row) {
            query.setText(row.title);
        }
    }

    private final class ClearRecentsRow extends RowView {
        ClearRecentsRow() {
            super(new FrameLayout(context));
            TextView button = style.label(14, style.text, style.bold);
            Lang.setText(button, "Clear recent searches");
            button.setGravity(Gravity.CENTER);
            button.setPadding(style.dp(18), 0, style.dp(18), 0);
            float radius = style.dp(18);
            GradientDrawable border = new GradientDrawable();
            border.setStroke(Math.max(1, style.dp(1)), style.subtext);
            border.setCornerRadius(radius);
            button.setBackground(
                    SearchStyle.pressable(border, SearchStyle.round(Color.WHITE, radius)));
            button.setOnClickListener(v -> page.clearRecents());
            FrameLayout.LayoutParams params =
                    new FrameLayout.LayoutParams(WRAP, style.dp(36), Gravity.CENTER);
            params.topMargin = style.dp(22);
            params.bottomMargin = style.dp(28);
            ((FrameLayout) view).addView(button, params);
        }

        @Override
        void show(SearchRow row) {
            // The button is the same for every search.
        }
    }

    private final class AllResultsRow extends RowView {
        AllResultsRow() {
            super(style.label(16, style.brand, style.bold));
            TextView label = (TextView) view;
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setPadding(style.dp(16), 0, style.dp(16), 0);
            label.setMinHeight(style.dp(60));
            label.setBackground(SearchStyle.rowRipple());
            label.setOnClickListener(v -> page.submitTyped());
        }

        @Override
        void show(SearchRow row) {
            Lang.setText((TextView) view, row.title);
        }
    }

    private final class MessageRow extends RowView {
        private final TextView title = paragraph(20, style.text, 3);
        private final TextView detail = paragraph(15, style.subtext, 4);
        private final TextView retry = style.label(14, style.background, style.bold);

        MessageRow() {
            super(style.column());
            LinearLayout column = (LinearLayout) view;
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            column.setPadding(style.dp(32), style.dp(64), style.dp(32), style.dp(24));
            title.setTypeface(style.title);
            detail.setPadding(0, style.dp(8), 0, 0);
            detail.setLineSpacing(style.dp(2), 1f);
            column.addView(title, new LinearLayout.LayoutParams(MATCH, WRAP));
            column.addView(detail, new LinearLayout.LayoutParams(MATCH, WRAP));

            Lang.setText(retry, "Try again");
            retry.setGravity(Gravity.CENTER);
            retry.setPadding(style.dp(22), 0, style.dp(22), 0);
            // The button is light, so a press shows a little stronger than on the dark parts.
            retry.setBackground(
                    new RippleDrawable(
                            ColorStateList.valueOf(0x33FFFFFF),
                            SearchStyle.round(style.text, style.dp(20)),
                            null));
            retry.setOnClickListener(v -> page.retry());
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(WRAP, style.dp(40));
            params.topMargin = style.dp(20);
            column.addView(retry, params);
        }

        private TextView paragraph(float size, int color, int maxLines) {
            TextView text = style.label(size, color, style.regular);
            text.setSingleLine(false);
            text.setMaxLines(maxLines);
            text.setGravity(Gravity.CENTER);
            return text;
        }

        @Override
        void show(SearchRow row) {
            Lang.setText(title, row.title);
            Lang.setText(detail, row.detail);
            retry.setVisibility(row.retry ? View.VISIBLE : View.GONE);
        }
    }

    private final class PlaceholderRow extends RowView {
        PlaceholderRow() {
            super(style.row());
            LinearLayout row = (LinearLayout) view;
            row.setPadding(style.dp(16), style.dp(8), style.dp(16), style.dp(8));
            row.setMinimumHeight(style.dp(64));
            row.setAlpha(0.55f);
            row.addView(block(4), style.size(48, 48));

            LinearLayout lines = style.column();
            lines.addView(block(6), style.size(170, 12));
            LinearLayout.LayoutParams second = style.size(110, 10);
            second.topMargin = style.dp(10);
            lines.addView(block(6), second);
            row.addView(lines, style.remainingWidth(12));
        }

        private View block(float radius) {
            View block = new View(context);
            block.setBackground(SearchStyle.round(style.field, style.dp(radius)));
            return block;
        }

        @Override
        void show(SearchRow row) {
            // The outline is the same for every row.
        }
    }
}
