package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.LinkPriceBaseline
import java.time.Duration
import java.time.Instant

/**
 * Check Price Now's comparison: the price a check found against the item's starting price (holiday plan M9e,
 * docs/plans/designs/M9e-link-price-check.md §4.3; iOS `LinkPriceCheck`, UtilitiesLinkPrice.swift). Pure.
 */
public object LinkPriceCheck {
    /** What a check found, against the baseline that applies to the item's link (iOS `LinkPriceCheck.Comparison`). */
    public sealed interface Comparison {
        /** Cheaper by [by] minor units than [was]. */
        public data class Lower(
            val by: Long,
            val was: LinkPriceBaseline,
        ) : Comparison

        /** Dearer by [by] minor units than [was]. */
        public data class Higher(
            val by: Long,
            val was: LinkPriceBaseline,
        ) : Comparison

        public data class Same(
            val was: LinkPriceBaseline,
        ) : Comparison

        /** A price, and no baseline that applies: an editable item saves it as its starting price (§4.3). */
        public data object FirstPrice : Comparison

        /** A price in another currency than [was]'s: shown, never compared or converted, and the baseline is kept (P5). */
        public data class OtherCurrency(
            val was: LinkPriceBaseline,
        ) : Comparison

        /** The page had no price; [was] is the baseline that applies, shown with it, if any. */
        public data class NoPrice(
            val was: LinkPriceBaseline?,
        ) : Comparison
    }

    /**
     * [currentMinor] in [currentCurrency] (a validated preview's price; either null means the page had none) against
     * [baseline], which counts only when it applies to [link]: a stale one, or any baseline on an item without a link, is
     * treated as none (§2.5). iOS takes the preview's `Price?`; this module can't see `core/network`, so the amount and code.
     */
    public fun compare(
        baseline: LinkPriceBaseline?,
        link: String?,
        currentMinor: Long?,
        currentCurrency: String?,
    ): Comparison {
        val was = baseline?.takeIf { it.appliesTo(link) }
        if (currentMinor == null || currentCurrency == null) return Comparison.NoPrice(was)
        if (was == null) return Comparison.FirstPrice
        if (currentCurrency != was.currency) return Comparison.OtherCurrency(was)
        return when {
            currentMinor < was.amountMinor -> Comparison.Lower(was.amountMinor - currentMinor, was)
            currentMinor > was.amountMinor -> Comparison.Higher(currentMinor - was.amountMinor, was)
            else -> Comparison.Same(was)
        }
    }
}

/**
 * When a starting price is written (M9e §2.4; iOS `LinkPriceRules`, UtilitiesLinkPrice.swift): the add bar's preview, the
 * Link section's load after a commit, and a check that finds a first price all go through [toSave], so no passive view
 * and no viewer ever writes one.
 */
public object LinkPriceRules {
    /** A preview counts as read "when added" only within this of its fetch: `LinkPreviewCache.FRESH_FOR` (a test pins them equal). */
    public val FRESH_FOR: Duration = Duration.ofDays(7)

    /**
     * The baseline to write for [link] from a preview's price ([amountMinor] in [currency]) fetched at [fetchedAt], or null:
     * null when the item isn't editable ([isEditable], so never for a viewer or a read-only sheet), the page had no price,
     * there was no fetch or it's older than [FRESH_FOR] at [now], the item's link ([itemLink]) is no longer [link], or
     * [existing] already applies to [link] (iOS `toSave(price:link:fetchedAt:now:existing:itemLink:isEditable:)`).
     */
    public fun toSave(
        amountMinor: Long?,
        currency: String?,
        link: String,
        fetchedAt: Instant?,
        now: Instant,
        existing: LinkPriceBaseline?,
        itemLink: String?,
        isEditable: Boolean,
    ): LinkPriceBaseline? {
        if (!isEditable || itemLink != link || existing?.appliesTo(link) == true) return null
        if (fetchedAt == null || Duration.between(fetchedAt, now) >= FRESH_FOR) return null
        return LinkPriceBaseline.from(amountMinor, currency, link, fetchedAt)
    }
}
