package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.TrackedBasketStore
import com.mwbm.clearlist.core.database.dao.ReceiptDao
import com.mwbm.clearlist.core.database.entity.itemEntities
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.BasketGallery
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import javax.inject.Inject

/**
 * The Basket Tracker in the app, on its Hilt graph (M11f): Analytics' Overview shows its card once a basket exists (iOS
 * shows it only then), which pushes the tracker; + opens Create Basket, whose Weekly Essentials template and Save store
 * a basket the tracker lists at once, costed from the device's receipts; a basket opens its detail; Delete, confirmed,
 * removes it. Signed out, tools/ios_gallery_basket.patch's receipts on the device.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class BasketTrackerFlowTest {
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

    @Inject lateinit var baskets: TrackedBasketStore

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun seed() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            for (receipt in BasketGallery.receipts) receipts.save(receipt.toEntity(), receipt.itemEntities())
        }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    /** Waits for [condition], running the main looper meanwhile: Room results and sheets' slides resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun shows(text: String) = shows(hasText(text))

    private fun tab(title: String) = compose.onNode(hasText(title) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    private fun openAnalytics() {
        tab("Analytics").performClick()
        waitFor { shows(hasTestTag("analytics-section-overview")) && shows("This Month") }
    }

    @Test
    fun `without baskets the Overview has no Basket Tracker card`() {
        launch()
        openAnalytics()
        assertEquals(false, shows("Basket Tracker"))
    }

    @Test
    fun `the Overview's card opens the tracker, where a basket is made, opened and deleted`() {
        runBlocking { baskets.save(BasketGallery.party) }
        launch()
        openAnalytics()
        waitFor { shows("1 basket tracked") }
        compose.onNode(hasText("Basket Tracker") and hasClickAction()).performScrollTo().performClick()
        waitFor { shows(hasTestTag("basket-Party")) }

        // + opens Create Basket; the template and Save store Weekly Essentials.
        compose.onNode(hasContentDescription("Create Basket")).performClick()
        waitFor { shows(hasTestTag("basket-template") and hasAnyAncestor(isDialog())) }
        compose.onNode(hasTestTag("basket-template")).performClick()
        waitFor { shows(hasText("Items (10)")) }
        compose.onNode(hasTestTag("basket-save")).performClick()
        waitFor { shows(hasTestTag("basket-Weekly Essentials")) && !shows(hasTestTag("basket-save")) }
        compose.onNode(hasTestTag("basket-Weekly Essentials")).assertExistsWith("£17.79")
        val stored = runBlocking { baskets.baskets().first() }
        assertEquals(listOf("Weekly Essentials", "Party"), stored.map { it.name })
        assertEquals(10, stored.first().items.size)

        // The basket's detail, with its items at Tesco's prices.
        compose.onNode(hasTestTag("basket-Weekly Essentials")).performClick()
        waitFor { shows(hasTestTag("basket-item-milk")) }
        compose.onNode(hasTestTag("basket-item-milk")).assertExistsWith("£1.55")
        compose.onNode(hasContentDescription("Back")).performClick()
        waitFor { shows(hasTestTag("basket-Party")) }

        // Delete, confirmed.
        val delete =
            compose
                .onNode(hasTestTag("basket-Party"))
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
                .single { it.label == "Delete" }
        compose.runOnIdle { delete.action() }
        waitFor { shows("Delete \"Party\"?") }
        compose.onNode(hasText("Delete") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        waitFor { !shows(hasTestTag("basket-Party")) }
        assertEquals(listOf("Weekly Essentials"), runBlocking { baskets.baskets().first() }.map { it.name })
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsWith(text: String) {
        val words =
            fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertEquals("$words", true, text in words)
    }
}
