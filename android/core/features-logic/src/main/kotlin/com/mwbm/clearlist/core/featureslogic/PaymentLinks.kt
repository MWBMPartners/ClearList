package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemes
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import java.math.BigInteger

// Payment links (holiday plan M8, docs/plans/designs/M8-balances.md §2.11): a payee's own Monzo, PayPal or Revolut handle,
// normalised from whatever was typed or pasted, and the link that opens the provider with the amount where it can carry
// one. Links are built only from the three fixed https prefixes, so no other host can ever be produced. ClearList never
// handles the money. A port of iOS's UtilitiesPaymentLinks.swift that checks the rules character by character (no regex).

/** A payment provider; [raw] is the `clearlist_profiles.pay_<provider>` column suffix (iOS `PaymentProvider`, :14-58). */
public enum class PaymentProvider(
    public val raw: String,
    /** The provider's name, as text only (never a logo); iOS `name`. */
    public val displayName: String,
    /** The only host a link for this provider can have. */
    public val domain: String,
    /** The handle rule, as the server's CHECK (`20261107170000_balances.sql`) writes it; [isValid] checks it. */
    public val rule: String,
) {
    MONZO("monzo", "Monzo", "monzo.me", "^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$"),
    PAYPAL("paypal", "PayPal", "paypal.me", "^[a-z0-9]{1,20}$"),
    REVOLUT("revolut", "Revolut", "revolut.me", "^[a-z0-9]{3,32}$"),
    ;

    /** Whether [handle] follows [rule] (lowercase ASCII only), checked character by character. */
    public fun isValid(handle: String): Boolean {
        if (!handle.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return false
        return when (this) {
            MONZO ->
                handle.length in 2..ServerBounds.PAYMENT_HANDLE_LENGTH && handle.first() != '-' && handle.last() != '-'
            PAYPAL -> handle.length in 1..20 && '-' !in handle
            REVOLUT -> handle.length in 3..32 && '-' !in handle
        }
    }

    /** Whether a link to pay an amount in [currency] is offered: Monzo only for pounds. */
    public fun isOffered(currency: String): Boolean = this != MONZO || currency == "GBP"

    /** Whether the link carries the amount (Revolut's doesn't: "Copy Amount"). */
    public val carriesAmount: Boolean get() = this != REVOLUT

    public companion object {
        /** The provider stored as [raw], or null. */
        public fun fromRaw(raw: String?): PaymentProvider? = entries.firstOrNull { it.raw == raw }
    }
}

/** iOS `PaymentLinks` (UtilitiesPaymentLinks.swift:60-126). */
public object PaymentLinks {
    /** What a typed or pasted handle becomes. */
    public sealed interface Normalised {
        /** Nothing typed: clear the handle (send `null`). */
        public data object Cleared : Normalised

        public data class Handle(
            val handle: String,
        ) : Normalised

        /** Not this provider's handle: show the rule, send nothing. */
        public data object Invalid : Normalised
    }

    /**
     * The handle in [input] (§2.11): trimmed, lowercased, without a scheme, `www.`, the provider's own address, leading `@`s
     * or anything after `/`, `?` or `#`; another site's address is invalid.
     *
     * Each step works on Swift's `Character`s ([graphemes]), as iOS's String does, so a `/` with a mark on it ("/́") is no
     * separator on either platform.
     */
    public fun normalise(
        provider: PaymentProvider,
        input: String,
    ): Normalised {
        val trimmed = SwiftText.trimmed(input)
        if (trimmed.isEmpty()) return Normalised.Cleared
        var text = SwiftText.lowercased(trimmed).graphemes()
        for (scheme in listOf("https://", "http://")) {
            if (text.hasPrefix(scheme)) {
                text = text.drop(scheme.length)
                break
            }
        }
        if (text.hasPrefix("www.")) text = text.drop(4)
        val addresses =
            listOf(provider.domain + "/") + if (provider == PaymentProvider.PAYPAL) listOf("paypal.com/paypalme/") else emptyList()
        val address = addresses.firstOrNull { text.hasPrefix(it) }
        if (address != null) {
            text = text.drop(address.length)
        } else {
            val slash = text.indexOf("/")
            if (slash >= 0 && "." in text.subList(0, slash)) return Normalised.Invalid
        }
        while (text.firstOrNull() == "@") text = text.drop(1)
        val end = text.indexOfFirst { it == "/" || it == "?" || it == "#" }
        if (end >= 0) text = text.subList(0, end)
        val handle = text.joinToString("")
        return if (provider.isValid(handle)) Normalised.Handle(handle) else Normalised.Invalid
    }

    /** Whether the characters start with [prefix]'s (ASCII), each one whole. */
    private fun List<String>.hasPrefix(prefix: String): Boolean =
        size >= prefix.length && prefix.indices.all { this[it] == prefix[it].toString() }

    /**
     * [minor] as ASCII digits with "." before the ISO exponent's digits, no grouping and never the locale's marks: "23.40",
     * "1500", "12.345", "0.05".
     */
    public fun amountText(
        minor: Long,
        code: String,
    ): String {
        val exponent = MinorUnits.exponent(code)
        val sign = if (minor < 0) "-" else ""
        val magnitude = BigInteger.valueOf(minor).abs()
        if (exponent <= 0) return sign + magnitude.toString()
        val (whole, fraction) = magnitude.divideAndRemainder(BigInteger.TEN.pow(exponent)).let { it[0].toString() to it[1].toString() }
        return sign + whole + "." + "0".repeat(exponent - fraction.length) + fraction
    }

    /**
     * The link to pay [amountMinor] of [currency] to [handle]: `https://monzo.me/<h>/<amount>` (GBP only),
     * `https://paypal.me/<h>/<amount><CODE>`, `https://revolut.me/<h>` (no amount). Null for a handle that breaks the rule, an
     * amount below 1 where the link carries one, or a currency it isn't offered in. iOS returns a `URL`; this, its text.
     */
    public fun url(
        provider: PaymentProvider,
        handle: String,
        amountMinor: Long,
        currency: String,
    ): String? {
        if (!provider.isValid(handle) || !provider.isOffered(currency)) return null
        val prefix = "https://" + provider.domain + "/"
        return when (provider) {
            PaymentProvider.MONZO -> if (amountMinor >= 1) prefix + handle + "/" + amountText(amountMinor, currency) else null
            PaymentProvider.PAYPAL ->
                if (amountMinor >= 1 && currency.length == 3 && currency.all { it in 'A'..'Z' }) {
                    prefix + handle + "/" + amountText(amountMinor, currency) + currency
                } else {
                    null
                }
            PaymentProvider.REVOLUT -> prefix + handle
        }
    }

    /** The provider's domain, as the confirmation names it ("Open monzo.me?"). */
    public fun domain(provider: PaymentProvider): String = provider.domain
}
