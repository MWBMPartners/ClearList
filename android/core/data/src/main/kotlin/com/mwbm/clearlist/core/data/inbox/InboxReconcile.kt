package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.ReceiptStore
import com.mwbm.clearlist.core.data.withPricesOf
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/*
 * The Smart Inbox actions that change what an earlier action made (CONTRACT section 8 "The reconciling kinds", section 15; A-05):
 * `trip.update_plans`, `trip.cancel_plans` and `receipt.refund`. iOS ServicesInboxReconcile.swift (S2-04).
 *
 * - The guard rule ([InboxGuard]) is the Kotlin twin of `applyGuarded` and `compensateGuarded` in
 *   `supabase/functions/_shared/inbox/reconcile.ts`. `supabase/tests/inbox-reconcile-guard-cases.json` holds the cases both sides
 *   pass, and the Kotlin test reads it in place.
 * - A change lands only where the record still holds `from`; where it holds `to` it is done; anywhere else the person edited it, so
 *   it is kept and said so. A start (starts_at, start_date) and an end (ends_at, end_date) each move together.
 * - A cancelled plan is a crossed-out plan (`ListItem.crossedOutAt`, the list's own "cancelled" mark). Nothing is ever deleted.
 * - A refund adds one negative receipt line and applies the guarded total.
 * - Undo puts a field back to `from` only while it still holds `to`; un-crosses only plans this apply crossed out; removes the
 *   refund line only while its fingerprint matches.
 * - A target that isn't on this device (no apply marker) leaves the action unclaimed. A target whose records are all gone is sent to
 *   review with a note; nothing is recreated.
 *
 * A plan's place is text on iOS (`placeName`). Here a plan the inbox made keeps its place as a line of its notes (after the
 * "Until <day>" line when it has one), because a [com.mwbm.clearlist.core.model.Place] needs coordinates the booking doesn't have.
 * A plan the person gave a real place reads and writes that place's name instead.
 *
 * Logs hold no names or text.
 */

// MARK: - The guard rule

public object InboxGuard {
    /** A field's value: text (a title, a timestamp, a day) or an amount in minor units. Unset is null. */
    public sealed interface Value {
        public data class Text(
            val text: String,
        ) : Value

        public data class Number(
            val number: Long,
        ) : Value
    }

    public data class Change(
        val field: String,
        val from: Value?,
        val to: Value?,
    )

    public data class Applied(
        val record: Map<String, Value>,
        val applied: List<String>,
        val already: List<String>,
        val kept: List<String>,
    )

    public data class Compensated(
        val record: Map<String, Value>,
        val restored: List<String>,
        val kept: List<String>,
    )

    /** A plan's start and end each change together: both guards hold or neither field changes. */
    public val groups: List<List<String>> = listOf(listOf("starts_at", "start_date"), listOf("ends_at", "end_date"))

    private fun grouped(changes: List<Change>): List<List<Change>> {
        val out = ArrayList<List<Change>>()
        for (group in groups) {
            val part = changes.filter { it.field in group }
            if (part.isNotEmpty()) out += part
        }
        for (change in changes) if (groups.none { change.field in it }) out += listOf(change)
        return out
    }

    public fun apply(
        record: Map<String, Value>,
        changes: List<Change>,
    ): Applied {
        val out = LinkedHashMap(record)
        val applied = ArrayList<String>()
        val already = ArrayList<String>()
        val kept = ArrayList<String>()
        for (group in grouped(changes)) {
            if (group.all { record[it.field] == it.to }) {
                already += group.map { it.field }
                continue
            }
            if (!group.all { record[it.field] == it.from || record[it.field] == it.to }) {
                kept += group.map { it.field }
                continue
            }
            for (change in group) if (change.to == null) out.remove(change.field) else out[change.field] = change.to
            applied += group.map { it.field }
        }
        return Applied(out, applied, already, kept)
    }

    public fun compensate(
        record: Map<String, Value>,
        changes: List<Change>,
    ): Compensated {
        val out = LinkedHashMap(record)
        val restored = ArrayList<String>()
        val kept = ArrayList<String>()
        for (group in grouped(changes)) {
            if (!group.all { record[it.field] == it.to }) {
                kept += group.map { it.field }
                continue
            }
            for (change in group) if (change.from == null) out.remove(change.field) else out[change.field] = change.from
            restored += group.map { it.field }
        }
        return Compensated(out, restored, kept)
    }
}

// MARK: - Payloads (mirror `validateActionPayload`)

public data class InboxPlanChange(
    val field: String,
    val from: String?,
    val to: String?,
)

