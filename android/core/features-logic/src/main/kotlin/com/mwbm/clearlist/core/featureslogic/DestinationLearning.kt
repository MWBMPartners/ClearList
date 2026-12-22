package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

// What the person usually does with a kind of item (V2 brief §5): iOS UtilitiesDestinationLearning.swift, on
// ios/ClearlistTests/DestinationVectors.json. After THRESHOLD consistent choices in a row a destination is suggested
// first; it never files anything. The state stays on the device. Days are counted from 1970-01-01. Pure.

public data class DestinationLearningState(
    /** Least recently used first. */
    val entries: List<Entry> = emptyList(),
) {
    public data class Event(
        /** null: a break in the run (an undo, or a choice there is nothing to learn from). */
        val choice: Destination?,
        val day: Int,
    )

    public data class Entry(
        val key: String,
        val events: List<Event>,
    )

    /** The JSON to keep on the device, shaped as iOS's `Codable` writes it. */
    public fun encode(): String =
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "entries" to
                    JsonArray(
                        entries.map { entry ->
                            JsonObject(
                                mapOf(
                                    "key" to JsonPrimitive(entry.key),
                                    "events" to JsonArray(entry.events.map(::event)),
                                ),
                            )
                        },
                    ),
            ),
        ).toString()

    private fun event(event: Event): JsonObject {
        val out = mutableMapOf<String, JsonElement>("day" to JsonPrimitive(event.day))
        event.choice?.let { choice ->
            val fields = mutableMapOf<String, JsonElement>("calendar" to JsonPrimitive(choice.calendar))
            choice.kind?.let { fields["kind"] = JsonPrimitive(it) }
            choice.id?.let { fields["id"] = JsonPrimitive(it) }
            out["choice"] = JsonObject(fields)
        }
        return JsonObject(out)
    }

    public companion object {
        private const val VERSION = 1

        /** What [encode] wrote; anything unreadable or of another version is an empty state. */
        public fun decode(text: String): DestinationLearningState {
            val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            if (root == null || (root["version"] as? JsonPrimitive)?.intOrNull != VERSION) return DestinationLearningState()
            return DestinationLearningState(
                objects(root["entries"]).mapNotNull { entry ->
                    val key = string(entry["key"]) ?: return@mapNotNull null
                    Entry(
                        key,
                        objects(entry["events"]).mapNotNull { event ->
                            val day = (event["day"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                            val choice =
                                (event["choice"] as? JsonObject)?.let {
                                    val calendar = (it["calendar"] as? JsonPrimitive)?.booleanOrNull ?: return@let null
                                    Destination(calendar, string(it["kind"]), string(it["id"]))
                                }
                            Event(choice, day)
                        },
                    )
                },
            )
        }

        private fun objects(element: JsonElement?): List<JsonObject> = (element as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

        private fun string(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}

public data class DestinationRule(
    val key: String,
    /** What it was learned under: sender or type; what or concept ([MeaningLearning]). */
    val by: String,
    val choice: Destination,
    val count: Int,
)

public object DestinationLearning {
    public const val THRESHOLD: Int = 3
    public const val WINDOW_DAYS: Int = 180
    private const val MAX_ENTRIES = 100
    private const val MAX_EVENTS = 5

    /** What a choice is remembered under, most specific first. "Not sure" alone says nothing about the next one. */
    public fun keys(
        type: String,
        sender: String?,
    ): List<String> {
        val kind = DestinationItemType.of(type)
        val from = DestinationSuggest.words(sender).joinToString(" ")
        return listOfNotNull(
            if (from.isEmpty()) null else "sender:${kind.raw}:$from",
            if (kind == DestinationItemType.NOT_SURE) null else "type:${kind.raw}",
        )
    }

    /** The person saved an item of this type and sender to [choice]. */
    public fun record(
        state: DestinationLearningState,
        type: String,
        sender: String?,
        choice: Destination,
        today: Int,
    ): DestinationLearningState = record(state, keys(type, sender), choice, today, MAX_ENTRIES)

    /** Under any keys ([MeaningLearning] has its own). */
    internal fun record(
        state: DestinationLearningState,
        keys: List<String>,
        choice: Destination,
        today: Int,
        maxEntries: Int,
    ): DestinationLearningState {
        // A new trip is a different trip each time.
        val repeatable = if (choice.kind == null) choice.calendar else choice.kind != "newTrip" && choice.id != null
        var entries = state.entries
        for (key in keys) {
            val old = entries.firstOrNull { it.key == key }?.events.orEmpty()
            val events =
                old.filter { it.day >= today - WINDOW_DAYS } +
                    DestinationLearningState.Event(if (repeatable) choice else null, today)
            entries = entries.filter { it.key != key } + DestinationLearningState.Entry(key, events.takeLast(MAX_EVENTS))
        }
        return DestinationLearningState(entries.takeLast(maxEntries))
    }

    /** The person took back a save to [choice]: its latest record becomes a break. */
    public fun undo(
        state: DestinationLearningState,
        type: String,
        sender: String?,
        choice: Destination,
    ): DestinationLearningState = undo(state, keys(type, sender), choice)

    internal fun undo(
        state: DestinationLearningState,
        keys: List<String>,
        choice: Destination,
    ): DestinationLearningState =
        DestinationLearningState(
            state.entries.map { entry ->
                val last = entry.events.indexOfLast { it.choice == choice }
                if (entry.key !in keys || last < 0) {
                    entry
                } else {
                    entry.copy(events = entry.events.mapIndexed { i, e -> if (i == last) e.copy(choice = null) else e })
                }
            },
        )

    /** The person moved a saved item from one destination to another. */
    public fun correct(
        state: DestinationLearningState,
        type: String,
        sender: String?,
        from: Destination,
        to: Destination,
        today: Int,
    ): DestinationLearningState = record(undo(state, type, sender, from), type, sender, to, today)

    /** The rule in force under [key]: the last [THRESHOLD] unexpired events agree. */
    public fun rule(
        state: DestinationLearningState,
        key: String,
        today: Int,
    ): DestinationRule? {
        val entry = state.entries.firstOrNull { it.key == key } ?: return null
        // Compared this way round, a damaged day can't overflow.
        val live = entry.events.filter { it.day >= today - WINDOW_DAYS }
        val choice = live.lastOrNull()?.choice ?: return null
        val count = live.asReversed().takeWhile { it.choice == choice }.size
        if (count < THRESHOLD) return null
        return DestinationRule(key, key.substringBefore(':'), choice, count)
    }

    /** Every rule in force, for the screen that shows and resets them: the most recently used first. */
    public fun rules(
        state: DestinationLearningState,
        today: Int,
    ): List<DestinationRule> = state.entries.asReversed().mapNotNull { rule(state, it.key, today) }

    /** Forgets one rule and its choices. `DestinationLearningState()` forgets all of them. */
    public fun reset(
        state: DestinationLearningState,
        key: String,
    ): DestinationLearningState = DestinationLearningState(state.entries.filter { it.key != key })

    /**
     * Drops choices whose target is gone, archived or read-only. Pass every container the person has: one that is only
     * not loaded yet would be forgotten.
     */
    public fun prune(
        state: DestinationLearningState,
        containers: List<DestinationContainer>,
    ): DestinationLearningState {
        val usable = DestinationSuggest.eligible(containers).map { it.id }.toSet()
        return DestinationLearningState(
            state.entries
                .map { entry ->
                    entry.copy(
                        events =
                            entry.events.map { event ->
                                val id = event.choice?.id
                                if (id != null && id !in usable) event.copy(choice = null) else event
                            },
                    )
                }.filter { entry -> entry.events.any { it.choice != null } },
        )
    }
}
