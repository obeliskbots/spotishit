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

package android.webkit;

/** An error of a page that a test makes. It stands in Android's package because the SDK keeps the constructor to that package. */
public final class GivenWebResourceError extends WebResourceError {
    private final int code;

    public GivenWebResourceError(int code) {
        this.code = code;
    }

    @Override
    public int getErrorCode() {
        return code;
    }

    @Override
    public CharSequence getDescription() {
        return "";
    }
}
