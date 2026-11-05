package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * The Analytics tab in the app, on its Hilt graph: receipts stored on the device reach the tab, Receipts and a
 * receipt, and a deleted receipt leaves them. A port of the browsing half of iOS's ClearlistUITests
 * `testBrowsingReceiptHistoryDetailAndBuyAgain` (Buy Again comes with its sheet).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class AnalyticsTabTest {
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

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val now = Instant.now()

    private val superstore =
        Receipt(
            id = UUID.fromString("00000000-0000-4000-8000-000000000001"),
            storeName = "UI Test Superstore",
            receiptDate = now.minusSeconds(86_400),
            total = 42.17,
            items =
                listOf(
                    ReceiptItem(
                        name = "🍌 Bananas Loose",
                        normalizedName = "🍌 bananas loose",
                        category = AisleCategory.PRODUCE,
                        quantity = 6,
                        unitPrice = 0.18,
                        totalPrice = 1.08,
                    ),
                    ReceiptItem(
                        name = "Free Range Eggs 12 Pack",
                        normalizedName = "free range eggs 12 pack",
                        category = AisleCategory.DAIRY,
                        unitPrice = 3.10,
                    ),
                ),
        )
    private val cornerShop =
        Receipt(
            id = UUID.fromString("00000000-0000-4000-8000-000000000002"),
            storeName = "UI Test Corner Shop",
            receiptDate = now.minusSeconds(40 * 86_400L),
            total = 3.20,
            items = listOf(ReceiptItem(name = "Daily Newspaper", category = AisleCategory.OTHER, unitPrice = 1.50)),
        )
    private val empty =
        Receipt(
            id = UUID.fromString("00000000-0000-4000-8000-000000000003"),
            storeName = "UI Test Empty Receipt",
            receiptDate =
                now.minusSeconds(
                    3 * 86_400L,
                ),
            total = 0.0,
        )

    @Before
    fun seed() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            for (receipt in listOf(superstore, cornerShop, empty)) receipts.save(receipt.toEntity(), receipt.itemEntities())
        }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun card(store: String) = "receipt-$store"

    private fun tab(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    @Test
    fun `receipts reach the tab, Receipts and a receipt, and a deleted one leaves them`() {
        tab("Analytics").performClick()
        compose.waitForIdle()
        waitFor { compose.onAllNodesWithTag("analytics-section-overview").fetchSemanticsNodes().isNotEmpty() }
        // The section chips can be there a frame before Overview's cards: wait for them, under a loaded parallel run too.
        waitFor { runCatching { compose.onNodeWithText("This Month").assertIsDisplayed() }.isSuccess }
        compose.onNodeWithText("This Month").assertIsDisplayed()
        // Every section opens (iOS taps through them all first). Stores and Household carry their own titles in the app
        // (ViewsAnalyticsView.swift:1230, :969), not Settings' "Store Locations" and "Household".
        val titles = mapOf("stores" to "Store Comparison", "household" to "Household Spending")
        for (section in listOf("spending", "categories", "stores", "items", "nutrition", "loyaltyPoints", "household", "overview")) {
            compose.onNodeWithTag("analytics-section-$section").performScrollTo().performClick()
            compose.waitForIdle()
            titles[section]?.let { title -> waitFor { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() } }
        }

        compose.onNodeWithContentDescription("Receipts").performClick()
        waitFor { shows(card(superstore.storeName)) }
        compose.onNodeWithText("Receipts").assertIsDisplayed()
        compose.onNodeWithTag(card(superstore.storeName)).performClick()
        waitFor { compose.onAllNodes(hasText("ITEMS")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Free Range Eggs 12 Pack").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        waitFor { shows(card(cornerShop.storeName)) }

        compose.onNodeWithContentDescription("Sort Receipts").performClick()
        compose.onNodeWithText("Highest Total").performClick()
        compose.waitForIdle()

        // Deleting from the receipt returns to a history without it.
        compose.onNodeWithTag(card(cornerShop.storeName)).performClick()
        waitFor { compose.onAllNodes(hasText("Delete Receipt")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Delete Receipt").performScrollTo().performClick()
        compose.onNodeWithText("Delete").performClick()
        waitFor { shows(card(superstore.storeName)) && !shows(card(cornerShop.storeName)) }
        assertNull(runBlocking { receipts.receipt(cornerShop.id) })

        compose.onNodeWithTag("receipts-search").performTextInput("bananas")
        waitFor { shows(card(superstore.storeName)) && !shows(card(empty.storeName)) }
        compose.onNode(hasTestTag(card(superstore.storeName))).performClick()
        waitFor { compose.onAllNodes(hasText("ITEMS")).fetchSemanticsNodes().isNotEmpty() }
    }

    /** iOS ReceiptsHistoryView's camera button opens `ReceiptScannerView` in a sheet (M11b). */
    @Test
    fun `Scan Receipt on Receipts opens the scanner over the tab, and Cancel closes it`() {
        tab("Analytics").performClick()
        waitFor { shows("analytics-section-overview") }
        compose.onNodeWithContentDescription("Receipts").performClick()
        waitFor { shows(card(superstore.storeName)) }
        compose.onNodeWithContentDescription("Scan Receipt").performClick()
        waitFor { compose.onAllNodes(hasText("Add Receipt")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Upload Screenshot or Photo").assertIsDisplayed()
        compose.onNodeWithText("Import from Files").assertIsDisplayed()
        // Signed out there's no allowance to show.
        assert(!shows("scan-allowance"))
        compose.onNodeWithText("Cancel").performClick()
        waitFor { compose.onAllNodes(hasText("Add Receipt")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag(card(superstore.storeName)).assertIsDisplayed()
    }
}
