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

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.music.spotui.R;
import com.music.spotui.ui.motion.WindowMotion;

/** Questions and small forms made with views. All of them are built here, so they share one look. */
public final class AppAlert {
    private AppAlert() {}

    /** An empty dialog in the app's look. */
    public static AlertDialog.Builder builder(Context context) {
        return new AlertDialog.Builder(context, R.style.Theme_Spotui_Alert) {
            @Override
            public AlertDialog create() {
                AlertDialog dialog = super.create();
                WindowMotion.shorten(dialog.getWindow());
                // The views of a dialog are made when it opens.
                dialog.getWindow().getDecorView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View window) {
                        useAppFont(window);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View window) {}
                });
                return dialog;
            }
        };
    }

    /** Sets the listener's font on every text below {@code view}. Bold texts stay bold. */
    private static void useAppFont(View view) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            Typeface face = text.getTypeface();
            text.setTypeface(PlaybackSettingsUi.font(text.getContext(), face != null && face.isBold() ? 1 : 0));
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) useAppFont(group.getChildAt(i));
        }
    }

    /** A dialog with a title, a text field and "Cancel". The caller adds the button that saves. */
    static AlertDialog.Builder form(Context context, String title, EditText field) {
        return Lang.negative(Lang.title(builder(context), title).setView(inLine(field)), "Cancel", null);
    }

    /** {@code control} in line with the title and the text of a dialog. */
    static View inLine(View control) {
        FrameLayout box = new FrameLayout(control.getContext());
        int side = SettingsKit.dp(control.getContext(), 20);
        box.setPadding(side, SettingsKit.dp(control.getContext(), 8), side, 0);
        box.addView(control);
        return box;
    }

    /** Asks before {@code action} runs. {@code yes} is the text of the button that runs it. */
    public static void confirm(Context context, String title, String message, String yes, Runnable action) {
        AlertDialog.Builder question = Lang.title(builder(context), title);
        if (!message.isEmpty()) question = Lang.message(question, message);
        Lang.positive(Lang.negative(question, "Cancel", null), yes, (dialog, which) -> action.run()).show();
    }
}
