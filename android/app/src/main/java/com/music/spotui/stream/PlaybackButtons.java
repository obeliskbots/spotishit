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

import android.content.Context;
import android.util.Log;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** Framework component for playback buttons. */
public final class PlaybackButtons {
    static final String LIKE = "com.music.spotishit.LIKE";
    static final String SHUFFLE = "com.music.spotishit.SHUFFLE";
    static final String SMART = "com.music.spotishit.SMART_SHUFFLE";

    private PlaybackButtons() { }

    static String collectionLabel(boolean liked) { return liked ? "Remove from collection" : "Add to collection"; }

    static String shuffleIcon(boolean on, boolean smart) { return smart ? "spotishit_np_smart_shuffle" : on ? "spotishit_np_shuffle_on" : "spotishit_np_shuffle"; }

    static int rank(String action) { return SHUFFLE.equals(action) ? 0 : LIKE.equals(action) ? 1 : SMART.equals(action) ? 2 : 3; }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getField(name);
        return field.get(target);
    }

    public static List<?> spotify(List<?> buttons, Context context) {
        if (buttons == null || context == null || buttons.isEmpty()) return buttons;
        try {
            boolean smartOn = false;
            for (Object button : buttons) {
                Object command = field(button, "sessionCommand");
                String action = command == null ? "" : String.valueOf(field(command, "customAction"));
                if (SMART.equals(action) && String.valueOf(field(button, "displayName")).endsWith(" on")) smartOn = true;
            }
            List<Object> rebuilt = new ArrayList<>();
            for (Object button : buttons) {
                Object command = field(button, "sessionCommand");
                String action = command == null ? "" : String.valueOf(field(command, "customAction"));
                String name = String.valueOf(field(button, "displayName"));
                String label = name, icon = null;
                if (LIKE.equals(action)) {
                    boolean liked = name.equals("Unlike");
                    label = collectionLabel(liked);
                    icon = liked ? "spotishit_np_added" : "spotishit_np_add";
                } else if (SHUFFLE.equals(action)) {
                    boolean on = name.endsWith(" on");
                    label = "Toggle shuffle";
                    icon = shuffleIcon(on, smartOn);
                } else if (SMART.equals(action)) {
                    icon = "spotishit_np_smart_shuffle";
                }
                rebuilt.add(icon == null ? button : rebuild(button, command, label, context.getResources().getIdentifier(icon, "drawable", context.getPackageName())));
            }
            List<Object> result = new ArrayList<>(rebuilt);
            result.sort((a, b) -> {
                try {
                    Object ca = field(a, "sessionCommand"), cb = field(b, "sessionCommand");
                    return Integer.compare(rank(ca == null ? "" : String.valueOf(field(ca, "customAction"))), rank(cb == null ? "" : String.valueOf(field(cb, "customAction"))));
                } catch (Exception error) { return 0; }
            });
            return result;
        } catch (Throwable error) {
            Log.w("PlaybackButtons", "spotify layout unavailable " + error.getClass().getSimpleName());
            return buttons;
        }
    }

    private static Object rebuild(Object button, Object command, String label, int icon) throws Exception {
        if (icon == 0) return button;
        int baseIcon = (Integer) field(button, "icon");
        androidx.media3.session.CommandButton.Builder builder =
                new androidx.media3.session.CommandButton.Builder(baseIcon)
                        .setCustomIconResId(icon)
                        .setDisplayName(label)
                        .setSessionCommand((androidx.media3.session.SessionCommand) command);
        Object extras = field(button, "extras");
        if (extras != null) builder.setExtras((android.os.Bundle) extras);
        Object slots = field(button, "slots");
        // A typed call, so the release shrinker keeps ImmutableIntArray.toArray.
        if (slots instanceof com.google.common.primitives.ImmutableIntArray) {
            builder.setSlots(((com.google.common.primitives.ImmutableIntArray) slots).toArray());
        }
        return builder.build();
    }
}
