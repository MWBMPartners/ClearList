package com.mwbm.clearlist.feature.inbox

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.inbox.InboxActionKind
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReport
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.data.inbox.awaitsCalendar
import com.mwbm.clearlist.core.data.inbox.filedByItself
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.sync.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToLong

/*
 * What the Smart Inbox sheet says, with no views in it (iOS `InboxSheetModel`, UtilitiesInboxSheetModel.swift), so it can be
 * tested: whether the toolbar icon shows, its badge, how a row groups, how its status reads, the one-line notes for holds, the
 * destination and the fields of each proposed action, and how a person's edits become a corrected payload (CONTRACT section 8).
 *
 * - The badge is the unresolved count and nothing else; 0 shows no number.
 * - Statuses are honest: "Saved on Device" is not "Received" is not "Organised".
 * - An edit is checked the way the server checks a correction, so a refusal is rare and never a surprise.
 *
 * The words are copied from the iOS file and pinned to it by InboxSourcesTest. The reconciling kinds' words are InboxReconcileText.
 */

/** One line of a proposed action: a label, its value and (when the person can change it) the key an edit uses. */
public data class InboxField(
    val id: String,
    val label: String,
    val value: String,
    val isEditable: Boolean,
)

/** Why an edit can't be saved (iOS `InboxEditError`). Compared by value, so a test can expect one. */
public sealed class InboxEditError(
    /** A plain sentence, sentence case. */
    override val message: String,
) : Exception(message) {
    public data class Empty(
        val label: String,
    ) : InboxEditError("$label can't be empty.")

    public data class TooLong(
        val label: String,
    ) : InboxEditError("$label is too long.")

    public data object BadDate : InboxEditError("Use a date like 2026-12-17.")

    public data class BadNumber(
        val label: String,
    ) : InboxEditError("$label needs a whole number.")
}

/** How the sheet lays rows out. */
public enum class InboxRowGroup(
    public val title: String,
) {
    /** A question about where something goes, grouped so it doesn't interrupt. */
    QUESTIONS("Questions"),
    NEEDS_YOU("Needs You"),
    ON_ITS_WAY("On Its Way"),
    ORGANISED("Organised"),
}

public object InboxSheetModel {
    // MARK: Toolbar

    /**
     * The icon shows once smart filing is on, or once the inbox holds anything (a row that arrived on another device keeps it
     * reachable). Someone who never turned it on sees today's toolbar.
     */
    public fun showsToolbarButton(
        smartFilingEnabled: Boolean,
        rowCount: Int,
    ): Boolean = smartFilingEnabled || rowCount > 0

    /** The number on the icon: nothing at 0, "99+" past 99. */
    public fun badge(unresolved: Int): String? {
        if (unresolved <= 0) return null
        return if (unresolved > 99) "99+" else unresolved.toString()
    }

    public const val BUTTON_LABEL: String = "Inbox"

    /** What TalkBack reads after the icon's name ("3 need you"), null when nothing waits. */
    public fun buttonValue(unresolved: Int): String? {
        if (unresolved <= 0) return null
        return "$unresolved need${if (unresolved == 1) "s" else ""} you"
    }

    // MARK: Source

    public fun channelLabel(channel: String?): String =
        when (channel) {
            "ios_share" -> "Share Sheet"
            "ios_app" -> "ClearList"
            "ios_shortcut" -> "Shortcut"
            "ios_safari" -> "Safari"
            "android_share", "android_app" -> "Android"
            "email" -> "Email"
            "test_synthetic" -> "Test"
            else -> "ClearList"
        }

    public fun capturedDate(row: InboxRow): Instant? = row.capturedAt?.let(InboxPayloads::timestamp)

    /** "Safari · 5 minutes ago", else just the channel. [relative] words how long ago a time was (the system's relative-time text). */
    public fun sourceLine(
        row: InboxRow,
        relative: (Instant) -> String,
    ): String {
        val channel = channelLabel(row.channel)
        val date = capturedDate(row) ?: return channel
        return "$channel · ${relative(date)}"
    }

