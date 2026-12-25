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

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Reads one field of an answer. A field that is missing, null or of another kind gives null.

internal fun JsonObject.obj(key: String): JsonObject? =
    try {
        this[key]?.takeIf { it !is JsonNull }?.jsonObject
    } catch (_: Exception) {
        null
    }

internal fun JsonObject.str(key: String): String? =
    try {
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
    } catch (_: Exception) {
        null
    }

internal fun JsonObject.int(key: String): Int? =
    try {
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull
    } catch (_: Exception) {
        null
    }

internal fun JsonObject.bool(key: String): Boolean? =
    try {
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull
    } catch (_: Exception) {
        null
    }

/**
 * The objects in the list [key]. An entry that is null or of another kind is left out, so that one
 * entry that Spotify could not fill in does not cost the whole answer.
 */
internal fun JsonObject.objects(key: String): List<JsonObject> = arr(key).orEmpty().filterIsInstance<JsonObject>()

internal fun JsonObject.arr(key: String): JsonArray? =
    try {
        this[key]?.takeIf { it !is JsonNull }?.jsonArray
    } catch (_: Exception) {
        null
    }
