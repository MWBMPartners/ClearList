package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemes
import com.mwbm.clearlist.core.common.MinorUnits
import java.net.URI
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS PaymentLinkTests (ClearlistTests/PaymentLinkTests.swift; holiday plan M8, docs/plans/designs/M8-balances.md
 * §2.11, §11.2): handles normalised from what's typed or pasted, links built only to the three providers' hosts, from
 * BalanceVectors.json's `paymentLinks`. Runs on ART too, whose text breaking (ICU) cuts the handle as the JDK's does.
 */
class PaymentLinkTest {
    private val file = BalanceVectorFile.shared

    private fun provider(raw: String): PaymentProvider = checkNotNull(PaymentProvider.fromRaw(raw)) { raw }

    private fun expected(handle: String?): PaymentLinks.Normalised =
        when (handle) {
            null -> PaymentLinks.Normalised.Cleared
            "invalid" -> PaymentLinks.Normalised.Invalid
            else -> PaymentLinks.Normalised.Handle(handle)
        }

    private val monzo = PaymentProvider.MONZO
    private val paypal = PaymentProvider.PAYPAL
    private val revolut = PaymentProvider.REVOLUT

    private fun handle(text: String): PaymentLinks.Normalised = PaymentLinks.Normalised.Handle(text)

    private val invalid = PaymentLinks.Normalised.Invalid

    /** iOS PaymentLinkTests.handlesNormaliseAndValidatePerProvider. */
    @Test
    fun `handles normalise and validate per provider`() {
        for (vector in file.normalise) {
            assertEquals(
                expected(vector.handle),
                PaymentLinks.normalise(provider(vector.provider), vector.input),
                "${vector.provider} ${vector.input}",
            )
        }
        assertEquals(listOf("monzo", "paypal", "revolut"), PaymentProvider.entries.map { it.raw })
        assertEquals(listOf("monzo.me", "paypal.me", "revolut.me"), PaymentProvider.entries.map { it.domain })
        assertEquals(
            listOf("^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$", "^[a-z0-9]{1,20}$", "^[a-z0-9]{3,32}$"),
            PaymentProvider.entries.map { it.rule },
        )
        val cases =
            listOf(
                Triple(monzo, "www.monzo.me/sam", handle("sam")),
                Triple(monzo, "HTTP://MONZO.ME/Sam", handle("sam")),
                Triple(monzo, "http://www.monzo.me/@@sam#pay", handle("sam")),
                Triple(monzo, "\n sam \t", handle("sam")),
                Triple(monzo, "   ", PaymentLinks.Normalised.Cleared),
                Triple(monzo, "monzo.me", invalid),
                Triple(monzo, "@", invalid),
                Triple(monzo, "sam-", invalid),
                Triple(monzo, "sa", handle("sa")),
                Triple(monzo, "a".repeat(40), handle("a".repeat(40))),
                Triple(monzo, "a".repeat(41), invalid),
                Triple(monzo, "paypal.me/sam", invalid),
                Triple(monzo, "sam/extra", handle("sam")),
                Triple(monzo, "sam?x=1", handle("sam")),
                // Another site's address, even with a ? or # before its dot, is refused before anything is cut.
                Triple(monzo, "sam#evil.example/x", invalid),
                Triple(paypal, "a?.b/sam", invalid),
                Triple(paypal, "paypal.me/johnsmith?locale.x=en_GB", handle("johnsmith")),
                Triple(paypal, "paypal.com/paypalme/johnsmith", handle("johnsmith")),
                Triple(paypal, "john-smith", invalid),
                Triple(paypal, "monzo.me/johnsmith", invalid),
                Triple(paypal, "a".repeat(20), handle("a".repeat(20))),
                Triple(revolut, "revolut.me/sam123", handle("sam123")),
                Triple(revolut, "sam", handle("sam")),
                Triple(revolut, "a".repeat(33), invalid),
                Triple(revolut, "śam", invalid),
            )
        for ((provider, input, normalised) in cases) {
            assertEquals(normalised, PaymentLinks.normalise(provider, input), "$provider $input")
        }
        // Every handle normalise returns is one the rule (and the server's CHECK) accepts.
        for ((provider, input, _) in cases) {
            val normalised = PaymentLinks.normalise(provider, input)
            if (normalised is PaymentLinks.Normalised.Handle) assertTrue(provider.isValid(normalised.handle))
        }
        assertFalse(monzo.isValid("Sam"))
        assertFalse(revolut.isValid("sám"))
        assertFalse(paypal.isValid(""))
        assertFalse(paypal.isValid("sam\n"))
    }

    /**
     * Android's own: iOS cuts and compares Swift `Character`s, so a separator with a mark or a joiner on it is no separator,
     * and Unicode's whitespace and case are Swift's. Each answer here is the one iOS's `normalise` gives (run on 13 November
     * 2026 with UtilitiesPaymentLinks.swift as it is).
     */
    @Test
    fun `handles cut at whole characters as on iOS`() {
        val cases =
            listOf(
                Triple(monzo, "sam/́x", invalid),
                Triple(monzo, "monzo.me/sam?́", invalid),
                Triple(monzo, "sam#́", invalid),
                Triple(monzo, "https://́sam", invalid),
                Triple(monzo, "@́sam", invalid),
                Triple(paypal, "paypal.me/́sam", invalid),
                Triple(monzo, "sam/‍x", invalid),
                Triple(monzo, "a.b/́", invalid),
                Triple(revolut, "sam\r\nx", invalid),
                // The Kelvin sign lowercases to an ASCII k; a capital sigma doesn't.
                Triple(monzo, "Kate", handle("kate")),
                Triple(monzo, "ΣAM", invalid),
                // Swift trims NEL and keeps U+001C (Kotlin's trim() does the opposite).
                Triple(monzo, "\u0085sam\u0085", handle("sam")),
                Triple(monzo, "\u001Csam", invalid),
                Triple(monzo, "WWW.Monzo.Me/Sam", handle("sam")),
            )
        for ((provider, input, normalised) in cases) {
            assertEquals(normalised, PaymentLinks.normalise(provider, input), "$provider ${input.map { it.code.toString(16) }}")
        }
        // The text breaking under it: a slash and its mark are one character, a slash alone is one.
        assertEquals(listOf("s", "a", "m", "/́", "x"), "sam/́x".graphemes())
        assertEquals(listOf("s", "/", "\r\n"), "s/\r\n".graphemes())
    }

