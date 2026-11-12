package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.BillStatus
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.BillClaimRow
import com.mwbm.clearlist.core.network.BillInsertRow
import com.mwbm.clearlist.core.network.BillLineInsertRow
import com.mwbm.clearlist.core.network.BillParticipantInsertRow
import com.mwbm.clearlist.core.network.BillRows
import com.mwbm.clearlist.core.network.BillSettlementInsertRow
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.RealtimePostgresChange
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.SyncJson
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
//   top; the raw rows are cached in cacheDir/bills/<list>.json so a bill opens offline. Realtime rows arriving during a pull
//   are replayed after it.
// • OUTBOX. Every change shows at once and is queued in filesDir/bill-outbox.json: inserts (ignore-duplicates, so a retry
//   after a lost reply does nothing), field-level PATCHes (a close, reopen or delete always alone), claims (absolute
//   upserts keyed on line and participant) and the bill announcement. FIFO, one at a time; network trouble backs off, a refusal is dropped, explained and pulled again.
// • REALTIME. The list's channel (SharedListSyncEngine, the trip's root channel for a stop) carries the five tables when
//   bills are available; each row is upserted by key, a tombstone or a claim of 0 removes it, and this account's echo of
//   a row it already has is ignored.
//
// What's shown = the server's rows (pull, realtime, accepted writes) ⊕ the outbox's unsent ops.

/** A refusal from the outbox, for the bill screens' toast (iOS `BillSyncError`, ServicesSharedBills.swift:28-34; M7 §5.5). */
public data class BillSyncError(
    val listId: UUID,
    val billId: UUID?,
    val message: String,
    val id: UUID = UUID.randomUUID(),
)

/**
 * One queued write of the bill outbox (iOS `BillOp`, ServicesSharedBills.swift:36-90; M7 §7.3). Persisted as
 * `{"id","kind","table","rowID","listID","billID","body","attempts","notBefore"?}`, as iOS writes it.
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
) {
    public enum class Kind(
        public val raw: String,
    ) {
        INSERT("insert"),
        INSERT_MANY("insertMany"),
        PATCH("patch"),
        CLAIM("claim"),
        NOTIFY("notify"),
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
        }

    public companion object {
        /** A persisted op, or null when it isn't one (an unknown kind or table, a body that isn't rows). */
        public fun from(json: JsonObject): BillOp? {
            val id = BillWire.uuid(json["id"]) ?: return null
            val kind = Kind.entries.firstOrNull { it.raw == BillWire.string(json["kind"]) } ?: return null
            val table = BillWire.string(json["table"]) ?: return null
            if (table !in BillRows.TABLES && kind != Kind.NOTIFY) return null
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
            )
        }
    }
}

/** A list's raw bill rows by table and key: `id`, or "<line_id>:<participant_id>" for claims (iOS `BillTables`, :92-129). */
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

    /** `{table: [row, …]}` for every table, rows by key: the cache's `rows`. */
    public fun json(): JsonObject =
        JsonObject(
            NAMES.associateWith { name ->
                JsonArray(
                    tables[name]
                        .orEmpty()
                        .toSortedMap()
                        .values
                        .toList(),
                )
            },
        )

    public companion object {
        public val NAMES: List<String> = BillRows.TABLES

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
            for (name in NAMES) {
                for (row in (json[name] as? JsonArray).orEmpty()) (row as? JsonObject)?.let { tables.upsert(it, name) }
            }
            return tables
        }
    }
}

