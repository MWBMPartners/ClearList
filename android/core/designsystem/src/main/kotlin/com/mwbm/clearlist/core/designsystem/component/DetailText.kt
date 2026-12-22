package com.mwbm.clearlist.core.designsystem.component

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.featureslogic.ItemDetailsLayout
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Currency
import java.util.Locale

// The words and formats an item's details are shown with (ARCHITECTURE A12): money as money, a date with how far off it is.

/** The mark on a value the person didn't set: never by colour alone. */
public fun detailMark(basis: ItemFacts.Basis?): Int? =
    when (basis) {
        ItemFacts.Basis.YOU -> null
        ItemFacts.Basis.PRINTED, ItemFacts.Basis.CHECKED -> R.string.details_mark_read
        ItemFacts.Basis.SEEN -> R.string.details_mark_seen
        ItemFacts.Basis.GUESSED, null -> R.string.details_mark_guess
    }

public fun detailStatus(status: ItemFacts.Status): Int =
    when (status) {
        ItemFacts.Status.SAVED -> R.string.details_status_saved
        ItemFacts.Status.TODO -> R.string.details_status_todo
        ItemFacts.Status.CONFIRMED -> R.string.details_status_confirmed
        ItemFacts.Status.DONE -> R.string.details_status_done
        ItemFacts.Status.CANCELLED -> R.string.details_status_cancelled
    }

public fun detailRole(role: ItemFacts.DateRole?): Int =
    when (role) {
        ItemFacts.DateRole.STARTS -> R.string.details_role_starts
        ItemFacts.DateRole.ENDS -> R.string.details_role_ends
        ItemFacts.DateRole.BOOK_BY -> R.string.details_role_book_by
        ItemFacts.DateRole.CANCEL_BY -> R.string.details_role_cancel_by
        ItemFacts.DateRole.EXPIRES -> R.string.details_role_expires
        ItemFacts.DateRole.DELIVERY -> R.string.details_role_delivery
        ItemFacts.DateRole.RENEWS -> R.string.details_role_renews
        ItemFacts.DateRole.SERVICE_DUE -> R.string.details_role_service_due
        ItemFacts.DateRole.ISSUED -> R.string.details_role_issued
        ItemFacts.DateRole.MADE -> R.string.details_role_made
        ItemFacts.DateRole.PAST -> R.string.details_role_past
        ItemFacts.DateRole.UNKNOWN, null -> R.string.details_role_date
    }

/** A date's role and day as a reminder says them: "Expires 3 Mar 2027". */
public fun dateReminderWords(
    context: Context,
    role: String,
    day: String,
): String {
    val kind = ItemFacts.DateRole.entries.firstOrNull { it.raw == role }
    val locale = context.resources.configuration.locales[0]
    val date = ItemFacts.When(day).first?.let { momentText(it, locale) } ?: day
    return "${context.getString(detailRole(kind))} $date"
}

/** What a date is for, in plain words; null when its name says it all. */
public fun detailMeaning(role: ItemFacts.DateRole?): Int? =
    when (role) {
        ItemFacts.DateRole.BOOK_BY -> R.string.details_means_book_by
        ItemFacts.DateRole.CANCEL_BY -> R.string.details_means_cancel_by
        ItemFacts.DateRole.EXPIRES -> R.string.details_means_expires
        ItemFacts.DateRole.DELIVERY -> R.string.details_means_delivery
        ItemFacts.DateRole.RENEWS -> R.string.details_means_renews
        ItemFacts.DateRole.SERVICE_DUE -> R.string.details_means_service_due
        ItemFacts.DateRole.ISSUED -> R.string.details_means_issued
        ItemFacts.DateRole.MADE -> R.string.details_means_made
        ItemFacts.DateRole.STARTS, ItemFacts.DateRole.ENDS, ItemFacts.DateRole.PAST, ItemFacts.DateRole.UNKNOWN, null -> null
    }

private fun moneyText(
    minor: Long,
    currency: String,
    locale: Locale,
): String {
    val digits = MinorUnits.exponent(currency)
    val amount = BigDecimal.valueOf(minor).movePointLeft(digits)
    val known = runCatching { Currency.getInstance(currency) }.getOrNull() ?: return "${amount.toPlainString()} $currency"
    return NumberFormat
        .getCurrencyInstance(locale)
        .apply {
            this.currency = known
            minimumFractionDigits = digits
            maximumFractionDigits = digits
        }.format(amount)
}

