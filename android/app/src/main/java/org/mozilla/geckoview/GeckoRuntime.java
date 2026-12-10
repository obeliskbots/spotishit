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

/** Runtime handle for the compatibility layer.
 */
import android.content.Context;

public final class GeckoRuntime {
    private final Context context;
    private final WebExtensionController controller = new WebExtensionController();

    private GeckoRuntime(Context context) {
        this.context = context;
    }

    public static GeckoRuntime create(Context context, GeckoRuntimeSettings settings) {
        Context application = context.getApplicationContext();
        return new GeckoRuntime(application == null ? context : application);
    }

    public WebExtensionController getWebExtensionController() {
        return controller;
    }

    public Context getContext() {
        return context;
    }

    public void shutdown() {
    }
}
