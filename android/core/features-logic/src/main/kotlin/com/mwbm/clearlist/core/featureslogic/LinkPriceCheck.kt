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

    /**
     * What the item's baseline becomes when its link goes from [old] to [new] (§2.4 rule 2, §2.6): cleared by any change of
     * link (a different one, none), kept when the link is the same (iOS `baselineAfterLinkChange`, UtilitiesLinkPrice.swift:71).
     */
    public fun baselineAfterLinkChange(
        old: String?,
        new: String?,
        existing: LinkPriceBaseline?,
    ): LinkPriceBaseline? = if (old == new) existing else null

    /**
     * The Link section's save once its preview has loaded (§2.4 rule 2): only for a link this section committed
     * ([committedLink] == [link]), never for one merely on view, so opening Item Details writes nothing (iOS
     * `toSaveAfterCommit`, UtilitiesLinkPrice.swift:78).
     */
    public fun toSaveAfterCommit(
        committedLink: String?,
        amountMinor: Long?,
        currency: String?,
        link: String,
        fetchedAt: Instant?,
        now: Instant,
        existing: LinkPriceBaseline?,
        itemLink: String?,
        isEditable: Boolean,
    ): LinkPriceBaseline? {
        if (committedLink != link) return null
        return toSave(amountMinor, currency, link, fetchedAt, now, existing, itemLink, isEditable)
    }

    /** What a late preview changes: a new [name] and/or a [baseline] to save; both null when there is nothing to write. */
    public data class LateEdits(
        val name: String?,
        val baseline: LinkPriceBaseline?,
    )

    /**
     * The add bar's late task (§2.4 rule 1): a preview that came after the 3 s wait may rename the item (while it is still
     * named after the host) and save its price, **independently**: a rename the person made (so no late name) no longer ends
     * the task. The caller writes both in one save and pushes once (iOS `lateEdits`, UtilitiesLinkPrice.swift:90).
     */
    public fun lateEdits(
        current: String,
        host: String,
        itemLink: String?,
        link: String,
        title: String?,
        amountMinor: Long?,
        currency: String?,
        fetchedAt: Instant?,
        now: Instant,
        existing: LinkPriceBaseline?,
        isEditable: Boolean,
    ): LateEdits =
        LateEdits(
            LinkItemNaming.lateName(current, host, itemLink, link, title),
            toSave(amountMinor, currency, link, fetchedAt, now, existing, itemLink, isEditable),
        )
}