    /** iOS PaymentLinkTests.urlsCarryTheAmountWhereSupported. */
    @Test
    fun `urls carry the amount where supported`() {
        for (vector in file.urls) {
            assertEquals(
                vector.url,
                PaymentLinks.url(provider(vector.provider), vector.handle, vector.amount, vector.currency),
                "${vector.provider} ${vector.amount} ${vector.currency}",
            )
        }
        assertEquals(listOf(true, true, false), PaymentProvider.entries.map { it.carriesAmount })
        assertEquals(listOf("Monzo", "PayPal", "Revolut"), PaymentProvider.entries.map { it.displayName })
        // Nothing to pay, a handle that breaks the rule, or a currency that isn't a code: no link.
        assertNull(PaymentLinks.url(monzo, "sam", 0, "GBP"))
        assertNull(PaymentLinks.url(paypal, "johnsmith", -5, "GBP"))
        assertNull(PaymentLinks.url(paypal, "johnsmith", 100, "gbp"))
        assertNull(PaymentLinks.url(paypal, "johnsmith", 100, "GB/"))
        assertNull(PaymentLinks.url(monzo, "Sam", 100, "GBP"))
        // Revolut links never carry the amount.
        assertEquals("https://revolut.me/sam123", PaymentLinks.url(revolut, "sam123", 0, "EUR"))
        assertEquals("paypal.me", PaymentLinks.domain(paypal))
    }

    /** iOS PaymentLinkTests.onlyAllowedHostsAreEverBuilt. */
    @Test
    fun `only allowed hosts are ever built`() {
        val hosts = setOf("monzo.me", "paypal.me", "revolut.me")
        val handles =
            (file.urls.map { it.handle } + file.normalise.map { it.input } + file.normalise.mapNotNull { it.handle }).toMutableSet()
        handles +=
            listOf(
                "evil.example",
                "sam@evil.example",
                "sam/../x",
                "sam?x=1",
                "%2F",
                "sam#x",
                "//evil.example",
                "sam:80",
                "a.b",
                "",
                "@sam",
                "sam\u0000",
                "..",
                "sam\\evil",
            )
        var built = 0
        for (provider in PaymentProvider.entries) {
            for (handle in handles) {
                for ((amount, currency) in listOf(2340L to "GBP", 1500L to "JPY", 12_345L to "KWD", 1L to "EUR", 1_000_000_000L to "USD")) {
                    val url = PaymentLinks.url(provider, handle, amount, currency) ?: continue
                    built += 1
                    val parts = URI(url)
                    assertEquals("https", parts.scheme)
                    assertTrue(parts.host in hosts, url)
                    assertEquals(provider.domain, parts.host)
                    assertTrue(parts.userInfo == null && parts.port == -1 && parts.query == null && parts.fragment == null, url)
                    assertTrue(parts.path.startsWith("/$handle"), url)
                    assertTrue(provider.isValid(handle))
                }
            }
        }
        assertTrue(built > 0)
    }

    /** iOS PaymentLinkTests.monzoOnlyForPounds. */
    @Test
    fun `monzo only for pounds`() {
        assertTrue(monzo.isOffered("GBP"))
        for (code in listOf("EUR", "USD", "JPY", "gbp")) {
            assertFalse(monzo.isOffered(code))
            assertNull(PaymentLinks.url(monzo, "sam", 2340, code))
        }
        for (provider in listOf(paypal, revolut)) {
            assertTrue(listOf("GBP", "EUR", "USD", "JPY").all(provider::isOffered))
        }
        assertEquals("https://monzo.me/sam/23.40", PaymentLinks.url(monzo, "sam", 2340, "GBP"))
    }

    /** iOS PaymentLinkTests.amountTextIgnoresTheLocale. */
    @Test
    fun `amount text ignores the locale`() {
        for (vector in file.amountTexts) {
            assertEquals(vector.text, PaymentLinks.amountText(vector.amount, vector.currency), "${vector.amount} ${vector.currency}")
        }
        assertEquals("10000000.00", PaymentLinks.amountText(1_000_000_000, "GBP"))
        assertEquals("1.2345", PaymentLinks.amountText(12_345, "CLF"))
        assertEquals("0.00", PaymentLinks.amountText(0, "GBP"))
        assertEquals("-0.05", PaymentLinks.amountText(-5, "GBP"))
        // What a German or French phone would show, and what the link carries.
        assertTrue("1.234,56" in MinorUnits.text(123_456, "EUR", Locale.forLanguageTag("de-DE")))
        assertEquals("1234.56", PaymentLinks.amountText(123_456, "EUR"))
        assertTrue(PaymentLinks.amountText(123_456, "EUR").all { it in '0'..'9' || it == '.' })
        // Android's own: every Long, the smallest included.
        assertEquals("-92233720368547758.08", PaymentLinks.amountText(Long.MIN_VALUE, "GBP"))
        assertEquals("9223372036854775807", PaymentLinks.amountText(Long.MAX_VALUE, "JPY"))
    }
}
