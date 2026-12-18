package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/*
 * The Smart Inbox's action payloads (CONTRACT section 8), read by the device before it applies one (iOS `InboxPayloads`,
 * ServicesInboxApplier.swift; the server's twin is `validateActionPayload` in `_shared/inbox/contract.ts`).
 *
 * - [InboxPayloads.validate] is exactly as strict as contract.ts for the kinds this build applies (S1-L6): the shared action vectors
 *   (`supabase/tests/inbox-contract-vectors.json`) decide, and `InboxContractVectorTest` runs every one. The reconciling kinds and
 *   the S2-09 kinds are refused with [InboxPayloadError.unsupported] set until A-05 adds them.
 * - The readers ([InboxPayloads.trip] and the rest) are what the applier writes from. They keep iOS's tolerance in one place: a
 *   receipt line's count is read as any positive number and cut to a whole number from 1 to 99,999 when it is written, where
 *   `validate` holds it to contract.ts's 1 to 999. The server never approves a payload past that; the device never traps on one.
 */

/** Why a payload isn't valid (iOS `InboxPayloadError`). */
public data class InboxPayloadError(
    val reason: String,
    /** The kind is in CONTRACT section 8 but this build doesn't read it yet (A-05). */
    val unsupported: Boolean = false,
)

/** What CONTRACT section 8 names (contract.ts `ACTION_KINDS`) and this build applies (iOS `InboxActionKind`). */
public enum class InboxActionKind(
    public val raw: String,
) {
    TRIP_ADD_PLANS("trip.add_plans"),
    RECEIPT_CREATE("receipt.create"),
    RECIPE_CREATE("recipe.create"),
    LIST_ADD_LINK("list.add_link"),
    ;

    public companion object {
        public fun fromRaw(raw: String): InboxActionKind? = entries.firstOrNull { it.raw == raw }

        /**
         * The kinds contract.ts has and this build doesn't read yet: the reconciling kinds (`trip.update_plans`, `trip.cancel_plans`,
         * `receipt.refund`) and S2-09's (`expense.create`, `bill.draft_split`, `list.add_items`). A-05 ports them.
         */
        public val unsupportedUntilA05: Set<String> =
            setOf("trip.update_plans", "trip.cancel_plans", "receipt.refund", "expense.create", "bill.draft_split", "list.add_items")
    }
}

public data class InboxTripPlan(
    val kind: String,
    val title: String,
    val startsAt: Instant?,
    val endsAt: Instant?,
    /** The day as the booking prints it (the first 10 characters of `starts_at`). */
    val startsOn: String?,
    val endsOn: String?,
    val startDate: String?,
    val endDate: String?,
    val place: String?,
    val reference: String?,
)

public data class InboxTripPayload(
    val tripId: UUID?,
    val planIds: List<UUID>,
    val newTrip: NewTrip?,
    val plans: List<InboxTripPlan>,
) {
    public data class NewTrip(
        val title: String,
        val destination: String?,
        val startDate: String?,
        val endDate: String?,
    )
}

public data class InboxReceiptPayload(
    val receiptId: UUID,
    val lineIds: List<UUID>,
    val merchant: String,
    val purchasedOn: String,
    val currency: String,
    val totalMinor: Long,
    val lines: List<Line>,
) {
    public data class Line(
        val name: String,
        val quantity: Double?,
        val totalMinor: Long,
    )
}

public data class InboxRecipePayload(
    val recipeId: UUID,
    val title: String,
    val sourceUrl: String?,
    val servings: Int?,
    val ingredients: List<String>,
    val steps: List<String>,
    val suggested: List<String>,
)

public data class InboxLinkPayload(
    val itemId: UUID,
    val url: String,
    val title: String?,
    val listHint: String?,
)

public object InboxPayloads {
    private val PLAN_KINDS = setOf("flight", "hotel", "train", "event", "other")

    // Names a client must never use to say whose data this is, compared with case, "_" and "-" removed, at every depth.
    private val OWNER_KEYS =
        setOf("owner", "ownerid", "ownerref", "userid", "user", "uid", "accountid", "account", "createdby", "sub", "tenant", "tenantid")

