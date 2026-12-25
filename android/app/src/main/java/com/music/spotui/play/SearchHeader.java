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

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.music.spotui.stream.Lang;
import com.music.spotui.ui.components.Haptics;
import com.music.spotui.ui.window.PageFrame;
import java.util.List;

/**
 * The top of an opened search: the Back button, the field with its Clear button, the filters of the
 * results and the line that moves while the catalog is asked.
 */
final class SearchHeader {
    final LinearLayout view;
    private final Activity activity;
    private final SearchPage page;
    private final SearchStyle style;
    private final EditText field;
    private final ImageView clear;
    private final HorizontalScrollView filterScroll;
    private final LinearLayout filterRow;
    private final ProgressLine progress;

    /** Names the filters that are built; empty while none are shown. */
    private String builtFilters = "";

    SearchHeader(Activity activity, SearchPage page, SearchStyle style) {
        this.activity = activity;
        this.page = page;
        this.style = style;
        view = style.column();
        view.setBackgroundColor(style.header);
        view.setClickable(true);
        field = createField();
        clear = createClearButton();
        filterRow = createFilterRow();
        filterScroll = createFilterScroll();
        progress = new ProgressLine(activity, style.brand);
        view.addView(createTopRow(), new LinearLayout.LayoutParams(MATCH, style.dp(56)));
        FrameLayout filters = new PageFrame(activity);
        filters.addView(filterScroll, new FrameLayout.LayoutParams(MATCH, WRAP));
        view.addView(filters, new LinearLayout.LayoutParams(MATCH, WRAP));
        view.addView(progress, new LinearLayout.LayoutParams(MATCH, style.dp(2)));
    }

    private LinearLayout createTopRow() {
        LinearLayout row = style.row();
        row.setPaddingRelative(0, 0, style.dp(16), 0);
        ImageView back = style.button(SearchIcons.BACK, style.text, 24, 0);
        Lang.describe(back, "Back");
        back.setOnClickListener(v -> SearchOverlay.close(false));
        row.addView(back, style.size(48, 56));

        FrameLayout box = new FrameLayout(activity);
        box.setBackground(SearchStyle.round(style.field, style.dp(19)));
        box.addView(field, new FrameLayout.LayoutParams(MATCH, MATCH));
        box.addView(
                clear,
                new FrameLayout.LayoutParams(
                        style.dp(42), MATCH, Gravity.END | Gravity.CENTER_VERTICAL));
        row.addView(box, new LinearLayout.LayoutParams(0, style.dp(38), 1f));
        return row;
    }

