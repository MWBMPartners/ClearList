package com.mwbm.clearlist.core.model

import java.security.MessageDigest
import java.time.Instant

/**
 * The price an item's page had when its link was added or first checked (holiday plan M9e, docs/plans/designs/
 * M9e-link-price-check.md §2.1; iOS `LinkPriceBaseline`, UtilitiesLinkPrice.swift): integer minor units in an ISO 4217
 * code, read at [at], for the link whose [key] it carries. Synced as the four `list_items.link_price_*` columns, one group
 * (20261107200100). It counts only for the link whose key is [key] ([appliesTo]); for any other link it's stale and
 * ignored everywhere, and the next write replaces it (§2.5). A rename never touches it: it's keyed on the link, never the
 * name (§2.6).
 *
 * Make one through [bounded] or [from], which hold the server's CHECKs (`ServerBounds.linkPrice` is [bounded]).
 */
public data class LinkPriceBaseline(
    /** 1…[MAX_AMOUNT_MINOR] (`list_items_link_price_range`). */
    val amountMinor: Long,
    /** Three ASCII capitals (`list_items_link_price_currency_format`). */
    val currency: String,
    /** When the price was read, in whole seconds. */
    val at: Instant,
    /** [key] of the link it was read for (`list_items_link_price_key_format`). */
    val key: String,
) {
    /** True only for a link whose key is this one's; never for null (§2.5). */
    public fun appliesTo(link: String?): Boolean = link != null && key == key(link)

    public companion object {
        /** `list_items_link_price_key_format`: exactly 16 lowercase hex digits (iOS `ServerBounds.linkPriceKeyLength`). */
        public const val KEY_LENGTH: Int = 16

        /**
         * `list_items_link_price_range`: the preview's bound (`LinkPreview.MAX_AMOUNT_MINOR`, iOS `LinkPreview.maxAmountMinor`),
         * which is `ServerBounds.MAX_AMOUNT` in minor units.
         */
        public const val MAX_AMOUNT_MINOR: Long = 9_999_999_999L

        /** `ServerBounds.LATEST_EPOCH_SECOND`, 9999-12-31T23:59:59Z (`core/model` can't see `core/common`; a test pins them equal). */
        public const val LATEST_EPOCH_SECOND: Long = 253_402_300_799L

        private const val HEX = "0123456789abcdef"

        /**
         * The first [KEY_LENGTH] lowercase hex digits of SHA-256 of the link's UTF-8, as stored: the preview cache's key
         * (`LinkPreviewCache.key`) cut short. Hex by hand, so no locale's digits.
         */
        public fun key(link: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(link.toByteArray(Charsets.UTF_8))
            return buildString(KEY_LENGTH) {
                for (index in 0 until KEY_LENGTH / 2) {
                    val byte = digest[index].toInt()
                    append(HEX[(byte shr 4) and 0xF])
                    append(HEX[byte and 0xF])
                }
            }
        }

        /**
         * All four within the server's CHECKs, else null: never part of one (§2.2). [minor] in 1…[MAX_AMOUNT_MINOR];
         * [currency] exactly three ASCII capitals, never uppercased (it only comes from a validated preview or the server);
         * [at] cut to whole seconds, null before 1970 or after [LATEST_EPOCH_SECOND]; [key] exactly [KEY_LENGTH] of `0-9a-f`.
         * Checked character by character, with no regex, so the JDK and ART agree.
         */
        public fun bounded(
            minor: Long?,
            currency: String?,
            at: Instant?,
            key: String?,
        ): LinkPriceBaseline? {
            if (minor == null || currency == null || at == null || key == null) return null
            if (minor !in 1..MAX_AMOUNT_MINOR) return null
            // Three ASCII capitals are three UTF-16 units; a surrogate pair or a non-ASCII letter fails here.
            if (currency.length != 3 || !currency.all { it in 'A'..'Z' }) return null
            if (at.epochSecond !in 0..LATEST_EPOCH_SECOND) return null
            if (key.length != KEY_LENGTH || !key.all { it in '0'..'9' || it in 'a'..'f' }) return null
            return LinkPriceBaseline(minor, currency, Instant.ofEpochSecond(at.epochSecond), key)
        }

        /**
         * The baseline for [link] from a validated preview's price, read at [fetchedAt] (cut to whole seconds); null without
         * a price. iOS takes the preview's `Price`; `core/model` can't see `core/network`, so this takes its amount and code.
         */
        public fun from(
            amountMinor: Long?,
            currency: String?,
            link: String,
            fetchedAt: Instant,
        ): LinkPriceBaseline? {
            if (amountMinor == null || currency == null) return null
            return bounded(amountMinor, currency, fetchedAt, key(link))
        }
    }
}