public data class InboxReconcilePayload(
    /** The action whose apply made the records (`target.action`). */
    val targetAction: UUID,
    val detail: Detail,
) {
    public data class PlanUpdate(
        val id: UUID,
        val changes: List<InboxPlanChange>,
    )

    public data class PlanCancel(
        val id: UUID,
        val title: String?,
    )

    public data class Refund(
        val line: UUID,
        val receipt: UUID,
        val currency: String,
        val amountMinor: Long,
        val refundedOn: String?,
        val totalFrom: Long?,
        val totalTo: Long?,
    )

    public sealed interface Detail {
        public data class Update(
            val plans: List<PlanUpdate>,
        ) : Detail

        public data class Cancel(
            val plans: List<PlanCancel>,
            val refundMinor: Long?,
            val refundCurrency: String?,
        ) : Detail

        public data class RefundDetail(
            val refund: Refund,
        ) : Detail
    }

    /** Ids of the plans this action names, in order; empty for a refund. */
    val planIds: List<UUID>
        get() =
            when (detail) {
                is Detail.Update -> detail.plans.map { it.id }
                is Detail.Cancel -> detail.plans.map { it.id }
                is Detail.RefundDetail -> emptyList()
            }
}

public object InboxReconcilePayloads {
    public val planFields: List<String> = listOf("title", "starts_at", "ends_at", "start_date", "end_date", "place")

    private fun fail(reason: String): Nothing = throw InboxPayloadException(InboxPayloadError(reason))

    private fun length(value: String): Int = value.codePointCount(0, value.length)

