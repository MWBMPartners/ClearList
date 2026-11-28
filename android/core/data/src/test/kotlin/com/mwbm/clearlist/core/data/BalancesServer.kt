package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.data.SharedBillsTest.BillServer
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.NIL_ID
import com.mwbm.clearlist.core.data.SharedBillsTest.Companion.str
import com.mwbm.clearlist.core.featureslogic.PaymentProvider
import com.mwbm.clearlist.core.featureslogic.RecurrenceDates
import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

// The scripted server as 20261107170000_balances.sql has it (iOS `BillServer`'s M8 extension, SharedBillsBalancesTests.swift:38-445): its
// settlement guard and "cancel, undo or restore" policy, the group-whole rule, the answer RPCs, the templates and
// `clearlist_add_recurring_bill`, the payment handles. Without the migration (`hasBalances` false): no templates (PGRST205), no RPCs
// (PGRST202), no handle columns (42703).

private val BALANCES_RPCS =
    setOf("clearlist_confirm_settlement", "clearlist_decline_settlement", "clearlist_add_recurring_bill", "clearlist_payment_links")
private const val GROUP_MESSAGE = "A group is one payment between two people, recorded at once"
private val RECURRENCE_SERVER_OWNED =
    setOf("id", "list_id", "created_by", "next_index", "next_due", "last_bill_id", "created_at", "updated_at", "last_modified_by")

private fun BillServer.send(
    status: Int,
    json: JsonElement,
): HttpResponse = reply(status, json)

private fun obj(vararg pairs: Pair<String, Any?>): JsonObject = SharedBillsTest.obj(*pairs)

private fun params(query: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (part in query.split('&').filter { it.isNotEmpty() }) {
        val pair = part.split('=', limit = 2)
        out.putIfAbsent(pair[0], pair.getOrElse(1) { "" })
    }
    return out
}

private fun lists(filter: String): Set<String> =
    if (filter.startsWith("eq.")) {
        setOf(filter.drop(3))
    } else {
        filter
            .drop(4)
            .dropLast(1)
            .split(',')
            .toSet()
    }

/** A party as the guard compares them: an account, or a guest's NFC-lowercased name. */
private fun party(
    row: Map<String, JsonElement>,
    side: String,
): String? {
    row.str("${side}_user_id")?.let { return "m:" + it.lowercase() }
    row.str("${side}_guest")?.let { return "g:" + Normalizer.normalize(it, Normalizer.Form.NFC).lowercase(Locale.ROOT) }
    return null
}

private fun number(value: JsonElement?): Long? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()

private fun isNull(value: JsonElement?): Boolean = value == null || value is JsonNull

private fun BillServer.clockText(): String = SupabaseTimestamp.format(clock)

/** `clearlist_settlement_authority`: its recipient; a converted settle-up's other person than its recorder. */
internal fun BillServer.authority(row: Map<String, JsonElement>): String? {
    val from = row.str("from_user_id")
    val to = row.str("to_user_id")
    val converted = number(row["paid_minor"]) != null
    return if (converted && from != row.str("created_by")) from else to
}

