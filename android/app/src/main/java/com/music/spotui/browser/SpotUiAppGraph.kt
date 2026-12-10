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

import android.app.Application
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide browser services.
 *
 * One graph is bound to the application instance. It owns the site-mode store
 * and the currently attached browser host, if any.
 */
internal class SpotUiAppGraph private constructor(
    val application: Application,
) {
    private val browserHostRef = AtomicReference<SpotUiBrowserHost?>()
    val siteModePolicyStore: SiteModePolicyStore = SiteModePolicyStore.from(application)

    /** Attaches [host] as the current browser host. */
    fun bindBrowserHost(host: SpotUiBrowserHost) {
        browserHostRef.set(host)
    }

    /** Detaches [host] when it is still the current browser host. */
    fun unbindBrowserHost(host: SpotUiBrowserHost) {
        browserHostRef.compareAndSet(host, null)
    }

    /** Returns the current browser host, or null. */
    fun browserHost(): SpotUiBrowserHost? = browserHostRef.get()

    companion object {
        private val instanceRef = AtomicReference<SpotUiAppGraph?>()

        /**
         * Returns the graph for [application], creating it on first use.
         *
         * @throws IllegalStateException when another application is already bound
         */
        fun install(application: Application): SpotUiAppGraph {
            val existing = instanceRef.get()
            if (existing != null) {
                check(existing.application === application) {
                    "SpotUiAppGraph cannot be rebound to another application process"
                }
                return existing
            }
            val created = SpotUiAppGraph(application)
            return if (instanceRef.compareAndSet(null, created)) {
                created
            } else {
                checkNotNull(instanceRef.get())
            }
        }

        /** Returns the installed graph, or null before installation. */
        fun current(): SpotUiAppGraph? = instanceRef.get()
    }
}
