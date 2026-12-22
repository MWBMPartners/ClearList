package com.mwbm.clearlist.core.featureslogic

/** What a person chose to see on one list; it only changes what is shown (iOS `ListDetailChoice`). */
public data class ListDetailChoice(
    /** Names of the details on each row. */
    val rows: List<String> = emptyList(),
    /** [ListDetails.STATUS], [ListDetails.DATE] or [ListDetails.FIELD] + a name; null is the list's own order. */
    val sort: String? = null,
    val descending: Boolean = false,
) {
    val isDefault: Boolean get() = rows.isEmpty() && sort == null && !descending
}

/** Show only the items whose [by] (as in [ListDetailChoice.sort]) is [key]. */
public data class ListDetailFilter(
    val by: String,
    val key: String,
)

/** Sorting and filtering a list's rows by their details (iOS `ListDetails`, UtilitiesListDetails.swift). */
public object ListDetails {
    public const val STATUS: String = "status"
    public const val DATE: String = "date"
    public const val FIELD: String = "field:"

    /** What a value is, for the screen to put into words. */
    public sealed interface Value {
        public data class Status(
            val status: ItemFacts.Status,
        ) : Value

        public data object NoDate : Value

        public data object ComingUp : Value

        public data object Passed : Value

        public data class Field(
            val field: ItemFacts.Field,
        ) : Value
    }

    public data class Keyed(
        val key: String,
        val value: Value,
    )

    /** A sorted run's heading. */
    public sealed interface Title {
        public data class Status(
            val status: ItemFacts.Status,
        ) : Title

        public data object ByDate : Title

        public data object NoDate : Title

        public data class Field(
            val name: String,
            val unit: String?,
            val per: String?,
        ) : Title

        public data class Without(
            val name: String,
        ) : Title
    }

    public data class Run(
        val title: Title,
        /** Places in the list given, in order. */
        val items: List<Int>,
    )

    /** The value [item] is filtered by; [today] is a [CivilDate] day. */
    public fun value(
        item: ItemFacts,
        by: String,
        today: Int,
    ): Keyed? =
        when (by) {
            STATUS -> {
                val status = item.status?.value ?: ItemFacts.Status.SAVED
                Keyed(status.raw, Value.Status(status))
            }
            DATE -> {
                val days =
                    item.dates
                        .filter { it.role != null && it.role != ItemFacts.DateRole.UNKNOWN }
                        .mapNotNull { it.date.days }
                when {
                    days.isEmpty() -> Keyed("none", Value.NoDate)
                    days.any { it.last >= today } -> Keyed("coming", Value.ComingUp)
                    else -> Keyed("passed", Value.Passed)
                }
            }
            else -> {
                val name = ItemFacts.plain(by.removePrefix(FIELD))
                item.fields
                    .firstOrNull { ItemFacts.plain(it.label) == name }
                    ?.let { field -> ItemFacts.sortKey(field)?.let { Keyed(it, Value.Field(field)) } }
            }
        }

    /** Every value of one detail among the items, in order. */
    public fun values(
        items: List<ItemFacts>,
        by: String,
        today: Int,
    ): List<Keyed> =
        items
            .mapNotNull { value(it, by, today) }
            .distinctBy { it.key }
            .sortedWith(compareBy(codePointOrder) { it.key })

    public fun matches(
        item: ItemFacts,
        filter: ListDetailFilter,
        today: Int,
    ): Boolean = value(item, filter.by, today)?.key == filter.key

    /** The items by one detail: different units or currencies each in their own run, and those without it last. */
    public fun runs(
        items: List<ItemFacts>,
        sort: String,
        descending: Boolean,
    ): List<Run> =
        when (sort) {
            STATUS ->
                ItemFacts.Status.entries
                    .let { if (descending) it.reversed() else it }
                    .mapNotNull { status ->
                        val some = items.indices.filter { (items[it].status?.value ?: ItemFacts.Status.SAVED) == status }
                        if (some.isEmpty()) null else Run(Title.Status(status), some)
                    }
            DATE -> {
                val keys = items.map { it.sortKey(ItemFacts.SortBy.Date) }
                val order = compareBy<Int, String>(codePointOrder) { keys[it].orEmpty() }
                val dated = items.indices.filter { keys[it] != null }.sortedWith(if (descending) order.reversed() else order)
                val without = items.indices.filter { keys[it] == null }
                listOfNotNull(
                    Run(Title.ByDate, dated).takeIf { dated.isNotEmpty() },
                    Run(Title.NoDate, without).takeIf { without.isNotEmpty() },
                )
            }
            else -> {
                val name = sort.removePrefix(FIELD)
                ItemDetailsLayout.order(items, name, descending).map { run ->
                    val title = if (run.kind == null) Title.Without(name) else Title.Field(name, run.unit, run.per)
                    Run(title, run.items)
                }
            }
        }
}
