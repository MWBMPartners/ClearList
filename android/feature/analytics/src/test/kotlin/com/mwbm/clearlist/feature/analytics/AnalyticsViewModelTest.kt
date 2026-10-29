package com.mwbm.clearlist.feature.analytics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.AnalyticsSectionData
import com.mwbm.clearlist.core.featureslogic.AnalyticsSeries
import com.mwbm.clearlist.core.featureslogic.ChartInterval
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.NutriScore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID

/**
 * The Analytics tab's view model over Room with iOS's UI-test receipts (AnalyticsSamples): each section's figures,
 * the periods and intervals, the device's zone, updates as receipts change, Item Lookup and the currency.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AnalyticsViewModelTest : AnalyticsTestBase() {
    private fun london(
        month: Int,
        day: Int,
        hour: Int = 0,
    ): Instant = LocalDateTime.of(2026, month, day, hour, 0).atZone(ZoneId.of("Europe/London")).toInstant()

    private inline fun <reified T : AnalyticsSectionData> AnalyticsViewModel.figures(): T = state.value.data as T

    @Test
    fun `the overview reads this month, last month to date and this year from every receipt`() =
        runTest {
            database()
            val vm = analytics()
            val state = vm.state.value
            assertTrue(state.loaded)
            assertTrue(state.hasReceipts)
            assertFalse(state.hasLoyaltyCards)
            assertEquals(0, state.trackedBaskets)
            assertEquals(AnalyticsSection.OVERVIEW, state.section)
            assertEquals(TimePeriod.THREE_MONTHS, state.period)
            val overview = vm.figures<AnalyticsSectionData.Overview>().overview
            assertEquals(42.17, overview.monthTotal, 1e-9)
            assertEquals(2, overview.monthTrips)
            assertEquals(3.20, overview.lastMonthToDateTotal, 1e-9)
            assertEquals(45.37, overview.yearTotal, 1e-9)
            assertEquals(10, overview.monthsThisYear)
            assertEquals(42.17, overview.topMonth!!.amount, 1e-9)
            assertEquals(london(10, 1), overview.topMonth!!.date)
        }

    @Test
    fun `each section's figures for the default three months`() =
        runTest {
            database()
            cacheNutrition()
            val vm = analytics()

            vm.selectSection(AnalyticsSection.SPENDING)
            runCurrent()
            assertTrue(vm.figures<AnalyticsSectionData.Spending>().priceChanges.isEmpty())
            val weekly = vm.state.value.currentSeries as AnalyticsSeries.Spending
            assertEquals(listOf(london(9, 14), london(10, 19), london(10, 26)), weekly.points.map { it.date })
            assertEquals(listOf(3.20, 0.0, 42.17), weekly.points.map { it.amount })

            vm.selectSection(AnalyticsSection.CATEGORIES)
            runCurrent()
            val categories = vm.figures<AnalyticsSectionData.Categories>().breakdown
            assertEquals(AisleCategory.DAIRY, categories.first().category)
            assertEquals(15.69, categories.first().amount, 1e-9)
            assertEquals(15.69 / 34.80 * 100, categories.first().percentage, 1e-9)
            assertEquals(9, categories.size)

            vm.selectSection(AnalyticsSection.STORES)
            runCurrent()
            val stores = vm.figures<AnalyticsSectionData.Stores>().stores
            assertEquals(listOf("UI Test Superstore", "UI Test Corner Shop 🛒", "UI Test Empty Receipt"), stores.map { it.store })
            assertEquals(listOf(42.17, 3.20, 0.0), stores.map { it.averageSpend })

            vm.selectSection(AnalyticsSection.ITEMS)
            runCurrent()
            val items = vm.figures<AnalyticsSectionData.Items>()
            assertEquals(10, items.topItems.size)
            assertEquals("baking potatoes 4 pack", items.topItems.first().name)
            assertTrue(items.frequency.isEmpty())

            vm.selectSection(AnalyticsSection.NUTRITION)
            runCurrent()
            val report = vm.figures<AnalyticsSectionData.Nutrition>().report!!
            assertEquals(1_000.0, report.summary.avgCaloriesPerShop, 1e-9)
            assertEquals(3, report.summary.receiptCount)
            assertEquals(mapOf(NutriScore.B to 1, NutriScore.A to 1, NutriScore.E to 1), report.summary.nutriScoreDistribution)
            assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY), report.categoryNutrition.map { it.category })
            assertEquals(listOf("semi skimmed milk 4 pints", "wholemeal bread 800g"), report.best.map { it.name })
            assertEquals(listOf("salted butter 250g"), report.watch.map { it.name })

            vm.selectSection(AnalyticsSection.LOYALTY_POINTS)
            runCurrent()
            assertTrue(vm.figures<AnalyticsSectionData.LoyaltyPoints>().summary.isEmpty())
            assertTrue((vm.state.value.currentSeries as AnalyticsSeries.LoyaltyPoints).points.isEmpty())

            vm.selectSection(AnalyticsSection.HOUSEHOLD)
            runCurrent()
            assertTrue(vm.figures<AnalyticsSectionData.Household>().breakdown.isEmpty())
            // Every section shown keeps its figures, so going back shows them at once.
            assertEquals(AnalyticsSection.entries.toSet(), vm.state.value.sections.keys)
        }

    @Test
    fun `points, household and shopping frequency with cards, members and check-offs`() =
        runTest {
            val inputs = AnalyticsSamples.richInputs
            database(inputs.receipts)
            db.loyaltyCardDao().upsert(AnalyticsSamples.clubcard.toEntity())
            db.householdMemberDao().upsert(AnalyticsSamples.you.toEntity())
            db.householdMemberDao().upsert(AnalyticsSamples.sam.toEntity())
            for (tick in inputs.history) db.purchaseHistoryDao().upsert(tick.toEntity())
            val vm = analytics()
            assertTrue(vm.state.value.hasLoyaltyCards)
            assertEquals(42.17 + 18.40, vm.figures<AnalyticsSectionData.Overview>().overview.monthlyLoyaltyPoints, 1e-9)

            vm.selectSection(AnalyticsSection.LOYALTY_POINTS)
            runCurrent()
            val points = vm.figures<AnalyticsSectionData.LoyaltyPoints>()
            assertEquals(42.17 + 18.40 + 3.20, points.totalPoints, 1e-9)
            assertEquals(0.64, points.totalValue, 1e-9)

            vm.selectSection(AnalyticsSection.HOUSEHOLD)
            runCurrent()
            val household = vm.figures<AnalyticsSectionData.Household>()
            assertEquals(listOf("You" to 2, "Sam" to 2), household.breakdown.map { it.memberName to it.tripCount })
            assertEquals("UI Test Superstore", household.breakdown.first().favouriteStore)

            vm.selectSection(AnalyticsSection.ITEMS)
            runCurrent()
            val frequency = vm.figures<AnalyticsSectionData.Items>().frequency
            assertEquals(listOf("semi skimmed milk" to 4, "wholemeal bread" to 2), frequency.map { it.name to it.checkOffCount })
            // 6 October 23:30 BST to 27 October 22:30 GMT is 20 whole days on the clock (the clocks went back): 20 / 3.
            assertEquals(20.0 / 3, frequency.first().averageDaysBetween!!, 1e-9)
            // Priced from the receipt keyed as scans key their lines, within a day of a check-off.
            assertEquals(1.30, frequency.first().averagePrice!!, 1e-9)
            assertEquals("UI Test Superstore", frequency.first().cheapestStore)
        }

    @Test
    fun `a period chooses the receipts, and All includes one dated after now`() =
        runTest {
            database()
            val vm = analytics()
            vm.selectSection(AnalyticsSection.STORES)
            vm.selectPeriod(TimePeriod.ONE_WEEK)
            runCurrent()
            assertEquals(
                listOf("UI Test Superstore", "UI Test Empty Receipt"),
                vm.figures<AnalyticsSectionData.Stores>().stores.map { it.store },
            )
            vm.selectPeriod(TimePeriod.ONE_MONTH)
            runCurrent()
            assertEquals(2, vm.figures<AnalyticsSectionData.Stores>().stores.size)
            save(Receipt(storeName = "Tomorrow", receiptDate = AnalyticsSamples.now.plusSeconds(86_400), total = 1.0))
            runCurrent()
            assertEquals(2, vm.figures<AnalyticsSectionData.Stores>().stores.size)
            vm.selectPeriod(TimePeriod.ALL)
            runCurrent()
            assertEquals(4, vm.figures<AnalyticsSectionData.Stores>().stores.size)
            assertEquals(TimePeriod.ALL, vm.state.value.period)
        }

    @Test
    fun `the interval buckets the charts by day, week or month`() =
        runTest {
            database()
            val vm = analytics()
            vm.selectSection(AnalyticsSection.SPENDING)
            vm.selectInterval(ChartInterval.DAILY)
            runCurrent()
            val daily = vm.state.value.currentSeries as AnalyticsSeries.Spending
            assertEquals(listOf(london(9, 18), london(10, 25), london(10, 27)), daily.points.map { it.date })
            vm.selectInterval(ChartInterval.MONTHLY)
            runCurrent()
            val monthly = vm.state.value.currentSeries as AnalyticsSeries.Spending
            assertEquals(listOf(london(9, 1), london(10, 1)), monthly.points.map { it.date })
            assertEquals(listOf(3.20, 42.17), monthly.points.map { it.amount })
            // The interval doesn't touch the section's other figures.
            assertTrue(
                vm.state.value.sections
                    .containsKey(AnalyticsSection.SPENDING),
            )
        }

    @Test
    fun `months follow the device's zone`() =
        runTest {
            // 23:30 on 31 October in London is already 1 November in Tokyo.
            val lateOctober = Instant.parse("2026-10-31T23:30:00Z")
            database(listOf(Receipt(storeName = "Late", receiptDate = lateOctober, total = 10.0)))
            val now = Instant.parse("2026-11-01T01:00:00Z")
            val inLondon = analytics(now).figures<AnalyticsSectionData.Overview>().overview
            assertEquals(0.0, inLondon.monthTotal, 0.0)
            assertEquals(0, inLondon.monthTrips)

            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            val inTokyo = analytics(now).figures<AnalyticsSectionData.Overview>().overview
            assertEquals(10.0, inTokyo.monthTotal, 0.0)
            assertEquals(1, inTokyo.monthTrips)
        }

    @Test
    fun `figures follow the receipts as they change`() =
        runTest {
            database()
            val vm = analytics()
            save(
                Receipt(
                    id = UUID.fromString("00000000-0000-4000-8000-000000000999"),
                    storeName = "Aldi",
                    receiptDate = AnalyticsSamples.now.minusSeconds(3_600),
                    total = 5.0,
                ),
            )
            runCurrent()
            assertEquals(47.17, vm.figures<AnalyticsSectionData.Overview>().overview.monthTotal, 1e-9)
            assertEquals(3, vm.figures<AnalyticsSectionData.Overview>().overview.monthTrips)
            db.receiptDao().delete(UUID.fromString("00000000-0000-4000-8000-000000000999"))
            runCurrent()
            assertEquals(42.17, vm.figures<AnalyticsSectionData.Overview>().overview.monthTotal, 1e-9)
            // Every receipt gone: the overview asks for one.
            for (receipt in AnalyticsSamples.receipts) db.receiptDao().delete(receipt.id)
            runCurrent()
            assertFalse(vm.state.value.hasReceipts)
        }

    @Test
    fun `item lookup waits for typing to pause, and an emptied field clears it at once`() =
        runTest {
            database()
            db.purchaseHistoryDao().upsert(
                PurchaseRecord(
                    itemName = "oat milk",
                    quantity = 1.0,
                    unit = "each",
                    purchasedAt = AnalyticsSamples.now.minusSeconds(86_400),
                    listName = "Groceries",
                ).toEntity(),
            )
            val vm = analytics()
            vm.selectSection(AnalyticsSection.ITEMS)
            vm.setLookupText("milk")
            advanceTimeBy(200)
            runCurrent()
            assertEquals("milk", vm.state.value.lookupText)
            assertNull(vm.state.value.lookup)
            advanceTimeBy(100)
            runCurrent()
            assertNotNull(vm.state.value.lookup)
            val lookup = vm.state.value.lookup!!
            val stats = lookup.receiptStats!!
            assertEquals("whole milk 1 pint", stats.name)
            assertEquals(0.85, stats.averagePrice, 1e-9)
            assertEquals(1.70, stats.totalSpend, 1e-9)
            assertEquals(2.0, stats.averageQuantity, 1e-9)
            assertEquals("UI Test Corner Shop 🛒", stats.cheapestStore)
            assertEquals(1, lookup.priceHistory.size)
            assertEquals("oat milk", lookup.checkOffStats?.name)

            vm.setLookupText("")
            runCurrent()
            assertNull(vm.state.value.lookup)
        }

    @Test
    fun `amounts follow Settings' currency`() =
        runTest {
            database()
            val vm = analytics()
            assertEquals("GBP", vm.state.value.currencyCode)
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            runCurrent()
            assertEquals("EUR", vm.state.value.currencyCode)
        }
}
