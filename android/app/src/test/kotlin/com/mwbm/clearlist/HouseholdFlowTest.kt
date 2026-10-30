package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AnalyticsStore
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.HouseholdMemberDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.HouseholdMember
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
 * Settings ▸ Household on the app's Hilt graph (M12h): the Features row pushes the page, whose view model gives the
 * household its "You" as it opens; someone a list gave an item to (Someone Else) is there, the user offers no Delete,
 * and Delete (TalkBack's action, then the question) removes a member from the table a list's people, Analytics and
 * the receipt review read. Add Member holds a text field, which Robolectric never settles in a dialog window: it's
 * tested in place (`HouseholdScreenTest`).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class HouseholdFlowTest {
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

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var members: HouseholdMemberDao

    @Inject lateinit var listStore: ListStore

    @Inject lateinit var analytics: AnalyticsStore

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** Someone the list screen's Someone Else added. */
    private val sam =
        HouseholdMember(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000e2"),
            name = "Sam",
            emoji = "👦",
            colorHex = "#FF6B6B",
            createdAt = Instant.parse("2026-06-14T12:00:00Z"),
        )

    @Before
    fun inject() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
            listStore.saveHouseholdMember(sam)
        }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun heading(title: String) = compose.onAllNodes(hasText(title) and isHeading()).fetchSemanticsNodes().isNotEmpty()

    private fun row(name: String) = compose.onNode(hasText(name) and hasText("Member since", substring = true))

    @Test
    fun `Settings' Household adds You, lists who's there, and deletes a member everywhere`() {
        launch()
        assertEquals(listOf("Sam"), runBlocking { members.all() }.map { it.name })
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { heading("Settings") }
        compose.onNode(hasText("Household") and hasClickAction()).performScrollTo().performClick()
        waitFor { heading("Household") && shows("Sam") }

        // Opening it gave the household its "You", the newest member here (the oldest on every other device's).
        waitFor { runBlocking { members.currentUsers() }.size == 1 }
        val you = runBlocking { members.currentUsers() }.single().toDomain()
        assertEquals("You", you.name)
        assertEquals("You", runBlocking { listStore.householdMeName().first() })
        assertNull(row("You").fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions))

        val delete = row("Sam").fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Delete" }
        compose.runOnIdle { delete.action() }
        waitFor { shows("Delete \"Sam\"?") }
        compose.onNode(hasText("Delete") and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
        waitFor { runBlocking { members.all() }.size == 1 }
        waitFor { !shows("Sam") }
        assertEquals(listOf(you), runBlocking { listStore.householdMembers().first() })
        assertEquals(listOf(you), runBlocking { analytics.householdMembers().first() })
    }
}