    private const val SAFE_INTEGER = 9_007_199_254_740_991.0

    // MARK: Values

    /** `YYYY-MM-DD` and a real calendar day (contract.ts `validCalendarDay`). */
    public fun isValidDay(value: String): Boolean {
        if (value.length != 10 || value[4] != '-' || value[7] != '-') return false
        if (!value.indices.all { it == 4 || it == 7 || value[it] in '0'..'9' }) return false
        return try {
            LocalDate.of(value.substring(0, 4).toInt(), value.substring(5, 7).toInt(), value.substring(8, 10).toInt())
            true
        } catch (_: java.time.DateTimeException) {
            false
        }
    }

    /**
     * A payload timestamp: the contract's shape exactly (CONTRACT section 8): at most three fraction digits, a colon in the offset,
     * and a time `Date.parse` accepts. Null when it isn't one.
     */
    public fun payloadTimestamp(value: String): Instant? {
        val match = TIMESTAMP.matchEntire(value) ?: return null
        val (y, mo, d, h, mi, s) = match.destructured
        val fraction = match.groupValues[7]
        val zone = match.groupValues[8]
        val hour = h.toInt()
        val minute = mi.toInt()
        val second = s.toInt()
        if (minute > 59 || second > 59 || hour > 24) return null
        // `Date.parse` takes 24:00:00 as the end of the day, and nothing later in it.
        if (hour == 24 && (minute != 0 || second != 0 || fraction.any { it != '0' })) return null
        val day =
            try {
                LocalDate.of(y.toInt(), mo.toInt(), d.toInt())
            } catch (_: java.time.DateTimeException) {
                return null
            }
        val offsetSeconds =
            if (zone == "Z") {
                0
            } else {
                val sign = if (zone[0] == '-') -1 else 1
                val oh = zone.substring(1, 3).toInt()
                val om = zone.substring(4, 6).toInt()
                if (oh > 23 || om > 59) return null
                sign * (oh * 3600 + om * 60)
            }
        val local =
            LocalDateTime
                .of(
                    day,
                    java.time.LocalTime.MIDNIGHT,
                ).plusHours(hour.toLong())
                .plusMinutes(minute.toLong())
                .plusSeconds(second.toLong())
        val millis = if (fraction.isEmpty()) 0 else (fraction.padEnd(3, '0')).toInt()
        return local.toEpochSecond(ZoneOffset.UTC).minus(offsetSeconds).let { Instant.ofEpochSecond(it, millis * 1_000_000L) }
    }

    /** A server-side time such as `captured_at` (more fraction digits than a payload's): any RFC 3339 instant, or null. */
    public fun timestamp(value: String): Instant? =
        try {
            java.time.OffsetDateTime
                .parse(value)
                .toInstant()
        } catch (_: java.time.DateTimeException) {
            null
        }

