package com.mwbm.clearlist.feature.itemdetail

import android.content.res.Resources
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.data.LinkPriceFetch
import com.mwbm.clearlist.core.featureslogic.LinkPriceCheck
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.network.LinkPreview
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.ceil

/**
 * Every string the price block shows, built away from the composables so they're unit-tested (iOS `LinkPriceText`,
 * UtilitiesLinkPrice.swift:128-230; holiday plan M9e §5.3, §5.4, §6). The words are `strings.xml`'s (`item_link_price_*`),
 * amounts are [MinorUnits.text], dates the device's locale and zone, times the app's ([TripText.time], as the weather
 * strip's "Updated 14:05"); the tests pin en-GB.
 */
internal object LinkPriceText {
    /** The arrow that repeats a result's meaning; the words carry it, so it is decorative (iOS `Mark`). */
    enum class Mark { DOWN, UP }

    /** A result as the block shows it: a first line, an optional second, an optional arrow on the second (iOS `Lines`). */
    data class Lines(
        val first: String,
        val second: String?,
        val mark: Mark?,
    ) {
        /** The lines read aloud as sentences; [announcement] adds when the page was checked (iOS `spoken`). */
        val spoken: String get() = sentences(listOfNotNull(first, second))
    }

    /**
     * [parts] read as sentences, joined with ". ": a part that already ends with a full stop ("No price found on the page.")
     * doesn't get a second one before the next (iOS `sentences`).
     */
    fun sentences(parts: List<String>): String =
        parts
            .mapIndexed { index, part -> if (index < parts.lastIndex && part.endsWith(".")) part.dropLast(1) else part }
            .joinToString(". ")

    /**
     * What TalkBack announces when a check finds a page (§5.7): the result's whole text, "Checked at" included, as the
     * result node's content description in a polite live region (iOS `announcement`, which VoiceOver posts).
     */
    fun announcement(
        lines: Lines,
        checkedAt: String,
    ): String = sentences(listOfNotNull(lines.first, lines.second, checkedAt))

    /** "3 Oct 2026": iOS `Date.FormatStyle(date: .abbreviated, time: .omitted)`. */
    fun date(
        at: Instant,
        locale: Locale,
        zone: ZoneId,
    ): String =
        DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(locale)
            .withZone(zone)
            .format(at)

    /**
     * "14:05": the app's times ([TripText.time], 12 or 24 hour from the locale or [use24Hour], the device's choice), as iOS
     * `LinkPriceText.time` is `TripText.time`.
     */
    fun time(
        at: Instant,
        locale: Locale,
        zone: ZoneId,
        use24Hour: Boolean? = null,
    ): String = TripText.time(at, zone, locale, use24Hour)

    /** `Price when added: £239.00 on 3 Oct 2026` (iOS `baselineLine`). */
    fun baselineLine(
        resources: Resources,
        was: LinkPriceBaseline,
        locale: Locale,
        zone: ZoneId,
    ): String =
        resources.getString(
            R.string.item_link_price_when_added,
            MinorUnits.text(was.amountMinor, was.currency, locale),
            date(was.at, locale, zone),
        )

    /** `Checked at 14:05` (iOS `checkedAt`). */
    fun checkedAt(
        resources: Resources,
        at: Instant,
        locale: Locale,
        zone: ZoneId,
        use24Hour: Boolean? = null,
    ): String = resources.getString(R.string.item_link_price_checked_at, time(at, locale, zone, use24Hour))

    /**
     * The two lines of a price that was found (iOS `lines`). [startingPriceSaved] is true for the presentation in which the
     * check saved the price as the starting one: its result then reads as the saved sentence, not as "same".
     */
    fun lines(
        resources: Resources,
        comparison: LinkPriceCheck.Comparison,
        current: LinkPreview.Price?,
        isEditable: Boolean,
        startingPriceSaved: Boolean,
        locale: Locale,
        zone: ZoneId,
    ): Lines {
        fun money(
            minor: Long,
            code: String,
        ) = MinorUnits.text(minor, code, locale)
        val now = current?.let { resources.getString(R.string.item_link_price_now, money(it.amountMinor, it.currency)) }.orEmpty()
        return when (comparison) {
            is LinkPriceCheck.Comparison.Lower ->
                Lines(now, resources.getString(R.string.item_link_price_lower, money(comparison.by, comparison.was.currency)), Mark.DOWN)
            is LinkPriceCheck.Comparison.Higher ->
                Lines(now, resources.getString(R.string.item_link_price_higher, money(comparison.by, comparison.was.currency)), Mark.UP)
            is LinkPriceCheck.Comparison.Same ->
                Lines(
                    now,
                    resources.getString(if (startingPriceSaved) R.string.item_link_price_saved else R.string.item_link_price_same),
                    null,
                )
            LinkPriceCheck.Comparison.FirstPrice ->
                Lines(
                    now,
                    resources.getString(if (isEditable) R.string.item_link_price_saved else R.string.item_link_price_no_baseline),
                    null,
                )
            is LinkPriceCheck.Comparison.OtherCurrency ->
                Lines(now, resources.getString(R.string.item_link_price_other_currency, comparison.was.currency), null)
            is LinkPriceCheck.Comparison.NoPrice ->
                Lines(
                    resources.getString(R.string.item_link_price_none),
                    comparison.was?.let {
                        resources.getString(R.string.item_link_price_was, money(it.amountMinor, it.currency), date(it.at, locale, zone))
                    },
                    null,
                )
        }
    }

    /** The one line of a check that got no preview (§5.4); null for a preview. [now] is when the answer came (iOS `failure`). */
    fun failure(
        resources: Resources,
        fetch: LinkPriceFetch,
        now: Instant,
    ): String? =
        when (fetch) {
            LinkPriceFetch.Unavailable -> resources.getString(R.string.item_link_price_failed)
            LinkPriceFetch.Offline -> resources.getString(R.string.item_link_price_offline)
            is LinkPriceFetch.RateLimited -> resources.getString(R.string.item_link_price_rate_limited, minutes(fetch.until, now))
            is LinkPriceFetch.Preview, is LinkPriceFetch.CoolingDown, LinkPriceFetch.SignedOut -> null
        }

    /** Whole minutes left, rounded up, at least 1 (iOS `minutes(until:from:)`). */
    fun minutes(
        until: Instant,
        from: Instant,
    ): Int = maxOf(1, ceil(Duration.between(from, until).toMillis() / MILLIS_PER_MINUTE).toInt())

    private const val MILLIS_PER_MINUTE = 60_000.0
}
