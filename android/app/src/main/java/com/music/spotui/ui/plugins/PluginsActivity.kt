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
package com.music.spotui.ui.plugins

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.music.spotui.MainActivity
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.extensionDetailRoute

/**
 * Thin launcher for legacy intents that forwards to the Extensions route inside [MainActivity].
 */
class PluginsActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rawRoute = intent?.getStringExtra(EXTRA_ROUTE) ?: ROUTE_INSTALLED
        val targetRoute = when {
            rawRoute == ROUTE_ORDER -> "${Routes.Extensions.route}?order=true"
            rawRoute.startsWith("$ROUTE_INSTALLED/") -> {
                val id = rawRoute.removePrefix("$ROUTE_INSTALLED/").substringBefore("/")
                extensionDetailRoute(id)
            }
            else -> Routes.Extensions.route
        }
        val forward = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_EXTENSIONS_ROUTE, targetRoute)
        startActivity(forward)
        finish()
    }

    companion object {
        /** Intent extra naming the route to open first. */
        const val EXTRA_ROUTE = "com.music.spotui.plugins.ROUTE"

        /** The Extensions hub route. */
        const val ROUTE_INSTALLED = "plugins"

        /** The playback and download order sheet route. */
        const val ROUTE_ORDER = "plugins/order"

        /** Opens the Extensions screens at [route]. */
        @JvmStatic
        @JvmOverloads
        fun open(context: Context, route: String = ROUTE_INSTALLED) {
            val intent = Intent(context, PluginsActivity::class.java)
                .putExtra(EXTRA_ROUTE, route)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        /** Opens the detail page of the extension with [pluginId]. */
        @JvmStatic
        fun openPlugin(context: Context, pluginId: String) {
            open(context, "$ROUTE_INSTALLED/$pluginId")
        }
    }
}