/** M8's answers (null: M7's `respond` answers). */
internal fun BillServer.respondBalances(sent: BillServer.Sent): HttpResponse? {
    val path = sent.path
    val method = sent.method
    val query = sent.query
    val body = sent.body
    val representation = sent.prefer?.contains("return=representation") == true
    scripted[path]?.let { queue ->
        if (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            return send(next.first, next.second)
        }
    }
    val params = params(query)
    if (path == "/rest/v1/bill_recurrences" && params["id"] == "eq.$NIL_ID" && params["select"] == "id") {
        return when (hasBalances) {
            true -> send(200, JsonArray(emptyList()))
            false -> send(404, obj("code" to "PGRST205", "message" to "Could not find the table 'public.bill_recurrences'"))
            null -> send(503, obj("message" to "unavailable"))
        }
    }
    val rpc = if (path.startsWith("/rest/v1/rpc/")) path.removePrefix("/rest/v1/rpc/") else null
    val handleWrite = (body as? JsonObject)?.keys?.any { it.startsWith("pay_") } == true
    if (hasBalances != true) {
        if (path == "/rest/v1/bill_recurrences") return send(404, obj("code" to "PGRST205", "message" to "Could not find the table"))
        if (rpc != null && rpc in BALANCES_RPCS) return send(404, obj("code" to "PGRST202", "message" to "Could not find the function"))
        if (path == "/rest/v1/clearlist_profiles" && (query.contains("pay_") || handleWrite)) {
            return send(400, obj("code" to "42703", "message" to "column clearlist_profiles.pay_monzo does not exist"))
        }
        if (path == "/functions/v1/fx") return send(404, obj("error" to "Not found"))
        return null
    }
    if (rpc != null && rpc in missingRPCs) return send(404, obj("code" to "PGRST202", "message" to "Could not find the function"))
    if (method != "GET" &&
        failsWrites &&
        (path.startsWith("/rest/v1/bill") || rpc != null)
    ) {
        return send(503, obj("message" to "unavailable"))
    }
    val fields = body as? JsonObject ?: JsonObject(emptyMap())
    return when {
        method == "GET" && path == "/rest/v1/bill_settlements" -> getSettlements(params)
        method == "POST" && path == "/rest/v1/bill_settlements" -> postSettlements(body, representation)
        method == "PATCH" && path == "/rest/v1/bill_settlements" -> patchSettlements(params, fields, representation)
        method == "GET" && path == "/rest/v1/bill_recurrences" -> getRecurrences(params)
        method == "POST" && path == "/rest/v1/bill_recurrences" -> postRecurrence(fields, representation)
        method == "PATCH" && path == "/rest/v1/bill_recurrences" -> patchRecurrence(params, fields, representation)
        method == "POST" && path == "/rest/v1/rpc/clearlist_confirm_settlement" -> answer(fields, confirm = true)
        method == "POST" && path == "/rest/v1/rpc/clearlist_decline_settlement" -> answer(fields, confirm = false)
        method == "POST" && path == "/rest/v1/rpc/clearlist_add_recurring_bill" -> addRecurringBill(fields)
        method == "POST" && path == "/rest/v1/rpc/clearlist_payment_links" ->
            if (role ==
                "revoked"
            ) {
                send(403, obj("code" to "42501", "message" to "Not a member of this list"))
            } else {
                send(200, JsonArray(paymentLinkRows))
            }
        method == "GET" && path == "/rest/v1/clearlist_profiles" && query.contains("pay_") ->
            send(200, JsonArray(if (params["id"] == "eq.$userId") listOf(JsonObject(profile)) else emptyList()))
        method == "PATCH" && path == "/rest/v1/clearlist_profiles" && handleWrite -> patchProfile(params, fields)
        method == "POST" && path == "/functions/v1/fx" -> send(500, obj("error" to "Not scripted"))
        else -> null
    }
}

// Settlements (bill_settlements_guard, the update policy, bill_settlements_group_whole)

private fun BillServer.getSettlements(params: Map<String, String>): HttpResponse {
    val lists = lists(params["list_id"].orEmpty())
    val since =
        params["or"]?.let { or ->
            val at = or.indexOf("declined_at.gte.")
            if (at < 0) null else SupabaseTimestamp.parse(or.substring(at + "declined_at.gte.".length).dropLast(1))
        }
    val matching =
        rows("bill_settlements").filter { row ->
            val list = row.str("list_id")
            if (list == null || list !in lists) return@filter false
            val live = row.str("deleted_at") == null
            when {
                params["deleted_at"] == "is.null" -> live
                since != null -> live || (SupabaseTimestamp.parse(row.str("declined_at"))?.let { it >= since } ?: false)
                else -> true
            }
        }
    return send(200, JsonArray(matching))
}

