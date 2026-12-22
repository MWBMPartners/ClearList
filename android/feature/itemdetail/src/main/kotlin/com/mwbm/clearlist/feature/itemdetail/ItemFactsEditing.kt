package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.model.ListItem
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.time.Month
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Currency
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
            val per = this.per ?: (old as? ItemFacts.Value.Money)?.per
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

/** The app's own names for the places it already has for a detail. */
internal data class BuiltInNames(
    val price: String,
    val link: String,
    val notes: String,
    val due: String,
    val place: String,
)

/** The places this item has of its own for a detail, with what is in each (A12; iOS `ListItem.detailBuiltIns`). */
internal fun ListItem.detailBuiltIns(
    names: BuiltInNames,
    currency: String,
    isPlan: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
): List<ItemDetailsLayout.BuiltIn> {
    fun builtIn(
        slot: ItemDetailsLayout.Slot,
        label: String,
        value: ItemFacts.Value?,
    ) = ItemDetailsLayout.BuiltIn(slot, label, value)

    val code = if (isPlan) this.currency ?: currency else currency
    val minor =
        if (isPlan) {
            costMinor
        } else {
            estimatedPrice?.takeIf { it > 0 }?.let { BigDecimal.valueOf(it).movePointRight(MinorUnits.exponent(code)).toLong() }
        }
    val last =
        if (isPlan) {
            builtIn(ItemDetailsLayout.Slot.PLACE, names.place, place?.name?.let { ItemFacts.Value.Place(it) })
        } else {
            val due = dueDate?.atZone(zone)?.let { ItemFacts.Value.Date(ItemFacts.When(DUE_FORMAT.format(it))) }
            builtIn(ItemDetailsLayout.Slot.DATE, names.due, due)
        }
    return listOf(
        builtIn(ItemDetailsLayout.Slot.PRICE, names.price, minor?.let { ItemFacts.Value.Money(it, code) }),
        builtIn(ItemDetailsLayout.Slot.LINK, names.link, link?.takeIf { it.isNotEmpty() }?.let { ItemFacts.Value.Link(it) }),
        builtIn(ItemDetailsLayout.Slot.NOTES, names.notes, notes?.takeIf { it.isNotEmpty() }?.let { ItemFacts.Value.Text(it) }),
        last,
    )
}

private val DUE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT)

/** This item with [value] in the app's own [slot]; null when the place can't hold it, so it stays a detail. */
private fun ListItem.holding(
    slot: ItemDetailsLayout.Slot,
    value: ItemFacts.Value,
    currency: String,
    isPlan: Boolean,
): ListItem? =
    when {
        slot == ItemDetailsLayout.Slot.PRICE && value is ItemFacts.Value.Money && isPlan ->
            copy(costMinor = value.minor, currency = value.currency)
        // The shopping price has no currency of its own.
        slot == ItemDetailsLayout.Slot.PRICE && value is ItemFacts.Value.Money && value.currency == currency && value.minor >= 0 ->
            copy(estimatedPrice = BigDecimal.valueOf(value.minor).movePointLeft(MinorUnits.exponent(currency)).toDouble())
        slot == ItemDetailsLayout.Slot.LINK && value is ItemFacts.Value.Link &&
            value.url.startsWith("https://") && ItemFacts.host(value.url) != null -> copy(link = value.url)
        slot == ItemDetailsLayout.Slot.NOTES && value is ItemFacts.Value.Text -> copy(notes = value.text)
        else -> null
    }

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
            val placed = ItemDetailsLayout.place(field, detailBuiltIns(names, currency, isPlan))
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
): List<ItemDetailsLayout.Label> {
    fun facts(item: ListItem) = (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts
    val others = items.filter { it.id != except.id }.sortedBy { it.sortOrder }.mapNotNull(::facts)
    return ItemDetailsLayout.suggestedLabels(facts(except) ?: ItemFacts(), others, missing = emptyList())
}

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

/** How this person writes: what [ItemDetailsLayout.guessKind] reads a typed value with (iOS `ItemDetailText.writing`). */
internal fun writing(
    locale: Locale,
    currency: String,
    yes: String,
    no: String,
): ItemDetailsLayout.Writing {
    val currencies =
        (CODES + currency).distinct().mapNotNull { code ->
            val symbol = runCatching { Currency.getInstance(code).getSymbol(locale) }.getOrNull() ?: return@mapNotNull null
            ItemDetailsLayout.Writing.Currency(code, listOfNotNull(symbol, BARE_SYMBOLS[code]).distinct(), MinorUnits.exponent(code))
        }
    val order =
        DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale)
    val months =
        Month.entries.map { month ->
            listOf(TextStyle.FULL, TextStyle.SHORT, TextStyle.FULL_STANDALONE, TextStyle.SHORT_STANDALONE)
                .map { month.getDisplayName(it, locale).replace(".", "") }
                .distinct()
        }
    val separators = DecimalFormatSymbols.getInstance(locale)
    return ItemDetailsLayout.Writing(
        decimal = separators.decimalSeparator.toString(),
        group = separators.groupingSeparator.toString(),
        currency = currency,
        currencies = currencies,
        dateOrder = if (order.startsWith("y")) "ymd" else if (order.indexOf('d') < order.indexOf('M')) "dmy" else "mdy",
        months = months,
        joins = listOf("de", "of", "the"),
        yes = listOf("yes", yes),
        no = listOf("no", no),
        notUnits = listOf("st", "nd", "rd", "th", "am", "pm"),
    )
}

private val CODES =
    listOf(
        "GBP", "USD", "EUR", "JPY", "CHF", "CAD", "AUD", "NZD", "CNY", "INR", "SEK", "NOK", "DKK", "PLN", "ZAR", "BRL",
        "MXN", "HKD", "SGD", "KRW", "AED", "THB", "TRY",
    )

private val BARE_SYMBOLS =
    mapOf(
        "GBP" to "£", "USD" to "$", "EUR" to "€", "JPY" to "¥", "CNY" to "¥", "INR" to "₹", "KRW" to "₩", "CAD" to "$",
        "AUD" to "$", "NZD" to "$", "HKD" to "$", "SGD" to "$", "MXN" to "$",
    )

/** A new draft whose kind the person hasn't picked, read as what was typed looks like. */
internal fun DetailDraft.guessed(
    writing: ItemDetailsLayout.Writing,
    locale: Locale,
): DetailDraft =
    when (val value = ItemDetailsLayout.guessKind(text, writing)) {
        is ItemFacts.Value.Flag -> copy(kind = value.kind, flag = value.flag)
        is ItemFacts.Value.Date -> copy(kind = value.kind, day = value.date.start)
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
