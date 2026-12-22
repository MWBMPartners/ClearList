package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ListItem
import java.math.BigDecimal
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The app's own names for the places it already has for a detail. */
public data class BuiltInNames(
    val price: String = "",
    val link: String = "",
    val notes: String = "",
    val due: String = "",
    val place: String = "",
)

/** The places this item has of its own for a detail, with what is in each (A12; iOS `ListItem.detailBuiltIns`). */
public fun ListItem.detailBuiltIns(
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
public fun ListItem.holding(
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
        slot == ItemDetailsLayout.Slot.LINK &&
            value is ItemFacts.Value.Link &&
            value.url.startsWith("https://") &&
            ItemFacts.host(value.url) != null -> copy(link = value.url)
        slot == ItemDetailsLayout.Slot.NOTES && value is ItemFacts.Value.Text -> copy(notes = value.text)
        else -> null
    }
