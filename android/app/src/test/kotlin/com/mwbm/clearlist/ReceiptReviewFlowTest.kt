package com.mwbm.clearlist

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.dao.PurchaseHistoryDao
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.OcrLine
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptTextRecognizer
import com.mwbm.clearlist.feature.receipts.ReceiptsModule
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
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
import javax.inject.Inject

/**
 * A receipt scanned in the app, on its Hilt graph, ends in review and is saved (M11c): Receipts ▸ Scan Receipt ▸ Upload
 * Screenshot or Photo, the photo picker answered with a photo whose text the device "reads" (Robolectric has no ML Kit
 * and no photo library, so the scanner's photos are this test's), Review Receipt with the lines read, an edit, and Save
 * Receipt: the receipt and its lines are on the device and in Receipts, and a permanent grocery list's matching item
 * is checked off and recorded as bought. Signed out, as the AI read needs an account or a key.
 */
@HiltAndroidTest
@UninstallModules(ReceiptsModule::class)
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ReceiptReviewFlowTest {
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

    /** The photos picked: each reads as a Tesco till receipt for milk and bread. */
    @BindValue
    @JvmField
    val images: ReceiptImages =
        object : ReceiptImages {
            override suspend fun load(uri: Uri): Bitmap = createBitmap(8, 8)

            override fun photo(bitmap: Bitmap): ReceiptPhoto =
                object : ReceiptPhoto {
                    override suspend fun uploadJpeg(): ByteArray? = null

                    override suspend fun redactable(): RedactablePhoto? = null

                    override suspend fun recognisedLines(): List<OcrLine> =
                        listOf(OcrLine("TESCO", 1f), OcrLine("MILK 1.45", 0.98f), OcrLine("BREAD 1.40", 0.7f), OcrLine("TOTAL 2.85", 1f))
                }
        }

    @BindValue
    @JvmField
    val recognizer: ReceiptTextRecognizer = ReceiptTextRecognizer { emptyList() }

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var receipts: ReceiptDao

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var items: ListItemDao

    @Inject lateinit var purchases: PurchaseHistoryDao

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun launch() {
        hilt.inject()
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun tab(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    /** Receipts ▸ Scan Receipt ▸ Upload Screenshot or Photo, the picker answered with a photo: the review opens. */
    private fun scanFromReceipts() {
        tab("Analytics").performClick()
        waitFor { compose.onAllNodesWithTag("analytics-section-overview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Receipts").performClick()
        waitFor { shows("No Receipts Yet") }
        compose.onNodeWithContentDescription("Scan Receipt").performClick()
        waitFor { shows("Add Receipt") }
        compose.onNodeWithText("Upload Screenshot or Photo").performClick()
        compose.waitForIdle()
        scenario!!.onActivity { activity ->
            val shadow = shadowOf(activity)
            val picker = checkNotNull(shadow.nextStartedActivityForResult) { "the photo picker didn't open" }
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.parse("content://media/picker/0/receipt.jpg")))
        }
        waitFor { shows("Review Receipt") }
    }

    private fun inSheet(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

    @Test
    fun `a receipt scanned from Receipts ends in review, and Save Receipt stores it and closes the scanner`() {
        scanFromReceipts()
        inSheet("ITEMS (2)").assertExists()
        inSheet("MILK").assertExists()
        // The phone's small screen has the bread below the fold.
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("BREAD"))
        inSheet("BREAD").assertExists()
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Store"))
        // The bread was read with low confidence.
        inSheet("1 item to review").assertExists()
        compose.onNode(hasSetTextAction() and hasText("TESCO")).performTextReplacement("Tesco Extra")
        compose.waitForIdle()
        inSheet("Save Receipt").performClick()
        waitFor { !shows("Review Receipt") }
        // The card is spoken as one line (FL2-S7): the store leads its content description.
        waitFor { compose.onAllNodes(hasContentDescription("Tesco Extra", substring = true)).fetchSemanticsNodes().isNotEmpty() }

        val saved = runBlocking { receipts.newestReceipts(5) }.map { it.toDomain() }.single()
        assertEquals("Tesco Extra", saved.storeName)
        assertEquals(2.85, saved.total, 0.0)
        assertEquals(setOf("MILK", "BREAD"), saved.items.map { it.name }.toSet())
        assertEquals(setOf("milk", "bread"), saved.items.map { it.normalizedName }.toSet())
        assertTrue(saved.items.single { it.name == "BREAD" }.needsReview)
    }

    @Test
    fun `a receipt scanned from a grocery list's More checks off that list, not the permanent one`() {
        // iOS ViewsListDetailView.swift:991-995, :543-545: `ReceiptScannerView(targetList: list)`.
        val now = Instant.now()
        val weekly =
            ClearList(name = "Weekly Shop", listType = ListType.GROCERY, emoji = "🛒", isPermanent = true, createdAt = Instant.EPOCH)
        val party = ClearList(name = "Party", listType = ListType.GROCERY, emoji = "🎉", createdAt = now, updatedAt = now)
        runBlocking {
            lists.upsert(weekly.toEntity())
            lists.upsert(party.toEntity())
            val bread = ListItem(name = "Bread", category = AisleCategory.BAKERY, sortOrder = 0, createdAt = now)
            val milk = ListItem(name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = now)
            items.upsertAll(listOf(bread.toEntity(weekly.id, "")))
            items.upsertAll(listOf(milk.toEntity(party.id, "")))
        }
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${party.id}"))) }
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNode(hasText("Scan Receipt…") and hasAnyAncestor(isPopup())).performClick()
        waitFor { shows("Add Receipt") }
        compose.onNodeWithText("Upload Screenshot or Photo").performClick()
        compose.waitForIdle()
        scenario!!.onActivity { activity ->
            val shadow = shadowOf(activity)
            val picker = checkNotNull(shadow.nextStartedActivityForResult) { "the photo picker didn't open" }
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.parse("content://media/picker/0/receipt.jpg")))
        }
        waitFor { shows("Review Receipt") }
        inSheet("Save Receipt").performClick()
        waitFor { shows("Check Off Grocery Items?") }
        compose.onNodeWithText("Found 1 matching item in Party.").assertExists()
        compose.onNodeWithText("Check Off 1 Item").performClick()
        waitFor { !shows("Review Receipt") }
        waitFor { runBlocking { items.items("", party.id) }.single().isChecked }
        // The permanent list, which a scan with no list of its own checks off, keeps its bread.
        assertTrue(runBlocking { items.items("", weekly.id) }.single().let { !it.isChecked })
        assertEquals(1, runBlocking { receipts.newestReceipts(5) }.size)
    }

    @Test
    fun `with a permanent grocery list, Save Receipt offers its matching items and Check Off ticks them`() {
        val weekly =
            ClearList(name = "Weekly Shop", listType = ListType.GROCERY, emoji = "🛒", isPermanent = true, createdAt = Instant.EPOCH)
        val now = Instant.now()
        runBlocking {
            lists.upsert(weekly.toEntity())
            items.upsertAll(
                listOf(
                    ListItem(name = "Bread", category = AisleCategory.BAKERY, sortOrder = 0, createdAt = now),
                    ListItem(name = "Eggs", category = AisleCategory.DAIRY, sortOrder = 1, createdAt = now),
                ).map { it.toEntity(weekly.id, "") },
            )
        }
        scanFromReceipts()
        inSheet("Save Receipt").performClick()
        waitFor { shows("Check Off Grocery Items?") }
        compose.onNodeWithText("Found 1 matching item in Weekly Shop.").assertExists()
        compose.onNodeWithText("Check Off 1 Item").performClick()
        waitFor { !shows("Review Receipt") }
        waitFor { runBlocking { items.items("", weekly.id) }.single { it.name == "Bread" }.isChecked }
        assertTrue(runBlocking { items.items("", weekly.id) }.single { it.name == "Eggs" }.let { !it.isChecked })
        waitFor { runBlocking { purchases.all() }.any { it.itemName == "bread" && it.listName == "Weekly Shop" } }
        assertEquals(1, runBlocking { receipts.newestReceipts(5) }.size)
    }
}
