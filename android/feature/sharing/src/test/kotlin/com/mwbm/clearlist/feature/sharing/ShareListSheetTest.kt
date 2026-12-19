package com.mwbm.clearlist.feature.sharing

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import com.mwbm.clearlist.core.model.InviteRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Share List's controls and how TalkBack reads them (iOS `ShareListSheet`; iOS gives it no accessibility identifiers,
 * so it's found by its words and labels): each state's words, what every control asks for, the confirmations, the
 * alert, and the sheet closing after Stop Sharing, leaving, or the list going.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ShareListSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ShareListSamples.owner())

    private val actions =
        ShareListActions(
            setNewInviteRole = { calls += "role ${it.raw}" },
            share = { calls += "share" },
            retry = { calls += "retry" },
            createInvite = { calls += "invite ${it.raw}" },
            revoke = { calls += "revoke ${it.id}" },
            send = { calls += "send ${it.invite.id}" },
            copy = { calls += "copy ${it.link}" },
            setRole = { member, role -> calls += "set ${member.displayName} ${role.raw}" },
            remove = { calls += "remove ${it.displayName}" },
            stopSharing = { calls += "stop" },
            leave = { calls += "leave" },
            dismissAlert = { calls += "ok" },
            makeWatchCode = { calls += "watch code" },
            dismissWatchCode = { calls += "watch code closed" },
        )

    private fun show(
        initial: ShareListState,
        detent: SheetDetent = SheetDetent.Large,
        onSignIn: () -> Unit = {},
    ) {
        state = initial
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace()) {
                    ShareListSheet(
                        state,
                        actions,
                        onDismiss = { calls += "dismissed" },
                        onLeave = { calls += "left" },
                        onSignIn = onSignIn,
                        now = ShareListSamples.now,
                        zone = ShareListSamples.zone,
                        initialDetent = detent,
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    private fun labelled(label: String) = compose.onNode(hasContentDescription(label))

    private fun settle() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test
    fun `signed out, it asks to sign in and Sign In opens sign-in`() {
        var signIns = 0
        show(ShareListSamples.signedOut(), SheetDetent.Medium) { signIns++ }
        compose.onNodeWithText("Share List").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Sign In to Share Lists").assertIsDisplayed()
        compose
            .onNodeWithText("Shared lists sync live between everyone on them — adds, edits, and check-offs appear instantly.")
            .assertIsDisplayed()
        button("Sign In").performClick()
        assertEquals(1, signIns)
    }

    @Test
    fun `not shared yet, it promises what sharing does, picks who new members are, and shares`() {
        show(ShareListSamples.notShared())
        listOf("How Sharing Works", "Everyone sees changes live", "See who checked off each item", "Single-use invite links, 7-day expiry")
            .forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose
            .onNodeWithText(
                "Things to do with the LOML and its 8 items will be uploaded to your ClearList account so invited members can sync it.",
            ).assertIsDisplayed()
        val picker = compose.onNode(hasText("New members can") and hasClickAction())
        picker.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Add & check items"))
        picker.performClick()
        compose.onNodeWithText("View only").performClick()
        button("Share This List").performClick()
        assertEquals(listOf("role viewer", "share"), calls)

        state = ShareListSamples.notShared().copy(itemCount = 1)
        compose.waitForIdle()
        compose
            .onNodeWithText(
                "Things to do with the LOML and its 1 item will be uploaded to your ClearList account so invited members can sync it.",
            ).assertExists()
        // Sharing: a spinner in its place.
        state = ShareListSamples.notShared().copy(isWorking = true)
        compose.waitForIdle()
        compose.onNodeWithText("Share This List").assertDoesNotExist()
    }

    @Test
    fun `an invite link reads as iOS's, sends, copies on a long press and revokes as a TalkBack action`() {
        show(ShareListSamples.owner())
        compose.onNodeWithText("Shared List").assertIsDisplayed()
        labelled(
            "Editor invite link",
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Single use · expires next week"))
        labelled("View-only invite link").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Created on another device · revoke and make a new one here",
            ),
        )
        // Only a link made here can be sent.
        labelled("Send editor invite link").performClick()
        assertTrue(compose.onAllNodes(hasContentDescription("Send view-only invite link")).fetchSemanticsNodes().isEmpty())

        val rows = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes()
        val editorRow = rows.first { it.config.getOrNull(SemanticsActions.OnLongClick) != null }
        assertEquals("Copy Link", editorRow.config[SemanticsActions.OnLongClick].label)
        assertEquals(listOf("Revoke"), editorRow.config[SemanticsActions.CustomActions].map { it.label })
        compose.runOnUiThread { editorRow.config[SemanticsActions.OnLongClick].action?.invoke() }
        compose.waitForIdle()
        compose.onNodeWithText("Copy Link").performClick()
        compose.runOnUiThread { editorRow.config[SemanticsActions.CustomActions].single().action() }
        assertEquals(
            listOf(
                "send gallery-a",
                "copy https://clearl1st.mwbm.io/join?token=0123456789abcdef0123456789abcdef",
                "revoke gallery-a",
            ),
            calls,
        )
    }

    @Test
    fun `New Invite Link makes one for either role`() {
        show(ShareListSamples.owner())
        button("New Invite Link").performClick()
        compose.onNodeWithText("Can add & check items").performClick()
        button("New Invite Link").performClick()
        compose.onNodeWithText("View only").performClick()
        assertEquals(listOf("invite ${InviteRole.EDITOR.raw}", "invite ${InviteRole.VIEWER.raw}"), calls)
    }

    @Test
    fun `members read with their roles and presence, and the owner changes a role or removes someone after confirming`() {
        show(ShareListSamples.owner())
        labelled("Sam (You), Owner").assertExists()
        labelled("Alex, Editor").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Online now"))
        labelled("Jo, Viewer").assertExists()
        // The owner manages others, never themselves.
        assertTrue(compose.onAllNodes(hasContentDescription("Manage Sam")).fetchSemanticsNodes().isEmpty())
        labelled("Manage Alex").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Editor")).performClick()
        compose.onNodeWithText("View only").performClick()
        labelled("Manage Alex").performClick()
        compose.onNodeWithText("Remove from List").performClick()
        compose.onNodeWithText("Remove Alex?").assertIsDisplayed()
        compose
            .onNodeWithText("They'll lose access immediately. Their copy moves to Archive on their devices as a read-only list.")
            .assertIsDisplayed()
        inDialog("Remove from List").performClick()
        assertEquals(listOf("set Alex viewer", "remove Alex"), calls)
    }

    @Test
    fun `Stop Sharing asks first, and closes the sheet with the list still open`() {
        show(ShareListSamples.owner())
        button("Stop Sharing").performScrollTo().performClick()
        compose.onNodeWithText("Stop Sharing “Things to do with the LOML”?").assertIsDisplayed()
        compose
            .onNodeWithText("All members lose access. You keep this list; members keep a read-only copy in their Archive.")
            .assertIsDisplayed()
        compose
            .onAllNodesWithText("Stop Sharing")
            .fetchSemanticsNodes()
            .size
            .let { assertEquals(2, it) }
        inDialog("Stop Sharing").performClick()
        assertEquals(listOf("stop"), calls)
        state = state.copy(close = ShareListClose.DONE)
        settle()
        assertEquals(listOf("stop", "dismissed"), calls)
    }

    @Test
    fun `a member leaves after confirming, and the sheet and the list's screen close`() {
        show(ShareListSamples.member())
        assertTrue(compose.onAllNodesWithText("Invite Links").fetchSemanticsNodes().isEmpty())
        labelled("Alex (You), Editor").assertExists()
        assertTrue(compose.onAllNodes(hasContentDescription("Manage Sam")).fetchSemanticsNodes().isEmpty())
        button("Leave List").performScrollTo().performClick()
        compose.onNodeWithText("Leave “Things to do with the LOML”?").assertIsDisplayed()
        compose.onNodeWithText("The list will be removed from your device. The owner and other members keep it.").assertIsDisplayed()
        inDialog("Leave List").performClick()
        state = state.copy(close = ShareListClose.LEFT)
        settle()
        assertEquals(listOf("leave", "dismissed", "left"), calls)
    }

    @Test
    fun `members that couldn't load offer Try Again, and members still loading say so`() {
        show(ShareListSamples.owner().copy(loadFailed = true, members = emptyList()))
        compose.onNodeWithText("Couldn't load sharing details. Check your connection.").assertIsDisplayed()
        button("Try Again").performClick()
        assertEquals(listOf("retry"), calls)
        assertTrue(compose.onAllNodesWithText("Loading members…").fetchSemanticsNodes().isEmpty())
        state = ShareListSamples.owner().copy(members = emptyList())
        compose.waitForIdle()
        compose.onNodeWithText("Loading members…").assertExists()
    }

    @Test
    fun `a failure is titled with what didn't happen, a failed revoke saying the link may still work`() {
        show(ShareListSamples.owner().copy(alert = SharingAlert("The network connection was lost.", revokeFailed = true)))
        compose.onNodeWithText("Couldn't Revoke Link").assertIsDisplayed()
        compose.onNodeWithText("The link may still work. The network connection was lost.").assertIsDisplayed()
        button("OK").performClick()
        assertEquals(listOf("ok"), calls)

        state = state.copy(alert = SharingAlert("The network connection was lost.", step = SharingStep.LEAVE))
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't Leave List").assertIsDisplayed()
        compose.onNodeWithText("The network connection was lost.").assertIsDisplayed()
    }

    /** TC10: a trip's Share opens the same sheet, which says "Trip" where a list's says "List" and counts its plans. */
    @Test
    fun `a trip's sheet says Trip and counts the trip's plans`() {
        show(ShareListSamples.tripNotShared())
        compose.onNodeWithText("Share Trip").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        listOf("How Sharing Works", "Everyone sees changes live", "See who added each plan", "Single-use invite links, 7-day expiry")
            .forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("See who checked off each item").assertDoesNotExist()
        compose
            .onNodeWithText("Lisbon and its 12 plans will be uploaded to your ClearList account so invited members can sync it.")
            .assertIsDisplayed()
        compose
            .onNode(hasText("New members can") and hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Add & edit plans"))
        button("Share This Trip").performClick()
        assertEquals(listOf("share"), calls)
        state = ShareListSamples.tripNotShared().copy(itemCount = 1)
        compose.waitForIdle()
        compose
            .onNodeWithText("Lisbon and its 1 plan will be uploaded to your ClearList account so invited members can sync it.")
            .assertExists()

        // Shared, the owner's invite links and members.
        state = ShareListSamples.tripOwner()
        compose.waitForIdle()
        compose.onNodeWithText("Shared Trip").assertIsDisplayed()
        compose
            .onNodeWithText("stops working if you revoke it. The other person opens it and joins this trip.", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        button("New Invite Link").performClick()
        compose.onNodeWithText("Can add & edit plans").performClick()
        labelled("Manage Alex").performClick()
        compose.onNodeWithText("Can add & edit plans").assertExists()
        compose.onNodeWithText("Remove from Trip").performClick()
        compose
            .onNodeWithText("They'll lose access immediately. Their copy moves to Archive on their devices as a read-only trip.")
            .assertIsDisplayed()
        inDialog("Remove from Trip").performClick()
        button("Stop Sharing").performScrollTo().performClick()
        compose
            .onNodeWithText("All members lose access. You keep this trip; members keep a read-only copy in their Archive.")
            .assertIsDisplayed()
        inDialog("Stop Sharing").performClick()
        assertEquals(listOf("share", "invite ${InviteRole.EDITOR.raw}", "remove Alex", "stop"), calls)
    }

    @Test
    fun `a trip's member leaves the trip, and a failure says so`() {
        show(ShareListSamples.tripMember())
        button("Leave Trip").performScrollTo().performClick()
        compose.onNodeWithText("Leave “Lisbon”?").assertIsDisplayed()
        compose.onNodeWithText("The trip will be removed from your device. The owner and other members keep it.").assertIsDisplayed()
        inDialog("Leave Trip").performClick()
        assertEquals(listOf("leave"), calls)

        state = state.copy(alert = SharingAlert("The network connection was lost.", step = SharingStep.LEAVE))
        compose.waitForIdle()
        compose.onNodeWithText("Couldn't Leave Trip").assertIsDisplayed()
    }

    @Test
    fun `a list that goes closes the sheet and its screen`() {
        show(ShareListSamples.owner())
        state = state.copy(list = null, isGone = true)
        settle()
        assertEquals(listOf("dismissed", "left"), calls)
    }

    /** A confirmation's button, not the sheet's control with the same words. */
    private fun inDialog(label: String) = compose.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog()))

    // "Code for a Watch" (docs/widgets/DESIGN.md §8.6): hidden unless the switches are on.

    @Test
    fun `Code for a Watch is not in the sheet while its switch is off`() {
        show(ShareListSamples.owner())
        compose.onNodeWithText("Invite Links").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Code for a Watch").fetchSemanticsNodes().size)
    }

    @Test
    fun `with the switches on it shows beside the invite links and asks for a code`() {
        show(ShareListSamples.owner().copy(watchCode = WatchCodeUi(available = true)))
        button("Code for a Watch").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("watch code"), calls)
    }

    @Test
    fun `the code shows large with the time it has left, and Done closes it`() {
        val expires = ShareListSamples.now.plusSeconds(14 * 60 + 32)
        show(ShareListSamples.owner().copy(watchCode = WatchCodeUi(available = true, code = "ABCDE-FGHJK", expiresAt = expires)))
        compose.onNodeWithText("ABCDE-FGHJK").assertIsDisplayed()
        compose.onNodeWithText("Expires in 14:32").assertIsDisplayed()
        compose.onNodeWithText("Type this code on the watch. It works once.").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("New Code").fetchSemanticsNodes().size)
        compose.onNodeWithTag("share-watch-code-done").performClick()
        assertEquals(listOf("watch code closed"), calls)
    }

    @Test
    fun `a code that has run out says so and offers a new one`() {
        val expires = ShareListSamples.now.minusSeconds(1)
        show(ShareListSamples.owner().copy(watchCode = WatchCodeUi(available = true, code = "ABCDE-FGHJK", expiresAt = expires)))
        compose.onNodeWithText("This code has expired.").assertIsDisplayed()
        button("New Code").performClick()
        assertEquals(listOf("watch code"), calls)
    }
}
