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

import android.widget.TextView;

/**
 * Lets a control that copies something say so on its own label: it reads "Copied!" for a moment
 * and then shows its own text again, so copying needs no message over the page. Compose controls
 * use {@link com.music.spotui.ui.components.CopyLabel} for the same.
 */
public final class CopiedLabel {
    public static final String TEXT = "Copied!";
    public static final long SHOWN_MS = 1_600L;

    private CopiedLabel() { }
private static final java.util.WeakHashMap<TextView, Object> generations = new java.util.WeakHashMap<>();

    /** Shows "Copied!" on {@code control}, which otherwise reads {@code label}. */
    static void show(TextView control, String label) {
        String copied = Lang.t(TEXT);
        Object token = new Object();
        generations.put(control, token);
        Lang.setText(control, TEXT);
        control.announceForAccessibility(copied);
        control.postDelayed(() -> {
            if (generations.get(control) != token) return;
            generations.remove(control);
            if (copied.contentEquals(control.getText())) Lang.setText(control, label);
        }, SHOWN_MS);
    }
}