/**
 * At insert: the caller stamped; both people, different; the status; a group whole in this request, by one of its two people when
 * converted, at most 20 rows; the same payment while one waits, or recorded or confirmed in the last 5 minutes. All of the request
 * or none of it.
 */
private fun BillServer.postSettlements(
    body: JsonElement?,
    representation: Boolean,
): HttpResponse {
    if (role == "revoked") return send(403, obj("code" to "42501", "message" to "Not a member of this list"))
    val incoming = (body as? JsonArray)?.map { it as JsonObject } ?: listOf(body as? JsonObject ?: JsonObject(emptyMap()))
    val before = HashMap(tables["bill_settlements"].orEmpty())
    val staged = LinkedHashMap(before)
    val inserted = mutableListOf<JsonObject>()
    for (sent in incoming) {
        val id = sent.str("id") ?: continue
        if (before[id] != null) continue // ignore-duplicates: a retry
        val row = sent.toMutableMap()
        for (column in listOf(
            "from_user_id",
            "from_guest",
            "to_user_id",
            "to_guest",
            "group_id",
            "paid_minor",
            "paid_currency",
            "fx_date",
            "bill_id",
            "deleted_at",
        )) {
            if (row[column] == null) row[column] = JsonNull
        }
        row["created_by"] = JsonPrimitive(userId)
        row["created_at"] = JsonPrimitive(clockText())
        row["updated_at"] = JsonPrimitive(stamp())
        row["last_modified_by"] = JsonPrimitive(userId)
        if (row.str("settled_at") == null) row["settled_at"] = JsonPrimitive(clockText())
        val from = party(row, "from")
        val to = party(row, "to")
        if (from == null || to == null || from == to) {
            return send(400, obj("code" to "23514", "message" to "A settlement is between two people on the list"))
        }
        val confirmer = authority(row)
        if (confirmer != null && confirmer != userId && confirmer !in inactiveUsers) {
            row["status"] = JsonPrimitive("pending")
            row["confirmed_at"] = JsonNull
            row["confirmed_by"] = JsonNull
        } else {
            row["status"] = JsonPrimitive("confirmed")
            row["confirmed_at"] = JsonPrimitive(clockText())
            row["confirmed_by"] = JsonPrimitive(userId)
        }
        row["declined_at"] = JsonNull
        row["notified_at"] = JsonNull
        row["answer_notified_at"] = JsonNull
        val group = row.str("group_id")
        if (group != null) {
            val earlier = before.values.any { it.str("group_id") == group }
            val byAParty = number(row["paid_minor"]) == null || row.str("from_user_id") == userId || row.str("to_user_id") == userId
            val count = staged.values.count { it.str("group_id") == group }
            if (earlier || !byAParty || count >= 20) return send(400, obj("code" to "23514", "message" to GROUP_MESSAGE))
        }
        val same =
            before.values.filter { other ->
                other.str("deleted_at") == null &&
                    party(other, "from") == from &&
                    party(other, "to") == to &&
                    other.str("currency") == row.str("currency") &&
                    number(other["amount_minor"]) == number(row["amount_minor"]) &&
                    (group == null || other.str("group_id") != group)
            }
        val waiting = same.filter { it.str("status") == "pending" }
        waiting.firstOrNull { authority(it) == userId }?.let { mine ->
            return send(
                409,
                obj("code" to "23505", "message" to "This payment is waiting for you to confirm it", "hint" to (mine.str("id") ?: "")),
            )
        }
        if (waiting.isNotEmpty()) return send(409, obj("code" to "23505", "message" to "This payment is waiting to be confirmed"))
        val recent =
            same.any { other ->
                if (other.str("status") != "confirmed") return@any false
                val at = SupabaseTimestamp.parse(other.str("confirmed_at") ?: other.str("created_at")) ?: return@any false
                java.time.Duration
                    .between(at, clock)
                    .seconds < 300
            }
        if (recent) return send(409, obj("code" to "23505", "message" to "This payment was already recorded"))
        val stored = JsonObject(row)
        staged[id] = stored
        inserted += stored
    }
    groupBroken(staged, inserted)?.let { return it }
    tables["bill_settlements"] = LinkedHashMap(staged)
    return send(201, JsonArray(if (representation) inserted else emptyList()))
}

