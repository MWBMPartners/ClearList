package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.LinkPriceCheck.Comparison
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val JOHN_LEWIS = "https://www.johnlewis.com/le-creuset-casserole/p123"

/**
 * The link price's model and rules (M9e §2, §4.3): ports of iOS `LinkPriceTests` (ClearlistTests/LinkPriceTests.swift), the
 * model and rules part. Runs on ART too (`:compat:device`), which pins SHA-256 and the hex there.
 */
class LinkPriceCheckTest {
    /** B of the design's vectors: GBP 239.00 for the John Lewis link, read at 2026-10-03T09:41:00Z. */
    private val at = Instant.parse("2026-10-03T09:41:00Z")
    private val b = LinkPriceBaseline(23_900, "GBP", at, "427696a74965f92b")

    /** iOS `LinkPriceTests.baselineKeyIsTheLinksHashPrefix` (the backend test pins the same three). */
    @Test
    fun `baseline key is the link's hash prefix`() {
        assertEquals("427696a74965f92b", LinkPriceBaseline.key(JOHN_LEWIS))
        assertEquals("895027d47b2066f6", LinkPriceBaseline.key("https://shop.example/p/1?colour=red"))
        assertEquals("0f115db062b7c0dd", LinkPriceBaseline.key("https://example.com/"))
        // The preview cache's file name cut short (LinkPreviewsTest pins the whole one), of the link's UTF-8 as stored.
        assertEquals(
            "0f115db062b7c0dd030b16878c99dea5c354b49dc37b38eb8846179c7783e9d7".take(16),
            LinkPriceBaseline.key("https://example.com/"),
        )
        assertEquals("b65dae36fa32fd0d", LinkPriceBaseline.key("https://example.com/café"))
        // The UI tests' stubbed link (iOS `UITestLinkPriceReplies.link`).
        assertEquals("05922d373dee18c4", LinkPriceBaseline.key("https://www.example.com/kettle"))
        // The link as stored, never normalised again: another spelling is another key.
        assertNotEquals(LinkPriceBaseline.key("https://Example.com/"), LinkPriceBaseline.key("https://example.com/"))
        assertEquals(b, LinkPriceBaseline.from(23_900, "GBP", JOHN_LEWIS, at))
        assertEquals(16, LinkPriceBaseline.KEY_LENGTH)
        assertEquals(LinkPriceBaseline.KEY_LENGTH, ServerBounds.LINK_PRICE_KEY_LENGTH)
        // It applies to its own link only, never to none or to a near miss.
        assertTrue(b.appliesTo(JOHN_LEWIS))
        assertFalse(b.appliesTo(null))
        assertFalse(b.appliesTo("$JOHN_LEWIS/"))
        assertFalse(b.appliesTo("https://www.johnlewis.com/le-creuset-casserole/P123"))
        assertFalse(b.copy(key = b.key.uppercase()).appliesTo(JOHN_LEWIS))
    }

    /** iOS `LinkPriceTests.priceComparisonVectors` (design §4.3: L the John Lewis link, B GBP 23900 for key(L)). */
    @Test
    fun `price comparison vectors`() {
        data class Vector(
            val baseline: LinkPriceBaseline?,
            val link: String?,
            val minor: Long?,
            val currency: String?,
            val result: Comparison,
        )
        val vectors =
            listOf(
                Vector(b, JOHN_LEWIS, 19_900, "GBP", Comparison.Lower(by = 4_000, was = b)),
                Vector(b, JOHN_LEWIS, 25_100, "GBP", Comparison.Higher(by = 1_200, was = b)),
                Vector(b, JOHN_LEWIS, 23_900, "GBP", Comparison.Same(was = b)),
                Vector(null, JOHN_LEWIS, 19_900, "GBP", Comparison.FirstPrice),
                // A stale key.
                Vector(b, "https://example.com/", 19_900, "GBP", Comparison.FirstPrice),
                // Shown, never compared; the baseline is kept.
                Vector(b, JOHN_LEWIS, 22_900, "EUR", Comparison.OtherCurrency(was = b)),
                Vector(b, JOHN_LEWIS, null, null, Comparison.NoPrice(was = b)),
                Vector(null, JOHN_LEWIS, null, null, Comparison.NoPrice(was = null)),
                // No link applies (the button isn't shown without one).
                Vector(b, null, 19_900, "GBP", Comparison.FirstPrice),
            )
        for (vector in vectors) {
            assertEquals(
                vector.result,
                LinkPriceCheck.compare(vector.baseline, vector.link, vector.minor, vector.currency),
                "$vector",
            )
        }
        // A price needs both its parts.
        assertEquals(Comparison.NoPrice(was = b), LinkPriceCheck.compare(b, JOHN_LEWIS, 19_900, null))
        assertEquals(Comparison.NoPrice(was = b), LinkPriceCheck.compare(b, JOHN_LEWIS, null, "GBP"))
        // By a single penny either way; the extremes don't overflow.
        assertEquals(Comparison.Lower(1, b), LinkPriceCheck.compare(b, JOHN_LEWIS, 23_899, "GBP"))
        assertEquals(Comparison.Higher(1, b), LinkPriceCheck.compare(b, JOHN_LEWIS, 23_901, "GBP"))
        val top = b.copy(amountMinor = LinkPriceBaseline.MAX_AMOUNT_MINOR)
        assertEquals(Comparison.Lower(LinkPriceBaseline.MAX_AMOUNT_MINOR - 1, top), LinkPriceCheck.compare(top, JOHN_LEWIS, 1, "GBP"))
        val bottom = b.copy(amountMinor = 1)
        assertEquals(
            Comparison.Higher(LinkPriceBaseline.MAX_AMOUNT_MINOR - 1, bottom),
            LinkPriceCheck.compare(bottom, JOHN_LEWIS, LinkPriceBaseline.MAX_AMOUNT_MINOR, "GBP"),
        )
    }

