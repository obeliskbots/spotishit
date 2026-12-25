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

package com.music.spotui.data.cache

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.music.spotui.data.api.HomeCache
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Small lists of the signed-in account that are shown before the service answers, one file per
 * list: the playlists offered by the save sheet, the Library's folders and the genres of Liked Songs.
 *
 * Each file records the account it was written for and is ignored for any other, so a list is never
 * shown to someone else. The files are removed on sign-out ([clear]).
 */
internal object AccountLists {
    private const val TAG = "SpotishitLists"
    private const val FOLDER = "account-lists"

    /** Returns the list [name] stored for the signed-in account, or null. */
    fun read(context: Context, name: String): JSONObject? = runCatching {
        val file = file(context, name)
        if (!file.exists()) return null
        val value = JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
        value.takeIf { it.optString("account") == account(context) }
    }.onFailure { Log.w(TAG, "reading $name failed: ${it.message}") }.getOrNull()

    /** Stores [value] as the list [name] of the account read in [scope], while it is signed in. */
    fun write(context: Context, scope: HomeCache.Scope, name: String, value: JSONObject) {
        if (scope.owner.isBlank() || HomeCache.scope(context) != scope) return
        runCatching {
            value.put("account", hash(scope.owner))
            val target = file(context, name).also { it.parentFile?.mkdirs() }
            val out = AtomicFile(target)
            val stream = out.startWrite()
            try {
                stream.write(value.toString().toByteArray())
                out.finishWrite(stream)
            } catch (error: Throwable) {
                out.failWrite(stream)
                throw error
            }
        }.onFailure { Log.w(TAG, "storing $name failed: ${it.message}") }
    }

    /** Removes every stored list, on sign-out. */
    @JvmStatic
    fun clear(context: Context) {
        File(context.applicationContext.filesDir, FOLDER).deleteRecursively()
    }

    private fun file(context: Context, name: String) = File(File(context.applicationContext.filesDir, FOLDER), "$name.json")

    private fun account(context: Context): String = hash(HomeCache.scope(context).owner)

    private fun hash(owner: String): String =
        MessageDigest.getInstance("SHA-1").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
}