/**
 * "cancel, undo or restore": only `deleted_at` changes; a pending one by its recorder, a confirmed one by its recipient, its
 * confirmer, or the owner while live; a declined one by nobody. A restore of a group with a declined row, or a write that leaves a
 * group part deleted, is refused whole.
 */
private fun BillServer.patchSettlements(
    params: Map<String, String>,
    fields: JsonObject,
    representation: Boolean,
): HttpResponse {
    val none = send(200, JsonArray(emptyList()))
    if (role == "revoked") return none
    val column: String
    val value: String
    when {
        params["id"] != null -> {
            column = "id"
            value = params.getValue("id").drop(3)
        }
        params["group_id"] != null -> {
            column = "group_id"
            value = params.getValue("group_id").drop(3)
        }
        else -> return none
    }
    val staged = LinkedHashMap(tables["bill_settlements"].orEmpty())
    val changed = mutableListOf<JsonObject>()
    for ((key, row) in staged.entries.toList()) {
        if (row.str(column) != value) continue
        val live = row.str("deleted_at") == null
        val status = row.str("status")
        val allowed =
            row.str("declined_at") == null &&
                (
                    (status == "pending" && row.str("created_by") == userId) ||
                        (
                            status == "confirmed" &&
                                (row.str("to_user_id") == userId || row.str("confirmed_by") == userId || (live && role == "owner"))
                        )
                )
        if (!allowed) continue
        val new = row.toMutableMap()
        if ("deleted_at" in fields) new["deleted_at"] = fields.getValue("deleted_at")
        val group = row.str("group_id")
        if (!live &&
            isNull(new["deleted_at"]) &&
            group != null &&
            staged.values.any { it.str("group_id") == group && it.str("declined_at") != null }
        ) {
            return send(400, obj("code" to "23514", "message" to GROUP_MESSAGE))
        }
        new["updated_at"] = JsonPrimitive(stamp())
        new["last_modified_by"] = JsonPrimitive(userId)
        val stored = JsonObject(new)
        staged[key] = stored
        changed += stored
    }
    groupBroken(staged, changed)?.let { return it }
    tables["bill_settlements"] = LinkedHashMap(staged)
    return send(200, JsonArray(if (representation) changed else emptyList()))
}

private fun BillServer.groupBroken(
    rows: Map<String, JsonObject>,
    touched: List<JsonObject>,
): HttpResponse? {
    for (group in touched.mapNotNull { it.str("group_id") }.toSet()) {
        val states =
            rows.values
                .filter { it.str("group_id") == group }
                .map { it.str("deleted_at") != null }
                .toSet()
        if (states.size > 1) return send(400, obj("code" to "23514", "message" to GROUP_MESSAGE))
    }
    return null
}

