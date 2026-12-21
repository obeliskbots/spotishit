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

import com.music.spotui.plugin.host.bundle.ExtensionSetup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Installed extensions that cannot work until the listener does something, such as adding an API
 * key, signing in or running a browser check. Switched-off extensions count too, so a problem is
 * not forgotten by turning the extension off.
 *
 * The app shell feeds [update] with the store's installed listings. The Home avatar and the
 * Extensions entry show a dot while [dotIssues] is not empty, and the Installed tab lists every
 * issue first. The listener can turn the dots off for every extension ([setDotsEnabled]); the
 * Installed tab still lists the issues. Temporary conditions the listener cannot change, such as
 * a rate-limit cooldown, are not issues.
 */
object ExtensionIssues {
    /** What resolves an issue; the screens turn it into a button. */
    enum class Fix {
        /** Paste a key or token into the extension's settings. */
        ADD_KEY,
        /** Sign in to the extension's service. */
        SIGN_IN,
        /** Run the extension's browser check again. */
        RUN_CHECK,
        /** Follow the setup steps on the extension's page. */
        SET_UP,
        /** Open the extension's page (update, reinstall or read the error). */
        OPEN,
    }

    /** One extension that needs the listener, with the problem in plain words and its [fix]. */
    data class Issue(val id: String, val name: String, val problem: String, val fix: Fix)

    private const val PREFS = "extension_issues"
    /** Per-extension hidden dots, no longer offered; the stored value is removed by [load]. */
    private const val KEY_HIDDEN = "hidden_dots"
    private const val KEY_DOTS_OFF = "dots_off"

    private val state = MutableStateFlow<List<Issue>>(emptyList())

    /** The last listings [update] read, so the issues can be recomputed when [quietChecks] change. */
    @Volatile private var lastInstalled: List<ExtensionListing> = emptyList()

    /**
     * Extensions whose browser check the app is running out of sight ([AutomaticChecks]). Their
     * "Run check" problem is not shown while it runs: most checks finish without the listener.
     */
    private val quietNow = MutableStateFlow<Set<String>>(emptySet())

    /** The extensions whose browser check runs out of sight now; screens pass it to [shown]. */
    val quietChecks: StateFlow<Set<String>> = quietNow.asStateFlow()
    private val dots = MutableStateFlow<List<Issue>>(emptyList())
    private val dotsOn = MutableStateFlow(true)

    /** False when the listener turned the yellow dots off for every extension problem. */
    val dotsEnabled: StateFlow<Boolean> = dotsOn.asStateFlow()

    /** The current issues, in the store's order. */
    val issues: StateFlow<List<Issue>> = state.asStateFlow()

    /** The issues that show the yellow dot: [issues] while the dots are on, else none. */
    val dotIssues: StateFlow<List<Issue>> = dots.asStateFlow()

    /** Reads the dots switch; called once by the app shell before the first [update]. */
    fun load(context: android.content.Context) {
        val prefs = context.getSharedPreferences(PREFS, 0)
        if (prefs.contains(KEY_HIDDEN)) prefs.edit().remove(KEY_HIDDEN).apply()
        dotsOn.value = !prefs.getBoolean(KEY_DOTS_OFF, false)
        refreshDots()
    }

    /** Turns the yellow dots for extension problems on or off for every extension; stored. */
    fun setDotsEnabled(context: android.content.Context, on: Boolean) {
        dotsOn.value = on
        context.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_DOTS_OFF, !on).apply()
        refreshDots()
    }

    /** Recomputes [issues] from the store's installed listings. */
    fun update(installed: List<ExtensionListing>) {
        lastInstalled = installed
        val quiet = quietNow.value
        val next = installed.mapNotNull { shown(it, quiet) }
        if (next != state.value) state.value = next
        refreshDots()
    }

    /** Sets the extensions whose browser check runs out of sight now; see [quietChecks]. */
    fun setQuietChecks(ids: Set<String>) {
        if (ids == quietNow.value) return
        quietNow.value = ids
        update(lastInstalled)
    }

    /**
     * The issue [listing] shows the listener: [of], except a "Run check" problem while that
     * extension's check runs out of sight ([quiet], from [quietChecks]).
     */
    fun shown(listing: ExtensionListing, quiet: Set<String>): Issue? =
        of(listing)?.takeUnless { it.fix == Fix.RUN_CHECK && listing.id in quiet }

    private fun refreshDots() {
        val next = if (!dotsOn.value) emptyList() else state.value
        if (next != dots.value) dots.value = next
    }

    /** The issue [listing] has, or null when it works or is not installed. */
    fun of(listing: ExtensionListing): Issue? {
        val phase = listing.phase
        if (phase is ExtensionPhase.NotInstalled || phase is ExtensionPhase.Installing || phase is ExtensionPhase.Updating) {
            return null
        }
        val status = listing.statusText?.takeIf { it.isNotBlank() }
        val fix = when {
            phase is ExtensionPhase.Broken -> return Issue(listing.id, listing.name, phase.message.ifBlank { "Couldn't start" }, Fix.OPEN)
            listing.account is ExtensionAccount.SignedOut -> Fix.SIGN_IN
            listing.setupNeeded -> when (listing.setup?.kind) {
                ExtensionSetup.Kind.API_KEY -> Fix.ADD_KEY
                ExtensionSetup.Kind.ACCOUNT -> Fix.SIGN_IN
                else -> Fix.SET_UP
            }
            listing.needsAction -> if (listing.browserCheck) Fix.RUN_CHECK else Fix.OPEN
            else -> return null
        }
        // "Ready" and "Off" say nothing about the problem, so the missing piece is named instead.
        val problem = status?.takeIf { it != "Ready" && it != "Off" } ?: when (fix) {
            Fix.ADD_KEY -> "API key needed"
            Fix.SIGN_IN -> "Sign in needed"
            Fix.RUN_CHECK -> "Browser check needed"
            Fix.SET_UP, Fix.OPEN -> "Setup needed"
        }
        return Issue(listing.id, listing.name, problem, fix)
    }

    /** The label of the button that resolves [fix]. */
    fun actionLabel(fix: Fix): String = when (fix) {
        Fix.ADD_KEY -> "Add key"
        Fix.SIGN_IN -> "Sign in"
        Fix.RUN_CHECK -> "Run check"
        Fix.SET_UP -> "Set up"
        Fix.OPEN -> "Open"
    }
}