    private fun JsonElement?.string(): String? = (this as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content

    /** A plan field's value in a change: null for `null`, else what `trip.add_plans` takes for that field. */
    private fun planValue(
        field: String,
        json: JsonElement,
    ): String? {
        if (json is JsonNull) return null
        val value = json.string() ?: fail("a change value is not valid for its field")
        val ok =
            when (field) {
                "title" -> length(value) in 1..200
                "place" -> length(value) in 1..300
                "start_date", "end_date" -> InboxPayloads.isValidDay(value)
                else -> InboxPayloads.payloadTimestamp(value) != null
            }
        if (!ok) fail("a change value is not valid for its field")
        return value
    }

    private fun minor(
        json: JsonElement?,
        positive: Boolean = false,
    ): Long? = json.safeInt()?.takeIf { it >= (if (positive) 1 else 0) }

    private fun JsonElement?.safeInt(): Long? = InboxPayloads.run { this@safeInt.safeInteger() }

    private fun currency(json: JsonElement?): String? {
        val value = json.string() ?: return null
        return value.takeIf { it.length == 3 && it.all { c -> c in 'A'..'Z' } }
    }

    private fun uuid(json: JsonElement?): UUID? = InboxPayloads.uuid(json)

    private fun onlyKeys(
        json: JsonElement?,
        allowed: Set<String>,
    ): Boolean = InboxPayloads.only(json, allowed)

    /** [kind] is one of the three reconciling kinds; anything the server's `validateActionPayload` refuses, this refuses. */
    public fun parse(
        kind: InboxActionKind,
        payload: JsonElement,
    ): InboxReconcilePayload {
        val body = payload as? JsonObject ?: fail("an action payload must be an object")
        if (InboxPayloads.hasOwnerField(payload)) fail("an action payload must not name an owner")
        val ids = body["new_ids"] as? JsonObject ?: fail("new_ids is required")
        val target = body["target"]
        val targetKeys = if (kind == InboxActionKind.RECEIPT_REFUND) setOf("action", "receipt") else setOf("action")
        val action = (target as? JsonObject)?.get("action")?.let(::uuid)
        if (!onlyKeys(target, targetKeys) ||
            action == null ||
            (kind == InboxActionKind.RECEIPT_REFUND && uuid(target["receipt"]) == null)
        ) {
            fail("the target must name the action")
        }
        return when (kind) {
            InboxActionKind.TRIP_UPDATE_PLANS -> {
                if (!onlyKeys(body, setOf("new_ids", "target", "plans")) ||
                    !onlyKeys(ids, emptySet())
                ) {
                    fail("unknown field in trip.update_plans")
                }
                val plans =
                    planRows(body["plans"], setOf("id", "changes")).map { (id, row) ->
                        val list = row["changes"] as? JsonArray
                        if (list == null || list.size !in 1..6) fail("a plan holds 1 to 6 changes")
                        val seen = HashSet<String>()
                        val changes = ArrayList<InboxPlanChange>()
                        for (item in list) {
                            val fieldRow = item as? JsonObject
                            val field = fieldRow?.get("field").string()
                            if (!onlyKeys(item, setOf("field", "from", "to")) ||
                                fieldRow == null ||
                                "from" !in fieldRow ||
                                "to" !in fieldRow ||
                                field == null ||
                                field !in planFields
                            ) {
                                fail("a change is {field, from, to}")
                            }
                            if (!seen.add(field)) fail("a field changes once per plan")
                            val before = planValue(field, fieldRow.getValue("from"))
                            val after = planValue(field, fieldRow.getValue("to"))
                            if (field == "title" && after == null) fail("a plan keeps its title")
                            if (before == after) fail("a change must change the value")
                            changes += InboxPlanChange(field, before, after)
                        }

                        fun to(field: String): String? = changes.firstOrNull { it.field == field }?.to
                        if ((to("starts_at") != null && to("start_date") != null) || (to("ends_at") != null && to("end_date") != null)) {
                            fail("a plan has a time or a date, not both")
                        }
                        InboxReconcilePayload.PlanUpdate(id, changes)
                    }
                InboxReconcilePayload(action, InboxReconcilePayload.Detail.Update(plans))
            }
            InboxActionKind.TRIP_CANCEL_PLANS -> {
                if (!onlyKeys(body, setOf("new_ids", "target", "plans", "refund")) || !onlyKeys(ids, emptySet())) {
                    fail("unknown field in trip.cancel_plans")
                }
                val plans =
                    planRows(body["plans"], setOf("id", "title")).map { (id, row) ->
                        var title: String? = null
                        if ("title" in row) {
                            val text = row["title"].string()
                            if (text == null || length(text) !in 1..200) fail("a plan title is not valid")
                            title = text
                        }
                        InboxReconcilePayload.PlanCancel(id, title)
                    }
                var refundMinor: Long? = null
                var refundCurrency: String? = null
                body["refund"]?.let { refund ->
                    val amount = (refund as? JsonObject)?.get("amount_minor")?.let { minor(it, positive = true) }
                    val code = (refund as? JsonObject)?.get("currency")?.let(::currency)
                    if (!onlyKeys(refund, setOf("amount_minor", "currency")) || amount == null || code == null) fail("refund is not valid")
                    refundMinor = amount
                    refundCurrency = code
                }
                InboxReconcilePayload(action, InboxReconcilePayload.Detail.Cancel(plans, refundMinor, refundCurrency))
            }
            InboxActionKind.RECEIPT_REFUND -> {
                if (!onlyKeys(body, setOf("new_ids", "target", "currency", "amount_minor", "refunded_on", "changes")) ||
                    !onlyKeys(ids, setOf("line"))
                ) {
                    fail("unknown field in receipt.refund")
                }
                val line = uuid(ids["line"])
                val receipt = uuid(target["receipt"])
                if (line == null || receipt == null) fail("new_ids.line must be a UUID")
                val code = currency(body["currency"]) ?: fail("currency must be an ISO 4217 code")
                val amount = minor(body["amount_minor"], positive = true) ?: fail("amount_minor must be a positive integer")
                var day: String? = null
                if ("refunded_on" in body) {
                    val text = body["refunded_on"].string()
                    if (text == null || !InboxPayloads.isValidDay(text)) fail("refunded_on must be YYYY-MM-DD")
                    day = text
                }
                var totalFrom: Long? = null
                var totalTo: Long? = null
                if ("changes" in body) {
                    val list = body["changes"] as? JsonArray
                    if (list == null || list.size > 1) fail("changes is not valid")
                    val item = list.firstOrNull() as? JsonObject
                    if (item != null) {
                        val from = minor(item["from"])
                        val to = minor(item["to"])
                        if (!onlyKeys(item, setOf("field", "from", "to")) ||
                            item["field"].string() != "total_minor" ||
                            from == null ||
                            to == null ||
                            from == to
                        ) {
                            fail("changes is not valid")
                        }
                        totalFrom = from
                        totalTo = to
                    }
                }
                InboxReconcilePayload(
                    action,
                    InboxReconcilePayload.Detail.RefundDetail(
                        InboxReconcilePayload.Refund(line, receipt, code, amount, day, totalFrom, totalTo),
                    ),
                )
            }
            else -> fail("not a reconciling action")
        }
    }

    /** 1 to 20 plans, each an object of [keys] with a distinct UUID `id`; the plan objects by id, in order. */
    private fun planRows(
        json: JsonElement?,
        keys: Set<String>,
    ): List<Pair<UUID, JsonObject>> {
        val list = json as? JsonArray
        if (list == null || list.size !in 1..20) fail("plans must hold 1 to 20 plans")
        val seen = HashSet<UUID>()
        return list.map { item ->
            val row = item as? JsonObject
            val id = row?.get("id")?.let(::uuid)
            if (row == null || !onlyKeys(item, keys) || id == null || !seen.add(id)) fail("a plan needs a distinct id")
            id to row
        }
    }
}

// MARK: - What an apply did, kept on this device

/**
 * What this device did for one reconciling action: the fields written, done, kept, the plans it crossed out. Undo reads it so it
 * puts back only what the apply changed; the row reads it to say what was kept (iOS `InboxReconcileReport`).
 */
@Serializable
public data class InboxReconcileReport(
    /** Plan id (lower case) to the contract fields this apply wrote. */
    val applied: Map<String, List<String>> = emptyMap(),
    /** Fields already holding the new value. */
    val already: Map<String, List<String>> = emptyMap(),
    /** Fields the person had edited ("cancelled" when a ticked plan wasn't crossed out). */
    val kept: Map<String, List<String>> = emptyMap(),
    /** Plans this apply crossed out (undo un-crosses only these). */
    val cancelled: List<String> = emptyList(),
    val alreadyCancelled: List<String> = emptyList(),
    /** Plans (or the receipt) that weren't on this device. */
    val missing: List<String> = emptyList(),
    /** A receipt total: "applied", "already" or "kept". */
    val total: String? = null,
    /** Why the action went back to review instead of applying. */
    val review: String? = null,
) {
    public val keptCount: Int get() = kept.size + if (total == "kept") 1 else 0
}

public class InboxReconcileReports(
    private val prefs: PreferenceStore,
    public val scope: String,
) {
    private val serializer = MapSerializer(kotlinx.serialization.serializer<String>(), InboxReconcileReport.serializer())

    private fun load(): Map<String, InboxReconcileReport> =
        prefs.getString(key(scope))?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() } ?: emptyMap()

