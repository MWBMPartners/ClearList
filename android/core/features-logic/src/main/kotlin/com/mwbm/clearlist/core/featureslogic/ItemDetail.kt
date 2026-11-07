package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.model.ItemUnit
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max

/** Item Details' rules (iOS `ItemDetailSheet`, ViewsItemDetailSheet.swift): the stepper, the pickers, price, notes, name. */
public object ItemDetail {
    /** A unit picker entry: the stored unit and what the picker shows. */
    public data class UnitOption(
        val tag: String,
        val label: String,
    )

    /**
     * Unit picker entries (iOS `unitOptions(current:)`, :629-635): every unit the app knows, plus the item's own unit
     * first when it is one the app doesn't list (synced from the web, or remembered from a receipt), so the picker
     * always has an entry for what's stored. An empty unit reads "None".
     */
    public fun unitOptions(current: String): List<UnitOption> {
        val known = ItemUnit.entries.map { UnitOption(it.raw, it.displayName) }
        if (known.any { it.tag == current }) return known
        return listOf(UnitOption(current, current.ifEmpty { "None" })) + known
    }

    /** One step of the stepper (iOS `quantityStep`, :609-614): half a kilogram, pound or litre, else one. */
    public fun quantityStep(unit: String): Double =
        when (ItemUnit.fromRaw(unit)) {
            ItemUnit.KG, ItemUnit.LB, ItemUnit.L -> 0.5
            else -> 1.0
        }

    /** Minus (iOS :394-397): one step less, never below nothing, to the hundredth. */
    public fun decreased(
        quantity: Double,
        unit: String,
    ): Double = hundredths(max(0.0, quantity - quantityStep(unit)))

    /** Plus (iOS :416-419): one step more, to the hundredth. */
    public fun increased(
        quantity: Double,
        unit: String,
    ): Double = hundredths(quantity + quantityStep(unit))

    /** Minus is greyed and does nothing at nothing (iOS `.disabled(item.quantity <= 0)`). */
    public fun canDecrease(quantity: Double): Boolean = quantity > 0

    /** Swift's `(value * 100).rounded() / 100`: half away from zero. A value too large to scale is left as it is. */
    private fun hundredths(value: Double): Double {
        val scaled = value * 100
        if (!scaled.isFinite()) return value
        return awayFromZero(scaled) / 100
    }

    /** Swift's `rounded()` (`.toNearestOrAwayFromZero`). */
    private fun awayFromZero(value: Double): Double = if (value >= 0) floor(value + 0.5) else -floor(-value + 0.5)

    /**
     * The price field as the sheet opens (iOS `onAppear`, :172-178): two decimals with the locale's decimal separator
     * ("4,50" where a comma is used), so it matches what the decimal pad types; empty for no price or none at all.
     */
    public fun priceText(
        price: Double?,
        locale: Locale = Locale.getDefault(),
    ): String {
        if (price == null || !(price > 0)) return ""
        val separator = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        return String.format(Locale.ROOT, "%.2f", price).replace('.', separator)
    }

    /** What a change of the price field stores. */
    public sealed interface PriceEdit {
        /** The field was emptied: no price. */
        public data object Clear : PriceEdit

        public data class Set(
            val price: Double,
        ) : PriceEdit
    }

    /**
     * A change of the price field (iOS `onChange(of: priceString)`, :480-487): blank clears the price, a number of zero
     * or more ([CurrencyFormat.parseInput]) sets it; anything else (half typed, negative) leaves it as it was (null).
     */
    public fun priceEdit(
        text: String,
        locale: Locale = Locale.getDefault(),
    ): PriceEdit? {
        if (text.isBlank()) return PriceEdit.Clear
        val price = CurrencyFormat.parseInput(text, locale) ?: return null
        return if (price >= 0) PriceEdit.Set(price) else null
    }

    /** The notes field (iOS :541-544): emptied, the item has no notes. */
    public fun notes(text: String): String? = text.ifEmpty { null }

    /**
     * The name an emoji is remembered for (iOS `chosenEmojiBinding`, :50): the name as typed, trimmed, else the name
     * the sheet opened with, else the stored one.
     */
    public fun emojiName(
        current: String,
        original: String?,
    ): String = current.trim().ifEmpty { original ?: current }

