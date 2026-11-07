package com.mwbm.clearlist.core.common

import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/** How a quantity reads beside an item (iOS `QuantityFormat`, `UtilitiesAppGroup.swift`). */
public object QuantityFormat {
    /** "" for the default single item, otherwise e.g. "2 kg" or "0.5 L" (up to 2 decimals). */
    public fun text(
        quantity: Double,
        unit: String,
        locale: Locale = Locale.getDefault(),
    ): String = if (quantity == 1.0 && unit == "each") "" else "${number(quantity, locale)} $unit"

    /** Locale-aware number with at most two fraction digits; never throws on huge or non-finite values. */
    public fun number(
        quantity: Double,
        locale: Locale = Locale.getDefault(),
    ): String =
        NumberFormat
            .getNumberInstance(locale)
            .apply {
                minimumFractionDigits = 0
                maximumFractionDigits = 2
                roundingMode = RoundingMode.HALF_EVEN
            }.format(asWritten(quantity))
}
