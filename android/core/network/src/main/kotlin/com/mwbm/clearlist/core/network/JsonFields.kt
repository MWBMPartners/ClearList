package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The string at [key]; null when there's none, it's JSON `null`, or it's another kind of value (a number or a boolean
 * isn't read as its text, as Swift's `as? String` doesn't).
 */
internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
