package com.mwbm.clearlist.core.featureslogic

/**
 * The order and shape of the Details section on an item's page (ARCHITECTURE A12, "The item's page makes room for what it
 * has"), one rule for every item. Cases: ios/ClearlistTests/ItemDetailsVectors.json.
 */
public object ItemDetailsLayout {
    /** Entries shown before the rest fold under "Show all". */
    public const val SHOWN: Int = 8
    private const val SHORT_LABEL = 16
    private const val SHORT_VALUE = 14

    /** One thing the item holds. */
    public data class Entry(
        /** The part's name in [ItemFacts]: "type", "summary", "status", "fields:f1", "dates:d1", "places:p1", "links:k1". */
        val part: String,
        /** May sit beside another short one. */
        val short: Boolean,
    )

    /**
     * What matters next (the soonest date still to come, the status, a place), then the other details in the order they are
     * held, then links. [today] is "YYYY-MM-DD"; a link the item already shows ([itemLink]) isn't shown twice.
     */
    public fun entries(
        facts: ItemFacts,
        today: String,
        itemLink: String? = null,
    ): List<Entry> {
        val now = ItemFacts.When.moment(today)?.let { ItemFacts.When.day(it, last = false) } ?: Int.MIN_VALUE
        val next =
            facts.dates
                .filter { it.role != null && it.role in ItemDates.ROLES && (it.date.days?.last ?: Int.MIN_VALUE) >= now }
                .minByOrNull { it.date.days?.first ?: Int.MAX_VALUE }
        val place = facts.places.firstOrNull { it.role != ItemFacts.PlaceRole.TAKEN }
        val out = mutableListOf<Entry>()
        if (next != null) out += Entry("dates:${next.id}", short = next.date.end == null)
        if (facts.status != null) out += Entry("status", short = true)
        if (place != null) out += Entry("places:${place.id}", short = false)
        facts.type?.let { out += Entry("type", short = it.length <= SHORT_VALUE) }
        facts.summary?.let { out += Entry("summary", short = false) }
        out += facts.fields.map { Entry("fields:${it.id}", short = isShort(it)) }
        out += facts.dates.filter { it.id != next?.id }.map { Entry("dates:${it.id}", short = it.date.end == null) }
        out += facts.places.filter { it.id != place?.id }.map { Entry("places:${it.id}", short = false) }
        out += facts.links.filter { it.url != itemLink }.map { Entry("links:${it.id}", short = false) }
        return out
    }

    private fun isShort(field: ItemFacts.Field): Boolean {
        if (field.label.length > SHORT_LABEL) return false
        return when (val value = field.value) {
            is ItemFacts.Value.Text -> value.text.length <= SHORT_VALUE
            is ItemFacts.Value.Choice -> value.text.length <= SHORT_VALUE
            is ItemFacts.Value.Number, is ItemFacts.Value.Money, is ItemFacts.Value.Flag -> true
            is ItemFacts.Value.Date -> value.date.end == null
            is ItemFacts.Value.Link, is ItemFacts.Value.Place, null -> false
        }
    }

    /** [entries] as rows: two short neighbours share one where [columns] is 2. */
    public fun rows(
        entries: List<Entry>,
        columns: Int,
    ): List<List<Entry>> {
        val rows = mutableListOf<List<Entry>>()
        var index = 0
        while (index < entries.size) {
            val pair = columns > 1 && entries[index].short && entries.getOrNull(index + 1)?.short == true
            rows += entries.subList(index, index + if (pair) 2 else 1)
            index += if (pair) 2 else 1
        }
        return rows
    }

    /** The kind a typed value looks like: link, flag, number, money, date or text. The person can change it. */
    public fun guess(
        text: String,
        yes: String,
        no: String,
    ): String {
        val clean = text.trim()
        return when {
            ItemFacts.host(clean) != null -> "link"
            clean.equals(yes, ignoreCase = true) || clean.equals(no, ignoreCase = true) -> "flag"
            NUMBER.matches(clean) -> "number"
            MONEY.matches(clean) -> "money"
            clean.length == DATE_LENGTH && ItemFacts.When.moment(clean) != null -> "date"
            else -> "text"
        }
    }

    private const val DATE_LENGTH = 10
    private val NUMBER = Regex("-?[0-9]{1,15}([.,][0-9]{1,6})?")
    private val MONEY = Regex("(\\p{Sc} ?[0-9][0-9.,]*)|([0-9][0-9.,]* ?\\p{Sc})")
}