    /** The item's own name: a title, else the address, else a text preview, else what kind it is. */
    public fun title(row: InboxRow): String {
        for (candidate in listOf(row.title, row.url, row.textPreview)) {
            val text = candidate?.trim()
            if (!text.isNullOrEmpty()) return text.take(120)
        }
        return when (row.kind) {
            "file" -> "A document"
            "url" -> "A link"
            "text" -> "Some text"
            else -> "Something you sent"
        }
    }

    // MARK: Status

    /** The device and server statuses in one word each, never claiming more than is known. */
    public fun statusLabel(row: InboxRow): String {
        val status = row.status
        if (status != null && row.serverStatus == "ready") return "Organising"
        // Reading is stopped for everyone just now (the server's `ai_paused`): it is kept and read when reading starts
        // again, with nothing for the person to do. OWNER REVIEW. iOS: InboxSheetModel.statusLabel.
        if (status == InboxStatus.QUEUED && row.lastError == "ai_paused") return "Waiting: Reading Is Paused"
        if (status != null) return status.label
        return when (row.serverStatus) {
            "ready" -> "Organising"
            "duplicate" -> "Already Have It"
            "dismissed" -> "Dismissed"
            "undone" -> "Undone"
            else -> "Received"
        }
    }

    /** One plain line for a hold, or for a capture with nothing to decide, or null. Quota and consent say what to do about it. */
    public fun holdNote(row: InboxRow): String? =
        when (row.status) {
            InboxStatus.QUOTA_HELD -> "You've used this month's Smart Inbox reading. It'll carry on when your allowance renews."
            InboxStatus.CONSENT_HELD -> "ClearList needs your OK to read what you send. Turn it on in Settings under Smart Inbox."
            InboxStatus.FAILED ->
                if (row.isLocalOnly) "This didn't reach ClearList. It'll try again when you're online." else "ClearList couldn't read this."
            InboxStatus.LOCAL_PENDING -> "Saved on this device. It hasn't reached ClearList yet."
            // OWNER REVIEW: the words. Nothing was proposed, whatever the reason.
            InboxStatus.NEEDS_REVIEW -> if (row.canDismiss) "Nothing to add was found." else null
            else -> null
        }

    // MARK: Grouping

    /** Null hides the row: a dismissed, undone or duplicate import has nothing left to review, and a decided one goes a day later. */
    public fun group(
        row: InboxRow,
        now: Instant = Instant.now(),
    ): InboxRowGroup? {
        when (row.serverStatus) {
            "dismissed", "undone", "duplicate" -> return null
        }
        if (row.actions.any { it.state == "proposed" && (question(it) != null || InboxReconcileText.question(it) != null) }) {
            return InboxRowGroup.QUESTIONS
        }
        // A choice of the calendar alone that never reached it waits for the person too.
        val awaitsCalendar = row.actions.any { it.awaitsCalendar }
        if (row.hasProposal || row.isUnresolved || awaitsCalendar) return InboxRowGroup.NEEDS_YOU
        if (row.status == InboxStatus.FILED || row.actions.any { it.state == "applied" }) {
            return InboxRowGroup.ORGANISED.takeUnless { hasLeft(row, now) }
        }
        return InboxRowGroup.ON_ITS_WAY
    }

    public fun grouped(
        rows: List<InboxRow>,
        now: Instant = Instant.now(),
    ): List<Pair<InboxRowGroup, List<InboxRow>>> =
        InboxRowGroup.entries.mapNotNull { group ->
            val members = rows.filter { group(it, now) == group }
            if (members.isEmpty()) null else group to members
        }

