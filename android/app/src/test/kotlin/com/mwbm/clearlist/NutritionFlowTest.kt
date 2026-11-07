package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ReceiptSaver
import com.mwbm.clearlist.core.database.dao.NutritionCacheDao
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.NutriScore
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.di.ApplicationScope
import com.mwbm.clearlist.di.TestServer
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

/**
 * Nutrition on the app's Hilt graph (M11e; iOS `NutritionService`): a receipt saved has its purchase lines looked up on
 * Open Food Facts (scripted: the UK search, the app's name), the figures cached for 30 days and the receipt's calories
 * estimated (200 g a unit), which its detail then shows under NUTRITION (ESTIMATED); a second receipt of the same
 * product is served from the cache, with no search.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class NutritionFlowTest {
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

    @Inject lateinit var saver: ReceiptSaver

    @Inject lateinit var receipts: ReceiptDao

    @Inject lateinit var cache: NutritionCacheDao

    @Inject lateinit var testServer: TestServer

    @Inject
    @ApplicationScope
    lateinit var main: CoroutineScope

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** Every Open Food Facts search: its terms and the client's name. */
    private val searches = CopyOnWriteArrayList<Pair<String?, String?>>()

    private val openFoodFacts =
        HttpTransport { request, _ ->
            if (request.url.host == "uk.openfoodfacts.org" && request.url.encodedPath == "/cgi/search.pl") {
                searches += request.url.queryParameter("search_terms") to request.header("User-Agent")
                HttpResponse(
                    200,
                    """{"products":[{"code":"5000128104517","product_name":"Semi Skimmed Milk","brands":"Tesco",""" +
                        """"nutriscore_grade":"b","nova_group":1,"nutriments":{"energy-kcal_100g":50,"proteins_100g":3.6,""" +
                        """"fat_100g":1.8,"carbohydrates_100g":4.8,"sugars_100g":4.8,"salt_100g":0.1}}]}""",
                )
            } else {
                HttpResponse(404, "")
            }
        }

    @Before
    fun start() {
        hilt.inject()
        testServer.script(openFoodFacts)
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
    }

    private fun receipt(
        n: Int,
        quantity: Int,
    ) = Receipt(
        id = UUID.fromString("00000000-0000-4000-8000-00000000000$n"),
        storeName = "Tesco",
        receiptDate = Instant.now().minusSeconds(n * 3_600L),
        total = 1.45 * quantity,
        items = listOf(ReceiptItem(name = "Semi Skimmed Milk", quantity = quantity, unitPrice = 1.45)),
    )

    /**
     * Saves [receipt] as Save Receipt does and waits for its lookups, which run on the app's main-thread scope: the
     * main looper is run meanwhile, never blocked.
     */
    private fun saved(receipt: Receipt) {
        var estimate: Job? = null
        main.launch { estimate = saver.save(receipt) }
        waitFor { estimate?.isCompleted == true }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    @Test
    fun `a saved receipt's lines are looked up, cached, and its calories shown on its detail`() {
        val first = receipt(1, quantity = 2)
        saved(first)
        assertEquals(listOf("semi skimmed milk" to "Clearlist Android App - github.com/clearlist"), searches)
        val stored = runBlocking { receipts.receipt(first.id) }!!.receipt
        // 50 kcal a 100 g, 200 g a unit, two bought.
        assertEquals(200.0, stored.estimatedTotalCalories!!, 0.001)
        assertTrue(stored.nutritionDataAvailable)
        val row = runBlocking { cache.row("semi skimmed milk") }!!
        assertEquals(NutriScore.B.raw, row.nutriScoreRaw)
        assertEquals("Tesco", row.brandName)

        // The same product again comes from the cache: no second search.
        val second = receipt(2, quantity = 1)
        saved(second)
        assertEquals(1, searches.size)
        assertEquals(100.0, runBlocking { receipts.receipt(second.id) }!!.receipt.estimatedTotalCalories!!, 0.001)

        // Where iOS shows it: the receipt's NUTRITION (ESTIMATED).
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        compose
            .onNode(hasText("Analytics") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .performClick()
        waitFor { compose.onAllNodesWithTag("analytics-section-overview").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Receipts").performClick()
        waitFor { compose.onAllNodesWithTag("receipt-Tesco").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("receipt-Tesco")[0].performClick()
        waitFor { compose.onAllNodes(hasText("NUTRITION (ESTIMATED)")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("NUTRITION (ESTIMATED)")).performScrollTo()
        waitFor { compose.onAllNodes(hasText("kcal")).fetchSemanticsNodes().isNotEmpty() }
    }
}
