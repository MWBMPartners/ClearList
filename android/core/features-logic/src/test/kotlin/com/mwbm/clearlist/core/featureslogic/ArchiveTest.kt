package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Archive sheet and its read-only view (iOS `ArchivedListsView`, `ArchivedListDetailView`): which lists it
 * shows and in what order, and ports of FeatureArchivedListTests' summary and row-detail tests (the grouping test is
 * in ListDetailTest).
 */
class ArchiveTest {
    private val gbp = "GBP"
    private val uk = Locale.UK
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    /** iOS `makeArchivedList`: Camping, a packing list archived as Seasonal. */
    private val camping =
        ClearList(id = id(1), name = "Camping", emoji = "🏕️", listType = ListType.PACKING, isArchived = true, archiveReason = "Seasonal")

    private fun item(
        name: String,
        checked: Boolean = false,
        quantity: Double = 1.0,
        unit: String = "each",
        price: Double? = null,
        category: AisleCategory = AisleCategory.OTHER,
    ) = ListItem(name = name, quantity = quantity, unit = unit, category = category, isChecked = checked, estimatedPrice = price)

    private fun summary(vararg items: ListItem) = ArchivedListDetail.summary(ListStats(items.toList(), camping.budget), gbp, uk)

    private fun money(value: Double) = CurrencyFormat.asCurrency(value, gbp, uk)

    // FeatureArchivedListTests: header summary

    @Test
    fun `empty list has no summary so only the empty state speaks`() {
        // FeatureArchivedListTests emptyListHasNoSummarySoOnlyTheEmptyStateSpeaks
        assertNull(summary())
    }

    @Test
    fun `summary counts items and collected without an estimate when nothing is priced`() {
        // FeatureArchivedListTests summaryCountsItemsAndCollectedWithoutAnEstimateWhenNothingIsPriced
        assertEquals("3 items · 1 collected", summary(item("Tent", checked = true), item("Stove"), item("Torch")))
    }

    @Test
    fun `summary is singular and adds the estimated total of priced items`() {
        // FeatureArchivedListTests summaryIsSingularAndAddsTheEstimatedTotalOfPricedItems
        val gas = item("Gas", checked = true, price = 4.5)
        assertEquals("1 item · 1 collected · ${money(4.5)} estimated", summary(gas))
        assertEquals("1 item · 1 collected · £4.50 estimated", summary(gas))
        assertEquals(
            "3 items · 1 collected · ${money(5.75)} estimated",
            summary(gas, item("Matches", price = 1.25), item("Rope")),
        )
    }

    // FeatureArchivedListTests: row details (shown and read by TalkBack)

    @Test
    fun `single unpriced item has no details`() {
        // FeatureArchivedListTests singleUnpricedItemHasNoDetails
        assertTrue(ArchivedListDetail.details(item("Tent"), gbp, uk).isEmpty())
    }

    @Test
    fun `details use the shared quantity rule then the price`() {
        // FeatureArchivedListTests detailsUseTheSharedQuantityRuleThenThePrice
        assertEquals(
            listOf(QuantityFormat.text(2.0, "L", uk), money(1.5)),
            ArchivedListDetail.details(item("Milk", quantity = 2.0, unit = "L", price = 1.5), gbp, uk),
        )
        assertEquals(listOf("2 L", "£1.50"), ArchivedListDetail.details(item("Milk", quantity = 2.0, unit = "L", price = 1.5), gbp, uk))
        assertEquals(listOf(money(1.1)), ArchivedListDetail.details(item("Bread", price = 1.1), gbp, uk))
        assertEquals(listOf("12 each"), ArchivedListDetail.details(item("Eggs", quantity = 12.0), gbp, uk))
    }