    /** Rows with something filed without asking in the last seven days. */
    public fun filedByItself(
        rows: List<InboxRow>,
        now: Instant,
    ): List<InboxRow> =
        rows.filter { row ->
            row.actions.any { action ->
                action.filedByItself &&
                    (action.updatedAt ?: action.createdAt)
                        ?.let(InboxPayloads::timestamp)
                        ?.let { Duration.between(it, now) < Duration.ofDays(7) } == true
            }
        }

    /**
     * Decided more than 24 hours ago. What was filed by itself stays for its week, as "Filed by Itself This Week" says it
     * can be undone below. A row with no date stays.
     */
    private fun hasLeft(
        row: InboxRow,
        now: Instant,
    ): Boolean {
        if (filedByItself(listOf(row), now).isNotEmpty()) return false
        val decided =
            row.resolvedAt?.let(InboxPayloads::timestamp)
                ?: row.actions
                    .filter { it.state == "applied" }
                    .mapNotNull { it.updatedAt?.let(InboxPayloads::timestamp) }
                    .maxOrNull()
                ?: return false
        return Duration.between(decided, now) > Duration.ofHours(24)
    }

    // MARK: Actions

    /** What TalkBack reads for a whole capture's Dismiss, so two of them can be told apart. OWNER REVIEW: the words. */
    public fun dismissLabel(row: InboxRow): String = "Dismiss ${title(row)}"

    public fun canUndo(action: InboxActionRow): Boolean = action.state == "applied"

    /** "You've changed 2 things since; they were kept." */
    public fun keptNote(count: Int): String =
        if (count == 1) "You've changed this since, so it was kept." else "You've changed $count things since, so they were kept."

    /** A plain sentence for a decision that didn't finish; null when it did. */
    public fun message(outcome: InboxDecisionOutcome): String? =
        when (outcome) {
            is InboxDecisionOutcome.Done, InboxDecisionOutcome.Dismissed -> null
            InboxDecisionOutcome.Stale -> "This changed somewhere else. It's up to date now."
            InboxDecisionOutcome.Busy -> "Another device is adding this. Try again in a moment."
            is InboxDecisionOutcome.Failed ->
                when (val error = outcome.error) {
                    InboxApiError.Offline -> "You're offline. Try again when you're connected."
                    InboxApiError.Unauthorized -> "Sign in to ClearList to review this."
                    is InboxApiError.Refused ->
                        when (error.hint) {
                            // Only a whole capture's dismissal gets here: an action's `invalid_state` is Stale. OWNER REVIEW: the words.
                            InboxApiError.Hint.INVALID_STATE -> "ClearList can't dismiss this yet. Try again later."
                            InboxApiError.Hint.INVALID_PAYLOAD -> "That isn't something ClearList can add. Check the details."
                            else -> "ClearList couldn't do that. Try again."
                        }
                    else -> "ClearList couldn't do that. Try again."
                }
        }

    // MARK: Questions

    public data class Question(
        val prompt: String,
        val allowsNew: Boolean,
    )

    /** A `which_trip` question the server asked: its prompt, and whether a new trip is an answer. */
    public fun question(action: InboxActionRow): Question? {
        val question = action.question as? JsonObject ?: return null
        if (question.string("kind") != "which_trip") return null
        val prompt = question.string("prompt")?.trim()
        var allowsNew = true
        (question["allow_new"] as? JsonPrimitive)?.takeIf { !it.isString && it.content in setOf("true", "false") }?.let {
            allowsNew =
                it.content == "true"
        }
        return Question(prompt?.takeIf { it.isNotEmpty() } ?: "Which trip does this belong to?", allowsNew)
    }

    // MARK: Destination

    public fun kindLabel(kind: String): String =
        when (kind) {
            "trip.add_plans" -> "Trip"
            "receipt.create" -> "Receipt"
            "recipe.create" -> "Recipe"
            "list.add_link" -> "List"
            "trip.update_plans", "trip.cancel_plans" -> "Trip"
            "receipt.refund" -> "Receipt"
            "expense.create" -> "Expense"
            "bill.draft_split" -> "Bill"
            "list.add_items" -> "List"
            else -> "Other"
        }