    private fun save(all: Map<String, InboxReconcileReport>) {
        if (all.isEmpty()) prefs.remove(key(scope)) else prefs.putString(key(scope), Json.encodeToString(serializer, all))
    }

    public fun report(action: UUID): InboxReconcileReport? = load()[action.toString().lowercase()]

    public fun set(
        report: InboxReconcileReport,
        action: UUID,
    ): Unit = save(load() + (action.toString().lowercase() to report))

    public fun clear(action: UUID): Unit = save(load() - action.toString().lowercase())

    public companion object {
        private fun key(scope: String) = "clearlist.inbox.reconcileReports.$scope"

        public fun removeAll(
            scope: String,
            prefs: PreferenceStore,
        ): Unit = prefs.remove(key(scope))

        /** The action went back to review because its records are gone: confirming again can't help, so only Dismiss shows. */
        public fun holdsForReview(
            state: String,
            actionId: UUID,
            scope: String,
            prefs: PreferenceStore,
        ): Boolean = state == "proposed" && InboxReconcileReports(prefs, scope).report(actionId)?.review != null
    }
}

// MARK: - Plans as guarded records

/** How a trip plan reads and writes through the contract's field names. */
public object InboxPlanRecord {
    private const val UNTIL = "Until "

    internal fun untilDay(line: String?): String? {
        if (line == null || !line.startsWith(UNTIL)) return null
        val day = line.drop(UNTIL.length)
        return day.takeIf { InboxPayloads.isValidDay(it) }
    }

    /** The notes as "Until <day>" (when the first line is that) and the lines after it. */
    private fun split(notes: String?): Pair<String?, List<String>> {
        val lines = notes?.split("\n").orEmpty().filter { it.isNotEmpty() }
        val until = untilDay(lines.firstOrNull())
        return until to (if (until != null) lines.drop(1) else lines)
    }

    private fun join(
        until: String?,
        rest: List<String>,
    ): String? = (listOfNotNull(until?.let { UNTIL + it }) + rest).joinToString("\n").ifEmpty { null }

    public fun stamp(epoch: Long): String = Instant.ofEpochSecond(epoch).toString()

    /** A change value in the form the record reads: a timestamp becomes its UTC instant, a title is trimmed and bounded. */
    public fun canonical(
        field: String,
        value: String?,
    ): InboxGuard.Value? {
        if (value == null) return null
        return InboxGuard.Value.Text(
            when (field) {
                "starts_at", "ends_at" -> {
                    val epoch = InboxPayloads.payloadTimestamp(value)?.let { ServerBounds.epochSeconds(it) }
                    if (epoch != null) stamp(epoch) else value
                }
                "title" ->
                    SwiftText.trimmed(ServerBounds.text(SwiftText.trimmed(value), ServerBounds.NAME_LENGTH))
                "place" -> ServerBounds.text(value, ServerBounds.NAME_LENGTH)
                else -> value
            },
        )
    }

    private fun placeText(item: ListItem): String? = item.place?.name ?: split(item.notes).second.joinToString("\n").ifEmpty { null }

