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

package com.music.spotui.update

/**
 * An error whose [message] is written for the listener, in the language of the app. The message of
 * any other error comes from the system or a library and belongs in the log only.
 */
class ShownError(text: String, cause: Throwable? = null) : IllegalStateException(text, cause)

/** What the screen says about this error: its own text when it has one, [otherwise] if not. */
fun Throwable.shownText(otherwise: String): String = (this as? ShownError)?.message ?: otherwise
