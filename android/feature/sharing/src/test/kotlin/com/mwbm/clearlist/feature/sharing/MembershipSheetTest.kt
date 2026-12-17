package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The People sheet with the membership RPCs (client spec §3, §7; iOS UI tests, under the same names): Transfer Ownership… and the
 * owner's Leave naming the successor, a delegated admin's limits, Leave for everyone, and the last person's Leave, which deletes.
 * The identifiers are iOS's.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class MembershipSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ShareListSamples.tripOwnerMembership())

    private val actions =
        ShareListActions(
            setRole = { member, role -> calls += "role ${member.displayName} ${role.raw}" },
            remove = { member -> calls += "remove ${member.displayName}" },
            setAdmin = { member, enabled -> calls += "admin ${member.displayName} $enabled" },
            transfer = { member -> calls += "transfer ${member.displayName}" },
            leave = { calls += "leave" },
            deleteList = { calls += "delete" },
            stopSharing = { calls += "stop" },
            prepareLeave = { show ->
                calls += "refresh"
                show()
            },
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

    @Test
    fun testOwnerTransfersOwnershipFromPeopleSheet() {
        show(ShareListSamples.tripOwnerMembership())
        labelled("Manage Jo").performClick()
        // Roles, Make Trip Admin, Transfer Ownership… and Remove from Trip, on a viewer's row.
        for (tag in listOf("member-role-editor", "member-role-viewer", "trip-admin-make", "member-transfer-ownership", "member-remove")) {
            compose.onNodeWithTag(tag).assertIsDisplayed()
        }
        compose.onNodeWithTag("member-transfer-ownership").performClick()
        compose.onNodeWithText("Make Jo the Owner?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Jo will own “Lisbon” and decide who's on it and who's an admin. You'll stay on the trip as an admin, and can step down " +
                    "or leave later. Invite links you've sent will stop working.",
            ).assertIsDisplayed()
        compose.onNodeWithTag("transfer-ownership-confirm").performClick()
        assertEquals(listOf("transfer Jo"), calls)
    }

    @Test
    fun testOwnerLeavesTripNamingSuccessor() {
        show(ShareListSamples.tripOwnerMembership())
        compose.onNodeWithTag("share-stop-sharing").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("share-leave").performScrollTo().performClick()
        // The members are read again first, so the name is the server's now.
        assertEquals(listOf("refresh"), calls)
        compose.onNodeWithText("Leave “Lisbon”?").assertIsDisplayed()
        compose
            .onNodeWithText(
                "Alex will become the owner and can manage everyone on it. The trip will be removed from your device. " +
                    "Invite links you've sent will stop working.",
            ).assertIsDisplayed()
        compose.onNodeWithTag("share-leave-confirm").performClick()
        assertEquals(listOf("refresh", "leave"), calls)
    }

    @Test
    fun testDelegatedAdminCannotTouchAnotherAdmin() {
        show(ShareListSamples.tripAdminMembership())
        // No menu on the owner's row; Alex's own row steps down only.
        assertTrue(compose.onAllNodes(hasContentDescription("Manage Sam")).fetchSemanticsNodes().isEmpty())
        labelled("Manage Alex").performClick()
        compose.onNodeWithTag("trip-admin-stepDown").assertIsDisplayed()
        assertTrue(tagged("member-role-editor").isEmpty() && tagged("member-remove").isEmpty())
        compose.onNodeWithTag("trip-admin-stepDown").performClick()
        compose.onNodeWithTag("trip-admin-confirm").performClick()
        calls.clear()
        // Jo, a viewer: role and Remove, and nothing else.
        labelled("Manage Jo").performClick()
        compose.onNodeWithTag("member-role-editor").assertIsDisplayed()
        compose.onNodeWithTag("member-remove").assertIsDisplayed()
        assertTrue(tagged("trip-admin-make").isEmpty() && tagged("member-transfer-ownership").isEmpty())
        // Leave, but no Stop Sharing.
        compose.onNodeWithTag("share-leave").performScrollTo().assertIsDisplayed()
        assertTrue(tagged("share-stop-sharing").isEmpty())
    }

    @Test
    fun testEveryoneButTheOwnerSeesLeaveOnly() {
        show(ShareListSamples.viewerMembership())
        assertTrue(compose.onAllNodes(hasContentDescription("Manage Alex")).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithTag("share-leave").performScrollTo().performClick()
        compose.onNodeWithText("Leave “Lisbon”?").assertIsDisplayed()
        compose.onNodeWithTag("share-leave-confirm").performClick()
        assertEquals(listOf("refresh", "leave").drop(1), calls.filter { it == "leave" })
        assertTrue(tagged("share-stop-sharing").isEmpty())
    }

    @Test
    fun testLastMemberLeaveAsksToDeleteTheTrip() {
        show(ShareListSamples.soleOwner())
        compose.onNodeWithTag("share-leave").performScrollTo().performClick()
        compose.onNodeWithText("Delete “Things to do with the LOML”?").assertIsDisplayed()
        compose.onNodeWithText("You're the last person on this list, so leaving deletes it for good.").assertIsDisplayed()
        compose.onNodeWithText("Delete List").assertIsDisplayed()
        // Leaving is not offered as a plain leave.
        assertTrue(tagged("share-leave-confirm").isEmpty())
        compose.onNodeWithTag("share-leave-delete-confirm").performClick()
        assertEquals(listOf("refresh", "delete"), calls)
    }

    @Test
    fun testServerRefusingLeaveAsSoleMemberAsksToDeleteToo() {
        // A members state that still named a successor, and a server that says nobody can take over.
        show(ShareListSamples.tripOwnerMembership().copy(soleMemberRefused = true))
        compose.onNodeWithText("Delete “Lisbon”?").assertIsDisplayed()
        compose.onNodeWithText("You're the last person on this trip, so leaving deletes it for good.").assertIsDisplayed()
        compose.onNodeWithText("Delete Trip").assertIsDisplayed()
        compose.onNodeWithTag("share-leave-delete-confirm").performClick()
        assertEquals(listOf("delete"), calls)
    }

    @Test
    fun testCancellingTheDeleteKeepsTheList() {
        show(ShareListSamples.soleOwner())
        compose.onNodeWithTag("share-leave").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue(tagged("share-leave-delete-confirm").isEmpty())
        assertTrue(calls.none { it == "delete" || it == "leave" })
        assertTrue(compose.onAllNodes(hasText("Delete “Things to do with the LOML”?")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun testPlainListOwnerTransfersWithTheListWords() {
        show(ShareListSamples.listOwnerMembership())
        labelled("Manage Alex").performClick()
        compose.onNodeWithTag("member-transfer-ownership").performClick()
        compose
            .onNodeWithText(
                "Alex will own “Things to do with the LOML” and decide who's on it. You'll stay on the list as an editor, and can leave " +
                    "later. Invite links you've sent will stop working.",
            ).assertIsDisplayed()
    }
}
