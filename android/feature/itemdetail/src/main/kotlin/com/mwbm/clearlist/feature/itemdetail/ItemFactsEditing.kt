package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.data.detailBuiltIns
import com.mwbm.clearlist.core.data.holding
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.model.ListItem
import java.text.DecimalFormatSymbols
import java.util.Locale

/** The kinds of value a person can pick for a new detail, in the order offered (A12 "Add Detail"). */
internal val ADDED_KINDS = listOf("text", "number", "money", "flag", "date", "link", "place")

/** What the editor holds: a new detail ([part] null), or the part it changes. */
internal data class DetailDraft(
    val part: String? = null,
    val name: String = "",
    val kind: String = "text",
    val text: String = "",
    /** A number's unit. */
    val unit: String = "",
    val currency: String = "",
    /** A date's day, "YYYY-MM-DD". */
    val day: String? = null,
    /** A date's time: "HH:MM", "" for none, null to keep what it has. */
    val time: String? = null,
    val role: ItemFacts.DateRole? = null,
    val flag: Boolean = true,
    val status: ItemFacts.Status = ItemFacts.Status.SAVED,
    /** What a typed amount is for ("night"), when the text said. */
    val per: String? = null,
) {
    /** Whether the person names it: only a field has a name of their own. */
    val named: Boolean get() = part == null || part.startsWith("fields:")
}

/** The draft for changing [part] of [facts]; null for a part that can't be edited (another version's kind of value). */
internal fun draftFor(
    part: String,
    facts: ItemFacts,
    currency: String,
    locale: Locale,
): DetailDraft? {
    val draft = DetailDraft(part = part, currency = currency)
    val id = part.substringAfter(':')
    return when (part.substringBefore(':')) {
        "status" -> facts.status?.let { draft.copy(kind = "status", status = it.value) }
        "fields" -> facts.fields.firstOrNull { it.id == id }?.let { fieldDraft(draft.copy(name = it.label), it, locale) }
        "dates" ->
            facts.dates
                .firstOrNull { it.id == id }
                ?.let { draft.copy(kind = "date", day = dayOf(it.date), time = timeOf(it.date), role = it.role) }
        "places" -> facts.places.firstOrNull { it.id == id }?.let { draft.copy(kind = "place", text = it.name ?: it.address.orEmpty()) }
        "links" -> facts.links.firstOrNull { it.id == id }?.let { draft.copy(kind = "link", text = it.url) }
        else -> null
    }
}

private fun fieldDraft(
    draft: DetailDraft,
    field: ItemFacts.Field,
    locale: Locale,
): DetailDraft? {
    val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
    val kind = field.value?.kind ?: return null
    val out = draft.copy(kind = kind)
    return when (val value = field.value) {
        is ItemFacts.Value.Text -> out.copy(text = value.text)
        is ItemFacts.Value.Choice -> out.copy(text = value.text)
        is ItemFacts.Value.Place -> out.copy(text = value.text)
        is ItemFacts.Value.Link -> out.copy(text = value.url)
        is ItemFacts.Value.Number -> out.copy(text = value.number.replace('.', separator), unit = value.unit.orEmpty())
        is ItemFacts.Value.Money ->
            out.copy(text = MinorUnitsText.plain(value.minor, value.currency, locale), currency = value.currency)
        is ItemFacts.Value.Flag -> out.copy(flag = value.flag)
        is ItemFacts.Value.Date -> out.copy(day = dayOf(value.date), time = timeOf(value.date))
        null -> null
    }
}

private fun dayOf(date: ItemFacts.When): String? = date.start.takeIf { it.length >= DAY_LENGTH && !it.startsWith("--") }?.take(DAY_LENGTH)

private const val DAY_LENGTH = 10

private fun timeOf(date: ItemFacts.When): String? =
    date.time ?: date.start
        .drop(DAY_LENGTH)
        .takeIf { it.startsWith("T") }
        ?.drop(1)

