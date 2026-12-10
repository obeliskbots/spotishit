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
package com.music.spotui.browser;

import com.music.spotui.webengine.FirefoxEngineRuntime;
import org.json.JSONObject;

/** Core entry point that delegates page catalog requests to the approved web player plugin. */
public final class BrowserApiProxy {
    private BrowserApiProxy() { }
    public static JSONObject request(JSONObject request) { return FirefoxEngineRuntime.catalogRequest(request); }
    public static void completeFromBridge(JSONObject response) { FirefoxEngineRuntime.completeCatalogRequest(response); }
}