    private EditText createField() {
        EditText field = new EditText(activity);
        Haptics.follow(field);
        field.setBackground(null);
        field.setSingleLine(true);
        Lang.setHint(field, "What do you want to listen to?");
        field.setHintTextColor(style.subtext);
        field.setTextColor(style.text);
        field.setTypeface(style.regular);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setPaddingRelative(style.dp(16), 0, style.dp(42), 0);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setHighlightColor((style.brand & 0x00FFFFFF) | 0x66000000);
        if (Build.VERSION.SDK_INT >= 29) {
            GradientDrawable cursor = new GradientDrawable();
            cursor.setColor(style.brand);
            cursor.setSize(style.dp(2), style.dp(20));
            field.setTextCursorDrawable(cursor);
        }
        field.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        clear.setVisibility(text.length() > 0 ? View.VISIBLE : View.GONE);
                        page.typed(text.toString().trim());
                    }
                });
        field.setOnEditorActionListener((v, action, event) -> submit(action, event));
        field.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        page.fieldFocused(text());
                    }
                });
        return field;
    }

    /** Sends the search when the keyboard's Search key or Enter is pressed. */
    private boolean submit(int action, KeyEvent event) {
        boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER;
        if (action != EditorInfo.IME_ACTION_SEARCH
                && action != EditorInfo.IME_ACTION_DONE
                && !enter) {
            return false;
        }
        page.submit(text());
        return true;
    }

    private ImageView createClearButton() {
        ImageView clear = style.button(SearchIcons.CLEAR, style.subtext, 22, style.field);
        Lang.describe(clear, "Clear search");
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(
                v -> {
                    field.setText("");
                    showKeyboard();
                });
        return clear;
    }

    private LinearLayout createFilterRow() {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPaddingRelative(style.dp(16), style.dp(2), style.dp(8), style.dp(12));
        return row;
    }

    private HorizontalScrollView createFilterScroll() {
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        // The filters fade out at an edge where more of them wait, like the filter rows elsewhere.
        scroll.setHorizontalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(style.dp(28));
        scroll.addView(filterRow, new FrameLayout.LayoutParams(WRAP, WRAP));
        scroll.setVisibility(View.GONE);
        return scroll;
    }

    /** What is typed, without spaces around it. */
    private String text() {
        return field.getText().toString().trim();
    }

    /** Puts [text] into the field, with the cursor behind it. */
    void setText(String text) {
        field.setText(text);
        moveCursorToEnd();
    }

    /** Like {@link #setText}, but leaves the field alone when it differs only by outer spaces. */
    void setTextIfNew(String text) {
        if (!text().equals(text)) {
            field.setText(text);
        }
        moveCursorToEnd();
    }

    private void moveCursorToEnd() {
        field.setSelection(field.getText().length());
    }

    void requestFocus() {
        field.requestFocus();
    }

    void showKeyboard() {
        field.requestFocus();
        keyboard().showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
    }

    void hideKeyboard() {
        keyboard().hideSoftInputFromWindow(field.getWindowToken(), 0);
        field.clearFocus();
    }

    private InputMethodManager keyboard() {
        return (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
    }

    void hideFilters() {
        filterScroll.setVisibility(View.GONE);
        builtFilters = "";
    }

    /**
     * Shows the filters for the results of [query], or none when there is only one.
     *
     * @param chosen the filter that is switched on
     */
    void showFilters(String query, List<SearchFilter> filters, SearchFilter chosen) {
        if (filters.size() < 2) {
            hideFilters();
            return;
        }
        filterScroll.setVisibility(View.VISIBLE);
        String names = query + "|" + filters + "|" + chosen;
        if (names.equals(builtFilters)) {
            return;
        }
        builtFilters = names;
        filterRow.removeAllViews();
        for (SearchFilter filter : filters) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(WRAP, style.dp(32));
            params.setMarginEnd(style.dp(8));
            filterRow.addView(createFilter(filter, filter == chosen), params);
        }
    }

    private TextView createFilter(SearchFilter filter, boolean chosen) {
        TextView chip =
                style.label(
                        14,
                        chosen ? style.background : style.text,
                        chosen ? style.bold : style.regular);
        Lang.setText(chip, filter.title);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(style.dp(14), 0, style.dp(14), 0);
        chip.setBackground(
                SearchStyle.pressable(
                        SearchStyle.round(chosen ? style.brand : style.field, style.dp(16)), null));
        chip.setOnClickListener(v -> page.choose(filter));
        return chip;
    }

    void showProgress(boolean loading) {
        progress.run(loading);
    }

    /** Keeps the header's content below the status bar, which is [height] high. */
    void setStatusBarHeight(int height) {
        if (view.getPaddingTop() != height) {
            view.setPadding(0, height, 0, 0);
        }
    }

    /** A short line that runs from side to side while the catalog is asked. */
    private static final class ProgressLine extends View {
        private static final long ROUND_MS = 1100L;
        private static final float PART = 0.32f;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF line = new RectF();
        private boolean running;
        private long startedAt;

        ProgressLine(Context context, int color) {
            super(context);
            paint.setColor(color);
        }

        void run(boolean run) {
            if (running == run) {
                return;
            }
            running = run;
            startedAt = SystemClock.uptimeMillis();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (!running) {
                return;
            }
            float width = getWidth();
            float progress = ((SystemClock.uptimeMillis() - startedAt) % ROUND_MS) / (float) ROUND_MS;
            float length = width * PART;
            float start = -length + (width + length) * progress;
            line.set(Math.max(0, start), 0, Math.min(width, start + length), getHeight());
            canvas.drawRoundRect(line, getHeight() / 2f, getHeight() / 2f, paint);
            postInvalidateOnAnimation();
        }
    }
}
