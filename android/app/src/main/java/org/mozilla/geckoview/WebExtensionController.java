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

/** Extension registry for the compatibility layer.
 */
import java.util.ArrayList;
import java.util.List;

public class WebExtensionController {
    public interface PromptDelegate {
        default GeckoResult<WebExtension.PermissionPromptResponse> onInstallPromptRequest(WebExtension extension, String[] permissions, String[] origins, String[] dataCollection) {
            return null;
        }

        default GeckoResult<AllowOrDeny> onOptionalPrompt(WebExtension extension, String[] permissions, String[] origins, String[] dataCollection) {
            return null;
        }

        default GeckoResult<AllowOrDeny> onUpdatePrompt(WebExtension extension, String[] permissions, String[] origins, String[] dataCollection) {
            return null;
        }
    }

    public static final String BRIDGE_ID = "spotui-spotify-bridge@spotui.local";
    public static final String FILTER_ID = "uBlock0@raymondhill.net";
    public static final String FILTER_VERSION = "1.73.0";
    public static final String BRIDGE_VERSION = "1.8.475";

    private final WebExtension bridge = new WebExtension(BRIDGE_ID, BRIDGE_VERSION, true);
    private final WebExtension filter = new WebExtension(FILTER_ID, FILTER_VERSION, true);
    private PromptDelegate promptDelegate;

    public void setPromptDelegate(PromptDelegate delegate) {
        promptDelegate = delegate;
    }

    public GeckoResult<WebExtension> ensureBuiltIn(String uri, String id) {
        if (BRIDGE_ID.equals(id)) return GeckoResult.fromValue(bridge);
        if (FILTER_ID.equals(id)) return GeckoResult.fromValue(filter);
        String version = uri != null && uri.contains(FILTER_VERSION) ? FILTER_VERSION : BRIDGE_VERSION;
        return GeckoResult.fromValue(new WebExtension(id, version, true));
    }

    public GeckoResult<WebExtension> install(String uri, String method) {
        return GeckoResult.fromValue(filter);
    }

    public GeckoResult<List<WebExtension>> list() {
        List<WebExtension> items = new ArrayList<>();
        items.add(filter);
        return GeckoResult.fromValue(items);
    }

    public GeckoResult<WebExtension> enable(WebExtension extension, int source) {
        return GeckoResult.fromValue(extension);
    }

    public GeckoResult<Void> uninstall(WebExtension extension) {
        return GeckoResult.fromValue(null);
    }

    public WebExtension bridgeExtension() {
        return bridge;
    }
}