/** `clearlist_answer_settlement`: the whole payment, only while every row is live and pending. */
private fun BillServer.answer(
    fields: JsonObject,
    confirm: Boolean,
): HttpResponse {
    val id = fields.str("p_settlement") ?: return send(403, obj("code" to "42501", "message" to "Not allowed"))
    val row = row("bill_settlements", id)
    if (role == "revoked" || row == null || authority(row) != userId) return send(200, obj("status" to "forbidden"))
    val group = row.str("group_id")
    var payment = if (group != null) rows("bill_settlements").filter { it.str("group_id") == group } else listOf(row)
    val live = payment.filter { it.str("deleted_at") == null }
    val pending = live.count { it.str("status") == "pending" }
    val confirmed = live.count { it.str("status") == "confirmed" }
    val declined = payment.count { it.str("declined_at") != null }
    val status =
        when {
            pending == payment.size -> if (confirm) "confirmed" else "declined"
            confirmed == payment.size -> if (confirm) "already" else "confirmed"
            declined == payment.size && !confirm -> "already"
            else -> "gone"
        }
    if (pending == payment.size) {
        payment =
            payment.map { each ->
                val updated = each.toMutableMap()
                if (confirm) {
                    updated["status"] = JsonPrimitive("confirmed")
                    updated["confirmed_at"] = JsonPrimitive(clockText())
                    updated["confirmed_by"] = JsonPrimitive(userId)
                } else {
                    updated["deleted_at"] = JsonPrimitive(clockText())
                    updated["declined_at"] = JsonPrimitive(clockText())
                }
                updated["updated_at"] = JsonPrimitive(stamp())
                updated["last_modified_by"] = JsonPrimitive(userId)
                JsonObject(updated).also { tables["bill_settlements"]?.set(each.str("id").orEmpty(), it) }
            }
    }
    return send(200, obj("status" to status, "rows" to JsonArray(payment.sortedBy { it.str("id").orEmpty() })))
}

// Templates (bill_recurrences_guard, its policies, clearlist_add_recurring_bill)

private fun BillServer.getRecurrences(params: Map<String, String>): HttpResponse {
    val lists = lists(params["list_id"].orEmpty())
    return send(
        200,
        JsonArray(
            rows("bill_recurrences").filter { row ->
                row.str("list_id") in lists && !(params["deleted_at"] == "is.null" && row.str("deleted_at") != null)
            },
        ),
    )
}

private fun BillServer.postRecurrence(
    body: JsonObject,
    representation: Boolean,
): HttpResponse {
    if (role != "owner" && role != "editor") {
        return send(403, obj("code" to "42501", "message" to "new row violates row-level security policy for table \"bill_recurrences\""))
    }
    val id = body.str("id")
    val list = body.str("list_id")
    if (id == null || list == null) return send(400, obj("code" to "23502"))
    if (row("bill_recurrences", id) != null) return send(201, JsonArray(emptyList()))
    val live = rows("bill_recurrences").count { it.str("list_id") == list && it.str("deleted_at") == null }
    if (live >= 20) return send(400, obj("code" to "23514", "message" to "A list can have at most 20 recurring bills"))
    val row = body.toMutableMap()
    for (key in RECURRENCE_SERVER_OWNED) if (key != "id" && key != "list_id") row.remove(key)
    row["created_by"] = JsonPrimitive(userId)
    row["created_at"] = JsonPrimitive(stamp())
    row["updated_at"] = JsonPrimitive(stamp())
    row["last_modified_by"] = JsonPrimitive(userId)
    row["deleted_at"] = JsonNull
    row["next_index"] = JsonPrimitive(0)
    row["last_bill_id"] = JsonNull
    if (row["paused"] == null) row["paused"] = JsonPrimitive(false)
    for (column in listOf("payer_user_id", "payer_guest")) if (row[column] == null) row[column] = JsonNull
    val due = RecurrenceDates.date(row.str("anchor_date").orEmpty(), row.str("repeats").orEmpty(), 0)
    row["next_due"] = due?.let(::JsonPrimitive) ?: JsonNull
    val stored = JsonObject(row)
    store("bill_recurrences", id, stored)
    return send(201, JsonArray(if (representation) listOf(stored) else emptyList()))
}

