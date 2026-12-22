package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.model.ListItem
import java.math.BigDecimal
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
    val role: ItemFacts.DateRole? = null,
    val flag: Boolean = true,
    val status: ItemFacts.Status = ItemFacts.Status.SAVED,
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
        "type" -> draft.copy(text = facts.type.orEmpty())
        "summary" -> draft.copy(text = facts.summary.orEmpty())
        "status" -> facts.status?.let { draft.copy(kind = "status", status = it.value) }
        "fields" -> facts.fields.firstOrNull { it.id == id }?.let { fieldDraft(draft.copy(name = it.label), it, locale) }
        "dates" ->
            facts.dates
                .firstOrNull { it.id == id }
                ?.let { draft.copy(kind = "date", day = dayOf(it.date), role = it.role) }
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
        is ItemFacts.Value.Date -> out.copy(day = dayOf(value.date))
        null -> null
    }
}

private fun dayOf(date: ItemFacts.When): String? = date.start.takeIf { it.length >= DAY_LENGTH && !it.startsWith("--") }?.take(DAY_LENGTH)

private const val DAY_LENGTH = 10

/** The new date: the picked day, keeping the old one's time, zone, repeat and an end that still follows it. */
private fun dated(
    day: String,
    old: ItemFacts.When?,
): ItemFacts.When {
    if (old == null) return ItemFacts.When(day)
    if (dayOf(old) == day) return old
    val start = day + old.start.drop(DAY_LENGTH).takeIf { it.startsWith("T") }.orEmpty()
    val moved = old.copy(start = start, end = old.end)
    return if (moved.isValid) moved else old.copy(start = start, end = null)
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
        "type" -> setType(text)
        "summary" -> setSummary(text)
        "status" -> setStatus(draft.status)
        "dates" -> {
            val old = dates.firstOrNull { it.id == id } ?: return null
            val day = draft.day ?: return confirm(part)
            setDate(draft.role ?: old.role ?: ItemFacts.DateRole.UNKNOWN, dated(day, old.date), id)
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

private fun ItemFacts.savingField(
    draft: DetailDraft,
    id: String?,
    locale: Locale,
): ItemFacts? {
    val role = draft.role
    if (draft.kind == "date" && id == null && role != null) {
        return draft.day?.let { setDate(role, ItemFacts.When(it)) }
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
            val per = (old as? ItemFacts.Value.Money)?.per
            MinorUnitsText.parseExact(clean, code, locale)?.let { ItemFacts.Value.Money(it, code, per) }
        }
        "flag" -> ItemFacts.Value.Flag(flag)
        "date" -> day?.let { ItemFacts.Value.Date(dated(it, (old as? ItemFacts.Value.Date)?.date)) }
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
 * A new detail the item already has a place for goes there, not into a second copy (A12): its link, its price or its notes,
 * while that place is empty. Null to keep it as a detail. [link], [price] and [notes] are the sheet's own names for them.
 */
internal fun ownPlace(
    draft: DetailDraft,
    item: ListItem,
    currency: String,
    locale: Locale,
    link: String,
    price: String,
    notes: String,
): ((ListItem) -> ListItem)? {
    if (draft.part != null) return null
    val name = draft.name.trim()
    val text = draft.text.trim()

    fun says(word: String) = name.equals(word, ignoreCase = true)
    return when {
        draft.kind == "link" && item.link == null && (name.isEmpty() || says(link)) && text.isNotEmpty() -> {
            val url = webAddress(text).takeIf { it.startsWith("https://") && ItemFacts.host(it) != null } ?: return null
            ({ it.copy(link = url) })
        }
        draft.kind == "money" && says(price) && item.estimatedPrice == null && draft.currency.equals(currency, ignoreCase = true) -> {
            val minor = MinorUnitsText.parseExact(text, currency, locale) ?: return null
            val amount = BigDecimal.valueOf(minor).movePointLeft(MinorUnits.exponent(currency)).toDouble()
            ({ it.copy(estimatedPrice = amount) })
        }
        draft.kind == "text" && says(notes) && item.notes.isNullOrEmpty() && text.isNotEmpty() -> ({ it.copy(notes = text) })
        else -> null
    }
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

/** The names of the details other items of the list have, the most used first: what "Add Detail" suggests. */
internal fun detailNames(
    items: List<ListItem>,
    except: ListItem,
): List<String> {
    fun labels(item: ListItem): List<String> =
        (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)
            ?.facts
            ?.fields
            ?.map { it.label }
            .orEmpty()
    val mine = labels(except).map { it.lowercase() }.toSet()
    return items
        .filter { it.id != except.id }
        .flatMap(::labels)
        .groupBy { it.lowercase() }
        .filterKeys { it !in mine }
        .values
        .sortedByDescending { it.size }
        .map { it.first() }
        .take(NAMES)
}

private const val NAMES = 8

/** What the editor does besides saving a value. */
internal enum class DetailChange { REMOVE, CONFIRM }

/** [facts][ItemFacts] after [change] to [part]. */
internal fun ItemFacts.changed(
    part: String,
    change: DetailChange,
): ItemFacts =
    when (change) {
        DetailChange.REMOVE -> remove(part)
        DetailChange.CONFIRM -> confirm(part)
    }

/**
 * A new draft whose kind the person hasn't picked, read as what was typed looks like ([ItemDetailsLayout.guess]).
 * [currency] is the one set in Settings, used when the amount's symbol doesn't say another.
 */
internal fun DetailDraft.guessed(
    currency: String,
    yes: String,
    no: String,
): DetailDraft {
    val clean = text.trim()
    return when (val kind = ItemDetailsLayout.guess(clean, yes, no)) {
        "flag" -> copy(kind = kind, flag = clean.equals(yes, ignoreCase = true))
        "date" -> copy(kind = kind, day = clean)
        "money" -> {
            val code = SYMBOLS.entries.firstOrNull { it.key in clean }?.value ?: currency
            copy(kind = kind, currency = code, text = clean.filter { it.isDigit() || it == '.' || it == ',' })
        }
        else -> copy(kind = kind)
    }
}

/** The symbols that mean one currency; any other amount is in the Settings currency. */
private val SYMBOLS = mapOf("£" to "GBP", "€" to "EUR", "₹" to "INR")