    /** Where the action will put things, in one line. */
    public fun destination(action: InboxActionRow): String {
        val payload = action.payload as? JsonObject ?: JsonObject(emptyMap())
        return when (action.kind) {
            "trip.add_plans" -> {
                val count = (payload["plans"] as? JsonArray)?.size ?: 0
                val plans = if (count == 1) "1 plan" else "$count plans"
                val title = (payload["new_trip"] as? JsonObject)?.string("title")
                if (title != null) "New private trip “$title”, $plans" else "A trip you already have, $plans"
            }
            "receipt.create" -> "Receipts"
            "recipe.create" -> "Recipes"
            "list.add_link" -> {
                val hint = payload.string("list_hint")
                if (!hint.isNullOrEmpty()) "The list “$hint”" else "A list"
            }
            "trip.update_plans" -> {
                val count = (payload["plans"] as? JsonArray)?.size ?: 0
                if (count == 1) "Updates 1 plan on your trip" else "Updates $count plans on your trip"
            }
            "trip.cancel_plans" -> {
                val count = (payload["plans"] as? JsonArray)?.size ?: 0
                if (count == 1) "Marks 1 plan on your trip as cancelled" else "Marks $count plans on your trip as cancelled"
            }
            "receipt.refund" -> "Adds a refund to a receipt"
            "expense.create" -> "An expense just for you, in Bills"
            "bill.draft_split" -> "A draft split in Bills, private until you share it"
            "list.add_items" -> {
                val count = (payload["items"] as? JsonArray)?.size ?: 0
                val items = if (count == 1) "1 item" else "$count items"
                val hint = payload.string("list_hint")
                if (!hint.isNullOrEmpty()) "$items for the list “$hint”" else "$items for a list you pick"
            }
            else -> "Held for review"
        }
    }

    // MARK: Fields

    private fun planKindLabel(kind: String?): String =
        when (kind) {
            "flight" -> "Flight"
            "hotel" -> "Stay"
            "train" -> "Train"
            "event" -> "Event"
            else -> "Plan"
        }

    internal fun money(
        minor: Long,
        currency: String,
        locale: Locale,
    ): String {
        var scale = 1.0
        repeat(maxOf(0, CurrencyFormat.fractionDigits(currency))) { scale *= 10.0 }
        return CurrencyFormat.asCurrency(minor / scale, currency, locale)
    }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject

    private fun JsonElement?.double(): Double? {
        val primitive = this as? JsonPrimitive ?: return null
        if (primitive.isString || primitive is JsonNull) return null
        return primitive.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun JsonElement?.int(): Long? = double()?.takeIf { it == floor(it) && Math.abs(it) <= 9_007_199_254_740_991.0 }?.roundToLong()

    private fun whole(value: Double): String =
        if (value == floor(value) &&
            Math.abs(value) < 1e15
        ) {
            value.toLong().toString()
        } else {
            value.toString()
        }

    /**
     * The lines to show, in order. Those with `isEditable` can be changed; the rest are for reading. [names] maps a plan's id (lower
     * case) to the name it has on this device, for the reconciling kinds.
     */
    public fun fields(
        action: InboxActionRow,
        locale: Locale = Locale.getDefault(),
        names: Map<String, String> = emptyMap(),
        /** How a plan's date and time read; null shows V1's text. */
        readable: ((String) -> String)? = null,
    ): List<InboxField> {
        val payload = action.payload as? JsonObject ?: return emptyList()
        val out = ArrayList<InboxField>()

        fun add(
            id: String,
            label: String,
            value: String?,
            editable: Boolean = false,
        ) {
            if (value.isNullOrEmpty()) return
            out += InboxField(id, label, value, editable)
        }

        fun stamp(value: String?): String? = value?.let { readable?.invoke(it) ?: it.take(16).replace("T", " ") }
        when (action.kind) {
            "trip.add_plans" -> {
                val newTrip = payload["new_trip"].obj()
                add("new_trip.title", "Trip", newTrip?.string("title"), editable = true)
                add("new_trip.destination", "Destination", newTrip?.string("destination"))
                val tripDays = listOfNotNull(newTrip?.string("start_date"), newTrip?.string("end_date"))
                add("new_trip.dates", "Trip dates", if (tripDays.isEmpty()) null else tripDays.joinToString(" to "))
                for ((index, element) in ((payload["plans"] as? JsonArray).orEmpty()).withIndex()) {
                    val plan = element.obj() ?: continue
                    val label = planKindLabel(plan.string("kind"))
                    add("plans.$index.title", label, plan.string("title"), editable = true)
                    val whenText = plan.string("starts_at") ?: plan.string("start_date")
                    add("plans.$index.when", "When", stamp(whenText))
                    if (plan["place"] != null || action.state == "proposed") {
                        add("plans.$index.place", "Place", plan.string("place"), editable = plan["place"] != null)
                    }
                    val until = plan.string("ends_at") ?: plan.string("end_date")
                    add("plans.$index.until", "Until", stamp(until))
                    add("plans.$index.reference", "Reference", plan.string("reference"))
                }
            }
            "receipt.create" -> {
                add("merchant", "Shop", payload.string("merchant"), editable = true)
                add("purchased_on", "Date", payload.string("purchased_on"), editable = true)
                val total = payload["total_minor"].int()
                val currency = payload.string("currency")
                if (total != null && currency != null && currency.length == 3) add("total", "Total", money(total, currency, locale))
                val rows = (payload["items"] as? JsonArray).orEmpty()
                if (rows.isNotEmpty()) add("lines", "Items", rows.size.toString())
                for ((index, line) in rows.withIndex()) {
                    val row = line.obj() ?: continue
                    val name = row.string("name") ?: continue
                    var text = name
                    row["quantity"].double()?.let { text += " × ${whole(it)}" }
                    val minor = row["total_minor"].int()
                    if (minor != null && currency != null && currency.length == 3) text += ", " + money(minor, currency, locale)
                    add("lines.$index", "Item ${index + 1}", text)
                }
            }
            "recipe.create" -> {
                add("title", "Recipe", payload.string("title"), editable = true)
                payload["servings"].int()?.let { add("servings", "Servings", it.toString(), editable = true) }
                val ingredients = (payload["ingredients"] as? JsonArray).orEmpty()
                if (ingredients.isNotEmpty()) add("ingredients", "Ingredients", ingredients.size.toString())
                add("source_url", "Source", payload.string("source_url"))
                for ((index, text) in ingredients.withIndex()) add("ingredients.$index", "Ingredient", text.string())
                for ((index, text) in ((payload["steps"] as? JsonArray).orEmpty()).withIndex()) {
                    add(
                        "steps.$index",
                        "Step ${index + 1}",
                        text.string(),
                    )
                }
                for ((index, row) in ((payload["suggested_items"] as? JsonArray).orEmpty()).withIndex()) {
                    add("suggested.$index", "Suggested", row.obj()?.string("name"))
                }
            }
            "list.add_link" -> {
                add("title", "Title", payload.string("title"), editable = true)
                add("url", "Link", payload.string("url"))
                add("list_hint", "List", payload.string("list_hint"))
            }
            "trip.update_plans", "trip.cancel_plans", "receipt.refund" -> return InboxReconcileText.fields(action, names, locale)
            "expense.create" -> {
                add("title", "Expense", payload.string("title"), editable = true)
                add("spent_on", "Date", payload.string("spent_on"), editable = true)
                val minor = payload["amount_minor"].int()
                val currency = payload.string("currency")
                if (minor != null && currency != null && currency.length == 3) add("amount", "Amount", money(minor, currency, locale))
            }
            "bill.draft_split" -> {
                add("merchant", "Restaurant", payload.string("merchant"), editable = true)
                add("billed_on", "Date", payload.string("billed_on"), editable = true)
                val currency = payload.string("currency").orEmpty()

                fun amount(
                    id: String,
                    label: String,
                    key: String,
                ) {
                    val minor = payload[key].int()
                    if (minor != null && minor > 0 && currency.length == 3) add(id, label, money(minor, currency, locale))
                }
                for ((index, line) in ((payload["lines"] as? JsonArray).orEmpty()).withIndex()) {
                    val row = line.obj() ?: continue
                    val name = row.string("name") ?: continue
                    var text = name
                    row["quantity"].int()?.let { if (it > 1) text += " × $it" }
                    val minor = row["total_minor"].int()
                    if (minor != null && currency.length == 3) text += ", " + money(minor, currency, locale)
                    add("lines.$index", "Item ${index + 1}", text)
                }
                amount("service", "Service", "service_minor")
                amount("tip", "Tip", "tip_minor")
                amount("tax", "Tax", "tax_minor")
                amount("discount", "Discount", "discount_minor")
                val total = payload["total_minor"].int()
                if (total != null && currency.length == 3) add("total", "Printed total", money(total, currency, locale))
            }
            "list.add_items" -> {
                for ((index, element) in ((payload["items"] as? JsonArray).orEmpty()).withIndex()) {
                    val item = element.obj() ?: continue
                    val name = item.string("name") ?: continue
                    var detail = ""
                    item["quantity"].double()?.let { detail += whole(it) }
                    item.string("unit")?.let { detail += (if (detail.isEmpty()) "" else " ") + it }
                    add("items.$index.name", "Item ${index + 1}", if (detail.isEmpty()) name else "$name, $detail", editable = false)
                }
                add("list_hint", "List", payload.string("list_hint"))
            }
        }
        return out
    }

    // MARK: Corrections

    /** The whole payload with the edits applied ([edits] maps a field id to the text the person typed), or why not. */
    public fun corrected(
        payload: JsonElement,
        edits: Map<String, String>,
    ): JsonElement {
        var result = payload
        for ((id, raw) in edits.toSortedMap()) {
            val text = raw.trim()
            val path = id.split('.')
            val leaf = path.lastOrNull() ?: continue
            val label =
                when (leaf) {
                    "title" -> "The title"
                    "place" -> "The place"
                    "merchant" -> "The shop"
                    else -> "This"
                }
            val value: JsonElement? =
                when (leaf) {
                    "purchased_on", "spent_on", "billed_on" -> {
                        if (!InboxPayloads.isValidDay(text)) throw InboxEditError.BadDate
                        JsonPrimitive(text)
                    }
                    "servings" ->
                        if (text.isEmpty()) {
                            null
                        } else {
                            val number = text.toIntOrNull()
                            if (number == null || number !in 1..1000) throw InboxEditError.BadNumber("Servings")
                            JsonPrimitive(number)
                        }
                    "place" -> {
                        if (text.codePointCount(0, text.length) > 300) throw InboxEditError.TooLong(label)
                        if (text.isEmpty()) null else JsonPrimitive(text)
                    }
                    else -> {
                        if (text.isEmpty()) throw InboxEditError.Empty(label)
                        if (text.codePointCount(0, text.length) > 200) throw InboxEditError.TooLong(label)
                        JsonPrimitive(text)
                    }
                }
            result = setting(result, path, 0, value)
        }
        return result
    }

    /** [json] with the value at [path] set (or removed for null). Array steps are indexes. */
    private fun setting(
        json: JsonElement,
        path: List<String>,
        from: Int,
        value: JsonElement?,
    ): JsonElement {
        val key = path.getOrNull(from) ?: return value ?: json
        val last = from + 1 >= path.size
        return when (json) {
            is JsonObject -> {
                val copy = LinkedHashMap(json)
                if (last) {
                    if (value == null) copy.remove(key) else copy[key] = value
                } else {
                    copy[key]?.let { copy[key] = setting(it, path, from + 1, value) }
                }
                JsonObject(copy)
            }
            is JsonArray -> {
                val index = key.toIntOrNull()
                if (index == null || index !in json.indices) {
                    json
                } else {
                    val copy = json.toMutableList()
                    copy[index] = setting(json[index], path, from + 1, value)
                    JsonArray(copy)
                }
            }
            else -> json
        }
    }

    // MARK: The remaining domains (S2-11)

    /** An expense and a draft split of one receipt, both still waiting: shown as one choice ("Just Me" or "Split It"). */
    public data class AlternativePair(
        val expense: InboxActionRow,
        val split: InboxActionRow,
        /** The bill id both carry in `new_ids.bill`. */
        val bill: UUID,
    )

    public fun alternatives(actions: List<InboxActionRow>): List<AlternativePair> {
        val waiting = actions.filter { it.state == "proposed" }
        val pairs = ArrayList<AlternativePair>()
        for (expense in waiting) {
            if (expense.kind != "expense.create") continue
            val bill = InboxApplier.billId(expense) ?: continue
            val split = waiting.firstOrNull { it.kind == "bill.draft_split" && InboxApplier.billId(it) == bill } ?: continue
            pairs += AlternativePair(expense, split, bill)
        }
        return pairs
    }

    /** A dismissed way to record a payment whose alternative was chosen has nothing left to show. */
    public fun isHiddenAlternative(action: InboxActionRow): Boolean =
        InboxActionKind.fromRaw(action.kind)?.isBillAlternative == true && action.state == "dismissed"

    public const val ALTERNATIVE_PROMPT: String = "How do you want to record this bill?"
    public const val JUST_ME_LABEL: String = "Just Me"
    public const val SPLIT_IT_LABEL: String = "Split It"

    // MARK: Which list

    public const val LIST_QUESTION_PROMPT: String = "Which list should these go on?"
    public const val NO_LIST_NOTE: String = "You don't have a list to add these to yet. Make a list first."

    // MARK: Typed drafts

    /** A typed draft the server holds for a module the app doesn't have yet: never applied, never asked about. */
    public fun isSavedForLater(action: InboxActionRow): Boolean = InboxActionKind.isTypedDraft(action.kind)

    public const val SAVED_FOR_LATER_NOTE: String = "Saved for later"

    // MARK: Flags that keep an item in review

    private val REVIEW_FLAG_NOTES: List<Pair<String, String>> =
        listOf(
            "zone_assumed" to "No time zone was printed, so the times use the zone you saved this in. Check them.",
            "recurrence_ignored" to "Only the first date was added.",
            "not_booked" to "This lists an event but doesn't show a booking.",
            "truncated" to "This was long, so only the first part was read.",
        )

    /**
     * One line for each of `zone_assumed`, `recurrence_ignored`, `not_booked` and `truncated` the server recorded for a proposal (in
     * `match.policy_reasons` or `match.flags`). They keep it waiting for the person.
     */
    public fun reviewFlagNotes(action: InboxActionRow): List<String> {
        if (action.state != "proposed") return emptyList()
        val match = action.match as? JsonObject ?: return emptyList()
        val present = HashSet<String>()
        for (key in listOf("policy_reasons", "flags")) {
            for (value in (match[key] as? JsonArray).orEmpty()) value.string()?.let { present += it }
        }
        return REVIEW_FLAG_NOTES.filter { it.first in present }.map { it.second }
    }

    // MARK: Reconciling actions (UtilitiesInboxReconcileText.swift)

    public fun reconcileQuestion(action: InboxActionRow): String? = InboxReconcileText.question(action)

    public fun reconcileNotes(
        report: InboxReconcileReport?,
        names: Map<String, String>,
    ): List<String> = InboxReconcileText.notes(report, names)
}
