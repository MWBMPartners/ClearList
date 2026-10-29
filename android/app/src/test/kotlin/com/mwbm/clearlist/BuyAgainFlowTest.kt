package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/**
 * Buy Again in the app, on its Hilt graph (M11d): Home's card opens the sheet on the starter Groceries and Add puts the
 * receipt's new lines on it; the receipt's own Buy Again opens the sheet on that receipt alone; the card's ✕ keeps it
 * away for that receipt. Signed out, a receipt from yesterday on the device.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class BuyAgainFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var receipts: ReceiptDao

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var items: ListItemDao

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    private val yesterday = Instant.now().minus(1, ChronoUnit.DAYS)
    private val tesco =
        Receipt(
            storeName = "Tesco",
            receiptDate = yesterday,
            total = 4.70,
            createdAt = yesterday,
            items =
                listOf(
                    ReceiptItem.create("Semi Skimmed Milk", unitPrice = 1.45, category = AisleCategory.DAIRY),
                    ReceiptItem.create("Free Range Eggs", quantity = 2, unitPrice = 1.85),
                    ReceiptItem.create("Clubcard Price", unitPrice = -0.45),
                ),
        )

    @Before
    fun launch() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            receipts.save(tesco.toEntity(), tesco.itemEntities())
        }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun inSheet(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    private fun tab(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    private fun groceries(): ClearList = runBlocking { lists.allLists() }.map { it.toDomain() }.single { it.name == "Groceries" }

    private fun groceryNames(): List<String> = runBlocking { items.items("", groceries().id) }.map { it.name }

    @Test
    fun `Home's card opens Buy Again on Groceries, and Add puts the receipt's new lines on it`() {
        waitFor { shows("Buy Again") }
        compose.onNodeWithText("Buy Again").performClick()
        waitFor { shows("Add 2 Items to List") }
        inSheet("Semi Skimmed Milk").assertExists()
        inSheet("Qty: 2").assertExists()
        inSheet("Add 2 Items to List").performClick()
        // The items go on Groceries and, a second later ("2 items added" meanwhile), the sheet goes.
        waitFor { groceryNames().containsAll(listOf("Semi Skimmed Milk", "Free Range Eggs")) }
        waitFor { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("2 items to get across 1 list").assertExists()
        val added = runBlocking { items.items("", groceries().id) }.filter { it.name in setOf("Semi Skimmed Milk", "Free Range Eggs") }
        assertEquals(listOf("Semi Skimmed Milk", "Free Range Eggs"), added.map { it.name })
        assertEquals(listOf(1.0, 2.0), added.map { it.quantity })
        assertEquals(listOf(AisleCategory.DAIRY.raw, AisleCategory.OTHER.raw), added.map { it.category })
        assertTrue("Clubcard Price" !in groceryNames())
    }

    @Test
    fun `a receipt's Buy Again opens on that receipt and adds to Groceries`() {
        tab("Analytics").performClick()
        waitFor { compose.onAllNodesWithTag("analytics-section-overview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Receipts").performClick()
        waitFor { compose.onAllNodesWithTag("receipt-Tesco").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("receipt-Tesco").onFirst().performClick()
        waitFor { compose.onAllNodesWithTag("receipt-detail").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Buy Again").performScrollTo().performClick()
        waitFor { shows("Add 2 Items to List") }
        // Opened on one receipt: no picker, just its lines.
        assertTrue(compose.onAllNodesWithTag("buy-again-receipts").fetchSemanticsNodes().isEmpty())
        inSheet("Free Range Eggs").assertExists()
        inSheet("Free Range Eggs").performClick()
        inSheet("Add 1 Item to List").performClick()
        waitFor { "Semi Skimmed Milk" in groceryNames() }
        assertTrue("Free Range Eggs" !in groceryNames())
    }

    @Test
    fun `the card's close keeps it away for that receipt`() {
        waitFor { shows("Buy Again") }
        compose.onNodeWithContentDescription("Dismiss Buy Again").performClick()
        waitFor { !shows("Buy Again") }
        waitFor {
            settings[AppSetting.BUY_AGAIN_DISMISSED_RECEIPT_ID] == tesco.id.toString().uppercase()
        }
    }
}