    /**
     * A cleared name is never kept (iOS `restoreEmptiedName`, :620-624): on closing, the name the sheet opened with
     * when the field was left blank; null when the name stands.
     */
    public fun restoredName(
        current: String,
        original: String?,
    ): String? = original?.takeIf { current.trim().isEmpty() }

    /**
     * "N days" for the average gap between purchases (iOS `purchaseIntervalText`, :637-643); null unless it rounds to
     * a usable number of days (a stored NaN or huge value must never reach an integer conversion).
     */
    public fun purchaseIntervalText(days: Double?): String? {
        if (days == null || !days.isFinite() || days <= 0) return null
        val rounded = awayFromZero(days)
        if (rounded < 1 || rounded > 36_500) return null
        val whole = rounded.toInt()
        return "$whole day${if (whole == 1) "" else "s"}"
    }

    /**
     * The Due switch (iOS `dueRow`'s Toggle, ViewsItemDetailSheet.swift:298-327): on keeps the date the item has, else
     * 6 pm today, or tomorrow once that's passed (iOS `defaultDue`); off, no due date.
     */
    public fun dueToggled(
        on: Boolean,
        due: Instant?,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant? = if (on) due ?: EventText.defaultDue(now, zone) else null

    /** "Due by"'s date picked: that day, at the time of day the item was due. */
    public fun dueOn(
        due: Instant,
        date: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant =
        due
            .atZone(zone)
            .toLocalDateTime()
            .with(date)
            .atZone(zone)
            .toInstant()

    /** "Due by"'s time picked: that hour and minute on the day it was due, on the minute, as a date picker sets it. */
    public fun dueAt(
        due: Instant,
        hour: Int,
        minute: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant =
        due
            .atZone(zone)
            .toLocalDate()
            .atTime(LocalTime.of(hour, minute))
            .atZone(zone)
            .toInstant()

    /** The date "Due by" shows ("30 Oct 2026", "Oct 30, 2026"): the locale's medium date, as iOS's compact date picker writes it. */
    public fun dueDateText(
        due: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String =
        DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(locale)
            .withZone(zone)
            .format(due)

    /** The time "Due by" shows ("09:00", "9:00 AM"): the locale's short time, on the device's clock ([DueText.time]). */
    public fun dueTimeText(
        due: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String = DueText.time(due, zone, locale, use24Hour)

    /**
     * Info's dates (iOS `formatted(date: .abbreviated, time: .shortened)`, :559-561): the medium date and the short
     * time with the hour in its default digits, joined by "at" as Apple's English formats do ("28 Oct 2026 at 8:46",
     * "Oct 28, 2026 at 8:46 AM"). The app's words are English, as the iOS app's are.
     */
    public fun infoDate(
        at: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val date =
            DateTimeFormatter
                .ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(locale)
                .withZone(zone)
                .format(at)
        val timePattern =
            DateTimeFormatterBuilder
                .getLocalizedDateTimePattern(null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale)
                .replace("HH", "H")
                .replace("hh", "h")
        val time = DateTimeFormatter.ofPattern(timePattern, locale).withZone(zone).format(at)
        return "$date at $time"
    }
}

/** An item's photo as iOS stores it (`receiptUploadJPEG(maxDimension: 1600, maxBytes: 1_048_576)`, UtilitiesExtensions.swift:100-158). */
public object ItemPhoto {
    public const val MAX_DIMENSION: Int = 1600
    public const val MAX_BYTES: Int = 1_048_576

    /** The size to draw a [width] × [height] image at: its longest side at most [MAX_DIMENSION], rounded, at least 1 × 1. */
    public fun targetSize(
        width: Int,
        height: Int,
        maxDimension: Int = MAX_DIMENSION,
    ): Pair<Int, Int> {
        val longest = max(width, height)
        if (longest <= maxDimension) return width to height
        val scale = maxDimension.toDouble() / longest
        return max(1, Math.round(width * scale).toInt()) to max(1, Math.round(height * scale).toInt())
    }

    /**
     * The JPEG qualities to try, in order, until one fits [MAX_BYTES] (iOS `compressedJPEG(maxBytes:initialQuality:)`:
     * from 0.85 down by 0.1 while above 0.1, then 0.1 whatever its size), as Android's whole percentages.
     */
    public val qualities: List<Int> =
        buildList {
            var quality = 0.85
            while (quality > 0.1) {
                add(Math.round(quality * 100).toInt())
                quality -= 0.1
            }
            add(10)
        }
}