/** Reading and writing bill rows (iOS `BillWire`, ServicesSharedBills.swift:131-339; M7 §7.2). */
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

    // Snapshots from rows

    /**
     * The bills in [tables], newest first: rows without a tombstone, their live lines and people, and claims with parts > 0
     * on both. An undecodable row is skipped (the next pull heals it). iOS `snapshots`, :158-217.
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
        for (row in tables.rows("bill_claims")) {
            val line = uuid(row["line_id"]) ?: continue
            val person = uuid(row["participant_id"]) ?: continue
            val bill = uuid(row["bill_id"]) ?: continue
            val parts = int64(row["parts"])?.takeIf { it > 0 } ?: continue
            claims.getOrPut(bill) { mutableListOf() } += BillMath.Claim(line, person, parts)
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
                )
        }
        return bills.sortedWith(newestFirst({ it.createdAt }, { it.id }))
    }

    /** A participant row's kind: the server's stamp, else (an optimistic row) a member when it has a user (iOS `kind`, :219-230). */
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

    /** The settlements in [tables], newest first (iOS `settlements`, :232-245). */
    public fun settlements(tables: BillTables): List<BillSettlementSnapshot> =
        tables
            .rows("bill_settlements")
            .filterNot(::isTombstone)
            .mapNotNull { row ->
                val id = uuid(row["id"]) ?: return@mapNotNull null
                val amount = int64(row["amount_minor"]) ?: return@mapNotNull null

                fun party(side: String): BillSettlementSnapshot.Party {
                    lowerId(row["${side}_user_id"])?.let { return BillSettlementSnapshot.Party.Member(it) }
                    string(row["${side}_guest"])?.let { return BillSettlementSnapshot.Party.Guest(it) }
                    return BillSettlementSnapshot.Party.Former
                }
                BillSettlementSnapshot(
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
                )
            }.sortedWith(newestFirst({ it.createdAt }, { it.id }))

    /** Newest first; a row without a time sorts as the newest (iOS `.distantFuture`), then by id descending. */
    private fun <T> newestFirst(
        time: (T) -> Instant?,
        id: (T) -> UUID,
    ): Comparator<T> = compareByDescending<T> { time(it) ?: Instant.MAX }.thenByDescending { id(it).toString() }

    private fun clampInt(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    // Rows sent (M7 §7.2)

    /**
     * A new bill's insert: the required columns, plus merchant, bill_date and receipt_total_minor only when set. Never the
     * payer (the server refuses one at insert; it's PATCHed after the people), nor any server column (iOS `billInsert`, :249-262).
     */
    public fun billInsert(
        bill: BillSnapshot,
        listId: UUID,
    ): JsonObject =
        BillRows.encode(
            BillInsertRow(
                id = Ids.wire(bill.id),
                listId = Ids.wire(listId),
                source = bill.source.raw,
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
            ),
        )

    /** A member `{id, bill_id, user_id, position}`; a guest `{id, bill_id, name, position}` (iOS `participantInsert`, :264-270). */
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

    /** `{id, bill_id, name, quantity, total_minor, position}`, plus `unit_price_minor` when set (iOS `lineInsert`, :272-278). */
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

    public fun claimBody(claim: BillMath.Claim): JsonObject =
        BillRows.encode(BillClaimRow(Ids.wire(claim.lineId), Ids.wire(claim.participantId), maxOf(0L, claim.parts)))

    /**
     * The bill's changed fields (never the payer, which goes alone after its participant), as merge groups: an extra's
     * amount and split go together. A cleared field is an explicit null (iOS `billPatch`, :284-299).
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

    /** A line's changed fields; a cleared unit price is an explicit null (iOS `linePatch`, :301-310). */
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

    /**
     * What the availability probe's reply says (M7 §7.1; iOS `availability`, :326-333): 2xx available; 404 `PGRST205` or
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

    /** PostgREST's SQLSTATE from an error body (`23514`, `42501`, `23505`, …; iOS `errorCode`, :335-338). */
    public fun errorCode(body: String): String? = string(parseObject(body)?.get("code"))

    internal fun parseObject(body: String): JsonObject? =
        try {
            SyncJson.parseToJsonElement(body) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }

    internal fun parseRows(body: String): List<JsonObject> =
        try {
            (SyncJson.parseToJsonElement(body) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
}

/**
 * The bill outbox's file (`filesDir/bill-outbox.json`; iOS `persistOutbox`/`loadOutbox`, ServicesSharedBills.swift:1304-1322):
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

    public companion object {
        public const val VERSION: Long = 1
        public const val FILE_NAME: String = "bill-outbox.json"
    }
}

/**
 * The bills' read cache (`cacheDir/bills/<list>.json`; iOS `writeCache`/`loadCache`, ServicesSharedBills.swift:1245-1262):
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

    /** Every list's cache (sign-out, an account switch, account deletion). */
    public fun clear() {
        directory.deleteRecursively()
    }

    public companion object {
        public const val VERSION: Long = 1
        public const val DIRECTORY_NAME: String = "bills"
    }
}

private fun readJson(file: File): JsonObject? =
    try {
        SyncJson.parseToJsonElement(file.readText(Charsets.UTF_8)) as? JsonObject
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

private fun writeAtomically(
    target: File,
    text: String,
) {
    try {
        val directory = target.absoluteFile.parentFile ?: return
        directory.mkdirs()
        val temporary = File.createTempFile(target.name, ".tmp", directory)
        try {
            temporary.writeText(text, Charsets.UTF_8)
            if (!temporary.renameTo(target)) {
                target.delete()
                temporary.renameTo(target)
            }
        } finally {
            temporary.delete()
        }
    } catch (_: IOException) {
        // A full or read-only disk: what's in memory still goes; the next change writes again.
    }
}

/**
 * Shared-list bills (iOS `SharedBills`, ServicesSharedBills.swift:341-1376): the [BillStore] for a shared list, its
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
) : BillStore {
    private val available = MutableStateFlow<Boolean?>(null)
    private val billsState = MutableStateFlow<Map<UUID, List<BillSnapshot>>>(emptyMap())
    private val settlementsState = MutableStateFlow<Map<UUID, List<BillSettlementSnapshot>>>(emptyMap())
    private val error = MutableStateFlow<BillSyncError?>(null)

    /** Whether the server has bills: null until the probe answers (or after an inconclusive one). */
    public val isAvailable: StateFlow<Boolean?> = available.asStateFlow()

    /** Each list's bills, newest first, with this device's unsent changes. */
    public val billsByList: StateFlow<Map<UUID, List<BillSnapshot>>> = billsState.asStateFlow()

    /** Each list's settlements (M8 builds their UI). */
    public val settlementsByList: StateFlow<Map<UUID, List<BillSettlementSnapshot>>> = settlementsState.asStateFlow()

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

    /** Realtime changes that arrived while each list's pull ran, replayed after it. */
    private val pullBuffers = HashMap<UUID, MutableList<RealtimePostgresChange>>()
    private val pullsOwed = HashSet<UUID>()

    /** Bills this session asked list-notify to announce. */
    private val announced = HashSet<UUID>()
    private val tasks = LinkedHashMap<UUID, Job>()

    init {
        loadOutbox()
    }

    private val me: String? get() = auth.currentUserId?.lowercase()
    private val accountScope: String get() = auth.accountScope

    /** The unsent writes, oldest first. */
    internal val outbox: List<BillOp> get() = ops.toList()

    // Reading

    override fun observeBills(listId: UUID): Flow<List<BillSnapshot>> = billsState.map { it[listId].orEmpty() }.distinctUntilChanged()

    override fun observeBill(id: UUID): Flow<BillSnapshot?> =
        billsState.map { lists -> lists.values.firstNotNullOfOrNull { bills -> bills.firstOrNull { it.id == id } } }.distinctUntilChanged()

    override suspend fun bills(listId: UUID): List<BillSnapshot> = billsNow(listId)

    override suspend fun bill(id: UUID): BillSnapshot? = billNow(id)

    /** The list's bills now (iOS `bills(listID:)`). */
    public fun billsNow(listId: UUID): List<BillSnapshot> = billsState.value[listId].orEmpty()

    /** A bill now, from any list (iOS `bill(id:)`). */
    public fun billNow(id: UUID): BillSnapshot? =
        billsState.value.values.firstNotNullOfOrNull { bills -> bills.firstOrNull { it.id == id } }

    public fun settlements(listId: UUID): List<BillSettlementSnapshot> = settlementsState.value[listId].orEmpty()

    /** Whether the device's user can start bills on the list: its owners and editors ("Scan Bill"; iOS `canCreate`, :418-421). */
    public suspend fun canCreate(listId: UUID): Boolean =
        available.value == true && me != null && listRole(listId).let { it == ShareRole.OWNER || it == ShareRole.EDITOR }

    private suspend fun isMember(listId: UUID?): Boolean {
        listId ?: return false
        return listRole(listId).let { it == ShareRole.OWNER || it == ShareRole.EDITOR || it == ShareRole.VIEWER }
    }

    /** Its creator, the member who paid and the list's owner manage a bill, while still on the list (iOS `canManage`, :428-432). */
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

    // Changes (BillStore; iOS :441-646)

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
        val bill =
            BillSnapshot(
                id = UUID.randomUUID(),
                listId = listId,
                createdBy = me,
                source = bounded.source,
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

    // Settlements (M8 builds the UI; iOS :648-690)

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

    /** Marks a settlement settled (or not, with null). */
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

    public fun deleteSettlement(
        id: UUID,
        listId: UUID,
    ) {
        if (settlements(listId).none { it.id == id }) throw BillStoreError.NotFound()
        tombstone("bill_settlements", Ids.wire(id), listId, null)
    }

    // Change helpers

    /**
     * A bill on screen. Known bills (from memory or the cache) can change offline before this session's probe has
     * answered; only a server known to lack bills refuses (iOS `existing`, :696-702).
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

    /** Queues the announcement after everything queued for the bill, once per bill per session (iOS `announceIfNeeded`, :735-743). */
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

    // Outbox: queueing and coalescing (M7 §7.3; iOS :745-814)

    /**
     * Adds [op] to the outbox, merging where that keeps the order safe:
     * - a patch merges into the bill's last waiting op when that op is a patch or insert of the same row that was never
     *   sent (later keys win), except that the payer never merges into an insert;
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
     * the write that deletes a closed bill may change nothing else (the M7 iOS client review's S1; the backend review).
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

    // Outbox: sending (iOS :816-1081)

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
        /** Accepted; the rows a PATCH returned, if any. */
        data class Accepted(
            val rows: List<JsonObject>,
        ) : Sent

        /** Not now: offline, a timeout, 5xx, 429. */
        data object Later : Sent

        /** Refused for good (400, 403, 404, 409, or a PATCH that matched no row): [code] is PostgREST's. */
        data class Refused(
            val code: String?,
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
                    refuse(op, sent.code)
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

    /** What a reply means for the op (M7 §7.3's table; iOS `classify`, :910-917). */
    private fun classify(reply: HttpResponse): Sent =
        when (reply.status) {
            in 200..299 -> Sent.Accepted(emptyList())
            401, 408, 425, 429, in 500..599 -> Sent.Later
            else -> Sent.Refused(BillWire.errorCode(reply.body))
        }

    private suspend fun send(op: BillOp): Sent =
        try {
            when (op.kind) {
                BillOp.Kind.INSERT -> classify(rest.insertBillRow(op.table, op.objectBody))
                BillOp.Kind.INSERT_MANY -> {
                    val outcome = classify(rest.insertBillRows(op.table, op.rows))
                    if (outcome is Sent.Refused && outcome.code == "23505" && op.table == "bill_participants") {
                        remapDuplicateMembers(op)
                    } else {
                        outcome
                    }
                }
                BillOp.Kind.PATCH -> {
                    val reply = rest.patchBillRow(op.table, op.rowId, op.objectBody)
                    when (val outcome = classify(reply)) {
                        is Sent.Accepted ->
                            BillWire
                                .parseRows(
                                    reply.body,
                                ).let { if (it.isEmpty()) Sent.Refused(null) else Sent.Accepted(it) }
                        else -> outcome // no row: RLS refused it
                    }
                }
                BillOp.Kind.CLAIM -> classify(rest.upsertBillClaim(op.objectBody))
                BillOp.Kind.NOTIFY -> sendNotify(op)
            }
        } catch (_: CancellationException) {
            // The account changed under the request, or the run was cancelled (then this rethrows).
            currentCoroutineContext().ensureActive()
            Sent.Later
        } catch (_: Exception) {
            Sent.Later
        }

    /** list-notify (M7 §4.3; iOS `sendNotify`, :955-968): a 429 waits its `retryAfter` (1-120 s) once; any other answer drops it. */
    private suspend fun sendNotify(op: BillOp): Sent {
        val billId = op.billId ?: return Sent.Accepted(emptyList())
        val reply = rpc.notifyBill(op.listId, billId)
        val index = ops.indexOfFirst { it.id == op.id }
        if (reply.status != 429 || op.attempts > 1 || index < 0) return Sent.Accepted(emptyList())
        val wait = (BillWire.int64(BillWire.parseObject(reply.body)?.get("retryAfter")) ?: 60).coerceIn(1, 120)
        ops[index] = ops[index].copy(notBefore = now().plusSeconds(wait))
        persistOutbox()
        return Sent.Rewritten
    }

    /**
     * A duplicate member (`23505`: the same member added from two devices): the server's place is used instead of this
     * device's, in the snapshot and every later op; a place that was removed comes back (iOS `remapDuplicateMembers`,
     * :970-1009).
     */
    private suspend fun remapDuplicateMembers(op: BillOp): Sent {
        val billId = op.billId ?: return Sent.Refused("23505")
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
        if (remaining.size == op.rows.size) return Sent.Refused("23505") // not a member duplicate
        if (remaining.isEmpty()) {
            ops.removeAt(index)
            ops.addAll(index, restores)
        } else {
            ops[index] = ops[index].copy(body = JsonArray(remaining), attempts = 0)
            ops.addAll(index + 1, restores)
        }
        persistOutbox()
        rebuild(op.listId)
        launch { refresh(listOf(op.listId)) }
        return Sent.Rewritten
    }

    /** Replaces a participant id in the ops after [opId] (claims, the payer, a participant's PATCH; iOS `remap`, :1011-1033). */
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

    /** An accepted op becomes the server's state: the rows a PATCH returned, else the op itself (iOS `accept`, :1035-1052). */
    private fun accept(
        op: BillOp,
        rows: List<JsonObject>,
    ) {
        ops.removeAll { it.id == op.id }
        if (op.kind != BillOp.Kind.NOTIFY) {
            val tables = serverRows[op.listId] ?: BillTables()
            if (rows.isEmpty()) {
                apply(op, tables, me, now())
            } else {
                for (row in rows) {
                    val key = BillTables.key(op.table, row) ?: continue
                    if (BillWire.isTombstone(row)) tables.remove(key, op.table) else tables.upsert(row, op.table)
                }
            }
            serverRows[op.listId] = tables
        }
        persistOutbox()
        rebuild(op.listId)
    }

    /**
     * A refused op is dropped (and, for a bill's insert, everything queued for that bill), the list is pulled again, and the
     * reason is shown (a notify goes silently; iOS `refuse`, :1054-1081).
     */
    private suspend fun refuse(
        op: BillOp,
        code: String?,
    ) {
        if (op.kind == BillOp.Kind.INSERT && op.table == "bills" && op.billId != null) {
            ops.removeAll { it.billId == op.billId }
        } else {
            ops.removeAll { it.id == op.id }
        }
        persistOutbox()
        rebuild(op.listId)
        if (op.kind == BillOp.Kind.NOTIFY) return
        val lineName =
            if (op.kind == BillOp.Kind.CLAIM) {
                val line = BillWire.uuid((op.body as? JsonObject)?.get("line_id"))
                op.billId?.let(::billNow)?.let { bill -> line?.let { bill.line(it)?.name } }
            } else {
                null
            }
        refresh(listOf(op.listId))
        val closed = op.billId?.let(::billNow)?.let { !it.isOpen } ?: false
        val message =
            when {
                op.kind == BillOp.Kind.CLAIM && code == "23514" -> BillStoreError.Claimed(lineName ?: "this line").message
                closed -> BillStoreError.Closed().message
                else -> BillStoreError.Forbidden().message
            }.orEmpty()
        error.value = BillSyncError(op.listId, op.billId, message)
    }

    /** Recomputes a list's bills and settlements: its server rows with the unsent ops on top (iOS `rebuild`, :1117-1126). */
    private fun rebuild(listId: UUID) {
        val pending = ops.filter { it.listId == listId }
        if (serverRows[listId] == null && pending.isEmpty() && billsState.value[listId] == null) return
        val tables = serverRows[listId]?.copy() ?: BillTables()
        val time = now()
        for (op in pending) apply(op, tables, me, time)
        billsState.value = billsState.value + (listId to BillWire.snapshots(tables))
        settlementsState.value = settlementsState.value + (listId to BillWire.settlements(tables))
    }

    // Availability (M7 §7.1)

    /** Asks the server once per signed-in session whether it has bills (again after an inconclusive answer; iOS :1130-1148). */
    public suspend fun probeIfNeeded() {
        if (available.value != null || !auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        probeJob?.let {
            it.join()
            return
        }
        val lease = auth.accountLease
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val reply = attempt { rest.probeBills() } ?: return@launch
                if (lease != auth.accountLease) return@launch
                available.value = BillWire.availability(reply.status, reply.body)
            }
        probeJob = job
        job.join()
        if (probeJob === job) probeJob = null
        if (available.value != true || lease != auth.accountLease) return
        for (listId in ops.map { it.listId }.toSet()) rebuild(listId)
        onAvailable?.invoke()
        launch { flush() }
    }

    // Pull and cache (M7 §7.1)

    /** A bill screen opened on [listId]: its cached bills show at once when nothing's in memory, then it's pulled. */
    public fun open(listId: UUID) {
        if (serverRows[listId] == null) {
            cache.read(listId, accountScope)?.let {
                serverRows[listId] = it
                rebuild(listId)
            }
        }
        launch {
            probeIfNeeded()
            refresh(listOf(listId))
            flush()
        }
    }

    /**
     * Replaces each list's rows with the server's (five paged GETs over all of them), then puts the unsent ops back on top
     * and caches the rows. A list already being pulled is pulled once more after (iOS `refresh(listIDs:)`, :1166-1209).
     */
    public suspend fun refresh(listIds: List<UUID>) {
        if (available.value != true || !auth.isAuthenticated || auth.hasPendingAccountDeletion) return
        val wanted = listIds.toSet()
        pullsOwed += wanted.filter { it in pullBuffers }
        val ids = wanted.filter { it !in pullBuffers }.sortedBy { it.toString() }
        if (ids.isEmpty()) return
        for (id in ids) pullBuffers[id] = mutableListOf()
        val lease = auth.accountLease
        val filter = if (ids.size == 1) "eq.${Ids.wire(ids[0])}" else "in.(${ids.joinToString(",") { Ids.wire(it) }})"
        try {
            val fetched =
                coroutineScope {
                    listOf(
                        "bills" to "list_id=$filter&deleted_at=is.null",
                        "bill_lines" to "list_id=$filter&deleted_at=is.null",
                        "bill_participants" to "list_id=$filter&deleted_at=is.null",
                        "bill_claims" to "list_id=$filter&parts=gt.0",
                        "bill_settlements" to "list_id=$filter&deleted_at=is.null",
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
                serverRows[id] = byList.getValue(id)
                writeCache(id)
                for (change in pullBuffers[id].orEmpty()) applyServerChange(change, id)
            }
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            // Offline or refused: what's shown stays; the next reconnect, foreground or screen pulls again.
        }
        for (id in ids) {
            pullBuffers.remove(id)
            rebuild(id)
        }
        val again = pullsOwed.intersect(ids.toSet())
        pullsOwed -= again
        if (again.isNotEmpty() && lease == auth.accountLease) refresh(again.toList())
    }

    /** The server's rows, never the unsent ops (iOS `writeCache`, :1247-1254). */
    private fun writeCache(listId: UUID) {
        val tables = serverRows[listId] ?: return
        cache.write(listId, accountScope, now().epochSecond, tables)
    }

    // Realtime (M7 §7.4)

    /**
     * A bill table's change from a list's channel, upserted by key into the list its own `list_id` names (a stop's bills
     * arrive on its trip's channel); a tombstone or a claim of 0 removes it; this account's echo of a row it already has is
     * ignored. Rows of a list that isn't loaded wait for its pull; a DELETE (account deletion's cascade) carries only the key
     * and is removed wherever it's held (iOS `apply(_:)`, :1268-1292).
     */
    public fun apply(change: RealtimePostgresChange) {
        if (change.table !in BillTables.NAMES) return
        if (change.kind == RealtimePostgresChange.Kind.DELETE) {
            val key = BillTables.key(change.table, change.oldRecord) ?: return
            for ((listId, tables) in serverRows.entries.toList()) {
                if (tables.row(change.table, key) == null) continue
                tables.remove(key, change.table)
                rebuild(listId)
            }
            return
        }
        val listId = BillWire.uuid(change.record["list_id"])
        // An undecodable row is skipped; the next pull heals it.
        if (listId == null || BillTables.key(change.table, change.record) == null) return
        pullBuffers[listId]?.add(change)
        if (serverRows[listId] == null) return
        applyServerChange(change, listId)
        rebuild(listId)
    }

    private fun applyServerChange(
        change: RealtimePostgresChange,
        listId: UUID,
    ) {
        val record = change.record
        val key = BillTables.key(change.table, record) ?: return
        val tables = serverRows.getOrPut(listId) { BillTables() }
        val removes =
            BillWire.isTombstone(record) || (change.table == "bill_claims" && (BillWire.int64(record["parts"]) ?: 0) <= 0)
        val me = me
        if (!removes && me != null && BillWire.lowerId(record["last_modified_by"]) == me && tables.row(change.table, key) != null) return
        if (removes) tables.remove(key, change.table) else tables.upsert(record, change.table)
    }

    // Outbox file (M7 §7.3)

    private fun persistOutbox() {
        outboxFile.write(accountScope, ops)
    }

    /** The signed-in account's outbox from disk; another account's is ignored. */
    private fun loadOutbox() {
        val loaded = outboxFile.read(accountScope) ?: return
        ops.clear()
        ops += loaded
        for (op in loaded) if (op.kind == BillOp.Kind.NOTIFY) op.billId?.let(announced::add)
    }

    // Account lifecycle (SYNC_SPEC §2.12)

    /** Stops sending (an account transition is starting; iOS `suspend`, :1326-1332). */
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
     * of the old account stays in memory (iOS `resetForAccountTransition`, :1334-1345).
     */
    public fun resetForAccountTransition() {
        suspend()
        probeJob?.cancel()
        probeJob = null
        available.value = null
        serverRows.clear()
        billsState.value = emptyMap()
        settlementsState.value = emptyMap()
        error.value = null
        ops.clear()
        inFlightOpId = null
        failures = 0
        pullBuffers.clear()
        pullsOwed.clear()
        announced.clear()
        cache.clear()
        outboxFile.delete()
    }

    /** The deleted account's cache and outbox, after account deletion. Personal bills aren't touched (iOS :1347-1351). */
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

    /** Waits until every launched pull, send, retry and probe has finished (tests; iOS `settle`, :1364-1375). */
    internal suspend fun settle() {
        repeat(SETTLE_ROUNDS) {
            val next =
                tasks.values.firstOrNull { !it.isCompleted }
                    ?: listOfNotNull(flushJob, retryJob, probeJob).firstOrNull { !it.isCompleted }
                    ?: return
            next.join()
        }
    }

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
        private const val SETTLE_ROUNDS = 1_000

        /**
         * Whether this device should ask list-notify to announce [bill]: it's this account's open bill, not announced yet,
         * with at least one line and another member on it. Guests never count (iOS `needsAnnouncement`, :726-733).
         */
        public fun needsAnnouncement(
            bill: BillSnapshot,
            me: String?,
        ): Boolean {
            val user = me?.lowercase() ?: return false
            if (bill.createdBy != user || !bill.isOpen || bill.notifiedAt != null || bill.lines.isEmpty()) return false
            return bill.participants.any { it.userId != null && it.userId != user }
        }

        /** [op] applied to [tables] as the server will apply it (iOS `apply(_:to:me:now:)`, :1085-1115). */
        public fun apply(
            op: BillOp,
            tables: BillTables,
            me: String?,
            now: Instant,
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
                        if (op.table == "bills" || op.table == "bill_settlements") stamped["created_by"] = creator
                        if (op.table ==
                            "bill_participants"
                        ) {
                            stamped["kind"] = JsonPrimitive(if (row["user_id"] == null) "guest" else "member")
                        }
                        tables.upsert(JsonObject(stamped), op.table)
                    }
                BillOp.Kind.PATCH -> {
                    val row = tables.row(op.table, op.rowId) ?: return
                    val body = op.body as? JsonObject ?: return
                    val merged = (row + body).toMutableMap()
                    val status = BillWire.string(body["status"])
                    if (op.table == "bills" && status != null) {
                        merged["closed_at"] = if (status == "closed") stamp else JsonNull
                        merged["closed_by"] = if (status == "closed") creator else JsonNull
                    }
                    val updated = JsonObject(merged)
                    if (BillWire.isTombstone(updated)) tables.remove(op.rowId, op.table) else tables.upsert(updated, op.table)
                }
                BillOp.Kind.CLAIM -> {
                    val body = op.body as? JsonObject ?: return
                    val row = body.toMutableMap()
                    val billId = op.billId
                    if (billId != null) row["bill_id"] = JsonPrimitive(Ids.wire(billId)) else row.remove("bill_id")
                    row["list_id"] = list
                    if ((BillWire.int64(row["parts"]) ?: 0) >
                        0
                    ) {
                        tables.upsert(JsonObject(row), op.table)
                    } else {
                        tables.remove(op.rowId, op.table)
                    }
                }
                BillOp.Kind.NOTIFY -> Unit
            }
        }

        /** A close, reopen or tombstone: a patch the outbox sends alone ([mergePatch]). */
        private fun isBarrier(body: JsonObject): Boolean = "status" in body || "deleted_at" in body

        /** [body] over [row], a JSON null removing the key (an unsent insert never sends a null). */
        private fun mergedRow(
            row: JsonObject,
            body: JsonObject,
        ): JsonObject {
            val merged = row.toMutableMap()
            for ((key, value) in body) if (value is JsonNull) merged.remove(key) else merged[key] = value
            return JsonObject(merged)
        }

        /** Whether an op still waiting writes [rowId] of [table] (iOS `writes`, :747-752). */
        private fun writes(
            op: BillOp,
            table: String,
            rowId: String,
        ): Boolean {
            if (op.table != table || op.kind == BillOp.Kind.NOTIFY) return false
            if (op.kind == BillOp.Kind.INSERT_MANY) return op.rows.any { BillWire.lowerId(it["id"]) == rowId }
            return op.rowId == rowId
        }

        /** Whether [op] touches [line] (its claims, its row): what a claim mustn't be moved ahead of (iOS `touchesLine`, :754-761). */
        private fun touchesLine(
            op: BillOp,
            line: String,
        ): Boolean =
            when (op.kind) {
                BillOp.Kind.CLAIM -> op.rowId.startsWith("$line:")
                BillOp.Kind.NOTIFY -> false
                else -> op.table == "bill_lines" && writes(op, "bill_lines", line)
            }
    }
}