    public fun record(item: ListItem): Map<String, InboxGuard.Value> {
        val record = LinkedHashMap<String, InboxGuard.Value>()
        record["title"] = InboxGuard.Value.Text(item.name)
        val start = item.startAt?.let { ServerBounds.epochSeconds(it) }
        if (start != null) {
            record["starts_at"] = InboxGuard.Value.Text(stamp(start))
        } else {
            item.dayDate?.let { record["start_date"] = InboxGuard.Value.Text(it) }
        }
        val end = item.endAt?.let { ServerBounds.epochSeconds(it) }
        if (end != null) {
            record["ends_at"] = InboxGuard.Value.Text(stamp(end))
        } else {
            split(item.notes).first?.let { record["end_date"] = InboxGuard.Value.Text(it) }
        }
        placeText(item)?.let { record["place"] = InboxGuard.Value.Text(it) }
        return record
    }

    public fun guardChanges(changes: List<InboxPlanChange>): List<InboxGuard.Change> =
        changes.map { InboxGuard.Change(it.field, canonical(it.field, it.from), canonical(it.field, it.to)) }

    /** An "end date" can only be written into a plan with a real place when its notes are empty or already that end-day note. */
    private fun canWriteEndDay(item: ListItem): Boolean = item.place == null || split(item.notes).second.isEmpty()

    /** [item] with the [fields] of [new] written: only what the guard applied (or restored) is touched. */
    public fun written(
        item: ListItem,
        new: Map<String, InboxGuard.Value>,
        fields: Set<String>,
        zone: ZoneId,
    ): ListItem {
        fun text(field: String): String? = (new[field] as? InboxGuard.Value.Text)?.text
        var out = item
        if ("title" in fields) text("title")?.let { out = out.copy(name = it) }
        var (until, rest) = split(item.notes)
        var notesTouched = false
        if ("place" in fields) {
            val place = text("place")
            val real = item.place
            if (real != null) {
                out = out.copy(place = if (place == null) null else real.copy(name = place))
            } else {
                rest = listOfNotNull(place)
                notesTouched = true
            }
        }
        if (fields.any { it == "starts_at" || it == "start_date" }) {
            val start = text("starts_at")?.let { InboxPayloads.payloadTimestamp(it) }
            out =
                if (start != null) {
                    out.copy(startAt = start, dayDate = ServerBounds.dayDate(TripTime.localDate(start, zone)))
                } else {
                    out.copy(startAt = null, dayDate = ServerBounds.dayDate(text("start_date")))
                }
        }
        if (fields.any { it == "ends_at" || it == "end_date" }) {
            out = out.copy(endAt = text("ends_at")?.let { InboxPayloads.payloadTimestamp(it) })
            if ("end_date" in fields) {
                until = text("end_date")
                notesTouched = true
            }
        }
        if (notesTouched) out = out.copy(notes = join(until, rest)?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) })
        if (fields.any { it in setOf("starts_at", "start_date", "ends_at", "end_date") }) {
            val times =
                ServerBounds.planTimes(
                    out.startAt?.let { ServerBounds.epochSeconds(it) },
                    out.endAt?.let { ServerBounds.epochSeconds(it) },
                    out.durationMinutes,
                )
            out =
                out.copy(
                    startAt = times.first?.let(Instant::ofEpochSecond),
                    endAt = times.second?.let(Instant::ofEpochSecond),
                    durationMinutes = times.third,
                )
        }
        return out
    }

    public class Applied(
        public val applied: List<String>,
        public val already: List<String>,
        public val kept: List<String>,
        public val item: ListItem?,
    )

    /** Applies a plan's changes under the guards; the new item when something was written. */
    public fun apply(
        changes: List<InboxPlanChange>,
        item: ListItem,
        zone: ZoneId,
    ): Applied {
        var remaining = changes
        val kept = ArrayList<String>()
        val end = remaining.firstOrNull { it.field == "end_date" }
        if (end?.to != null && !canWriteEndDay(item)) {
            val group = InboxGuard.groups[1]
            kept += remaining.filter { it.field in group }.map { it.field }
            remaining = remaining.filter { it.field !in group }
        }
        val result = InboxGuard.apply(record(item), guardChanges(remaining))
        val written = if (result.applied.isEmpty()) null else written(item, result.record, result.applied.toSet(), zone)
        return Applied(result.applied, result.already, result.kept + kept, written)
    }

    public class Compensated(
        public val restored: List<String>,
        public val kept: List<String>,
        public val item: ListItem?,
    )

    /** Puts back only the [fields] this apply wrote, and only where the plan still holds the value it wrote. */
    public fun compensate(
        changes: List<InboxPlanChange>,
        fields: Set<String>,
        item: ListItem,
        zone: ZoneId,
    ): Compensated {
        val named = changes.filter { it.field in fields }
        if (named.isEmpty()) return Compensated(emptyList(), emptyList(), null)
        val result = InboxGuard.compensate(record(item), guardChanges(named))
        val written = if (result.restored.isEmpty()) null else written(item, result.record, result.restored.toSet(), zone)
        return Compensated(result.restored, result.kept, written)
    }
}

