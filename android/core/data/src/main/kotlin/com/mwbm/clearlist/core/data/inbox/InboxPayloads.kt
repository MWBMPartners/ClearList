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
 *   (`supabase/tests/inbox-contract-vectors.json`) decide, and `InboxContractVectorTest` runs every one, the reconciling kinds
 *   (`InboxReconcilePayloads`, InboxReconcile.kt) and S2-09's `expense.create`, `bill.draft_split` and `list.add_items` included (A-05).
 * - The readers ([InboxPayloads.trip] and the rest) are what the applier writes from. They keep iOS's tolerance in one place: a
 *   receipt line's count is read as any positive number and cut to a whole number from 1 to 99,999 when it is written, where
 *   `validate` holds it to contract.ts's 1 to 999. The server never approves a payload past that; the device never traps on one.
 */

/** Why a payload isn't valid (iOS `InboxPayloadError`). */
public data class InboxPayloadError(
    val reason: String,
)

/** What CONTRACT section 8 names (contract.ts `ACTION_KINDS`) and this build applies (iOS `InboxActionKind`). */
public enum class InboxActionKind(
    public val raw: String,
) {
    TRIP_ADD_PLANS("trip.add_plans"),
    RECEIPT_CREATE("receipt.create"),
    RECIPE_CREATE("recipe.create"),
    LIST_ADD_LINK("list.add_link"),
    TRIP_UPDATE_PLANS("trip.update_plans"),
    TRIP_CANCEL_PLANS("trip.cancel_plans"),
    RECEIPT_REFUND("receipt.refund"),

    // The remaining domains (S2-09, S2-11).
    EXPENSE_CREATE("expense.create"),
    BILL_DRAFT_SPLIT("bill.draft_split"),
    LIST_ADD_ITEMS("list.add_items"),
    ;

    /** The kinds that change what an earlier action made (CONTRACT section 8; InboxReconcile.kt). */
    public val isReconciling: Boolean get() = this == TRIP_UPDATE_PLANS || this == TRIP_CANCEL_PLANS || this == RECEIPT_REFUND

    /** An expense and a draft split of one receipt: two ways to record one payment (CONTRACT section 8). */
    public val isBillAlternative: Boolean get() = this == EXPENSE_CREATE || this == BILL_DRAFT_SPLIT

    public companion object {
        public fun fromRaw(raw: String): InboxActionKind? = entries.firstOrNull { it.raw == raw }

        /** What the server stores for later and never writes as an action (CONTRACT section 17.3). */
        public val typedDraftKinds: Set<String> = setOf("budget.expense", "place.save", "reminder.suggest")

        public fun isTypedDraft(raw: String): Boolean = raw in typedDraftKinds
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
    /**
     * The UTC offset the booking prints for its start, in seconds (`starts_at`'s `+hh:mm` or `Z`), so the plan keeps the printed
     * local day when the trip's own zone differs (S2-11).
     */
    val startOffset: Int? = null,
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

public data class InboxExpensePayload(
    val billId: UUID,
    val lineId: UUID,
    val title: String,
    val spentOn: String,
    val currency: String,
    val amountMinor: Long,
)

public data class InboxDraftSplitPayload(
    val billId: UUID,
    val lineIds: List<UUID>,
    val merchant: String,
    val billedOn: String?,
    val currency: String,
    val lines: List<Line>,
    val serviceMinor: Long?,
    val tipMinor: Long?,
    val taxMinor: Long?,
    val discountMinor: Long?,
    val totalMinor: Long?,
) {
    public data class Line(
        val name: String,
        val quantity: Long?,
        val totalMinor: Long,
    )
}

public data class InboxItemsPayload(
    val itemIds: List<UUID>,
    val items: List<Item>,
    val listHint: String?,
) {
    public data class Item(
        val name: String,
        val quantity: Double?,
        val unit: String?,
    )
}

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

    internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject

    internal fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    internal fun JsonElement?.number(): Double? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        return primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** A whole number `Number.isSafeInteger` accepts. */
    internal fun JsonElement?.safeInteger(): Long? = number()?.takeIf { it == floor(it) && abs(it) <= SAFE_INTEGER }?.roundToLong()

    internal fun uuid(json: JsonElement?): UUID? = json.text()?.let(Ids::parse)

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
    ): Triple<Instant, String, Int>? {
        if (key !in object_) return null
        val value = object_[key].text()
        val instant = value?.let(::payloadTimestamp) ?: fail("a time needs an offset")
        return Triple(instant, value.take(10), printedOffset(value))
    }

    /** The offset a payload timestamp prints, in seconds: `Z` is 0, `+09:00` is 32,400, `-03:30` is -12,600 (iOS `printedOffset`). */
    public fun printedOffset(value: String): Int {
        if (value.endsWith("Z") || value.length < 6) return 0
        val tail = value.takeLast(6)
        val sign = if (tail[0] == '-') -1 else 1
        val parts = tail.drop(1).split(':')
        if (parts.size != 2) return 0
        val hours = parts[0].toIntOrNull() ?: return 0
        val minutes = parts[1].toIntOrNull() ?: return 0
        return sign * (hours * 3600 + minutes * 60)
    }

    internal fun fail(reason: String): Nothing = throw InboxPayloadException(InboxPayloadError(reason))

    // MARK: Strict shape (the device's twin of `validateActionPayload`, S1-L6)

    internal fun hasOwnerField(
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

    internal fun only(
        json: JsonElement?,
        allowed: Set<String>,
    ): Boolean = json.obj()?.keys?.all { it in allowed } ?: false

    /**
     * Objects, owner fields and unknown keys: what the server refuses before it looks at a value. Run first by every reader, so a
     * payload with a field this build ignores is refused, not applied with the field dropped.
     */
    internal fun checkShape(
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
            // InboxReconcilePayloads.parse checks its own shape.
            InboxActionKind.TRIP_UPDATE_PLANS, InboxActionKind.TRIP_CANCEL_PLANS, InboxActionKind.RECEIPT_REFUND -> Unit
            InboxActionKind.EXPENSE_CREATE ->
                if (!only(body, setOf("new_ids", "title", "spent_on", "currency", "amount_minor")) || !only(ids, setOf("bill", "line"))) {
                    fail(unknown)
                }
            InboxActionKind.BILL_DRAFT_SPLIT -> {
                if (!only(body, setOf("new_ids", "merchant", "billed_on", "currency", "lines") + BILL_EXTRA_KEYS) ||
                    !only(ids, setOf("bill", "lines"))
                ) {
                    fail(unknown)
                }
                for (row in (body["lines"] as? JsonArray).orEmpty()) {
                    if (!only(row, setOf("name", "quantity", "total_minor"))) fail("a bill line is not valid")
                }
            }
            InboxActionKind.LIST_ADD_ITEMS -> {
                if (!only(body, setOf("new_ids", "items", "list_hint")) || !only(ids, setOf("items"))) fail(unknown)
                for (row in (body["items"] as? JsonArray).orEmpty()) {
                    if (!only(row, setOf("name", "quantity", "unit"))) fail("an item is not valid")
                }
            }
        }
        return body
    }

    /**
     * The whole of CONTRACT section 8 for any kind a payload names, as the server's `validateActionPayload`: the error, or null. A
     * kind outside Actions v1 is an error.
     */
    public fun validate(
        kind: String,
        payload: JsonElement,
    ): InboxPayloadError? {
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
                InboxActionKind.TRIP_UPDATE_PLANS, InboxActionKind.TRIP_CANCEL_PLANS, InboxActionKind.RECEIPT_REFUND ->
                    InboxReconcilePayloads.parse(known, payload)
                InboxActionKind.EXPENSE_CREATE -> expense(payload)
                InboxActionKind.BILL_DRAFT_SPLIT -> draftSplit(payload)
                InboxActionKind.LIST_ADD_ITEMS -> items(payload)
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
                        starts?.third,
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

    // MARK: The remaining domains (S2-11; CONTRACT section 8)

    private val BILL_EXTRA_KEYS = setOf("service_minor", "tip_minor", "tax_minor", "discount_minor", "total_minor")
    private const val MAX_BILL_MINOR: Long = 1_000_000_000

    private fun currencyCode(json: JsonElement?): String? {
        val value = json.text() ?: return null
        return value.takeIf { it.length == 3 && it.all { c -> c in 'A'..'Z' } }
    }

    /** An optional amount of 0 to 1,000,000,000 minor units: absent is null, anything else that isn't one is an error. */
    private fun optionalBillMinor(
        body: JsonObject,
        key: String,
    ): Long? {
        if (key !in body) return null
        val value = body[key].safeInteger()
        if (value == null || value !in 0..MAX_BILL_MINOR) fail("$key must be 0 to 1,000,000,000 minor units")
        return value
    }

    public fun expense(payload: JsonElement): InboxExpensePayload =
        run {
            val body = checkShape(InboxActionKind.EXPENSE_CREATE, payload)
            val ids = body["new_ids"] as JsonObject
            val bill = uuid(ids["bill"])
            val line = uuid(ids["line"])
            if (bill == null || line == null || bill == line) fail("new_ids.bill and new_ids.line must be two different UUIDs")
            val title = text(body["title"], 200) ?: fail("title is required")
            val day = body["spent_on"].text()
            if (day == null || !isValidDay(day)) fail("spent_on must be YYYY-MM-DD")
            val currency = currencyCode(body["currency"]) ?: fail("currency must be an ISO 4217 code")
            val amount = body["amount_minor"].safeInteger()
            if (amount == null || amount !in 1..MAX_BILL_MINOR) fail("amount_minor must be 1 to 1,000,000,000 minor units")
            InboxExpensePayload(bill, line, title, day, currency, amount)
        }

    public fun draftSplit(payload: JsonElement): InboxDraftSplitPayload =
        run {
            val body = checkShape(InboxActionKind.BILL_DRAFT_SPLIT, payload)
            val ids = body["new_ids"] as JsonObject
            val bill = uuid(ids["bill"]) ?: fail("new_ids.bill must be a UUID")
            val rows = body["lines"] as? JsonArray
            val lineIds = uuids(ids["lines"], 200)
            if (rows == null || rows.size !in 1..200 || lineIds == null || lineIds.size != rows.size || bill in lineIds) {
                fail("new_ids.lines must be one distinct UUID per line")
            }
            val merchant = text(body["merchant"], 200) ?: fail("merchant is required")
            val currency = currencyCode(body["currency"]) ?: fail("currency must be an ISO 4217 code")
            val lines =
                rows.map { element ->
                    val row = element as JsonObject
                    val name = text(row["name"], 200)
                    val minor = row["total_minor"].safeInteger()
                    if (name == null || minor == null || minor !in 0..MAX_BILL_MINOR) fail("a bill line is not valid")
                    var quantity: Long? = null
                    if ("quantity" in row) {
                        val whole = row["quantity"].safeInteger()
                        if (whole == null || whole !in 1..999) fail("quantity must be a whole number from 1 to 999")
                        quantity = whole
                    }
                    InboxDraftSplitPayload.Line(name, quantity, minor)
                }
            InboxDraftSplitPayload(
                bill,
                lineIds,
                merchant,
                optionalDay(body, "billed_on"),
                currency,
                lines,
                optionalBillMinor(body, "service_minor"),
                optionalBillMinor(body, "tip_minor"),
                optionalBillMinor(body, "tax_minor"),
                optionalBillMinor(body, "discount_minor"),
                optionalBillMinor(body, "total_minor"),
            )
        }

    public fun items(payload: JsonElement): InboxItemsPayload =
        run {
            val body = checkShape(InboxActionKind.LIST_ADD_ITEMS, payload)
            val ids = body["new_ids"] as JsonObject
            val rows = body["items"] as? JsonArray
            val itemIds = uuids(ids["items"], 100)
            if (rows == null || rows.size !in 1..100 || itemIds == null || itemIds.size != rows.size) {
                fail("new_ids.items must be one distinct UUID per item")
            }
            val items =
                rows.map { element ->
                    val row = element as JsonObject
                    val name = text(row["name"], 200) ?: fail("an item is not valid")
                    var quantity: Double? = null
                    if ("quantity" in row) {
                        val value = row["quantity"].number()
                        if (value == null || value <= 0 || value > 9999) fail("quantity must be more than 0 and at most 9999")
                        quantity = value
                    }
                    InboxItemsPayload.Item(name, quantity, optionalText(row, "unit", 20))
                }
            InboxItemsPayload(itemIds, items, optionalText(body, "list_hint", 200))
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