    @Test
    fun `details follow the currency Settings chose`() {
        assertEquals(listOf("€2.00"), ArchivedListDetail.details(item("Wine", price = 2.0), "EUR", uk))
        assertEquals(
            // Yen have no minor unit ("JP¥150" in British English, as iOS's formatter writes it there).
            "1 item · 0 collected · JP¥150 estimated",
            ArchivedListDetail.summary(ListStats(listOf(item("Tea", price = 150.0)), null), "JPY", uk),
        )
    }

    // Grouping in the read-only view

    @Test
    fun `the read-only view groups collected and uncollected items by aisle, in a confident learned order`() {
        val items =
            listOf(
                item("Crisps", category = AisleCategory.SNACKS),
                item("Apples", checked = true, category = AisleCategory.PRODUCE).copy(sortOrder = 0),
                item("Pears", category = AisleCategory.PRODUCE).copy(sortOrder = 1),
            )
        assertEquals(
            AisleCategory.defaultAisleOrder.filter { it == AisleCategory.SNACKS || it == AisleCategory.PRODUCE },
            ArchivedListDetail.sections(items, learned = null).map { it.category },
        )
        assertEquals(
            listOf("Apples", "Pears"),
            ArchivedListDetail
                .sections(items, null)
                .first {
                    it.category == AisleCategory.PRODUCE
                }.items
                .map { it.name },
        )

        val snacksFirst =
            LearnedStoreLayout(
                "camping",
                listOf(AisleCategory.SNACKS.raw, AisleCategory.PRODUCE.raw),
                confidence = 1.0,
                tripCount = 5,
                lastUpdatedAt = t0,
            )
        val reversed = ArchivedListDetail.sections(items, snacksFirst).map { it.category }
        assertEquals(listOf(AisleCategory.SNACKS, AisleCategory.PRODUCE), reversed)
        // A route that isn't confident yet isn't followed.
        val unsure = snacksFirst.copy(confidence = 0.1)
        assertEquals(
            ArchivedListDetail.sections(items, null).map { it.category },
            ArchivedListDetail.sections(items, unsure).map { it.category },
        )
    }

    // The sheet's lists

    @Test
    fun `the archive shows this account's archived lists, newest first, less one waiting out its delete`() {
        val older = camping.copy(id = id(2), name = "Christmas", updatedAt = t0.minusSeconds(86_400))
        val newer = camping.copy(updatedAt = t0)
        val revoked =
            camping.copy(
                id = id(3),
                name = "Left",
                isSharedRemotely = true,
                sharedAccountScope = account,
                shareRole = ShareRole.REVOKED,
                updatedAt = t0.minusSeconds(60),
            )
        val otherAccount = revoked.copy(id = id(4), name = "Theirs", sharedAccountScope = "someone-else")
        val active = camping.copy(id = id(5), name = "Live", isArchived = false)
        val items = mapOf(newer.key to listOf(item("Tent", checked = true), item("Stove")))

        val archive = ArchiveContent.of(listOf(older, newer, revoked, otherAccount, active), items, account)
        assertEquals(listOf("Camping", "Left", "Christmas"), archive.entries.map { it.list.name })
        assertEquals(2, archive.entry(newer.key)?.stats?.totalCount)
        assertEquals(1, archive.entry(newer.key)?.stats?.checkedCount)
        assertEquals(0, archive.entry(older.key)?.stats?.totalCount)
        assertNull(archive.entry(otherAccount.key))

        val hidden = ArchiveContent.of(listOf(older, newer), items, account, hidden = setOf(newer.id))
        assertEquals(listOf("Christmas"), hidden.entries.map { it.list.name })
        assertNull(hidden.entry(newer.key))

        // Signed out, a shared copy isn't shown.
        assertEquals(
            listOf(
                "Camping",
                "Christmas",
            ),
            ArchiveContent.of(listOf(older, newer, revoked), items, ClearList.GUEST_SCOPE).entries.map {
                it.list.name
            },
        )
        assertTrue(ArchiveContent.EMPTY.isEmpty)
        assertFalse(archive.isEmpty)
    }
}
