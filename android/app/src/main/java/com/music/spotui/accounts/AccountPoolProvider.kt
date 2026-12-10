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
package com.music.spotui.accounts

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/**
 * Receives the session captured by [AccountSignInActivity], which runs in its own process, and
 * hands it to [SpotifyAccountPool] in the main process. Only this application may call it, and
 * only with a ticket the main process issued for that sign-in.
 */
class AccountPoolProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Private account session")
        val context = context ?: return Bundle()
        val input = extras ?: Bundle()
        return Bundle().apply {
            when (method) {
                METHOD_ADD -> {
                    val outcome = SpotifyAccountPool.completeSignIn(
                        context,
                        ticket = input.getString(EXTRA_TICKET).orEmpty(),
                        spDc = input.getString(EXTRA_SP_DC).orEmpty(),
                        spKey = input.getString(EXTRA_SP_KEY).orEmpty(),
                    )
                    putBoolean(RESULT_OK, outcome.message == null)
                    putString(RESULT_MESSAGE, outcome.message)
                    putString(RESULT_NAME, outcome.name)
                    putInt(RESULT_COUNT, outcome.count)
                }
                else -> putBoolean(RESULT_OK, false)
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, where: String?, args: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        val URI: Uri = Uri.parse("content://com.music.spotishit.accountpool")
        const val METHOD_ADD = "add"
        const val EXTRA_TICKET = "ticket"
        const val EXTRA_SP_DC = "sp_dc"
        const val EXTRA_SP_KEY = "sp_key"
        const val RESULT_OK = "ok"
        const val RESULT_MESSAGE = "message"
        const val RESULT_NAME = "name"
        const val RESULT_COUNT = "count"
    }
}
