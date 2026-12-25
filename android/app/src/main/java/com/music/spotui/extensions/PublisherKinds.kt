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
package com.music.spotui.extensions

import com.music.spotui.plugin.host.bundle.PublisherKind
import com.music.spotui.plugin.host.bundle.ResolvedPublisherKind

/** The word an installed bundle's record keeps for the kind of its publisher. */
internal val ExtensionPublisherKind.recorded: String
    get() = when (this) {
        ExtensionPublisherKind.Official -> "official"
        ExtensionPublisherKind.Community -> "community"
        ExtensionPublisherKind.Unverified -> "unverified"
    }

/** The kind the screens show for a publisher of the catalog. */
internal fun PublisherKind.shown(): ExtensionPublisherKind = when (this) {
    PublisherKind.OFFICIAL -> ExtensionPublisherKind.Official
    PublisherKind.COMMUNITY -> ExtensionPublisherKind.Community
}

/** The kind the screens show for the publisher of a bundle that was opened from outside the app. */
internal fun ResolvedPublisherKind.shown(): ExtensionPublisherKind = when (this) {
    ResolvedPublisherKind.OFFICIAL -> ExtensionPublisherKind.Official
    ResolvedPublisherKind.COMMUNITY -> ExtensionPublisherKind.Community
    ResolvedPublisherKind.UNVERIFIED -> ExtensionPublisherKind.Unverified
}
