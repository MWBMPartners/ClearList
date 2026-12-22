package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.detailBuiltIns
import com.mwbm.clearlist.core.data.holding
import com.mwbm.clearlist.core.featureslogic.CapturePlace
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.text.Normalizer
import java.util.UUID

// The two proposals of the general reading (API_CONTRACT §19.5 and §19.6): keeping one thing as an item, and details for
// an item that exists. Both are chosen with inbox_choose, written here and undone here. Words in them came from a
// stranger's content: they are only ever shown as plain text.

public const val ITEM_SAVE_KIND: String = "item.save"
public const val ITEM_SET_DETAILS_KIND: String = "item.set_details"

/** `item.save`: one thing to keep. [title] is null when nothing was recognised. */
public data class InboxItemSave(
    val itemId: UUID,
    val title: String?,
    val note: String?,
    val facts: JsonObject,
)

/** One part of `item.set_details`: [new] for an entry is its row, else the whole value; [old] is what it replaces. */
public data class InboxDetailPart(
    val part: String,
    val new: JsonElement,
    val old: JsonElement? = null,
) {
    val isEntry: Boolean get() = part in ENTRY_PARTS

    /** A `from: you` value stays unless the person picks the new one. */
    val replacesTheirs: Boolean get() = ((old as? JsonObject)?.get("basis") as? JsonPrimitive)?.content == "you"
}

/** `item.set_details`: details found for one item. */
public data class InboxSetDetails(
    val item: UUID,
    /** The server saw the item, and each `old` is what it held. */
    val checked: Boolean,
    val parts: List<InboxDetailPart>,
)

private val ENTRY_PARTS = setOf("fields", "dates", "places", "links")
private val WHOLE_PARTS = setOf("type", "look", "summary", "concepts")
private const val MAX_PARTS = 45
private const val MAX_TITLE = 200
private const val MAX_NOTE = 2000

/** The payloads, read as strictly as the server reads them (supabase/tests/inbox-item-action-vectors.json). */
public object InboxItemPayloads {
    public fun save(payload: JsonElement): InboxItemSave? {
        val body = payload as? JsonObject ?: return null
        if (!setOf("new_ids", "title", "note", "facts").containsAll(body.keys)) return null
        val ids = body["new_ids"] as? JsonObject ?: return null
        val id = if (ids.keys == setOf("item")) Ids.parse(ids["item"].string()) else null
        val facts = body["facts"] as? JsonObject
        if (id == null || facts == null || facts["v"] == null || hasTakenPlace(facts["places"])) return null
        val title = body["title"].string()
        val note = body["note"].string()
        if ((title?.length ?: 0) > MAX_TITLE || (note?.length ?: 0) > MAX_NOTE) return null
        return InboxItemSave(id, title?.ifBlank { null }, note?.ifBlank { null }, facts)
    }

    public fun details(payload: JsonElement): InboxSetDetails? {
        val body = payload as? JsonObject ?: return null
        val target = body["target"] as? JsonObject
        val parts = body["parts"] as? JsonArray
        val item = Ids.parse(target?.get("item").string())
        val checked = (target?.get("checked") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
        val shaped =
            body.keys == setOf("new_ids", "target", "parts") && (body["new_ids"] as? JsonObject)?.isEmpty() == true
        if (!shaped || item == null || checked == null || parts == null || parts.size > MAX_PARTS) return null
        val read = parts.map { part(it) ?: return null }
        val names = read.map { it.part to if (it.isEntry) (it.new as JsonObject)["id"].string() else null }
        if (names.toSet().size != names.size) return null
        return InboxSetDetails(item, checked, read)
    }

    private fun part(json: JsonElement): InboxDetailPart? {
        val o = json as? JsonObject ?: return null
        val name = o["part"].string() ?: return null
        val new = o["new"]?.takeIf { it != JsonNull } ?: return null
        val old = o["old"]?.takeIf { it != JsonNull }
        if (!setOf("part", "new", "old").containsAll(o.keys)) return null
        return when (name) {
            in ENTRY_PARTS -> {
                val id = (new as? JsonObject)?.get("id").string() ?: return null
                if (old != null && (old as? JsonObject)?.get("id").string() != id) return null
                if (name == "places" && hasTakenPlace(JsonArray(listOfNotNull(new, old)))) return null
                InboxDetailPart(name, new, old)
            }
            in WHOLE_PARTS -> InboxDetailPart(name, new, old)
            else -> null
        }
    }

    private fun hasTakenPlace(places: JsonElement?): Boolean =
        (places as? JsonArray).orEmpty().any { (it as? JsonObject)?.get("role").string() == "taken" }
}

private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The matching, writing and undoing of details, on an item's stored facts. */
public object InboxDetailRules {
    /** The stored facts as an object; null when another version wrote them, which is never written over. */
    private fun held(stored: String?): JsonObject? {
        if (ItemFacts.read(stored) == ItemFacts.Reading.Newer) return null
        val parsed = stored?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject
        return parsed ?: JsonObject(mapOf("v" to JsonPrimitive(ItemFacts.VERSION)))
    }

