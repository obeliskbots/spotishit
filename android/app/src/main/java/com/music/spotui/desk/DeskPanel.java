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

package com.music.spotui.desk;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;

/** Framework component for desk panel. */
public final class DeskPanel {
    private DeskPanel() {
    }

    public static boolean header(final Object menu, final String caption, Object composer) {
        if (!Desk.isActive()) {
            return false;
        }
        DeskHost.android(new Function1<Object, Object>() {
            public Object invoke(Object context) {
                return new Header((Context) context);
            }
        }, new Function1<Object, Object>() {
            public Object invoke(Object view) {
                ((Header) view).bind(caption, menu);
                return DeskKit.unit();
            }
        }, composer);
        return true;
    }

    static final class Header extends LinearLayout {
        final TextView title;
        final ImageView more;

        Header(Context c) {
            super(c);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(DeskKit.dp(16), DeskKit.dp(8), DeskKit.dp(8), DeskKit.dp(8));
            title = DeskKit.label(c, 14, DeskKit.text, DeskKit.bold);
            addView(title, new LinearLayout.LayoutParams(0, DeskKit.dp(40), 1f));
            title.setGravity(Gravity.CENTER_VERTICAL);
            more = DeskKit.icon(c, DeskIcons.MORE, DeskKit.sub, 36, 20);
            com.music.spotui.stream.Lang.describe(more, "Now playing options");
            addView(more, new LinearLayout.LayoutParams(DeskKit.dp(36), DeskKit.dp(40)));
            ImageView close = DeskKit.icon(c, DeskIcons.CLOSE, DeskKit.sub, 36, 18);
            com.music.spotui.stream.Lang.describe(close, "Close sidebar");
            close.setTooltipText("Close sidebar");
            close.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Desk.closeRight();
                }
            });
            addView(close, new LinearLayout.LayoutParams(DeskKit.dp(36), DeskKit.dp(40)));
        }

        void bind(String caption, final Object menu) {
            com.music.spotui.stream.Lang.setText(title, caption == null || caption.length() == 0 ? "Now playing" : caption);
            more.setVisibility(menu instanceof Function0 ? VISIBLE : GONE);
            more.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (menu instanceof Function0) {
                        ((Function0<?>) menu).invoke();
                    }
                }
            });
        }
    }
}
