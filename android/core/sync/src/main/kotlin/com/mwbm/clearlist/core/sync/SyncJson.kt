package com.mwbm.clearlist.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The JSON settings for server rows: tolerant of new columns, strict about numbers. */
public val SyncJson: Json =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = true
        // NaN and infinity must fail as an encoding error, never reach the server (iOS RequestBodyEncodingTests).
        allowSpecialFloatingPointValues = false
    }

/** [text] as a JSON object; null when it is no JSON, or JSON but no object. */
public fun jsonObjectOf(text: String): JsonObject? =
    try {
        SyncJson.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    }

/** A JSON string's text; null for anything else: a number or a boolean isn't read as its text, as Swift's `as? String` doesn't. */
public fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The string at [key] ([string]). */
public fun JsonObject?.string(key: String): String? = this?.get(key).string()
