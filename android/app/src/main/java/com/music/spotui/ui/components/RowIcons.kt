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

package com.music.spotui.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import java.util.IdentityHashMap

/**
 * Painters of the small icons that every row of a list repeats, such as its heart and its dots.
 *
 * A vector painter draws its shape into a picture of its own and shows that picture afterwards. With
 * a painter per row, the same heart is drawn and handed to the graphics unit again for every row that
 * scrolls in. The rows of a list share one painter instead. The picture has the size it is shown at,
 * so an icon is taken from here only where all rows show it at the same size; the colour may differ.
 */
private object RowIcons {
    class Kept(val density: Float, val painter: Painter)

    val images = IdentityHashMap<ImageVector, Kept>()
    val drawables = HashMap<Int, Kept>()
}

/** The painter of [image] that the rows of all lists share; see [RowIcons]. */
@Composable
internal fun rowIcon(image: ImageVector): Painter {
    val density = LocalDensity.current.density
    RowIcons.images[image]?.let { if (it.density == density) return it.painter }
    return rememberVectorPainter(image).also { RowIcons.images[image] = RowIcons.Kept(density, it) }
}

/** The painter of the drawable [id] that the rows of all lists share; see [RowIcons]. */
@Composable
internal fun rowIcon(@DrawableRes id: Int): Painter {
    val density = LocalDensity.current.density
    RowIcons.drawables[id]?.let { if (it.density == density) return it.painter }
    return painterResource(id).also { RowIcons.drawables[id] = RowIcons.Kept(density, it) }
}
