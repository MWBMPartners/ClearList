package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The trip-admin rows and AI planning privacy in a shared trip's People (AI trips A3; iOS `ShareListSheet` `memberRow`,
 * `privacySection`): the "Owner · Admin" and "Admin" badges as an extra line, Make Trip Admin, Remove Admin and Step Down as Admin by
 * role with their confirmations (a viewer's says they'll also edit plans), the "AI Planning Privacy" row with Revoke while the
 * person always allows, and nothing at all when the feature is unavailable. The identifiers are iOS's.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class TripAdminRowsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ShareListSamples.tripAdmins())

    private val actions =
        ShareListActions(
            setAdmin = { member, enabled -> calls += "admin ${member.displayName} $enabled" },
            revokeAiPlanning = { calls += "revoke-ai" },
        )

    private fun show(initial: ShareListState) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace()) {
                    ShareListSheet(
                        state,
                        actions,
                        onDismiss = {},
                        onLeave = {},
                        now = ShareListSamples.now,
                        zone = ShareListSamples.zone,
                        initialDetent = SheetDetent.Large,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    private fun labelled(label: String) = compose.onNode(hasContentDescription(label))

    private fun tagged(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()

    private fun badges(): List<String> =
        tagged("trip-admin-badge").map { node ->
            node.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString { it.text }
                .orEmpty()
        }

    private fun settle() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test
    fun `the owner and the admins wear a badge as an extra line`() {
        show(ShareListSamples.tripAdmins())
        assertEquals(listOf("Owner · Admin", "Admin"), badges())
        // Read aloud with the name and the role.
        labelled("Sam (You), Owner · Admin, Owner").assertExists()
        labelled("Alex, Admin, Editor").assertExists()
        labelled("Jo, Viewer").assertExists()
    }

    @Test
    fun `the owner removes an admin after a confirmation`() {
        show(ShareListSamples.tripAdmins())
        labelled("Manage Alex").performClick()
        compose.onNodeWithTag("trip-admin-remove").assertIsDisplayed()
        // The owner's role menu keeps its own items.
        compose.onNodeWithText("View only").assertExists()
        compose.onNodeWithTag("trip-admin-remove").performClick()
        compose.onNodeWithText("Remove Alex as Trip Admin?").assertIsDisplayed()
        compose
            .onNodeWithText("They won't be able to suggest itineraries or decide on suggestions any more. They can still edit plans.")
            .assertIsDisplayed()
        compose.onNodeWithTag("trip-admin-confirm").performClick()
        assertEquals(listOf("admin Alex false"), calls)
    }

    @Test
    fun `promoting a viewer says they will also be able to edit plans`() {
        show(ShareListSamples.tripAdmins())
        labelled("Manage Jo").performClick()
        compose.onNodeWithTag("trip-admin-make").performClick()
        compose.onNodeWithText("Make Jo a Trip Admin?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Trip admins can suggest itineraries with AI and accept, edit or discard suggestions. They'll also be able to edit plans.",
            ).assertIsDisplayed()
        compose.onNodeWithTag("trip-admin-confirm").performClick()
        assertEquals(listOf("admin Jo true"), calls)
    }

    @Test
    fun `an admin steps down on their own row and can make no one an admin nor touch the owner`() {
        show(ShareListSamples.tripAdminView())
        // The owner's row has no menu; Alex's own row steps down; Jo's makes an admin.
        assertTrue(compose.onAllNodes(hasContentDescription("Manage Sam")).fetchSemanticsNodes().isEmpty())
        labelled("Manage Alex").performClick()
        compose.onNodeWithTag("trip-admin-stepDown").performClick()
        compose.onNodeWithText("Step Down as Admin?").assertIsDisplayed()
        compose
            .onNodeWithText("You won't be able to suggest itineraries or decide on suggestions any more. You can still edit plans.")
            .assertIsDisplayed()
        compose.onNodeWithTag("trip-admin-confirm").performClick()
        assertEquals(listOf("admin Alex false"), calls)
        settle()
        // Only the owner makes and removes admins (20261217120000): an admin has no menu on Jo's row, nor any role to change.
        assertTrue(compose.onAllNodes(hasContentDescription("Manage Jo")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasText("View only")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a viewer sees the badges and no actions`() {
        show(ShareListSamples.tripViewerView())
        assertEquals(listOf("Owner · Admin", "Admin"), badges())
        for (name in listOf("Sam", "Alex", "Jo")) {
            assertTrue(compose.onAllNodes(hasContentDescription("Manage $name")).fetchSemanticsNodes().isEmpty())
        }
        assertTrue(tagged("trip-ai-privacy").isEmpty())
    }

    @Test
    fun `the privacy row revokes the permission after a confirmation and only while it is always`() {
        show(ShareListSamples.tripAdmins())
        compose.onNodeWithTag("trip-ai-privacy").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("AI Planning Privacy").assertIsDisplayed()
        compose.onNodeWithText("You always allow sharing this trip to suggest itineraries.").assertIsDisplayed()
        compose.onNodeWithTag("trip-ai-revoke").assertHeightIsAtLeast(48.dp)
        labelled("Revoke, AI Planning Privacy").assertExists()
        compose.onNodeWithTag("trip-ai-revoke").performClick()
        compose.onNodeWithText("Revoke AI Planning Permission?").assertIsDisplayed()
        compose.onNodeWithText("This stops future sharing for this trip. It can't recall data already sent.").assertIsDisplayed()
        compose.onNodeWithTag("trip-ai-revoke-confirm").performClick()
        assertEquals(listOf("revoke-ai"), calls)
        // Revoked: the row goes.
        state = state.copy(ai = TripAiShareUi(true, ShareListSamples.aiState(always = false)))
        settle()
        assertTrue(tagged("trip-ai-privacy").isEmpty())
    }

    @Test
    fun `nothing shows while the feature is unavailable`() {
        show(ShareListSamples.tripAdmins().copy(ai = TripAiShareUi(false, ShareListSamples.aiState(always = true))))
        assertTrue(badges().isEmpty())
        assertTrue(tagged("trip-ai-privacy").isEmpty())
        // The role menu is the plain one.
        labelled("Manage Alex").performClick()
        assertTrue(tagged("trip-admin-remove").isEmpty())
        compose.onNodeWithText("View only").assertExists()
    }

    @Test
    fun `with the switch off an admin can still be removed but nobody is made one`() {
        show(
            ShareListSamples.tripAdmins().copy(ai = TripAiShareUi(true, ShareListSamples.aiState(always = false, available = false))),
        )
        assertEquals(listOf("Owner · Admin", "Admin"), badges())
        labelled("Manage Alex").performClick()
        assertFalse(tagged("trip-admin-remove").isEmpty())
        settle()
    }

    @Test
    fun `an ordinary list shows no admin rows`() {
        show(ShareListSamples.owner())
        assertTrue(badges().isEmpty())
        assertTrue(tagged("trip-ai-privacy").isEmpty())
    }
}