// MARK: - The writer

public class InboxReconcileOutcome {
    public val fingerprints: MutableMap<String, String> = LinkedHashMap()
    public var created: Int = 0
    public var already: Int = 0
    public var report: InboxReconcileReport = InboxReconcileReport()
}

public class InboxReconcileWriter(
    private val lists: ListStore,
    private val repository: ListRepository,
    private val receipts: ReceiptStore,
    private val zone: () -> ZoneId,
    private val clock: () -> Instant,
) {
    public sealed interface Readiness {
        public data object Ready : Readiness

        /** The target action isn't applied on this device (yet): leave the action unclaimed. */
        public data object Waiting : Readiness

        /** Nothing to change here any more: ask the person. */
        public data class Review(
            val note: String,
        ) : Readiness
    }

    private class Found(
        val list: ClearList,
        val item: ListItem,
        val lists: List<ClearList>,
        val siblings: List<ListItem>,
    )

    private suspend fun snapshot(account: String): Pair<List<ClearList>, Map<ListKey, List<ListItem>>> {
        val all =
            (
                lists
                    .activeLists(
                        account,
                    ).first() + lists.templates(account).first() + lists.archivedLists(account).first()
            ).distinctBy { it.key }
        return all to lists.visibleItems(account).first()
    }

    private fun find(
        id: UUID,
        all: List<ClearList>,
        items: Map<ListKey, List<ListItem>>,
    ): Found? {
        for ((key, rows) in items) {
            val item = rows.firstOrNull { it.id == id } ?: continue
            val list = all.firstOrNull { it.key == key } ?: continue
            return Found(list, item, all, rows)
        }
        return null
    }

    private fun planZone(found: Found): ZoneId = TripTree.zone(found.list, TripTree.tree(found.list.treeRootId, found.lists), zone())

    private fun scale(currency: String): Double {
        var scale = 1.0
        repeat(maxOf(0, CurrencyFormat.fractionDigits(currency))) { scale *= 10.0 }
        return scale
    }

    private fun minor(receipt: com.mwbm.clearlist.core.featureslogic.Receipt): Long = Math.round(receipt.total * scale(receipt.currency))

    /**
     * Whether [found] is on a personal trip of [account]'s own: not shared, and not another account's backup. A trip that was
     * shared since the original filing is never changed without a person's decision (P1-L1; iOS `isPersonal`).
     */
    private fun isPersonal(
        found: Found,
        account: String,
    ): Boolean {
        val list = found.list
        if (list.isSharedRemotely) return false
        val root = found.lists.firstOrNull { it.id == list.treeRootId } ?: list
        return !root.isSharedRemotely &&
            (root.backupAccountScope == null || root.backupAccountScope == ClearList.UNASSIGNED_SCOPE || root.backupAccountScope == account)
    }

    /**
     * [allowed] are the ids the target action's own apply recorded on this device ([allowedIds]); null when it never did. A
     * change naming any other id, or a plan on a trip that isn't personal, goes to review (P1-L1).
     */
    public suspend fun readiness(
        payload: InboxReconcilePayload,
        targetApplied: Boolean,
        allowed: Set<String>?,
        account: String,
    ): Readiness {
        if (!targetApplied) return Readiness.Waiting
        if (allowed == null) return Readiness.Review(NOT_THEIRS)
        return when (val detail = payload.detail) {
            is InboxReconcilePayload.Detail.Update, is InboxReconcilePayload.Detail.Cancel -> {
                if (!payload.planIds.all { it.toString().lowercase() in allowed }) return Readiness.Review(NOT_THEIRS)
                val (all, items) = snapshot(account)
                val present = payload.planIds.mapNotNull { find(it, all, items) }
                if (present.isEmpty()) return Readiness.Review(PLANS_GONE)
                if (present.all { isPersonal(it, account) }) Readiness.Ready else Readiness.Review(NOT_PERSONAL)
            }
            is InboxReconcilePayload.Detail.RefundDetail -> {
                val refund = detail.refund
                if (refund.receipt.toString().lowercase() !in allowed) return Readiness.Review(NOT_THEIRS)
                val target = receipts.receipt(refund.receipt) ?: return Readiness.Review(RECEIPT_GONE)
                if (target.currency != refund.currency) {
                    Readiness.Review(
                        "This refund is in ${refund.currency} but the receipt is in ${target.currency}, so nothing was changed.",
                    )
                } else {
                    Readiness.Ready
                }
            }
        }
    }

    /** Writes the change (the caller adds the marker). Idempotent: a plan or line that already shows the result is counted as done. */
    public suspend fun write(
        payload: InboxReconcilePayload,
        allowed: Set<String>,
        account: String,
    ): InboxReconcileOutcome {
        val outcome = InboxReconcileOutcome()
        var report = outcome.report
        when (val detail = payload.detail) {
            is InboxReconcilePayload.Detail.Update -> {
                for (plan in detail.plans) {
                    val key = plan.id.toString().lowercase()
                    val (all, items) = snapshot(account)
                    // A plan outside [allowed] (the ids the target made), or on a trip that isn't personal, is never touched (P1-L1).
                    val found = find(plan.id, all, items)?.takeIf { key in allowed && isPersonal(it, account) }
                    if (found == null) {
                        report = report.copy(missing = report.missing + key)
                        continue
                    }
                    val result = InboxPlanRecord.apply(plan.changes, found.item, planZone(found))
                    result.item?.let { edit(found, it) }
                    if (result.applied.isNotEmpty()) report = report.copy(applied = report.applied + (key to result.applied))
                    if (result.already.isNotEmpty()) report = report.copy(already = report.already + (key to result.already))
                    if (result.kept.isNotEmpty()) report = report.copy(kept = report.kept + (key to result.kept))
                    outcome.already += if (result.already.isEmpty()) 0 else 1
                }
            }
            is InboxReconcilePayload.Detail.Cancel -> {
                for (plan in detail.plans) {
                    val key = plan.id.toString().lowercase()
                    val (all, items) = snapshot(account)
                    // A plan outside [allowed] (the ids the target made), or on a trip that isn't personal, is never touched (P1-L1).
                    val found = find(plan.id, all, items)?.takeIf { key in allowed && isPersonal(it, account) }
                    if (found == null) {
                        report = report.copy(missing = report.missing + key)
                        continue
                    }
                    if (found.item.crossedOutAt != null) {
                        report = report.copy(alreadyCancelled = report.alreadyCancelled + key)
                        outcome.already += 1
                        continue
                    }
                    // A ticked plan is done; ticking wins over crossing out, so crossing it out would show nothing.
                    if (found.item.isChecked) {
                        report = report.copy(kept = report.kept + (key to listOf("cancelled")))
                        continue
                    }
                    repository.editItem(found.list, found.item.id) { it.withCrossedOut(true, null, clock()) }
                    report = report.copy(cancelled = report.cancelled + key)
                }
            }
            is InboxReconcilePayload.Detail.RefundDetail -> {
                val refund = detail.refund
                val target = receipts.receipt(refund.receipt)?.takeIf { refund.receipt.toString().lowercase() in allowed }
                if (target == null) {
                    report = report.copy(missing = report.missing + refund.receipt.toString().lowercase())
                } else if (target.items.any { it.id == refund.line }) {
                    outcome.already = 1
                } else {
                    val amount = refund.amountMinor / scale(target.currency)
                    val name = refund.refundedOn?.let { "Refund on $it" } ?: "Refund"
                    val line =
                        ReceiptItem(
                            id = refund.line,
                            name = ServerBounds.text(name, ServerBounds.NAME_LENGTH),
                            quantity = 1,
                            unitPrice = -amount,
                            totalPrice = -amount,
                        )
                    var updated = target.copy(items = target.items + line)
                    outcome.created = 1
                    outcome.fingerprints[refund.line.toString().lowercase()] = InboxFingerprint.line(line)
                    val from = refund.totalFrom
                    val to = refund.totalTo
                    if (from != null && to != null) {
                        val result =
                            InboxGuard.apply(
                                mapOf("total_minor" to InboxGuard.Value.Number(minor(target))),
                                listOf(InboxGuard.Change("total_minor", InboxGuard.Value.Number(from), InboxGuard.Value.Number(to))),
                            )
                        if (result.applied.isNotEmpty()) {
                            updated = updated.copy(total = to / scale(target.currency))
                            report = report.copy(total = "applied")
                        } else {
                            report = report.copy(total = if (result.already.isEmpty()) "kept" else "already")
                        }
                    }
                    receipts.save(updated)
                }
            }
        }
        outcome.report = report
        return outcome
    }

    /** Writes [new] over the plan, keeping its day's order as `trip.add_plans` does. */
    private suspend fun edit(
        found: Found,
        new: ListItem,
    ) {
        val oldDay = found.item.dayDate
        var changed = new
        if (new.dayDate != oldDay && new.dayDate != null) {
            val others = found.siblings.filter { it.dayDate == new.dayDate && it.id != new.id }
            changed = changed.copy(sortOrder = (others.maxOfOrNull { it.sortOrder } ?: -1) + 1)
        }
        // Only a price this changes is written: a linked row's is its item's (`ListRepository.editItem`).
        repository.editItem(found.list, found.item.id) { latest ->
            if (changed.withPricesOf(found.item) == changed) changed.withPricesOf(latest) else changed
        }
        var all = found.siblings.map { if (it.id == changed.id) changed else it }
        for (day in setOfNotNull(oldDay, changed.dayDate)) all = TripPlanEdits.normalize(all, day)
        val byId = all.associateBy { it.id }
        for (sibling in found.siblings) {
            val after = byId[sibling.id] ?: continue
            val before = if (sibling.id == changed.id) changed else sibling
            if (after.sortOrder != before.sortOrder) repository.editItem(found.list, sibling.id) { it.copy(sortOrder = after.sortOrder) }
        }
    }

    /** Compensates what [report] says the apply did, under the guards. */
    public suspend fun compensate(
        payload: InboxReconcilePayload,
        report: InboxReconcileReport?,
        recorded: Map<String, String>,
        account: String,
    ): InboxUndoReport {
        val removed = ArrayList<UUID>()
        val kept = ArrayList<UUID>()
        when (val detail = payload.detail) {
            is InboxReconcilePayload.Detail.Update -> {
                for (plan in detail.plans) {
                    val key = plan.id.toString().lowercase()
                    val (all, items) = snapshot(account)
                    val found = find(plan.id, all, items) ?: continue
                    // Without a report, nothing is known to have been written by this apply: leave it be.
                    val fields =
                        report
                            ?.applied
                            ?.get(key)
                            .orEmpty()
                            .toSet()
                    val result = InboxPlanRecord.compensate(plan.changes, fields, found.item, planZone(found))
                    result.item?.let { edit(found, it) }
                    if (result.kept.isNotEmpty()) kept += plan.id
                }
            }
            is InboxReconcilePayload.Detail.Cancel -> {
                val crossed = report?.cancelled.orEmpty().toSet()
                for (plan in detail.plans) {
                    if (plan.id.toString().lowercase() !in crossed) continue
                    val (all, items) = snapshot(account)
                    val found = find(plan.id, all, items) ?: continue
                    if (found.item.crossedOutAt == null) continue
                    repository.editItem(found.list, found.item.id) { it.withCrossOutCleared() }
                }
            }
            is InboxReconcilePayload.Detail.RefundDetail -> {
                val refund = detail.refund
                val key = refund.line.toString().lowercase()
                var target = receipts.receipt(refund.receipt)
                val line = target?.items?.firstOrNull { it.id == refund.line }
                if (target != null && line != null) {
                    if (recorded[key] == InboxFingerprint.line(line)) {
                        target = target.copy(items = target.items.filter { it.id != refund.line })
                        receipts.save(target)
                        removed += refund.line
                    } else {
                        kept += refund.line
                    }
                }
                val from = refund.totalFrom
                val to = refund.totalTo
                if (report?.total == "applied" && from != null && to != null) {
                    val now = receipts.receipt(refund.receipt)
                    if (now != null) {
                        val back =
                            InboxGuard.compensate(
                                mapOf("total_minor" to InboxGuard.Value.Number(minor(now))),
                                listOf(InboxGuard.Change("total_minor", InboxGuard.Value.Number(from), InboxGuard.Value.Number(to))),
                            )
                        if (back.restored.isNotEmpty()) {
                            receipts.save(now.copy(total = from / scale(now.currency)))
                        } else {
                            kept += refund.receipt
                        }
                    }
                }
            }
        }
        return InboxUndoReport(removed, kept)
    }

    public companion object {
        public const val NOT_THEIRS: String =
            "This change names records the original filing didn't make here, so nothing was changed."
        public const val NOT_PERSONAL: String =
            "These plans are on a trip that is shared or isn't yours alone, so they weren't changed automatically."

        /** The ids the target action's own apply recorded on this device (lower case); null when this device never recorded it. */
        public fun allowedIds(
            payload: InboxReconcilePayload,
            ledger: InboxAppliedLedger,
        ): Set<String>? =
            ledger
                .recorded(payload.targetAction)
                ?.keys
                ?.map { it.lowercase() }
                ?.toSet()

        public const val PLANS_GONE: String = "These plans aren't on this device any more, so nothing was changed."
        public const val RECEIPT_GONE: String = "This receipt isn't on this device any more, so nothing was changed."
    }
}