/** The new date: the picked day and time, keeping the old one's zone, repeat and an end that still follows it. */
private fun dated(
    day: String,
    old: ItemFacts.When?,
    time: String?,
): ItemFacts.When {
    if (old != null && dayOf(old) == day && (time == null || time == timeOf(old).orEmpty())) return old
    val clock = time ?: old?.let(::timeOf)
    val start = if (clock.isNullOrEmpty()) day else "${day}T$clock"
    if (old == null) return ItemFacts.When(start)
    // A day picked for a date with no year takes its time into `start`, as a dated one holds it.
    val moved = old.copy(start = start, end = old.end, time = null, endTime = null)
    return if (moved.isValid) moved else moved.copy(end = null)
}

/** [facts] with [draft] saved, as the person's own; null when the value doesn't read or there is no room. */
internal fun ItemFacts.saving(
    draft: DetailDraft,
    locale: Locale,
): ItemFacts? {
    val part = draft.part
    val id = part?.substringAfter(':', "")?.ifEmpty { null }
    val text = draft.text.trim()
    return when (part?.substringBefore(':')) {
        "status" -> setStatus(draft.status)
        "dates" -> {
            val old = dates.firstOrNull { it.id == id } ?: return null
            val day =
                draft.day
                    ?: return retimed(old.date, draft.time)?.let { setDate(draft.role ?: old.role ?: ItemFacts.DateRole.UNKNOWN, it, id) }
                        ?: confirm(part)
            setDate(draft.role ?: old.role ?: ItemFacts.DateRole.UNKNOWN, dated(day, old.date, draft.time), id)
        }
        "places" -> {
            val old = places.firstOrNull { it.id == id } ?: return null
            if (text == (old.name ?: old.address.orEmpty())) confirm(part) else setPlace(old.copy(name = text), id)
        }
        "links" -> {
            val old = links.firstOrNull { it.id == id } ?: return null
            if (text == old.url) this else remove(part).addLink(webAddress(text))
        }
        else -> savingField(draft, id, locale)
    }
}

/** A date with no year whose time was changed; null when nothing was. */
private fun retimed(
    old: ItemFacts.When,
    time: String?,
): ItemFacts.When? {
    if (!old.start.startsWith("--") || time == null || time == old.time.orEmpty()) return null
    return old.copy(time = time.ifEmpty { null }, endTime = old.endTime.takeIf { time.isNotEmpty() }).takeIf { it.isValid }
}

private fun ItemFacts.savingField(
    draft: DetailDraft,
    id: String?,
    locale: Locale,
): ItemFacts? {
    val role = draft.role
    if (draft.kind == "date" && id == null && role != null) {
        return draft.day?.let { setDate(role, dated(it, null, draft.time)) }
    }
    val name = draft.name.trim()
    if (name.isEmpty()) return null
    val old = fields.firstOrNull { it.id == id }?.value
    val value = draft.value(old, locale) ?: return null
    return setField(name, value, id)
}

private fun DetailDraft.value(
    old: ItemFacts.Value?,
    locale: Locale,
): ItemFacts.Value? {
    val clean = text.trim()
    if (kind != "flag" && kind != "date" && clean.isEmpty()) return null
    return when (kind) {
        "text" -> ItemFacts.Value.Text(clean)
        "choice" -> ItemFacts.Value.Choice(clean)
        "place" -> ItemFacts.Value.Place(clean)
        "link" -> ItemFacts.Value.Link(webAddress(clean))
        "number" -> decimal(clean, locale)?.let { ItemFacts.Value.Number(it, unit.trim().ifEmpty { null }) }
        "money" -> {
            val code = currency.trim().uppercase(Locale.ROOT)
            val per = this.per ?: (old as? ItemFacts.Value.Money)?.per
            MinorUnitsText.parseExact(clean, code, locale)?.let { ItemFacts.Value.Money(it, code, per) }
        }
        "flag" -> ItemFacts.Value.Flag(flag)
        "date" -> day?.let { ItemFacts.Value.Date(dated(it, (old as? ItemFacts.Value.Date)?.date, time)) }
        else -> null
    }
}

private fun webAddress(text: String): String = if ("://" in text) text else "https://$text"

/** "12,5" typed where the separator is a comma, or "12.5", as decimal text. */
private fun decimal(
    text: String,
    locale: Locale,
): String? {
    val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
    return text.replace(separator, '.').takeIf { DECIMAL.matches(it) }
}

private val DECIMAL = Regex("-?[0-9]{1,15}(\\.[0-9]{1,6})?")

