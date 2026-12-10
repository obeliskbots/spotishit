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

import java.util.function.BooleanSupplier;

public final /* synthetic */ class ProtectedSpotify$Attempt$$ExternalSyntheticLambda4 implements BooleanSupplier {
    public final /* synthetic */ ProtectedSpotify.Attempt f$0;

    ProtectedSpotify$Attempt$$ExternalSyntheticLambda4(ProtectedSpotify.Attempt attempt) {
        this.f$0 = attempt;
    }

    @Override
    public final boolean getAsBoolean() {
        return this.f$0.current();
    }
}