private fun BillServer.patchRecurrence(
    params: Map<String, String>,
    fields: JsonObject,
    representation: Boolean,
): HttpResponse {
    val none = send(200, JsonArray(emptyList()))
    val id = params["id"]?.drop(3) ?: return none
    val current = row("bill_recurrences", id) ?: return none
    if (current.str("deleted_at") != null || role == "revoked") return none
    if (!(current.str("created_by") == userId || current.str("payer_user_id") == userId || role == "owner")) return none
    val row = current.toMutableMap()
    for ((key, value) in fields) if (key !in RECURRENCE_SERVER_OWNED) row[key] = value
    val due =
        RecurrenceDates.date(row.str("anchor_date").orEmpty(), row.str("repeats").orEmpty(), (number(row["next_index"]) ?: 0).toInt())
    row["next_due"] = due?.let(::JsonPrimitive) ?: JsonNull
    row["updated_at"] = JsonPrimitive(stamp())
    row["last_modified_by"] = JsonPrimitive(userId)
    val stored = JsonObject(row)
    store("bill_recurrences", id, stored)
    return send(200, JsonArray(if (representation) listOf(stored) else emptyList()))
}

/** Makes the template's `p_index`-th bill when it's due and next (closed, source `recurring`, one line, a place and claim per share, the payer), or says why not. */
private fun BillServer.addRecurringBill(fields: JsonObject): HttpResponse {
    val id = fields.str("p_recurrence")
    val index = number(fields["p_index"])
    if (id == null || index == null) return send(403, obj("code" to "42501", "message" to "Not allowed"))
    val template = row("bill_recurrences", id)
    if ((role != "owner" && role != "editor") || template == null) return send(200, obj("status" to "forbidden"))
    if (template.str("deleted_at") != null) return send(200, obj("status" to "gone"))
    val next = number(template["next_index"]) ?: 0
    val due = template.str("next_due").orEmpty()
    if (index < next) return send(200, obj("status" to "exists", "bill_id" to null, "next_index" to next, "next_due" to due))
    if (index > next) return send(200, obj("status" to "stale", "next_index" to next, "next_due" to due))
    if ((template["paused"] as? JsonPrimitive)?.booleanOrNull == true) {
        return send(200, obj("status" to "paused", "next_index" to next, "next_due" to due))
    }
    val tomorrow = RecurrenceDates.today(clock.plusSeconds(86_400), ZoneOffset.UTC)
    if (due > tomorrow) return send(200, obj("status" to "not_due", "next_index" to next, "next_due" to due))
    val list = template.str("list_id").orEmpty()
    val bill = UUID.randomUUID().toString()
    val line = UUID.randomUUID().toString()

    fun put(
        table: String,
        row: Map<String, JsonElement>,
    ) {
        val stored = row.toMutableMap()
        stored["list_id"] = JsonPrimitive(list)
        stored["created_at"] = JsonPrimitive(stamp())
        stored["updated_at"] = JsonPrimitive(stamp())
        stored["last_modified_by"] = JsonPrimitive(userId)
        if (table != "bill_claims") stored["deleted_at"] = JsonNull
        val key =
            com.mwbm.clearlist.core.data.BillTables
                .key(table, JsonObject(stored)) ?: return
        store(table, key, stored)
    }
    var payer: String? = null
    val places = HashMap<String, String>() // a share's user id or name -> its place
    for ((position, share) in (template["shares"] as? JsonArray).orEmpty().withIndex()) {
        val each = share as? JsonObject ?: continue
        val place = UUID.randomUUID().toString()
        val user = each.str("user_id")
        val name = each.str("name")
        if (user != null) {
            put(
                "bill_participants",
                mapOf(
                    "id" to JsonPrimitive(place),
                    "bill_id" to JsonPrimitive(bill),
                    "user_id" to JsonPrimitive(user),
                    "kind" to JsonPrimitive("member"),
                    "name" to JsonPrimitive(user.replaceFirstChar { it.uppercase() }),
                    "position" to JsonPrimitive(position),
                ),
            )
            places["m:$user"] = place
        } else if (name != null) {
            put(
                "bill_participants",
                mapOf(
                    "id" to JsonPrimitive(place),
                    "bill_id" to JsonPrimitive(bill),
                    "name" to JsonPrimitive(name),
                    "kind" to JsonPrimitive("guest"),
                    "position" to JsonPrimitive(position),
                ),
            )
            places["g:$name"] = place
        }
        val parts = number(each["parts"])
        if (parts != null && parts > 0) {
            put(
                "bill_claims",
                mapOf(
                    "line_id" to JsonPrimitive(line),
                    "participant_id" to JsonPrimitive(place),
                    "bill_id" to JsonPrimitive(bill),
                    "parts" to JsonPrimitive(parts),
                ),
            )
        }
    }
    template.str("payer_user_id")?.let { user ->
        payer =
            places["m:$user"] ?: UUID.randomUUID().toString().also { place ->
                put(
                    "bill_participants",
                    mapOf(
                        "id" to JsonPrimitive(place),
                        "bill_id" to JsonPrimitive(bill),
                        "user_id" to JsonPrimitive(user),
                        "kind" to JsonPrimitive("member"),
                        "position" to JsonPrimitive(places.size),
                    ),
                )
            }
    }
    template.str("payer_guest")?.let { payer = places["g:$it"] }
    put(
        "bills",
        mapOf(
            "id" to JsonPrimitive(bill),
            "created_by" to JsonPrimitive(userId),
            "source" to JsonPrimitive("recurring"),
            "mode" to JsonPrimitive("one_paid"),
            "currency" to (template["currency"] ?: JsonPrimitive("GBP")),
            "merchant" to (template["name"] ?: JsonPrimitive("")),
            "bill_date" to JsonPrimitive(due),
            "status" to JsonPrimitive("closed"),
            "closed_at" to JsonPrimitive(clockText()),
            "closed_by" to JsonPrimitive(userId),
            "notified_at" to JsonNull,
            "payer_participant_id" to (payer?.let(::JsonPrimitive) ?: JsonNull),
            "recurrence_id" to JsonPrimitive(id),
            "recurrence_index" to JsonPrimitive(index),
            "service_minor" to JsonPrimitive(0),
            "tip_minor" to JsonPrimitive(0),
            "tax_minor" to JsonPrimitive(0),
            "discount_minor" to JsonPrimitive(0),
        ),
    )
    put(
        "bill_lines",
        mapOf(
            "id" to JsonPrimitive(line),
            "bill_id" to JsonPrimitive(bill),
            "name" to (template["name"] ?: JsonPrimitive("")),
            "quantity" to JsonPrimitive(1),
            "total_minor" to (template["amount_minor"] ?: JsonPrimitive(0)),
            "position" to JsonPrimitive(0),
        ),
    )
    val after = next + 1
    val nextDue =
        RecurrenceDates.date(template.str("anchor_date").orEmpty(), template.str("repeats").orEmpty(), after.toInt()) ?: due
    val updated = template.toMutableMap()
    updated["next_index"] = JsonPrimitive(after)
    updated["next_due"] = JsonPrimitive(nextDue)
    updated["last_bill_id"] = JsonPrimitive(bill)
    updated["updated_at"] = JsonPrimitive(stamp())
    store("bill_recurrences", id, updated)
    return send(200, obj("status" to "created", "bill_id" to bill, "next_index" to after, "next_due" to nextDue))
}