/**
 * [draft] saved on this item: a field the app has an empty place for goes there, not into a second copy (A12). A place that
 * already says something else is left alone, and the detail stands beside it. Null when the value can't be kept.
 */
internal fun ListItem.saving(
    draft: DetailDraft,
    locale: Locale,
    names: BuiltInNames,
    currency: String,
    isPlan: Boolean,
): ListItem? {
    // A web address needs no name of its own.
    val named = if (draft.part == null && draft.kind == "link" && draft.name.isBlank()) draft.copy(name = names.link) else draft
    var home: ListItem? = null
    val facts =
        changedFacts(factsJson) { before ->
            val after = before.saving(named, locale) ?: return@changedFacts null
            val field = after.fields.firstOrNull { it !in before.fields } ?: return@changedFacts after
            val value = field.value ?: return@changedFacts after
            val placed = ItemDetailsLayout.placedAs(field, detailBuiltIns(names, currency, isPlan))
            val slot = placed.slot ?: return@changedFacts after
            home =
                when (placed.has) {
                    "same" -> this
                    "nothing" -> holding(slot, value, currency, isPlan)
                    else -> null
                }
            if (home == null) after else after.remove("fields:${field.id}")
        } ?: return null
    return (home ?: this).copy(factsJson = facts.text)
}

/** An item's stored details after [change]; null when another version wrote them, or [change] can't be kept. */
internal fun changedFacts(
    stored: String?,
    change: (ItemFacts) -> ItemFacts?,
): Changed? {
    val facts =
        when (val read = ItemFacts.read(stored)) {
            is ItemFacts.Reading.Facts -> read.facts
            ItemFacts.Reading.Newer -> return null
            ItemFacts.Reading.None, ItemFacts.Reading.Damaged -> ItemFacts()
        }
    val next = change(facts) ?: return null
    if (next.isEmpty) return Changed(null)
    return next.stored?.let { Changed(it) }
}

/** What to store: null [text] is no details. */
internal data class Changed(
    val text: String?,
)

/** What "Add Detail" suggests: what the list's other items have, the most common first. */
internal fun detailNames(
    items: List<ListItem>,
    except: ListItem,
    missing: List<String> = emptyList(),
): List<ItemDetailsLayout.Label> {
    fun facts(item: ListItem) = (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts
    val others = items.filter { it.id != except.id }.sortedBy { it.sortOrder }.mapNotNull(::facts)
    return ItemDetailsLayout.suggestedLabels(facts(except) ?: ItemFacts(), others, missing)
}

/** What the editor does besides saving a value. */
internal enum class DetailChange { REMOVE, CONFIRM, OTHER_READING, MOVE_UP, MOVE_DOWN }

/** [facts][ItemFacts] after [change] to [part]. */
internal fun ItemFacts.changed(
    part: String,
    change: DetailChange,
): ItemFacts =
    when (change) {
        DetailChange.REMOVE -> remove(part)
        DetailChange.CONFIRM -> confirm(part)
        DetailChange.OTHER_READING -> choose(part, other = true) ?: this
        DetailChange.MOVE_UP -> move(part, -1) ?: this
        DetailChange.MOVE_DOWN -> move(part, 1) ?: this
    }

/** A new draft whose kind the person hasn't picked, read as what was typed looks like. */
internal fun DetailDraft.guessed(
    writing: ItemDetailsLayout.Writing,
    locale: Locale,
): DetailDraft =
    when (val value = ItemDetailsLayout.guessKind(text, writing)) {
        is ItemFacts.Value.Flag -> copy(kind = value.kind, flag = value.flag)
        is ItemFacts.Value.Date ->
            timeOf(value.date).let { time ->
                copy(kind = value.kind, day = if (time == null) value.date.start else value.date.start.take(DAY_LENGTH), time = time)
            }
        is ItemFacts.Value.Money ->
            copy(
                kind = value.kind,
                currency = value.currency,
                text = MinorUnitsText.plain(value.minor, value.currency, locale),
                per = value.per,
            )
        is ItemFacts.Value.Number ->
            copy(
                kind = value.kind,
                text = value.number.replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator),
                unit = value.unit.orEmpty(),
            )
        is ItemFacts.Value.Link -> copy(kind = value.kind, text = value.url)
        else -> copy(kind = "text")
    }
