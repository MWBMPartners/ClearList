package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.MinorUnits
import java.math.BigDecimal

/** Signs that several currencies are written with. */
private val SHARED_SIGNS =
    listOf(
        "$" to listOf("USD", "CAD", "AUD", "NZD", "HKD", "SGD", "MXN"),
        "¥" to listOf("JPY", "CNY"),
        "￥" to listOf("JPY", "CNY"),
        "kr" to listOf("SEK", "NOK", "DKK", "ISK"),
        "Rs" to listOf("INR", "PKR", "LKR", "NPR"),
        "₨" to listOf("INR", "PKR", "LKR", "NPR"),
        "£" to listOf("GBP", "EGP", "LBP", "SDG", "SYP"),
    )

private val NOT_IN_A_SIGN = Regex("[^\\p{L}\\p{Sc}]+")
private const val MOST_DIGITS = 15

/**
 * The amounts a price of unsettled currency can be (§19.1, `amount`): in each currency its sign can mean, the person's
 * [own] first when it is one; with no sign, in their own. A currency that can't hold the amount ("8.40" in yen) isn't offered. iOS
 * `ItemDetailText.currencyOffers`.
 */
public fun currencyOffers(
    field: ItemFacts.Field,
    own: String,
): List<ItemFacts.Value.Money> {
    val text = (field.value as? ItemFacts.Value.Text)?.text ?: return emptyList()
    val amount = (field.extra["amount"] as? RecipeJson.Str)?.value?.takeIf { ItemFacts.isDecimal(it) } ?: return emptyList()
    val number = amount.toBigDecimalOrNull() ?: return emptyList()
    val parts = text.split(" / ")
    val per = parts.last().takeIf { parts.size > 1 }
    val words = parts.first().split(NOT_IN_A_SIGN).filter { it.isNotEmpty() }
    val meant = linkedSetOf<String>()
    for ((sign, currencies) in SHARED_SIGNS) {
        val found = words.any { if (sign.first().isLetter()) it == sign else sign in it }
        if (found) meant += currencies
    }
    val codes = if (words.isEmpty()) listOf(own) else meant.sortedBy { it != own }
    return codes.mapNotNull { code ->
        val scaled: BigDecimal = number.movePointRight(MinorUnits.exponent(code))
        if (scaled.stripTrailingZeros().scale() > 0 || scaled.precision() - scaled.scale() > MOST_DIGITS) {
            null
        } else {
            ItemFacts.Value.Money(scaled.toLong(), code, per)
        }
    }
}
