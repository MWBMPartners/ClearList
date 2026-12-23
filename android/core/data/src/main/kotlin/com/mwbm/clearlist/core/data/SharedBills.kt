package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.AtomicFiles
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSettlementStatus
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.featureslogic.ExpenseForm
import com.mwbm.clearlist.core.featureslogic.PartyKey
import com.mwbm.clearlist.core.featureslogic.QuickExpense
import com.mwbm.clearlist.core.featureslogic.RecurrenceDates
import com.mwbm.clearlist.core.featureslogic.RecurrenceDraft
import com.mwbm.clearlist.core.featureslogic.RecurrenceSnapshot
import com.mwbm.clearlist.core.featureslogic.SettlementPlan
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.BillClaimRow
import com.mwbm.clearlist.core.network.BillInsertRow
import com.mwbm.clearlist.core.network.BillLineInsertRow
import com.mwbm.clearlist.core.network.BillParticipantInsertRow
import com.mwbm.clearlist.core.network.BillRecurrenceInsertRow
import com.mwbm.clearlist.core.network.BillRecurrenceShareRow
import com.mwbm.clearlist.core.network.BillRows
import com.mwbm.clearlist.core.network.BillSettlementGroupRow
import com.mwbm.clearlist.core.network.BillSettlementInsertRow
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.SyncJson
import com.mwbm.clearlist.core.sync.jsonObjectOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration

// Shared-list bills (holiday plan M7, docs/plans/designs/M7-bills.md §7; SYNC_SPEC §12; iOS ServicesSharedBills.swift):
// server rows, not Room (decision D6), so other people's financial details stay out of the device's personal data.
//
// • AVAILABILITY. Once per signed-in session, `GET bills?select=id&id=eq.<the nil uuid>` (a primary-key lookup that matches
//   nothing, so it's cheap whatever the account sees; M7 backend review S2): a server without the bills migration answers
//   404 PGRST205 (or 400 42P01) and the app hides shared bills and joins no bill bindings, so a new build can't break an
//   old server's list channel (decision D13).
// • PULL. `refresh(listIds)` replaces each list's rows with five paged GETs, then puts the outbox's unsent changes back on
//   top; the raw rows are cached in cacheDir/bills/<list>.json so a bill opens offline. Realtime rows and accepted writes'
//   rows arriving during a pull are replayed after it, by the echo rule.
// • OUTBOX. Every change shows at once and is queued in filesDir/bill-outbox.json: inserts (ignore-duplicates, so a retry
//   after a lost reply does nothing), field-level PATCHes (a close, reopen or delete always alone), claims (absolute
//   upserts keyed on line and participant) and the bill announcement. FIFO, one at a time; network trouble backs off, a
//   refusal is dropped, explained and pulled again. Every write asks for the stored row back (`return=representation`),
//   so the device holds the server's stamp of it.
// • REALTIME. The list's channel (SharedListSyncEngine, the trip's root channel for a stop) carries the five tables when
//   bills are available; each row is upserted by key unless the row held from the server is newer by the server's stamp
//   ([BillWire.order], the echo rule), whoever wrote it.
//
// What's shown = the server's rows (pull, realtime, accepted writes) ⊕ the outbox's unsent ops (iOS :5-23).
//
// M8 (docs/plans/designs/M8-balances.md §8; iOS ServicesSharedBills.swift:25-30): a second probe (`bill_recurrences`) says whether
// the server has balances (`balancesAvailable`); only then are templates bound and pulled, declined payments pulled for 30 days,
// groups, converted plans and quick expenses written, and due recurring bills asked for. Payments go in pending or confirmed as
// the server decides (both sides agree, §3.5): a group in one POST, an answer through its RPC (op kind `answer`), a cancel, undo
// or restore of a group by one PATCH `?group_id=eq.<G>`, and the `settlement` alert after a pending record or an answer.

/** A refusal from the outbox, for the bill screens' toast (iOS `BillSyncError`, ServicesSharedBills.swift:36-42; M7 §5.5). */
public data class BillSyncError(
    val listId: UUID,
    val billId: UUID?,
    val message: String,
    val id: UUID = UUID.randomUUID(),
)

/**
 * "This payment is waiting for you to confirm it" (M8 §8.4, §9.10): instead of an error, the recipient's prompt opens for that
 * payment, which is already waiting for this user (iOS `SettlementPromptRequest`, ServicesSharedBills.swift:44-48).
 */
public data class SettlementPromptRequest(
    val listId: UUID,
    val settlementId: UUID,
    val id: UUID = UUID.randomUUID(),
)

/**
 * One queued write of the bill outbox (iOS `BillOp`, ServicesSharedBills.swift:52-111; M7 §7.3). Persisted as
 * `{"id","kind","table","rowID","listID","billID","body","attempts","notBefore"?,"byGroup"?}`, as iOS writes it.
 */
