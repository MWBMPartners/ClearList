package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.math.BigDecimal
import java.util.UUID

/**
 * The AI trip tests' fixtures (iOS `TripAITests` helpers, ClearlistTests/TripAITests.swift): the §3.22 state as the server prints
 * it (every key present), a run, a suggestion, and JSON built from plain Kotlin values and compared as parsed values.
 */
public object TripAiFixtures {
    public val tripId: UUID = UUID.fromString("00000000-0000-4000-a000-000000000001")
    public val stopId: UUID = UUID.fromString("00000000-0000-4000-a000-000000000002")
    public val meId: UUID = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    public val draftId: UUID = UUID.fromString("00000000-0000-4000-c000-000000000001")
    public val runId: UUID = UUID.fromString("00000000-0000-4000-d000-000000000001")
    public val adminId: UUID = UUID.fromString("00000000-0000-4000-8000-0000000000bb")

    public fun lower(id: UUID): String = id.toString().lowercase()

    /** JSON from plain values: null, strings, numbers, booleans, lists, maps and [JsonElement]s. */
    public fun json(value: Any?): JsonElement =
        when (value) {
            null -> JsonNull
            is JsonElement -> value
            is String -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is UUID -> JsonPrimitive(lower(value))
            is List<*> -> JsonArray(value.map(::json))
            is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k as String to json(v) })
            else -> error("not JSON: $value")
        }

    public fun obj(vararg pairs: Pair<String, Any?>): JsonObject = json(mapOf(*pairs)) as JsonObject

    public fun parse(text: String): JsonElement = Json.parseToJsonElement(text)

    /** JSON compared as parsed values (numbers by value), never as text. */
    public fun sameJson(
        a: JsonElement,
        b: JsonElement,
    ): Boolean =
        when {
            a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { sameJson(a.getValue(it), b.getValue(it)) }
            a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
            a is JsonPrimitive && b is JsonPrimitive && a !is JsonNull && b !is JsonNull && !a.isString && !b.isString ->
                if (a.booleanOrNull != null || b.booleanOrNull != null) {
                    a.booleanOrNull == b.booleanOrNull
                } else {
                    BigDecimal(a.content).compareTo(BigDecimal(b.content)) == 0
                }
            else -> a == b
        }

    public fun exampleRun(
        status: String = "ready",
        stage: String? = null,
        mine: Boolean = true,
    ): JsonObject =
        obj(
            "id" to lower(runId),
            "status" to status,
            "stage" to stage,
            "mine" to mine,
            "requestedBy" to lower(meId),
            "scope" to mapOf("listIds" to listOf(lower(stopId)), "days" to listOf("2027-03-01")),
            "error" to null,
            "consentExpiresAt" to if (mine) "2026-12-16T12:30:00Z" else null,
            "createdAt" to "2026-12-16T11:59:00Z",
            "updatedAt" to "2026-12-16T11:59:30Z",
        )

    public fun exampleSuggestion(
        id: UUID = draftId,
        status: String = "suggested",
        timed: Boolean = true,
        pollOpen: Boolean = false,
        acceptedItem: UUID? = null,
        name: String = "Musée d'Orsay",
    ): JsonObject =
        obj(
            "id" to lower(id),
            "revision" to 1,
            "listId" to lower(stopId),
            "name" to name,
            "category" to "culture",
            "dayDate" to "2027-03-01",
            "startAt" to if (timed) "2027-03-01T09:00:00Z" else null,
            "endAt" to if (timed) "2027-03-01T11:00:00Z" else null,
            "zone" to "Europe/Paris",
            "place" to
                mapOf(
                    "name" to "Musée d'Orsay",
                    "address" to "1 Rue de la Légion d'Honneur, Paris",
                    "lat" to 48.86,
                    "lng" to 2.3266,
                    "tz" to "Europe/Paris",
                    "mapsId" to "I1234",
                ),
            "reason" to "Impressionist masterpieces",
            "travelMinutes" to 12,
            "travelMode" to "walk",
            "transport" to "walk",
            "routeSource" to "apple",
            "routeCheckedAt" to "2027-02-27T10:00:00Z",
            "validation" to "current",
            "status" to status,
            "pollOpen" to pollOpen,
            "pollRevisedAt" to null,
            "interested" to 2,
            "notInterested" to 1,
            "myVote" to "yes",
            "acceptedItemId" to acceptedItem?.let(::lower),
            "decidedBy" to null,
            "decidedAt" to null,
            "createdAt" to "2027-02-27T10:00:00Z",
        )

    /** The §3.22 state with a run and a suggestion, as the server prints it (every key present). */
    public fun exampleState(
        mode: String = "shared",
        suggestions: List<JsonObject>? = null,
        run: JsonObject? = exampleRun(),
        serverTime: String = "2026-12-16T12:00:00Z",
        trip: UUID = tripId,
    ): JsonObject =
        obj(
            "tripId" to lower(trip),
            "mode" to mode,
            "available" to true,
            "policyVersion" to 1,
            "isOwner" to false,
            "canManage" to true,
            "ownerId" to lower(meId),
            "adminIds" to listOf(lower(adminId)),
            "memberCount" to 4,
            "consent" to mapOf("always" to false, "grantedAt" to null),
            "run" to run,
            "suggestions" to (suggestions ?: listOf(exampleSuggestion())),
            "serverTime" to serverTime,
        )

    /** What the zero uuid answers: a local trip with nothing in it. */
    public fun emptyLocalState(trip: UUID = tripId): JsonObject =
        exampleState(mode = "local", suggestions = emptyList(), trip = trip).with("run" to null)

    /** This object with [pairs] set (a value of null sets JSON null). */
    public fun JsonObject.with(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(toMap() + pairs.map { (k, v) -> k to json(v) })

    /** This object without [keys]. */
    public fun JsonObject.without(vararg keys: String): JsonObject = JsonObject(toMap() - keys.toSet())
}