// Payment handles (the own-row policy and the format CHECKs)

private fun BillServer.patchProfile(
    params: Map<String, String>,
    fields: JsonObject,
): HttpResponse {
    if (params["id"] != "eq.$userId") return send(200, JsonArray(emptyList())) // another's row: nothing matches
    val updated = profile.toMutableMap()
    for ((key, value) in fields) {
        val provider = PaymentProvider.fromRaw(key.drop(4)) ?: continue
        val handle = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (handle != null && !provider.isValid(handle)) {
            return send(
                400,
                obj(
                    "code" to "23514",
                    "message" to
                        "new row for relation \"clearlist_profiles\" violates check constraint \"clearlist_profiles_pay_${provider.raw}_format\"",
                ),
            )
        }
        updated[key] = value
    }
    profile = updated
    return send(200, JsonArray(listOf(JsonObject(profile))))
}

// Test helpers

/** A settlement as another phone's write left it (stamped now on the server's clock unless [at] is given). */
internal fun BillServer.putSettlement(
    list: UUID,
    id: UUID = UUID.randomUUID(),
    from: String? = null,
    fromGuest: String? = null,
    to: String? = null,
    toGuest: String? = null,
    amount: Long,
    currency: String = "GBP",
    status: String?,
    createdBy: String,
    group: UUID? = null,
    paid: Triple<Long, String, String>? = null,
    confirmedBy: String? = null,
    at: Instant? = null,
    deleted: Instant? = null,
    declined: Instant? = null,
): UUID {
    val time = SupabaseTimestamp.format(at ?: clock)
    val row =
        mutableMapOf<String, Any?>(
            "id" to id.toString(),
            "list_id" to list.toString(),
            "amount_minor" to amount,
            "currency" to currency,
            "from_user_id" to from,
            "from_guest" to fromGuest,
            "to_user_id" to to,
            "to_guest" to toGuest,
            "created_by" to createdBy,
            "created_at" to time,
            "settled_at" to time,
            "group_id" to group?.toString(),
            "paid_minor" to paid?.first,
            "paid_currency" to paid?.second,
            "fx_date" to paid?.third,
            "bill_id" to null,
        )
    if (status != null) {
        row["status"] = status
        row["confirmed_by"] = if (status == "confirmed") confirmedBy ?: createdBy else null
        row["confirmed_at"] = if (status == "confirmed") time else null
        row["declined_at"] = declined?.let(SupabaseTimestamp::format)
        row["notified_at"] = null
        row["answer_notified_at"] = null
    }
    (deleted ?: declined)?.let { row["deleted_at"] = SupabaseTimestamp.format(it) }
    put("bill_settlements", obj(*row.map { it.key to it.value }.toTypedArray()), createdBy)
    return id
}

