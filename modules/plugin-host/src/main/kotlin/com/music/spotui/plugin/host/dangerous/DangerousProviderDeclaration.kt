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
package com.music.spotui.plugin.host.dangerous

import com.music.spotui.plugin.host.registry.BuiltInProvider

/** Optional provider declaration implemented by an approved Dangerous Mode entry. */
interface DangerousProviderDeclaration {
    /** Returns this plugin's provider adapter for the capabilities declared in its manifest. */
    fun dangerousProvider(): BuiltInProvider
}