// The iPhone only swaps the decimal mark, so a year reads "1999" (UtilitiesItemDetailText.swift:182).
private fun numberText(
    number: String,
    locale: Locale,
): String = number.replace('.', DecimalFormatSymbols.getInstance(locale).decimalSeparator)

/** As exact as it was written: a time, a day, a day with no year, a month or a year. */
private fun momentText(
    moment: ItemFacts.Moment,
    locale: Locale,
): String {
    val year = moment.year
    val month = moment.month
    val day = moment.day
    val minute = moment.minute

    fun pattern(skeleton: String) = DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    return when {
        month == null -> year?.toString().orEmpty()
        day == null -> pattern("MMMMy").format(LocalDate.of(year ?: LEAP_YEAR, month, 1))
        year == null -> {
            val at = minute ?: 0
            pattern(if (minute == null) "dMMMM" else "dMMMMjm")
                .format(LocalDateTime.of(LEAP_YEAR, month, day, at / MINUTES, at % MINUTES))
        }
        minute == null -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(LocalDate.of(year, month, day))
        else ->
            DateTimeFormatter
                .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale)
                .format(LocalDateTime.of(year, month, day, minute / MINUTES, minute % MINUTES))
    }
}

private const val LEAP_YEAR = 2000
private const val MINUTES = 60

@Composable
public fun detailDate(
    date: ItemFacts.When,
    locale: Locale,
): String {
    val shown = ItemFacts.shown(date) ?: return date.start
    val start = momentText(shown.start, locale)
    val range = shown.end?.let { stringResource(R.string.details_range, start, momentText(it, locale)) } ?: start
    return listOfNotNull(range, shown.repeats?.let { repeatingText(it) }, shown.zone).joinToString(" · ")
}

/** "Every week", "Every 3 months" (iOS `ItemDetailText.repeating`). */
@Composable
private fun repeatingText(repeats: ItemFacts.Repeats): String {
    val (one, many) =
        when (repeats.unit) {
            "day" -> R.string.details_every_day to R.string.details_every_days
            "week" -> R.string.details_every_week to R.string.details_every_weeks
            "month" -> R.string.details_every_month to R.string.details_every_months
            else -> R.string.details_every_year to R.string.details_every_years
        }
    return if (repeats.every == 1) stringResource(one) else stringResource(many, repeats.every)
}

/** "In 3 days", for a date whose day is known; one that [expires] says so once it has passed. */
@Composable
public fun detailHowFar(
    date: ItemFacts.When,
    today: LocalDate,
    expires: Boolean = false,
): String? {
    val first = date.first ?: return null
    val year = first.year ?: return null
    val month = first.month ?: return null
    val day = first.day ?: return null
    val days = ChronoUnit.DAYS.between(today, LocalDate.of(year, month, day)).toInt()
    return when {
        days == 0 -> stringResource(R.string.details_today)
        days == 1 -> stringResource(R.string.details_tomorrow)
        days == -1 -> stringResource(if (expires) R.string.details_expired_yesterday else R.string.details_yesterday)
        days > 0 -> pluralStringResource(R.plurals.details_in_days, days, days)
        expires -> pluralStringResource(R.plurals.details_expired_days_ago, -days, -days)
        else -> pluralStringResource(R.plurals.details_days_ago, -days, -days)
    }
}

/** A field's value as words; one of another version shows its own. */
@Composable
public fun detailValue(
    field: ItemFacts.Field,
    locale: Locale,
): String =
    when (val value = field.value) {
        is ItemFacts.Value.Text -> value.text
        is ItemFacts.Value.Choice -> value.text
        is ItemFacts.Value.Place -> value.text
        is ItemFacts.Value.Number -> listOfNotNull(numberText(value.number, locale), value.unit).joinToString(" ")
        is ItemFacts.Value.Money -> {
            val amount = moneyText(value.minor, value.currency, locale)
            value.per?.let { stringResource(R.string.details_per, amount, it) } ?: amount
        }
        is ItemFacts.Value.Flag -> stringResource(if (value.flag) R.string.details_yes else R.string.details_no)
        is ItemFacts.Value.Date -> detailDate(value.date, locale)
        is ItemFacts.Value.Link -> ItemFacts.host(value.url) ?: value.url
        null -> field.said.orEmpty()
    }

