package com.mwbm.clearlist.feature.analytics

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.ExportDays
import com.mwbm.clearlist.core.featureslogic.SpendingExport
import com.mwbm.clearlist.core.network.ErrorText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject

/** What the Export sheet shows. */
@Immutable
public data class ExportState(
    val days: ExportDays,
    /** "Preparing Export…" over the sheet (iOS `isExporting`): another export can't start. */
    val isExporting: Boolean = false,
    /** "Couldn't Export Spending": "Try again." after the file couldn't be written (iOS `ErrorText.tryAgain`), not the system's text. */
    val failure: String? = null,
    /** The file just written, for the share sheet; cleared once the share sheet has opened. */
    val exported: ExportedFile? = null,
)

/**
 * The Export sheet (iOS `ExportSheet`, ViewsExportSheet.swift) for one showing: the date range, a year ago to today
 * as it opens, and the three exports. An export reads the receipts dated in the range's days (with the loyalty cards
 * and household for All Receipts), writes the file [SpendingExport] makes into the app's cache ([ExportFiles]) and
 * hands it to the share sheet; one at a time. A file that can't be written says why.
 */
@HiltViewModel
public class ExportViewModel
    @Inject
    constructor(
        private val store: AnalyticsStore,
        private val files: ExportFiles,
        private val clock: Clock,
    ) : ViewModel() {
        /** The device's time zone and language: the pickers' days, the CSV dates and month names are in them. */
        internal var zone: () -> ZoneId = ZoneId::systemDefault
        internal var locale: () -> Locale = Locale::getDefault

        private val mutableState = MutableStateFlow(ExportState(ExportDays.lastYear(LocalDate.now(clock.withZone(zone())))))
        public val state: StateFlow<ExportState> = mutableState.asStateFlow()

        public fun setStartDay(day: LocalDate): Unit = mutableState.update { it.copy(days = it.days.copy(start = day)) }

        public fun setEndDay(day: LocalDate): Unit = mutableState.update { it.copy(days = it.days.copy(end = day)) }

        /** A card tapped (iOS `performExport`): nothing while another export is being prepared. */
        public fun export(kind: SpendingExport) {
            if (mutableState.value.isExporting) return
            mutableState.update { it.copy(isExporting = true) }
            val days = mutableState.value.days
            viewModelScope.launch {
                val zone = zone()
                val (from, to) = days.bounds(zone)
                val receipts = store.receiptsBetween(from, to)
                val cards = if (kind == SpendingExport.ALL_RECEIPTS) store.loyaltyCards().first() else emptyList()
                val members = if (kind == SpendingExport.ALL_RECEIPTS) store.householdMembers().first() else emptyList()
                val csv = kind.csv(receipts, cards, members, AnalyticsCalendar(zone), monthLabel(locale(), zone))
                try {
                    val file = files.write(kind.fileName, csv.toByteArray(Charsets.UTF_8), SpendingExport.MIME_TYPE)
                    mutableState.update { it.copy(isExporting = false, exported = file) }
                } catch (e: IOException) {
                    mutableState.update { it.copy(isExporting = false, failure = ErrorText.message(e, ErrorText.TRY_AGAIN)) }
                }
            }
        }

        /** The share sheet has opened with the file. */
        public fun exportShared(): Unit = mutableState.update { it.copy(exported = null) }

        /** "OK" on "Couldn't Export Spending". */
        public fun dismissFailure(): Unit = mutableState.update { it.copy(failure = null) }

        internal companion object {
            /**
             * The summary's month (iOS `.dateTime.year().month()`, the ICU skeleton `yMMM`): "Oct 2026" in British
             * English, with the device's own ICU data ("Sept" where Apple writes "Sep").
             */
            fun monthLabel(
                locale: Locale,
                zone: ZoneId,
            ): (Instant) -> String {
                val pattern =
                    android.text.format.DateFormat
                        .getBestDateTimePattern(locale, "yMMM")
                val format = java.text.SimpleDateFormat(pattern, locale).apply { timeZone = TimeZone.getTimeZone(zone) }
                return { format.format(Date.from(it)) }
            }
        }
    }