public data class BillOp(
    val kind: Kind,
    val table: String,
    /**
     * The row it writes: a lowercase id; "<line>:<participant>" for a claim; the bill's id for `notify` and the first row's
     * id for `insertMany`.
     */
    val rowId: String,
    val listId: UUID,
    val billId: UUID?,
    /** The JSON body: an object, an array of objects ([Kind.INSERT_MANY]), or an empty object ([Kind.NOTIFY]). */
    val body: JsonElement,
    val id: UUID = UUID.randomUUID(),
    /** Sends tried. An op that was ever sent isn't merged into: its insert may have landed. */
    val attempts: Int = 0,
    /** A `notify` waiting out a 429's `retryAfter`. */
    val notBefore: Instant? = null,
    /** A patch of every row of a group, `?group_id=eq.<rowID>` (M8 §3.5.4: a payment is taken back whole). */
    val byGroup: Boolean = false,
) {
    public enum class Kind(
        public val raw: String,
    ) {
        INSERT("insert"),
        INSERT_MANY("insertMany"),
        PATCH("patch"),
        CLAIM("claim"),
        NOTIFY("notify"),

        /** Confirm or decline a payment through its RPC (M8 §8.4), body `{settlementID, confirm}`. */
        ANSWER("answer"),
    }

    /** The body as one row (an empty object when it's an array). */
    val objectBody: JsonObject get() = body as? JsonObject ?: JsonObject(emptyMap())

    val rows: List<JsonObject>
        get() =
            if (kind == Kind.INSERT_MANY) {
                (body as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            } else {
                listOf(objectBody)
            }

    /** The persisted form; `notBefore` in whole seconds, rounded up. */
    public fun json(): JsonObject =
        buildJsonObject {
            put("id", Ids.wire(id))
            put("kind", kind.raw)
            put("table", table)
            put("rowID", rowId)
            put("listID", Ids.wire(listId))
            put("body", body)
            put("attempts", attempts)
            put("billID", billId?.let { JsonPrimitive(Ids.wire(it)) } ?: JsonNull)
            notBefore?.let { put("notBefore", it.epochSecond + if (it.nano > 0) 1 else 0) }
            if (byGroup) put("byGroup", true)
        }

    public companion object {
        /** A persisted op, or null when it isn't one (an unknown kind or table, a body that isn't rows). */
        public fun from(json: JsonObject): BillOp? {
            val id = BillWire.uuid(json["id"]) ?: return null
            val kind = Kind.entries.firstOrNull { it.raw == BillWire.string(json["kind"]) } ?: return null
            val table = BillWire.string(json["table"]) ?: return null
            if (table !in BillRows.ALL_TABLES && kind != Kind.NOTIFY) return null
            val rowId = BillWire.string(json["rowID"]) ?: return null
            val listId = BillWire.uuid(json["listID"]) ?: return null
            val body = json["body"]
            val isRows = body is JsonObject || (body is JsonArray && body.all { it is JsonObject })
            if (body == null || !isRows) return null
            return BillOp(
                kind = kind,
                table = table,
                rowId = rowId,
                listId = listId,
                billId = BillWire.uuid(json["billID"]),
                body = body,
                id = id,
                attempts = BillWire.int64(json["attempts"])?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt() ?: 0,
                notBefore = BillWire.int64(json["notBefore"])?.let(Instant::ofEpochSecond),
                byGroup = (json["byGroup"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
    }
}

/** A list's raw bill rows by table and key: `id`, or "<line_id>:<participant_id>" for claims (iOS `BillTables`, :93-130). */
public class BillTables private constructor(
    private val tables: MutableMap<String, MutableMap<String, JsonObject>>,
) {
    public constructor() : this(LinkedHashMap())

    public fun rows(table: String): List<JsonObject> = tables[table]?.values?.toList().orEmpty()

    public fun row(
        table: String,
        key: String,
    ): JsonObject? = tables[table]?.get(key)

    public fun upsert(
        row: JsonObject,
        table: String,
    ) {
        val key = key(table, row) ?: return
        tables.getOrPut(table) { LinkedHashMap() }[key] = row
    }

    public fun remove(
        key: String,
        table: String,
    ) {
        tables[table]?.remove(key)
    }

    public fun copy(): BillTables = BillTables(tables.mapValuesTo(LinkedHashMap()) { LinkedHashMap(it.value) })

    /**
     * `{table: [row, …]}` for every M7 table, and the templates when there are any (the cache keeps `v: 1`: a missing key
     * reads as none; iOS `json`, :135-141), rows by key: the cache's `rows`.
     */
    public fun json(): JsonObject {
        val held = if (tables[BillRows.RECURRENCES].orEmpty().isEmpty()) NAMES else NAMES + BillRows.RECURRENCES
        return JsonObject(
            held.associateWith { name ->
                JsonArray(
                    tables[name]
                        .orEmpty()
                        .toSortedMap()
                        .values
                        .toList(),
                )
            },
        )
    }

    public companion object {
        /** M7's five tables: bound and pulled whenever the server has bills. */
        public val NAMES: List<String> = BillRows.TABLES

        /** Every table held, M8's templates too (iOS `allNames`). */
        public val ALL_NAMES: List<String> = BillRows.ALL_TABLES

        public fun key(
            table: String,
            row: JsonObject,
        ): String? {
            if (table == "bill_claims") {
                val line = BillWire.lowerId(row["line_id"]) ?: return null
                val person = BillWire.lowerId(row["participant_id"]) ?: return null
                return "$line:$person"
            }
            return BillWire.lowerId(row["id"])
        }

        public fun from(json: JsonObject): BillTables {
            val tables = BillTables()
            for (name in ALL_NAMES) {
                for (row in (json[name] as? JsonArray).orEmpty()) (row as? JsonObject)?.let { tables.upsert(it, name) }
            }
            return tables
        }
    }
}

/** Reading and writing bill rows (iOS `BillWire`, ServicesSharedBills.swift:132-466; M7 §7.2). */
public object BillWire {
    // Reading JSON values

    /** A JSON string's text (never a number's or a boolean's, as Swift's `as? String`). */
    public fun string(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content

    public fun uuid(value: JsonElement?): UUID? = Ids.parse(string(value))

    public fun lowerId(value: JsonElement?): String? = uuid(value)?.let(Ids::wire)

    /** An integer from JSON: a number that's whole (never a boolean), or digits. */
    public fun int64(value: JsonElement?): Long? {
        val primitive = value as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        if (primitive.isString) return primitive.content.toLongOrNull()
        if (primitive.booleanOrNull != null) return null
        primitive.longOrNull?.let { return it }
        val double = primitive.doubleOrNull ?: return null
        if (!double.isFinite() || double != Math.rint(double) || abs(double) >= 9.0e18) return null
        return double.toLong()
    }

    public fun date(value: JsonElement?): Instant? = SupabaseTimestamp.parse(string(value))

    public fun isTombstone(row: JsonObject): Boolean = string(row["deleted_at"]) != null

    /** A JSON `true` (`bill_claims.had_none`, M9.10); absent (an older server's row), `false` or `null` read false (iOS `isTrue`). */
    public fun isTrue(value: JsonElement?): Boolean = (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true

    // The server's stamp and the echo rule (M7 review S2; iOS :157-271)

    /**
     * A row's server stamp: `updated_at`, which every bill table's guard sets to `clock_timestamp()` on each insert and
     * update, with the row already locked, so one row's stamps follow commit order (20261107160000_bills.sql:243-248), and
     * which clients never send. In microseconds since 1970, exactly ([SupabaseTimestamp] keeps milliseconds): PostgREST's
     * `2026-11-12T10:00:01.000001+00:00`, with a space for the T, fewer digits, `Z` or an offset of ±HH, ±HHMM or ±HH:MM.
     * Null when absent or unreadable. Read byte by byte, with no regex or date library, as iOS reads it (`stamp`, :159-217),
     * so the JDK and ART give one answer.
     */
    public fun stamp(value: JsonElement?): Long? {
        val text = string(value) ?: return null
        val c = text.toByteArray(Charsets.UTF_8)

        fun byte(index: Int): Int = c[index].toInt() and 0xFF

        fun digits(
            start: Int,
            count: Int,
        ): Int? {
            if (start < 0 || start + count > c.size) return null
            var number = 0
            for (index in start until start + count) {
                if (byte(index) !in 48..57) return null
                number = number * 10 + byte(index) - 48
            }
            return number
        }

        fun at(
            index: Int,
            characters: String,
        ): Boolean = index < c.size && characters.any { it.code == byte(index) }
        val year = digits(0, 4) ?: return null
        val month = digits(5, 2)?.takeIf { at(4, "-") } ?: return null
        val day = digits(8, 2)?.takeIf { at(7, "-") && at(10, "Tt ") } ?: return null
        val hour = digits(11, 2)?.takeIf { at(13, ":") } ?: return null
        val minute = digits(14, 2)?.takeIf { at(16, ":") } ?: return null
        val second = digits(17, 2) ?: return null
        if (month !in 1..12 || day !in 1..31 || hour >= 24 || minute >= 60 || second >= 61) return null
        var index = 19
        var micros = 0
        if (at(index, ".")) {
            index += 1
            var places = 0
            while (index < c.size && byte(index) in 48..57) {
                if (places < 6) {
                    micros = micros * 10 + byte(index) - 48
                    places += 1
                }
                index += 1
            }
            if (places == 0) return null
            repeat(6 - places) { micros *= 10 }
        }
        var offset = 0
        if (at(index, "Zz")) {
            index += 1
        } else if (at(index, "+-")) {
            val sign = if (byte(index) == '-'.code) -1 else 1
            val hours = digits(index + 1, 2)?.takeIf { it < 24 } ?: return null
            index += 3
            if (at(index, ":")) index += 1
            var minutes = 0
            if (index < c.size) {
                minutes = digits(index, 2)?.takeIf { it < 60 } ?: return null
                index += 2
            }
            offset = sign * (hours * 3600 + minutes * 60)
        }
        if (index != c.size) return null
        // Days from 1970-01-01 to the civil date (Howard Hinnant's algorithm).
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yearOfEra = y - era * 400
        val dayOfYear = (153 * ((month + 9) % 12) + 2) / 5 + day - 1
        val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        val days = (era * 146_097 + dayOfEra - 719_468).toLong()
        val seconds = days * 86_400 + (hour * 3600 + minute * 60 + second - offset)
        return seconds * 1_000_000 + micros
    }

    /** How a row from the server stands against the row held from the server for the same key (iOS `Order`, :219-233). */
    public enum class Order {
        /** Nothing is held, or the incoming row's stamp is later: it replaces the held row. */
        NEWER,

        /** The same stamp and the same values (an accepted write's own echo): nothing changes. */
        SAME,

        /**
         * The same stamp, other values: applied (realtime delivers one transaction's changes in order, and a pull reads its
         * end), and the list is pulled to be sure.
         */
        TIED,

        /** An earlier stamp: a late row that the held one already supersedes. Ignored. */
        OLDER,

        /** A stamp is missing on either side (an insert's duplicate reply, an older build's cache): applied, and the list is pulled. */
        UNORDERED,
    }

    /**
     * The echo rule (M7 review S2; SYNC_SPEC §12.6; iOS `order`, :235-253). It replaced "ignore a row this account last
     * modified that the device already holds", which hid the server's own corrections (a returning place's claims, trimmed
     * in its user's statement) and let a late, older event overwrite a newer write. Now a row from the server (a realtime
     * change, a row replayed after a pull, an accepted write's returned row) is judged only by the server's stamp
     * ([stamp]), whoever wrote it: it's applied unless the row held from the server is newer ([Order]). A pull itself
     * replaces a list's rows (it is what heals anything else), and what reached the device while it ran is replayed over it
     * by this rule; the unsent ops are then put back on top ([SharedBills] `rebuild`). Tombstones and claims of 0 are held
     * like any row (the snapshots skip them), so their stamp still orders what comes after them.
     */
    public fun order(
        incoming: JsonObject,
        held: JsonObject?,
    ): Order {
        held ?: return Order.NEWER
        val new = stamp(incoming["updated_at"]) ?: return Order.UNORDERED
        val old = stamp(held["updated_at"]) ?: return Order.UNORDERED
        if (new != old) return if (new > old) Order.NEWER else Order.OLDER
        return if (sameValues(incoming, held)) Order.SAME else Order.TIED
    }

    /**
     * Whether two rows agree on every column both carry: numbers by value, timestamps by instant, ids in any case, null
     * only with null (iOS `sameValues`, :255-271).
     */
    public fun sameValues(
        a: JsonObject,
        b: JsonObject,
    ): Boolean {
        fun same(
            x: JsonElement,
            y: JsonElement,
        ): Boolean {
            if (x is JsonNull || y is JsonNull) return x is JsonNull && y is JsonNull
            val left = int64(x)
            val right = int64(y)
            if (left != null && right != null) return left == right
            val leftText = string(x)
            val rightText = string(y)
            if (leftText != null && rightText != null) {
                if (leftText == rightText) return true
                val s = stamp(x)
                val t = stamp(y)
                if (s != null && t != null) return s == t
                val u = uuid(x)
                val v = uuid(y)
                if (u != null && v != null) return u == v
                return false
            }
            // Other numbers and booleans by value, as iOS compares NSNumbers; anything else differs.
            if (x !is JsonPrimitive || y !is JsonPrimitive || x.isString || y.isString) return false

            fun number(p: JsonPrimitive): Double? = p.booleanOrNull?.let { if (it) 1.0 else 0.0 } ?: p.doubleOrNull
            val l = number(x)
            val r = number(y)
            return l != null && l == r
        }
        return a.all { (key, value) -> b[key]?.let { same(value, it) } ?: true }
    }

    // Snapshots from rows

    /**
     * The bills in [tables], newest first: rows without a tombstone, their live lines and people, and on both the claims (rows with
     * parts > 0) and the "I didn't have any" marks (M9.10 §2.4: rows with parts 0 and `had_none` true; a row without the column reads
     * false; a row with parts is always a claim). An undecodable row is skipped (the next pull heals it). iOS `snapshots`, :275-335.
     */
    public fun snapshots(tables: BillTables): List<BillSnapshot> {
        val lines = HashMap<UUID, MutableList<BillSnapshot.Line>>()
        for (row in tables.rows("bill_lines")) {
            if (isTombstone(row)) continue
            val id = uuid(row["id"]) ?: continue
            val bill = uuid(row["bill_id"]) ?: continue
            val name = string(row["name"]) ?: continue
            val total = int64(row["total_minor"]) ?: continue
            lines.getOrPut(bill) { mutableListOf() } +=
                BillSnapshot.Line(
                    id = id,
                    name = name,
                    quantity = int64(row["quantity"]) ?: 1,
                    unitPriceMinor = int64(row["unit_price_minor"]),
                    totalMinor = total,
                    position = clampInt(int64(row["position"]) ?: 0),
                )
        }
        val people = HashMap<UUID, MutableList<BillSnapshot.Participant>>()
        for (row in tables.rows("bill_participants")) {
            if (isTombstone(row)) continue
            val id = uuid(row["id"]) ?: continue
            val bill = uuid(row["bill_id"]) ?: continue
            people.getOrPut(bill) { mutableListOf() } +=
                BillSnapshot.Participant(id, kind(row), string(row["name"]), clampInt(int64(row["position"]) ?: 0))
        }
        val claims = HashMap<UUID, MutableList<BillMath.Claim>>()
        val marks = HashMap<UUID, MutableList<BillMath.LinePerson>>()
        for (row in tables.rows("bill_claims")) {
            val line = uuid(row["line_id"]) ?: continue
            val person = uuid(row["participant_id"]) ?: continue
            val bill = uuid(row["bill_id"]) ?: continue
            val parts = int64(row["parts"]) ?: continue
            if (parts > 0) {
                claims.getOrPut(bill) { mutableListOf() } += BillMath.Claim(line, person, parts)
            } else if (parts == 0L && isTrue(row["had_none"])) {
                marks.getOrPut(bill) { mutableListOf() } += BillMath.LinePerson(line, person)
            }
        }
        val bills = mutableListOf<BillSnapshot>()
        for (row in tables.rows("bills")) {
            if (isTombstone(row)) continue
            val id = uuid(row["id"]) ?: continue

            fun extra(name: String) = BillMath.Extra(int64(row["${name}_minor"]) ?: 0, BillSplit.fromRaw(string(row["${name}_split"])))
            val billLines = BillSnapshot.sortedLines(lines[id].orEmpty())
            val billPeople = BillSnapshot.sortedParticipants(people[id].orEmpty())
            val lineIds = billLines.mapTo(HashSet()) { it.id }
            val personIds = billPeople.mapTo(HashSet()) { it.id }
            bills +=
                BillSnapshot(
                    id = id,
                    listId = uuid(row["list_id"]),
                    createdBy = lowerId(row["created_by"]),
                    source = BillSource.fromRaw(string(row["source"])),
                    receiptId = uuid(row["receipt_id"]),
                    mode = BillMode.fromRaw(string(row["mode"])),
                    payerParticipantId = uuid(row["payer_participant_id"]),
                    currency = string(row["currency"]) ?: "GBP",
                    merchant = string(row["merchant"]),
                    billDate = string(row["bill_date"]),
                    service = extra("service"),
                    tip = extra("tip"),
                    tax = extra("tax"),
                    discount = extra("discount"),
                    receiptTotalMinor = int64(row["receipt_total_minor"]),
                    status = BillStatus.fromRaw(string(row["status"])),
                    closedAt = date(row["closed_at"]),
                    closedBy = lowerId(row["closed_by"]),
                    notifiedAt = date(row["notified_at"]),
                    createdAt = date(row["created_at"]),
                    updatedAt = date(row["updated_at"]),
                    lines = billLines,
                    participants = billPeople,
                    claims =
                        claims[id]
                            .orEmpty()
                            .filter { it.lineId in lineIds && it.participantId in personIds }
                            .sortedWith(compareBy<BillMath.Claim> { it.lineId.toString() }.thenBy { it.participantId.toString() }),
                    hadNone =
                        marks[id]
                            .orEmpty()
                            .filter { it.lineId in lineIds && it.participantId in personIds }
                            .toSet(),
                )
        }
        return bills.sortedWith(newestFirst({ it.createdAt }, { it.id }))
    }

    /** A participant row's kind: the server's stamp, else (an optimistic row) a member when it has a user (iOS `kind`, :337-347). */
    private fun kind(row: JsonObject): BillSnapshot.Participant.Kind {
        val user = lowerId(row["user_id"])
        return when (string(row["kind"])) {
            "member" -> user?.let { BillSnapshot.Participant.Kind.Member(it) } ?: BillSnapshot.Participant.Kind.Former
            "guest" -> BillSnapshot.Participant.Kind.Guest
            "former" -> BillSnapshot.Participant.Kind.Former
            else ->
                when {
                    user != null -> BillSnapshot.Participant.Kind.Member(user)
                    string(row["name"]) == null -> BillSnapshot.Participant.Kind.Former
                    else -> BillSnapshot.Participant.Kind.Guest
                }
        }
    }

    /**
     * The live settlements in [tables], newest first. M8's columns (§8.2): the group fields (the paid ones only all together,
     * with a group), `status` (missing, an M7 server's row: confirmed; a value this build doesn't know: pending),
     * `confirmed_*`, `declined_at` and list-notify's marks (iOS `settlements`, :375-380).
     */
    public fun settlements(tables: BillTables): List<BillSettlementSnapshot> =
        tables
            .rows("bill_settlements")
            .filterNot(::isTombstone)
            .mapNotNull(::settlement)
            .sortedWith(newestFirst({ it.createdAt }, { it.id }))

    /**
     * Payments their recipient declined ("I haven't received it": tombstoned with `declined_at`) on or after [since], newest
     * first: the payer's and recorder's phones say so for 30 days (§8.2; iOS `declinedSettlements`).
     */
    public fun declinedSettlements(
        tables: BillTables,
        since: Instant,
    ): List<BillSettlementSnapshot> =
        tables
            .rows("bill_settlements")
            .filter { row -> isTombstone(row) && date(row["declined_at"])?.let { it >= since } == true }
            .mapNotNull(::settlement)
            .sortedWith(compareByDescending<BillSettlementSnapshot> { it.declinedAt ?: Instant.MIN }.thenByDescending { it.id.toString() })

    /** One `bill_settlements` row, or null when it can't be read (iOS `settlement(_:)`). */
    public fun settlement(row: JsonObject): BillSettlementSnapshot? {
        val id = uuid(row["id"]) ?: return null
        val amount = int64(row["amount_minor"]) ?: return null

        fun party(side: String): BillSettlementSnapshot.Party {
            lowerId(row["${side}_user_id"])?.let { return BillSettlementSnapshot.Party.Member(it) }
            string(row["${side}_guest"])?.let { return BillSettlementSnapshot.Party.Guest(it) }
            return BillSettlementSnapshot.Party.Former
        }
        val group = uuid(row["group_id"])
        // The paid fields come all together or not at all, and only with a group (the server's shape check).
        val paidMinor = int64(row["paid_minor"])
        val paidCurrency = string(row["paid_currency"])
        val fxDate = string(row["fx_date"])
        val paid = group != null && paidMinor != null && paidCurrency != null && fxDate != null
        return BillSettlementSnapshot(
            id = id,
            listId = uuid(row["list_id"]),
            billId = uuid(row["bill_id"]),
            from = party("from"),
            to = party("to"),
            amountMinor = amount,
            currency = string(row["currency"]) ?: "GBP",
            settledAt = date(row["settled_at"]),
            createdBy = lowerId(row["created_by"]),
            createdAt = date(row["created_at"]),
            groupId = group,
            paidMinor = if (paid) paidMinor else null,
            paidCurrency = if (paid) paidCurrency else null,
            fxDate = if (paid) fxDate else null,
            status = BillSettlementStatus.fromRaw(string(row["status"])),
            confirmedAt = date(row["confirmed_at"]),
            confirmedBy = lowerId(row["confirmed_by"]),
            declinedAt = date(row["declined_at"]),
            notifiedAt = date(row["notified_at"]),
            answerNotifiedAt = date(row["answer_notified_at"]),
        )
    }

    /** The live templates in [tables] (M8 §7), by name then id. An undecodable row is skipped (iOS `recurrences`, :206-231). */
    public fun recurrences(tables: BillTables): List<RecurrenceSnapshot> =
        tables
            .rows(BillRows.RECURRENCES)
            .filterNot(::isTombstone)
            .mapNotNull { row ->
                val id = uuid(row["id"]) ?: return@mapNotNull null
                val list = uuid(row["list_id"]) ?: return@mapNotNull null
                val name = string(row["name"]) ?: return@mapNotNull null
                val amount = int64(row["amount_minor"]) ?: return@mapNotNull null
                val repeats = string(row["repeats"]) ?: return@mapNotNull null
                val anchor = string(row["anchor_date"]) ?: return@mapNotNull null
                val payer =
                    lowerId(row["payer_user_id"])?.let { RecurrenceSnapshot.Payer.Member(it) }
                        ?: string(row["payer_guest"])?.let { RecurrenceSnapshot.Payer.Guest(it) }
                val shares =
                    (row["shares"] as? JsonArray).orEmpty().mapNotNull { element ->
                        val share = element as? JsonObject ?: return@mapNotNull null
                        val weight = int64(share["weight"]) ?: return@mapNotNull null
                        val parts = int64(share["parts"]) ?: return@mapNotNull null
                        RecurrenceSnapshot.Share(lowerId(share["user_id"]), string(share["name"]), weight, parts)
                    }
                val index = clampInt(int64(row["next_index"]) ?: 0)
                RecurrenceSnapshot(
                    id = id,
                    listId = list,
                    createdBy = lowerId(row["created_by"]),
                    name = name,
                    currency = string(row["currency"]) ?: "GBP",
                    amountMinor = amount,
                    repeats = repeats,
                    anchorDate = anchor,
                    payer = payer,
                    shares = shares,
                    paused = (row["paused"] as? JsonPrimitive)?.booleanOrNull ?: false,
                    nextIndex = index,
                    nextDue = string(row["next_due"]) ?: RecurrenceDates.date(anchor, repeats, index) ?: anchor,
                    lastBillId = uuid(row["last_bill_id"]),
                    updatedAt = date(row["updated_at"]),
                )
            }.sortedWith(compareBy<RecurrenceSnapshot>({ it.name }, { it.id.toString() }))

    /**
     * The status the server will store a new settlement row with (§3.5.1), for the optimistic copy: pending when the one who
     * confirms it (`clearlist_settlement_authority`: the recipient; for a converted settle-up the person who didn't record
     * it) is a member other than the recorder; else confirmed. The stored row replaces the guess (iOS `expectedStatus`).
     */
    public fun expectedStatus(
        row: JsonObject,
        recorder: String?,
    ): String {
        val from = lowerId(row["from_user_id"])
        val to = lowerId(row["to_user_id"])
        val paid = row["paid_minor"]
        val confirmer = if (paid == null || paid is JsonNull || from == recorder) to else from
        return if (confirmer == null || confirmer == recorder) BillSettlementStatus.CONFIRMED.raw else BillSettlementStatus.PENDING.raw
    }

    /** Newest first; a row without a time sorts as the newest (iOS `.distantFuture`), then by id descending. */
    private fun <T> newestFirst(
        time: (T) -> Instant?,
        id: (T) -> UUID,
    ): Comparator<T> = compareByDescending<T> { time(it) ?: Instant.MAX }.thenByDescending { id(it).toString() }

    private fun clampInt(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    // Rows sent (M7 §7.2)

    /**
     * A new bill's insert: the required columns, plus merchant, bill_date and receipt_total_minor only when set. Never the
     * payer (the server refuses one at insert; it's PATCHed after the people), nor any server column (iOS `billInsert`, :366-381).
     */
    public fun billInsert(
        bill: BillSnapshot,
        listId: UUID,
    ): JsonObject =
        BillRows.encode(
            BillInsertRow(
                id = Ids.wire(bill.id),
                listId = Ids.wire(listId),
                // Never a `recurring` source: only the server makes those (M8 §8.4), so such a draft goes as `manual`.
                source = (if (bill.source == BillSource.RECURRING) BillSource.MANUAL else bill.source).raw,
                mode = bill.mode.raw,
                currency = bill.currency,
                serviceMinor = bill.service.amountMinor,
                serviceSplit = bill.service.split.raw,
                tipMinor = bill.tip.amountMinor,
                tipSplit = bill.tip.split.raw,
                taxMinor = bill.tax.amountMinor,
                taxSplit = bill.tax.split.raw,
                discountMinor = bill.discount.amountMinor,
                discountSplit = bill.discount.split.raw,
                status = bill.status.raw,
                merchant = bill.merchant,
                billDate = bill.billDate,
                receiptTotalMinor = bill.receiptTotalMinor,
                receiptId = bill.receiptId?.let(Ids::wire),
            ),
        )

    /** A member `{id, bill_id, user_id, position}`; a guest `{id, bill_id, name, position}` (iOS `participantInsert`, :383-388). */
    public fun participantInsert(
        person: BillSnapshot.Participant,
        billId: UUID,
    ): JsonObject {
        val user = person.userId
        return BillRows.encode(
            BillParticipantInsertRow(
                id = Ids.wire(person.id),
                billId = Ids.wire(billId),
                userId = user,
                name = if (user == null) person.name.orEmpty() else null,
                position = person.position,
            ),
        )
    }

    /** `{id, bill_id, name, quantity, total_minor, position}`, plus `unit_price_minor` when set (iOS `lineInsert`, :390-395). */
    public fun lineInsert(
        line: BillSnapshot.Line,
        billId: UUID,
    ): JsonObject =
        BillRows.encode(
            BillLineInsertRow(
                Ids.wire(line.id),
                Ids.wire(billId),
                line.name,
                line.quantity,
                line.totalMinor,
                line.position,
                line.unitPriceMinor,
            ),
        )

    /**
     * A claim or an unclaim: `{line_id, participant_id, parts}`, never `had_none` (the server clears a mark itself when parts > 0,
     * and an unclaim must leave a mark alone, M9.10 §2.4; iOS `claimBody`).
     */
    public fun claimBody(claim: BillMath.Claim): JsonObject =
        BillRows.encode(BillClaimRow(Ids.wire(claim.lineId), Ids.wire(claim.participantId), maxOf(0L, claim.parts)))

    /** "I didn't have any" (M9.10 §2.4): the pair's claim upsert with no parts and the mark, set or cleared (iOS `markBody`). */
    public fun markBody(
        line: UUID,
        participant: UUID,
        hadNone: Boolean,
    ): JsonObject =
        buildJsonObject {
            put("line_id", Ids.wire(line))
            put("participant_id", Ids.wire(participant))
            put("parts", 0)
            put("had_none", hadNone)
        }

    /**
     * The bill's changed fields (never the payer, which goes alone after its participant), as merge groups: an extra's
     * amount and split go together. A cleared field is an explicit null (iOS `billPatch`, :401-417).
     */
    public fun billPatch(
        old: BillSnapshot,
        new: BillSnapshot,
    ): JsonObject =
        buildJsonObject {
            if (old.mode != new.mode) put("mode", new.mode.raw)
            if (old.currency != new.currency) put("currency", new.currency)
            if (old.merchant != new.merchant) put("merchant", new.merchant)
            if (old.billDate != new.billDate) put("bill_date", new.billDate)
            if (old.receiptTotalMinor != new.receiptTotalMinor) put("receipt_total_minor", new.receiptTotalMinor)
            for ((name, before, after) in listOf(
                Triple("service", old.service, new.service),
                Triple("tip", old.tip, new.tip),
                Triple("tax", old.tax, new.tax),
                Triple("discount", old.discount, new.discount),
            )) {
                if (before == after) continue
                put("${name}_minor", after.amountMinor)
                put("${name}_split", after.split.raw)
            }
        }

    /** A line's changed fields; a cleared unit price is an explicit null (iOS `linePatch`, :419-429). */
    public fun linePatch(
        old: BillSnapshot.Line,
        new: BillSnapshot.Line,
    ): JsonObject =
        buildJsonObject {
            if (old.name != new.name) put("name", new.name)
            if (old.quantity != new.quantity) put("quantity", new.quantity)
            if (old.unitPriceMinor != new.unitPriceMinor) put("unit_price_minor", new.unitPriceMinor)
            if (old.totalMinor != new.totalMinor) put("total_minor", new.totalMinor)
            if (old.position != new.position) put("position", new.position)
        }

    /** The balances probe (M8 §8.1; iOS `balancesProbePath`), read by [availability] too. */
    public const val BALANCES_PROBE_PATH: String = SupabaseRest.BALANCES_PROBE_PATH

    /** The extras probe (M9d §1.6.3; iOS `extrasProbePath`), read by [extrasAvailability] too. */
    public const val EXTRAS_PROBE_PATH: String = SupabaseRest.EXTRAS_PROBE_PATH

    /**
     * What the extras probe's reply says (iOS `extrasAvailability`): 2xx available; 400 `42703` (no such column: a server without
     * `20261107200000`) unavailable; anything else unknown (null, asked again).
     */
    public fun extrasAvailability(
        status: Int,
        body: String,
    ): Boolean? {
        if (status in 200..299) return true
        if (status == 400 && errorCode(body) == "42703") return false
        return null
    }

    /**
     * What the availability probe's reply says (M7 §7.1; iOS `availability`, :443-451): 2xx available; 404 `PGRST205` or
     * 400 `42P01` (no such table: a server without the migration) unavailable; anything else unknown (null).
     */
    public fun availability(
        status: Int,
        body: String,
    ): Boolean? {
        if (status in 200..299) return true
        val code = errorCode(body)
        if ((status == 404 && code == "PGRST205") || (status == 400 && code == "42P01")) return false
        return null
    }

    /** PostgREST's SQLSTATE from an error body (`23514`, `42501`, `23505`, …; iOS `errorCode`, :453-456). */
    public fun errorCode(body: String): String? = string(jsonObjectOf(body)?.get("code"))

    /** PostgREST's `message` from an error body: the guard's own text ("The line was removed", …; iOS `errorMessage`, :458-461). */
    public fun errorMessage(body: String): String? = string(jsonObjectOf(body)?.get("message"))

    /** PostgREST's `hint` ("This payment is waiting for you to confirm it" names its row; iOS `errorHint`). */
    public fun errorHint(body: String): String? = string(jsonObjectOf(body)?.get("hint"))

    /** The rows a write asked back with `return=representation` (none for an ignored duplicate; iOS `rows`, :463-466). */
    internal fun parseRows(body: String): List<JsonObject> =
        try {
            (SyncJson.parseToJsonElement(body) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
}

/**
 * The bill outbox's file (`filesDir/bill-outbox.json`; iOS `persistOutbox`/`loadOutbox`, ServicesSharedBills.swift:1531-1549):
 * `{"v":1,"scope":"<user id>","ops":[…]}`, written atomically after each change. Another account's outbox is never read.
 * Small blocking file I/O, as iOS does it on the main actor.
 */
public class BillOutbox(
    private val file: File,
) {
    public fun read(scope: String): List<BillOp>? {
        if (scope == ClearList.GUEST_SCOPE) return null
        val json = readJson(file) ?: return null
        if (BillWire.int64(json["v"]) != VERSION || BillWire.string(json["scope"]) != scope) return null
        return (json["ops"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(BillOp::from) }
    }

    public fun write(
        scope: String,
        ops: List<BillOp>,
    ) {
        if (scope == ClearList.GUEST_SCOPE) return
        val json =
            buildJsonObject {
                put("v", VERSION)
                put("scope", scope)
                put("ops", JsonArray(ops.map(BillOp::json)))
            }
        writeAtomically(file, json.toString())
    }

    public fun delete() {
        file.delete()
    }

    public val exists: Boolean get() = file.isFile

    /** `bill-dismissed.json`, beside the outbox (iOS `dismissedURL`, ServicesSharedBills.swift:362). */
    public fun dismissedFile(): File = File(file.absoluteFile.parentFile, BillDismissed.FILE_NAME)

    public companion object {
        public const val VERSION: Long = 1
        public const val FILE_NAME: String = "bill-outbox.json"
    }
}

/**
 * The declined payments this account dismissed on this device (`filesDir/bill-dismissed.json`; iOS `persistDismissed` and
 * `loadDismissed`, ServicesSharedBills.swift): `{"v":1,"scope":"<user id>","ids":[…]}`. Another account's isn't read,
 * and sign-out deletes it.
 */
public class BillDismissed(
    private val file: File,
) {
    public fun read(scope: String): Set<UUID> {
        if (scope == ClearList.GUEST_SCOPE) return emptySet()
        val json = readJson(file) ?: return emptySet()
        if (BillWire.int64(json["v"]) != VERSION || BillWire.string(json["scope"]) != scope) return emptySet()
        return (json["ids"] as? JsonArray).orEmpty().mapNotNull { BillWire.uuid(it) }.toSet()
    }

    public fun write(
        scope: String,
        ids: Set<UUID>,
    ) {
        if (scope == ClearList.GUEST_SCOPE) return
        val json =
            buildJsonObject {
                put("v", VERSION)
                put("scope", scope)
                put("ids", JsonArray(ids.map { Ids.wire(it) }.sorted().map(::JsonPrimitive)))
            }
        writeAtomically(file, json.toString())
    }

    public fun delete() {
        file.delete()
    }

    public companion object {
        public const val VERSION: Long = 1
        public const val FILE_NAME: String = "bill-dismissed.json"
    }
}

/**
 * The bills' read cache (`cacheDir/bills/<list>.json`; iOS `writeCache`/`loadCache`, ServicesSharedBills.swift):
 * `{"v":1,"scope":"<user id>","fetchedAt":<epoch s>,"rows":{"bills":[…],"bill_lines":[…],…}}`, the raw server rows (never the
 * unsent ops), written after each pull and read when a bill screen opens with nothing in memory. Another account's cache is
 * never read.
 */
public class BillCache(
    private val directory: File,
) {
    public fun file(listId: UUID): File = File(directory, "${Ids.wire(listId)}.json")

    public fun write(
        listId: UUID,
        scope: String,
        fetchedAt: Long,
        tables: BillTables,
    ) {
        if (scope == ClearList.GUEST_SCOPE) return
        val json =
            buildJsonObject {
                put("v", VERSION)
                put("scope", scope)
                put("fetchedAt", fetchedAt)
                put("rows", tables.json())
            }
        writeAtomically(file(listId), json.toString())
    }

    public fun read(
        listId: UUID,
        scope: String,
    ): BillTables? {
        val json = readJson(file(listId)) ?: return null
        if (BillWire.int64(json["v"]) != VERSION || BillWire.string(json["scope"]) != scope) return null
        return (json["rows"] as? JsonObject)?.let(BillTables::from)
    }

    /** One list's cache: a list the user is no longer on (iOS `forget`, ServicesSharedBills.swift:2546). */
    public fun remove(listId: UUID) {
        file(listId).delete()
    }

    /** Every list's cache (sign-out, an account switch, account deletion). */
    public fun clear() {
        directory.deleteRecursively()
    }

    public companion object {
        public const val VERSION: Long = 1
        public const val DIRECTORY_NAME: String = "bills"
    }
}

/** A JSON object from [file], or null when it's missing or unreadable (the bills' and the votes' files). */
internal fun readJson(file: File): JsonObject? =
    try {
        SyncJson.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

/** Keeps the [limit] `.json` files of [directory] with the newest [stamp]s, then the last by name (the weather's and the previews'). */
internal fun pruneJsonFiles(
    directory: File,
    limit: Int,
    stamp: (File) -> Long,
) {
    val files = directory.listFiles { file -> file.extension == "json" } ?: return
    if (files.size <= limit) return
    val oldestFirst =
        files
            .map { file -> Triple(stamp(file), file.name, file) }
            .sortedWith(compareBy<Triple<Long, String, File>> { it.first }.thenBy { it.second })
    for ((_, _, file) in oldestFirst.take(files.size - limit)) file.delete()
}

/** [text] into [target] through a temporary file and a rename (the bills' and the votes' files). */
internal fun writeAtomically(
    target: File,
    text: String,
) {
    try {
        AtomicFiles.write(target, text.toByteArray(Charsets.UTF_8), retryAfterDelete = true)
    } catch (_: IOException) {
        // A full or read-only disk: what's in memory still goes; the next change writes again.
    }
}

/**
 * Shared-list bills (iOS `SharedBills`, ServicesSharedBills.swift:612-2582): the [BillStore] for a shared list, its
 * read cache and its offline outbox. One per process ([SharedListSyncEngine] feeds it realtime rows and calls it on
 * channel joins, reconnects and the account's lifecycle). Confine [scope] to one dispatcher (the main one), as iOS keeps
 * it on the main actor.
 */
public class SharedBills(
    private val auth: AuthClient,
    private val rest: SupabaseRest,
    private val rpc: SupabaseRpc,
    private val scope: CoroutineScope,
    private val outboxFile: BillOutbox,
    private val cache: BillCache,
    /** Waits [Duration] and answers whether to go on (false once cancelled); tests pass their own, with [now]. */
    private val sleep: suspend (Duration) -> Boolean = {
        delay(it)
        true
    },
    private val now: () -> Instant = Instant::now,
    /** The device's time zone, read at each use so a change of zone is followed: a template is due on the device's own date (§2.8). */
    private val deviceZone: DeviceZone = DeviceZone.system,
) : BillStore,
    PaymentAnswering {
    private val available = MutableStateFlow<Boolean?>(null)
    private val balances = MutableStateFlow<Boolean?>(null)
    private val extras = MutableStateFlow<Boolean?>(null)

    // A list's bills, settlements, templates and declined payments (iOS :619-638). A read goes through [read], which rebuilds
    // the lists realtime rows changed first; the screens are told of a change only when the list's value changed: at once for
    // this phone's changes and a pull's, and for the server's rows at most every [REALTIME_BURST] of a realtime burst. The
    // values are private so that nothing reads them without the catch-up.
    private val billValues = ListValues<List<BillSnapshot>>()
    private val settlementValues = ListValues<List<BillSettlementSnapshot>>()
    private val recurrenceValues = ListValues<List<RecurrenceSnapshot>>()
    private val declinedValues = ListValues<List<BillSettlementSnapshot>>()
    private val dismissedState = MutableStateFlow<Set<UUID>>(emptySet())
    private val pulledState = MutableStateFlow<Map<UUID, Instant>>(emptyMap())
    private val promptState = MutableStateFlow<SettlementPromptRequest?>(null)
    private val error = MutableStateFlow<BillSyncError?>(null)
    private val dismissedFile = BillDismissed(outboxFile.dismissedFile())

    /** The payments the recipient's prompt asked about this session (§9.10), forgotten with the account (iOS `PaymentPromptMemory`). */
    public val promptMemory: PaymentPromptMemory = PaymentPromptMemory()

    /** Whether the server has bills: null until the probe answers (or after an inconclusive one). */
    public val isAvailable: StateFlow<Boolean?> = available.asStateFlow()

    /**
     * Each list's bills, newest first, with this device's unsent changes, as the screens are told them: a realtime burst's rows
     * once the burst has passed. A list's bills now are [billsNow].
     */
    public val billsByList: Flow<Map<UUID, List<BillSnapshot>>> = billValues.told

    /** Each list's settlements (M8 builds their UI), told as [billsByList] is; now: [settlements]. */
    public val settlementsByList: Flow<Map<UUID, List<BillSettlementSnapshot>>> = settlementValues.told

    /**
     * Whether the server has M8's balances (`20261107170000`; the second probe, §8.1): null until it answers. While it isn't
     * true there are no templates, groups, converted plans, payment links or quick expenses on shared lists; once it's
     * false, no shared Mark as Paid either (such a server would count it at once).
     */
    public val balancesAvailable: StateFlow<Boolean?> = balances.asStateFlow()

    /**
     * Whether the server has M9d's bill extras (`20261107200000_bill_extras`; the third probe, §1.6.3): null until it answers.
     * Grocery splits and "I didn't have any" wait for it to be true; marks already held still show.
     */
    public val extrasAvailable: StateFlow<Boolean?> = extras.asStateFlow()

    /** Each list's live recurring templates (M8 §7), by name, told as [billsByList] is; now: [recurrences]. */
    public val recurrencesByList: Flow<Map<UUID, List<RecurrenceSnapshot>>> = recurrenceValues.told

    /**
     * Each list's payments declined in the last 30 days (§8.2), newest first, told as [billsByList] is: [declined] is the part
     * to tell this user, now.
     */
    public val declinedByList: Flow<Map<UUID, List<BillSettlementSnapshot>>> = declinedValues.told

    /** Declined payments this account dismissed on this device ("Dismiss", §9.3). */
    public val dismissedDeclined: StateFlow<Set<UUID>> = dismissedState.asStateFlow()

    /** Each list's latest successful pull this session ("Showing what this phone last saw.", §9.3). */
    public val lastPulled: StateFlow<Map<UUID, Instant>> = pulledState.asStateFlow()

    /** A payment to confirm instead of recording it again (§9.10), set after the refusal's pull. */
    public val confirmRequest: StateFlow<SettlementPromptRequest?> = promptState.asStateFlow()

    /** The outbox's latest refusal, explained. */
    public val lastError: StateFlow<BillSyncError?> = error.asStateFlow()

    /**
     * The device user's role on a list, from its local copy (a stop has its trip's role). Set by [SharedListSyncEngine].
     */
    public var listRole: suspend (UUID) -> ShareRole? = { null }

    /** Called when the probe finds bills available: the engine joins the bill bindings and pulls. */
    public var onAvailable: (() -> Unit)? = null

    /** The server's rows per list (pull, realtime, accepted writes). */
    private val serverRows = HashMap<UUID, BillTables>()

    /** Unsent writes, oldest first (persisted). */
    private val ops = ArrayList<BillOp>()
    private var inFlightOpId: UUID? = null
    private var flushJob: Job? = null
    private var retryJob: Job? = null
    private var failures = 0
    private var probeJob: Job? = null

    /** Realtime changes and accepted writes' rows that arrived while each list's pull ran, replayed after it. */
    private val pullBuffers = HashMap<UUID, MutableList<RealtimePostgresChange>>()

    /** The pull under way per list (its token): a list forgotten meanwhile isn't put back when it ends. */
    private val pullsRunning = HashMap<UUID, UUID>()
    private val pullsOwed = HashSet<UUID>()

    /** Lists whose rows the stamp couldn't order, waiting for their pull to be launched. */
    private val pullsRequested = HashSet<UUID>()

    /** Counts pulls as they start ([pullMark]); [pullStarts] is each list's latest. */
    private var pullCount = 0
    private val pullStarts = HashMap<UUID, Int>()

    /** Bills this session asked list-notify to announce. */
    private val announced = HashSet<UUID>()
    private val tasks = LinkedHashMap<UUID, Job>()

    /** What's shown per list (server rows with the unsent ops on top), for a payment's rows taken back. */
    private val shown = HashMap<UUID, BillTables>()

    /** Recurring bills asked for this session, per template ([RECURRING_PER_SESSION]). */
    private val recurringAsks = HashMap<UUID, Int>()

    /** The server has no `clearlist_add_recurring_bill` (404 PGRST202): nothing is asked this session. */
    private var recurringUnavailable = false
    private val materializing = HashSet<UUID>()
    private val materializeOwed = HashSet<UUID>()

    /** Lists realtime rows changed since their last rebuild ([rebuildAfterBurst]; iOS `stale`). */
    private val stale = LinkedHashSet<UUID>()
    private var burstJob: Job? = null

    init {
        loadOutbox()
        loadDismissed()
    }

    private val me: String? get() = auth.currentUserId?.lowercase()
    private val accountScope: String get() = auth.accountScope

    /** The unsent writes, oldest first. */
    internal val outbox: List<BillOp> get() = ops.toList()

    // Reading

    override fun observeBills(listId: UUID): Flow<List<BillSnapshot>> = billValues.told.map { it[listId].orEmpty() }.distinctUntilChanged()

    override fun observeBill(id: UUID): Flow<BillSnapshot?> =
        billValues.told
            .map { lists -> lists.values.firstNotNullOfOrNull { bills -> bills.firstOrNull { it.id == id } } }
            .distinctUntilChanged()

    override suspend fun bills(listId: UUID): List<BillSnapshot> = billsNow(listId)

    override suspend fun bill(id: UUID): BillSnapshot? = billNow(id)

    /** The list's bills now (iOS `bills(listID:)`). */
    public fun billsNow(listId: UUID): List<BillSnapshot> = read(billValues)[listId].orEmpty()

    /** A bill now, from any list (iOS `bill(id:)`). */
    public fun billNow(id: UUID): BillSnapshot? =
        read(billValues).all.values.firstNotNullOfOrNull { bills -> bills.firstOrNull { it.id == id } }

    public fun settlements(listId: UUID): List<BillSettlementSnapshot> = read(settlementValues)[listId].orEmpty()

    /** Whether the device's user can start bills on the list: its owners and editors ("Scan Bill"; iOS `canCreate`, :552-555). */
    public suspend fun canCreate(listId: UUID): Boolean =
        available.value == true && me != null && listRole(listId).let { it == ShareRole.OWNER || it == ShareRole.EDITOR }

    private suspend fun isMember(listId: UUID?): Boolean {
        listId ?: return false
        return listRole(listId).let { it == ShareRole.OWNER || it == ShareRole.EDITOR || it == ShareRole.VIEWER }
    }

    /** Its creator, the member who paid and the list's owner manage a bill, while still on the list (iOS `canManage`, :562-566). */
    override suspend fun canManage(bill: BillSnapshot): Boolean {
        val me = me ?: return false
        if (!isMember(bill.listId)) return false
        return bill.createdBy == me || bill.payer?.userId == me || bill.listId?.let { listRole(it) } == ShareRole.OWNER
    }

    override suspend fun canClaim(
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean {
        if (!bill.isOpen) return false
        val person = bill.participant(participant) ?: return false
        val me = me ?: return false
        if (!isMember(bill.listId)) return false
        return person.userId == me || canManage(bill)
    }

    override fun myParticipantId(bill: BillSnapshot): UUID? = bill.myParticipant(me)?.id

    /**
     * On an extras server (§1.6.3), an open bill of a list the device's user is on: their own place, or as one of its managers a
     * guest's or a former member's (never another member's, M9d §2.1; iOS `canMarkHadNone`).
     */
    override suspend fun canMarkHadNone(
        participant: UUID,
        bill: BillSnapshot,
    ): Boolean {
        if (extras.value != true || !bill.isOpen || me == null || !isMember(bill.listId)) return false
        return BillRules.canMarkHadNone(participant, bill, myParticipantId(bill), canManage(bill))
    }

    /**
     * Whether a grocery receipt can be split on the list (M9d §1.2 conditions 2-3): an extras server, and the device's user can
     * start bills there (iOS `canSplitReceipts`).
     */
    public suspend fun canSplitReceipts(listId: UUID): Boolean = extras.value == true && canCreate(listId)

    /** The list's live bill splitting [receiptId] (M9d §1.2, "already split"), if it has one (iOS `split(receiptID:listID:)`). */
    public fun split(
        receiptId: UUID,
        listId: UUID,
    ): BillSnapshot? = billsNow(listId).firstOrNull { it.receiptId == receiptId }

    // Changes (BillStore; iOS :575-780)

    override suspend fun create(
        draft: BillDraft,
        listId: UUID?,
        people: List<BillPerson>,
        payer: BillPerson?,
        mode: BillMode,
    ): BillSnapshot {
        val me = me
        if (listId == null || me == null || available.value != true) throw BillStoreError.Unavailable()
        if (!canCreate(listId)) throw BillStoreError.Forbidden()
        draft.receiptId?.let { receipt ->
            if (extras.value != true) throw BillStoreError.Unavailable()
            if (split(receipt, listId) != null) throw BillStoreError.AlreadySplit()
        }
        val bounded = draft.bounded()
        val participants = mutableListOf<BillSnapshot.Participant>()
        val ids = HashMap<BillPerson, UUID>()

        fun add(person: BillPerson) {
            val key: BillPerson
            val kind: BillSnapshot.Participant.Kind
            var name: String? = null
            when (person) {
                BillPerson.Me -> {
                    key = BillPerson.Member(me)
                    kind = BillSnapshot.Participant.Kind.Member(me)
                }
                is BillPerson.Member -> {
                    key = BillPerson.Member(person.userId.lowercase())
                    kind = BillSnapshot.Participant.Kind.Member(person.userId.lowercase())
                }
                is BillPerson.Guest -> {
                    val guest = BillRules.guestName(person.name) ?: return
                    key = BillPerson.Guest(guest)
                    kind = BillSnapshot.Participant.Kind.Guest
                    name = guest
                }
            }
            if (ids[key] != null) return
            val participant = BillSnapshot.Participant(UUID.randomUUID(), kind, name, participants.size)
            participants += participant
            ids[key] = participant.id
        }
        add(BillPerson.Me)
        people.forEach(::add)
        val payerId =
            when (payer) {
                BillPerson.Me -> ids[BillPerson.Member(me)]
                is BillPerson.Member -> ids[BillPerson.Member(payer.userId.lowercase())]
                is BillPerson.Guest -> BillRules.guestName(payer.name)?.let { ids[BillPerson.Guest(it)] }
                null -> null
            }
        var bill =
            BillSnapshot(
                id = UUID.randomUUID(),
                listId = listId,
                createdBy = me,
                source = bounded.source,
                receiptId = bounded.receiptId,
                mode = mode,
                payerParticipantId = payerId,
                currency = bounded.currency,
                merchant = bounded.merchant,
                billDate = bounded.billDate,
                service = bounded.service,
                tip = bounded.tip,
                tax = bounded.tax,
                discount = bounded.discount,
                receiptTotalMinor = bounded.receiptTotalMinor,
                lines =
                    bounded.lines.mapIndexed { index, line ->
                        BillSnapshot.Line(line.id, line.name, line.quantity, line.unitPriceMinor, line.totalMinor, index)
                    },
                participants = participants,
            )
        val prefilled =
            BillRules.prefilling(bounded, bill) { person ->
                when (person) {
                    BillPerson.Me -> ids[BillPerson.Member(me)]
                    is BillPerson.Member -> ids[BillPerson.Member(person.userId.lowercase())]
                    is BillPerson.Guest -> BillRules.guestName(person.name)?.let { ids[BillPerson.Guest(it)] }
                }
            }
        bill = prefilled.bill
        BillRules.requireWithinBounds(bill)

        val billId = Ids.wire(bill.id)
        enqueue(BillOp(BillOp.Kind.INSERT, "bills", billId, listId, bill.id, BillWire.billInsert(bill, listId)))
        val peopleRows = bill.participants.map { BillWire.participantInsert(it, bill.id) }
        if (peopleRows.isNotEmpty()) {
            val first = BillWire.string(peopleRows[0]["id"]) ?: billId
            enqueue(BillOp(BillOp.Kind.INSERT_MANY, "bill_participants", first, listId, bill.id, JsonArray(peopleRows)))
        }
        val lineRows = bill.lines.map { BillWire.lineInsert(it, bill.id) }
        if (lineRows.isNotEmpty()) {
            val first = BillWire.string(lineRows[0]["id"]) ?: billId
            enqueue(BillOp(BillOp.Kind.INSERT_MANY, "bill_lines", first, listId, bill.id, JsonArray(lineRows)))
        }
        bill.payerParticipantId?.let { payerPlace ->
            val body = buildJsonObject { put("payer_participant_id", Ids.wire(payerPlace)) }
            enqueue(BillOp(BillOp.Kind.PATCH, "bills", billId, listId, bill.id, body))
        }
        for (claim in prefilled.claims) {
            val rowId = "${Ids.wire(claim.lineId)}:${Ids.wire(claim.participantId)}"
            enqueue(BillOp(BillOp.Kind.CLAIM, "bill_claims", rowId, listId, bill.id, BillWire.claimBody(claim)))
        }
        changed(listId)
        announceIfNeeded(bill.id)
        return billNow(bill.id) ?: bill
    }

    override suspend fun setClaims(
        claims: List<BillMath.Claim>,
        bill: UUID,
    ) {
        val current = existing(bill)
        BillRules.requireOpen(current)
        for (claim in claims) if (!canClaim(claim.participantId, current)) throw BillStoreError.Forbidden()
        BillRules.applyingClaims(claims, current)
        val listId = current.listId ?: throw BillStoreError.NotFound()
        for (claim in claims) {
            val rowId = "${Ids.wire(claim.lineId)}:${Ids.wire(claim.participantId)}"
            enqueue(BillOp(BillOp.Kind.CLAIM, "bill_claims", rowId, listId, bill, BillWire.claimBody(claim)))
        }
        changed(listId)
    }

    /**
     * The mark op (M9d §2.4): a `claim` op on the pair whose body carries `had_none` ([BillWire.markBody]), so it coalesces with the
     * pair's claims (the last one wins, in place). Waits for the extras probe. A mark refused for someone else's place (`42501`
     * "Only they can say they had none") reads "You can't change this bill." (iOS `setHadNone`).
     */
    override suspend fun setHadNone(
        hadNone: Boolean,
        line: UUID,
        participant: UUID,
        bill: UUID,
    ) {
        val current = existing(bill)
        if (extras.value != true) throw BillStoreError.Unavailable()
        BillRules.requireOpen(current)
        val listId = current.listId
        if (current.line(line) == null || current.participant(participant) == null || listId == null) throw BillStoreError.NotFound()
        val allowed = if (hadNone) canMarkHadNone(participant, current) else canClaim(participant, current)
        if (!allowed) throw BillStoreError.Forbidden()
        if (BillRules.hasHadNone(hadNone, line, participant, current)) return
        val rowId = "${Ids.wire(line)}:${Ids.wire(participant)}"
        enqueue(BillOp(BillOp.Kind.CLAIM, "bill_claims", rowId, listId, bill, BillWire.markBody(line, participant, hadNone)))
        changed(listId)
    }

    override suspend fun update(bill: BillSnapshot) {
        val current = managed(bill.id)
        BillRules.requireOpen(current)
        var updated = BillRules.header(bill, current)
        val payer = updated.payerParticipantId
        if (payer != null && updated.participant(payer) == null) updated = updated.copy(payerParticipantId = current.payerParticipantId)
        BillRules.requireWithinBounds(updated)
        val listId = current.listId ?: throw BillStoreError.NotFound()
        val patch = BillWire.billPatch(current, updated)
        if (patch.isNotEmpty()) enqueue(BillOp(BillOp.Kind.PATCH, "bills", Ids.wire(current.id), listId, current.id, patch))
        if (updated.payerParticipantId != current.payerParticipantId) {
            val body = buildJsonObject { put("payer_participant_id", updated.payerParticipantId?.let(Ids::wire)) }
            enqueue(BillOp(BillOp.Kind.PATCH, "bills", Ids.wire(current.id), listId, current.id, body))
        }
        changed(listId)
    }

    override suspend fun addParticipant(
        person: BillPerson,
        bill: UUID,
    ): UUID {
        val current = existing(bill)
        BillRules.requireOpen(current)
        val me = me
        val listId = current.listId
        if (me == null || listId == null || !isMember(listId)) throw BillStoreError.Forbidden()
        var name: String? = null
        val kind: BillSnapshot.Participant.Kind =
            when (person) {
                BillPerson.Me -> BillSnapshot.Participant.Kind.Member(me)
                is BillPerson.Member -> BillSnapshot.Participant.Kind.Member(person.userId.lowercase())
                is BillPerson.Guest -> {
                    name = BillRules.guestName(person.name) ?: throw BillStoreError.NotFound()
                    BillSnapshot.Participant.Kind.Guest
                }
            }
        if (kind is BillSnapshot.Participant.Kind.Member) {
            current.participants.firstOrNull { it.userId == kind.userId }?.let { return it.id }
        }
        // Members join themselves; anyone else is added by a manager.
        if (kind != BillSnapshot.Participant.Kind.Member(me) && !canManage(current)) throw BillStoreError.Forbidden()
        if (current.participants.size >= ServerBounds.BILL_MAX_PEOPLE) throw BillStoreError.TooManyPeople()
        val participant =
            BillSnapshot.Participant(UUID.randomUUID(), kind, name, BillRules.nextPosition(current.participants.map { it.position }))
        val row = BillWire.participantInsert(participant, bill)
        enqueue(BillOp(BillOp.Kind.INSERT_MANY, "bill_participants", Ids.wire(participant.id), listId, bill, JsonArray(listOf(row))))
        changed(listId)
        announceIfNeeded(bill)
        return participant.id
    }

    override suspend fun removeParticipant(
        participant: UUID,
        bill: UUID,
    ) {
        val current = existing(bill)
        BillRules.requireOpen(current)
        val person = current.participant(participant) ?: throw BillStoreError.NotFound()
        val listId = current.listId ?: throw BillStoreError.NotFound()
        val leaving = person.userId != null && person.userId == me && isMember(listId)
        if (!leaving && !canManage(current)) throw BillStoreError.Forbidden()
        if (current.payerParticipantId == participant) throw BillStoreError.ChoosePayerFirst()
        tombstone("bill_participants", Ids.wire(participant), listId, bill)
    }

    override suspend fun addLine(
        line: BillDraft.Line,
        bill: UUID,
    ): UUID {
        val current = managed(bill)
        BillRules.requireOpen(current)
        val listId = current.listId ?: throw BillStoreError.NotFound()
        val new =
            BillSnapshot.Line(
                line.id,
                line.name,
                line.quantity,
                line.unitPriceMinor,
                line.totalMinor,
                BillRules.nextPosition(current.lines.map { it.position }),
            )
        val bounded = BillRules.boundedLine(new) ?: throw BillStoreError.NotFound()
        BillRules.requireWithinBounds(current.copy(lines = current.lines + bounded))
        val row = BillWire.lineInsert(bounded, bill)
        enqueue(BillOp(BillOp.Kind.INSERT_MANY, "bill_lines", Ids.wire(line.id), listId, bill, JsonArray(listOf(row))))
        changed(listId)
        announceIfNeeded(bill)
        return line.id
    }

    override suspend fun updateLine(
        line: BillSnapshot.Line,
        bill: UUID,
    ) {
        val current = managed(bill)
        BillRules.requireOpen(current)
        val existingLine = current.line(line.id)
        val listId = current.listId
        val bounded = BillRules.boundedLine(line)
        if (existingLine == null || listId == null || bounded == null) throw BillStoreError.NotFound()
        BillRules.requireQuantityHoldsClaims(bounded, current)
        BillRules.requireWithinBounds(current.copy(lines = current.lines.map { if (it.id == line.id) bounded else it }))
        val patch = BillWire.linePatch(existingLine, bounded)
        if (patch.isEmpty()) return
        enqueue(BillOp(BillOp.Kind.PATCH, "bill_lines", Ids.wire(line.id), listId, bill, patch))
        changed(listId)
    }

    override suspend fun removeLine(
        line: UUID,
        bill: UUID,
    ) {
        val current = managed(bill)
        BillRules.requireOpen(current)
        val listId = current.listId
        if (current.line(line) == null || listId == null) throw BillStoreError.NotFound()
        tombstone("bill_lines", Ids.wire(line), listId, bill)
    }

    override suspend fun close(bill: UUID) {
        val current = managed(bill)
        val listId = current.listId
        if (!current.isOpen || listId == null) return
        enqueue(BillOp(BillOp.Kind.PATCH, "bills", Ids.wire(bill), listId, bill, buildJsonObject { put("status", "closed") }))
        changed(listId)
    }

    override suspend fun reopen(bill: UUID) {
        val current = managed(bill)
        val listId = current.listId
        if (current.isOpen || listId == null) return
        enqueue(BillOp(BillOp.Kind.PATCH, "bills", Ids.wire(bill), listId, bill, buildJsonObject { put("status", "open") }))
        changed(listId)
    }

    /** A soft delete: the bill goes for everyone on the list. */
    override suspend fun delete(bill: UUID) {
        val current = managed(bill)
        val listId = current.listId ?: throw BillStoreError.NotFound()
        tombstone("bills", Ids.wire(bill), listId, bill)
    }

    // Settlements (M8 builds the UI; iOS :782-824)

    /** Records who paid whom on a list ([listId]: the list, or a trip's root). [BillSettlementSnapshot.Party.Me] is this account. */
    public suspend fun addSettlement(
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        amountMinor: Long,
        currency: String,
        listId: UUID,
        billId: UUID?,
        settledAt: Instant? = null,
    ): UUID {
        val me = me
        if (available.value != true || me == null) throw BillStoreError.Unavailable()
        if (!isMember(listId)) throw BillStoreError.Forbidden()
        if (amountMinor !in 1..ServerBounds.BILL_MAX_MINOR) throw BillStoreError.TooLarge()
        val id = UUID.randomUUID()

        fun side(party: BillSettlementSnapshot.Party): Pair<String?, String?> =
            when (party) {
                BillSettlementSnapshot.Party.Me -> me to null
                is BillSettlementSnapshot.Party.Member -> party.userId.lowercase() to null
                is BillSettlementSnapshot.Party.Guest -> null to (BillRules.guestName(party.name) ?: throw BillStoreError.NotFound())
                BillSettlementSnapshot.Party.Former -> throw BillStoreError.Forbidden()
            }
        val (fromUser, fromGuest) = side(from)
        val (toUser, toGuest) = side(to)
        val row =
            BillRows.encode(
                BillSettlementInsertRow(
                    id = Ids.wire(id),
                    listId = Ids.wire(listId),
                    amountMinor = amountMinor,
                    currency = BillDraft.validCurrency(currency) ?: "GBP",
                    fromUserId = fromUser,
                    fromGuest = fromGuest,
                    toUserId = toUser,
                    toGuest = toGuest,
                    billId = billId?.let(Ids::wire),
                    settledAt = settledAt?.let(SupabaseTimestamp::format),
                ),
            )
        enqueue(BillOp(BillOp.Kind.INSERT, "bill_settlements", Ids.wire(id), listId, billId, row))
        changed(listId)
        return id
    }

    /**
     * Marks a settlement settled (or not, with null): M7's call, kept for its wire test. No screen calls it; an M8 server keeps
     * `settled_at` after insert. (M7's one-row delete went in the M8 milestone review: a payment is taken back whole, by its
     * group, through [remove].)
     */
    public fun setSettled(
        id: UUID,
        at: Instant?,
        listId: UUID,
    ) {
        if (settlements(listId).none { it.id == id }) throw BillStoreError.NotFound()
        val body = buildJsonObject { put("settled_at", at?.let(SupabaseTimestamp::format)) }
        enqueue(BillOp(BillOp.Kind.PATCH, "bill_settlements", Ids.wire(id), listId, null, body))
        changed(listId)
    }

    // Reading M8's rows (iOS :679-720)

    /** `BillStore`'s: shared settlements always have a list; none for no list. */
    override suspend fun settlements(listId: UUID?): List<BillSettlementSnapshot> = listId?.let { settlements(it) }.orEmpty()

    public fun recurrences(listId: UUID): List<RecurrenceSnapshot> = read(recurrenceValues)[listId].orEmpty()

    public fun recurrence(id: UUID): RecurrenceSnapshot? =
        read(recurrenceValues).all.values.firstNotNullOfOrNull { list -> list.firstOrNull { it.id == id } }

    /**
     * The declined payments of the last 30 days that the device's user paid or recorded and hasn't dismissed (the payer and the
     * recorder are told, §9.3).
     */
    public fun declined(listId: UUID): List<BillSettlementSnapshot> {
        val me = me ?: return emptyList()
        return read(declinedValues)[listId].orEmpty().filter { settlement ->
            settlement.id !in dismissedState.value &&
                (BillSettlementSnapshot.userId(settlement.from) == me || settlement.createdBy == me)
        }
    }

    /** Whether a pull of the list's bills succeeded this session (else they're what this phone last saw). */
    public fun hasPulled(listId: UUID): Boolean = listId in pulledState.value

    /**
     * Every row held of the payment [settlement] is part of (its group's, live or taken back, by id), or itself: as its rows are
     * now, a realtime burst's included (iOS `payment(of:)` catches up first, so a Remove confirmed mid-burst judges them).
     */
    public fun payment(settlement: BillSettlementSnapshot): List<BillSettlementSnapshot> {
        val group = settlement.groupId ?: return listOf(settlement)
        val listId = settlement.listId ?: return listOf(settlement)
        catchUp()
        val tables = shown[listId] ?: return listOf(settlement)
        val rows =
            tables
                .rows("bill_settlements")
                .filter { BillWire.uuid(it["group_id"]) == group }
                .mapNotNull(BillWire::settlement)
        return if (rows.isEmpty()) listOf(settlement) else rows.sortedBy { Ids.wire(it.id) }
    }

    /**
     * The live pending payments on [listIds] that the device's user is to confirm, one row per payment (a group's first by id),
     * oldest first: the recipient's prompt (§9.10).
     */
    public suspend fun toConfirm(listIds: List<UUID>): List<BillSettlementSnapshot> {
        val seen = HashSet<UUID>()
        return listIds
            .flatMap { settlements(it) }
            .filter { canAnswer(it) }
            .sortedWith(compareBy<BillSettlementSnapshot>({ it.createdAt ?: Instant.MIN }, { it.id.toString() }))
            .filter { seen.add(it.groupId ?: it.id) }
    }

    // Who may do what (M8 §3.4, §3.5; iOS :743-800)

    /** Quick expenses on a shared list wait for the M8 server (an M7 server's CHECK refuses `expense`). */
    public suspend fun canCreateExpense(listId: UUID): Boolean = balances.value == true && canCreate(listId)

    /**
     * Whether the device's user may record "from paid to" on the list: they're on the list and one of the two, or the list's
     * owner (M7's insert policy). Never once the server is known to lack M8 (§3.5.9).
     */
    public suspend fun canRecord(
        from: BillSettlementSnapshot.Party,
        to: BillSettlementSnapshot.Party,
        listId: UUID,
    ): Boolean {
        val me = me ?: return false
        if (!isMember(listId) || available.value == false || balances.value == false) return false
        val mine = listOf(from, to).any { it == BillSettlementSnapshot.Party.Me || BillSettlementSnapshot.userId(it) == me }
        return mine || listRole(listId) == ShareRole.OWNER
    }

    /**
     * Whether the device's user is the one who confirms this live pending payment (§3.5.2): its recipient, or for a converted
     * settle-up the person who didn't record it.
     */
    public suspend fun canAnswer(settlement: BillSettlementSnapshot): Boolean {
        val me = me ?: return false
        if (!isMember(settlement.listId) || settlement.status != BillSettlementStatus.PENDING || settlement.declinedAt != null) return false
        return settlement.confirmerId == me
    }

    /**
     * Taking a payment back (§3.5.4), allowed on every row: a pending one only by its recorder (Cancel Payment); a confirmed one by
     * its recipient, whoever confirmed it, or the list's owner (Remove Payment); a declined one by nobody. So the recorder of a
     * converted settle-up the other person confirmed can't (she received one row only).
     */
    override suspend fun canRemove(settlements: List<BillSettlementSnapshot>): Boolean {
        val me = me ?: return false
        if (settlements.isEmpty() || available.value == false) return false
        return settlements.all { settlement ->
            if (!isMember(settlement.listId) || settlement.declinedAt != null) return@all false
            when (settlement.status) {
                BillSettlementStatus.PENDING -> settlement.createdBy == me
                BillSettlementStatus.CONFIRMED ->
                    BillSettlementSnapshot.userId(settlement.to) == me ||
                        settlement.confirmedBy == me ||
                        settlement.listId?.let { listRole(it) } == ShareRole.OWNER
            }
        }
    }

    /**
     * Bringing a payment back (the toast's Undo): a pending one by its recorder; a confirmed one only by its recipient or whoever
     * confirmed it, never by the owner in that role (D34); a declined one by nobody.
     */
    override suspend fun canRestore(settlements: List<BillSettlementSnapshot>): Boolean {
        val me = me ?: return false
        if (settlements.isEmpty() || available.value == false) return false
        return settlements.all { settlement ->
            if (!isMember(settlement.listId) || settlement.declinedAt != null) return@all false
            when (settlement.status) {
                BillSettlementStatus.PENDING -> settlement.createdBy == me
                BillSettlementStatus.CONFIRMED -> BillSettlementSnapshot.userId(settlement.to) == me || settlement.confirmedBy == me
            }
        }
    }

    /** Templates are made by the list's owners and editors, on an M8 server. */
    public suspend fun canCreateRecurrence(listId: UUID): Boolean = balances.value == true && canCreate(listId)

    /** A template's managers: its creator, its paying member and the list's owner, while on the list. */
    public suspend fun canManage(recurrence: RecurrenceSnapshot): Boolean {
        val me = me ?: return false
        if (!isMember(recurrence.listId) || balances.value != true) return false
        return recurrence.createdBy == me ||
            (recurrence.payer as? RecurrenceSnapshot.Payer.Member)?.userId == me ||
            listRole(recurrence.listId) == ShareRole.OWNER
    }

    // Settle up (M8 §2.6, §3.5, §8.4; iOS :1053-1130)

    /**
     * Records a plan on a shared list (a trip's on its root): one row `{id, list_id, amount_minor, currency, from_*, to_*,
     * settled_at}`, or a group's rows in ONE POST, each with every party column (`null` where unset, so PostgREST sees one
     * shape), the group id and, for a converted plan, the paid fields. Never a status: the server decides it, and its returned
     * row replaces the guess shown meanwhile. While the balances probe hasn't answered, one row is queued as usual; a group
     * needs the M8 server.
     */
    override suspend fun record(
        plan: SettlementPlan,
        listId: UUID?,
    ): List<UUID> {
        val me = me
        if (listId == null || me == null || available.value == false || balances.value == false) throw BillStoreError.Unavailable()
        val grouped = plan.rows.size > 1 || plan.paid != null
        if (grouped && balances.value != true) throw BillStoreError.Unavailable()
        BillRules.requireRecordable(plan)
        if (!isMember(listId)) throw BillStoreError.PaymentForbidden()
        for (row in plan.rows) if (!canRecord(row.from, row.to, listId)) throw BillStoreError.PaymentForbidden()
        val group = if (grouped) plan.groupId ?: UUID.randomUUID() else null
        val settledAt = SupabaseTimestamp.format(now())

        fun side(party: BillSettlementSnapshot.Party): Pair<String?, String?> =
            when (party) {
                BillSettlementSnapshot.Party.Me -> me to null
                is BillSettlementSnapshot.Party.Member -> party.userId.lowercase() to null
                is BillSettlementSnapshot.Party.Guest -> null to (BillRules.guestName(party.name) ?: throw BillStoreError.PaymentRefused())
                BillSettlementSnapshot.Party.Former -> throw BillStoreError.PaymentRefused()
            }
        val ids = ArrayList<UUID>()
        val rows = ArrayList<JsonObject>()
        for (row in plan.rows) {
            val id = UUID.randomUUID()
            val (fromUser, fromGuest) = side(row.from)
            val (toUser, toGuest) = side(row.to)
            rows +=
                if (group == null) {
                    BillRows.encode(
                        BillSettlementInsertRow(
                            id = Ids.wire(id),
                            listId = Ids.wire(listId),
                            amountMinor = row.amountMinor,
                            currency = row.currency,
                            fromUserId = fromUser,
                            fromGuest = fromGuest,
                            toUserId = toUser,
                            toGuest = toGuest,
                            settledAt = settledAt,
                        ),
                    )
                } else {
                    BillRows.encode(
                        BillSettlementGroupRow(
                            id = Ids.wire(id),
                            listId = Ids.wire(listId),
                            amountMinor = row.amountMinor,
                            currency = row.currency,
                            settledAt = settledAt,
                            groupId = Ids.wire(group),
                            fromUserId = fromUser,
                            fromGuest = fromGuest,
                            toUserId = toUser,
                            toGuest = toGuest,
                            paidMinor = plan.paid?.minor,
                            paidCurrency = plan.paid?.currency,
                            fxDate = plan.paid?.fxDate,
                        ),
                    )
                }
            ids += id
        }
        if (group == null) {
            enqueue(BillOp(BillOp.Kind.INSERT, "bill_settlements", Ids.wire(ids[0]), listId, null, rows[0]))
        } else {
            enqueue(BillOp(BillOp.Kind.INSERT_MANY, "bill_settlements", Ids.wire(ids[0]), listId, null, JsonArray(rows)))
        }
        changed(listId)
        return ids
    }

    /**
     * Cancel (a pending one, its recorder) or undo (a confirmed one): `{deleted_at: now}`, by `group_id` for a group (one
     * request, every row: the server refuses a group taken back in part).
     */
    override suspend fun remove(settlements: List<BillSettlementSnapshot>) {
        takeBack(settlements, restore = false)
    }

    /** The toast's Undo of a cancel or a removal: `{deleted_at: null}`, the same way. */
    override suspend fun restore(settlements: List<BillSettlementSnapshot>) {
        takeBack(settlements, restore = true)
    }

    private suspend fun takeBack(
        settlements: List<BillSettlementSnapshot>,
        restore: Boolean,
    ) {
        if (available.value == false) throw BillStoreError.Unavailable()
        val first = settlements.firstOrNull() ?: throw BillStoreError.NotFound()
        val listId = first.listId ?: throw BillStoreError.NotFound()
        val group = first.groupId
        if (!settlements.all { it.groupId == group && it.listId == listId } || (group == null && settlements.size != 1)) {
            throw BillStoreError.PaymentForbidden()
        }
        val rows = if (group == null) settlements else payment(first)
        if (!(if (restore) canRestore(rows) else canRemove(rows))) throw BillStoreError.PaymentForbidden()
        val body = buildJsonObject { put("deleted_at", if (restore) null else SupabaseTimestamp.format(now())) }
        enqueue(BillOp(BillOp.Kind.PATCH, "bill_settlements", Ids.wire(group ?: first.id), listId, null, body, byGroup = group != null))
        changed(listId)
    }

    /** "Confirm" (§3.5.2): the `answer` op; the whole payment shows confirmed at once. */
    override suspend fun confirm(settlement: BillSettlementSnapshot): Unit = answer(settlement, confirm = true)

    /** "I haven't received it" / "Not Yet": final; the whole payment goes at once. */
    override suspend fun decline(settlement: BillSettlementSnapshot): Unit = answer(settlement, confirm = false)

    private suspend fun answer(
        settlement: BillSettlementSnapshot,
        confirm: Boolean,
    ) {
        if (available.value == false || balances.value == false) throw BillStoreError.Unavailable()
        val listId = settlement.listId
        if (listId == null || !canAnswer(settlement)) throw BillStoreError.PaymentForbidden()
        val body =
            buildJsonObject {
                put("settlementID", Ids.wire(settlement.id))
                put("confirm", confirm)
            }
        enqueue(BillOp(BillOp.Kind.ANSWER, "bill_settlements", Ids.wire(settlement.id), listId, null, body))
        changed(listId)
    }

    /** The prompt asked for by a refusal is showing (or was put off). */
    public fun clearConfirmRequest(request: SettlementPromptRequest) {
        if (promptState.value == request) promptState.value = null
    }

    /** "Dismiss" on declined payments: kept per account on this device. */
    public fun dismissDeclined(ids: List<UUID>) {
        val before = dismissedState.value
        val after = before + ids
        if (after.size == before.size) return
        dismissedState.value = after
        dismissedFile.write(accountScope, after)
    }

    // Recurring templates (M8 §7; iOS :1210-1318)

    /** A template's columns from a draft, checked and bounded (iOS `recurrenceColumns`, :574-607). */
    private class TemplateColumns(
        val name: String,
        val shares: List<BillRecurrenceShareRow>,
        val payerUserId: String?,
        val payerGuest: String?,
    )

    private fun templateColumns(
        draft: RecurrenceDraft,
        editing: RecurrenceSnapshot? = null,
    ): TemplateColumns {
        val me = me ?: throw BillStoreError.Unavailable()
        val today = RecurrenceDates.today(now(), deviceZone.current())
        val name = ServerBounds.billText(draft.name, ServerBounds.BILL_MERCHANT_LENGTH)
        if (draft.validate(today, editing).isNotEmpty() || name == null) throw BillStoreError.RecurrenceForbidden()
        val shares = ArrayList<BillRecurrenceShareRow>()
        val seen = HashSet<String>()
        val parts = draft.parts()
        for ((index, person) in draft.people.withIndex()) {
            val weight = draft.weights?.get(index) ?: 1L
            val share =
                when (person) {
                    BillPerson.Me -> BillRecurrenceShareRow(userId = me, weight = weight, parts = parts[index])
                    is BillPerson.Member ->
                        BillRecurrenceShareRow(
                            userId = person.userId.lowercase(),
                            weight = weight,
                            parts = parts[index],
                        )
                    is BillPerson.Guest -> {
                        val bounded = BillRules.guestName(person.name) ?: throw BillStoreError.RecurrenceForbidden()
                        BillRecurrenceShareRow(name = bounded, weight = weight, parts = parts[index])
                    }
                }
            val key = share.userId?.let { "m:$it" } ?: PartyKey.guestNorm(share.name.orEmpty())
            if (!seen.add(key)) throw BillStoreError.RecurrenceForbidden()
            shares += share
        }
        var payerUser: String? = null
        var payerGuest: String? = null
        when (val payer = draft.payer) {
            BillPerson.Me -> payerUser = me
            is BillPerson.Member -> payerUser = payer.userId.lowercase()
            is BillPerson.Guest -> payerGuest = BillRules.guestName(payer.name) ?: throw BillStoreError.RecurrenceForbidden()
            null -> Unit
        }
        return TemplateColumns(name, shares, payerUser, payerGuest)
    }

    private fun templateInsert(
        draft: RecurrenceDraft,
        columns: TemplateColumns,
        id: UUID,
        listId: UUID,
    ): JsonObject =
        BillRows.encode(
            BillRecurrenceInsertRow(
                id = Ids.wire(id),
                listId = Ids.wire(listId),
                name = columns.name,
                currency = draft.currency,
                amountMinor = draft.amountMinor,
                repeats = draft.repeats,
                anchorDate = draft.anchorDate,
                shares = columns.shares,
                paused = draft.paused,
                payerUserId = columns.payerUserId,
                payerGuest = columns.payerGuest,
            ),
        )

    /**
     * A new template on a shared list (owners and editors): `{id, list_id, name, currency, amount_minor, repeats, anchor_date,
     * shares, paused}` + the payer's column. Shown at once with its first date due.
     */
    public suspend fun createRecurrence(
        draft: RecurrenceDraft,
        listId: UUID,
    ): UUID {
        if (balances.value != true) throw BillStoreError.Unavailable()
        if (!canCreateRecurrence(listId)) throw BillStoreError.RecurrenceForbidden()
        if (recurrences(listId).size >= ServerBounds.RECURRENCE_MAX_PER_LIST) throw BillStoreError.TooManyRecurrences()
        val id = UUID.randomUUID()
        val row = templateInsert(draft, templateColumns(draft), id, listId)
        enqueue(BillOp(BillOp.Kind.INSERT, BillRows.RECURRENCES, Ids.wire(id), listId, null, row))
        changed(listId)
        return id
    }

    /**
     * Edits a template (its managers): only the changed columns, the payer's two together. A template's schedule (`repeats`,
     * `anchor_date`) is never edited in place (a moved anchor would back-fill or skip bills: BACKEND_REVIEW residual risk 6):
     * the template is replaced, the old one deleted and a new one made, whose id is returned. Bills already made stay.
     */
    public suspend fun updateRecurrence(
        draft: RecurrenceDraft,
        id: UUID,
    ): UUID {
        if (balances.value != true) throw BillStoreError.Unavailable()
        val current = recurrence(id)?.takeIf { canManage(it) } ?: throw BillStoreError.RecurrenceForbidden()
        val listId = current.listId
        if (draft.repeats != current.repeats || draft.anchorDate != current.anchorDate) {
            if (!canCreateRecurrence(listId)) throw BillStoreError.RecurrenceForbidden()
            val new = UUID.randomUUID()
            val row = templateInsert(draft, templateColumns(draft), new, listId)
            val gone = buildJsonObject { put("deleted_at", SupabaseTimestamp.format(now())) }
            enqueue(BillOp(BillOp.Kind.PATCH, BillRows.RECURRENCES, Ids.wire(id), listId, null, gone))
            enqueue(BillOp(BillOp.Kind.INSERT, BillRows.RECURRENCES, Ids.wire(new), listId, null, row))
            changed(listId)
            return new
        }
        val columns = templateColumns(draft, editing = current)
        val patch = LinkedHashMap<String, JsonElement>()
        if (columns.name != current.name) patch["name"] = JsonPrimitive(columns.name)
        if (draft.currency != current.currency) patch["currency"] = JsonPrimitive(draft.currency)
        if (draft.amountMinor != current.amountMinor) patch["amount_minor"] = JsonPrimitive(draft.amountMinor)
        if (draft.paused != current.paused) patch["paused"] = JsonPrimitive(draft.paused)
        val shares = columns.shares.map { RecurrenceSnapshot.Share(it.userId, it.name, it.weight, it.parts) }
        if (shares != current.shares) {
            patch["shares"] = JsonArray(columns.shares.map { SyncJson.encodeToJsonElement(BillRecurrenceShareRow.serializer(), it) })
        }
        val payer: RecurrenceSnapshot.Payer? =
            columns.payerUserId?.let { RecurrenceSnapshot.Payer.Member(it) }
                ?: columns.payerGuest?.let { RecurrenceSnapshot.Payer.Guest(it) }
        if (payer != current.payer) {
            patch["payer_user_id"] = columns.payerUserId?.let(::JsonPrimitive) ?: JsonNull
            patch["payer_guest"] = columns.payerGuest?.let(::JsonPrimitive) ?: JsonNull
        }
        if (patch.isEmpty()) return id
        enqueue(BillOp(BillOp.Kind.PATCH, BillRows.RECURRENCES, Ids.wire(id), listId, null, JsonObject(patch)))
        changed(listId)
        return id
    }

    /** Pause stops new bills; resuming skips the dates that passed meanwhile (the server moves on). */
    public suspend fun setPaused(
        paused: Boolean,
        recurrenceId: UUID,
    ) {
        if (balances.value != true) throw BillStoreError.Unavailable()
        val current = recurrence(recurrenceId)?.takeIf { canManage(it) } ?: throw BillStoreError.RecurrenceForbidden()
        if (current.paused == paused) return
        val body = buildJsonObject { put("paused", paused) }
        enqueue(BillOp(BillOp.Kind.PATCH, BillRows.RECURRENCES, Ids.wire(recurrenceId), current.listId, null, body))
        changed(current.listId)
    }

    /** A tombstone: no more bills; the ones made stay. */
    public suspend fun deleteRecurrence(id: UUID) {
        if (balances.value != true) throw BillStoreError.Unavailable()
        val current = recurrence(id)?.takeIf { canManage(it) } ?: throw BillStoreError.RecurrenceForbidden()
        tombstone(BillRows.RECURRENCES, Ids.wire(id), current.listId, null)
    }

    // Quick expenses (M8 §6; iOS :1366-1496)

    /** How a shared bill keeps a person: a member by their lowercase id ("You" is the device's member), a guest by their bounded name. */
    private fun place(person: BillPerson): BillRules.Place? {
        val me = me ?: return null
        return when (person) {
            BillPerson.Me -> BillRules.Place(BillPerson.Member(me), BillSnapshot.Participant.Kind.Member(me), null)
            is BillPerson.Member -> {
                val id = person.userId.lowercase()
                BillRules.Place(BillPerson.Member(id), BillSnapshot.Participant.Kind.Member(id), null)
            }
            is BillPerson.Guest -> {
                val name = BillRules.guestName(person.name) ?: return null
                BillRules.Place(BillPerson.Guest(name), BillSnapshot.Participant.Kind.Guest, name)
            }
        }
    }

    /**
     * In outbox order: the bill (`status: "open"`, `source: "expense"`), its people, its one line, one claim per person with
     * parts, the payer, then `{status: "closed"}` (a barrier). No announcement: it's closed, nobody picks. Waits for the M8
     * server (M7's CHECK refuses `expense`).
     */
    override suspend fun createExpense(
        expense: QuickExpense,
        listId: UUID?,
    ): BillSnapshot {
        val me = me
        if (listId == null || me == null || available.value != true || balances.value != true) throw BillStoreError.Unavailable()
        if (!canCreate(listId)) throw BillStoreError.Forbidden()
        // Under the id the sheet previewed it with, unless a bill has it (then its pennies may differ by one).
        val previewed = expense.billId?.takeIf { billNow(it) == null }
        val base = BillSnapshot(id = previewed ?: UUID.randomUUID(), listId = listId, createdBy = me)
        val placeId = previewed?.let { id -> { person: BillPerson -> ExpenseForm.placeId(id, person) } }
        val bill = BillRules.expense(expense, base, place = ::place, placeId = placeId).copy(status = BillStatus.OPEN)
        BillRules.requireWithinBounds(bill)
        val billId = Ids.wire(bill.id)
        enqueue(BillOp(BillOp.Kind.INSERT, "bills", billId, listId, bill.id, BillWire.billInsert(bill, listId)))
        val people = bill.participants.map { BillWire.participantInsert(it, bill.id) }
        enqueue(
            BillOp(
                BillOp.Kind.INSERT_MANY,
                "bill_participants",
                BillWire.string(people[0]["id"]) ?: billId,
                listId,
                bill.id,
                JsonArray(people),
            ),
        )
        val lines = bill.lines.map { BillWire.lineInsert(it, bill.id) }
        enqueue(BillOp(BillOp.Kind.INSERT_MANY, "bill_lines", BillWire.string(lines[0]["id"]) ?: billId, listId, bill.id, JsonArray(lines)))
        for (claim in bill.claims) {
            val rowId = "${Ids.wire(claim.lineId)}:${Ids.wire(claim.participantId)}"
            enqueue(BillOp(BillOp.Kind.CLAIM, "bill_claims", rowId, listId, bill.id, BillWire.claimBody(claim)))
        }
        bill.payerParticipantId?.let { payer ->
            enqueue(
                BillOp(
                    BillOp.Kind.PATCH,
                    "bills",
                    billId,
                    listId,
                    bill.id,
                    buildJsonObject { put("payer_participant_id", Ids.wire(payer)) },
                ),
            )
        }
        enqueue(BillOp(BillOp.Kind.PATCH, "bills", billId, listId, bill.id, buildJsonObject { put("status", "closed") }))
        changed(listId)
        return billNow(bill.id) ?: bill
    }

    /**
     * Managers only: `{status: "open"}` (a barrier, when it's closed), the changed header and line fields, the people who join,
     * absolute claims (0 for people taken out; what shrinks goes first, so no line is ever claimed past its whole on the way),
     * the payer, the places that go (after the payer moves off them and their claims are 0: the server refuses either the other
     * way round), then `{status: "closed"}` (a barrier).
     */
    override suspend fun updateExpense(
        expense: QuickExpense,
        bill: UUID,
    ) {
        val current = managed(bill)
        val listId = current.listId
        if (current.source != BillSource.EXPENSE || listId == null) throw BillStoreError.Forbidden()
        val updated = BillRules.expense(expense, current, place = ::place).copy(status = BillStatus.CLOSED)
        BillRules.requireWithinBounds(updated)
        val billId = Ids.wire(bill)

        fun queue(
            kind: BillOp.Kind,
            table: String,
            rowId: String,
            body: JsonElement,
        ) = enqueue(BillOp(kind, table, rowId, listId, bill, body))
        if (!current.isOpen) queue(BillOp.Kind.PATCH, "bills", billId, buildJsonObject { put("status", "open") })
        val header = BillWire.billPatch(current, updated)
        if (header.isNotEmpty()) queue(BillOp.Kind.PATCH, "bills", billId, header)
        val line = updated.lines[0]
        val old = current.line(line.id)
        if (old != null) {
            val patch = BillWire.linePatch(old, line)
            if (patch.isNotEmpty()) queue(BillOp.Kind.PATCH, "bill_lines", Ids.wire(line.id), patch)
        } else {
            queue(BillOp.Kind.INSERT_MANY, "bill_lines", Ids.wire(line.id), JsonArray(listOf(BillWire.lineInsert(line, bill))))
        }
        val joining = updated.participants.filter { current.participant(it.id) == null }.map { BillWire.participantInsert(it, bill) }
        BillWire
            .string(
                joining.firstOrNull()?.get("id"),
            )?.let { queue(BillOp.Kind.INSERT_MANY, "bill_participants", it, JsonArray(joining)) }

        // The claims: what was held (to 0) and what's wanted, each with its old parts.
        class Pair2(
            val claim: BillMath.Claim,
            val old: Long,
        )

        val pairs = LinkedHashMap<String, Pair2>()
        for (claim in current.claims) {
            pairs["${Ids.wire(claim.lineId)}:${Ids.wire(claim.participantId)}"] =
                Pair2(BillMath.Claim(claim.lineId, claim.participantId, 0), claim.parts)
        }
        for (claim in updated.claims) {
            val key = "${Ids.wire(claim.lineId)}:${Ids.wire(claim.participantId)}"
            pairs[key] = Pair2(claim, pairs[key]?.old ?: 0)
        }
        // What shrinks goes first, so no line is ever claimed past its whole on the way (`bill_claims_guard`).
        val ordered = pairs.entries.sortedWith(compareBy({ if (it.value.claim.parts > it.value.old) 1 else 0 }, { it.key }))
        for ((key, pair) in ordered) {
            if (pair.claim.parts == pair.old) continue
            if (updated.line(pair.claim.lineId) == null) continue // a line that goes takes its claims
            queue(BillOp.Kind.CLAIM, "bill_claims", key, BillWire.claimBody(pair.claim))
        }
        if (updated.payerParticipantId != current.payerParticipantId) {
            queue(
                BillOp.Kind.PATCH,
                "bills",
                billId,
                buildJsonObject { put("payer_participant_id", updated.payerParticipantId?.let(Ids::wire)) },
            )
        }
        for (person in current.participants) {
            if (updated.participant(person.id) == null) {
                queue(
                    BillOp.Kind.PATCH,
                    "bill_participants",
                    Ids.wire(person.id),
                    buildJsonObject { put("deleted_at", SupabaseTimestamp.format(now())) },
                )
            }
        }
        for (oldLine in current.lines) {
            if (updated.line(oldLine.id) == null) {
                queue(
                    BillOp.Kind.PATCH,
                    "bill_lines",
                    Ids.wire(oldLine.id),
                    buildJsonObject { put("deleted_at", SupabaseTimestamp.format(now())) },
                )
            }
        }
        queue(BillOp.Kind.PATCH, "bills", billId, buildJsonObject { put("status", "closed") })
        changed(listId)
    }

    // Change helpers

    /**
     * A bill on screen. Known bills (from memory or the cache) can change offline before this session's probe has
     * answered; only a server known to lack bills refuses (iOS `existing`, :830-836).
     */
    private fun existing(id: UUID): BillSnapshot {
        if (available.value == false) throw BillStoreError.Unavailable()
        return billNow(id) ?: throw BillStoreError.NotFound()
    }

    private suspend fun managed(id: UUID): BillSnapshot {
        val bill = existing(id)
        if (!canManage(bill)) throw BillStoreError.Forbidden()
        return bill
    }

    /** `{"deleted_at": now}`, whole seconds UTC. */
    private fun tombstone(
        table: String,
        rowId: String,
        listId: UUID,
        billId: UUID?,
    ) {
        enqueue(
            BillOp(BillOp.Kind.PATCH, table, rowId, listId, billId, buildJsonObject { put("deleted_at", SupabaseTimestamp.format(now())) }),
        )
        changed(listId)
    }

    /** Shows the change and sends it. */
    private fun changed(listId: UUID) {
        persistOutbox()
        rebuild(listId)
        launch { flush() }
    }

    // Announcing (M7 §4.3)

    /** Queues the announcement after everything queued for the bill, once per bill per session (iOS `announceIfNeeded`, :870-877). */
    private fun announceIfNeeded(id: UUID) {
        val bill = billNow(id) ?: return
        val listId = bill.listId ?: return
        if (!needsAnnouncement(bill, me) || id in announced) return
        if (ops.any { it.kind == BillOp.Kind.NOTIFY && it.billId == id }) return
        announced += id
        ops += BillOp(BillOp.Kind.NOTIFY, "bills", Ids.wire(id), listId, id, JsonObject(emptyMap()))
        persistOutbox()
        launch { flush() }
    }

    // Outbox: queueing and coalescing (M7 §7.3; iOS :879-960)

    /**
     * Adds [op] to the outbox, merging where that keeps the order safe:
     * - a patch merges into the bill's last waiting op when that op is a patch or insert of the same row that was never
     *   sent (later keys win), except that the payer never merges into an insert, and a barrier ([isBarrier]) neither
     *   merges nor is merged into;
     * - a claim replaces a waiting claim for the same line and participant in that op's place, unless an op on that line
     *   came after it (then the old one goes and the new one is appended).
     */
    private fun enqueue(op: BillOp) {
        when (op.kind) {
            BillOp.Kind.PATCH -> if (mergePatch(op)) return
            BillOp.Kind.CLAIM -> {
                val index = ops.indexOfFirst { it.kind == BillOp.Kind.CLAIM && it.rowId == op.rowId && it.id != inFlightOpId }
                if (index >= 0) {
                    val line = op.rowId.substringBefore(':')
                    val movedPast = ops.drop(index + 1).any { touchesLine(it, line) }
                    if (movedPast) {
                        ops.removeAt(index)
                        ops += op
                    } else {
                        ops[index] = ops[index].copy(body = op.body, attempts = 0)
                    }
                    return
                }
            }
            else -> Unit
        }
        ops += op
    }

    /**
     * True when [op] merged into the bill's last waiting op. A patch carrying `status` or `deleted_at` (close, reopen, a
     * tombstone) is a barrier: it never merges into an earlier op, and nothing merges into it. The server reads a close
     * or reopen with edits in one write as an edit of a closed bill and refuses all of it (`23514`, losing the edit), and
     * the write that deletes a closed bill may change nothing else (the M7 iOS client review's S1; the backend review;
     * iOS `isBarrier` and `enqueue`, :897-960).
     */
    private fun mergePatch(op: BillOp): Boolean {
        val body = op.body as? JsonObject ?: return false
        if (isBarrier(body)) return false
        val index = ops.indexOfLast { it.billId == op.billId && it.listId == op.listId && it.kind != BillOp.Kind.NOTIFY }
        if (index < 0) return false
        val target = ops[index]
        if (target.id == inFlightOpId || target.attempts != 0 || !writes(target, op.table, op.rowId)) return false
        if (target.kind == BillOp.Kind.PATCH && isBarrier(target.objectBody)) return false
        val noPayer = "payer_participant_id" !in body
        ops[index] =
            when {
                target.kind == BillOp.Kind.PATCH -> target.copy(body = JsonObject(target.objectBody + body))
                target.kind == BillOp.Kind.INSERT && noPayer -> target.copy(body = mergedRow(target.objectBody, body))
                target.kind == BillOp.Kind.INSERT_MANY && noPayer ->
                    target.copy(
                        body = JsonArray(target.rows.map { if (BillWire.lowerId(it["id"]) == op.rowId) mergedRow(it, body) else it }),
                    )
                else -> {
                    ops += op
                    return true
                }
            }
        return true
    }

    // Outbox: sending (iOS :962-1267)

    /**
     * Sends the outbox in order, one op at a time, while signed in; network trouble backs off (1, 2, 4, 8, 16, 30 s, then
     * 30 s) and is also retried on reconnect and foreground. A call while a run is going waits for it.
     */
    public suspend fun flush() {
        flushJob?.let {
            it.join()
            return
        }
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    runFlush()
                } finally {
                    if (flushJob === job) flushJob = null
                }
            }
        flushJob = job
        job.join()
    }

    /** A timer's flush: after the run that set it (which may still be ending), a run of its own. */
    private suspend fun flushAfterCurrent() {
        flushJob?.join()
        flush()
    }

    private sealed interface Sent {
        /** Accepted; the rows the write returned (`return=representation`; none for an ignored duplicate). */
        data class Accepted(
            val rows: List<JsonObject>,
        ) : Sent

        /** Not now: offline, a timeout, 5xx, 429. */
        data object Later : Sent

        /** Refused for good (400, 403, 404, 409, or a PATCH that matched no row): [code], [message] and [hint] are PostgREST's. */
        data class Refused(
            val code: String?,
            val message: String?,
            val hint: String? = null,
        ) : Sent

        /** An answer's RPC replied (M8 §3.20): its `status` and the payment's rows as stored. */
        data class Answered(
            val status: String,
            val rows: List<JsonObject>,
        ) : Sent

        /** The op was rewritten (a duplicate member remapped, a notify deferred): look again. */
        data object Rewritten : Sent
    }

    private suspend fun runFlush() {
        while (auth.isAuthenticated && !auth.hasPendingAccountDeletion && available.value == true && currentCoroutineContext().isActive) {
            val time = now()
            val op = ops.firstOrNull { it.notBefore?.let { notBefore -> notBefore <= time } ?: true }
            if (op == null) {
                wakeForDeferredNotify()
                return
            }
            val lease = auth.accountLease
            inFlightOpId = op.id
            val index = ops.indexOfFirst { it.id == op.id }
            if (index >= 0) ops[index] = ops[index].copy(attempts = ops[index].attempts + 1)
            persistOutbox()
            val sent = send(ops.firstOrNull { it.id == op.id } ?: op)
            inFlightOpId = null
            if (lease != auth.accountLease) return
            when (sent) {
                is Sent.Accepted -> {
                    failures = 0
                    accept(op, sent.rows)
                }
                Sent.Later -> {
                    failures += 1
                    scheduleRetry()
                    return
                }
                is Sent.Refused -> {
                    failures = 0
                    refuse(op, sent.code, sent.message, sent.hint)
                    // The account changed while the refusal's pull ran: the next account's outbox isn't this run's.
                    if (lease != auth.accountLease) return
                }
                is Sent.Answered -> {
                    failures = 0
                    answered(op, sent.status, sent.rows)
                    if (lease != auth.accountLease) return
                }
                Sent.Rewritten -> Unit
            }
        }
    }

    private fun scheduleRetry() {
        val delay = RETRY_DELAYS[(failures - 1).coerceIn(0, RETRY_DELAYS.size - 1)]
        startRetry(delay)
    }

    /** A notify waiting out its 429 sends once its time comes. */
    private fun wakeForDeferredNotify() {
        val next = ops.mapNotNull { it.notBefore }.minOrNull() ?: return
        val wait = java.time.Duration.between(now(), next)
        startRetry(if (wait.isNegative) Duration.ZERO else wait.toKotlinDuration())
    }

    private fun startRetry(delay: Duration) {
        retryJob?.cancel()
        lateinit var job: Job
        job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!sleep(delay) || !isActive) return@launch
                } finally {
                    if (retryJob === job) retryJob = null
                }
                flushAfterCurrent()
            }
        retryJob = job
        job.start()
    }

    /** What a reply means for the op (M7 §7.3's table); an accepted reply carries the rows it returned (iOS `classify`, :1058-1065). */
    private fun classify(reply: HttpResponse): Sent =
        when (reply.status) {
            in 200..299 -> Sent.Accepted(BillWire.parseRows(reply.body))
            401, 408, 425, 429, in 500..599 -> Sent.Later
            else -> Sent.Refused(BillWire.errorCode(reply.body), BillWire.errorMessage(reply.body), BillWire.errorHint(reply.body))
        }

    /**
     * Every write asks for the stored row back ([com.mwbm.clearlist.core.network.BillRows]' `return=representation`), so the
     * device holds the server's stamp of what it wrote (the echo rule, [BillWire.order]; iOS `send`, :1067-1105).
     */
    private suspend fun send(op: BillOp): Sent =
        try {
            when (op.kind) {
                BillOp.Kind.INSERT -> classify(rest.insertBillRow(op.table, op.objectBody))
                BillOp.Kind.INSERT_MANY -> sendGroups(op)
                BillOp.Kind.PATCH -> {
                    val outcome = classify(rest.patchBillRow(op.table, op.rowId, op.objectBody, op.byGroup))
                    // No row: RLS refused it.
                    if (outcome is Sent.Accepted && outcome.rows.isEmpty()) Sent.Refused(null, null) else outcome
                }
                BillOp.Kind.CLAIM -> classify(rest.upsertBillClaim(op.objectBody))
                BillOp.Kind.NOTIFY -> sendNotify(op)
                BillOp.Kind.ANSWER -> sendAnswer(op)
            }
        } catch (_: CancellationException) {
            // The account changed under the request, or the run was cancelled (then this rethrows).
            currentCoroutineContext().ensureActive()
            Sent.Later
        } catch (_: Exception) {
            Sent.Later
        }

    /**
     * An insert of many rows, one POST per column group: every group's returned rows, or the first group's refusal (a
     * duplicate member's 23505 is remapped instead; iOS `send(.insertMany)`, :1077-1089).
     */
    private suspend fun sendGroups(op: BillOp): Sent {
        val rows = mutableListOf<JsonObject>()
        // A payment's rows go in one request (the server refuses a group written by two, M8 §3.5.5).
        val replies =
            if (op.table ==
                "bill_settlements"
            ) {
                listOf(rest.insertBillRowsTogether(op.table, op.rows))
            } else {
                rest.insertBillRows(op.table, op.rows)
            }
        for (reply in replies) {
            val outcome = classify(reply)
            if (outcome is Sent.Refused && outcome.code == "23505" && op.table == "bill_participants") return remapDuplicateMembers(op)
            if (outcome !is Sent.Accepted) return outcome
            rows += outcome.rows
        }
        return Sent.Accepted(rows)
    }

    /** list-notify (M7 §4.3; iOS `sendNotify`, :1107-1120): a 429 waits its `retryAfter` (1-120 s) once; any other answer drops it. */
    private suspend fun sendNotify(op: BillOp): Sent {
        val reply =
            if (op.table == "bill_settlements") {
                // A payment's step (M8 §3.5.6): `{listId, kind: "settlement", settlementId}`, the same replies.
                val settlementId = Ids.parse(op.rowId) ?: return Sent.Accepted(emptyList())
                rpc.notifySettlement(op.listId, settlementId)
            } else {
                val billId = op.billId ?: return Sent.Accepted(emptyList())
                rpc.notifyBill(op.listId, billId)
            }
        val index = ops.indexOfFirst { it.id == op.id }
        if (reply.status != 429 || op.attempts > 1 || index < 0) return Sent.Accepted(emptyList())
        val wait = (BillWire.int64(jsonObjectOf(reply.body)?.get("retryAfter")) ?: 60).coerceIn(1, 120)
        ops[index] = ops[index].copy(notBefore = now().plusSeconds(wait))
        persistOutbox()
        return Sent.Rewritten
    }

    /**
     * `rpc/clearlist_confirm_settlement` or `rpc/clearlist_decline_settlement` `{"p_settlement": id}` (§3.20): 2xx carries
     * `{status, rows}`; anything else is read as any write's reply (404 PGRST202, an older server, is a refusal; network and
     * 5xx retry; iOS `sendAnswer`).
     */
    private suspend fun sendAnswer(op: BillOp): Sent {
        val confirm = (op.objectBody["confirm"] as? JsonPrimitive)?.booleanOrNull ?: false
        val name = if (confirm) "clearlist_confirm_settlement" else "clearlist_decline_settlement"
        val reply = rest.billRpc(name, buildJsonObject { put("p_settlement", op.rowId) })
        if (reply.status !in 200..299) return classify(reply)
        val body = jsonObjectOf(reply.body)
        return Sent.Answered(
            BillWire.string(body?.get("status")).orEmpty(),
            (body?.get("rows") as? JsonArray).orEmpty().mapNotNull {
                it as? JsonObject
            },
        )
    }

    /**
     * An answer's reply (§8.4): `confirmed` / `declined` are done (the stored rows go in by the echo rule) and announced to the
     * payer; `already` is done; decline's `confirmed` says "This payment was already confirmed."; `gone` says "This payment was
     * cancelled." and pulls; `forbidden` (or a reply this build doesn't know) is refused: "You can't change this payment.", pulled.
     */
    private suspend fun answered(
        op: BillOp,
        status: String,
        rows: List<JsonObject>,
    ) {
        if (ops.none { it.id == op.id }) return // its list was forgotten meanwhile
        val confirm = (op.objectBody["confirm"] as? JsonPrimitive)?.booleanOrNull ?: false
        when {
            (status == "confirmed" && confirm) || (status == "declined" && !confirm) -> {
                accept(op, rows)
                queueSettlementNotify(op.rowId, rows.firstNotNullOfOrNull { BillWire.uuid(it["list_id"]) } ?: op.listId)
            }
            status == "already" -> accept(op, rows)
            status == "confirmed" -> {
                accept(op, rows)
                explain(op, BillStoreError.PaymentConfirmed(), pull = false)
            }
            status == "gone" -> {
                accept(op, rows)
                explain(op, BillStoreError.PaymentGone(), pull = true)
            }
            else -> refuse(op, "42501", null)
        }
    }

    /** Shows [reason] for [op] (after pulling its list when [pull]), unless the account changed meanwhile. */
    private suspend fun explain(
        op: BillOp,
        reason: BillStoreError,
        pull: Boolean,
    ) {
        val lease = auth.accountLease
        if (pull) refresh(listOf(op.listId))
        if (lease != auth.accountLease) return
        error.value = BillSyncError(op.listId, op.billId, reason.message.orEmpty())
    }

    /** The `settlement` alert (list-notify, §3.12) for the payment [settlementId] is part of, queued after everything else, once. */
    private fun queueSettlementNotify(
        settlementId: String,
        listId: UUID,
    ) {
        if (ops.any { it.kind == BillOp.Kind.NOTIFY && it.table == "bill_settlements" && it.rowId == settlementId }) return
        ops += BillOp(BillOp.Kind.NOTIFY, "bill_settlements", settlementId, listId, null, JsonObject(emptyMap()))
        persistOutbox()
    }

    /**
     * After a payment's insert: when its stored rows came back pending and not yet announced, its alert to the one who confirms
     * it (a group once, by its first row's id). An ignored duplicate (its first send landed, the reply was lost) is judged by
     * the row held (iOS `announcePaymentIfNeeded`).
     */
    private fun announcePaymentIfNeeded(
        op: BillOp,
        stored: List<JsonObject>,
    ) {
        val ids = op.rows.mapNotNull { BillWire.lowerId(it["id"]) }.toSet()
        val candidates =
            if (stored.isEmpty()) {
                serverRows[op.listId]?.rows("bill_settlements").orEmpty().filter { BillWire.lowerId(it["id"]) in ids }
            } else {
                stored
            }
        val first =
            candidates
                .filter {
                    !BillWire.isTombstone(it) &&
                        BillSettlementStatus.fromRaw(BillWire.string(it["status"])) == BillSettlementStatus.PENDING &&
                        BillWire.string(it["notified_at"]) == null
                }.mapNotNull { BillWire.lowerId(it["id"]) }
                .sorted()
                .firstOrNull() ?: return
        queueSettlementNotify(first, op.listId)
    }

    /**
     * A duplicate member (`23505`: the same member added from two devices): the server's place is used instead of this
     * device's, in the snapshot and every later op; a place that was removed comes back (iOS `remapDuplicateMembers`,
     * :1122-1163).
     */
    private suspend fun remapDuplicateMembers(op: BillOp): Sent {
        val billId = op.billId ?: return Sent.Refused("23505", null)
        val reply = rest.fetchBillParticipants(Ids.wire(billId))
        if (reply.status !in 200..299) return classify(reply)
        val server = HashMap<String, Pair<String, Boolean>>()
        for (row in BillWire.parseRows(reply.body)) {
            val user = BillWire.lowerId(row["user_id"]) ?: continue
            val id = BillWire.lowerId(row["id"]) ?: continue
            server[user] = id to BillWire.isTombstone(row)
        }
        val remaining = mutableListOf<JsonObject>()
        val restores = mutableListOf<BillOp>()
        for (row in op.rows) {
            val user = BillWire.lowerId(row["user_id"])
            val local = BillWire.lowerId(row["id"])
            val match = user?.let(server::get)
            if (local == null || match == null || match.first == local) {
                remaining += row
                continue
            }
            remap(local, match.first, billId, op.id)
            if (match.second) {
                val restore = buildJsonObject { put("deleted_at", JsonNull) }
                restores += BillOp(BillOp.Kind.PATCH, "bill_participants", match.first, op.listId, billId, restore)
            }
        }
        val index = ops.indexOfFirst { it.id == op.id }
        if (index < 0) return Sent.Rewritten
        if (remaining.size == op.rows.size) return Sent.Refused("23505", null) // not a member duplicate
        if (remaining.isEmpty()) {
            ops.removeAt(index)
            ops.addAll(index, restores)
        } else {
            ops[index] = ops[index].copy(body = JsonArray(remaining), attempts = 0)
            ops.addAll(index + 1, restores)
        }
        persistOutbox()
        rebuild(op.listId)
        // The server's places show after a pull. A restore trims the returning place's claims on the server, so then the
        // pull waits for the restore to be accepted ([accept]), or it reads them untrimmed.
        if (restores.isEmpty()) requestPull(op.listId)
        return Sent.Rewritten
    }

    /** Replaces a participant id in the ops after [opId] (claims, the payer, a participant's PATCH; iOS `remap`, :1165-1187). */
    private fun remap(
        local: String,
        server: String,
        billId: UUID,
        opId: UUID,
    ) {
        val start = ops.indexOfFirst { it.id == opId }
        if (start < 0) return
        for (index in start + 1 until ops.size) {
            val op = ops[index]
            if (op.billId != billId) continue
            val body = op.body as? JsonObject
            ops[index] =
                when {
                    op.kind == BillOp.Kind.CLAIM && body != null && BillWire.lowerId(body["participant_id"]) == local -> {
                        val line = BillWire.lowerId(body["line_id"]).orEmpty()
                        op.copy(body = JsonObject(body + ("participant_id" to JsonPrimitive(server))), rowId = "$line:$server")
                    }
                    op.kind == BillOp.Kind.PATCH && op.table == "bills" -> {
                        if (body == null || BillWire.lowerId(body["payer_participant_id"]) != local) continue
                        op.copy(body = JsonObject(body + ("payer_participant_id" to JsonPrimitive(server))))
                    }
                    op.kind == BillOp.Kind.PATCH && op.table == "bill_participants" && op.rowId == local -> op.copy(rowId = server)
                    else -> continue
                }
        }
    }

    /**
     * An accepted op becomes the server's state: the rows it returned, by the echo rule ([BillWire.order]), and the op
     * itself for what the reply didn't carry (an insert's rows ignored as duplicates: already there; nothing held is
     * overwritten). A pull under way replaces the list's rows, so the returned rows are replayed over it too. After a
     * restore the list is pulled: the server trimmed the returning place's claims to what's left
     * (`bill_participants_guard`), and those rows weren't returned (iOS `accept`, :1194-1217).
     */
    private fun accept(
        op: BillOp,
        rows: List<JsonObject>,
    ) {
        if (ops.none { it.id == op.id }) return // its list was forgotten meanwhile
        ops.removeAll { it.id == op.id }
        if (op.kind != BillOp.Kind.NOTIFY) {
            var pull = isRestore(op)
            for (row in rows) {
                if (applyServerRow(row, op.table, op.listId)) pull = true
                pullBuffers[op.listId]?.add(
                    RealtimePostgresChange(RealtimePostgresChange.Kind.UPDATE, op.table, row, JsonObject(emptyMap())),
                )
            }
            // An answer's rows are the whole of it: its guess isn't kept.
            if (op.kind != BillOp.Kind.ANSWER && (rows.isEmpty() || op.kind == BillOp.Kind.INSERT || op.kind == BillOp.Kind.INSERT_MANY)) {
                apply(op, serverRows.getOrPut(op.listId) { BillTables() }, me, now(), balances.value)
            }
            if (pull) requestPull(op.listId)
            if (op.table == "bill_settlements" && (op.kind == BillOp.Kind.INSERT || op.kind == BillOp.Kind.INSERT_MANY)) {
                announcePaymentIfNeeded(op, rows)
            }
        }
        persistOutbox()
        rebuild(op.listId)
    }

    /**
     * A refused op is dropped (and, for a bill's insert, everything queued for that bill), the list is pulled again, and the
     * reason is shown (a notify goes silently), unless the account changed meanwhile (iOS `refuse`, :1224-1267):
     * - a claim's `23514`: "<line> was removed from the bill." when the guard says the line was removed or the pull no
     *   longer has it; "Someone already claimed the rest of <line>." for the capacity refusal (or a `23514` without a
     *   message); otherwise as below;
     * - a line edit's `23514` "More of this line is claimed than its quantity": "Unclaim some of <line> first.";
     * - a bill insert's `23505` when it carries a `receipt_id` (`bills_one_per_receipt`, M9d §1.6.2): "This receipt is already
     *   split." (keyed on the code and the body, never on PostgREST's `details`; the pull shows the split that's there);
     * - otherwise "This bill is closed." when the pulled bill is closed, else "You can't change this bill." (a mark's `42501` "Only
     *   they can say they had none" included).
     */
    private suspend fun refuse(
        op: BillOp,
        code: String?,
        refusal: String?,
        hint: String? = null,
    ) {
        if (ops.none { it.id == op.id }) return // its list was forgotten meanwhile
        val lease = auth.accountLease
        val lineId =
            when {
                op.kind == BillOp.Kind.CLAIM -> BillWire.uuid(op.objectBody["line_id"])
                op.kind == BillOp.Kind.PATCH && op.table == "bill_lines" -> Ids.parse(op.rowId)
                else -> null
            }
        // The line as the user last saw it, before the op is dropped and the list pulled.
        val lineName =
            lineId?.let { line ->
                op.billId
                    ?.let(::billNow)
                    ?.line(line)
                    ?.name
            }
        if (op.kind == BillOp.Kind.INSERT && op.table == "bills" && op.billId != null) {
            ops.removeAll { it.billId == op.billId }
        } else if ((op.kind == BillOp.Kind.INSERT || op.kind == BillOp.Kind.INSERT_MANY) &&
            (op.table == "bill_settlements" || op.table == BillRows.RECURRENCES)
        ) {
            // A refused record takes what was queued for it (its cancel, its answer) with it.
            val ids = (op.rows.mapNotNull { BillWire.lowerId(it["id"]) } + op.rows.mapNotNull { BillWire.lowerId(it["group_id"]) }).toSet()
            ops.removeAll { it.id == op.id || (it.table == op.table && it.rowId in ids) }
        } else {
            ops.removeAll { it.id == op.id }
        }
        persistOutbox()
        rebuild(op.listId)
        if (op.kind == BillOp.Kind.NOTIFY) return
        refresh(listOf(op.listId))
        if (lease != auth.accountLease) return
        if (op.table == "bill_settlements") {
            // "Waiting for you to confirm it": no error; the prompt for the hinted row opens instead (§9.10).
            val hinted = hint?.let(Ids::parse)
            if ((op.kind == BillOp.Kind.INSERT || op.kind == BillOp.Kind.INSERT_MANY) &&
                code == "23505" &&
                refusal?.startsWith(CONFIRM_IT_REFUSAL) == true &&
                hinted != null
            ) {
                val list =
                    read(settlementValues)
                        .all.entries
                        .firstOrNull { entry -> entry.value.any { it.id == hinted } }
                        ?.key ?: op.listId
                promptState.value = SettlementPromptRequest(list, hinted)
                return
            }
            error.value = BillSyncError(op.listId, op.billId, paymentRefusal(op, code, refusal).message.orEmpty())
            return
        }
        if (op.table == BillRows.RECURRENCES) {
            val reason: BillStoreError =
                if (code == "23514" && refusal?.startsWith(TOO_MANY_RECURRENCES_REFUSAL) == true) {
                    BillStoreError.TooManyRecurrences()
                } else {
                    BillStoreError.RecurrenceForbidden()
                }
            error.value = BillSyncError(op.listId, null, reason.message.orEmpty())
            return
        }
        val pulled = op.billId?.let(::billNow)
        val closed = pulled?.let { !it.isOpen } ?: false
        val claimOver = op.kind == BillOp.Kind.CLAIM && code == "23514"
        val reason =
            when {
                claimOver && (refusal?.startsWith(LINE_REMOVED_REFUSAL) == true || (lineId != null && pulled?.line(lineId) == null)) ->
                    BillStoreError.LineRemoved(lineName ?: "This line")
                claimOver && (refusal?.startsWith(CLAIMED_REFUSAL) ?: true) -> BillStoreError.Claimed(lineName ?: "this line")
                op.kind == BillOp.Kind.PATCH &&
                    op.table == "bill_lines" &&
                    code == "23514" &&
                    refusal?.startsWith(QUANTITY_BELOW_CLAIMS_REFUSAL) == true -> BillStoreError.UnclaimFirst(lineName ?: "this line")
                (op.table == "bills" || op.table == "bill_lines") && code == "23514" && refusal?.startsWith(TOO_LARGE_REFUSAL) == true ->
                    BillStoreError.TooLarge()
                // `bills_one_per_receipt` (M9d §1.6.2): keyed on the code and the body, never on PostgREST's `details`; the pull
                // shows the split that's there.
                op.kind == BillOp.Kind.INSERT && op.table == "bills" && code == "23505" && op.objectBody["receipt_id"] != null ->
                    BillStoreError.AlreadySplit()
                closed -> BillStoreError.Closed()
                else -> BillStoreError.Forbidden()
            }
        error.value = BillSyncError(op.listId, op.billId, reason.message.orEmpty())
    }

    /**
     * Recomputes a list's bills, settlements, templates and declined payments: its server rows with the unsent ops on top (iOS
     * `rebuild(_:tell:)`, ServicesSharedBills.swift:2093-2107). A value is set only when the list's value changed, and the
     * screens are told at once, or with [tell] false (a list realtime rows changed, caught up) when the burst has passed.
     */
    private fun rebuild(
        listId: UUID,
        tell: Boolean = true,
    ) {
        stale -= listId
        val pending = ops.filter { it.listId == listId }
        if (serverRows[listId] == null && pending.isEmpty() && billValues[listId] == null) return
        val tables = serverRows[listId]?.copy() ?: BillTables()
        val time = now()
        for (op in pending) apply(op, tables, me, time, balances.value)
        shown[listId] = tables
        billValues.set(listId, BillWire.snapshots(tables), tell)
        settlementValues.set(listId, BillWire.settlements(tables), tell)
        recurrenceValues.set(listId, BillWire.recurrences(tables), tell)
        declinedValues.set(listId, BillWire.declinedSettlements(tables, time.minus(DECLINED_WINDOW)), tell)
    }

    /**
     * A realtime row's list: rebuilt when [REALTIME_BURST] has passed since the burst's first row (or sooner, when it's read), so
     * a bill made elsewhere rebuilds its list and tells its screens once, not once per row; a burst that lasts longer does so at
     * most every [REALTIME_BURST] (a throttle, not a debounce: later rows don't put it off; iOS `rebuildAfterBurst`, :2122-2135).
     * Its own job, not one of [tasks]: an account transition's [suspend] must not leave the rows it marked untold.
     */
    private fun rebuildAfterBurst(listId: UUID) {
        stale += listId
        if (burstJob?.isActive == true) return
        burstJob =
            scope.launch {
                delay(REALTIME_BURST)
                burstJob = null
                catchUp()
                for (values in allValues) values.tellUntold()
            }
    }

    /** The lists realtime rows changed, rebuilt without telling the screens yet (iOS `catchUp`). */
    private fun catchUp() {
        if (stale.isEmpty()) return
        for (listId in stale.toList()) rebuild(listId, tell = false)
    }

    /** One of the four values as it is now (iOS `read(_:)`): the lists realtime rows changed are rebuilt first. */
    private fun <V> read(values: ListValues<V>): ListValues<V> {
        catchUp()
        return values
    }

    private val allValues: List<ListValues<*>> get() = listOf(billValues, settlementValues, recurrenceValues, declinedValues)

    /**
     * One of the values a rebuild sets per list: [all] holds each list's value now and [told] what the screens were last told
     * (iOS keeps the dictionary out of observation and tells by hand: `set`, `tellUntold`).
     */
    private class ListValues<V> {
        private val held = HashMap<UUID, V>()
        private val state = MutableStateFlow<Map<UUID, V>>(emptyMap())
        private var untold = false

        val told: StateFlow<Map<UUID, V>> = state.asStateFlow()

        val all: Map<UUID, V> get() = held

        operator fun get(listId: UUID): V? = held[listId]

        /** The list's value, when it changed: told now, or remembered for [tellUntold]. */
        fun set(
            listId: UUID,
            value: V,
            tell: Boolean,
        ) {
            if (held[listId] == value) return
            held[listId] = value
            if (tell) tell() else untold = true
        }

        /** Tells the screens of what a burst's rebuilds changed. */
        fun tellUntold() {
            if (untold) tell()
        }

        /** The lists forgotten, told at once. */
        fun remove(ids: Set<UUID>) {
            held.keys.removeAll(ids)
            tell()
        }

        /** Everything gone (an account transition), told at once. */
        fun clear() {
            held.clear()
            tell()
        }

        private fun tell() {
            untold = false
            state.value = held.toMap()
        }
    }

    // Availability (M7 §7.1)

    /**
     * Asks the server once per signed-in session whether it has bills, then whether it has M8's balances (the `bill_recurrences`
     * probe, §8.1), each again after an inconclusive answer. When either turns available, the engine joins its channels again
     * with the new bindings and pulls ([onAvailable]; iOS `probeIfNeeded`, :1316-1345).
     */
    public suspend fun probeIfNeeded() {
        val wanted = available.value == null || (available.value == true && (balances.value == null || extras.value == null))
        if (!wanted || !auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        probeJob?.let {
            it.join()
            return
        }
        val lease = auth.accountLease
        val hadBills = available.value == true
        val hadBalances = balances.value == true
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                if (available.value == null) {
                    val reply = attempt { rest.probeBills() } ?: return@launch
                    if (lease != auth.accountLease) return@launch
                    available.value = BillWire.availability(reply.status, reply.body)
                }
                // A server without bills has none of M8 or M9d either.
                if (available.value == false) {
                    balances.value = false
                    extras.value = false
                }
                if (available.value != true) return@launch
                if (balances.value == null) {
                    val reply = attempt { rest.probeBalances() } ?: return@launch
                    if (lease != auth.accountLease) return@launch
                    balances.value = BillWire.availability(reply.status, reply.body)
                }
                if (extras.value == null) {
                    val reply = attempt { rest.probeExtras() } ?: return@launch
                    if (lease != auth.accountLease) return@launch
                    extras.value = BillWire.extrasAvailability(reply.status, reply.body)
                }
            }
        probeJob = job
        job.join()
        if (probeJob === job) probeJob = null
        if (available.value != true || lease != auth.accountLease) return
        if (hadBills && (hadBalances || balances.value != true)) return
        for (listId in ops.map { it.listId }.toSet()) rebuild(listId)
        onAvailable?.invoke()
        launch { flush() }
    }

    // Pull and cache (M7 §7.1)

    /**
     * A bill screen (or a shared list's screen) opened on [listId]: its cached bills show at once when nothing's in memory,
     * then it's pulled, unless a pull of it has started since (the engine pulls a list's bills when its channel opens: the
     * list's screen asks for both, and one pull does; M7 review N9; iOS `open(listID:)`, :1338-1353).
     */
    public fun open(listId: UUID): Unit = open(listOf(listId))

    /**
     * [open] for several lists in one pull: a trip's screen opens every list of its scope, since a stop's bills ride on the
     * trip's channel (seams review S1; iOS `open(listIDs:)`).
     */
    public fun open(listIds: List<UUID>) {
        val ids = listIds.distinct()
        if (ids.isEmpty()) return
        for (listId in ids) {
            if (serverRows[listId] != null) continue
            cache.read(listId, accountScope)?.let {
                serverRows[listId] = it
                rebuild(listId)
            }
        }
        val mark = pullMark()
        launch {
            probeIfNeeded()
            refresh(ids, unlessPulledAfter = mark)
            flush()
        }
    }

    /** A point in the pulls' order: [refresh] with `unlessPulledAfter` skips a list whose pull started after it (iOS :1355-1356). */
    public fun pullMark(): Int = pullCount

    /** The list's rows the stamp couldn't order: one pull, launched once however many rows ask (iOS `requestPull`, :1358-1366). */
    private fun requestPull(listId: UUID) {
        if (!pullsRequested.add(listId)) return
        launch {
            pullsRequested.remove(listId)
            refresh(listOf(listId))
        }
    }

    /**
     * Replaces each list's rows with the server's (five paged GETs over all of them), replays over them what arrived
     * meanwhile (by the echo rule), then puts the unsent ops back on top and caches the rows. A list already being pulled is
     * pulled once more after; with [unlessPulledAfter] (a [pullMark]), a list whose pull started after it isn't pulled again
     * (N9: opening a list pulls its bills once; iOS `refresh(listIDs:unlessPulledAfter:)`, :1368-1430).
     */
    public suspend fun refresh(
        listIds: List<UUID>,
        unlessPulledAfter: Int? = null,
    ) {
        if (available.value != true || !auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        val wanted = listIds.toSet().filter { id -> unlessPulledAfter?.let { mark -> (pullStarts[id] ?: Int.MIN_VALUE) <= mark } ?: true }
        pullsOwed += wanted.filter { it in pullsRunning }
        val ids = wanted.filter { it !in pullsRunning }.sortedBy { it.toString() }
        if (ids.isEmpty()) return
        val token = UUID.randomUUID()
        pullCount += 1
        for (id in ids) {
            pullBuffers[id] = mutableListOf()
            pullsRunning[id] = token
            pullStarts[id] = pullCount
        }
        val lease = auth.accountLease
        var mine = emptyList<UUID>()
        val filter = if (ids.size == 1) "eq.${Ids.wire(ids[0])}" else "in.(${ids.joinToString(",") { Ids.wire(it) }})"
        // M8 (§8.2): declined payments for 30 days, and the templates, only from a server with balances.
        val withBalances = balances.value == true
        val since = SupabaseTimestamp.format(now().minus(DECLINED_WINDOW))
        val settlementFilter =
            if (withBalances) "list_id=$filter&or=(deleted_at.is.null,declined_at.gte.$since)" else "list_id=$filter&deleted_at=is.null"
        val succeeded = mutableListOf<UUID>()
        try {
            val fetched =
                coroutineScope {
                    (
                        listOf(
                            "bills" to "list_id=$filter&deleted_at=is.null",
                            "bill_lines" to "list_id=$filter&deleted_at=is.null",
                            "bill_participants" to "list_id=$filter&deleted_at=is.null",
                            // Every claim row, unclaims and "I didn't have any" marks included (M9d §2.4, decision H4): a pull replaces
                            // the held rows, so a `parts` filter would drop the marks. Works with and without the column.
                            "bill_claims" to "list_id=$filter",
                            "bill_settlements" to settlementFilter,
                        ) + if (withBalances) listOf(BillRows.RECURRENCES to "list_id=$filter&deleted_at=is.null") else emptyList()
                    ).map { (table, where) -> table to async { rest.fetchBillRows(table, where) } }
                        .map { (table, rows) -> table to rows.await() }
                }
            if (lease != auth.accountLease) throw CancellationException("The account changed")
            val byList = ids.associateWith { BillTables() }
            for ((table, rows) in fetched) {
                for (row in rows) {
                    val list = BillWire.uuid(row["list_id"]) ?: continue
                    byList[list]?.upsert(row, table)
                }
            }
            for (id in ids) {
                if (pullsRunning[id] != token) continue
                val tables = byList.getValue(id)
                serverRows[id] = tables
                // What arrived while the pull ran, over it; a row the stamp can't order is applied as it came.
                for (change in pullBuffers[id].orEmpty()) {
                    if (change.kind == RealtimePostgresChange.Kind.DELETE) {
                        BillTables.key(change.table, change.oldRecord)?.let { tables.remove(it, change.table) }
                    } else {
                        applyServerRow(change.record, change.table, id)
                    }
                }
                writeCache(id)
                pulledState.value = pulledState.value + (id to now())
                succeeded += id
            }
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // Offline or refused: what's shown stays; the next reconnect, foreground or screen pulls again.
        } finally {
            // A list forgotten meanwhile ([forget]) stays forgotten, and one pulled again since keeps its new pull.
            mine = ids.filter { pullsRunning[it] == token }
            for (id in mine) {
                pullBuffers.remove(id)
                pullsRunning.remove(id)
                rebuild(id)
            }
        }
        // After every successful pull, the recurring bills that are due (§7).
        if (withBalances && succeeded.isNotEmpty() && lease == auth.accountLease) launch { materializeDue(succeeded) }
        val again = pullsOwed.intersect(mine.toSet())
        pullsOwed -= again
        if (again.isNotEmpty() && lease == auth.accountLease) refresh(again.toList())
    }

    // Recurring bills (M8 §7; iOS :2189-2260)

    /**
     * Asks the server for each due recurring bill of [listIds] (§7, §3.18), as the lists' owners and editors: every live,
     * unpaused template whose next date has come on the device's own calendar, with `p_index = next_index`, one call at a time,
     * again while it answers `created` and the next date is due too (at most [RECURRING_PER_PULL] a pull, [RECURRING_PER_SESSION]
     * asks a session); then pulls each list that made one or is out of date (`exists`, `stale`). `not_due`, `paused`, `gone` and
     * `forbidden` skip the template; 404 PGRST202 (no RPC) stops for the session; network trouble and other answers stop (the next
     * pull asks again). Offline, nothing is made.
     */
    public suspend fun materializeDue(listIds: List<UUID>) {
        if (balances.value != true || recurringUnavailable || !auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        val lease = auth.accountLease
        val today = RecurrenceDates.today(now(), deviceZone.current())
        val pulls = mutableListOf<UUID>()
        val passed = mutableListOf<UUID>()
        try {
            for (listId in listIds.toSet().sortedBy { it.toString() }) {
                val role = listRole(listId)
                if (role != ShareRole.OWNER && role != ShareRole.EDITOR) continue
                if (!materializing.add(listId)) {
                    materializeOwed += listId
                    continue
                }
                var pull = false
                try {
                    passed += listId
                    // A template whose insert hasn't reached the server yet isn't asked for (it would answer forbidden).
                    val unsent = ops.filter { it.kind == BillOp.Kind.INSERT && it.table == BillRows.RECURRENCES }.map { it.rowId }.toSet()
                    templates@ for (template in recurrences(listId)) {
                        if (!template.isDue(today) || Ids.wire(template.id) in unsent) continue
                        var index = template.nextIndex
                        var nextDue = template.nextDue
                        var made = 0
                        while (made < RECURRING_PER_PULL &&
                            (recurringAsks[template.id] ?: 0) < RECURRING_PER_SESSION &&
                            RecurrenceDates.isDue(nextDue, today)
                        ) {
                            recurringAsks[template.id] = (recurringAsks[template.id] ?: 0) + 1
                            val body =
                                buildJsonObject {
                                    put("p_recurrence", Ids.wire(template.id))
                                    put("p_index", index)
                                }
                            val reply = attempt { rest.billRpc("clearlist_add_recurring_bill", body) } ?: return
                            if (lease != auth.accountLease) return
                            if (reply.status !in 200..299) {
                                if (reply.status == 404 && BillWire.errorCode(reply.body) == "PGRST202") recurringUnavailable = true
                                return
                            }
                            val answer = jsonObjectOf(reply.body)
                            when (BillWire.string(answer?.get("status"))) {
                                "created" -> {
                                    made += 1
                                    pull = true
                                    index = BillWire.int64(answer?.get("next_index"))?.let(::clampInt) ?: (index + 1)
                                    nextDue = BillWire.string(answer?.get("next_due")) ?: template.date(index) ?: nextDue
                                }
                                "exists", "stale" -> {
                                    pull = true
                                    continue@templates
                                }
                                else -> continue@templates
                            }
                        }
                    }
                } finally {
                    if (pull) pulls += listId
                    materializing.remove(listId)
                }
            }
        } finally {
            for (id in pulls) if (lease == auth.accountLease) requestPull(id)
        }
        val again = materializeOwed.intersect(passed.toSet())
        materializeOwed -= again
        if (again.isNotEmpty()) launch { materializeDue(again.toList()) }
    }

    /** The server's rows, never the unsent ops (iOS `writeCache`, :1468-1475). */
    private fun writeCache(listId: UUID) {
        val tables = serverRows[listId] ?: return
        cache.write(listId, accountScope, now().epochSecond, tables)
    }

    // Realtime (M7 §7.4)

    /**
     * A bill table's change from a list's channel, into the rows of the list its own `list_id` names (a stop's bills arrive
     * on its trip's channel) by the echo rule ([BillWire.order]: unless the row held from the server is newer by
     * `updated_at`, whoever wrote it; a row the stamp can't order is applied and the list pulled). A tombstone or a claim of
     * 0 is held like any row and hides it. A DELETE (account deletion's cascade) carries only the key and removes the row
     * wherever it's held. Rows of a list that isn't loaded wait for its pull; rows during a pull are also replayed after it
     * (iOS `apply(_:)`, ServicesSharedBills.swift:2441-2463). The server rows change at once; the list is rebuilt, and its
     * screens told, when the realtime burst has passed ([rebuildAfterBurst]), and any read before then catches up first.
     */
    public fun apply(change: RealtimePostgresChange) {
        if (change.table !in BillTables.ALL_NAMES) return
        if (change.kind == RealtimePostgresChange.Kind.DELETE) {
            val key = BillTables.key(change.table, change.oldRecord) ?: return
            for (buffer in pullBuffers.values) buffer.add(change)
            for ((listId, tables) in serverRows.entries.toList()) {
                if (tables.row(change.table, key) == null) continue
                tables.remove(key, change.table)
                rebuildAfterBurst(listId)
            }
            return
        }
        val listId = BillWire.uuid(change.record["list_id"])
        // An undecodable row is skipped; the next pull heals it.
        if (listId == null || BillTables.key(change.table, change.record) == null) return
        pullBuffers[listId]?.add(change)
        if (serverRows[listId] == null) return
        if (applyServerRow(change.record, change.table, listId)) requestPull(listId)
        rebuildAfterBurst(listId)
    }

    /**
     * A row from the server into the list's server rows by the echo rule ([BillWire.order]); true when the stamp couldn't
     * order it ([BillWire.Order.TIED], [BillWire.Order.UNORDERED]), so the list should be pulled (iOS `applyServerRow`,
     * :1518-1529).
     */
    private fun applyServerRow(
        row: JsonObject,
        table: String,
        listId: UUID,
    ): Boolean {
        val key = BillTables.key(table, row) ?: return false
        val tables = serverRows.getOrPut(listId) { BillTables() }
        val order = BillWire.order(row, tables.row(table, key))
        if (order == BillWire.Order.OLDER) return false
        tables.upsert(row, table)
        return order == BillWire.Order.TIED || order == BillWire.Order.UNORDERED
    }

    // Outbox file (M7 §7.3)

    private fun persistOutbox() {
        outboxFile.write(accountScope, ops)
    }

    /** The declined payments this account dismissed here, from disk; another account's are ignored. */
    private fun loadDismissed() {
        dismissedState.value = dismissedFile.read(accountScope)
    }

    /** The signed-in account's outbox from disk; another account's is ignored. */
    private fun loadOutbox() {
        val loaded = outboxFile.read(accountScope) ?: return
        ops.clear()
        ops += loaded
        for (op in loaded) if (op.kind == BillOp.Kind.NOTIFY) op.billId?.let(announced::add)
    }

    // Account lifecycle (SYNC_SPEC §2.12)

    /** Stops sending (an account transition is starting; iOS `suspend`, :1553-1559). */
    public fun suspend() {
        retryJob?.cancel()
        retryJob = null
        flushJob?.cancel()
        flushJob = null
        tasks.values.toList().forEach { it.cancel() }
        tasks.clear()
    }

    /**
     * Sign-out or an account switch: the cache and the outbox go (they're other people's financial details), and nothing
     * of the old account stays in memory (iOS `resetForAccountTransition`, :1561-1573).
     */
    public fun resetForAccountTransition() {
        suspend()
        probeJob?.cancel()
        probeJob = null
        available.value = null
        serverRows.clear()
        billValues.clear()
        settlementValues.clear()
        // The old account's realtime rows wait for no rebuild, and nothing of them is told.
        stale.clear()
        error.value = null
        // M8's: templates, declined payments and what was dismissed, the prompt, the session's asks.
        promptMemory.reset()
        balances.value = null
        // M9d's extras probe, with the bills probe (§1.6.3).
        extras.value = null
        recurrenceValues.clear()
        declinedValues.clear()
        promptState.value = null
        dismissedState.value = emptySet()
        pulledState.value = emptyMap()
        shown.clear()
        recurringAsks.clear()
        recurringUnavailable = false
        materializing.clear()
        materializeOwed.clear()
        ops.clear()
        inFlightOpId = null
        failures = 0
        pullBuffers.clear()
        pullsRunning.clear()
        pullsOwed.clear()
        pullsRequested.clear()
        pullStarts.clear()
        announced.clear()
        cache.clear()
        outboxFile.delete()
        dismissedFile.delete()
    }

    /**
     * Lists this device no longer syncs (removed from, left, unshared, a stop deleted, moved out, detached or re-identified, or
     * gone from its tree: the engine's `forgetList`): their bills go from memory, from the cache and from the outbox, since
     * they're other people's financial details (M7 review N8; seams review S4). A pull or a send under way for them doesn't
     * put anything back (iOS `forget(listIDs:)`, :1575-1591).
     */
    public fun forget(listIds: List<UUID>) {
        val ids = listIds.toSet()
        if (ids.isEmpty()) return
        for (id in ids) {
            serverRows.remove(id)
            pullBuffers.remove(id)
            pullsRunning.remove(id)
            pullStarts.remove(id)
            shown.remove(id)
            cache.remove(id)
        }
        stale -= ids
        for (values in allValues) values.remove(ids)
        pulledState.value = pulledState.value - ids
        if (promptState.value?.listId in ids) promptState.value = null
        pullsOwed -= ids
        val count = ops.size
        ops.removeAll { it.listId in ids }
        if (ops.size != count) persistOutbox()
        if (error.value?.listId in ids) error.value = null
    }

    /** The deleted account's cache and outbox, after account deletion. Personal bills aren't touched (iOS :1593-1597). */
    public fun removeDeletedAccountData(scope: String) {
        if (scope != accountScope) return
        resetForAccountTransition()
    }

    /** Clears the toast's error once it's shown. */
    public fun clearError(shown: BillSyncError) {
        if (error.value == shown) error.value = null
    }

    private fun launch(work: suspend () -> Unit) {
        val id = UUID.randomUUID()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    work()
                } finally {
                    tasks.remove(id)
                }
            }
        tasks[id] = job
        job.start()
    }

    /**
     * Waits until every launched pull, send, retry and probe has finished and the screens have been told of a realtime burst
     * (tests; iOS `settle`, ServicesSharedBills.swift:2570-2572).
     */
    internal suspend fun settle() {
        repeat(SETTLE_ROUNDS) {
            val next =
                tasks.values.firstOrNull { !it.isCompleted }
                    ?: listOfNotNull(flushJob, retryJob, probeJob, burstJob).firstOrNull { !it.isCompleted }
                    ?: return
            next.join()
        }
    }

    /** What a list's held declined payments are, dismissed ones included, now (a test's reader; iOS `heldDeclined(listID:)`). */
    internal fun heldDeclined(listId: UUID): List<BillSettlementSnapshot>? = read(declinedValues)[listId]

    /** The lists whose realtime rows are waiting for a rebuild (a test's reader; iOS `listsAwaitingRebuild`). */
    internal val listsAwaitingRebuild: Set<UUID> get() = stale.toSet()

    /** A call whose failure (offline, the account changed) reads as no answer; this coroutine's own cancellation still ends it. */
    private suspend fun <T> attempt(call: suspend () -> T): T? =
        try {
            call()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Exception) {
            null
        }

    public companion object {
        private val RETRY_DELAYS = listOf(1, 2, 4, 8, 16, 30).map { it.seconds }

        /** Declined payments are shown for this long (§8.2), and pulled for as long. */
        private val DECLINED_WINDOW: java.time.Duration = java.time.Duration.ofDays(30)

        /**
         * How long a realtime burst's rows are gathered before their lists are rebuilt and their screens told (iOS
         * `realtimeBurst`, :693-698). A bill made on another phone arrives as about 65 rows a few milliseconds apart; the timer
         * starts at a burst's first row, and rows that keep coming for longer are rebuilt and told at most this often.
         */
        internal val REALTIME_BURST: Duration = 50.milliseconds

        /** At most this many bills per template per pull (a year of monthly rent after a long absence)... */
        public const val RECURRING_PER_PULL: Int = 12

        /** ...and this many asks per template per session. */
        public const val RECURRING_PER_SESSION: Int = 24

        /** The tables the engine hands this store's changes for (iOS `tableNames`). */
        public val tableNames: Set<String> = BillTables.ALL_NAMES.toSet()

        private fun clampInt(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

        private const val SETTLE_ROUNDS = 1_000

        // The guard's messages the refusals are told apart by (20261107160000_bills.sql:536, :542, :370; iOS :1219-1222).
        internal const val LINE_REMOVED_REFUSAL: String = "The line was removed"
        internal const val CLAIMED_REFUSAL: String = "Someone already claimed the rest of this line"
        internal const val QUANTITY_BELOW_CLAIMS_REFUSAL: String = "More of this line is claimed than its quantity"

        // M8's (`20261107170000_balances.sql`; iOS :1857-1862).
        internal const val TOO_LARGE_REFUSAL: String = "The bill is too large to split"
        internal const val CONFIRM_IT_REFUSAL: String = "This payment is waiting for you to confirm it"
        internal const val WAITING_REFUSAL: String = "This payment is waiting"
        internal const val TOO_MANY_RECURRENCES_REFUSAL: String = "A list can have at most 20 recurring bills"

        /**
         * How a refused payment write is explained (§8.4, API_CONTRACT §5.21): a record's `23505` "...waiting to be confirmed" (or
         * "...for you to confirm it" without a usable hint) -> already waiting; another `23505` ("This payment was already
         * recorded") -> already recorded; a record's `23514` -> couldn't be recorded; anything else (RLS, someone off the list, an
         * empty PATCH, a group taken back in part, a restore of someone who's no longer a party, an answer that isn't theirs, an
         * older server) -> can't change it.
         */
        internal fun paymentRefusal(
            op: BillOp,
            code: String?,
            message: String?,
        ): BillStoreError {
            if (op.kind != BillOp.Kind.INSERT && op.kind != BillOp.Kind.INSERT_MANY) return BillStoreError.PaymentForbidden()
            return when (code) {
                "23505" ->
                    if (message?.startsWith(WAITING_REFUSAL) ==
                        true
                    ) {
                        BillStoreError.AlreadyPending()
                    } else {
                        BillStoreError.AlreadyRecorded()
                    }
                "23514" -> BillStoreError.PaymentRefused()
                else -> BillStoreError.PaymentForbidden()
            }
        }

        /**
         * Whether this device should ask list-notify to announce [bill]: it's this account's open bill, not announced yet,
         * with at least one line and another member on it. Guests never count (iOS `needsAnnouncement`, :860-868).
         */
        public fun needsAnnouncement(
            bill: BillSnapshot,
            me: String?,
        ): Boolean {
            val user = me?.lowercase() ?: return false
            if (bill.createdBy != user || !bill.isOpen || bill.notifiedAt != null || bill.lines.isEmpty()) return false
            return bill.participants.any { it.userId != null && it.userId != user }
        }

        /**
         * [op] applied to [tables] as the server will apply it (iOS `apply(_:to:me:now:balances:)`, :1271-1301). [balances] is the
         * M8 probe's answer: a payment is shown with the status the server will give it (§3.5.1), except on a server known to
         * have none.
         */
        public fun apply(
            op: BillOp,
            tables: BillTables,
            me: String?,
            now: Instant,
            balances: Boolean? = true,
        ) {
            val stamp = JsonPrimitive(SupabaseTimestamp.format(now))
            val list = JsonPrimitive(Ids.wire(op.listId))
            val creator = me?.let(::JsonPrimitive) ?: JsonNull
            when (op.kind) {
                BillOp.Kind.INSERT, BillOp.Kind.INSERT_MANY ->
                    for (row in op.rows) {
                        val key = BillTables.key(op.table, row) ?: continue
                        if (tables.row(op.table, key) != null) continue
                        val stamped = row.toMutableMap()
                        stamped["list_id"] = list
                        stamped["created_at"] = stamp
                        if (op.table == "bills" || op.table == "bill_settlements" || op.table == BillRows.RECURRENCES) {
                            stamped["created_by"] = creator
                        }
                        if (op.table == "bill_participants") {
                            stamped["kind"] = JsonPrimitive(if (row["user_id"] == null) "guest" else "member")
                        }
                        if (op.table == "bill_settlements" && balances != false) {
                            val status = expected(row, me)
                            stamped["status"] = JsonPrimitive(status)
                            if (status == BillSettlementStatus.CONFIRMED.raw) {
                                stamped["confirmed_at"] = stamp
                                stamped["confirmed_by"] = creator
                            }
                        }
                        if (op.table == BillRows.RECURRENCES) {
                            val anchor = BillWire.string(row["anchor_date"])
                            val repeats = BillWire.string(row["repeats"])
                            if (anchor != null && repeats != null) {
                                stamped["next_index"] = JsonPrimitive(0)
                                stamped["next_due"] = JsonPrimitive(RecurrenceDates.date(anchor, repeats, 0) ?: anchor)
                            }
                        }
                        tables.upsert(JsonObject(stamped), op.table)
                    }
                BillOp.Kind.PATCH -> {
                    val body = op.body as? JsonObject ?: return
                    // A group's patch is every row of it (M8 §3.5.4).
                    val keys =
                        if (op.byGroup) {
                            tables
                                .rows(
                                    op.table,
                                ).filter { BillWire.lowerId(it["group_id"]) == op.rowId }
                                .mapNotNull { BillTables.key(op.table, it) }
                        } else {
                            listOf(op.rowId)
                        }
                    for (key in keys) {
                        val row = tables.row(op.table, key) ?: continue
                        val merged = (row + body).toMutableMap()
                        val status = BillWire.string(body["status"])
                        if (op.table == "bills" && status != null) {
                            merged["closed_at"] = if (status == "closed") stamp else JsonNull
                            merged["closed_by"] = if (status == "closed") creator else JsonNull
                        }
                        val updated = JsonObject(merged)
                        // M8's rows stay held when taken back, so the toast's Undo can bring them back.
                        if (BillWire.isTombstone(updated) && op.table != "bill_settlements" && op.table != BillRows.RECURRENCES) {
                            tables.remove(key, op.table)
                        } else {
                            tables.upsert(updated, op.table)
                        }
                    }
                }
                BillOp.Kind.CLAIM -> {
                    val body = op.body as? JsonObject ?: return
                    val row = body.toMutableMap()
                    val billId = op.billId
                    if (billId != null) row["bill_id"] = JsonPrimitive(Ids.wire(billId)) else row.remove("bill_id")
                    row["list_id"] = list
                    // As the server keeps the pair (M9d §2.2): a claim (parts > 0) replaces a mark; a plain unclaim, which never names
                    // `had_none`, leaves the held row's mark; a mark op sets or clears it. Held while it's a claim or a mark.
                    val parts = BillWire.int64(row["parts"]) ?: 0
                    if (parts <= 0 && row["had_none"] == null && BillWire.isTrue(tables.row(op.table, op.rowId)?.get("had_none"))) {
                        row["had_none"] = JsonPrimitive(true)
                    }
                    if (parts > 0 || BillWire.isTrue(row["had_none"])) {
                        tables.upsert(JsonObject(row), op.table)
                    } else {
                        tables.remove(op.rowId, op.table)
                    }
                }
                BillOp.Kind.NOTIFY -> Unit
                BillOp.Kind.ANSWER -> {
                    // The whole payment: confirmed by me, or declined (tombstoned with `declined_at`), while it waits.
                    val body = op.body as? JsonObject ?: return
                    val id = BillWire.lowerId(body["settlementID"]) ?: return
                    val row = tables.row("bill_settlements", id) ?: return
                    val confirm = (body["confirm"] as? JsonPrimitive)?.booleanOrNull ?: false
                    val group = BillWire.lowerId(row["group_id"])
                    val keys =
                        if (group != null) {
                            tables
                                .rows(
                                    "bill_settlements",
                                ).filter { BillWire.lowerId(it["group_id"]) == group }
                                .mapNotNull { BillWire.lowerId(it["id"]) }
                        } else {
                            listOf(id)
                        }
                    for (key in keys) {
                        val each = tables.row("bill_settlements", key) ?: continue
                        if (BillWire.isTombstone(each) ||
                            BillSettlementStatus.fromRaw(BillWire.string(each["status"])) != BillSettlementStatus.PENDING
                        ) {
                            continue
                        }
                        val changed = each.toMutableMap()
                        if (confirm) {
                            changed["status"] = JsonPrimitive(BillSettlementStatus.CONFIRMED.raw)
                            changed["confirmed_at"] = stamp
                            changed["confirmed_by"] = creator
                        } else {
                            changed["deleted_at"] = stamp
                            changed["declined_at"] = stamp
                        }
                        tables.upsert(JsonObject(changed), "bill_settlements")
                    }
                }
            }
        }

        private fun expected(
            row: JsonObject,
            me: String?,
        ): String = BillWire.expectedStatus(row, me)

        /** A close, reopen, tombstone or restore: a patch the outbox sends alone ([mergePatch]; iOS `isBarrier`, :897-905). */
        private fun isBarrier(body: JsonObject): Boolean = "status" in body || "deleted_at" in body

        /** A patch that brings a removed participant back: a re-join, or the remap's restore (iOS `isRestore`, :1189-1192). */
        private fun isRestore(op: BillOp): Boolean =
            op.kind == BillOp.Kind.PATCH && op.table == "bill_participants" && op.objectBody["deleted_at"] is JsonNull

        /** [body] over [row], a JSON null removing the key (an unsent insert never sends a null). */
        private fun mergedRow(
            row: JsonObject,
            body: JsonObject,
        ): JsonObject {
            val merged = row.toMutableMap()
            for ((key, value) in body) if (value is JsonNull) merged.remove(key) else merged[key] = value
            return JsonObject(merged)
        }

        /** Whether an op still waiting writes [rowId] of [table] (iOS `writes`, :881-887). */
        private fun writes(
            op: BillOp,
            table: String,
            rowId: String,
        ): Boolean {
            if (op.table != table || op.kind == BillOp.Kind.NOTIFY || op.kind == BillOp.Kind.ANSWER || op.byGroup) return false
            if (op.kind == BillOp.Kind.INSERT_MANY) return op.rows.any { BillWire.lowerId(it["id"]) == rowId }
            return op.rowId == rowId
        }

        /** Whether [op] touches [line] (its claims, its row): what a claim mustn't be moved ahead of (iOS `touchesLine`, :888-895). */
        private fun touchesLine(
            op: BillOp,
            line: String,
        ): Boolean =
            when (op.kind) {
                BillOp.Kind.CLAIM -> op.rowId.startsWith("$line:")
                BillOp.Kind.NOTIFY, BillOp.Kind.ANSWER -> false
                else -> op.table == "bill_lines" && writes(op, "bill_lines", line)
            }
    }
}