/** An amount on offer for the field [label], as its accessibility words. */
@Composable
internal fun detailValue(
    label: String,
    price: ItemFacts.Value.Money,
    locale: Locale,
): String {
    val amount = moneyText(price.minor, price.currency, locale)
    return "$label, ${price.per?.let { stringResource(R.string.details_per, amount, it) } ?: amount}"
}

/** A date, with its second reading when it has one: "3 April 2027 or 4 March 2027". */
@Composable
private fun detailReadings(
    date: ItemFacts.When,
    other: ItemFacts.When?,
    locale: Locale,
): String {
    val first = detailDate(date, locale)
    return other?.let { stringResource(R.string.details_date_or, first, detailDate(it, locale)) } ?: first
}

/** One part of an item's details as words. */
public data class DetailWords(
    val part: String,
    val label: String,
    val value: String,
    /** How well it is known, when the person didn't set it. */
    val mark: Int? = null,
)

/** Everything [facts] holds, in words, for a proposal to be read before it is accepted. */
@Composable
public fun detailWords(
    facts: ItemFacts,
    locale: Locale,
): List<DetailWords> {
    val words = mutableListOf<DetailWords>()
    facts.type?.let { words += DetailWords("type", stringResource(R.string.details_type), it) }
    facts.summary?.let { words += DetailWords("summary", stringResource(R.string.details_summary), it) }
    facts.look?.let { words += DetailWords("look", stringResource(R.string.details_look), it.raw) }
    if (facts.concepts.isNotEmpty()) {
        words += DetailWords("concepts", stringResource(R.string.details_concepts), facts.concepts.joinToString(", "))
    }
    facts.status?.let {
        words +=
            DetailWords("status", stringResource(R.string.details_status), stringResource(detailStatus(it.value)), detailMark(it.basis))
    }
    for (field in facts.fields) {
        val date = field.value as? ItemFacts.Value.Date
        val value = date?.let { detailReadings(it.date, ItemFacts.other(field), locale) } ?: detailValue(field, locale)
        val mark = if (ItemFacts.isDoubtful(field)) R.string.details_check_weekday else detailMark(field.basis)
        words += DetailWords("fields:${field.id}", field.label, value, mark)
    }
    for (date in facts.dates) {
        val mark = if (ItemFacts.isDoubtful(date)) R.string.details_check_weekday else detailMark(date.basis)
        words +=
            DetailWords(
                "dates:${date.id}",
                stringResource(detailRole(date.role)),
                detailReadings(date.date, ItemFacts.other(date), locale),
                mark,
            )
    }
    for (place in facts.places) {
        words +=
            DetailWords(
                "places:${place.id}",
                stringResource(R.string.details_place),
                listOfNotNull(place.name, place.address).joinToString(", "),
                detailMark(place.basis),
            )
    }
    // The whole address, so the person sees where it goes before keeping it.
    for (link in facts.links) words += DetailWords("links:${link.id}", stringResource(R.string.details_link), link.url)
    return words
}

/** How this person writes: what [ItemDetailsLayout.guessKind] reads a typed value with (iOS `ItemDetailText.writing`). */
public fun detailWriting(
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
        dateOrder =
            if (order.startsWith("y")) {
                "ymd"
            } else if (order.indexOf('d') < order.indexOf('M')) {
                "dmy"
            } else {
                "mdy"
            },
        months = months,
        joins = listOf("de", "of", "the"),
        yes = listOf("yes", yes),
        no = listOf("no", no),
        notUnits = listOf("st", "nd", "rd", "th", "am", "pm"),
    )
}

private val CODES =
    listOf(
        "GBP",
        "USD",
        "EUR",
        "JPY",
        "CHF",
        "CAD",
        "AUD",
        "NZD",
        "CNY",
        "INR",
        "SEK",
        "NOK",
        "DKK",
        "PLN",
        "ZAR",
        "BRL",
        "MXN",
        "HKD",
        "SGD",
        "KRW",
        "AED",
        "THB",
        "TRY",
    )

private val BARE_SYMBOLS =
    mapOf(
        "GBP" to "£",
        "USD" to "$",
        "EUR" to "€",
        "JPY" to "¥",
        "CNY" to "¥",
        "INR" to "₹",
        "KRW" to "₩",
        "CAD" to "$",
        "AUD" to "$",
        "NZD" to "$",
        "HKD" to "$",
        "SGD" to "$",
        "MXN" to "$",
    )
