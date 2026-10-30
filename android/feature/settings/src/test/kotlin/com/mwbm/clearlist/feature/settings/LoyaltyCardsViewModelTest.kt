package com.mwbm.clearlist.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomLoyaltyCardStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.LoyaltyCardForm
import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID

/**
 * Settings ▸ Loyalty Cards' view model (iOS `LoyaltyCardsView` and `AddLoyaltyCardSheet`, ViewsLoyaltyCardsView.swift)
 * over the app's database (in memory) and settings: the cards newest first, Save and Delete, and the cards reaching
 * Analytics and the receipt review, which read the same table.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class LoyaltyCardsViewModelTest {
    /** The test's clock: Dispatchers.Main and the database's queries run on it. */
    private val scheduler = TestCoroutineScheduler()
    private val now = Instant.parse("2026-10-29T12:00:00Z")
    private val settings = InMemoryAppSettings()
    private val defaultLocale = Locale.getDefault()

    private val db: ClearlistDatabase by lazy {
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ClearlistDatabase::class.java)
            .setDriver(AndroidSQLiteDriver())
            .setQueryCoroutineContext(StandardTestDispatcher(scheduler))
            .build()
    }
    private val store by lazy { RoomLoyaltyCardStore(db) }
    private val viewModels = ViewModelStore()

    @Before
    fun mainOnTheTestClock() {
        Dispatchers.setMain(UnconfinedTestDispatcher(scheduler))
        Locale.setDefault(Locale.UK)
    }

    @After
    fun tearDown() {
        viewModels.clear()
        db.close()
        Dispatchers.resetMain()
        Locale.setDefault(defaultLocale)
    }

    private fun create(): LoyaltyCardsViewModel {
        val factory = viewModelFactory { initializer { LoyaltyCardsViewModel(store, settings, Clock.fixed(now, ZoneOffset.UTC)) } }
        return ViewModelProvider.create(viewModels, factory)[UUID.randomUUID().toString(), LoyaltyCardsViewModel::class]
    }

    private fun TestScope.page(): LoyaltyCardsViewModel = create().also { runCurrent() }

    private suspend fun stored(): List<LoyaltyCard> =
        db
            .loyaltyCardDao()
            .observeAll()
            .first()
            .map { it.toDomain() }

    private val clubcard =
        LoyaltyCard(
            id = UUID.fromString("00000000-0000-0000-0000-000000000001"),
            cardName = "Tesco Clubcard",
            storeName = "Tesco",
            cardNumber = "5012345678900",
            barcodeFormat = "ean13",
            createdAt = now.minusSeconds(60),
        )
    private val nectar =
        LoyaltyCard(
            id = UUID.fromString("00000000-0000-0000-0000-000000000002"),
            cardName = "Sainsbury's Nectar",
            storeName = "Sainsbury's",
            createdAt = now.minusSeconds(30),
        )

    @Test
    fun `the cards come from the device newest first, and nothing shows until they've been read`() =
        runTest(scheduler) {
            db.loyaltyCardDao().upsert(clubcard.toEntity())
            db.loyaltyCardDao().upsert(nectar.toEntity())
            val vm = create()
            assertFalse("the empty state waits for the read", vm.state.value.loaded)
            runCurrent()
            assertTrue(vm.state.value.loaded)
            assertEquals(listOf(nectar, clubcard), vm.state.value.cards)
            assertEquals(nectar, vm.state.value.card(nectar.id))

            // A card deleted elsewhere goes (an open detail closes with it).
            db.loyaltyCardDao().delete(nectar.id)
            runCurrent()
            assertEquals(listOf(clubcard), vm.state.value.cards)
            assertNull(vm.state.value.card(nectar.id))
        }

    @Test
    fun `with no cards the page is empty once read`() =
        runTest(scheduler) {
            val vm = page()
            assertTrue(vm.state.value.loaded)
            assertEquals(emptyList<LoyaltyCard>(), vm.state.value.cards)
        }

    @Test
    fun `Save stores the card as the sheet has it, newest first`() =
        runTest(scheduler) {
            db.loyaltyCardDao().upsert(nectar.toEntity())
            val vm = page()
            val form =
                LoyaltyCardForm().applying(LoyaltyCard.ukTemplates[0]).copy(
                    cardNumber = "5012345678900",
                    pointsPerPound = "2,5",
                    pointValue = "0.75",
                )
            assertTrue(vm.save(form))
            runCurrent()
            val card = stored().first()
            assertEquals(
                LoyaltyCard(
                    id = card.id,
                    cardName = "Tesco Clubcard",
                    storeName = "Tesco",
                    cardNumber = "5012345678900",
                    barcodeFormat = "ean13",
                    accentColorHex = "#00539F",
                    emoji = "🟦",
                    pointsName = "Clubcard Points",
                    // "2,5" isn't British: neither the user's format nor Swift's Double reads it, so 1 (iOS `rate(from:)`).
                    pointsPerPound = 1.0,
                    pointValue = 0.75,
                    createdAt = now,
                ),
                card,
            )
            assertEquals(listOf(card, nectar), vm.state.value.cards)
        }

    @Test
    fun `Save does nothing without a card name and a store name`() =
        runTest(scheduler) {
            val vm = page()
            assertFalse(vm.save(LoyaltyCardForm(cardName = "Gym")))
            assertFalse(vm.save(LoyaltyCardForm(storeName = "Gym")))
            runCurrent()
            assertEquals(emptyList<LoyaltyCard>(), stored())
        }

    @Test
    fun `a custom card keeps no number when none is typed, and its rates in the user's format`() =
        runTest(scheduler) {
            Locale.setDefault(Locale.GERMANY)
            val vm = page()
            assertTrue(
                vm.save(LoyaltyCardForm(cardName = "Boots Advantage", storeName = "Boots", pointsPerPound = "4", pointValue = "0,5")),
            )
            runCurrent()
            val card = stored().single()
            assertNull(card.cardNumber)
            assertEquals("code128", card.barcodeFormat)
            assertEquals(4.0, card.pointsPerPound, 0.0)
            assertEquals(0.5, card.pointValue, 0.0)
        }

    @Test
    fun `Delete removes the card, and a card already gone is left alone`() =
        runTest(scheduler) {
            db.loyaltyCardDao().upsert(clubcard.toEntity())
            db.loyaltyCardDao().upsert(nectar.toEntity())
            val vm = page()
            vm.delete(nectar.id)
            runCurrent()
            assertEquals(listOf(clubcard), stored())
            assertEquals(listOf(clubcard), vm.state.value.cards)
            vm.delete(nectar.id)
            runCurrent()
            assertEquals(listOf(clubcard), stored())
        }

    @Test
    fun `Save and Delete finish even when Settings closes as they're made`() =
        runTest(scheduler) {
            db.loyaltyCardDao().upsert(clubcard.toEntity())
            val vm = page()
            vm.save(LoyaltyCardForm().applying(LoyaltyCard.ukTemplates[1]))
            vm.delete(clubcard.id)
            viewModels.clear()
            runCurrent()
            assertEquals(listOf("Sainsbury's Nectar"), stored().map { it.cardName })
        }

    @Test
    fun `the currency follows Settings`() =
        runTest(scheduler) {
            val vm = page()
            assertEquals("GBP", vm.state.value.currencyCode)
            settings.set(AppSetting.CURRENCY_CODE, "EUR")
            runCurrent()
            assertEquals("EUR", vm.state.value.currencyCode)
        }

    @Test
    fun `a card added here reaches Analytics' Loyalty Points and the receipt review's Card picker`() =
        runTest(scheduler) {
            db.loyaltyCardDao().upsert(nectar.toEntity())
            val vm = page()
            vm.save(LoyaltyCardForm().applying(LoyaltyCard.ukTemplates[0]))
            runCurrent()
            // Oldest first, as Analytics and the review list them.
            assertEquals(listOf("Sainsbury's Nectar", "Tesco Clubcard"), RoomAnalyticsStore(db).loyaltyCards().first().map { it.cardName })
        }
}
