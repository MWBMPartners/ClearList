package com.mwbm.clearlist

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CustomEmojiStore
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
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
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/**
 * The add bar's Scan text with camera on the app's Hilt graph (M12q): the camera button opens Scan List over Groceries,
 * Choose from Library's photo picker is answered with a photo whose lines the device "reads" (Robolectric has no ML Kit
 * and no photo library, so the photos and their text are this test's), one line is left out, and Add puts the rest on
 * the list as iOS's `processBulkAdd` does: each with the emoji the person chose for its name, the catalog's aisle and
 * the usual amount. Take a Photo asks for the camera and opens it over the sheet.
 */
@HiltAndroidTest
@UninstallModules(ReceiptsModule::class)
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ScanTextFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    /** Every photo picked opens. */
    @BindValue
    @JvmField
    val images: ReceiptImages =
        object : ReceiptImages {
            override suspend fun load(uri: Uri): Bitmap = createBitmap(8, 8)

            override fun photo(bitmap: Bitmap): ReceiptPhoto = error("Scan List reads the text itself")
        }

    /** Every photo reads as a handwritten shopping list. */
    @BindValue
    @JvmField
    val recognizer: ReceiptTextRecognizer =
        ReceiptTextRecognizer {
            listOf("SHOPPING LIST", "- milk", "• Bread", "2) bananas", "Greek yoghurt", "bread").map { OcrFragment(it, 1f, null) }
        }

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var items: ListItemDao

    @Inject lateinit var emoji: CustomEmojiStore

    @Inject lateinit var purchases: PurchaseHistoryStore

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun start() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            // Milk's emoji chosen before, and bananas bought six at a time.
            emoji.save("milk", "🥛")
            val now = Instant.now()
            repeat(3) {
                purchases.save(PurchaseRecord.create("bananas", 6.0, "each", now.minus(it + 1L, ChronoUnit.DAYS), listName = "Groceries"))
            }
        }
        // Robolectric's device has no camera unless it's given one.
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            MainLooper.idle()
            condition()
        }

    private fun inSheet(text: String) = hasText(text) and hasAnyAncestor(isDialog())

    private fun shows(text: String) = compose.onAllNodes(inSheet(text)).fetchSemanticsNodes().isNotEmpty()

    private fun groceries() =
        runBlocking { lists.allLists() }
            .map { it.toDomain() }
            .single()

    private fun stored(): List<ListItem> = runBlocking { items.items("", groceries().id) }.map { it.toDomain() }

    /** Opens Groceries and its Scan List; the items Groceries had before. */
    private fun openScanList(): List<ListItem> {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries().id}"))) }
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
        val before = stored()
        compose.onNodeWithContentDescription("Scan text with camera").performClick()
        waitFor { shows("Scan a List") }
        return before
    }

    @Test
    fun `a listed photo's lines are chosen and added to the list with the remembered emoji, aisle and amount`() {
        val before = openScanList().map { it.id }.toSet()
        compose.onNode(inSheet("Choose from Library") and hasClickAction()).performClick()
        compose.waitForIdle()
        scenario!!.onActivity { activity ->
            val shadow = shadowOf(activity)
            val picker = checkNotNull(shadow.nextStartedActivityForResult) { "the photo picker didn't open" }
            shadow.receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(Uri.parse("content://media/picker/0/list.jpg")))
        }
        waitFor { shows("4 items found") }
        compose.onNode(hasContentDescription("Greek yoghurt") and hasAnyAncestor(isDialog())).performClick()
        compose.onNode(inSheet("Add 3 Items") and hasClickAction()).performClick()

        waitFor { stored().map { it.name }.containsAll(listOf("Milk", "Bread", "Bananas")) }
        waitFor { !shows("Scan List") }
        val added = stored().filter { it.id !in before }
        assertEquals(setOf("Milk", "Bread", "Bananas"), added.map { it.name }.toSet())
        val milk = added.single { it.name == "Milk" }
        assertEquals("🥛", milk.emoji)
        assertEquals(AisleCategory.DAIRY, milk.category)
        val bananas = added.single { it.name == "Bananas" }
        assertEquals(AisleCategory.PRODUCE, bananas.category)
        assertEquals(6.0, bananas.quantity, 0.0)
        assertEquals("", added.single { it.name == "Bread" }.emoji)
        assertTrue("Greek yoghurt was left out", added.none { it.name == "Greek yoghurt" })
    }

    @Test
    fun `Take a Photo asks for the camera, which opens over the sheet, and Cancel goes back to the sources`() {
        shadowOf(context).denyPermissions(Manifest.permission.CAMERA)
        val before = openScanList()
        compose.onNode(inSheet("Take a Photo") and hasClickAction()).performClick()
        // Robolectric answers the system's prompt itself, allowing it (the refusal is OcrScanFlowTest's, in :feature:receipts).
        waitFor { compose.onAllNodes(hasContentDescription("Take Picture") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        scenario!!.onActivity { activity ->
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission) { "the camera wasn't asked for" }
            assertEquals(listOf(Manifest.permission.CAMERA), request.requestedPermissions.toList())
        }
        // The camera's Cancel, the last drawn.
        compose.onAllNodes(hasText("Cancel") and hasClickAction()).let { cancels ->
            assertEquals(2, cancels.fetchSemanticsNodes().size)
            cancels[1].performClick()
        }
        waitFor { compose.onAllNodes(hasContentDescription("Take Picture")).fetchSemanticsNodes().isEmpty() }
        assertTrue(shows("Scan a List"))
        assertEquals(before, stored())
    }
}
