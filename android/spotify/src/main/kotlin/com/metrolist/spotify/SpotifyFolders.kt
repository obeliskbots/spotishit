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

package com.metrolist.spotify

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The account's list of playlists and folders, in library order.
 *
 * The playlist service keeps it as one flat list. A folder is a pair of marker items,
 * `spotify:start-group:<id>:<name>` and `spotify:end-group:<id>`, and everything between them is
 * inside the folder; folders nest the same way.
 */
data class Rootlist(val revision: String, val uris: List<String>)

/** Reads the marker items of a [Rootlist] and builds the changes that create and edit folders. */
object SpotifyFolders {
    private const val START = "spotify:start-group:"
    private const val END = "spotify:end-group:"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** The folder id of a start marker, or null for any other item. */
    fun startId(uri: String): String? =
        if (uri.startsWith(START)) uri.removePrefix(START).substringBefore(':').takeIf { it.isNotBlank() } else null

    /** The folder id of an end marker, or null for any other item. */
    fun endId(uri: String): String? =
        if (uri.startsWith(END)) uri.removePrefix(END).substringBefore(':').takeIf { it.isNotBlank() } else null

    /** The folder name in a start marker. Spaces are written as plus signs, the rest percent-encoded. */
    fun nameOf(startUri: String): String {
        val raw = startUri.removePrefix(START).substringAfter(':', "")
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }

    /** The start marker of the folder [id], with [name] when it is given. */
    fun startUri(id: String, name: String? = null): String =
        if (name == null) START + id else START + id + ":" + encode(name)

    /** The end marker of the folder [id]. */
    fun endUri(id: String): String = END + id

    // The web player's encoding: runs of white space become one plus sign, and the characters that
    // encodeURIComponent leaves alone stay as they are.
    private fun encode(name: String): String =
        java.net.URLEncoder.encode(name.replace(Regex("\\s+"), " "), "UTF-8")
            .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~")

    /** A new folder id: eight random bytes in hexadecimal. */
    fun newId(): String {
        val bytes = ByteArray(8).also { java.security.SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Reads a rootlist answer. Null when it carries no revision. */
    fun parse(text: String): Rootlist? {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val revision = (root["revision"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val items = (root["contents"] as? JsonObject)?.get("items") as? JsonArray
        // Folders are moved and deleted by position, so an item without an address keeps its place.
        return Rootlist(revision, items.orEmpty().map { ((it as? JsonObject)?.get("uri") as? JsonPrimitive)?.contentOrNull.orEmpty() })
    }

    /** The operations that create the folder [id] at the top of the list and move [inside] into it. */
    fun create(id: String, name: String, inside: List<String>, now: Long): List<JsonObject> = buildList {
        add(
            op(2, "add") {
                put("addFirst", true)
                putJsonArray("items") {
                    add(item(startUri(id, name), now))
                    add(item(endUri(id), now))
                }
            },
        )
        if (inside.isNotEmpty()) add(moveInto(id, inside))
    }

    /** The operation that puts the playlist [uri] at the top of the list. */
    fun add(uri: String, now: Long): JsonObject = op(2, "add") {
        put("addFirst", true)
        putJsonArray("items") { add(item(uri, now)) }
    }

    /** The operation that moves the playlists [uris] to the start of the folder [id]. */
    fun moveInto(id: String, uris: List<String>): JsonObject = op(4, "mov") {
        putJsonArray("items") { uris.forEach { add(reference(it)) } }
        put("addAfterItem", reference(startUri(id)))
    }

    /** The operation that moves the playlists [uris] out of every folder, to the top of the list. */
    fun moveOut(uris: List<String>): JsonObject = op(4, "mov") {
        putJsonArray("items") { uris.forEach { add(reference(it)) } }
        put("addFirst", true)
    }

    /**
     * The operations that rename the folder [id]. A marker cannot be edited, so it is replaced: a
     * temporary marker takes the old one's place while the renamed one is put in.
     */
    fun rename(id: String, name: String, temporary: String, now: Long): List<JsonObject> {
        val old = startUri(id)
        val passing = startUri(temporary, name)
        return listOf(
            op(2, "add") {
                put("addBeforeItem", reference(old))
                putJsonArray("items") { add(item(passing, now)) }
            },
            remove(listOf(old)),
            op(2, "add") {
                put("addBeforeItem", reference(startUri(temporary)))
                putJsonArray("items") { add(item(startUri(id, name), now)) }
            },
            remove(listOf(passing)),
        )
    }

    /** The operation that removes items by their address. */
    fun remove(uris: List<String>): JsonObject = op(3, "rem") {
        put("itemsAsKey", true)
        putJsonArray("items") { uris.forEach { uri -> add(buildJsonObject { put("uri", uri) }) } }
    }

    /** The operation that removes [length] items from [from]; it needs the revision it was read at. */
    fun removeRange(from: Int, length: Int): JsonObject = op(3, "rem") {
        put("fromIndex", from)
        put("length", length)
        putJsonArray("items") {}
    }

    /** The operation that moves [length] items from [from] to before [to], both in the list as read. */
    fun moveRange(from: Int, to: Int, length: Int): JsonObject = op(4, "mov") {
        put("fromIndex", from)
        put("toIndex", to)
        put("length", length)
        putJsonArray("items") {}
    }

    /** The first and last position of the folder [id] in [uris], markers included, or null. */
    fun range(uris: List<String>, id: String): IntRange? {
        val from = uris.indexOfFirst { startId(it) == id }
        val to = uris.indexOfFirst { endId(it) == id }
        return if (from < 0 || to < from) null else from..to
    }

    /** The request body for [ops], based on [revision] when they name positions. */
    fun changes(ops: List<JsonObject>, revision: String? = null): JsonObject = buildJsonObject {
        if (revision != null) put("baseRevision", revision)
        putJsonArray("deltas") {
            add(
                buildJsonObject {
                    putJsonArray("ops") { ops.forEach { add(it) } }
                    putJsonObject("info") { putJsonObject("source") { put("client", 5) } }
                },
            )
        }
        put("wantResultingRevisions", false)
        put("wantSyncResult", false)
        putJsonArray("nonces") {}
    }

    private fun op(kind: Int, name: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject {
            put("kind", kind)
            putJsonObject(name, body)
        }

    private fun item(uri: String, now: Long): JsonObject = buildJsonObject {
        put("uri", uri)
        putJsonObject("attributes") {
            put("timestamp", now.toString())
            putJsonArray("formatAttributes") {}
            putJsonArray("availableSignals") {}
        }
    }

    private fun reference(uri: String): JsonObject = buildJsonObject {
        put("uri", uri)
        putJsonObject("attributes") {
            putJsonArray("formatAttributes") {}
            putJsonArray("availableSignals") {}
        }
    }
}