    /** iOS `LinkPriceTests.aStaleBaselineForAnotherLinkIsIgnored` (§2.5). */
    @Test
    fun `a stale baseline for another link is ignored`() {
        // An older app changed the link and left the baseline: its key is the old link's.
        val newLink = "https://shop.example/p/1?colour=red"
        assertFalse(b.appliesTo(newLink))
        assertEquals(Comparison.FirstPrice, LinkPriceCheck.compare(b, newLink, 19_900, "GBP"))
        assertEquals(Comparison.NoPrice(was = null), LinkPriceCheck.compare(b, newLink, null, null))
        assertEquals(Comparison.FirstPrice, LinkPriceCheck.compare(b, newLink, 22_900, "EUR"))
        // The next write replaces it; one that applies is never replaced.
        val fetched = at.plusSeconds(3_600)
        val replaced =
            LinkPriceRules.toSave(2_499, "GBP", newLink, fetched, fetched, existing = b, itemLink = newLink, isEditable = true)
        assertEquals(LinkPriceBaseline(2_499, "GBP", fetched, "895027d47b2066f6"), replaced)
        assertNull(
            LinkPriceRules.toSave(19_900, "GBP", JOHN_LEWIS, fetched, fetched, existing = b, itemLink = JOHN_LEWIS, isEditable = true),
        )
    }

    /** iOS `LinkPriceTests.boundsTakeAllFourOrNone` (§2.2): within the server's CHECKs, all four or none. */
    @Test
    fun `bounds take all four or none`() {
        fun bounded(
            minor: Long? = 23_900,
            currency: String? = "GBP",
            at: Instant? = this.at,
            key: String? = b.key,
        ) = LinkPriceBaseline.bounded(minor, currency, at, key)
        assertEquals(b, bounded())
        assertEquals(b, ServerBounds.linkPrice(23_900, "GBP", at, b.key))
        // Never part of one.
        assertNull(bounded(minor = null))
        assertNull(bounded(currency = null))
        assertNull(bounded(at = null))
        assertNull(bounded(key = null))
        assertNull(ServerBounds.linkPrice(null, null, null, null))
        // The amount: 1…9 999 999 999 minor units, the preview's bound (ServerBounds.MAX_AMOUNT in minor units).
        assertEquals(9_999_999_999L, LinkPriceBaseline.MAX_AMOUNT_MINOR)
        assertEquals(Math.round(ServerBounds.MAX_AMOUNT * 100), LinkPriceBaseline.MAX_AMOUNT_MINOR)
        assertNull(bounded(minor = 0))
        assertNull(bounded(minor = -1))
        assertEquals(1L, bounded(minor = 1)?.amountMinor)
        assertEquals(9_999_999_999L, bounded(minor = 9_999_999_999)?.amountMinor)
        assertNull(bounded(minor = 10_000_000_000))
        assertNull(bounded(minor = Long.MAX_VALUE))
        assertNull(bounded(minor = Long.MIN_VALUE))
        // The code: three ASCII capitals, never uppercased.
        for (code in listOf("gbp", "Gbp", "GB", "GBPX", "", "G1P", "GÉP", "ÄBC", " GB", "G𝐁P")) assertNull(bounded(currency = code), code)
        assertEquals("EUR", bounded(currency = "EUR")?.currency)
        assertEquals("JPY", bounded(minor = 1_500, currency = "JPY")?.currency)
        // The time: whole seconds, 1970…9999; outside them none, never clamped.
        assertEquals(at, bounded(at = at.plusMillis(999))?.at)
        assertEquals(Instant.EPOCH, bounded(at = Instant.EPOCH)?.at)
        assertNull(bounded(at = Instant.EPOCH.minusMillis(1)))
        assertEquals(ServerBounds.LATEST_EPOCH_SECOND, LinkPriceBaseline.LATEST_EPOCH_SECOND)
        val latest = Instant.ofEpochSecond(ServerBounds.LATEST_EPOCH_SECOND)
        assertEquals(latest, bounded(at = latest.plusMillis(999))?.at)
        assertNull(bounded(at = latest.plusSeconds(1)))
        assertNull(bounded(at = Instant.MAX))
        // The key: exactly 16 of 0-9a-f.
        for (key in listOf(b.key.take(15), b.key + "0", b.key.uppercase(), "427696a74965f92g", "427696a74965f92 ", "")) {
            assertNull(bounded(key = key), key)
        }
        // Idempotent.
        val cut = bounded(at = at.plusMillis(750))!!
        assertEquals(cut, LinkPriceBaseline.bounded(cut.amountMinor, cut.currency, cut.at, cut.key))
        // From a preview's price: the link's key, the fetch cut to whole seconds; none without a price.
        assertEquals(b, LinkPriceBaseline.from(23_900, "GBP", JOHN_LEWIS, at.plusMillis(400)))
        assertNull(LinkPriceBaseline.from(null, null, JOHN_LEWIS, at))
        assertNull(LinkPriceBaseline.from(23_900, null, JOHN_LEWIS, at))
        assertNull(LinkPriceBaseline.from(0, "GBP", JOHN_LEWIS, at))
    }