/** Changes a stored settlement as another phone would (a new stamp, no realtime). */
internal fun BillServer.changeSettlement(
    id: UUID,
    change: (MutableMap<String, JsonElement>) -> Unit,
) {
    val row = row("bill_settlements", id.toString())?.toMutableMap() ?: return
    change(row)
    put("bill_settlements", JsonObject(row))
}

/** A template on the server as another member's write left it: You and Sam share it equally, Sam pays. */
internal fun BillServer.putTemplate(
    list: UUID,
    name: String = "Rent",
    repeats: String = "monthly",
    anchor: String,
    nextIndex: Int = 0,
    paused: Boolean = false,
    deleted: Boolean = false,
): UUID {
    val id = UUID.randomUUID()
    val sam = SharedBillsTest.SAM
    put(
        "bill_recurrences",
        obj(
            "id" to id.toString(),
            "list_id" to list.toString(),
            "created_by" to sam,
            "name" to name,
            "currency" to "GBP",
            "amount_minor" to 120_000,
            "repeats" to repeats,
            "anchor_date" to anchor,
            "shares" to
                JsonArray(
                    listOf(
                        obj("user_id" to userId, "weight" to 1, "parts" to 360_360),
                        obj("user_id" to sam, "weight" to 1, "parts" to 360_360),
                    ),
                ),
            "paused" to paused,
            "next_index" to nextIndex,
            "next_due" to (RecurrenceDates.date(anchor, repeats, nextIndex) ?: anchor),
            "payer_user_id" to sam,
            "payer_guest" to null,
            "last_bill_id" to null,
            "deleted_at" to if (deleted) "2026-11-01T00:00:00Z" else null,
        ),
    )
    return id
}

/** The template's payer, changed on the server. */
internal fun BillServer.changePayer(
    id: UUID,
    to: String,
) {
    val row = row("bill_recurrences", id.toString())?.toMutableMap() ?: return
    row["payer_user_id"] = JsonPrimitive(to)
    put("bill_recurrences", JsonObject(row))
}
