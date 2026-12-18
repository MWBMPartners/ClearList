package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.data.inbox.InboxReconcileReport
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToLong

/*
 * What the Smart Inbox sheet says about the reconciling actions (iOS UtilitiesInboxReconcileText.swift, S2-04; A-05): "Updated",
 * "Cancelled" and "Refund" rows with a short before and after, the question a cancellation or a refund always asks, and the notes
 * about what was kept. No views here, so it can be tested. InboxSourcesTest pins every word to the iOS file.
 */
internal object InboxReconcileText {
    fun fieldLabel(field: String): String =
        when (field) {
            "title" -> "Title"
            "starts_at" -> "Starts"
            "ends_at" -> "Ends"
            "start_date" -> "Start Day"
            "end_date" -> "End Day"
            "place" -> "Place"
            "total_minor" -> "Total"
            else -> "Detail"
        }

    /** The same in the middle of a sentence. */
    private fun fieldPhrase(field: String): String =
        when (field) {
            "title" -> "title"
            "starts_at" -> "start time"
            "ends_at" -> "end time"
            "start_date" -> "start day"
            "end_date" -> "end day"
            "place" -> "place"
            else -> "details"
        }

    private fun shown(
        field: String,
        value: String?,
    ): String {
        if (value == null) return "None"
        if (field == "starts_at" || field == "ends_at") return value.take(16).replace("T", " ")
        return value
    }

    private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement?.int(): Long? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        val value = primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return value.takeIf { it == floor(it) }?.roundToLong()
    }

    /** The question a proposed cancellation or refund asks: never filed on its own, so the person always answers it. */
    fun question(action: InboxActionRow): String? =
        when (action.kind) {
            "trip.cancel_plans" -> {
                val count = ((action.payload as? JsonObject)?.get("plans") as? JsonArray)?.size ?: 0
                if (count == 1) "Mark this plan as cancelled?" else "Mark these plans as cancelled?"
            }
            "receipt.refund" -> "Add this refund to your receipt?"
            else -> null
        }

    fun fields(
        action: InboxActionRow,
        names: Map<String, String>,
        locale: Locale,
    ): List<InboxField> {
        val payload = action.payload as? JsonObject ?: return emptyList()
        val out = ArrayList<InboxField>()

        fun add(
            id: String,
            label: String,
            value: String,
        ) {
            out += InboxField(id, label, value, false)
        }

        fun name(
            plan: JsonObject,
            fallback: String? = null,
        ): String = names[plan["id"].string()?.lowercase().orEmpty()] ?: fallback ?: "A plan"

        fun amount(
            minor: Long,
            currency: String,
        ) = InboxSheetModel.money(minor, currency, locale)
        when (action.kind) {
            "trip.update_plans" ->
                for ((index, element) in ((payload["plans"] as? JsonArray).orEmpty()).withIndex()) {
                    val plan = element as? JsonObject ?: continue
                    add("plans.$index", "Updated", name(plan))
                    for (change in (plan["changes"] as? JsonArray).orEmpty()) {
                        val row = change as? JsonObject ?: continue
                        val field = row["field"].string() ?: continue
                        add(
                            "plans.$index.$field",
                            fieldLabel(field),
                            "${shown(field, row["from"].string())} → ${shown(field, row["to"].string())}",
                        )
                    }
                }
            "trip.cancel_plans" -> {
                for ((index, element) in ((payload["plans"] as? JsonArray).orEmpty()).withIndex()) {
                    val plan = element as? JsonObject ?: continue
                    add("plans.$index", "Cancelled", name(plan, plan["title"].string()))
                }
                val refund = payload["refund"] as? JsonObject
                val minor = refund?.get("amount_minor").int()
                val currency = refund?.get("currency").string()
                if (minor != null && currency != null) add("refund", "Refund", amount(minor, currency))
            }
            "receipt.refund" -> {
                val minor = payload["amount_minor"].int()
                val currency = payload["currency"].string()
                if (minor != null && currency != null) {
                    add("refund", "Refund", amount(minor, currency))
                    payload["refunded_on"].string()?.let { add("refunded_on", "Date", it) }
                    val change = (payload["changes"] as? JsonArray)?.firstOrNull() as? JsonObject
                    val from = change?.get("from").int()
                    val to = change?.get("to").int()
                    if (from != null && to != null) add("total", "Total", "${amount(from, currency)} → ${amount(to, currency)}")
                }
            }
        }
        return out
    }

    /** Plain notes about what an apply left alone: "Kept your edit to the title of Hotel Avenida." */
    fun notes(
        report: InboxReconcileReport?,
        names: Map<String, String>,
    ): List<String> {
        if (report == null) return emptyList()
        val notes = ArrayList<String>()
        report.review?.let { notes += it }
        for ((plan, fields) in report.kept.toSortedMap()) {
            val label = names[plan] ?: "a plan"
            if (fields == listOf("cancelled")) {
                notes += "You've ticked $label as done, so it wasn't marked as cancelled."
            } else {
                notes += "Kept your edit to the ${fields.joinToString(" and ") { fieldPhrase(it) }} of $label."
            }
        }
        if (report.total == "kept") notes += "Kept your edit to the receipt total."
        if (report.missing.isNotEmpty() && report.review == null) {
            notes +=
                if (report.missing.size == 1) {
                    "1 item isn't on this device any more, so it was skipped."
                } else {
                    "${report.missing.size} items aren't on this device any more, so they were skipped."
                }
        }
        return notes
    }
}