    /** iOS `LinkPriceTests.onlyAFreshPreviewSavesABaseline` (§2.4, P3). */
    @Test
    fun `only a fresh preview saves a baseline`() {
        val now = at.plusSeconds(3_600)

        fun toSave(
            minor: Long? = 23_900,
            currency: String? = "GBP",
            fetchedAt: Instant? = at,
            existing: LinkPriceBaseline? = null,
            itemLink: String? = JOHN_LEWIS,
            isEditable: Boolean = true,
        ) = LinkPriceRules.toSave(minor, currency, JOHN_LEWIS, fetchedAt, now, existing, itemLink, isEditable)
        assertEquals(b, toSave())
        // Read at the fetch, in whole seconds.
        assertEquals(b, toSave(fetchedAt = at.plusMillis(400)))
        assertEquals(Duration.ofDays(7), LinkPriceRules.FRESH_FOR)
        // Fresh for 7 days from the fetch, as the preview cache is; a months-old entry isn't the price "when added".
        assertEquals(
            LinkPriceBaseline(23_900, "GBP", now.minus(Duration.ofDays(7)).plusSeconds(1), b.key),
            toSave(fetchedAt = now.minus(Duration.ofDays(7)).plusSeconds(1)),
        )
        assertNull(toSave(fetchedAt = now.minus(Duration.ofDays(7))))
        assertNull(toSave(fetchedAt = now.minus(Duration.ofDays(90))))
        assertNull(toSave(fetchedAt = null))
        // Never for a viewer or a read-only sheet, without a price, for a link the item no longer has, or over one that applies.
        assertNull(toSave(isEditable = false))
        assertNull(toSave(minor = null, currency = null))
        assertNull(toSave(itemLink = "https://example.com/"))
        assertNull(toSave(itemLink = null))
        assertNull(toSave(existing = b.copy(amountMinor = 19_900)))
        // One that applies is kept whatever the page says now, even in another currency; a stale one is replaced.
        assertNull(toSave(minor = 22_900, currency = "EUR", existing = b.copy(amountMinor = 25_100)))
        assertEquals(b, toSave(existing = b.copy(key = LinkPriceBaseline.key("https://example.com/"))))
        // Only what the server accepts (a validated preview never has more).
        assertNull(toSave(minor = 0))
        assertNull(toSave(currency = "gbp"))
    }

