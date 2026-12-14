package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.IntentCompat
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
import com.mwbm.clearlist.testing.screenshot.MainLooper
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
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/**
 * Export Data in the app, on its Hilt graph (M11g): Analytics ▸ Export Spending opens the sheet, and All Receipts writes
 * the CSV into the app's cache and opens the Android share sheet with it, as `text/csv` through the app's own provider
 * (`com.mwbm.clearlist.exports`, the merged manifest's), read access granted. Signed out, a receipt from yesterday on the
 * device.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ExportFlowTest {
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

    private val yesterday = Instant.now().minus(1, ChronoUnit.DAYS)
    private val tesco =
        Receipt(
            storeName = "Tesco",
            receiptDate = yesterday,
            total = 1.45,
            paymentMethod = "Contactless",
            createdAt = yesterday,
            items = listOf(ReceiptItem.create("Semi Skimmed Milk", category = AisleCategory.DAIRY, unitPrice = 1.45)),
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
            MainLooper.idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun tab(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    @Test
    fun `Export Spending opens its sheet, and All Receipts shares the CSV through the share sheet`() {
        tab("Analytics").performClick()
        waitFor { compose.onAllNodesWithTag("analytics-section-overview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Export Spending").performClick()
        waitFor { compose.onAllNodes(hasText("Export Spending") and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("All Receipts") and hasAnyAncestor(isDialog())).performClick()

        var chooser: Intent? = null
        waitFor {
            scenario!!.onActivity { chooser = shadowOf(it).nextStartedActivity }
            chooser != null
        }
        val started = checkNotNull(chooser)
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        val send = checkNotNull(IntentCompat.getParcelableExtra(started, Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/csv", send.type)
        val uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java)
        assertEquals(Uri.parse("content://com.mwbm.clearlist.exports/exports/clearlist_receipts.csv"), uri)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

        val written = File(File(context.cacheDir, "exports"), "clearlist_receipts.csv").readText()
        assertTrue(written.startsWith("\uFEFFReceipt Date,Store,Payment Method,Shopped By,Item Name,"))
        assertTrue(written.contains(",Tesco,Contactless,,Semi Skimmed Milk,Dairy & Eggs,1,1.45,1.45,1.45,,0\n"))
        // The sheet stays, as iOS's does under its share sheet.
        compose.onNode(hasText("Export Spending") and hasAnyAncestor(isDialog())).assertExists()
    }
}
