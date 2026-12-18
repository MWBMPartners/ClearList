package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

fun obj(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(pairs.toMap())

fun text(value: String): JsonElement = JsonPrimitive(value)

fun number(value: Number): JsonElement = JsonPrimitive(value)

fun flag(value: Boolean): JsonElement = JsonPrimitive(value)

fun array(vararg items: JsonElement): JsonArray = JsonArray(items.toList())

fun action(
    kind: String,
    payload: JsonElement,
    state: String = "proposed",
    question: JsonElement? = null,
    id: UUID = UUID.randomUUID(),
    version: Int = 1,
): InboxActionRow =
    InboxActionRow(
        id = id.toString(),
        importId = UUID.randomUUID().toString(),
        ordinal = 0,
        kind = kind,
        payload = payload,
        question = question,
        state = state,
        version = version,
    )

fun row(
    status: InboxStatus? = null,
    server: String? = null,
    actions: List<InboxActionRow> = emptyList(),
    importId: String? = UUID.randomUUID().toString(),
    id: String = UUID.randomUUID().toString(),
    title: String? = null,
    capturedAt: String? = null,
): InboxRow =
    InboxRow(
        id = id,
        importId = importId,
        kind = "url",
        channel = "ios_safari",
        serverStatus = server,
        status = status,
        actions = actions,
        title = title,
        capturedAt = capturedAt,
    )

val receiptPayload: JsonObject =
    obj(
        "new_ids" to
            obj("receipt" to text("22222222-0000-4000-8000-000000000002"), "items" to array(text("22222222-0000-4000-8000-000000000003"))),
        "merchant" to text("Corner Shop"),
        "purchased_on" to text("2026-12-01"),
        "currency" to text("GBP"),
        "total_minor" to number(350),
        "items" to array(obj("name" to text("Milk"), "total_minor" to number(350))),
    )

val tripPayload: JsonObject =
    obj(
        "new_ids" to obj("plans" to array(text("33333333-0000-4000-8000-000000000001"))),
        "plans" to
            array(
                obj(
                    "kind" to text("hotel"),
                    "title" to text("The Zetter"),
                    "place" to text("London"),
                    "start_date" to text("2026-12-20"),
                    "reference" to text("ABC123"),
                ),
            ),
    )

val whichTrip: JsonObject =
    obj(
        "kind" to text("which_trip"),
        "prompt" to text("Which trip?"),
        "allow_new" to flag(true),
        "options" to array(),
    )

fun <T : Any> assertNotNull(value: T?): T = checkNotNull(value) { "expected a value, was null" }

inline fun <reified E : Throwable> assertFailsWith(block: () -> Unit): E {
    try {
        block()
    } catch (e: Throwable) {
        if (e is E) return e
        throw e
    }
    error("expected ${E::class.simpleName}")
}