    /** iOS `LinkPriceTests.copiesKeepTheBaselineWithTheLink` (§2.3): templates, archives, account copies and moved plans. */
    @Test
    fun `copies keep the baseline with the link`() {
        val item = ListItem(name = "Casserole", link = JOHN_LEWIS, linkPrice = b)
        for (copy in listOf(PermanentListCycle.copyOf(item), PermanentListCycle.copyOf(item.copy(isChecked = true), keepChecked = true))) {
            assertNotEquals(item.id, copy.id)
            assertEquals(JOHN_LEWIS, copy.link)
            assertEquals(b, copy.linkPrice)
            assertTrue(copy.linkPrice!!.appliesTo(copy.link))
        }
        val plain = ListItem(name = "Card", link = "https://example.com/mug", sortOrder = 1)
        assertNull(PermanentListCycle.copyOf(plain).linkPrice)
        // Templates, lists started from them, archives and a plan moved to another stop: the same link, so the same key.
        val list = ClearList(name = "Wedding gifts", isPermanent = true)
        val gift = item.copy(isChecked = true)
        val (_, templateItems) = ListTemplates.saveAsTemplate(list, listOf(gift, plain), at)
        assertEquals(listOf(b, null), templateItems.map { it.linkPrice })
        val (_, startedItems) = ListTemplates.startList(ClearList(name = "Wedding gifts", isTemplate = true), templateItems, now = at)
        assertEquals(listOf(b, null), startedItems.map { it.linkPrice })
        val archive = PermanentListCycle.archiveTripAndClear(list, listOf(gift, plain), at, "user-1", now = at)!!
        assertEquals(listOf(b), archive.archivedItems.map { it.linkPrice })
        val stop = ClearList(name = "Rome", layout = TripLayout.ITINERARY)
        assertEquals(b, TripTreeEdits.movePlan(item, null, stop, null, listOf(stop), 0, at).linkPrice)
        // A stale one is copied as it is: still stale on the copy.
        assertFalse(PermanentListCycle.copyOf(item.copy(link = "https://example.com/mug")).linkPrice!!.appliesTo("https://example.com/mug"))
    }

    private val mug = "https://example.com/mug"

    /** iOS `LinkPriceTests.changingOrRemovingTheLinkClearsTheBaseline` (§2.4 rule 2, §2.6). */
    @Test
    fun `changing or removing the link clears the baseline`() {
        assertNull(LinkPriceRules.baselineAfterLinkChange(JOHN_LEWIS, mug, b))
        assertNull(LinkPriceRules.baselineAfterLinkChange(JOHN_LEWIS, null, b))
        assertNull(LinkPriceRules.baselineAfterLinkChange(null, JOHN_LEWIS, b))
        // The same link again changes nothing.
        assertEquals(b, LinkPriceRules.baselineAfterLinkChange(JOHN_LEWIS, JOHN_LEWIS, b))
        assertNull(LinkPriceRules.baselineAfterLinkChange(null, null, null))
    }

    /** iOS `LinkPriceTests.passiveViewsNeverWriteABaseline`: only a link the section committed may get one from its load. */
    @Test
    fun `passive views never write a baseline`() {
        fun save(committed: String?) =
            LinkPriceRules.toSaveAfterCommit(committed, 23_900, "GBP", JOHN_LEWIS, at, at, null, JOHN_LEWIS, isEditable = true)
        assertNull(save(null))
        assertNull(save(mug))
        assertEquals(b, save(JOHN_LEWIS))
        // A viewer's commit saves none either.
        assertNull(LinkPriceRules.toSaveAfterCommit(JOHN_LEWIS, 23_900, "GBP", JOHN_LEWIS, at, at, null, JOHN_LEWIS, isEditable = false))
    }

    /** iOS `LinkPriceTests.aLatePreviewSavesThePriceForTheSameLinkOnly` and `aLatePriceIsSavedEvenAfterARename`. */
    @Test
    fun `a late preview saves the price for the same link only`() {
        fun edits(
            itemLink: String?,
            current: String = "johnlewis.com",
            existing: LinkPriceBaseline? = null,
            minor: Long? = 23_900,
            title: String? = "Le Creuset Casserole",
            fetchedAt: Instant? = at,
            editable: Boolean = true,
        ) = LinkPriceRules.lateEdits(
            current,
            "johnlewis.com",
            itemLink,
            JOHN_LEWIS,
            title,
            minor,
            minor?.let { "GBP" },
            fetchedAt,
            at,
            existing,
            editable,
        )
        assertEquals(LinkPriceRules.LateEdits("Le Creuset Casserole", b), edits(JOHN_LEWIS))
        // The link changed meanwhile: neither a name nor a price for the old link.
        assertEquals(LinkPriceRules.LateEdits(null, null), edits(mug))
        assertEquals(LinkPriceRules.LateEdits(null, null), edits(null))
        // One that already applies is kept; a stale one is replaced.
        assertNull(edits(JOHN_LEWIS, existing = b).baseline)
        assertEquals(b, edits(JOHN_LEWIS, existing = b.copy(amountMinor = 100, key = LinkPriceBaseline.key(mug))).baseline)
        // No price, no fetch, or not editable (a viewer): nothing.
        assertNull(edits(JOHN_LEWIS, minor = null).baseline)
        assertNull(edits(JOHN_LEWIS, fetchedAt = null).baseline)
        assertNull(edits(JOHN_LEWIS, editable = false).baseline)
        // The person renamed the item (F1): no late name, and the price is still saved.
        assertEquals(LinkPriceRules.LateEdits(null, b), edits(JOHN_LEWIS, current = "My casserole"))
    }
}
