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

/** Runtime settings for the compatibility layer.
 */
public final class GeckoRuntimeSettings extends RuntimeSettings {
    final String[] locales;
    final String configFilePath;
    final boolean remoteDebugging;

    private GeckoRuntimeSettings(String[] locales, String configFilePath, boolean remoteDebugging) {
        this.locales = locales;
        this.configFilePath = configFilePath;
        this.remoteDebugging = remoteDebugging;
    }

    public static final class Builder {
        private String[] locales = new String[0];
        private String configFilePath;
        private boolean remoteDebugging;

        public Builder() {
        }

        public Builder locales(String[] value) {
            locales = value == null ? new String[0] : value;
            return this;
        }

        public Builder configFilePath(String value) {
            configFilePath = value;
            return this;
        }

        public Builder remoteDebuggingEnabled(boolean value) {
            remoteDebugging = value;
            return this;
        }

        public RuntimeSettings build() {
            return new GeckoRuntimeSettings(locales, configFilePath, remoteDebugging);
        }
    }
}
