package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.LinkPriceCheck.Comparison
import com.mwbm.clearlist.core.featureslogic.LinkPriceRules
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.network.LinkPreview
import com.mwbm.clearlist.core.sync.SyncedItemFields
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reads iOS's link price (ios/Clearlist/UtilitiesLinkPrice.swift, ServicesLinkPreviewService.swift,
 * ServicesSharedListItemMerge.swift and ServicesSupabaseManager.swift, in this repository) and checks Android's against it
 * (holiday plan M9e, docs/plans/designs/M9e-link-price-check.md): the bounds and the key, the freshness and the cooldown, the
 * comparison's and the check's cases, and the wire columns. A change there fails this test until Android follows it. Runs on
 * the JDK only (`JvmTests.buildOnly`).
 */
class IosLinkPriceSourcesTest {
    private fun swift(name: String): String {
        val directory =
            System.getProperty("clearlist.iosSources")?.let(::File)
                ?: fail("clearlist.iosSources isn't set (core/data/build.gradle.kts sets it)")
        return File(directory, name).readText()
    }

    private val price by lazy { swift("UtilitiesLinkPrice.swift") }
    private val previews by lazy { swift("ServicesLinkPreviewService.swift") }
    private val merge by lazy { swift("ServicesSharedListItemMerge.swift") }

    /** [source] from [start] to the first [end] after it: a pin scoped to one declaration. */
    private fun body(
        source: String,
        start: String,
        end: String,
    ): String {
        assertTrue(start in source, start)
        return source.substringAfter(start).substringBefore(end)
    }

    /** The names of the `case`s in [body], in order. */
    private fun cases(body: String): List<String> =
        body.lines().map(String::trim).filter { it.startsWith("case ") }.map { line ->
            line.removePrefix("case ").takeWhile { it.isLetterOrDigit() }
        }

    @Test
    fun `the bounds and the key are iOS's`() {
        assertTrue("static let linkPriceKeyLength = ${ServerBounds.LINK_PRICE_KEY_LENGTH}" in merge)
        assertTrue("static let maxAmountMinor: Int64 = 9_999_999_999" in previews)
        assertEquals(9_999_999_999L, LinkPriceBaseline.MAX_AMOUNT_MINOR)
        assertEquals(LinkPreview.MAX_AMOUNT_MINOR, LinkPriceBaseline.MAX_AMOUNT_MINOR)
        // The key is the preview cache's key cut short.
        assertTrue(
            "String(LinkPreviewCache.key(link).prefix(ServerBounds.linkPriceKeyLength))" in
                body(price, "static func key(_ link: String) -> String {", "}"),
        )
        // The bound: the amount's range, three capitals, the time within epochSeconds' range, 16 of 0-9a-f.
        val bound = body(merge, "static func linkPrice(minor: Int64?, currency: String?, at: Date?, key: String?)", "\n    }\n")
        assertTrue("(1...LinkPreview.maxAmountMinor).contains(minor)" in bound)
        assertTrue("currency.unicodeScalars.count == 3" in bound)
        assertTrue("currency.unicodeScalars.allSatisfy({ (\"A\"...\"Z\").contains(\$0) })" in bound)
        assertTrue("let seconds = epochSeconds(at), Double(seconds) == at.timeIntervalSince1970.rounded(.down)" in bound)
        assertTrue("key.unicodeScalars.count == linkPriceKeyLength" in bound)
        assertTrue("(\"0\"...\"9\").contains(\$0) || (\"a\"...\"f\").contains(\$0)" in bound)
    }

    @Test
    fun `the rules, the cooldown and the cases follow iOS`() {
        // A baseline is saved from a fetch within the preview cache's 7 days.
        assertTrue("static let freshFor: TimeInterval = 7 * 24 * 60 * 60" in previews)
        assertEquals(7L * 24 * 60 * 60, LinkPriceRules.FRESH_FOR.seconds)
        assertTrue("now.timeIntervalSince(fetchedAt) < LinkPreviewCache.freshFor" in body(price, "enum LinkPriceRules {", "\n}\n"))
        // A page answer starts the 60 s cooldown; nothing else does.
        assertTrue("static let cooldown: TimeInterval = ${LinkPriceCheckRecord.COOLDOWN.seconds}" in previews)
        assertTrue("case .preview, .unavailable: startsCooldown = true" in previews)
        // The comparison's cases and the check's, one for one and in order.
        val baseline = LinkPriceBaseline(1, "GBP", Instant.EPOCH, "0f115db062b7c0dd")
        assertEquals(
            cases(body(price, "enum Comparison: Equatable, Sendable {", "\n    }\n")).map { it.replaceFirstChar(Char::uppercaseChar) },
            listOf(
                Comparison.Lower(1, baseline),
                Comparison.Higher(1, baseline),
                Comparison.Same(baseline),
                Comparison.FirstPrice,
                Comparison.OtherCurrency(baseline),
                Comparison.NoPrice(null),
            ).map { it.javaClass.simpleName },
        )
        val at = Instant.EPOCH
        assertEquals(
            cases(body(previews, "enum LinkPriceFetch: Equatable, Sendable {", "\n}\n")).map { it.replaceFirstChar(Char::uppercaseChar) },
            listOf(
                LinkPriceFetch.Preview(LinkPreview("Kettle"), at),
                LinkPriceFetch.RateLimited(at),
                LinkPriceFetch.CoolingDown(at),
                LinkPriceFetch.Unavailable,
                LinkPriceFetch.Offline,
                LinkPriceFetch.SignedOut,
            ).map { it.javaClass.simpleName },
        )
    }

    @Test
    fun `the wire columns are iOS's`() {
        // Every optional item column, in order: the four link price columns last.
        val optional =
            body(merge, "static let optionalColumns = [", "]\n")
                .lines()
                .joinToString("\n") { it.substringBefore("//") }
                .split('"')
                .filterIndexed { index, _ -> index % 2 == 1 }
        assertEquals(optional, SyncedItemFields.OPTIONAL_COLUMNS)
        val columns = listOf("link_price_minor", "link_price_currency", "link_price_at", "link_price_key")
        assertEquals(columns, optional.takeLast(4))
        // A remote row's keys.
        val remote = body(swift("ServicesSupabaseManager.swift"), "struct RemoteListItem: Decodable {", "\n}\n")
        val keys =
            remote
                .lines()
                .map(
                    String::trim,
                ).filter { it.startsWith("case linkPrice") }
                .map { it.substringAfter('"').substringBefore('"') }
        assertEquals(columns, keys)
    }
}
