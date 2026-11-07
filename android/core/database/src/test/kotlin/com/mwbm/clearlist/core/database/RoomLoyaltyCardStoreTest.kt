package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Settings ▸ Loyalty Cards' store on Room ([RoomLoyaltyCardStore]), and the cards it writes reaching what reads them
 * elsewhere: Analytics' Loyalty Points and the receipt review's Card picker ([RoomAnalyticsStore.loyaltyCards]).
 */
@RunWith(AndroidJUnit4::class)
class RoomLoyaltyCardStoreTest : DatabaseTest() {
    private val store get() = RoomLoyaltyCardStore(db)

    private val clubcard =
        LoyaltyCard(
            id = id(1),
            cardName = "Tesco Clubcard",
            storeName = "Tesco",
            cardNumber = "5012345678900",
            barcodeFormat = "ean13",
            accentColorHex = "#00539F",
            emoji = "🟦",
            pointsName = "Clubcard Points",
            createdAt = T0,
        )
    private val nectar =
        LoyaltyCard(
            id = id(2),
            cardName = "Sainsbury's Nectar",
            storeName = "Sainsbury's",
            pointValue = 0.5,
            createdAt = T0.plusSeconds(60),
        )

    @Test
    fun `cards come newest first and follow each save and delete`() =
        runTest {
            store.cards().test {
                assertEquals(emptyList<LoyaltyCard>(), awaitItem())
                store.save(clubcard)
                assertEquals(listOf(clubcard), awaitItem())
                store.save(nectar)
                assertEquals(listOf(nectar, clubcard), awaitItem())
                // A save with a card's id replaces it.
                store.save(clubcard.copy(cardName = "Clubcard"))
                assertEquals(listOf("Sainsbury's Nectar", "Clubcard"), awaitItem().map { it.cardName })
                assertTrue(store.delete(nectar.id))
                assertEquals(listOf(clubcard.id), awaitItem().map { it.id })
            }
        }

    @Test
    fun `deleting a card that has already gone does nothing`() =
        runTest {
            store.save(clubcard)
            assertTrue(store.delete(clubcard.id))
            assertFalse(store.delete(clubcard.id))
            assertEquals(emptyList<LoyaltyCard>(), store.cards().first())
        }

    @Test
    fun `cards saved here reach Analytics and the receipt review, oldest first, every field kept`() =
        runTest {
            store.save(nectar)
            store.save(clubcard)
            assertEquals(listOf(clubcard, nectar), RoomAnalyticsStore(db).loyaltyCards().first())
        }
}
