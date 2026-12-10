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
package com.music.spotui.webengine;

import android.content.Context;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.MediaSession;

/** Core contract used by the Gecko compatibility layer for a plugin-owned engine session. */
public interface EngineSession {
    interface Factory {
        EngineSession create(GeckoSession session, Context context);
    }

    void create();
    void destroy();
    void attach(GeckoView view);
    void detach(GeckoView view);
    void showPlayerSurface(boolean visible);
    void load(String uri);
    void reload();
    void setFocused(boolean focused);
    void setActive(boolean active);
    void setPriority(int hint);
    void mediaControl(MediaSession expected, String action, double time, boolean fast);
    void deliverToPage(int id, JSONObject payload);
    void disconnectPage(int id);
}
