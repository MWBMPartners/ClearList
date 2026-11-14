package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

/**
 * Where the list screen reads "now" as the person's calendar: the app's `Clock` is `Clock.systemUTC()`, so every one of these
 * once treated the phone as UTC (holiday plan M9b §3.2.1). The clock here is UTC, the phone is not, and each case sits where the
 * two zones give different answers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailDeviceZoneViewModelTest : ViewModelTestBase() {
    private val auckland = ZoneId.of("Pacific/Auckland")
    private val london = ZoneId.of("Europe/London")

    private fun receipt(
        n: Int,
        at: Instant,
        vararg names: String,
    ) = Receipt(
        id = id(700 + n),
        storeName = "Tesco",
        receiptDate = at,
        total = names.size.toDouble(),
        items = names.mapIndexed { index, name -> ReceiptItem(id = id(800 + n * 10 + index), name = name, unitPrice = 1.0) },
    )

    @Test
    fun `the weather request's days are the phone's, and follow a change of zone`() =
        runTest {
            // 20:00 UTC on 2 November is already the 3rd in Auckland. The place has no zone of its own, so the phone's is used.
            val start = Instant.parse("2026-11-02T20:00:00Z")
            val trip =
                SeededWeather
                    .trip(now)
                    .copy(
                        id = id(7),
                        place = SeededWeather.london.copy(timeZoneId = null),
                        eventDate = start,
                        eventEndDate =
                            start.plusSeconds(
                                86_400 * 3,
                            ),
                    )
            phoneZone = london
            val screen = screen(trip, weather = SeededWeather.store(now = now), seed = { it.insertList(trip, listOf(milk)) })
            assertEquals(
                "2026-11-02",
                screen.vm.state.value.weather!!
                    .request.from,
            )

            phoneZone = auckland
            zoneChanged()
            runCurrent()
            assertEquals(
                "2026-11-03",
                screen.vm.state.value.weather!!
                    .request.from,
            )
            screen.vm.hidden()
        }

    @Test
    fun `the weather request is in the phone's zone from the start`() =
        runTest {
            val start = Instant.parse("2026-11-02T20:00:00Z")
            val trip =
                SeededWeather
                    .trip(now)
                    .copy(
                        id = id(7),
                        place = SeededWeather.london.copy(timeZoneId = null),
                        eventDate = start,
                        eventEndDate =
                            start.plusSeconds(
                                86_400 * 3,
                            ),
                    )
            phoneZone = auckland
            val screen = screen(trip, weather = SeededWeather.store(now = now), seed = { it.insertList(trip, listOf(milk)) })
            assertEquals(
                "2026-11-03",
                screen.vm.state.value.weather!!
                    .request.from,
            )
        }

    @Test
    fun `the month of the Quick Add chips is the phone's`() =
        runTest {
            // 20:00 UTC on 31 October is 1 November in Auckland: October's Pumpkin gives way to November's chips.
            clockAt = Instant.parse("2026-10-31T20:00:00Z")
            phoneZone = ZoneId.of("UTC")
            val inUtc = screen { it.insertList(groceries, listOf(milk)) }
            assertTrue(
                inUtc.vm.addPanel.value.chips
                    .any { it.name == "Pumpkin" },
            )

            phoneZone = auckland
            val inAuckland = screen { it.insertList(groceries, listOf(milk)) }
            assertFalse(
                inAuckland.vm.addPanel.value.chips
                    .any { it.name == "Pumpkin" },
            )
        }

    @Test
    fun `the bought-together year starts a calendar year back in the phone's zone`() =
        runTest {
            // 12:00 UTC on 25 October 2026 is GMT in London; a year back, 25 October 2025 was still BST, so London's window
            // opens at 11:00 UTC where UTC's opens at 12:00. Both receipts are between the two.
            clockAt = Instant.parse("2026-10-25T12:00:00Z")
            val offered = mutableMapOf<ZoneId, List<String>>()
            for (zone in listOf(ZoneId.of("UTC"), london)) {
                phoneZone = zone
                val screen =
                    screen {
                        it.insertList(groceries, listOf(milk))
                        for (n in 1..2) {
                            val at = Instant.parse("2025-10-25T11:30:00Z")
                            receiptDao().save(receipt(n, at, "Pasta", "Basil").toEntity(), receipt(n, at, "Pasta", "Basil").itemEntities())
                        }
                    }
                screen.vm.addItem("Pasta")
                runCurrent()
                offered[zone] =
                    screen.vm.addPanel.value.boughtTogether
                        ?.items
                        ?.map { it.name }
                        .orEmpty()
            }
            assertEquals(mapOf(ZoneId.of("UTC") to emptyList(), london to listOf("Basil")), offered)
        }

    @Test
    fun `the shake's eight weeks back are counted in the phone's zone`() =
        runTest {
            // 12:00 UTC on 10 May is 13:00 BST; 56 days back is 15 March, GMT, so London's window opens at 13:00 UTC where UTC's
            // opens at 12:00. The coffees at 12:30 UTC fall between: a phone in UTC still counts them, one in London does not.
            clockAt = Instant.parse("2026-05-10T12:00:00Z")
            val suggested = mutableMapOf<ZoneId, Boolean>()
            for (zone in listOf(ZoneId.of("UTC"), london)) {
                phoneZone = zone
                val screen =
                    screen {
                        it.insertList(groceries, listOf(milk))
                        repeat(2) { n ->
                            val at = Instant.parse("2026-03-15T12:30:00Z").plusSeconds(n * 60L)
                            purchaseHistoryDao().upsert(PurchaseRecord.create("Coffee", 1.0, "each", at, listName = "Groceries").toEntity())
                        }
                    }
                settings.set(AppSetting.SHAKE_LAST_TRIGGER, 0.0)
                screen.vm.shown()
                runCurrent()
                assertTrue("the shake counts", screen.vm.shaken(addBarBusy = false, presenting = false))
                runCurrent()
                suggested[zone] = checkNotNull(screen.vm.shake.value).isPersonalized
            }
            assertEquals(mapOf(ZoneId.of("UTC") to true, london to false), suggested)
        }
}