    private fun rows(
        facts: JsonObject,
        part: String,
    ): List<JsonObject> = (facts[part] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    private fun plain(text: String): String =
        Normalizer
            .normalize(text.trim(), Normalizer.Form.NFD)
            .replace(MARKS, "")
            .lowercase()

    private val MARKS = Regex("\\p{M}+")

    /** What makes an entry the same one: a field's label and kind, a date's or place's role, a link's address. */
    private fun key(
        part: String,
        row: JsonObject,
    ): String? =
        when (part) {
            "fields" -> row["label"].string()?.let { plain(it) + "|" + row["kind"].string() }
            "links" -> row["url"].string()
            else -> row["role"].string()
        }

    /** What an entry says, without how it came to be known. */
    private fun value(row: JsonElement): JsonElement =
        (row as? JsonObject)?.let { JsonObject(it - setOf("id", "label", "basis", "said", "from")) } ?: row

    /**
     * What a proposal adds or changes for an item as it is now ([stored]), worked out on the device whatever the server
     * saw: what is already there is left out, what would replace a value carries it as `old`, and the type, look, summary
     * and concepts are offered only where there is none. Null when the item's details are from a newer version.
     */
    public fun offers(
        parts: List<InboxDetailPart>,
        stored: String?,
    ): List<InboxDetailPart>? {
        val facts = held(stored) ?: return null
        val taken = ENTRY_PARTS.flatMap { rows(facts, it) }.mapNotNull { it["id"].string() }.toMutableSet()
        val matched = mutableSetOf<JsonObject>()
        return parts.mapNotNull { part ->
            if (!part.isEntry) {
                val there = facts[part.part]?.takeIf { it != JsonNull && !(it is JsonArray && it.isEmpty()) }
                return@mapNotNull if (there == null) part.copy(old = null) else null
            }
            val new = part.new as JsonObject
            val key = key(part.part, new)
            // Only when it is plain which one: exactly one entry with that label and kind, role or address.
            val old = key?.let { wanted -> rows(facts, part.part).filter { key(part.part, it) == wanted }.singleOrNull() }
            val same = rows(facts, part.part).any { key(part.part, it) == key && value(it) == value(new) }
            if (same) return@mapNotNull null
            val replaces = old?.takeIf { matched.add(it) }
            var id = replaces?.get("id").string() ?: new["id"].string().orEmpty()
            if (replaces == null) {
                var n = 1
                while (id.isEmpty() || id in taken) id = part.part.first().toString() + n++
                taken += id
            }
            InboxDetailPart(part.part, JsonObject(new + ("id" to JsonPrimitive(id))), replaces)
        }
    }

    /** [facts] with [part] set to [value], or taken out when it is null. */
    private fun put(
        facts: JsonObject,
        part: InboxDetailPart,
        value: JsonElement?,
    ): JsonObject {
        if (!part.isEntry) return JsonObject(if (value == null) facts - part.part else facts + (part.part to value))
        val id = (part.new as JsonObject)["id"]
        val list = (facts[part.part] as? JsonArray).orEmpty().toMutableList()
        val at = list.indexOfFirst { (it as? JsonObject)?.get("id") == id }
        when {
            value == null -> if (at >= 0) list.removeAt(at)
            at >= 0 -> list[at] = value
            else -> list += value
        }
        return JsonObject(if (list.isEmpty()) facts - part.part else facts + (part.part to JsonArray(list)))
    }

    private fun now(
        facts: JsonObject,
        part: InboxDetailPart,
    ): JsonElement? =
        if (part.isEntry) {
            rows(facts, part.part).firstOrNull { it["id"] == (part.new as JsonObject)["id"] }
        } else {
            facts[part.part]?.takeIf { it != JsonNull }
        }

    /**
     * The stored facts after the accepted [parts]: each only where the item still holds its `old`. Null when nothing can be
     * written (a newer version, or too much for one item).
     */
    public fun apply(
        parts: List<InboxDetailPart>,
        stored: String?,
    ): Stored? {
        var facts = held(stored) ?: return null
        for (part in parts) {
            if (unchanged(now(facts, part), part)) facts = put(facts, part, part.new)
        }
        return written(facts)
    }

    /** How many accepted [parts] the item no longer holds as the person saw them, and doesn't already say. */
    public fun changedSince(
        parts: List<InboxDetailPart>,
        stored: String?,
    ): Int {
        val facts = held(stored) ?: return 0
        return parts.count { part ->
            val current = now(facts, part)
            !unchanged(current, part) && current != part.new
        }
    }

    private fun unchanged(
        current: JsonElement?,
        part: InboxDetailPart,
    ): Boolean = current == part.old || (part.old == null && current is JsonArray && current.isEmpty())

    /** Undo: `old` put back, or the entry taken out, only where the item still holds what was written. */
    public fun undo(
        parts: List<InboxDetailPart>,
        stored: String?,
    ): Stored? {
        var facts = held(stored) ?: return null
        for (part in parts) {
            if (now(facts, part) == part.new) facts = put(facts, part, part.old)
        }
        return written(facts)
    }

    /** What to store: null [text] is no details. */
    public data class Stored(
        val text: String?,
    )

    private fun written(facts: JsonObject): Stored? {
        if (facts.keys == setOf("v")) return Stored(null)
        val read = ItemFacts.read(facts.toString()) as? ItemFacts.Reading.Facts ?: return null
        return read.facts.stored?.let(::Stored)
    }

    /** Links this device read from a code say so (§19: `from` `code`), in a row or in a whole facts object. */
    public fun markCodeLinks(
        row: JsonElement,
        codes: Collection<String>,
    ): JsonElement {
        val o = row as? JsonObject ?: return row
        if (o["url"].string() in codes) return JsonObject(o + ("from" to JsonPrimitive("code")))
        val links = o["links"] as? JsonArray ?: return o
        return JsonObject(o + ("links" to JsonArray(links.map { markCodeLinks(it, codes) })))
    }

    /** The facts of an `item.save`, as the row stores them: without `source`. */
    public fun savedFacts(
        facts: JsonObject,
        codes: Collection<String>,
    ): String? {
        val kept = JsonObject(markCodeLinks(JsonObject(facts - "source"), codes) as JsonObject)
        if (kept.keys == setOf("v")) return null
        return when (val read = ItemFacts.read(kept.toString())) {
            is ItemFacts.Reading.Facts -> read.facts.stored
            // A newer version's details are kept as they are.
            ItemFacts.Reading.Newer -> kept.toString()
            ItemFacts.Reading.None, ItemFacts.Reading.Damaged -> null
        }
    }
}

/** An item details can be added to, as it is here now. */
public data class InboxDetailTarget(
    val name: String,
    val facts: String?,
    val editable: Boolean,
    val item: ListItem? = null,
    val isPlan: Boolean = false,
)

internal suspend fun InboxApplier.locate(
    item: UUID,
    account: String,
): Pair<ClearList, ListItem>? {
    val lists = allLists(account)
    for ((key, rows) in allItems(account)) {
        val found = rows.firstOrNull { it.id == item } ?: continue
        return (lists.firstOrNull { it.key == key } ?: continue) to found
    }
    return null
}

/** What Undo compares: an item changed since it was saved is kept. */
private fun savedFingerprint(item: ListItem): String {
    val facts = (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts?.stored ?: item.factsJson
    val own = listOf(item.estimatedPrice, item.costMinor, item.link).joinToString("|")
    return InboxFingerprint.make(listOf("saved", item.name, item.notes ?: "-", facts ?: "-", own))
}

/** Writes a chosen `item.save` or `item.set_details`. */
internal suspend fun InboxApplier.writeItemAction(
    kind: String,
    payload: JsonElement,
    into: () -> ClearList,
    account: String,
    actionId: UUID,
): InboxApplier.Written {
    val written = InboxApplier.Written()
    val records = InboxHomesStore(prefs, account)
    val homes = records.of(actionId)
    if (kind == ITEM_SAVE_KIND) {
        val save = InboxItemPayloads.save(payload) ?: throw InboxChoiceRefusal("failed")
        val name = save.title ?: throw InboxChoiceRefusal("failed")
        // Written already (stopped before the marker): never a second one.
        if (locate(save.itemId, account) != null) {
            written.duplicates = 1
            return written
        }
        val codes = codeLinks()
        val added =
            repository.addItems(into()) { list, existing ->
                var item =
                    ListItem(
                        id = save.itemId,
                        name = ServerBounds.text(name, ServerBounds.NAME_LENGTH),
                        notes = save.note?.let { ServerBounds.text(it, ServerBounds.NOTES_LENGTH) },
                        factsJson = InboxDetailRules.savedFacts(save.facts, codes),
                        sortOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                        createdAt = now(),
                    )
                item = item.keepingFor(list, homes)
                // Where the photo was taken, noted on this phone; a sync never sends it.
                CaptureLocationStore(prefs, account).forItem(save.itemId, now())?.let { item = item.taken(it.fix) }
                listOf(item)
            }
        for (item in added) {
            written.fingerprints[item.id.toString()] = savedFingerprint(item)
            written.created += 1
        }
        return written
    }
    val details = InboxItemPayloads.details(payload) ?: throw InboxChoiceRefusal("failed")
    val (list, item) = locate(details.item, account) ?: throw InboxChoiceRefusal("gone")
    if (!canAdd(list)) throw InboxChoiceRefusal("view_only")
    InboxDetailRules.apply(details.parts, item.factsJson) ?: throw InboxChoiceRefusal("failed")
    repository.editItem(list, item.id) { latest ->
        // Looked at again just before writing: what somebody changed meanwhile is left, and said.
        written.duplicates = InboxDetailRules.changedSince(details.parts, latest.factsJson)
        written.created = if (written.duplicates < details.parts.size) 1 else 0
        val stored = InboxDetailRules.apply(details.parts, latest.factsJson) ?: return@editItem latest
        val added = latest.copy(factsJson = stored.text)
        if (homes == null || homes.homes.isEmpty()) return@editItem added
        val moved = added.movingHome(homes, list.isTripNode)
        records.set(actionId, homes.copy(before = latest.values, after = moved.values))
        moved
    }
    return written
}

/**
 * A new item as [list] may hold it: a list others see gets only the parts a preview shows, and a price goes to the item's own
 * place for it, so there is one copy (iOS `writeSavedItem`).
 */
private fun ListItem.keepingFor(
    list: ClearList,
    chosen: InboxHomes?,
): ListItem {
    var facts = (ItemFacts.read(factsJson) as? ItemFacts.Reading.Facts)?.facts ?: return this
    if (list.isSharedRemotely) facts = facts.sharedCopy(keep = facts.shareableParts.toSet())
    var item = this
    if (chosen != null) {
        val currency = chosen.currency
        for (field in facts.fields) {
            val home =
                ItemDetailsLayout.placedAs(
                    field,
                    item.detailBuiltIns(BuiltInNames(price = chosen.priceName), currency, list.isTripNode),
                )
            if (home.slot != ItemDetailsLayout.Slot.PRICE || home.has != "nothing") continue
            val value = field.value ?: continue
            item = item.holding(ItemDetailsLayout.Slot.PRICE, value, currency, list.isTripNode) ?: continue
            facts = facts.remove("fields:${field.id}")
        }
    }
    return item.copy(factsJson = if (facts.isEmpty) null else facts.stored)
}

internal fun ListItem.taken(fix: PlaceMatch.Fix): ListItem {
    val facts =
        when (val reading = ItemFacts.read(factsJson)) {
            is ItemFacts.Reading.Facts -> reading.facts
            ItemFacts.Reading.None -> ItemFacts()
            // Another version's details are never written over.
            else -> return this
        }
    val next = CapturePlace.adding(fix, facts)
    return if (next == facts) this else copy(factsJson = next.stored)
}

/** Undo of either, after the server said so; safe to run again, and on any device for details. */
internal suspend fun InboxApplier.undoItemAction(
    kind: String,
    payload: JsonElement,
    actionId: UUID,
    account: String,
): InboxUndoReport {
    val removed = ArrayList<UUID>()
    val kept = ArrayList<UUID>()
    if (kind == ITEM_SAVE_KIND) {
        val id = InboxItemPayloads.save(payload)?.itemId
        val fingerprint = id?.let { InboxAppliedLedger(prefs, account).recorded(actionId)?.get(it.toString()) }
        val found = id?.let { locate(it, account) }
        if (found != null && fingerprint != null) {
            val (list, item) = found
            if (savedFingerprint(item) == fingerprint && repository.deleteItem(list, item.id)) removed += item.id else kept += item.id
        }
    } else {
        val details = InboxItemPayloads.details(payload)
        val found = details?.let { locate(it.item, account) }
        if (details != null && found != null && canAdd(found.first)) {
            val records = InboxHomesStore(prefs, account)
            val record = records.of(actionId)
            val before = record?.before
            val after = record?.after
            repository.editItem(found.first, found.second.id) { latest ->
                // What went into the item's own places comes out again, then whatever is still in `facts`.
                val restored = if (before != null && after != null) latest.restored(before, after) else latest
                InboxDetailRules.undo(details.parts, restored.factsJson)?.let { restored.copy(factsJson = it.text) } ?: restored
            }
            records.set(actionId, null)
        }
    }
    return InboxUndoReport(removed, kept)
}
