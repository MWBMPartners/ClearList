package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * The cases of a shared vector file and how an answer is held to them (StayLogicCheck.swift reads them the same way):
 * an expected object lists only the keys it checks (null: the key is absent), an array gives every element in order.
 */
internal object VectorCases {
    fun read(
        file: String,
        list: String = "cases",
    ): List<JsonObject> =
        root(file)
            .getValue(list)
            .jsonArray
            .map { it.jsonObject }

    fun root(file: String): JsonObject = Json.parseToJsonElement(IosSources.read("ClearlistTests/$file")).jsonObject

    fun differences(
        expected: JsonElement,
        actual: JsonElement?,
        path: String,
    ): List<String> =
        when (expected) {
            is JsonNull -> if (actual == null || actual is JsonNull) emptyList() else listOf("$path: expected nothing, got $actual")
            is JsonObject ->
                if (actual is JsonObject) {
                    expected.flatMap { (key, value) -> differences(value, actual[key], "$path.$key") }
                } else {
                    listOf("$path: expected an object, got $actual")
                }
            is JsonArray ->
                if (actual is JsonArray && actual.size == expected.size) {
                    expected.indices.flatMap { differences(expected[it], actual[it], "$path[$it]") }
                } else {
                    listOf("$path: expected $expected, got $actual")
                }
            is JsonPrimitive -> if (actual == expected) emptyList() else listOf("$path: expected $expected, got $actual")
        }

    fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    fun JsonObject.strings(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.long

    fun JsonObject.flag(key: String): Boolean? = this[key]?.jsonPrimitive?.booleanOrNull

    fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.map { it.jsonObject }.orEmpty()

    /** An object of the values that are there: an absent one is left out, as Swift's encoder leaves it. */
    fun json(vararg pairs: Pair<String, Any?>): JsonObject =
        JsonObject(pairs.filter { it.second != null }.associate { it.first to element(it.second) })

    private fun element(value: Any?): JsonElement =
        when (value) {
            is JsonElement -> value
            is String -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is List<*> -> JsonArray(value.map(::element))
            else -> error("No JSON for $value")
        }
}
