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

package com.music.spotui.browser

/** Resolves the page mode from the most specific configured value. */
object SiteModePolicyResolver {
    /**
     * Returns the first mode that is not [SiteMode.INHERIT] in managed-tab,
     * per-site and global order, or [SiteMode.MOBILE] when all inherit.
     */
    fun resolve(
        managedTabMode: SiteMode = SiteMode.INHERIT,
        perSiteMode: SiteMode = SiteMode.INHERIT,
        globalMode: SiteMode = SiteMode.INHERIT,
    ): SiteMode = sequenceOf(managedTabMode, perSiteMode, globalMode)
        .firstOrNull { it != SiteMode.INHERIT }
        ?: SiteMode.MOBILE
}