    /** An http or https address with a host, no spaces, at most 2,048 characters (the rules the server's SQL twin keeps). */
    public fun validUrl(value: String): Boolean {
        if (value.codePointCount(0, value.length) > 2048) return false
        if (value.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false
        val authority = URL_START.find(value)?.groupValues?.get(2) ?: return false
        val host = authority.substringAfterLast('@').substringBefore(':')
        return host.isNotEmpty()
    }

    // MARK: Reading JSON like contract.ts

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.number(): Double? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        return primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** A whole number `Number.isSafeInteger` accepts. */
    private fun JsonElement?.safeInteger(): Long? = number()?.takeIf { it == floor(it) && abs(it) <= SAFE_INTEGER }?.roundToLong()

    private fun uuid(json: JsonElement?): UUID? = json.text()?.let(Ids::parse)

    /** [json] as a list of at most [max] distinct UUIDs, else null. */
    private fun uuids(
        json: JsonElement?,
        max: Int,
    ): List<UUID>? {
        val items = (json as? JsonArray) ?: return null
        if (items.size > max) return null
        val ids = items.map { uuid(it) ?: return null }
        return ids.takeIf { it.toSet().size == it.size }
    }

    private fun text(
        json: JsonElement?,
        max: Int,
        min: Int = 1,
    ): String? {
        val value = json.text() ?: return null
        val length = value.codePointCount(0, value.length)
        return value.takeIf { length in min..max }
    }

    /** Absent is fine; present must be [text]. */
    private fun optionalText(
        payload: JsonObject,
        key: String,
        max: Int,
    ): String? {
        if (key !in payload) return null
        return text(payload[key], max) ?: fail("text is not valid")
    }

    private fun optionalDay(
        object_: JsonObject,
        key: String,
    ): String? {
        if (key !in object_) return null
        val value = object_[key].text()
        if (value == null || !isValidDay(value)) fail("a date must be YYYY-MM-DD")
        return value
    }

    private fun optionalStamp(
        object_: JsonObject,
        key: String,
    ): Pair<Instant, String>? {
        if (key !in object_) return null
        val value = object_[key].text()
        val instant = value?.let(::payloadTimestamp) ?: fail("a time needs an offset")
        return instant to value.take(10)
    }

    private fun fail(reason: String): Nothing = throw InboxPayloadException(InboxPayloadError(reason))

    // MARK: Strict shape (the device's twin of `validateActionPayload`, S1-L6)

    private fun hasOwnerField(
        json: JsonElement,
        depth: Int = 0,
    ): Boolean {
        if (depth > 8) return false
        return when (json) {
            is JsonArray -> json.any { hasOwnerField(it, depth + 1) }
            is JsonObject ->
                json.any { (key, value) ->
                    key.lowercase().replace("_", "").replace("-", "") in OWNER_KEYS || hasOwnerField(value, depth + 1)
                }
            else -> false
        }
    }

    private fun only(
        json: JsonElement?,
        allowed: Set<String>,
    ): Boolean = json.obj()?.keys?.all { it in allowed } ?: false

    /**
     * Objects, owner fields and unknown keys: what the server refuses before it looks at a value. Run first by every reader, so a
     * payload with a field this build ignores is refused, not applied with the field dropped.
     */
    private fun checkShape(
        kind: InboxActionKind,
        payload: JsonElement,
    ): JsonObject {
        val body = payload.obj() ?: fail("an action payload must be an object")
        if (hasOwnerField(payload)) fail("an action payload must not name an owner")
        val ids = body["new_ids"]?.takeIf { it is JsonObject } as? JsonObject ?: fail("new_ids is required")
        val unknown = "unknown field in ${kind.raw}"
        when (kind) {
            InboxActionKind.TRIP_ADD_PLANS -> {
                if (!only(body, setOf("new_ids", "new_trip", "plans")) || !only(ids, setOf("trip", "plans"))) fail(unknown)
                body["new_trip"]?.let {
                    if (!only(
                            it,
                            setOf("title", "destination", "start_date", "end_date"),
                        )
                    ) {
                        fail("new_trip is not valid")
                    }
                }
                for (plan in (body["plans"] as? JsonArray).orEmpty()) {
                    if (!only(
                            plan,
                            setOf("kind", "title", "starts_at", "ends_at", "start_date", "end_date", "place", "reference"),
                        )
                    ) {
                        fail("a plan is not valid")
                    }
                }
            }
            InboxActionKind.RECEIPT_CREATE -> {
                if (!only(body, setOf("new_ids", "merchant", "purchased_on", "currency", "total_minor", "items")) ||
                    !only(ids, setOf("receipt", "items"))
                ) {
                    fail(unknown)
                }
                for (row in (body["items"] as? JsonArray).orEmpty()) {
                    if (!only(row, setOf("name", "quantity", "total_minor"))) fail("a receipt line is not valid")
                }
            }
            InboxActionKind.RECIPE_CREATE -> {
                if (!only(body, setOf("new_ids", "title", "source_url", "servings", "ingredients", "steps", "suggested_items")) ||
                    !only(ids, setOf("recipe"))
                ) {
                    fail(unknown)
                }
                for (row in (body["suggested_items"] as? JsonArray).orEmpty()) {
                    if (!only(row, setOf("name", "status"))) fail("suggested_items is not valid")
                }
            }
            InboxActionKind.LIST_ADD_LINK ->
                if (!only(body, setOf("new_ids", "url", "title", "list_hint")) ||
                    !only(ids, setOf("item"))
                ) {
                    fail(unknown)
                }
        }
        return body
    }

    /**
     * The whole of CONTRACT section 8 for a kind this build reads, as the server's `validateActionPayload`: the error, or null. A
     * kind outside Actions v1 is an error; one of the six A-05 kinds is an error with [InboxPayloadError.unsupported] set.
     */
    public fun validate(
        kind: String,
        payload: JsonElement,
    ): InboxPayloadError? {
        if (kind in InboxActionKind.unsupportedUntilA05) return InboxPayloadError("$kind is not read by this build yet", unsupported = true)
        val known = InboxActionKind.fromRaw(kind) ?: return InboxPayloadError("unknown action kind")
        return try {
            when (known) {
                InboxActionKind.TRIP_ADD_PLANS -> trip(payload)
                InboxActionKind.RECEIPT_CREATE -> {
                    receipt(payload)
                    // contract.ts (S2-10): a line's count is a whole number from 1 to 999. Reading is kinder (see the file's note).
                    for (row in ((payload.obj()?.get("items")) as? JsonArray).orEmpty()) {
                        val quantity = row.obj()?.get("quantity") ?: continue
                        val whole = quantity.safeInteger()
                        if (whole == null || whole !in 1..999) fail("quantity must be a whole number from 1 to 999")
                    }
                }
                InboxActionKind.RECIPE_CREATE -> recipe(payload)
                InboxActionKind.LIST_ADD_LINK -> link(payload)
            }
            null
        } catch (e: InboxPayloadException) {
            e.error
        }
    }

    /** A receipt line's count: a whole number from 1 to 99,999, whatever the payload says (S1-L4). The device never traps on one. */
    public fun clampedQuantity(value: Double?): Int {
        if (value == null || !value.isFinite()) return 1
        // Swift rounds half away from zero.
        val rounded = if (value < 0) -floor(-value + 0.5) else floor(value + 0.5)
        return minOf(maxOf(rounded, 1.0), 99_999.0).toInt()
    }

    // MARK: Readers

    public fun trip(payload: JsonElement): InboxTripPayload =
        run {
            val body = checkShape(InboxActionKind.TRIP_ADD_PLANS, payload)
            val ids = body["new_ids"] as JsonObject
            val planList = body["plans"] as? JsonArray
            val planIds = uuids(ids["plans"], 20)
            if (planIds == null || planList == null || planList.size !in 1..20 || planIds.size != planList.size) {
                fail("trip.add_plans needs one id per plan")
            }
            val tripId = uuid(ids["trip"])
            if (("trip" !in ids) != ("new_trip" !in body) ||
                ("trip" in ids && tripId == null)
            ) {
                fail("new_trip and new_ids.trip go together")
            }
            var newTrip: InboxTripPayload.NewTrip? = null
            body["new_trip"]?.let { element ->
                val trip = element as JsonObject
                val title = text(trip["title"], 200) ?: fail("new_trip needs a title")
                newTrip =
                    InboxTripPayload.NewTrip(
                        title,
                        optionalText(trip, "destination", 200),
                        optionalDay(trip, "start_date"),
                        optionalDay(trip, "end_date"),
                    )
            }
            val plans =
                planList.map { item ->
                    val plan = item as JsonObject
                    val kind = plan["kind"].text()
                    val title = text(plan["title"], 200)
                    if (kind == null || kind !in PLAN_KINDS || title == null) fail("a plan needs a kind and a title")
                    val starts = optionalStamp(plan, "starts_at")
                    val ends = optionalStamp(plan, "ends_at")
                    val startDate = optionalDay(plan, "start_date")
                    val endDate = optionalDay(plan, "end_date")
                    if ((starts != null && startDate != null) ||
                        (ends != null && endDate != null)
                    ) {
                        fail("a plan has a time or a date, not both")
                    }
                    InboxTripPlan(
                        kind,
                        title,
                        starts?.first,
                        ends?.first,
                        starts?.second,
                        ends?.second,
                        startDate,
                        endDate,
                        optionalText(plan, "place", 300),
                        optionalText(plan, "reference", 100),
                    )
                }
            InboxTripPayload(tripId, planIds, newTrip, plans)
        }

    public fun receipt(payload: JsonElement): InboxReceiptPayload =
        run {
            val body = checkShape(InboxActionKind.RECEIPT_CREATE, payload)
            val ids = body["new_ids"] as JsonObject
            val receiptId = uuid(ids["receipt"])
            val lineIds = uuids(ids["items"], 200)
            val rows = body["items"] as? JsonArray
            val merchant = text(body["merchant"], 200)
            val day = body["purchased_on"].text()
            val currency = body["currency"].text()
            val total = body["total_minor"].safeInteger()
            if (receiptId == null ||
                lineIds == null ||
                rows == null ||
                rows.size > 200 ||
                rows.size != lineIds.size ||
                merchant == null ||
                day == null ||
                !isValidDay(day) ||
                currency == null ||
                !CURRENCY.matches(currency) ||
                total == null ||
                total < 0
            ) {
                fail("receipt.create is not valid")
            }
            val lines =
                rows.map { element ->
                    val row = element as JsonObject
                    val name = text(row["name"], 300)
                    val minor = row["total_minor"].safeInteger()
                    if (name == null || minor == null || minor < 0) fail("a receipt line is not valid")
                    var quantity: Double? = null
                    if ("quantity" in row) {
                        val value = row["quantity"].number()
                        if (value == null || value <= 0) fail("quantity must be positive")
                        quantity = value
                    }
                    InboxReceiptPayload.Line(name, quantity, minor)
                }
            InboxReceiptPayload(receiptId, lineIds, merchant, day, currency, total, lines)
        }

    public fun recipe(payload: JsonElement): InboxRecipePayload =
        run {
            val body = checkShape(InboxActionKind.RECIPE_CREATE, payload)
            val id = uuid((body["new_ids"] as JsonObject)["recipe"])
            val title = text(body["title"], 300)
            if (id == null || title == null) fail("recipe.create is not valid")
            var source: String? = null
            if ("source_url" in body) {
                val url = body["source_url"].text()
                if (url == null || !validUrl(url)) fail("source_url must be http or https")
                source = url
            }
            var servings: Int? = null
            if ("servings" in body) {
                val n = body["servings"].safeInteger()
                if (n == null || n !in 1..1000) fail("servings is not valid")
                servings = n.toInt()
            }

            fun lines(key: String): List<String> {
                val list = body[key] as? JsonArray
                if (list == null || list.size > 200) fail("$key must be text lines")
                return list.map { text(it, 2000) ?: fail("$key must be text lines") }
            }
            val suggested = ArrayList<String>()
            if ("suggested_items" in body) {
                val rows = body["suggested_items"] as? JsonArray
                if (rows == null || rows.size > 200) fail("suggested_items is not valid")
                for (element in rows) {
                    val row = element.obj()
                    val name = text(row?.get("name"), 200)
                    val status = row?.get("status").text()
                    if (name == null || (status != "on_list" && status != "not_on_list")) fail("suggested_items is not valid")
                    suggested += name
                }
            }
            InboxRecipePayload(id, title, source, servings, lines("ingredients"), lines("steps"), suggested)
        }

    public fun link(payload: JsonElement): InboxLinkPayload =
        run {
            val body = checkShape(InboxActionKind.LIST_ADD_LINK, payload)
            val id = uuid((body["new_ids"] as JsonObject)["item"])
            val url = body["url"].text()
            if (id == null || url == null || !validUrl(url)) fail("list.add_link is not valid")
            InboxLinkPayload(id, url, optionalText(body, "title", 500), optionalText(body, "list_hint", 200))
        }

    private val TIMESTAMP =
        Regex("^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\\.([0-9]{1,3}))?(Z|[+-][0-9]{2}:[0-9]{2})$")
    private val CURRENCY = Regex("^[A-Z]{3}$")
    private val URL_START = Regex("^(https?)://([^/?#]*)", RegexOption.IGNORE_CASE)
}

/** The reader's refusal, thrown by [InboxPayloads.trip] and the others (iOS `throw InboxPayloadError`). */
public class InboxPayloadException(
    public val error: InboxPayloadError,
) : Exception(error.reason)
