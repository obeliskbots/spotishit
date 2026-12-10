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

/** Session settings such as viewport mode, user agent mode and the account context
 * identifier.
 */
public final class GeckoSessionSettings {
    public static final int USER_AGENT_MODE_MOBILE = 0;
    public static final int USER_AGENT_MODE_DESKTOP = 1;
    public static final int VIEWPORT_MODE_MOBILE = 0;
    public static final int VIEWPORT_MODE_DESKTOP = 1;

    private int userAgentMode;
    private int viewportMode;
    private boolean allowJavascript = true;
    private boolean suspendMediaWhenInactive;
    private boolean usePrivateMode;
    private boolean useTrackingProtection;
    private String contextId;
    private Runnable listener;

    GeckoSessionSettings() {
    }

    public void setListener(Runnable value) {
        listener = value;
    }

    private void changed() {
        Runnable value = listener;
        if (value != null) {
            value.run();
        }
    }

    public int getUserAgentMode() {
        return userAgentMode;
    }

    public void setUserAgentMode(int value) {
        if (userAgentMode != value) {
            userAgentMode = value;
            changed();
        }
    }

    public int getViewportMode() {
        return viewportMode;
    }

    public void setViewportMode(int value) {
        if (viewportMode != value) {
            viewportMode = value;
            changed();
        }
    }

    public boolean getAllowJavascript() {
        return allowJavascript;
    }

    public boolean getSuspendMediaWhenInactive() {
        return suspendMediaWhenInactive;
    }

    public void setSuspendMediaWhenInactive(boolean value) {
        suspendMediaWhenInactive = value;
    }

    public boolean getUsePrivateMode() {
        return usePrivateMode;
    }

    public boolean getUseTrackingProtection() {
        return useTrackingProtection;
    }

    public String getContextId() {
        return contextId;
    }

    public static final class Builder {
        private final GeckoSessionSettings value = new GeckoSessionSettings();

        public Builder() {
        }

        public Builder usePrivateMode(boolean enabled) {
            value.usePrivateMode = enabled;
            return this;
        }

        public Builder userAgentMode(int mode) {
            value.userAgentMode = mode;
            return this;
        }

        public Builder viewportMode(int mode) {
            value.viewportMode = mode;
            return this;
        }

        public Builder allowJavascript(boolean enabled) {
            value.allowJavascript = enabled;
            return this;
        }

        public Builder suspendMediaWhenInactive(boolean enabled) {
            value.suspendMediaWhenInactive = enabled;
            return this;
        }

        public Builder useTrackingProtection(boolean enabled) {
            value.useTrackingProtection = enabled;
            return this;
        }

        public Builder contextId(String id) {
            value.contextId = id;
            return this;
        }

        public GeckoSessionSettings build() {
            GeckoSessionSettings copy = new GeckoSessionSettings();
            copy.userAgentMode = value.userAgentMode;
            copy.viewportMode = value.viewportMode;
            copy.allowJavascript = value.allowJavascript;
            copy.suspendMediaWhenInactive = value.suspendMediaWhenInactive;
            copy.usePrivateMode = value.usePrivateMode;
            copy.useTrackingProtection = value.useTrackingProtection;
            copy.contextId = value.contextId;
            return copy;
        }
    }
}
