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

package org.mozilla.geckoview;

/** View that displays a web engine session.
 */
import android.content.Context;
import android.widget.FrameLayout;

public class GeckoView extends FrameLayout {
    private GeckoSession session;

    public GeckoView(Context context) {
        super(context);
    }

    public void setSession(GeckoSession value) {
        if (session == value) {
            return;
        }
        releaseSession();
        session = value;
        if (value != null) {
            value.attachHost(this);
        }
    }

    public GeckoSession getSession() {
        return session;
    }

    public GeckoSession releaseSession() {
        GeckoSession old = session;
        session = null;
        if (old != null) {
            old.detachHost(this);
        }
        return old;
    }
}
