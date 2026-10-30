package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.LoyaltyCardDao
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.LoyaltyCard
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
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * Settings ▸ Loyalty Cards on the app's Hilt graph (M12g): the Features row pushes the page, which reads the cards
 * through its own view model; a card opens its detail with its number, and Delete (TalkBack's action, then the
 * question) removes it from the database Analytics and the receipt review read. Add Loyalty Card holds text fields,
 * which Robolectric never settles in a dialog window: it's tested in place (`LoyaltyCardsScreenTest`).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class LoyaltyCardsFlowTest {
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

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var cards: LoyaltyCardDao

    @Inject lateinit var analytics: AnalyticsStore

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    private val clubcard =
        LoyaltyCard(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000c1"),
            cardName = "Tesco Clubcard",
            storeName = "Tesco",
            cardNumber = "5012345678900",
            barcodeFormat = "ean13",
            accentColorHex = "#00539F",
            emoji = "🟦",
            pointsName = "Clubcard Points",
            createdAt = Instant.parse("2026-10-01T09:00:00Z"),
        )

    @Before
    fun inject() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
            cards.upsert(clubcard.toEntity())
        }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
    }

    /** Waits for [condition], running the main looper meanwhile: Room results resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun heading(title: String) = compose.onAllNodes(hasText(title) and isHeading()).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `Settings' Loyalty Cards lists the stored cards, opens a card's detail, and deletes it from the database`() {
        launch()
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { heading("Settings") }
        compose.onNode(hasText("Loyalty Cards") and hasClickAction()).performScrollTo().performClick()
        waitFor { heading("Loyalty Cards") && shows("Tesco Clubcard") }

        compose.onNode(hasText("Tesco Clubcard") and hasClickAction()).performClick()
        waitFor { shows("5012345678900") }
        compose.onNodeWithText("Clubcard Points").assertExists()
        compose.onNodeWithText("per £1 spent").assertExists()
        compose.onNodeWithText("Done").performClick()
        waitFor { !shows("5012345678900") }

        val row = compose.onNode(hasText("Tesco Clubcard") and hasClickAction())
        val delete = row.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Delete" }
        compose.runOnIdle { delete.action() }
        waitFor { shows("Delete \"Tesco Clubcard\"?") }
        compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
        waitFor { runBlocking { cards.card(clubcard.id) } == null }
        waitFor { shows("No Loyalty Cards") }
        assertEquals(emptyList<LoyaltyCard>(), runBlocking { analytics.loyaltyCards().first() })
    }
}
