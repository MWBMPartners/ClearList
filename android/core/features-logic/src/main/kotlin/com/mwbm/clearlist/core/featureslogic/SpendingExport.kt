package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The Export sheet's three files (iOS `ExportSheet`'s option cards, ViewsExportSheet.swift:35-52, and
 * `ExportService`): each card's file name and what it holds, from [CsvExport].
 */
public enum class SpendingExport(
    public val fileName: String,
) {
    /** "All Receipts": every line of every receipt, with its receipt's date, store, payment, shopper, card and points. */
    ALL_RECEIPTS(CsvExport.RECEIPTS_FILE),

    /** "Monthly Summary": one row per month. */
    MONTHLY_SUMMARY(CsvExport.SUMMARY_FILE),

    /** "Item Prices": every line's unit price, day and store. */
    ITEM_PRICES(CsvExport.PRICES_FILE),
    ;

    /** The file's text, Excel's byte-order mark first, for [receipts] (newest first) from [ExportDays.bounds]. */
    public fun csv(
        receipts: List<Receipt>,
        cards: List<LoyaltyCard>,
        members: List<HouseholdMember>,
        calendar: AnalyticsCalendar,
        monthLabel: (Instant) -> String,
    ): String =
        when (this) {
            ALL_RECEIPTS -> CsvExport.allReceipts(receipts, cards, members, calendar.zone)
            MONTHLY_SUMMARY -> CsvExport.summary(receipts, calendar, monthLabel = monthLabel)
            ITEM_PRICES -> CsvExport.itemPrices(receipts, calendar.zone)
        }

    public companion object {
        /** Its MIME type, for the share sheet (iOS shares the file's URL, typed by its extension). */
        public const val MIME_TYPE: String = "text/csv"
    }
}

/**
 * The Export sheet's date range (iOS `startDate` and `endDate`): the days the two pickers show, from a year ago to
 * today as it opens, and each day whole whatever time of day iOS's pickers hold ([CsvExport.dayRange]).
 */
public data class ExportDays(
    val start: LocalDate,
    val end: LocalDate,
) {
    /** From the start of [start] to the start of the day after [end] in [zone]: the receipts dated in between. */
    public fun bounds(zone: ZoneId): Pair<Instant, Instant> =
        CsvExport.dayRange(start.atStartOfDay(zone).toInstant(), end.atStartOfDay(zone).toInstant(), zone)

    public companion object {
        /** iOS `Calendar.current.date(byAdding: .year, value: -1, to: .now)` … `.now`: 29 February goes to the 28th. */
        public fun lastYear(today: LocalDate): ExportDays = ExportDays(today.minusYears(1), today)
    }
}
